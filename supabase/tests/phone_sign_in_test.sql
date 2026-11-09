-- 0060: sign in with a phone number and no SMS code; the phone it was registered on is its key.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ph(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ph(boolean, text) to authenticated, anon;

reset role;
delete from private.phone_access_attempts;
select pg_temp.expect_ph(private.phone_e164('0551234567') = '+966551234567', 'Saudi 05 number');
select pg_temp.expect_ph(private.phone_e164('٠٥٥١٢٣٤٥٦٧') = '+966551234567', 'Arabic digits');
select pg_temp.expect_ph(private.phone_e164('00966 55 123 4567') = '+966551234567', 'international with 00');
select pg_temp.expect_ph(private.phone_e164('0791234567') = '+962791234567', 'Jordan 07 number');
select pg_temp.expect_ph(private.phone_e164('0161234567') is null, 'a landline is not a mobile');

-- Nobody but the service role asks.
set role authenticated;
do $$ begin
    perform public.phone_access_decide('0551234567', 'aaaaaaaaaaaaaaaa', null, 'check', 's');
    raise exception 'EXPECTATION FAILED: a signed-in user asked the phone decision';
exception when insufficient_privilege then null;
end $$;
set role anon;
do $$ begin
    perform public.phone_access_bind('0551234567', gen_random_uuid(), 'aaaaaaaaaaaaaaaa', null, 'x');
    raise exception 'EXPECTATION FAILED: anyone bound a number';
exception when insufficient_privilege then null;
end $$;
reset role;

-- A new number: check says free, register is allowed, the Edge function creates the user, bind ties number and phone.
select pg_temp.expect_ph((public.phone_access_decide('0551234567', 'devicealpha00001', null, 'check', 'net1') ->> 'registered')::boolean = false, 'a new number is free');
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'devicealpha00001', null, 'register', 'net1') ->> 'decision' = 'register', 'register allowed');
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('60000000-0000-0000-0000-000000000001', 'phone-966551234567@users.sabbaq.invalid', '{"provider":"email"}'::jsonb, '{}'::jsonb),
    ('60000000-0000-0000-0000-000000000002', 'ph-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('60000000-0000-0000-0000-000000000003', 'phone-other@users.sabbaq.invalid', '{"provider":"email"}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('60000000-0000-0000-0000-000000000002');
select pg_temp.expect_ph((public.phone_access_bind('0551234567', '60000000-0000-0000-0000-000000000001', 'devicealpha00001', repeat('a', 64), 'سائق الجوال') ->> 'ok')::boolean, 'bound');
select pg_temp.expect_ph((select phone from public.drivers where id = '60000000-0000-0000-0000-000000000001') = '+966551234567', 'the driver row carries the number');
select pg_temp.expect_ph((public.phone_access_bind('0551234567', '60000000-0000-0000-0000-000000000003', 'devicebeta000002', null, 'x') ->> 'error') = 'taken', 'one account per number');
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'devicebeta000002', null, 'register', 'net1') ->> 'decision' = 'taken', 'register on a taken number');
select pg_temp.expect_ph((public.phone_access_decide('0551234567', 'devicebeta000002', null, 'check', 'net1') ->> 'registered')::boolean, 'now registered');

-- Signing in: the same phone (or the same hardware after a reset) opens; another phone does not.
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'devicealpha00001', null, 'login', 'net1') ->> 'decision' = 'login', 'the registered phone signs in');
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'devicealpha00001', null, 'login', 'net1') ->> 'email' = 'phone-966551234567@users.sabbaq.invalid', 'with the account e-mail for the session link');
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'devicebeta000002', null, 'login', 'net2') ->> 'decision' = 'other_device', 'knowing the number is not enough');
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'devicereset00003', repeat('a', 64), 'login', 'net2') ->> 'decision' = 'login', 'same hardware after a factory reset');
select pg_temp.expect_ph(public.phone_access_decide('0559999999', 'devicealpha00001', null, 'login', 'net2') ->> 'decision' = 'not_registered', 'an unknown number');
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'bad id!', null, 'login', 'net2') ->> 'decision' = 'bad_device', 'a malformed device id');

-- The administration: unverified at first, confirm, release for a new phone.
set role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.admin_verify_phone('60000000-0000-0000-0000-000000000001', true);
    raise exception 'EXPECTATION FAILED: a driver confirmed their own number';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', '60000000-0000-0000-0000-000000000002', false);
select pg_temp.expect_ph((public.admin_driver_detail('60000000-0000-0000-0000-000000000001') #>> '{account,phone_account,verified_at}') is null, 'unverified at first');
select public.admin_verify_phone('60000000-0000-0000-0000-000000000001', true);
select pg_temp.expect_ph((public.admin_driver_detail('60000000-0000-0000-0000-000000000001') #>> '{account,phone_account,verified_at}') is not null, 'confirmed by the administration');
select public.admin_release_phone('60000000-0000-0000-0000-000000000001');
select pg_temp.expect_ph((public.admin_driver_detail('60000000-0000-0000-0000-000000000001') #>> '{account,phone_account,device_bound}')::boolean = false, 'released');
reset role;
select pg_temp.expect_ph((select count(*) from public.verified_identity_digests('60000000-0000-0000-0000-000000000001') where kind = 'phone') = 1, 'a confirmed number is a verified identity');
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'devicebeta000002', null, 'login', 'net3') ->> 'decision' = 'login', 'after release the new phone signs in');
select pg_temp.expect_ph(public.phone_access_decide('0551234567', 'devicealpha00001', null, 'login', 'net3') ->> 'decision' = 'other_device', 'and the old phone no longer does');

-- Limits: ten tries an hour on one number.
delete from private.phone_access_attempts;
do $$ begin
    for i in 1..10 loop perform public.phone_access_decide('0557777777', 'devicealpha00001', null, 'check', 'net' || i); end loop;
end $$;
select pg_temp.expect_ph(public.phone_access_decide('0557777777', 'devicealpha00001', null, 'check', 'net99') ->> 'decision' = 'limited', 'a number is limited');

-- Deleting the account frees the number.
delete from public.drivers where id = '60000000-0000-0000-0000-000000000001';
delete from auth.users where id = '60000000-0000-0000-0000-000000000001';
select pg_temp.expect_ph(not exists (select 1 from private.phone_accounts where phone = '+966551234567'), 'the number goes with the account');
delete from private.phone_access_attempts;
delete from public.admins where user_id = '60000000-0000-0000-0000-000000000002';
delete from auth.users where id in ('60000000-0000-0000-0000-000000000002', '60000000-0000-0000-0000-000000000003');
