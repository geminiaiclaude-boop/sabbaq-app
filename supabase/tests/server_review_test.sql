-- 0066: the server review's fixes, each checked on the case that failed.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_sr(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_sr(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('66000000-0000-0000-0000-000000000001', 'sr-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('66000000-0000-0000-0000-000000000002', 'phone-966552223333@users.sabbaq.invalid', '{"provider":"email"}'::jsonb, '{}'::jsonb),
    ('66000000-0000-0000-0000-000000000003', 'sr-google@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('66000000-0000-0000-0000-000000000004', 'sr-referrer@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('66000000-0000-0000-0000-000000000001');
select public.phone_access_bind('0552223333', '66000000-0000-0000-0000-000000000002', 'srdevice00000001', null, 'srpass123', 'سائق كلمة المرور');
insert into public.drivers (id, full_name, status, referral_code) values
    ('66000000-0000-0000-0000-000000000003', 'سائق أردني', 'active', 'SB-SRTEST01'),
    ('66000000-0000-0000-0000-000000000004', 'المحيل', 'active', 'SB-SRREF001') on conflict (id) do nothing;

-- 1. The phone-password account passes the profile check the app runs after signing in.
set role authenticated;
select set_config('request.jwt.claim.sub', '66000000-0000-0000-0000-000000000002', false);
create temp table ep as select public.ensure_driver_profile(null) r;
reset role;
select pg_temp.expect_sr((select (r ->> 'ok')::boolean from ep), 'ensure_driver_profile accepts a phone-password account');

-- 2. The engine policy keeps the schema the administration wrote.
set role authenticated;
select set_config('request.jwt.claim.sub', '66000000-0000-0000-0000-000000000001', false);
create temp table sp as select public.admin_save_engine_policy('{"schema":5,"tap":{"climb_hops":2}}'::jsonb, 'review test') r;
reset role;
select pg_temp.expect_sr((select (body ->> 'schema')::int from public.engine_policies where version = (select (r ->> 'version')::int from sp)) = 5,
                         'a schema-5 policy stays schema 5');
set role authenticated;
create temp table sp1 as select public.admin_save_engine_policy('{"lists":{"jeeny.accept":{"add":["قبول الآن"]}}}'::jsonb, 'no schema') r;
reset role;
select pg_temp.expect_sr((select (body ->> 'schema')::int from public.engine_policies where version = (select (r ->> 'version')::int from sp1)) = 1,
                         'a policy without a schema is schema 1');
delete from public.engine_policies where note in ('review test', 'no schema');
delete from public.audit_log where action = 'engine_policy_draft' and actor = '66000000-0000-0000-0000-000000000001';

-- 3. Taps the gate never sent are not taps on the driver page.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at) values
    (gen_random_uuid(), now(), 'a6a6a6a6a6a6a6a6a6a6a6a6a6a6a6a6', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'CLICK_RESULT', 'clicked', null, 2, '66000000-0000-0000-0000-000000000003', now()),
    (gen_random_uuid(), now(), 'a6a6a6a6a6a6a6a6a6a6a6a6a6a6a6a6', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'CLICK_RESULT', 'not_dispatched:gate', null, 9, '66000000-0000-0000-0000-000000000003', now()),
    -- 7. The Jordanian Google driver's phone reports a Jordanian network.
    (gen_random_uuid(), now(), 'a6a6a6a6a6a6a6a6a6a6a6a6a6a6a6a6', 'sabbaq', '2.0.6-x', 34, 'sabbaq', 'DEVICE_INFO', 'region', 'cc=jo,city=unknown,fix=none,in=0:0,ex=0:0,sh=0:0,pl=none', 1, '66000000-0000-0000-0000-000000000003', now());
select pg_temp.expect_sr((private.driver_activity('66000000-0000-0000-0000-000000000003', interval '1 day') ->> 'taps')::int = 2, 'only sent taps count');

update public.drivers set referred_by = '66000000-0000-0000-0000-000000000004' where id = '66000000-0000-0000-0000-000000000003';
insert into public.referral_claims (referred_id, referrer_id) values ('66000000-0000-0000-0000-000000000003', '66000000-0000-0000-0000-000000000004') on conflict do nothing;

-- 5. The drivers list finds a number typed as 05XXXXXXXX.
set role authenticated;
create temp table dl as select public.admin_driver_list('0552223333', 'all', 0, 20) r;
create temp table dl0 as select public.admin_driver_list('0', 'all', 0, 20) r;
reset role;
select pg_temp.expect_sr((select (r ->> 'total')::int from dl) = 1, 'found by 05 number');

-- 6. The referrer sees only the last two digits of an invited driver's number.
update public.drivers set phone = '+962791112233' where id = '66000000-0000-0000-0000-000000000003';
set role authenticated;
select set_config('request.jwt.claim.sub', '66000000-0000-0000-0000-000000000004', false);
create temp table mr as select public.my_referrals() r;
reset role;
select pg_temp.expect_sr((select r -> 'referrals' -> 0 ->> 'phone' from mr) = '••33', 'the number is masked: ' || (select r::text from mr));
update public.drivers set phone = null where id = '66000000-0000-0000-0000-000000000003';

-- 7. Country: the phone number first, else the network the phone reports, else Saudi Arabia.
select pg_temp.expect_sr(private.driver_country('66000000-0000-0000-0000-000000000003') = 'JO', 'a Google driver on a Jordanian network is Jordanian');
select pg_temp.expect_sr(private.payment_country('66000000-0000-0000-0000-000000000003') = 'JO', 'and pays as one');
select pg_temp.expect_sr(private.driver_country('66000000-0000-0000-0000-000000000002') = 'SA', 'a Saudi number is Saudi');
select pg_temp.expect_sr(private.driver_country('66000000-0000-0000-0000-000000000004') = 'SA', 'nothing known: Saudi Arabia');
set role authenticated;
select set_config('request.jwt.claim.sub', '66000000-0000-0000-0000-000000000003', false);
create temp table zp as select public.zone_policy() r;
reset role;
select pg_temp.expect_sr((select r ->> 'country' from zp) = 'JO', 'the shared zones follow the country');

delete from public.offer_telemetry_events where ingested_by = '66000000-0000-0000-0000-000000000003';
delete from public.referral_claims where referred_id = '66000000-0000-0000-0000-000000000003';
delete from public.drivers where id in ('66000000-0000-0000-0000-000000000002', '66000000-0000-0000-0000-000000000003', '66000000-0000-0000-0000-000000000004');
delete from public.admins where user_id = '66000000-0000-0000-0000-000000000001';
delete from auth.users where id in ('66000000-0000-0000-0000-000000000001', '66000000-0000-0000-0000-000000000002', '66000000-0000-0000-0000-000000000003', '66000000-0000-0000-0000-000000000004');
