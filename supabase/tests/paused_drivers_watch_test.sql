-- The administration hears of a driver stopped for hours while offers come (0077), once a day, never of one who taps
-- or whose access ended.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_pw(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

-- Earlier suites in the chain define their own ev with other parameter names.
drop function if exists pg_temp.ev(text, text, text, integer);
create or replace function pg_temp.ev(p_driver text, p_stage text, p_reason text, p_n integer) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), now(), 'c7c7c7c7c7c7c7c7c7c7c7c7c7c7c7c7', 'sabbaq', '2.0.3-20261112.0900', 34, 'jeeny', p_stage, p_reason, null, p_n, p_driver::uuid, now(), '24.1.0', 'ep0')
$$;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('5c000000-0000-0000-0000-000000000001', 'pw-stopped@example.test', '{}'::jsonb, '{}'::jsonb),
    ('5c000000-0000-0000-0000-000000000002', 'pw-working@example.test', '{}'::jsonb, '{}'::jsonb),
    ('5c000000-0000-0000-0000-000000000003', 'pw-expired@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('5c000000-0000-0000-0000-000000000001', 'متوقف', 'active', now() + interval '3 days'),
    ('5c000000-0000-0000-0000-000000000002', 'يعمل', 'active', now() + interval '3 days'),
    ('5c000000-0000-0000-0000-000000000003', 'منتهٍ', 'active', now() - interval '1 day') on conflict (id) do nothing;

select pg_temp.ev('5c000000-0000-0000-0000-000000000001', 'PAUSED', 'monitoring_off:bubble_fail.no_session', 1);
select pg_temp.ev('5c000000-0000-0000-0000-000000000001', 'GATE_BLOCKED', 'service_paused', 40);
select pg_temp.ev('5c000000-0000-0000-0000-000000000002', 'GATE_BLOCKED', 'service_paused', 40);
select pg_temp.ev('5c000000-0000-0000-0000-000000000002', 'CLICK_RESULT', 'semantic', 1);
select pg_temp.ev('5c000000-0000-0000-0000-000000000003', 'GATE_BLOCKED', 'service_paused', 40);

select pg_temp.expect_pw(private.paused_drivers_watch() = 1, 'only the stopped driver with access who taps nothing is named');
select pg_temp.expect_pw((select cause from private.paused_watch_log where driver_id = '5c000000-0000-0000-0000-000000000001')
                         = 'monitoring_off:bubble_fail.no_session', 'the stop''s cause is kept');
select pg_temp.expect_pw(private.paused_drivers_watch() = 0, 'once a day');

delete from private.paused_watch_log where driver_id::text like '5c000000-%';
delete from public.offer_telemetry_events where correlation_id = 'c7c7c7c7c7c7c7c7c7c7c7c7c7c7c7c7';
