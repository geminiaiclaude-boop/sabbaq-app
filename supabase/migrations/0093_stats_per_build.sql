-- 0093: the statistics one Sabbaq build at a time (owner, 2026-11-17: «في صفحة الإحصائيات اضف تبويبات للنسخ سباق لا
-- تخلط بين إحصائيات النسخ التي قد تشوه مفهومة الإحصائيات»). admin_app_stats and admin_ride_app_stats take the build
-- (p_version) and count its telemetry only, both periods; "builds" lists the period's builds for the tabs. Without
-- p_version each answers exactly as in 0081, so the published admin app reads them as before. Members and sign-in
-- failures carry no build and stay the fleet's.
-- And the fleet overview of «تشخيص الشكاوى» answers in the page's words: device states, the offers' way, the top reasons.
-- And the version report of «الإصدارات» marks the builds the forced update stopped and counts taps and real offers.
-- And a complaint's diagnosis, by support id or from the driver's page, names the driver and where they stopped.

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

-- «نظرة الأسطول (24 ساعة)» in words (owner, 2026-11-17: «حسن عرضها بكل مفهوم وانتاجي»). 0081's answer plus what the
-- page reads first: where every device stands now (its latest heartbeat, not 50 rows), the offers' way from seen to
-- confirmed, and the top reasons offers stop, all from the builds that run so a stopped build does not colour them.
create or replace function public.admin_offer_telemetry_overview(p_since timestamptz default now() - interval '24 hours') returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return jsonb_build_object(
        'since', p_since,
        -- The fleet's tap time from the builds that run; each build's own line in "by_version".
        'response_ms', (select jsonb_build_object(
                'p50', percentile_cont(0.5) within group (order by latency_ms),
                'p90', percentile_cont(0.9) within group (order by latency_ms),
                'samples', count(*))
            from public.offer_telemetry_events
            where occurred_at >= p_since and stage = 'CLICK_RESULT' and latency_ms is not null and private.app_build_runs(app_version)),
        'by_version', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last) from (
                select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                       count(distinct correlation_id) devices,
                       percentile_cont(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p50,
                       percentile_cont(0.9) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p90,
                       count(*) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) samples
                from public.offer_telemetry_events
                where occurred_at >= p_since and app_version is not null
                group by app_version order by count(distinct correlation_id) desc limit 8) v), '[]'::jsonb),
        'funnel', coalesce((select jsonb_agg(jsonb_build_object('stage', stage, 'reason_code', reason_code, 'count', total, 'devices', devices) order by total desc)
            from (select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices
                  from public.offer_telemetry_events where occurred_at >= p_since
                  group by stage, reason_code order by sum(event_count) desc limit 100) f), '[]'::jsonb),
        'devices', coalesce((select jsonb_agg(d order by d.last_seen desc)
            from (select correlation_id, max(occurred_at) last_seen, max(app_version) app_version,
                         max(target_app_version) target_app_version, sum(event_count) events,
                         (array_agg(detail order by occurred_at desc) filter (where stage = 'HEARTBEAT'))[1] last_heartbeat
                  from public.offer_telemetry_events where occurred_at >= p_since
                  group by correlation_id order by max(occurred_at) desc limit 50) d), '[]'::jsonb),
        -- Every device of the period by its latest heartbeat (private.live_state, 0020): watching now, connected with
        -- monitoring off, silent for over 12 minutes; and how many of them have the accessibility service off.
        'states', (select jsonb_build_object(
                'devices', count(*),
                'monitoring', count(*) filter (where private.live_state(h.at, h.detail) = 'monitoring'),
                'online', count(*) filter (where private.live_state(h.at, h.detail) = 'online'),
                'offline', count(*) filter (where private.live_state(h.at, h.detail) in ('offline', 'never')),
                'a11y_off', count(*) filter (where h.detail ~ '(^|,)a11y=0(,|$)'))
            from (select distinct on (correlation_id) correlation_id, received_at at, detail
                  from public.offer_telemetry_events
                  where received_at >= p_since and stage = 'HEARTBEAT' and coalesce(detail, '') not like 'diag:%'
                  order by correlation_id, received_at desc) h),
        -- The offers' way, the builds that run only: seen, matched or refused by the driver's conditions, tapped,
        -- confirmed; reads that failed on a real offer (not a screen that is no offer); taps the gate held back.
        'pipeline', (select jsonb_build_object(
                'offers', coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0),
                'read_misses', coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                    and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0),
                'matched', coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0),
                'rejected', coalesce(sum(event_count) filter (where stage = 'REJECTED'), 0),
                'blocked', coalesce(sum(event_count) filter (where stage = 'GATE_BLOCKED'), 0),
                'taps', coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0),
                'confirmed', coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0),
                'unconfirmed', coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0),
                'drivers', count(distinct ingested_by) filter (where stage = 'OFFER_DETECTED'))
            from public.offer_telemetry_events
            where received_at >= p_since and private.app_build_runs(app_version)),
        -- Why offers stop, the five largest of each kind, with how many devices each touches.
        'reasons', coalesce((select jsonb_agg(r order by r.stage, r.total desc) from (
                select stage, reason_code, total, devices from (
                    select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices,
                           row_number() over (partition by stage order by sum(event_count) desc) n
                    from public.offer_telemetry_events
                    where received_at >= p_since and private.app_build_runs(app_version)
                      and (stage in ('REJECTED', 'GATE_BLOCKED')
                           or (stage = 'OFFER_NOT_PARSED' and coalesce(reason_code, '') not in
                               ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')))
                    group by stage, reason_code) x
                where n <= 5) r), '[]'::jsonb)
    );
end $$;
revoke all on function public.admin_offer_telemetry_overview(timestamptz) from public, anon;
grant execute on function public.admin_offer_telemetry_overview(timestamptz) to authenticated;

-- «الإصدارات والأجهزة (7 أيام)» (owner, 2026-11-17: «حسن عرض بطاقة الإصدارات والاجهزة»): 0052's answer plus what a build
-- is judged by: whether the forced update stopped it, its offers and taps (the accept rate is confirmed of taps, not of
-- matched offers), its last report; the builds that run first, newest first. Every key 0052 had stays as it was.
create or replace function public.admin_version_report(p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'since', p_since,
        'versions', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last, v.last_seen desc) from (
            select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                   count(distinct correlation_id) devices, count(distinct ingested_by) drivers,
                   min(received_at) first_seen, max(received_at) last_seen,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED'), 0) offer_frames,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                   coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0) accepted,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0) unconfirmed,
                   coalesce(sum(event_count) filter (where stage = 'REJECTED'), 0) rejected_by_conditions,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                       and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0) read_misses,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                       and reason_code in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0) other_screens,
                   coalesce(sum(event_count) filter (where stage = 'APP_CRASH'), 0) crashes,
                   coalesce(sum(event_count) filter (where stage = 'PROCESS_EXIT' and reason_code not in ('user_requested', 'user_stopped', 'crash', 'anr', 'exit_self', 'package_updated', 'package_state', 'init_failure')), 0) system_kills,
                   percentile_disc(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p50_ms
            from public.offer_telemetry_events where received_at >= p_since
            group by app_version) v), '[]'::jsonb),
        'exit_reasons', coalesce((select jsonb_agg(e order by e.count desc) from (
            select app_version, reason_code, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage = 'PROCESS_EXIT' group by 1, 2) e), '[]'::jsonb),
        'manufacturers', coalesce((select jsonb_agg(m order by m.devices desc) from (
            select dev.manufacturer, count(*) devices, count(*) filter (where dev.at_risk) at_risk,
                   coalesce(sum(k.kills), 0) system_kills
            from (select correlation_id, max(substring(detail from 'mf=([a-z0-9]+)')) manufacturer,
                         bool_or(detail like '%hib=1%' or detail ~ 'bkt=[rx]') at_risk
                  from public.offer_telemetry_events
                  where received_at >= p_since and stage = 'DEVICE_INFO' and detail is not null
                  group by correlation_id) dev
            left join (select correlation_id, sum(event_count) kills from public.offer_telemetry_events
                       where received_at >= p_since and stage = 'PROCESS_EXIT'
                         and reason_code not in ('user_requested', 'user_stopped', 'crash', 'anr', 'exit_self', 'package_updated', 'package_state', 'init_failure')
                       group by correlation_id) k on k.correlation_id = dev.correlation_id
            group by dev.manufacturer) m), '[]'::jsonb));
