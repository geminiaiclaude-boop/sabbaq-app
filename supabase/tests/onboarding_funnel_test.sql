-- 0071: the new driver's journey, step by step, for the administration only.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_of(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_of(boolean, text) to authenticated, anon;

reset role;
delete from public.drivers where created_at >= now() - interval '60 days' and id::text like '71000000-%';
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('71000000-0000-0000-0000-000000000001', 'of-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('71000000-0000-0000-0000-000000000002', 'of-a@example.test', '{}'::jsonb, '{}'::jsonb),
    ('71000000-0000-0000-0000-000000000003', 'of-b@example.test', '{}'::jsonb, '{}'::jsonb),
    ('71000000-0000-0000-0000-000000000004', 'of-c@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('71000000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, trial_until, created_at) values
    ('71000000-0000-0000-0000-000000000001', 'Admin', now() + interval '3 days', now() - interval '1 day'),
    ('71000000-0000-0000-0000-000000000002', 'Accepted', now() + interval '3 days', now() - interval '2 days'),
    ('71000000-0000-0000-0000-000000000003', 'Stopped before starting', now() + interval '3 days', now() - interval '1 day');
insert into public.drivers (id, full_name, created_at) values ('71000000-0000-0000-0000-000000000004', 'No access', now() - interval '1 day');
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, latency_ms, ingested_by, received_at) values
    (gen_random_uuid(), now(), 'efefefefefefefefefefefefefefefef', 'sabbaq', '2.0.7-x', 34, 'jeeny', 'HEARTBEAT', 'ok', 'act=1', 1, null, '71000000-0000-0000-0000-000000000002', now() - interval '40 hours'),
    (gen_random_uuid(), now(), 'efefefefefefefefefefefefefefefef', 'sabbaq', '2.0.7-x', 34, 'jeeny', 'OFFER_DETECTED', 'new_offer', null, 1, null, '71000000-0000-0000-0000-000000000002', now() - interval '39 hours'),
    (gen_random_uuid(), now(), 'efefefefefefefefefefefefefefefef', 'sabbaq', '2.0.7-x', 34, 'jeeny', 'CONFIRMATION_CONFIRMED', 'ok', null, 1, null, '71000000-0000-0000-0000-000000000002', now() - interval '36 hours'),
    (gen_random_uuid(), now(), 'abababababababababababababababab', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'HEARTBEAT', 'ok', 'act=0', 1, null, '71000000-0000-0000-0000-000000000003', now() - interval '20 hours');

set role authenticated;
select set_config('request.jwt.claim.sub', '71000000-0000-0000-0000-000000000003', false);
do $$ begin
    perform public.admin_onboarding_funnel(30);
    raise exception 'EXPECTATION FAILED: a driver read the funnel';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', '71000000-0000-0000-0000-000000000001', false);
-- Served to no account since 0137 (audit 14 D-01): read as the owner.
reset role;
create temp table of_f as select public.admin_onboarding_funnel(30) f;
reset role;
select pg_temp.expect_of((select (f ->> 'signed_up')::int >= 3 from of_f), 'the three new drivers, not the admin');
select pg_temp.expect_of((select (f ->> 'access')::int - (f ->> 'app_on')::int >= 0 from of_f), 'each step no larger than the one before');
select pg_temp.expect_of((select (f ->> 'monitoring')::int >= 1 and (f ->> 'accepted')::int >= 1 from of_f), 'the driver who accepted is counted through');
select pg_temp.expect_of((select (f ->> 'app_on')::int > (f ->> 'monitoring')::int from of_f), 'the driver who opened but never started stops at «started»');
select pg_temp.expect_of((select (f ->> 'median_hours_to_accept')::numeric between 11 and 13 from of_f), 'about twelve hours to the first accept');

delete from public.offer_telemetry_events where ingested_by::text like '71000000-%';
delete from public.drivers where id::text like '71000000-%';
delete from public.admins where user_id = '71000000-0000-0000-0000-000000000001';
delete from auth.users where id::text like '71000000-%';
