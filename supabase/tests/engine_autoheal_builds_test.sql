-- The self-healing engine judges a ride-app version only by Sabbaq builds that still run (0076): the misses of a
-- build below the forced minimum never ask for a repair (2026-11-11: Jeeny 24.1.0 from Sabbaq 2.0.3-20261104.1518).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ab(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

-- The code is the minutes since 2020 of the name's stamp (app/build.gradle.kts), checked on the field's builds.
select pg_temp.expect_ab(private.app_code_of('2.0.3-20261111.1324') = 3609444, '1324 is 3609444');
select pg_temp.expect_ab(private.app_code_of('2.0.3-20261111.0824') = 3609144, '0824 is 3609144');
select pg_temp.expect_ab(private.app_code_of('2.0.3-20261104.1518') = 3599478, '1518 is 3599478');
select pg_temp.expect_ab(private.app_code_of('2.0.6-x') is null, 'a name without a stamp has no code');
select pg_temp.expect_ab(private.app_code_of('2.0.3-20261399.9999') is null, 'an impossible stamp has no code');
select pg_temp.expect_ab(private.app_code_of(null) is null, 'no name, no code');

-- Earlier suites in the chain define their own ev with other parameter names.
drop function if exists pg_temp.ev(text, text, integer);
create or replace function pg_temp.ev(p_driver text, p_app text, p_n integer) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), now(), 'b6b6b6b6b6b6b6b6b6b6b6b6b6b6b6b6', 'sabbaq', p_app, 34, 'jeeny', 'CLICK_RESULT', 'gesture', null, p_n, p_driver::uuid, now() + interval '1 second', '24.9.0', 'ep0')
$$;

reset role;
delete from public.engine_policies;
delete from private.autoheal_log;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('5b000000-0000-0000-0000-000000000001', 'ab-driver1@example.test', '{}'::jsonb, '{}'::jsonb),
    ('5b000000-0000-0000-0000-000000000002', 'ab-driver2@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('5b000000-0000-0000-0000-000000000001', 'سائق أ', 'active', now() + interval '3 days'),
    ('5b000000-0000-0000-0000-000000000002', 'سائق ب', 'active', now() + interval '3 days') on conflict (id) do nothing;
update public.drivers set created_at = now() - interval '10 days', device_id = 'ab-device-' || right(id::text, 1) where id::text like '5b000000-%';

-- Two phones on the stopped build fail every tap on Jeeny 24.9.0 while the minimum is above that build: no repair.
update public.app_config set value = '3609444'::jsonb where key = 'min_version_code';
select pg_temp.ev('5b000000-0000-0000-0000-000000000001', '2.0.3-20261104.1518', 9);
select pg_temp.ev('5b000000-0000-0000-0000-000000000002', '2.0.3-20261104.1518', 9);
select pg_temp.expect_ab(private.autoheal_job() = 'healthy', 'a stopped build is no signal about the ride app');
-- The same misses from a build that still runs are a signal.
update public.app_config set value = '1'::jsonb where key = 'min_version_code';
select pg_temp.expect_ab(private.autoheal_job() = 'waiting:jeeny:24.9.0', 'a running build''s misses ask for a repair');

delete from private.autoheal_log;
delete from public.offer_telemetry_events where correlation_id = 'b6b6b6b6b6b6b6b6b6b6b6b6b6b6b6b6';
