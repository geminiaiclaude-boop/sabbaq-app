-- Gemini 279 #163: an address placed by phones is shared at the quorum (0160) only when a subscriber is among the
-- people who agreed; trial accounts alone need one person more. Production had no vote yet (2026-12-03: 0 rows), and
-- the published builds send none, so nothing shared before is touched.
create or replace function public.geocode_contribute(p_text text, p_lat double precision, p_lng double precision,
                                                     p_near_lat double precision, p_near_lng double precision) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_key text := private.geocode_fold(p_text);
    v_lat double precision;
    v_lng double precision;
    v_cell text;
    v_agree double precision := private.geocode_share_setting('geocode_share_agree_m', 250);
    -- Two people by default; raised from app_config as the fleet grows, never below two (audit 06 H-05).
    v_quorum int := greatest(coalesce(private.geocode_share_setting('geocode_share_quorum', 2), 2), 2)::int;
    v_people int;
    v_paid int;
    v_mid_lat double precision;
    v_mid_lng double precision;
    v_existing public.geocode_cache;
    v_new_votes int;
    v_old_votes int;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'not_eligible'); end if;
    -- An account two days old at least (as the self-repair counts drivers, autoheal_eligible): two accounts opened to
    -- poison an address wait out two days, and each is still one person (referral_same_person below).
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')
                   and d.created_at < now() - interval '2 days') then
        return jsonb_build_object('ok', false, 'error', 'not_eligible');
    end if;
    if private.geocode_share_setting('geocode_share', 1) = 0 then return jsonb_build_object('ok', false, 'error', 'disabled'); end if;
    if p_text is null or char_length(btrim(p_text)) not between 1 and 300 or char_length(coalesce(v_key, '')) not between 1 and 200
       or p_lat is null or p_lng is null or p_near_lat is null or p_near_lng is null
       or p_lat not between -90 and 90 or p_lng not between -180 and 180
       or p_near_lat not between -90 and 90 or p_near_lng not between -180 and 180
       or abs(p_lat - p_near_lat) > 1 or abs(p_lng - p_near_lng) > 1 then
        return jsonb_build_object('ok', false, 'error', 'invalid');
    end if;
    if (select count(*) from private.geocode_contributions c where c.driver_id = v_uid and c.created_at >= current_date)
       >= private.geocode_share_setting('geocode_share_daily_cap', 300) then
        return jsonb_build_object('ok', false, 'error', 'cap');
    end if;
    v_lat := round(p_near_lat * 2) / 2.0;
    v_lng := round(p_near_lng * 2) / 2.0;
    v_cell := v_key || '@' || v_lat || ',' || v_lng;
    insert into private.geocode_contributions (key, driver_id, lat, lng)
    values (v_cell, v_uid, p_lat, p_lng)
    on conflict (key, driver_id) do update set lat = excluded.lat, lng = excluded.lng, created_at = now();
    -- The people whose phones placed the same address within the agreement distance of this point, this driver among
    -- them, each person once (referral_same_person); the shared point is their centre once they reach the quorum.
    with near as (
        select distinct on (c.driver_id) c.driver_id, c.created_at, c.lat, c.lng from private.geocode_contributions c
        where c.key like private.like_literal(v_key) || '@%'
          and sqrt(power((c.lat - p_lat) * 110540.0, 2) + power((c.lng - p_lng) * 111320.0 * cos(radians(p_lat)), 2)) <= v_agree
        order by c.driver_id, c.created_at desc),
    people as (
        select n.* from near n
        where not exists (select 1 from near m where (m.created_at, m.driver_id) < (n.created_at, n.driver_id)
                          and private.referral_same_person(m.driver_id, n.driver_id) is not null))
    select count(*), avg(lat), avg(lng),
           count(*) filter (where private.plan_state(d.trial_until, d.pro_until) = 'subscribed')
      into v_people, v_mid_lat, v_mid_lng, v_paid
      from people p join public.drivers d on d.id = p.driver_id;
    -- Free trial accounts alone are the cheap way to plant an address (Gemini 279 #163): with no subscriber among them
    -- one more person must agree; a subscriber among them keeps the quorum as set.
    if v_people < v_quorum + (case when v_paid = 0 then 1 else 0 end) then return jsonb_build_object('ok', true, 'shared', false); end if;
    select * into v_existing from public.geocode_cache where key = v_cell for update;
    if not found then
        insert into public.geocode_cache (key, points, source)
        values (v_cell, jsonb_build_array(jsonb_build_object('lat', v_mid_lat, 'lng', v_mid_lng)), 'phones')
        on conflict (key) do nothing;
        return jsonb_build_object('ok', true, 'shared', true);
    end if;
    if v_existing.source <> 'phones' or jsonb_array_length(v_existing.points) <> 1 then
        return jsonb_build_object('ok', true, 'shared', false);
    end if;
    -- The votes near each place; the place more people agree on is the shared one.
    -- People, not accounts: a vote counts only if no earlier voter of the same group is the same person.
    with near as (
        select distinct on (c.driver_id) c.driver_id, c.created_at from private.geocode_contributions c where c.key like private.like_literal(v_key) || '@%'
          and sqrt(power((c.lat - v_mid_lat) * 110540.0, 2) + power((c.lng - v_mid_lng) * 111320.0 * cos(radians(v_mid_lat)), 2)) <= v_agree)
    select count(*) into v_new_votes from near n
    where not exists (select 1 from near m where (m.created_at, m.driver_id) < (n.created_at, n.driver_id)
                      and private.referral_same_person(m.driver_id, n.driver_id) is not null);
    with near as (
        select distinct on (c.driver_id) c.driver_id, c.created_at from private.geocode_contributions c where c.key like private.like_literal(v_key) || '@%'
          and sqrt(power((c.lat - (v_existing.points -> 0 ->> 'lat')::double precision) * 110540.0, 2)
                 + power((c.lng - (v_existing.points -> 0 ->> 'lng')::double precision) * 111320.0
                         * cos(radians((v_existing.points -> 0 ->> 'lat')::double precision)), 2)) <= v_agree)
    select count(*) into v_old_votes from near n
    where not exists (select 1 from near m where (m.created_at, m.driver_id) < (n.created_at, n.driver_id)
                      and private.referral_same_person(m.driver_id, n.driver_id) is not null);
    if v_new_votes > v_old_votes then
        update public.geocode_cache set points = jsonb_build_array(jsonb_build_object('lat', v_mid_lat, 'lng', v_mid_lng)),
                                        created_at = now()
        where key = v_cell;
    end if;
    return jsonb_build_object('ok', true, 'shared', true);
end $$;
revoke all on function public.geocode_contribute(text, double precision, double precision, double precision, double precision) from public, anon;
grant execute on function public.geocode_contribute(text, double precision, double precision, double precision, double precision) to authenticated;