end $$;
revoke all on function public.admin_version_report(timestamptz) from public, anon;
grant execute on function public.admin_version_report(timestamptz) to authenticated;

-- «تشخيص الشكاوى» names the driver (owner, 2026-11-17: «عند بحث بمعرفة الدعم او السايق الإدارة لا تعرف السايق لوحة
-- الإدارة تعرض فقط سطر عام»). Both searches answer who the driver is: name, phone, account status and plan, the device's
-- build and last report, and where the driver stopped (admin_driver_journey, 0092), so the verdict is the driver's own.
create or replace function private.admin_driver_card(p_driver uuid) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object('id', d.id, 'name', d.full_name, 'phone', d.phone, 'status', d.status::text,
               'plan', private.plan_state(d.trial_until, d.pro_until), 'trial_until', d.trial_until, 'pro_until', d.pro_until,
               'journey', public.admin_driver_journey(d.id))
    from public.drivers d where d.id = p_driver
$$;
revoke all on function private.admin_driver_card(uuid) from public, anon, authenticated;

create or replace function public.admin_offer_telemetry(p_correlation_id text, p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare result jsonb; v_driver uuid; v_seen timestamptz; v_build text;
begin
    perform public.require_admin();
    if p_correlation_id is null or p_correlation_id !~ '^[a-f0-9]{16,64}$' then raise exception 'invalid_correlation_id' using errcode = '22023'; end if;
    -- The account this device reported for last, its build and when; a device seen in no period is still named.
    select ingested_by into v_driver from public.offer_telemetry_events
        where correlation_id = p_correlation_id and ingested_by is not null order by received_at desc limit 1;
    select max(received_at), (array_agg(app_version order by received_at desc))[1] into v_seen, v_build
        from public.offer_telemetry_events where correlation_id = p_correlation_id;
    select jsonb_build_object(
        'correlation_id', p_correlation_id,
        'driver', case when v_driver is not null then private.admin_driver_card(v_driver) end,
        'device_seen', v_seen,
        'device_build', v_build,
        'events', coalesce((select jsonb_agg(to_jsonb(e) - 'event_id' - 'correlation_id' - 'ingested_by' order by e.occurred_at desc)
            from (select * from public.offer_telemetry_events where correlation_id = p_correlation_id and occurred_at >= p_since
                  order by occurred_at desc limit 500) e), '[]'::jsonb),
        'funnel', coalesce((select jsonb_agg(jsonb_build_object('stage', stage, 'reason_code', reason_code, 'count', total, 'last_at', last_at, 'detail', detail) order by total desc)
            from (select stage, reason_code, sum(event_count) total, max(occurred_at) last_at,
                         (array_agg(detail order by occurred_at desc) filter (where detail is not null))[1] detail
                  from public.offer_telemetry_events where correlation_id = p_correlation_id and occurred_at >= p_since
                  group by stage, reason_code) f), '[]'::jsonb),
        'cohorts', coalesce((select jsonb_agg(jsonb_build_object('app_id', app_id, 'app_version', app_version, 'android_api', android_api, 'target_app_version', target_app_version, 'count', total) order by total desc)
            from (select app_id, app_version, android_api, target_app_version, sum(event_count) total
                  from public.offer_telemetry_events where correlation_id = p_correlation_id and occurred_at >= p_since
                  group by app_id, app_version, android_api, target_app_version) c), '[]'::jsonb)
    ) into result;
    return result;
end $$;
revoke all on function public.admin_offer_telemetry(text, timestamptz) from public, anon;
grant execute on function public.admin_offer_telemetry(text, timestamptz) to authenticated;

create or replace function public.admin_offer_telemetry_for_driver(p_driver uuid, p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_correlation text;
begin
    perform public.require_admin();
    if p_driver is null then raise exception 'invalid_driver' using errcode = '22023'; end if;
    select correlation_id into v_correlation from public.offer_telemetry_events
        where ingested_by = p_driver and occurred_at >= p_since order by occurred_at desc limit 1;
    if v_correlation is null then
        return jsonb_build_object('driver_has_telemetry', false, 'driver', private.admin_driver_card(p_driver),
            'events', '[]'::jsonb, 'funnel', '[]'::jsonb, 'cohorts', '[]'::jsonb);
    end if;
    -- The driver asked for, even when the device last reported for another account.
    return public.admin_offer_telemetry(v_correlation, p_since)
        || jsonb_build_object('driver_has_telemetry', true, 'driver', private.admin_driver_card(p_driver));
end $$;
revoke all on function public.admin_offer_telemetry_for_driver(uuid, timestamptz) from public, anon;
grant execute on function public.admin_offer_telemetry_for_driver(uuid, timestamptz) to authenticated;
