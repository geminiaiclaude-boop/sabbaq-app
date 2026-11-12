-- The administration's rates count the Sabbaq builds that run (0081), and the engine policy guard compares like with
-- like: one weight per driver for every stage, and only real offer misses (2026-11-12: policy v1 rolled back on
-- «guard:read 71% vs 89%» when the true rates were 96% and 99%, every miss a screen that was not an offer).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_rb(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

create or replace function pg_temp.ev(p_driver text, p_app text, p_stage text, p_reason text, p_n integer, p_latency integer default null)
returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, latency_ms, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), now(), 'd8d8d8d8d8d8d8d8d8d8d8d8d8d8d8' || right(p_driver, 2), 'sabbaq', p_app, 34, 'jeeny', p_stage, p_reason, null, p_n, p_latency,
            p_driver::uuid, now(), '24.9.1', 'ep0')
$$;

reset role;
select set_config('test.rb_min', (select value::text from public.app_config where key = 'min_version_code'), false);
update public.app_config set value = '3609444'::jsonb where key = 'min_version_code';
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('5d000000-0000-0000-0000-000000000001', 'rb-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('5d000000-0000-0000-0000-000000000002', 'rb-busy@example.test', '{}'::jsonb, '{}'::jsonb),
    ('5d000000-0000-0000-0000-000000000003', 'rb-stopped@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.admins (user_id) values ('5d000000-0000-0000-0000-000000000001') on conflict do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('5d000000-0000-0000-0000-000000000002', 'مشغول', 'active', now() + interval '3 days'),
    ('5d000000-0000-0000-0000-000000000003', 'نسخة موقوفة', 'active', now() + interval '3 days') on conflict (id) do nothing;

-- The busy driver on the running build: 1000 offers, 20 real misses, 28 screens that are not offers.
select pg_temp.ev('5d000000-0000-0000-0000-000000000002', '2.0.3-20261111.1324', 'OFFER_DETECTED', 'new_offer', 1000);
select pg_temp.ev('5d000000-0000-0000-0000-000000000002', '2.0.3-20261111.1324', 'OFFER_NOT_PARSED', 'no_minutes', 20);
select pg_temp.ev('5d000000-0000-0000-0000-000000000002', '2.0.3-20261111.1324', 'OFFER_NOT_PARSED', 'online_screen', 28);
select pg_temp.ev('5d000000-0000-0000-0000-000000000002', '2.0.3-20261111.1324', 'CLICK_RESULT', 'semantic', 10, 120);
select pg_temp.ev('5d000000-0000-0000-0000-000000000002', '2.0.3-20261111.1324', 'CONFIRMATION_CONFIRMED', 'ok', 9);
-- The stopped build: misses only.
select pg_temp.ev('5d000000-0000-0000-0000-000000000003', '2.0.3-20261104.1518', 'OFFER_DETECTED', 'new_offer', 5);
select pg_temp.ev('5d000000-0000-0000-0000-000000000003', '2.0.3-20261104.1518', 'OFFER_NOT_PARSED', 'no_price', 90);
select pg_temp.ev('5d000000-0000-0000-0000-000000000003', '2.0.3-20261104.1518', 'CLICK_RESULT', 'semantic', 10, 1600);

-- The guard's rows: the ratio is kept (1000 : 20), no stage over 200, the stopped build and the non-offer screens out.
select pg_temp.expect_rb((select round(offers) = 200 and round(misses) = 4 from private.engine_policy_rows(6)
    where driver = '5d000000-0000-0000-0000-000000000002'), 'one weight per driver keeps the read rate, misses are offers only');
select pg_temp.expect_rb(not exists (select 1 from private.engine_policy_rows(6) where driver = '5d000000-0000-0000-0000-000000000003'),
    'a build the forced update stopped is out of the guard');
select pg_temp.expect_rb(private.app_build_runs('2.0.5-x') and private.app_build_runs(null)
    and not private.app_build_runs('2.0.3-20261104.1518'), 'a name without a stamp runs, a stamp below the minimum does not');

set role authenticated;
select set_config('request.jwt.claim.sub', '5d000000-0000-0000-0000-000000000001', false);
select set_config('request.jwt.claims', '{"sub":"5d000000-0000-0000-0000-000000000001","role":"authenticated"}', false);
select set_config('test.rb_ra', public.admin_ride_app_stats(7)::text, false);
select set_config('test.rb_ov', public.admin_offer_telemetry_overview()::text, false);
select set_config('test.rb_st', public.admin_app_stats(7)::text, false);
reset role;

-- Ride apps: the rate from the running builds, each build on its own row.
select set_config('test.rb_jeeny', (select a::text from jsonb_array_elements(current_setting('test.rb_ra')::jsonb -> 'apps') a
    where a ->> 'provider' = 'jeeny'), false);
select pg_temp.expect_rb((current_setting('test.rb_jeeny')::jsonb ->> 'taps_running')::int = 10
    and (current_setting('test.rb_jeeny')::jsonb ->> 'confirmed_running')::int = 9
    and (current_setting('test.rb_jeeny')::jsonb ->> 'taps')::int = 20, 'the running rate leaves the stopped build out, the total keeps it');
select pg_temp.expect_rb((select count(*) = 2 and bool_or(not (b ->> 'running')::boolean)
    from jsonb_array_elements(current_setting('test.rb_jeeny')::jsonb -> 'builds') b), 'each build has its row, the stopped one marked');

-- The fleet overview: the tap time of the running builds, each build's own.
select pg_temp.expect_rb((current_setting('test.rb_ov')::jsonb #>> '{response_ms,p90}')::numeric < 1600,
    'the stopped build''s slow taps are not the fleet''s');
select pg_temp.expect_rb((select count(*) = 2 from jsonb_array_elements(current_setting('test.rb_ov')::jsonb -> 'by_version') v
    where v ->> 'app_version' in ('2.0.3-20261111.1324', '2.0.3-20261104.1518')), 'the overview lists each build');

-- The statistics: a ride-app version is judged by the running builds' taps only.
select pg_temp.expect_rb((select (r ->> 'taps')::int = 10 from jsonb_array_elements(current_setting('test.rb_st')::jsonb -> 'ride_versions') r
    where r ->> 'target_app_version' = '24.9.1'), 'ride versions count the running builds');

reset role;
update public.app_config set value = current_setting('test.rb_min')::jsonb where key = 'min_version_code';
delete from public.offer_telemetry_events where ingested_by::text like '5d000000-%';
