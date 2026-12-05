-- 0119: the place-lookup report sums the phones' counts per city, running builds only, for the administration only.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_pl(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_pl(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('11900000-0000-0000-0000-000000000001', 'pl-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('11900000-0000-0000-0000-000000000002', 'pl-a@example.test', '{}'::jsonb, '{}'::jsonb),
    ('11900000-0000-0000-0000-000000000003', 'pl-b@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('11900000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, status, trial_until) values
    ('11900000-0000-0000-0000-000000000001', 'Admin', 'active', now() + interval '3 days'),
    ('11900000-0000-0000-0000-000000000002', 'Riyadh driver', 'active', now() + interval '3 days'),
    ('11900000-0000-0000-0000-000000000003', 'Jeddah driver', 'active', now() + interval '3 days');
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, latency_ms, ingested_by, received_at) values
    (gen_random_uuid(), now(), 'e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'DEVICE_INFO', 'region', 'cc=sa,city=riyadh,fix=1', 1, null, '11900000-0000-0000-0000-000000000002', now() - interval '3 hours'),
    (gen_random_uuid(), now(), 'e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'DEVICE_INFO', 'place_lookup', 'n=10,ex=6,fz=1,cd=1,no=2,t1=30,t5=4,t20=1,tx=0', 1, null, '11900000-0000-0000-0000-000000000002', now() - interval '2 hours'),
    (gen_random_uuid(), now(), 'e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'DEVICE_INFO', 'place_lookup', 'n=4,ex=4,fz=0,cd=0,no=0,t1=8,t5=0,t20=0,tx=0', 1, null, '11900000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'e2e2e2e2e2e2e2e2e2e2e2e2e2e2e2e2', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'DEVICE_INFO', 'region', 'cc=sa,city=jeddah,fix=1', 1, null, '11900000-0000-0000-0000-000000000003', now() - interval '3 hours'),
    (gen_random_uuid(), now(), 'e2e2e2e2e2e2e2e2e2e2e2e2e2e2e2e2', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'DEVICE_INFO', 'place_lookup', 'n=5,ex=1,fz=0,cd=0,no=4,t1=2,t5=2,t20=0,tx=3', 1, null, '11900000-0000-0000-0000-000000000003', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'e2e2e2e2e2e2e2e2e2e2e2e2e2e2e2e2', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'DEVICE_INFO', 'place_lookup', 'n=9,ex=9,fz=0,cd=0,no=0,t1=9,t5=0,t20=0,tx=0', 1, null, '11900000-0000-0000-0000-000000000003', now() - interval '40 days');

set role authenticated;
select set_config('request.jwt.claim.sub', '11900000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_place_lookup_report(7);
    raise exception 'EXPECTATION FAILED: a driver read the place report';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', '11900000-0000-0000-0000-000000000001', false);
create temp table pl_r as select public.admin_place_lookup_report(7) r;
reset role;

create temp table pl_c as select c from pl_r, jsonb_array_elements(r -> 'cities') c;
select pg_temp.expect_pl((select (c ->> 'ex')::int = 10 and (c ->> 'no')::int = 2 and (c ->> 't1')::int = 38 from pl_c where c ->> 'city' = 'riyadh'), 'two Riyadh reports are summed');
select pg_temp.expect_pl((select (c ->> 'no')::int = 4 and (c ->> 'tx')::int = 3 from pl_c where c ->> 'city' = 'jeddah'), 'Jeddah stands alone, and the report older than the period is left out');
select pg_temp.expect_pl((select (r -> 'total' ->> 'ex')::int >= 11 and (r ->> 'drivers')::int >= 2 from pl_r), 'the fleet total sums every city');

delete from public.offer_telemetry_events where ingested_by::text like '11900000-%';
delete from public.drivers where id::text like '11900000-%';
delete from public.admins where user_id = '11900000-0000-0000-0000-000000000001';
delete from auth.users where id::text like '11900000-%';
