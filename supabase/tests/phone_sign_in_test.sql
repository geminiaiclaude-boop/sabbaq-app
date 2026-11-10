-- 0060: sign in with a phone number and a password, no SMS code.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ph(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ph(boolean, text) to authenticated, anon;

create or replace function pg_temp.ask(p_phone text, p_password text, p_action text, p_reset text default null)
returns jsonb language sql as $$
    select public.phone_access_decide(p_phone, 'devicealpha00001', null, p_password, p_reset, p_action, 'net-' || md5(random()::text))
$$;

reset role;
delete from private.phone_access_attempts;
select pg_temp.expect_ph(private.phone_e164('0551234567') = '+966551234567', 'Saudi 05 number');
select pg_temp.expect_ph(private.phone_e164('٠٥٥١٢٣٤٥٦٧') = '+966551234567', 'Arabic digits');
select pg_temp.expect_ph(private.phone_e164('00966 55 123 4567') = '+966551234567', 'international with 00');
select pg_temp.expect_ph(private.phone_e164('0791234567') = '+962791234567', 'Jordan 07 number');
select pg_temp.expect_ph(private.phone_e164('0161234567') is null, 'a landline is not a mobile');
select pg_temp.expect_ph(not private.phone_password_ok('12345') and not private.phone_password_ok(' abcdef') and private.phone_password_ok('abc123'), 'password rule');

-- Nobody but the service role asks or binds.
set role authenticated;
do $$ begin
    perform public.phone_access_decide('0551234567', 'aaaaaaaaaaaaaaaa', null, 'secret1', null, 'check', 's');
    raise exception 'EXPECTATION FAILED: a signed-in user asked the phone decision';
exception when insufficient_privilege then null;
end $$;
set role anon;
do $$ begin
    perform public.phone_access_bind('0551234567', gen_random_uuid(), 'aaaaaaaaaaaaaaaa', null, 'secret1', 'x');
    raise exception 'EXPECTATION FAILED: anyone bound a number';
exception when insufficient_privilege then null;
end $$;
reset role;

-- A new number: free; register needs a usable password; bind keeps only the bcrypt hash.
select pg_temp.expect_ph((pg_temp.ask('0551234567', null, 'check') ->> 'registered')::boolean = false, 'a new number is free');
select pg_temp.expect_ph(pg_temp.ask('0551234567', '123', 'register') ->> 'decision' = 'weak_password', 'a short password');
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'sabbaq2026', 'register') ->> 'decision' = 'register', 'register allowed');
insert into auth.users (id, email, phone, raw_app_meta_data, raw_user_meta_data) values
    ('60000000-0000-0000-0000-000000000005', 'placeholder@example.test', null, '{}'::jsonb, '{}'::jsonb);
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('60000000-0000-0000-0000-000000000001', 'phone-966551234567@users.sabbaq.invalid', '{"provider":"email"}'::jsonb, '{}'::jsonb);
insert into auth.users (id, email, phone, raw_app_meta_data, raw_user_meta_data) values
    ('60000000-0000-0000-0000-000000000002', 'ph-admin@example.test', null, '{}'::jsonb, '{}'::jsonb),
    ('60000000-0000-0000-0000-000000000003', 'phone-other@users.sabbaq.invalid', null, '{"provider":"email"}'::jsonb, '{}'::jsonb),
    ('60000000-0000-0000-0000-000000000004', null, '966558888888', '{"provider":"phone"}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('60000000-0000-0000-0000-000000000002');
insert into public.drivers (id, full_name, phone) values ('60000000-0000-0000-0000-000000000003', 'سائق آخر', '0557777777') on conflict (id) do nothing;
select pg_temp.expect_ph((public.phone_access_bind('0551234567', '60000000-0000-0000-0000-000000000001', 'devicealpha00001', null, 'sabbaq2026', 'سائق الجوال') ->> 'ok')::boolean, 'bound');
select pg_temp.expect_ph((select phone from public.drivers where id = '60000000-0000-0000-0000-000000000001') = '+966551234567', 'the driver row carries the number');
select pg_temp.expect_ph((select password_hash from private.phone_accounts where phone = '+966551234567') like '$2a$10$%', 'a bcrypt hash, never the password');
select pg_temp.expect_ph((select coalesce(encrypted_password, '') from auth.users where id = '60000000-0000-0000-0000-000000000001') = '', 'Supabase Auth keeps no password');
select pg_temp.expect_ph((public.phone_access_bind('0551234567', '60000000-0000-0000-0000-000000000003', 'devicebeta000002', null, 'other123', 'x') ->> 'error') = 'taken', 'one account per number');
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'other123', 'register') ->> 'decision' = 'taken', 'register on a taken number');
select pg_temp.expect_ph(pg_temp.ask('0558888888', 'other123', 'register') ->> 'decision' = 'taken', 'an SMS-confirmed number on another account');
select pg_temp.expect_ph(pg_temp.ask('0557777777', 'other123', 'register') ->> 'decision' = 'taken', 'another driver''s number');

