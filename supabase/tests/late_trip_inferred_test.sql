-- 0214: a «disappeared» tap whose trip came a moment later, nothing between, is an accept; anything else stays.
\set ON_ERROR_STOP on
reset role;

create or replace function pg_temp.lt(p_driver text, p_at timestamptz, p_stage text, p_reason text, p_provider text default 'jeeny')
returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, latency_ms, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), p_at, 'e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1' || right(p_driver, 2), 'sabbaq', '2.0.3-20261111.1324', 34, p_provider, p_stage, p_reason, null, 1, null,
            p_driver::uuid, now(), '24.1.0', 'ep14')
$$;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('e1000000-0000-0000-0000-000000000001', 'lt-1@example.test', '{}'::jsonb, '{}'::jsonb),
    ('e1000000-0000-0000-0000-000000000002', 'lt-2@example.test', '{}'::jsonb, '{}'::jsonb),
    ('e1000000-0000-0000-0000-000000000003', 'lt-3@example.test', '{}'::jsonb, '{}'::jsonb),
    ('e1000000-0000-0000-0000-000000000004', 'lt-4@example.test', '{}'::jsonb, '{}'::jsonb),
    ('e1000000-0000-0000-0000-000000000005', 'lt-5@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;

-- 1: tap, verdict, trip 3 s later: an accept.
select pg_temp.lt('e1000000-0000-0000-0000-000000000001', now() - interval '10 minutes', 'CLICK_RESULT', 'semantic');
select pg_temp.lt('e1000000-0000-0000-0000-000000000001', now() - interval '10 minutes' + interval '6 seconds', 'CONFIRMATION_TIMEOUT', 'offer_disappeared_after_click');
select pg_temp.lt('e1000000-0000-0000-0000-000000000001', now() - interval '10 minutes' + interval '9 seconds', 'STALE', 'active_ride');
-- 2: another offer between the verdict and the trip: maybe taken by hand, stays.
select pg_temp.lt('e1000000-0000-0000-0000-000000000002', now() - interval '10 minutes', 'CLICK_RESULT', 'semantic');
select pg_temp.lt('e1000000-0000-0000-0000-000000000002', now() - interval '10 minutes' + interval '6 seconds', 'CONFIRMATION_TIMEOUT', 'offer_disappeared_after_click');
select pg_temp.lt('e1000000-0000-0000-0000-000000000002', now() - interval '10 minutes' + interval '7 seconds', 'OFFER_DETECTED', 'new_offer');
select pg_temp.lt('e1000000-0000-0000-0000-000000000002', now() - interval '10 minutes' + interval '9 seconds', 'STALE', 'active_ride');
-- 3: a trip already running before the tap: proves nothing, stays.
select pg_temp.lt('e1000000-0000-0000-0000-000000000003', now() - interval '11 minutes', 'STALE', 'active_ride');
select pg_temp.lt('e1000000-0000-0000-0000-000000000003', now() - interval '10 minutes', 'CLICK_RESULT', 'semantic');
select pg_temp.lt('e1000000-0000-0000-0000-000000000003', now() - interval '10 minutes' + interval '6 seconds', 'CONFIRMATION_TIMEOUT', 'offer_disappeared_after_click');
select pg_temp.lt('e1000000-0000-0000-0000-000000000003', now() - interval '10 minutes' + interval '9 seconds', 'STALE', 'active_ride');
-- 4: the trip 40 s later: too late, stays.
select pg_temp.lt('e1000000-0000-0000-0000-000000000004', now() - interval '10 minutes', 'CLICK_RESULT', 'semantic');
select pg_temp.lt('e1000000-0000-0000-0000-000000000004', now() - interval '10 minutes' + interval '6 seconds', 'CONFIRMATION_TIMEOUT', 'offer_disappeared_after_click');
select pg_temp.lt('e1000000-0000-0000-0000-000000000004', now() - interval '10 minutes' + interval '46 seconds', 'STALE', 'active_ride');
-- 5: Bolt: not Jeeny's verdict, stays.
select pg_temp.lt('e1000000-0000-0000-0000-000000000005', now() - interval '10 minutes', 'CLICK_RESULT', 'semantic', 'bolt');
select pg_temp.lt('e1000000-0000-0000-0000-000000000005', now() - interval '10 minutes' + interval '6 seconds', 'CONFIRMATION_TIMEOUT', 'offer_disappeared_after_click', 'bolt');
select pg_temp.lt('e1000000-0000-0000-0000-000000000005', now() - interval '10 minutes' + interval '9 seconds', 'STALE', 'active_ride', 'bolt');

do $$
declare n integer;
begin
    n := private.late_trip_inferred();
    if n <> 1 then raise exception 'EXPECTATION FAILED: one inferred accept, got %', n; end if;
    if (select stage::text || ':' || reason_code from public.offer_telemetry_events
        where ingested_by = 'e1000000-0000-0000-0000-000000000001' and reason_code = 'late_trip_inferred') is distinct from 'CONFIRMATION_CONFIRMED:late_trip_inferred' then
        raise exception 'EXPECTATION FAILED: the tap that took is confirmed';
    end if;
    if (select count(*) from public.offer_telemetry_events where ingested_by in ('e1000000-0000-0000-0000-000000000002', 'e1000000-0000-0000-0000-000000000003',
            'e1000000-0000-0000-0000-000000000004', 'e1000000-0000-0000-0000-000000000005') and reason_code = 'offer_disappeared_after_click') <> 4 then
        raise exception 'EXPECTATION FAILED: the other verdicts stay';
    end if;
    -- Settled once: a second run changes nothing.
    if private.late_trip_inferred() <> 0 then raise exception 'EXPECTATION FAILED: idempotent'; end if;
end $$;

delete from public.offer_telemetry_events where ingested_by::text like 'e1000000-0000-0000-0000-00000000000%';
delete from auth.users where id::text like 'e1000000-0000-0000-0000-00000000000%';
