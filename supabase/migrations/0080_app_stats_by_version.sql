-- 0080: the statistics per Sabbaq build (owner, 2026-11-12: «بطاقة الكفاءة نسبة القراءة اظنها عامة للكل النسخة وغير
-- دقيقة اجعل إحصائيات حسب إصدار النسخة»). admin_app_stats as in 0056 plus "by_version"; every other key is unchanged,
-- so the published admin app reads it as before.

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
                       and reason_code not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen')), 0) read_misses,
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
                       coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1) running,
                       count(distinct correlation_id) filter (where stage = 'HEARTBEAT') devices,
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                       coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                           and reason_code not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen')), 0) read_misses,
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
            'ride_versions', coalesce((select jsonb_agg(r order by r.first_seen desc) from (
                select provider, target_app_version, min(received_at) first_seen, count(distinct ingested_by) drivers,
                       coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                       coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed
                from ev where received_at >= now() - interval '48 hours' and target_app_version is not null
                  and provider in ('jeeny', 'bolt', 'petra')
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