-- 0065: a phone sign-in account gets the free trial like a Google one (it got unsupported_or_unverified_identity).
select pg_temp.expect_ph(public.is_supported_customer_identity('60000000-0000-0000-0000-000000000001'), 'a phone sign-in account is a supported identity');
set role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-0000-0000-000000000001', false);
create temp table tr as select public.start_trial('phonepasswordtestdevice01', 200) r;
reset role;
select pg_temp.expect_ph((select (r ->> 'ok')::boolean and (r ->> 'created')::boolean from tr), 'the trial starts: ' || (select r::text from tr));
delete from public.trial_claims where account_id = '60000000-0000-0000-0000-000000000001';
delete from public.trial_device_claims where account_id = '60000000-0000-0000-0000-000000000001';
update public.drivers set trial_until = null, device_id = null, device_bound_at = null where id = '60000000-0000-0000-0000-000000000001';

-- Signing in: the password opens from any phone; a wrong one never does.
delete from private.phone_access_attempts;
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'sabbaq2026', 'login') ->> 'decision' = 'login', 'the right password signs in');
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'sabbaq2026', 'login') ->> 'email' = 'phone-966551234567@users.sabbaq.invalid', 'with the account e-mail for the session link');
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'Sabbaq2026', 'login') ->> 'decision' = 'wrong_password', 'a wrong password');
select pg_temp.expect_ph(pg_temp.ask('0551234567', null, 'login') ->> 'decision' = 'wrong_password', 'no password');
select pg_temp.expect_ph(pg_temp.ask('0559999999', 'sabbaq2026', 'login') ->> 'decision' = 'not_registered', 'an unknown number');

-- The administration: unverified at first, confirm, and a code for a forgotten password.
set role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.admin_verify_phone('60000000-0000-0000-0000-000000000001', true);
    raise exception 'EXPECTATION FAILED: a driver confirmed their own number';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    perform public.admin_password_reset_code('60000000-0000-0000-0000-000000000001');
    raise exception 'EXPECTATION FAILED: a driver made their own reset code';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', '60000000-0000-0000-0000-000000000002', false);
select pg_temp.expect_ph((public.admin_driver_detail('60000000-0000-0000-0000-000000000001') #>> '{account,phone_account,verified_at}') is null, 'unverified at first');
select public.admin_verify_phone('60000000-0000-0000-0000-000000000001', true);
select pg_temp.expect_ph((public.admin_driver_detail('60000000-0000-0000-0000-000000000001') #>> '{account,phone_account,verified_at}') is not null, 'confirmed by the administration');
create temp table tc as select public.admin_password_reset_code('60000000-0000-0000-0000-000000000001') r;
select pg_temp.expect_ph((public.admin_driver_detail('60000000-0000-0000-0000-000000000001') #>> '{account,phone_account,reset_until}') is not null, 'a reset is open');
reset role;
select pg_temp.expect_ph((select r ->> 'code' from tc) ~ '^[0-9]{6}$', 'six digits');
select pg_temp.expect_ph((select r ->> 'phone' from tc) = '+966551234567', 'the code names the account''s own number');
select pg_temp.expect_ph((select count(*) from public.verified_identity_digests('60000000-0000-0000-0000-000000000001') where kind = 'phone') = 1, 'a confirmed number is a verified identity');
delete from private.phone_access_attempts;
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'newpass1', 'login', case when (select r ->> 'code' from tc) = '000000' then '111111' else '000000' end) ->> 'decision' = 'wrong_reset', 'a wrong code');
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'newpass1', 'login', (select r ->> 'code' from tc)) ->> 'decision' = 'login', 'the code sets the new password');
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'sabbaq2026', 'login') ->> 'decision' = 'wrong_password', 'the old password no longer works');
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'newpass1', 'login') ->> 'decision' = 'login', 'the new one does');
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'another1', 'login', (select r ->> 'code' from tc)) ->> 'decision' = 'wrong_reset', 'a code works once');
-- Five wrong codes close a reset.
set role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-0000-0000-000000000002', false);
create temp table tc2 as select public.admin_password_reset_code('60000000-0000-0000-0000-000000000001') ->> 'code' code;
reset role;
delete from private.phone_access_attempts;
do $$ begin
    for i in 1..5 loop perform pg_temp.ask('0551234567', 'another1', 'login', lpad(i::text, 6, '9')); end loop;
end $$;
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'another1', 'login', (select code from tc2)) ->> 'decision' = 'wrong_reset', 'five wrong tries close the reset');

-- Limits: ten wrong passwords an hour, twenty a day lock the password, never the recovery.
delete from private.phone_access_attempts;
do $$ begin
    for i in 1..10 loop perform pg_temp.ask('0551234567', 'guess' || i || 'x', 'login'); end loop;
