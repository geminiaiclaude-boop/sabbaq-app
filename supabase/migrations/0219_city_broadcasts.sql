-- The administration speaks to one city (owner 2026-12-06: «بث تنبيهات الطريق من قبل الادارة للسائقين حسب المدينة»).
-- 1. A road alert the administration places: a pin in a city like a driver's report, marked «من الإدارة», with its own
--    lifetime; it wakes the city's listeners as a driver's report does. Published phones show it as any report.
-- 2. A notification to the drivers of a city: the group «city:<id>» beside the existing groups, so its count, its one
--    send per client id, its scheduling and its checks are the ones every group already has. A driver's city is the one
--    their phone last reported (DEVICE_INFO region, the city map pack's id, 14 days), never a position.

-- 1. Road alerts placed by the administration.
alter table public.road_alerts alter column reporter_id drop not null;
alter table public.road_alerts add column if not exists by_admin boolean not null default false;
do $$
begin
    if not exists (select 1 from pg_constraint where conname = 'road_alerts_reporter_or_admin') then
        alter table public.road_alerts add constraint road_alerts_reporter_or_admin check (reporter_id is not null or by_admin);
    end if;
end $$;

create or replace function private.road_alert_json(a public.road_alerts, p_uid uuid) returns jsonb
language sql stable set search_path = pg_catalog, public as $$
    select jsonb_build_object('id', a.id, 'category', a.category, 'lat', a.lat, 'lng', a.lng, 'place_name', a.place_name,
        'note', a.note, 'still_there_count', a.still_there_count, 'gone_count', a.gone_count, 'status', a.status,
        'created_at', a.created_at, 'expires_at', a.expires_at, 'mine', coalesce(a.reporter_id = p_uid, false),
        'by_admin', a.by_admin,
        'my_vote', (select v.vote from private.road_alert_votes v where v.alert_id = a.id and v.driver_id = p_uid));
$$;
revoke all on function private.road_alert_json(public.road_alerts, uuid) from public, anon, authenticated;

-- 0163's report, the one change: a driver's report beside the administration's (no reporter) is that driver's «still
-- there» on it, as beside another driver's (the comparison with no reporter was unknown, so no vote was counted).
create or replace function public.create_road_alert(p_category text, p_lat double precision, p_lng double precision,
                                                   p_place_name text, p_note text, p_city text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := private.road_alerts_caller();
    v_today integer;
    v_alert public.road_alerts;
    -- Reports of the same kind this close are one checkpoint (audit 31-10); 0 turns the merge off, from app_config.
    v_merge_m double precision := greatest(0, least(2000, coalesce((select (value ->> 'merge_m')::double precision
        from public.app_config where key = 'road_alerts'), 250)));
    v_old text;
begin
    if p_category not in ('police', 'checkpoint') then raise exception 'invalid_category' using errcode = '22023'; end if;
    if p_lat is null or p_lng is null or p_lat not between -90 and 90 or p_lng not between -180 and 180 then
        raise exception 'invalid_point' using errcode = '22023';
    end if;
    if p_city is null or p_city !~ '^[a-z0-9_-]{1,40}$' then raise exception 'invalid_city' using errcode = '22023'; end if;
    -- An abuse cap, not a quota a driver meets in a shift: 20 reports a day.
    perform pg_advisory_xact_lock(hashtext('road_alert_create:' || v_uid::text));
    select count(*) into v_today from public.road_alerts where reporter_id = v_uid and created_at > now() - interval '1 day';
    if v_today >= 20 then raise exception 'daily_cap' using errcode = '54000'; end if;
    select * into v_alert from public.road_alerts a
     where a.city = p_city and a.category = p_category and a.status = 'active' and a.expires_at > now() and v_merge_m > 0
       and sqrt(power((a.lat - p_lat) * 110540.0, 2) + power((a.lng - p_lng) * 111320.0 * cos(radians(p_lat)), 2)) <= v_merge_m
     order by a.created_at desc limit 1 for update;
    if found then
        select vote into v_old from private.road_alert_votes where alert_id = v_alert.id and driver_id = v_uid;
        if v_alert.reporter_id is distinct from v_uid and v_old is null
           and exists (select 1 from private.road_alert_listeners l where l.driver_id = v_uid and l.city = v_alert.city and l.active
                       and l.updated_at > now() - interval '7 days' and l.city_since <= v_alert.created_at) then
            insert into private.road_alert_votes (alert_id, driver_id, vote) values (v_alert.id, v_uid, 'still_there')
            on conflict (alert_id, driver_id) do nothing;
            update public.road_alerts a set
                still_there_count = (select count(*) from private.road_alert_votes v where v.alert_id = a.id and v.vote = 'still_there'),
                gone_count = (select count(*) from private.road_alert_votes v where v.alert_id = a.id and v.vote = 'gone'),
                expires_at = case when v_old is null then greatest(a.expires_at, now() + private.road_alerts_ttl()) else a.expires_at end
             where a.id = v_alert.id returning * into v_alert;
        end if;
        return private.road_alert_json(v_alert, v_uid) || jsonb_build_object('merged', true);
    end if;
    insert into public.road_alerts (reporter_id, city, category, lat, lng, place_name, note, expires_at)
    values (v_uid, p_city, p_category, p_lat, p_lng, nullif(left(btrim(coalesce(p_place_name, '')), 80), ''),
            nullif(left(btrim(coalesce(p_note, '')), 140), ''), now() + private.road_alerts_ttl())
    returning * into v_alert;
    insert into public.push_queue (driver_id, reason)
    select l.driver_id, 'road_alert' from private.road_alert_listeners l
     where l.city = p_city and l.active and l.driver_id <> v_uid and l.updated_at > now() - interval '7 days';
    perform private.push_kick();
    return private.road_alert_json(v_alert, v_uid);
end $$;

-- The administration's alert: a full administrator, a city id, a pin, 1 to 24 hours. Every listener of the city is
-- woken; each phone alerts within its own distance, as for a driver's report.
create or replace function public.admin_create_road_alert(p_city text, p_category text, p_lat double precision, p_lng double precision,
                                                         p_place_name text, p_note text, p_hours integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_alert public.road_alerts; v_woken integer;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    if p_category not in ('police', 'checkpoint') then raise exception 'invalid_category' using errcode = '22023'; end if;
    if p_lat is null or p_lng is null or p_lat not between -90 and 90 or p_lng not between -180 and 180 then
        raise exception 'invalid_point' using errcode = '22023';
    end if;
    if p_city is null or p_city !~ '^[a-z0-9_-]{1,40}$' then raise exception 'invalid_city' using errcode = '22023'; end if;
    if p_hours is null or p_hours not between 1 and 24 then raise exception 'invalid_hours' using errcode = '22023'; end if;
    insert into public.road_alerts (reporter_id, by_admin, city, category, lat, lng, place_name, note, expires_at)
    values (null, true, p_city, p_category, p_lat, p_lng, nullif(left(btrim(coalesce(p_place_name, '')), 80), ''),
            nullif(left(btrim(coalesce(p_note, '')), 140), ''), now() + make_interval(hours => p_hours))
    returning * into v_alert;
    insert into public.push_queue (driver_id, reason)
    select l.driver_id, 'road_alert' from private.road_alert_listeners l
     where l.city = p_city and l.active and l.updated_at > now() - interval '7 days';
    get diagnostics v_woken = row_count;
    perform private.push_kick();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'create_road_alert', v_alert.id::text,
            jsonb_build_object('city', p_city, 'category', p_category, 'hours', p_hours, 'listeners', v_woken));
    return jsonb_build_object('ok', true, 'id', v_alert.id, 'listeners', v_woken);
end $$;
revoke all on function public.admin_create_road_alert(text, text, double precision, double precision, text, text, integer) from public, anon;
grant execute on function public.admin_create_road_alert(text, text, double precision, double precision, text, text, integer) to authenticated;

-- The administration's list says which alerts are its own.
create or replace function public.admin_road_alerts(p_city text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'settings', coalesce((select value from public.app_config where key = 'road_alerts'), '{}'::jsonb),
        'listeners', (select count(*) from private.road_alert_listeners where active and updated_at > now() - interval '7 days'),
        'alerts', coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'city', a.city, 'category', a.category, 'lat', a.lat,
                    'lng', a.lng, 'place_name', a.place_name, 'note', a.note, 'still_there_count', a.still_there_count,
                    'gone_count', a.gone_count, 'status', a.status, 'created_at', a.created_at, 'expires_at', a.expires_at,
                    'reporter', a.reporter_id, 'by_admin', a.by_admin) order by a.created_at desc)
                from (select * from public.road_alerts where (p_city is null or city = p_city)
                       order by created_at desc limit 300) a), '[]'::jsonb));
