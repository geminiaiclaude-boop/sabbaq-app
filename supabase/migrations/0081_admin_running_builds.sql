-- 0081: the whole administration separates Sabbaq builds (owner, 2026-11-12: «جميع لوحة الإدارة تفصل بين الاصدار
-- راجع لوحة الإدارة كاملة»). Every rate the administration reads, or the guard acts on, counts only the builds that run
-- (at or above the forced minimum, private.app_build_runs); the stopped build's numbers are shown on their own line.
--
-- The engine policy guard rolled back policy v1 on 2026-11-12 «guard:read 71% vs 89%» when the true read rates were
-- 96% and 99%, and every miss in the window was a screen that is not an offer: the 200 cap scaled a busy driver's offers
-- down to 200 and left their misses whole, and Jeeny's home, trip and cancel screens counted as failed reads. One weight
-- per driver now scales every stage alike (no stage over 200, the ratio kept), and only real offer misses count.

create or replace function private.app_build_runs(p_name text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(private.app_code_of(p_name), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
$$;
revoke all on function private.app_build_runs(text) from public, anon, authenticated;

create or replace function private.engine_policy_rows(p_hours integer) returns table (
    tag text, driver uuid, offers numeric, misses numeric, accepted numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    with raw as (
        select coalesce(nullif(e.config_version, ''), 'ep0') as tag, e.ingested_by as driver,
               coalesce(sum(e.event_count) filter (where e.stage = 'OFFER_DETECTED'), 0) as offers,
               coalesce(sum(e.event_count) filter (where e.stage = 'OFFER_NOT_PARSED'
                   and coalesce(e.reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0) as misses,
               coalesce(sum(e.event_count) filter (where e.stage = 'DECISION_ACCEPTED'), 0) as accepted,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_CONFIRMED'), 0) as confirmed,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_TIMEOUT'), 0) as unconfirmed
        from public.offer_telemetry_events e
        join public.drivers d on d.id = e.ingested_by and d.status = 'active'
             and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')
        where e.received_at > now() - make_interval(hours => p_hours)
          and e.stage in ('OFFER_DETECTED', 'OFFER_NOT_PARSED', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT')
          and private.app_build_runs(e.app_version)
        group by 1, 2
    ), real as (
        select r.* from raw r
        left join public.engine_policies p on r.tag = 'ep' || p.version
        where r.tag = 'ep0'
           or (p.version is not null and (p.status not in ('pilot', 'rollout') or private.engine_policy_serves(p, r.driver)))
    ), weight as (
        -- One factor per driver for every stage: their largest stage over all tags is at most 200.
        select driver, least(1, 200 / nullif(greatest(sum(offers), sum(misses), sum(accepted), sum(confirmed), sum(unconfirmed)), 0)) w
        from real group by driver
    )
    select r.tag, r.driver, r.offers * coalesce(w.w, 0), r.misses * coalesce(w.w, 0), r.accepted * coalesce(w.w, 0),
           r.confirmed * coalesce(w.w, 0), r.unconfirmed * coalesce(w.w, 0)
    from real r join weight w using (driver)
$$;
revoke all on function private.engine_policy_rows(integer) from public, anon, authenticated;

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
                  group by correlation_id order by max(occurred_at) desc limit 50) d), '[]'::jsonb)
    );
end $$;
revoke all on function public.admin_offer_telemetry_overview(timestamptz) from public, anon;
grant execute on function public.admin_offer_telemetry_overview(timestamptz) to authenticated;

create or replace function public.admin_ride_app_stats(p_days int default 7) returns jsonb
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
            'reporting', (select count(*) from latest),
            'active', (select count(distinct ingested_by) from public.offer_telemetry_events
                       where received_at >= v_since and stage = 'HEARTBEAT' and ingested_by is not null),
            'apps', (select jsonb_agg(to_jsonb(per) order by per.provider) from per),
            -- Drivers with two or three of the apps, for the «one driver, several apps» side.
            'multi', (select count(*) from (select ingested_by from apps where state = '1' group by 1 having count(*) >= 2) m))
    );
end $$;
revoke all on function public.admin_ride_app_stats(int) from public, anon;
grant execute on function public.admin_ride_app_stats(int) to authenticated;

create or replace function public.admin_app_stats(p_days int default 7) returns jsonb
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
            where received_at >= v_before),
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
                  and private.app_build_runs(app_version)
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
revoke all on function public.admin_app_stats(int) from public, anon;
grant execute on function public.admin_app_stats(int) to authenticated;
