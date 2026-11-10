-- A new Saudi number signs up through Supabase Auth's /otp, which inserts the user with a temporary random password
-- and provider "phone" (0053). An e-mail or unnamed password signup stays refused.
\set ON_ERROR_STOP on

insert into auth.users (id, phone, raw_app_meta_data, encrypted_password)
values ('53000000-0000-0000-0000-000000000001', '+966553000001',
        '{"provider":"phone","providers":["phone"]}'::jsonb, '$2a$10$temporaryRandomOtpSignupHash');
select 1 / case when exists (select 1 from auth.users where id = '53000000-0000-0000-0000-000000000001')
    then 1 else 0 end as otp_signup_with_temporary_password_is_accepted;
select 1 / case when (select encrypted_password from auth.users where id = '53000000-0000-0000-0000-000000000001') = ''
    then 1 else 0 end as phone_account_keeps_no_password;

-- A password chosen later, by the owner or by whoever signed the number up first, is blanked too.
update auth.users set encrypted_password = '$2a$10$chosenByAnotherPerson' where id = '53000000-0000-0000-0000-000000000001';
select 1 / case when (select encrypted_password from auth.users where id = '53000000-0000-0000-0000-000000000001') = ''
    then 1 else 0 end as phone_account_password_change_is_blanked;

-- Not a customer until the code is verified.
select 1 / case when not public.is_supported_customer_identity('53000000-0000-0000-0000-000000000001')
    then 1 else 0 end as unconfirmed_phone_is_not_an_identity;
update auth.users set phone_confirmed_at = now() where id = '53000000-0000-0000-0000-000000000001';
select 1 / case when public.is_supported_customer_identity('53000000-0000-0000-0000-000000000001')
    then 1 else 0 end as confirmed_phone_is_an_identity;

do $$ begin
    insert into auth.users (id, email, raw_app_meta_data, encrypted_password)
    values ('53000000-0000-0000-0000-000000000002', 'mail@example.test',
            '{"provider":"email","providers":["email"]}'::jsonb, '$2a$blocked');
    raise exception 'EXPECTATION FAILED: e-mail password signup was accepted';
exception when invalid_parameter_value then null;
end $$;

do $$ begin
    insert into auth.users (id, email, encrypted_password)
    values ('53000000-0000-0000-0000-000000000003', 'unnamed@example.test', '$2a$blocked');
    raise exception 'EXPECTATION FAILED: password signup without a provider was accepted';
exception when invalid_parameter_value then null;
end $$;

-- A Google account cannot be given a password afterwards.
insert into auth.users (id, email, raw_app_meta_data)
values ('53000000-0000-0000-0000-000000000004', 'g@example.test', '{"provider":"google","providers":["google"]}'::jsonb);
do $$ begin
    update auth.users set encrypted_password = '$2a$blocked' where id = '53000000-0000-0000-0000-000000000004';
    raise exception 'EXPECTATION FAILED: a Google account was given a password';
exception when invalid_parameter_value then null;
end $$;

delete from auth.users where id in ('53000000-0000-0000-0000-000000000001', '53000000-0000-0000-0000-000000000004');