end $$;

-- 2. The drivers of a city: the city their phone last reported in 14 days.
create or replace function private.drivers_in_city(p_city text) returns setof uuid
language sql stable security definer set search_path = pg_catalog, public as $$
    select r.driver from (
        select distinct on (e.ingested_by) e.ingested_by driver, substring(e.detail from 'city=([a-z0-9_-]+)') city
          from public.offer_telemetry_events e
         where e.stage = 'DEVICE_INFO' and e.reason_code = 'region' and e.received_at > now() - interval '14 days'
           and e.ingested_by is not null
         order by e.ingested_by, e.received_at desc) r
     where r.city = p_city
$$;
revoke all on function private.drivers_in_city(text) from public, anon, authenticated;

-- The cities the administration can write to, with how many drivers each holds now.
create or replace function public.admin_driver_cities() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return coalesce((select jsonb_agg(jsonb_build_object('city', c.city, 'drivers', c.n) order by c.n desc, c.city)
        from (select r.city, count(*) n from (
                select distinct on (e.ingested_by) e.ingested_by, substring(e.detail from 'city=([a-z0-9_-]+)') city
                  from public.offer_telemetry_events e
                 where e.stage = 'DEVICE_INFO' and e.reason_code = 'region' and e.received_at > now() - interval '14 days'
                   and e.ingested_by is not null
                 order by e.ingested_by, e.received_at desc) r
              join public.drivers d on d.id = r.ingested_by
             where r.city is not null and r.city <> 'unknown' and d.status not in ('banned', 'rejected')
             group by r.city) c), '[]'::jsonb);