end $$;
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'newpass1', 'login') ->> 'decision' = 'limited', 'ten wrong passwords lock the hour');
select pg_temp.expect_ph((pg_temp.ask('0551234567', null, 'check') ->> 'registered')::boolean, 'checks are not locked by someone else''s guesses');
delete from private.phone_access_attempts;
insert into private.phone_access_attempts (at, sender, phone, outcome)
    select now() - interval '3 hours', 'x' || g, '+966551234567', 'wrong_password' from generate_series(1, 20) g;
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'newpass1', 'login') ->> 'decision' = 'limited', 'twenty wrong passwords lock the day');
-- During that lockout the owner still recovers: a fresh code works, and making it clears the wrong tries.
set role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-0000-0000-000000000002', false);
create temp table tc3 as select public.admin_password_reset_code('60000000-0000-0000-0000-000000000001') ->> 'code' code;
reset role;
insert into private.phone_access_attempts (at, sender, phone, outcome)
    select now(), 'y' || g, '+966551234567', 'wrong_password' from generate_series(1, 20) g;
select pg_temp.expect_ph(pg_temp.ask('0551234567', 'recovered1', 'login', (select code from tc3)) ->> 'decision' = 'login', 'the code works during a lockout');

-- Deleting the account frees the number.
delete from public.drivers where id = '60000000-0000-0000-0000-000000000001';
delete from auth.users where id = '60000000-0000-0000-0000-000000000001';
select pg_temp.expect_ph(not exists (select 1 from private.phone_accounts where phone = '+966551234567'), 'the number goes with the account');
delete from private.phone_access_attempts;
delete from public.drivers where id = '60000000-0000-0000-0000-000000000003';
delete from public.admins where user_id = '60000000-0000-0000-0000-000000000002';
delete from auth.users where id in ('60000000-0000-0000-0000-000000000002', '60000000-0000-0000-0000-000000000003', '60000000-0000-0000-0000-000000000004', '60000000-0000-0000-0000-000000000005');

-- 0061–0063: Supabase Auth's admin createUser writes a random hash and confirms in later writes; the signup guard used to
-- refuse it (production, 2026-11-09). Now the phone address always passes and never keeps a password, in any write order.
insert into auth.users (id, email, email_confirmed_at, encrypted_password, raw_app_meta_data, raw_user_meta_data) values
    ('61000000-0000-0000-0000-000000000001', 'phone-966500000071@users.sabbaq.invalid', null, '$2a$10$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyzABCDE',
     '{"provider":"email"}'::jsonb, '{}'::jsonb);
update auth.users set email_confirmed_at = now(), raw_app_meta_data = raw_app_meta_data || '{"providers":["email"]}'::jsonb,
                      encrypted_password = '$2a$10$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyzABCDE'
where id = '61000000-0000-0000-0000-000000000001';
select pg_temp.expect_ph((select encrypted_password from auth.users where id = '61000000-0000-0000-0000-000000000001') = '', 'the phone account keeps no password');
-- With no number behind it, that address is a squatter the Edge function removes; a real account is never one.
select pg_temp.expect_ph(public.phone_access_squatter('phone-966500000071@users.sabbaq.invalid') is null, 'a sign-up in progress is never a squatter (0064)');
update auth.users set created_at = now() - interval '11 minutes' where id = '61000000-0000-0000-0000-000000000001';
select pg_temp.expect_ph(public.phone_access_squatter('phone-966500000071@users.sabbaq.invalid') = '61000000-0000-0000-0000-000000000001', 'an old orphan is a squatter');
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('61000000-0000-0000-0000-000000000004', 'phone-966551231111@users.sabbaq.invalid', '{"provider":"email"}'::jsonb, '{}'::jsonb);
select public.phone_access_bind('0551231111', '61000000-0000-0000-0000-000000000004', 'devicealpha00001', null, 'realpass1', 'سائق حقيقي');
select pg_temp.expect_ph(public.phone_access_squatter('phone-966551231111@users.sabbaq.invalid') is null, 'a real account is never a squatter');
select pg_temp.expect_ph(public.phone_access_squatter('someone@example.test') is null, 'only phone sign-in addresses');
do $$ begin
    insert into auth.users (id, email, email_confirmed_at, encrypted_password, raw_app_meta_data, raw_user_meta_data) values
        ('61000000-0000-0000-0000-000000000003', 'someone@example.test', now(), '$2a$10$x', '{"provider":"email"}'::jsonb, '{}'::jsonb);
    raise exception 'EXPECTATION FAILED: an ordinary e-mail password sign-up passed';
exception when invalid_parameter_value then null;
end $$;
delete from public.drivers where id = '61000000-0000-0000-0000-000000000004';
delete from auth.users where id in ('61000000-0000-0000-0000-000000000001', '61000000-0000-0000-0000-000000000004');
