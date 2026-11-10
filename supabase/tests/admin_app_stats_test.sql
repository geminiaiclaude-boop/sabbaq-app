-- «الإحصائيات» (0056): the fleet's performance, efficiency and quality, this period against the one before.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_st(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('56000000-0000-0000-0000-000000000001', 'st-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('56000000-0000-0000-0000-000000000002', 'st-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('56000000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, status, trial_until) values
    ('56000000-0000-0000-0000-000000000002', 'سائق الإحصاء', 'active', now() + interval '3 days') on conflict (id) do nothing;
delete from public.offer_telemetry_events where received_at >= now() - interval '30 days';
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, latency_ms, ingested_by, received_at) values
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'HEARTBEAT', 'ok', 'a11y=1,act=1', 1, null, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'OFFER_DETECTED', 'new_offer', null, 20, null, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'CLICK_RESULT', 'clicked', null, 1, 120, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'CLICK_RESULT', 'clicked', null, 1, 300, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'CLICK_RESULT', 'not_dispatched:gate', null, 5, null, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'CONFIRMATION_CONFIRMED', 'ok', null, 1, null, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'OFFER_NOT_PARSED', 'no_minutes', null, 2, null, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'OFFER_NOT_PARSED', 'not_offer_screen', null, 50, null, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'PROCESS_EXIT', 'low_memory', null, 3, null, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'PROCESS_EXIT', 'user_requested', null, 4, null, '56000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    -- The week before: ten offers.
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.4-x', 34, 'jeeny', 'OFFER_DETECTED', 'new_offer', null, 10, null, '56000000-0000-0000-0000-000000000002', now() - interval '10 days');

set role authenticated;
select set_config('request.jwt.claim.sub', '56000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_app_stats(7);
    raise exception 'EXPECTATION FAILED: a driver read the statistics';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', '56000000-0000-0000-0000-000000000001', false);
create temp table st as select public.admin_app_stats(7) s;
reset role;

select pg_temp.expect_st((select (s -> 'current' ->> 'offers')::int from st) = 20, 'offers this week');
select pg_temp.expect_st((select (s -> 'previous' ->> 'offers')::int from st) = 10, 'offers the week before');
select pg_temp.expect_st((select (s -> 'current' ->> 'taps')::int from st) = 2, 'taps that were not sent are not taps');
select pg_temp.expect_st((select (s -> 'current' ->> 'read_misses')::int from st) = 2, 'only half-read offers are read misses');
select pg_temp.expect_st((select (s -> 'current' ->> 'kills')::int from st) = 3, 'only Android''s kills count, not the driver''s');
select pg_temp.expect_st((select (s -> 'current' ->> 'tap_p50')::int from st) = 120, 'median tap time');
select pg_temp.expect_st((select (s -> 'current' ->> 'monitoring')::int from st) = 1, 'drivers monitoring');
select pg_temp.expect_st((select jsonb_array_length(s -> 'daily') from st) >= 1, 'a line per day');
select pg_temp.expect_st((select s -> 'versions' -> 0 ->> 'app_version' from st) = '2.0.5-x', 'versions in use today');
select pg_temp.expect_st(jsonb_typeof((select s -> 'ride_versions' from st)) = 'array', 'ride-app versions are reported');
select pg_temp.expect_st(jsonb_typeof((select s -> 'profiles' from st)) = 'array', 'screen profiles are reported');

delete from public.offer_telemetry_events where ingested_by = '56000000-0000-0000-0000-000000000002';
delete from public.drivers where id = '56000000-0000-0000-0000-000000000002';
delete from public.admins where user_id = '56000000-0000-0000-0000-000000000001';
delete from auth.users where id in ('56000000-0000-0000-0000-000000000001', '56000000-0000-0000-0000-000000000002');