end $$;
revoke all on function public.admin_driver_cities() from public, anon;
grant execute on function public.admin_driver_cities() to authenticated;

-- The group «city:<id>» beside the others; suspended and blocked accounts are left out as in every group.
create or replace function private.segment_drivers(p_segment text) returns setof uuid
language sql stable security definer set search_path = pg_catalog, public as $$
    select r.id from private.admin_driver_rows() r
    where case
        when p_segment = 'trial' then r.plan = 'trial'
        when p_segment = 'subscribed' then r.plan = 'subscribed'
        when p_segment = 'expired' then r.plan = 'expired'
        when p_segment = 'none' then r.plan = 'none'
        when p_segment = 'expiring' then r.plan in ('subscribed', 'trial')
            and greatest(coalesce(r.pro_until, '-infinity'), coalesce(r.trial_until, '-infinity')) <= now() + interval '3 days'
        when p_segment = 'monitoring' then r.live = 'monitoring'
        when p_segment = 'offline' then r.live in ('offline', 'never')
        when p_segment ~ '^city:[a-z0-9_-]{1,40}$' then r.id in (select private.drivers_in_city(substr(p_segment, 6)))
        else false end
      and r.status not in ('banned', 'rejected') and not private.account_blocked(r.id)
$$;
revoke all on function private.segment_drivers(text) from public, anon, authenticated;

-- Every function that checks a group name accepts «city:<id>» too, rewritten in place from the definitions as they stand
-- (0150's way: each holds the list once and keeps the rest of its body).
do $$
declare
    fn text;
    o oid;
    def text;
    changed integer;
    old_check constant text := $q$p_segment not in ('trial', 'subscribed', 'expired', 'none', 'expiring', 'monitoring', 'offline')$q$;
    new_check constant text := $q$(p_segment not in ('trial', 'subscribed', 'expired', 'none', 'expiring', 'monitoring', 'offline') and coalesce(p_segment, '') !~ '^city:[a-z0-9_-]{1,40}$')$q$;
begin
    foreach fn in array array['public.admin_segment_count', 'public.admin_notify_segment', 'private.segment_notification_error'] loop
        changed := 0;
        for o in select p.oid from pg_proc p join pg_namespace n on n.oid = p.pronamespace
                  where n.nspname = split_part(fn, '.', 1) and p.proname = split_part(fn, '.', 2) loop
            def := pg_get_functiondef(o);
            if position(old_check in def) > 0 then
                execute replace(def, old_check, new_check);
                changed := changed + 1;
            end if;
        end loop;
        if changed = 0 then raise exception '0219: no group check found in %', fn; end if;
    end loop;
end $$;
