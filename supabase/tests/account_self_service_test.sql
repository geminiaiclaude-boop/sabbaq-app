-- 0096: «حسابي» serves itself: a Google driver adds a phone number once (never another account's, never a second one);
-- a name is changed; a phone sign-in changes its password with the current one, five wrong guesses an hour at most;
-- the driver reads their own subscription history only.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ph(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

insert into auth.users (id, email) values ('fa960000-0000-0000-0000-000000000001', 'g1@test'), ('fa960000-0000-0000-0000-000000000002', 'g2@test')
on conflict do nothing;
insert into public.drivers (id, full_name, phone) values ('fa960000-0000-0000-0000-000000000001', 'G One', null),
                                                     ('fa960000-0000-0000-0000-000000000002', 'G Two', '+966500000222')
on conflict (id) do update set phone = excluded.phone;

set role authenticated;
select set_config('request.jwt.claim.sub', 'fa960000-0000-0000-0000-000000000001', false);
select set_config('request.jwt.claims', '{"sub":"fa960000-0000-0000-0000-000000000001","role":"authenticated"}', false);
select pg_temp.expect_ph((public.my_phone() ->> 'has_phone')::boolean = false, 'no number yet');
select pg_temp.expect_ph(public.set_my_phone('123') ->> 'error' = 'bad_phone', 'a number that is not one');
select pg_temp.expect_ph(public.set_my_phone('0500000222') ->> 'error' = 'taken', 'another driver''s number');
select pg_temp.expect_ph((public.set_my_phone('٠٥٠٠٠٠٠١١١') ->> 'ok')::boolean, 'added, Arabic digits read');
select pg_temp.expect_ph(public.my_phone() ->> 'masked' = '•••• 0111', 'shown masked');
select pg_temp.expect_ph((public.set_my_phone('0500000111') ->> 'ok')::boolean, 'the same number again is fine');
select pg_temp.expect_ph(public.set_my_phone('0500000333') ->> 'error' = 'has_phone', 'a second number goes through the administration');
reset role;
select pg_temp.expect_ph((select phone from public.drivers where id = 'fa960000-0000-0000-0000-000000000001') = '+966500000111', 'stored in E.164');
select pg_temp.expect_ph(exists (select 1 from public.audit_log where action = 'phone_added' and target = 'fa960000-0000-0000-0000-000000000001'), 'audited');
-- The name.
set role authenticated;
select pg_temp.expect_ph(public.set_my_name('x') ->> 'error' = 'bad_name', 'a name of one letter');
select pg_temp.expect_ph(public.set_my_name('  محمد   سعد ') ->> 'name' = 'محمد سعد', 'trimmed, spaces folded');
reset role;
select pg_temp.expect_ph((select full_name from public.drivers where id = 'fa960000-0000-0000-0000-000000000001') = 'محمد سعد', 'name stored');

-- The password: Google accounts have none to change; a phone sign-in changes it with the current one.
set role authenticated;
select pg_temp.expect_ph(public.change_my_password('a', 'bbbbbb') ->> 'error' = 'not_phone_account', 'a Google account has no password here');
reset role;
insert into private.phone_accounts (phone, user_id, password_hash) values ('+966500000111', 'fa960000-0000-0000-0000-000000000001',
    extensions.crypt('old-pass', extensions.gen_salt('bf', 4)));
set role authenticated;
select pg_temp.expect_ph(public.change_my_password('wrong', 'new-pass') ->> 'error' = 'wrong_password', 'the current password is checked');
select pg_temp.expect_ph(public.change_my_password('old-pass', '123') ->> 'error' = 'weak_password', 'a new password of six characters at least');
select pg_temp.expect_ph((public.change_my_password('old-pass', 'new-pass') ->> 'ok')::boolean, 'changed');
reset role;
select pg_temp.expect_ph((select extensions.crypt('new-pass', password_hash) = password_hash from private.phone_accounts where user_id = 'fa960000-0000-0000-0000-000000000001'), 'the new one works');
set role authenticated;
select public.change_my_password('wrong', 'x') from generate_series(1, 5);
select pg_temp.expect_ph(public.change_my_password('new-pass', 'newer-pass') ->> 'error' = 'too_many', 'five wrong guesses stop it for an hour');
reset role;

-- The history: one's own transfers and codes only, never a code's value.
insert into public.payment_requests (driver_id, months, amount_minor, transfer_reference, status, admin_note)
values ('fa960000-0000-0000-0000-000000000001', 1, 4900, 'REF-96-A', 'rejected', 'المبلغ ناقص'),
       ('fa960000-0000-0000-0000-000000000002', 3, 9900, 'REF-96-B', 'approved', null);
set role authenticated;
select pg_temp.expect_ph(jsonb_array_length(public.my_subscription_history() -> 'transfers') = 1, 'only one''s own requests');
select pg_temp.expect_ph(public.my_subscription_history() #>> '{transfers,0,note}' = 'المبلغ ناقص', 'the rejection reason is shown');
select pg_temp.expect_ph(public.my_subscription_history()::text !~ 'REF-96', 'no transfer reference in the answer');
reset role;
delete from public.payment_requests where transfer_reference like 'REF-96-%';
delete from private.phone_accounts where user_id = 'fa960000-0000-0000-0000-000000000001';
delete from private.password_change_tries where user_id = 'fa960000-0000-0000-0000-000000000001';
delete from public.drivers where id in ('fa960000-0000-0000-0000-000000000001', 'fa960000-0000-0000-0000-000000000002');
