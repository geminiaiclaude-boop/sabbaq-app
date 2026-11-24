-- 0120 (owner, 2026-11-22): the shared address cache was empty in production (0 rows): geocode_resolve writes only
-- Google's paid answers, Google is off, and what each phone finds with its free lookups (the phone's geocoder, Photon,
-- Nominatim) stayed on that phone. Now a phone shares an unambiguous free answer (one point, inside its ±1° region),
-- and the server serves it to every driver through geocode_resolve once two different drivers placed the same address,
-- in the same half-degree cell, within the agreement distance of each other: one phone alone (a wrong guess, or a
-- forged one) never reaches anyone else. Same key and cell as geocode_resolve, the same block and plan checks, a daily
-- cap per driver, a switch in app_config, and the same 90-day expiry as Google's answers. A paid or manual answer is
-- never overwritten. Older phones do not call it and are unaffected.

alter table public.geocode_cache drop constraint if exists geocode_cache_source_check;
alter table public.geocode_cache add constraint geocode_cache_source_check check (source in ('google', 'manual', 'phones'));

-- One vote per driver per address and cell: the latest point this driver's phone found for it.
create table if not exists private.geocode_contributions (
    key        text not null check (char_length(key) between 1 and 240),
    driver_id  uuid not null references auth.users (id) on delete cascade,
    lat        double precision not null check (lat between -90 and 90),
    lng        double precision not null check (lng between -180 and 180),
    created_at timestamptz not null default now(),
    primary key (key, driver_id)
);
alter table private.geocode_contributions enable row level security;
revoke all on private.geocode_contributions from public, anon, authenticated;
create index if not exists geocode_contributions_driver_day on private.geocode_contributions (driver_id, created_at);

-- The switch and the two limits, from app_config, with their defaults when unset or not of the right type.
create or replace function private.geocode_share_setting(p_key text, p_default numeric) returns numeric
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce((select case when jsonb_typeof(c.value) = 'number' then (c.value #>> '{}')::numeric
                                 when jsonb_typeof(c.value) = 'boolean' then case when (c.value #>> '{}')::boolean then 1 else 0 end end
                     from public.app_config c where c.key = p_key), p_default)
$$;
revoke all on function private.geocode_share_setting(text, numeric) from public, anon, authenticated;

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
    v_other record;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'not_eligible'); end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        return jsonb_build_object('ok', false, 'error', 'not_eligible');
    end if;
    if private.geocode_share_setting('geocode_share', 1) = 0 then return jsonb_build_object('ok', false, 'error', 'disabled'); end if;
    if p_text is null or char_length(btrim(p_text)) not between 1 and 300 or char_length(coalesce(v_key, '')) not between 1 and 200
       or p_lat is null or p_lng is null or p_near_lat is null or p_near_lng is null
       or p_lat not between -90 and 90 or p_lng not between -180 and 180
       or p_near_lat not between -90 and 90 or p_near_lng not between -180 and 180
       -- The phone keeps only answers within a degree of the driver; nothing farther is shared.
       or abs(p_lat - p_near_lat) > 1 or abs(p_lng - p_near_lng) > 1 then
        return jsonb_build_object('ok', false, 'error', 'invalid');
    end if;
    if (select count(*) from private.geocode_contributions c where c.driver_id = v_uid and c.created_at >= current_date)
       >= private.geocode_share_setting('geocode_share_daily_cap', 300) then
        return jsonb_build_object('ok', false, 'error', 'cap');
    end if;
    -- The cell exactly as geocode_resolve builds it from the rounded position the phone sends there.
    v_lat := round(p_near_lat * 2) / 2.0;
    v_lng := round(p_near_lng * 2) / 2.0;
    v_cell := v_key || '@' || v_lat || ',' || v_lng;
    insert into private.geocode_contributions (key, driver_id, lat, lng)
    values (v_cell, v_uid, p_lat, p_lng)
    on conflict (key, driver_id) do update set lat = excluded.lat, lng = excluded.lng, created_at = now();
    -- Another driver's phone that placed the same address within the agreement distance: the address is shared.
    select c.lat, c.lng into v_other from private.geocode_contributions c
    where c.key = v_cell and c.driver_id <> v_uid
      and sqrt(power((c.lat - p_lat) * 110540.0, 2) + power((c.lng - p_lng) * 111320.0 * cos(radians(p_lat)), 2)) <= v_agree
    order by c.created_at desc limit 1;
    if not found then return jsonb_build_object('ok', true, 'shared', false); end if;
    insert into public.geocode_cache (key, points, source)
    values (v_cell, jsonb_build_array(jsonb_build_object('lat', (p_lat + v_other.lat) / 2, 'lng', (p_lng + v_other.lng) / 2)), 'phones')
    on conflict (key) do nothing;
    return jsonb_build_object('ok', true, 'shared', true);
end $$;
revoke all on function public.geocode_contribute(text, double precision, double precision, double precision, double precision) from public, anon;
grant execute on function public.geocode_contribute(text, double precision, double precision, double precision, double precision) to authenticated;

-- 0112's daily purge, with the phones' answers expiring as Google's do and their votes after 90 days.
create or replace function public.purge_geocode_cache() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_count integer;
begin
    delete from public.geocode_cache where (points = '[]'::jsonb and created_at < now() - interval '30 days')
        or (source in ('google', 'phones') and coalesce(last_hit_at, created_at) < now() - interval '90 days');
    get diagnostics v_count = row_count;
    delete from private.geocode_usage where day < current_date - 90;
    delete from private.places_cells where created_at < now() - interval '30 days';
    delete from private.geocode_contributions where created_at < now() - interval '90 days';
    return v_count;
end;
$$;

-- «Forget this address» (0112) also forgets the phones' votes for it: a wrong shared point the administration removes
-- does not come back from the same two votes.
create or replace function public.admin_geocode_forget(p_text text) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_key text := private.geocode_fold(p_text); v_like text; v_found boolean;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    v_like := replace(replace(v_key, '%', '\%'), '_', '\_') || '@%';
    delete from public.geocode_cache where key = v_key or key like v_like;
    v_found := found;
    delete from private.geocode_contributions where key like v_like;
    return v_found;
end;
$$;
revoke all on function public.admin_geocode_forget(text) from public, anon;
grant execute on function public.admin_geocode_forget(text) to authenticated;
