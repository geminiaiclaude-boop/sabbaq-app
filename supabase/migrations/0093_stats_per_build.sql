-- 0093: the statistics one Sabbaq build at a time (owner, 2026-11-17: «في صفحة الإحصائيات اضف تبويبات للنسخ سباق لا
-- تخلط بين إحصائيات النسخ التي قد تشوه مفهومة الإحصائيات»). admin_app_stats and admin_ride_app_stats take the build
-- (p_version) and count its telemetry only, both periods; "builds" lists the period's builds for the tabs. Without
-- p_version each answers exactly as in 0081, so the published admin app reads them as before. Members and sign-in
-- failures carry no build and stay the fleet's.

drop function if exists public.admin_ride_app_stats(int);
drop function if exists public.admin_app_stats(int);

create or replace function public.admin_ride_app_stats(p_days int default 7, p_version text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_days int := least(greatest(coalesce(p_days, 7), 1), 30);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    perform public.require_admin();
    return (
        with latest as (
            -- Each driver's newest installed-apps report in the period.
            select distinct on (ingested_by) ingested_by, detail
            from public.offer_telemetry_events
            where stage = 'DEVICE_INFO' and reason_code = 'ride_apps' and received_at >= v_since and ingested_by is not null
              and (p_version is null or app_version = p_version)
            order by ingested_by, received_at desc),
        apps as (
            select l.ingested_by, p.provider,
                   coalesce(substring(l.detail from '(?:^|,)' || p.k || '=([012])'), '0') state,
                   substring(l.detail from '(?:^|,)' || p.k || '=1:([a-z0-9.]+)') version
            from latest l cross join (values ('jeeny', 'j'), ('bolt', 'b'), ('petra', 'p')) p(provider, k)),
        ev as materialized (
            select provider, ingested_by, app_version, private.app_build_runs(app_version) running, stage, reason_code, event_count
            from public.offer_telemetry_events
            where received_at >= v_since and ingested_by is not null and provider in ('jeeny', 'bolt', 'petra')
              and (p_version is null or app_version = p_version)
              and stage in ('OFFER_DETECTED', 'CLICK_RESULT', 'CONFIRMATION_CONFIRMED')),
        used as (
            select provider, ingested_by,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                   coalesce(sum(event_count) filter (where running and stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps_running,
                   coalesce(sum(event_count) filter (where running and stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed_running
            from ev group by provider, ingested_by),
        paying as (
            select id from public.drivers where pro_until > now()),
        per as (
            select p.provider,
                   (select count(*) from apps a where a.provider = p.provider and a.state = '1') installed,
                   (select count(*) from apps a where a.provider = p.provider and a.state = '2') unreadable,
                   (select count(*) from apps a join paying y on y.id = a.ingested_by where a.provider = p.provider and a.state = '1') installed_paying,
                   (select count(*) from used u where u.provider = p.provider and u.offers > 0) seeing_offers,
                   (select count(*) from used u join paying y on y.id = u.ingested_by where u.provider = p.provider and u.offers > 0) seeing_paying,
                   (select coalesce(sum(u.offers), 0) from used u where u.provider = p.provider) offers,
                   (select coalesce(sum(u.taps), 0) from used u where u.provider = p.provider) taps,
                   (select coalesce(sum(u.confirmed), 0) from used u where u.provider = p.provider) confirmed,
                   (select coalesce(sum(u.taps_running), 0) from used u where u.provider = p.provider) taps_running,
                   (select coalesce(sum(u.confirmed_running), 0) from used u where u.provider = p.provider) confirmed_running,
                   (select coalesce(jsonb_agg(b order by b.running desc, b.code desc nulls last), '[]'::jsonb) from (
                        select e.app_version, private.app_code_of(e.app_version) code, bool_or(e.running) running,
                               coalesce(sum(e.event_count) filter (where e.stage = 'CLICK_RESULT' and e.reason_code not like 'not\_dispatched%'), 0) taps,
                               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed
                        from ev e where e.provider = p.provider and e.app_version is not null
                        group by e.app_version having count(*) filter (where e.stage = 'CLICK_RESULT') > 0
                        order by 2 desc nulls last limit 4) b) builds,
                   (select coalesce(jsonb_agg(v order by v.drivers desc), '[]'::jsonb) from (
                        select a.version, count(*) drivers from apps a where a.provider = p.provider and a.state = '1' and a.version is not null
                        group by a.version order by 2 desc limit 4) v) versions
            from (values ('jeeny'), ('bolt'), ('petra')) p(provider))
        select jsonb_build_object(
            'days', v_days,
            'version', p_version,
            'reporting', (select count(*) from latest),
            'active', (select count(distinct ingested_by) from public.offer_telemetry_events
                       where received_at >= v_since and stage = 'HEARTBEAT' and ingested_by is not null
                         and (p_version is null or app_version = p_version)),
            'apps', (select jsonb_agg(to_jsonb(per) order by per.provider) from per),
            -- Drivers with two or three of the apps, for the «one driver, several apps» side.
            'multi', (select count(*) from (select ingested_by from apps where state = '1' group by 1 having count(*) >= 2) m))
    );
end $$;
revoke all on function public.admin_ride_app_stats(int, text) from public, anon;
grant execute on function public.admin_ride_app_stats(int, text) to authenticated;

create or replace function public.admin_app_stats(p_days int default 7, p_version text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_days int := least(greatest(coalesce(p_days, 7), 1), 30);
    v_since timestamptz := now() - make_interval(days => v_days);
    v_before timestamptz := now() - make_interval(days => 2 * v_days);
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return (
        with ev as materialized (
            select received_at, (received_at at time zone 'Asia/Riyadh')::date as day, stage, reason_code, detail, event_count,
                   latency_ms, correlation_id, ingested_by, app_version, provider, target_app_version
            from public.offer_telemetry_events
            where received_at >= v_before and (p_version is null or app_version = p_version)),
        per as (
            select received_at >= v_since as is_current, day,
                   count(distinct correlation_id) filter (where stage = 'HEARTBEAT') devices,
                   count(distinct ingested_by) filter (where stage = 'HEARTBEAT' and detail ~ '(^|,)act=1(,|$)') monitoring,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                   coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0) matched,
                   coalesce(sum(event_count) filter (where stage = 'REJECTED'), 0) rejected,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0) unconfirmed,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                       and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0) read_misses,
                   coalesce(sum(event_count) filter (where stage = 'APP_CRASH'), 0) crashes,
                   coalesce(sum(event_count) filter (where stage = 'PROCESS_EXIT' and reason_code not in
                       ('user_requested', 'user_stopped', 'crash', 'anr', 'exit_self', 'package_updated', 'package_state', 'init_failure')), 0) kills,
                   coalesce(sum(event_count) filter (where stage = 'PROCESS_EXIT' and reason_code = 'anr'), 0) freezes,
                   percentile_disc(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p50,
                   percentile_disc(0.9) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p90
            from ev group by grouping sets ((received_at >= v_since, day), (received_at >= v_since))),
        totals as (
            select is_current, devices, monitoring, offers, matched, rejected, taps, confirmed, unconfirmed, read_misses, crashes, kills, freezes, tap_p50, tap_p90
            from per where day is null)
        select jsonb_build_object(
            'days', v_days,
            'version', p_version,
            -- Every Sabbaq build of the period, for the tabs: always the whole fleet's list, whichever build is shown.
            'builds', coalesce((select jsonb_agg(b order by b.running desc, b.code desc nulls last, b.devices desc) from (
                select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                       count(distinct correlation_id) filter (where stage = 'HEARTBEAT') devices
                from public.offer_telemetry_events
                where received_at >= v_since and app_version is not null
                group by app_version
                having count(*) filter (where stage in ('HEARTBEAT', 'OFFER_DETECTED', 'CLICK_RESULT')) > 0
                order by 4 desc limit 8) b), '[]'::jsonb),
            'current', (select to_jsonb(t) - 'is_current' from totals t where t.is_current),
            'previous', (select to_jsonb(t) - 'is_current' from totals t where not t.is_current),
            'daily', coalesce((select jsonb_agg(to_jsonb(p) - 'is_current' order by p.day) from per p where p.is_current and p.day is not null), '[]'::jsonb),
            -- Each Sabbaq build's efficiency in the period (0080, owner 2026-11-12: «اجعل إحصائيات حسب إصدار النسخة»):
            -- one total mixed the build the forced update stopped with the ones that run. [running] = at or above the
            -- forced minimum (app_code_of, 0076); a name without a stamp counts as running.
            'by_version', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last, v.devices desc) from (
                select app_version, private.app_code_of(app_version) code,
                       private.app_build_runs(app_version) running,
                       count(distinct correlation_id) filter (where stage = 'HEARTBEAT') devices,
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                       coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                           and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0) read_misses,
                       coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                       coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                       percentile_disc(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p50
                from ev where received_at >= v_since and app_version is not null
                group by app_version
                having count(*) filter (where stage in ('HEARTBEAT', 'OFFER_DETECTED', 'CLICK_RESULT')) > 0
                order by 4 desc limit 8) v), '[]'::jsonb),
            'versions', coalesce((select jsonb_agg(v order by v.devices desc) from (
                select app_version, count(distinct correlation_id) devices from ev
                where received_at >= now() - interval '24 hours' and stage = 'HEARTBEAT' and app_version is not null
                group by app_version order by 2 desc limit 6) v), '[]'::jsonb),
            -- Each ride-app version's taps and confirmations over 48 hours: a new version that breaks accepting
            -- (Jeeny 24.1.0, 2026-11-08: 29 taps, none confirmed) shows here within the hour, not from complaints.
            -- Only the builds that run (0081): the stopped build's misses made Jeeny 24.1.0 look broken.
            'ride_versions', coalesce((select jsonb_agg(r order by r.first_seen desc) from (
                select provider, target_app_version, min(received_at) first_seen, count(distinct ingested_by) drivers,
                       coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                       coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed
                from ev where received_at >= now() - interval '48 hours' and target_app_version is not null
                  and provider in ('jeeny', 'bolt', 'petra')
                  and (p_version is not null or private.app_build_runs(app_version))
                group by provider, target_app_version having count(*) filter (where stage = 'CLICK_RESULT') > 0
                order by min(received_at) desc limit 12) r), '[]'::jsonb),
            -- Screen profiles (schema 5): how each one did on the phones ("pf:<live|block|agree|differ>:<id>").
            'profiles', coalesce((select jsonb_agg(f order by f.n desc) from (
                select split_part(reason_code, ':', 3) id, split_part(reason_code, ':', 2) outcome, sum(event_count) n,
                       count(distinct ingested_by) drivers
                from ev where received_at >= v_since and stage = 'ACCEPT_LEARNED' and reason_code like 'pf:%'
                group by 1, 2 order by 3 desc limit 40) f), '[]'::jsonb),
            'members', jsonb_build_object(
                'new', (select count(*) from public.drivers where created_at >= v_since),
                'new_before', (select count(*) from public.drivers where created_at >= v_before and created_at < v_since),
                'subscribed', (select count(*) from public.drivers where pro_until > now()),
                'trial', (select count(*) from public.drivers where trial_until > now() and (pro_until is null or pro_until <= now()))),
            'login_failures', jsonb_build_object(
                'current', (select count(*) from private.login_failures where at >= v_since),
                'previous', (select count(*) from private.login_failures where at >= v_before and at < v_since))
        ) from (select 1) one
    );
end $$;
revoke all on function public.admin_app_stats(int, text) from public, anon;
grant execute on function public.admin_app_stats(int, text) to authenticated;
