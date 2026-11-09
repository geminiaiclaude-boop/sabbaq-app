-- 0059: installed ride apps per provider, and the driver page's country, city and zone state.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ra(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('59000000-0000-0000-0000-000000000001', 'ra-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('59000000-0000-0000-0000-000000000002', 'ra-one@example.test', '{}'::jsonb, '{}'::jsonb),
    ('59000000-0000-0000-0000-000000000003', 'ra-two@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('59000000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, status, phone, pro_until) values
    ('59000000-0000-0000-0000-000000000002', 'سائق جيني وبترا', 'active', '+962790000000', now() + interval '20 days'),
    ('59000000-0000-0000-0000-000000000003', 'سائق بولت', 'active', null, null) on conflict (id) do nothing;
delete from public.offer_telemetry_events where received_at >= now() - interval '30 days';
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, latency_ms, ingested_by, received_at) values
    -- Driver one: an older report (Bolt) replaced by the newest (Jeeny and Petra), then offers on Jeeny.
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.6-x', 34, 'sabbaq', 'DEVICE_INFO', 'ride_apps', 'j=0,b=1:6.1,p=0', 1, null, '59000000-0000-0000-0000-000000000002', now() - interval '3 days'),
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.6-x', 34, 'sabbaq', 'DEVICE_INFO', 'ride_apps', 'j=1:24.1.0,b=0,p=1', 1, null, '59000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.6-x', 34, 'sabbaq', 'DEVICE_INFO', 'periodic', 'mf=samsung,api=34', 1, null, '59000000-0000-0000-0000-000000000002', now() - interval '2 hours'),
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.6-x', 34, 'sabbaq', 'DEVICE_INFO', 'region', 'city=amman,fix=4,in=0:0,ex=2:1,sh=3:1,pl=800', 1, null, '59000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'HEARTBEAT', 'ok', 'act=1', 1, null, '59000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'OFFER_DETECTED', 'new_offer', null, 12, null, '59000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'CLICK_RESULT', 'clicked', null, 3, 100, '59000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'CONFIRMATION_CONFIRMED', 'ok', null, 2, null, '59000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    -- Driver two: an older app that never reports installed apps, but sees Bolt offers; Petra in a second profile.
    (gen_random_uuid(), now(), 'efefefefefefefefefefefefefefefef', 'sabbaq', '2.0.3-x', 34, 'bolt', 'OFFER_DETECTED', 'new_offer', null, 4, null, '59000000-0000-0000-0000-000000000003', now() - interval '2 hours'),
    (gen_random_uuid(), now(), 'efefefefefefefefefefefefefefefef', 'sabbaq', '2.0.6-x', 34, 'sabbaq', 'DEVICE_INFO', 'ride_apps', 'j=0,b=1,p=2', 1, null, '59000000-0000-0000-0000-000000000003', now() - interval '2 hours'),
    -- Outside the period: not counted.
    (gen_random_uuid(), now(), 'efefefefefefefefefefefefefefefef', 'sabbaq', '2.0.6-x', 34, 'petra', 'OFFER_DETECTED', 'new_offer', null, 9, null, '59000000-0000-0000-0000-000000000003', now() - interval '20 days');

set role authenticated;
select set_config('request.jwt.claim.sub', '59000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_ride_app_stats(7);
    raise exception 'EXPECTATION FAILED: a driver read the ride-app statistics';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', '59000000-0000-0000-0000-000000000001', false);
create temp table ra as select public.admin_ride_app_stats(7) s;
create temp table rd as select public.admin_driver_detail('59000000-0000-0000-0000-000000000002') d;
create temp table rd2 as select public.admin_driver_detail('59000000-0000-0000-0000-000000000003') d;
reset role;

create temp table rap as select a ->> 'provider' provider, a from ra, jsonb_array_elements(s -> 'apps') a;
select pg_temp.expect_ra((select (s ->> 'reporting')::int from ra) = 2, 'two drivers reported their apps');
select pg_temp.expect_ra((select (a ->> 'installed')::int from rap where provider = 'jeeny') = 1, 'the newest report counts: Jeeny once');
select pg_temp.expect_ra((select (a ->> 'installed')::int from rap where provider = 'bolt') = 1, 'Bolt only on driver two (driver one''s old report is replaced)');
select pg_temp.expect_ra((select (a ->> 'installed')::int from rap where provider = 'petra') = 1, 'Petra readable on driver one');
select pg_temp.expect_ra((select (a ->> 'unreadable')::int from rap where provider = 'petra') = 1, 'Petra where Sabbaq cannot read it on driver two');
select pg_temp.expect_ra((select (a ->> 'installed_paying')::int from rap where provider = 'jeeny') = 1, 'the Jeeny driver pays');
select pg_temp.expect_ra((select (a ->> 'seeing_offers')::int from rap where provider = 'bolt') = 1, 'offers counted even without a report');
select pg_temp.expect_ra((select (a ->> 'offers')::int from rap where provider = 'petra') = 0, 'outside the period is not counted');
select pg_temp.expect_ra((select (a ->> 'confirmed')::int from rap where provider = 'jeeny') = 2, 'confirmed accepts on Jeeny');
select pg_temp.expect_ra((select a -> 'versions' -> 0 ->> 'version' from rap where provider = 'jeeny') = '24.1.0', 'the installed Jeeny version');
select pg_temp.expect_ra((select (s ->> 'multi')::int from ra) = 1, 'one driver has two apps');

select pg_temp.expect_ra((select d -> 'account' ->> 'country' from rd) = 'JO', 'country from the phone number');
select pg_temp.expect_ra((select d -> 'account' ->> 'country_source' from rd) = 'phone', 'the country came from the phone');
select pg_temp.expect_ra((select d -> 'account' ->> 'country_source' from rd2) = 'default', 'no phone: the default country');
select pg_temp.expect_ra((select d -> 'live' -> 'region' ->> 'detail' from rd) like 'city=amman,%', 'the city the phone reports');
select pg_temp.expect_ra((select d -> 'live' ->> 'device' from rd) = 'mf=samsung,api=34', 'the device report is not replaced by a newer region or ride-apps report');
select pg_temp.expect_ra((select d -> 'live' -> 'ride_apps' ->> 'detail' from rd) = 'j=1:24.1.0,b=0,p=1', 'the ride apps on the driver page');

delete from public.offer_telemetry_events where ingested_by in ('59000000-0000-0000-0000-000000000002', '59000000-0000-0000-0000-000000000003');
delete from public.drivers where id in ('59000000-0000-0000-0000-000000000002', '59000000-0000-0000-0000-000000000003');
delete from public.admins where user_id = '59000000-0000-0000-0000-000000000001';
delete from auth.users where id in ('59000000-0000-0000-0000-000000000001', '59000000-0000-0000-0000-000000000002', '59000000-0000-0000-0000-000000000003');
