-- 0093: the statistics one Sabbaq build at a time; the fleet's answer without a build is 0081's.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_sb(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

create or replace function pg_temp.ev93(p_driver text, p_app text, p_stage text, p_reason text, p_n integer, p_ago interval default '1 hour')
returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, latency_ms, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), now() - p_ago, 'f3f3f3f3f3f3f3f3f3f3f3f3f3f3f3' || right(p_driver, 2), 'sabbaq', p_app, 34, 'jeeny', p_stage, p_reason,
            case when p_stage = 'HEARTBEAT' then 'a11y=1,act=1' when p_stage = 'DEVICE_INFO' then 'j=1:24.9.1,b=0,p=0' end,
            p_n, case when p_stage = 'CLICK_RESULT' then 100 end, p_driver::uuid, now() - p_ago, '24.9.1', 'ep0')
$$;

reset role;
select set_config('request.jwt.claim.sub', '', false);
select set_config('test.sb_min', (select value::text from public.app_config where key = 'min_version_code'), false);
update public.app_config set value = '3609444'::jsonb where key = 'min_version_code';
-- In force for the whole period, as a forced update days ago (0112 keeps each minimum from when it was set).
-- Its minimum alone over the test's 30 days: a minimum another file set minutes ago (fleet_learning's 3640000) was
-- the newest after only the latest row moved back, and every test build read as stopped.
delete from private.min_version_history where effective_at > now() - interval '31 days';
insert into private.min_version_history (effective_at, min_code) values (now() - interval '30 days', 3609444);
delete from public.offer_telemetry_events;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('93000000-0000-0000-0000-000000000001', 'sb-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('93000000-0000-0000-0000-000000000002', 'sb-new@example.test', '{}'::jsonb, '{}'::jsonb),
    ('93000000-0000-0000-0000-000000000003', 'sb-old@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.admins (user_id) values ('93000000-0000-0000-0000-000000000001') on conflict do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('93000000-0000-0000-0000-000000000002', 'النسخة الجديدة', 'active', now() + interval '3 days'),
    ('93000000-0000-0000-0000-000000000003', 'النسخة الموقوفة', 'active', now() + interval '3 days') on conflict (id) do nothing;

-- The new build reads well; the build the forced update stopped misses most offers.
select pg_temp.ev93('93000000-0000-0000-0000-000000000002', '2.0.4-20261117.1000', 'HEARTBEAT', 'ok', 1, '1 minute');
select pg_temp.ev93('93000000-0000-0000-0000-000000000002', '2.0.4-20261117.1000', 'DEVICE_INFO', 'ride_apps', 1);
select pg_temp.ev93('93000000-0000-0000-0000-000000000002', '2.0.4-20261117.1000', 'OFFER_DETECTED', 'new_offer', 100);
select pg_temp.ev93('93000000-0000-0000-0000-000000000002', '2.0.4-20261117.1000', 'OFFER_NOT_PARSED', 'no_minutes', 2);
select pg_temp.ev93('93000000-0000-0000-0000-000000000002', '2.0.4-20261117.1000', 'CLICK_RESULT', 'semantic', 10);
select pg_temp.ev93('93000000-0000-0000-0000-000000000002', '2.0.4-20261117.1000', 'CONFIRMATION_CONFIRMED', 'ok', 9);
select pg_temp.ev93('93000000-0000-0000-0000-000000000003', '2.0.3-20261104.1518', 'HEARTBEAT', 'ok', 1, '1 minute');
select pg_temp.ev93('93000000-0000-0000-0000-000000000003', '2.0.3-20261104.1518', 'OFFER_DETECTED', 'new_offer', 5);
select pg_temp.ev93('93000000-0000-0000-0000-000000000003', '2.0.3-20261104.1518', 'OFFER_NOT_PARSED', 'no_price', 50);
select pg_temp.ev93('93000000-0000-0000-0000-000000000003', '2.0.3-20261104.1518', 'CLICK_RESULT', 'semantic', 4);
-- The period before: the stopped build only.
select pg_temp.ev93('93000000-0000-0000-0000-000000000003', '2.0.3-20261104.1518', 'OFFER_DETECTED', 'new_offer', 7, '10 days');

set role authenticated;
select set_config('request.jwt.claim.sub', '93000000-0000-0000-0000-000000000001', false);
select set_config('request.jwt.claims', '{"sub":"93000000-0000-0000-0000-000000000001","role":"authenticated"}', false);
select set_config('test.sb_all', public.admin_app_stats(p_days => 7)::text, false);
select set_config('test.sb_new', public.admin_app_stats(7, '2.0.4-20261117.1000')::text, false);
select set_config('test.sb_old', public.admin_app_stats(7, '2.0.3-20261104.1518')::text, false);
select set_config('test.sb_ra_all', public.admin_ride_app_stats(p_days => 7)::text, false);
select set_config('test.sb_ra_new', public.admin_ride_app_stats(7, '2.0.4-20261117.1000')::text, false);
select set_config('test.sb_ra_old', public.admin_ride_app_stats(7, '2.0.3-20261104.1518')::text, false);
reset role;

-- Without a build: the fleet's builds that run; the stopped build has its own tab (0108).
select pg_temp.expect_sb((current_setting('test.sb_all')::jsonb #>> '{current,offers}')::int = 100, 'the fleet counts the builds that run');
select pg_temp.expect_sb(current_setting('test.sb_all')::jsonb -> 'version' = 'null'::jsonb, 'no build asked');
-- One build: its own numbers, both periods.
select pg_temp.expect_sb((current_setting('test.sb_new')::jsonb #>> '{current,offers}')::int = 100
    and (current_setting('test.sb_new')::jsonb #>> '{current,read_misses}')::int = 2
    and (current_setting('test.sb_new')::jsonb #>> '{current,taps}')::int = 10, 'the new build''s numbers are its own');
select pg_temp.expect_sb(current_setting('test.sb_new')::jsonb -> 'previous' = 'null'::jsonb,
    'the period before is the same build''s: none for a new build, not the other builds'' numbers');
select pg_temp.expect_sb((current_setting('test.sb_old')::jsonb #>> '{current,read_misses}')::int = 50
    and (current_setting('test.sb_old')::jsonb #>> '{previous,offers}')::int = 7, 'the stopped build''s misses stay on its own tab');
select pg_temp.expect_sb(current_setting('test.sb_new')::jsonb ->> 'version' = '2.0.4-20261117.1000', 'the answer names its build');
-- The tabs: every build of the period on every answer, the running one first.
select pg_temp.expect_sb((select array_agg(b ->> 'app_version' order by ord) = array['2.0.4-20261117.1000', '2.0.3-20261104.1518']
    from jsonb_array_elements(current_setting('test.sb_old')::jsonb -> 'builds') with ordinality as x(b, ord)), 'the builds, running first');
select pg_temp.expect_sb((select not (b ->> 'running')::boolean from jsonb_array_elements(current_setting('test.sb_new')::jsonb -> 'builds') b
    where b ->> 'app_version' = '2.0.3-20261104.1518'), 'the stopped build is marked');
-- A ride-app version on a build's tab: that build's taps, even the stopped one's.
select pg_temp.expect_sb((select (r ->> 'taps')::int = 4 from jsonb_array_elements(current_setting('test.sb_old')::jsonb -> 'ride_versions') r),
    'the stopped build''s own ride versions');
select pg_temp.expect_sb((select (r ->> 'taps')::int = 10 from jsonb_array_elements(current_setting('test.sb_all')::jsonb -> 'ride_versions') r),
    'the fleet''s ride versions still count the running builds only');
-- Ride apps per build.
select pg_temp.expect_sb((select (a ->> 'taps')::int = 14 from jsonb_array_elements(current_setting('test.sb_ra_all')::jsonb -> 'apps') a where a ->> 'provider' = 'jeeny'),
    'the fleet''s ride apps count every build');
select pg_temp.expect_sb((select (a ->> 'taps')::int = 10 and (a ->> 'installed')::int = 1
    from jsonb_array_elements(current_setting('test.sb_ra_new')::jsonb -> 'apps') a where a ->> 'provider' = 'jeeny'), 'the new build''s ride apps');
select pg_temp.expect_sb((select (a ->> 'taps')::int = 4 and (a ->> 'installed')::int = 0
    from jsonb_array_elements(current_setting('test.sb_ra_old')::jsonb -> 'apps') a where a ->> 'provider' = 'jeeny'), 'the stopped build''s ride apps');
select pg_temp.expect_sb((current_setting('test.sb_ra_old')::jsonb ->> 'active')::int = 1, 'active drivers on that build');

-- The fleet overview (24 hours): every device's state, the offers' way and the reasons, from the running builds.
set role authenticated;
select set_config('request.jwt.claim.sub', '93000000-0000-0000-0000-000000000001', false);
select set_config('request.jwt.claims', '{"sub":"93000000-0000-0000-0000-000000000001","role":"authenticated"}', false);
select set_config('test.sb_ov', public.admin_offer_telemetry_overview()::text, false);
reset role;
select pg_temp.expect_sb((current_setting('test.sb_ov')::jsonb #>> '{states,devices}')::int = 2
    and (current_setting('test.sb_ov')::jsonb #>> '{states,monitoring}')::int = 2
    and (current_setting('test.sb_ov')::jsonb #>> '{states,a11y_off}')::int = 0, 'every device by its latest heartbeat');
select pg_temp.expect_sb((current_setting('test.sb_ov')::jsonb #>> '{pipeline,offers}')::int = 100
    and (current_setting('test.sb_ov')::jsonb #>> '{pipeline,read_misses}')::int = 2
    and (current_setting('test.sb_ov')::jsonb #>> '{pipeline,taps}')::int = 10
    and (current_setting('test.sb_ov')::jsonb #>> '{pipeline,confirmed}')::int = 9, 'the offers'' way counts the running builds');
select pg_temp.expect_sb(exists (select 1 from jsonb_array_elements(current_setting('test.sb_ov')::jsonb -> 'reasons') r
        where r ->> 'reason_code' = 'no_minutes')
    and not exists (select 1 from jsonb_array_elements(current_setting('test.sb_ov')::jsonb -> 'reasons') r
        where r ->> 'reason_code' = 'no_price'), 'the reasons leave the stopped build out');
select pg_temp.expect_sb(jsonb_array_length(current_setting('test.sb_ov')::jsonb -> 'devices') = 2
    and current_setting('test.sb_ov')::jsonb ? 'funnel', 'the published panel''s keys stay');

-- The version report: the build the forced update stopped is marked, the running builds first, taps and offers counted.
set role authenticated;
select set_config('request.jwt.claim.sub', '93000000-0000-0000-0000-000000000001', false);
select set_config('request.jwt.claims', '{"sub":"93000000-0000-0000-0000-000000000001","role":"authenticated"}', false);
select set_config('test.sb_vr', public.admin_version_report()::text, false);
reset role;
select pg_temp.expect_sb((select array_agg(v ->> 'app_version' order by ord) = array['2.0.4-20261117.1000', '2.0.3-20261104.1518']
    from jsonb_array_elements(current_setting('test.sb_vr')::jsonb -> 'versions') with ordinality as x(v, ord)), 'the running build first');
select pg_temp.expect_sb((select (v ->> 'running')::boolean and (v ->> 'taps')::int = 10 and (v ->> 'offers')::int = 100
        and (v ->> 'confirmed')::int = 9 and (v ->> 'read_misses')::int = 2
    from jsonb_array_elements(current_setting('test.sb_vr')::jsonb -> 'versions') v where v ->> 'app_version' = '2.0.4-20261117.1000'),
    'a build''s taps, offers and confirmed accepts');
select pg_temp.expect_sb((select not (v ->> 'running')::boolean
    from jsonb_array_elements(current_setting('test.sb_vr')::jsonb -> 'versions') v where v ->> 'app_version' = '2.0.3-20261104.1518'),
    'the stopped build is marked');

-- A complaint's diagnosis names the driver: by support id, by the driver, and for a support id no device sent.
set role authenticated;
select set_config('request.jwt.claim.sub', '93000000-0000-0000-0000-000000000001', false);
select set_config('request.jwt.claims', '{"sub":"93000000-0000-0000-0000-000000000001","role":"authenticated"}', false);
select set_config('test.sb_dg', public.admin_offer_telemetry('f3f3f3f3f3f3f3f3f3f3f3f3f3f3f302')::text, false);
select set_config('test.sb_dg_none', public.admin_offer_telemetry('0123456789abcdef0123456789abcdef')::text, false);
select set_config('test.sb_dg_drv', public.admin_offer_telemetry_for_driver('93000000-0000-0000-0000-000000000002')::text, false);
select set_config('test.sb_dg_silent', public.admin_offer_telemetry_for_driver('93000000-0000-0000-0000-000000000001')::text, false);
reset role;
select pg_temp.expect_sb(current_setting('test.sb_dg')::jsonb #>> '{driver,name}' = 'النسخة الجديدة'
    and current_setting('test.sb_dg')::jsonb #>> '{driver,plan}' = 'trial'
    and current_setting('test.sb_dg')::jsonb #>> '{driver,journey,step}' is not null
    and current_setting('test.sb_dg')::jsonb ->> 'device_build' = '2.0.4-20261117.1000', 'the support id names the driver, the plan, the step, the build');
select pg_temp.expect_sb(current_setting('test.sb_dg_none')::jsonb -> 'driver' = 'null'::jsonb
    and current_setting('test.sb_dg_none')::jsonb -> 'device_seen' = 'null'::jsonb, 'an unknown support id says so');
select pg_temp.expect_sb(current_setting('test.sb_dg_drv')::jsonb #>> '{driver,id}' = '93000000-0000-0000-0000-000000000002'
    and (current_setting('test.sb_dg_drv')::jsonb ->> 'driver_has_telemetry')::boolean, 'from the driver: the driver and the device');
select pg_temp.expect_sb(current_setting('test.sb_dg_silent')::jsonb -> 'driver' = 'null'::jsonb
    and not (current_setting('test.sb_dg_silent')::jsonb ->> 'driver_has_telemetry')::boolean, 'an account that is no driver has no card');

-- Still the administration's only.
set role authenticated;
select set_config('request.jwt.claim.sub', '93000000-0000-0000-0000-000000000002', false);
select set_config('request.jwt.claims', '{"sub":"93000000-0000-0000-0000-000000000002","role":"authenticated"}', false);
do $$ begin
    perform public.admin_app_stats(7, '2.0.4-20261117.1000');
    raise exception 'EXPECTATION FAILED: a driver read the statistics';
exception when insufficient_privilege or raise_exception then
    if sqlerrm like 'EXPECTATION FAILED%' then raise; end if;
end $$;
do $$ begin
    perform public.admin_ride_app_stats(7, '2.0.4-20261117.1000');
    raise exception 'EXPECTATION FAILED: a driver read the ride apps';
exception when insufficient_privilege or raise_exception then
    if sqlerrm like 'EXPECTATION FAILED%' then raise; end if;
end $$;
reset role;
select set_config('request.jwt.claim.sub', '', false);
update public.app_config set value = current_setting('test.sb_min')::jsonb where key = 'min_version_code';
delete from public.offer_telemetry_events where ingested_by::text like '93000000-%';
