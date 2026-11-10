-- A failed sign-in reaches the administration without a session (0054): anonymous report, checked fields,
-- no digit run kept, daily caps, and only an administrator reads it.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_lh(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

delete from private.login_failures;
set role anon;
select set_config('request.headers', '{"x-forwarded-for":"10.0.0.1, 172.16.0.1"}', false);
select public.report_login_failure('otp_request', 'SMS-FAIL', 422, 'sms_send_failed',
    'Error sending confirmation OTP to provider: The phone number +966559212700 is unverified (21608); verify it at twilio.com/user/x or https://evil.example/pay now',
    'a1b2c3d4e5f60718', '2.0.4-20261108.1200', 'samsung', 34);
select public.report_login_failure('google', 'G-PLAY-TYPE_NO_CREDENTIAL', 0);
-- Refused quietly: an unknown step, a code with spaces, a status out of range.
select public.report_login_failure('sql', 'X1', 0);
select public.report_login_failure('google', 'drop table', 0);
select public.report_login_failure('google', 'G-X', 900);
reset role;

select pg_temp.expect_lh((select count(*) from private.login_failures) = 2, 'two valid reports kept, three refused');
select pg_temp.expect_lh((select detail from private.login_failures where code = 'SMS-FAIL') !~ '[0-9]{6,}',
    'no phone number or six-digit run is stored');
select pg_temp.expect_lh((select detail from private.login_failures where code = 'SMS-FAIL') like '%21608%',
    'the provider error code is kept');
select pg_temp.expect_lh((select detail from private.login_failures where code = 'SMS-FAIL') like '%unverified%',
    'the provider message itself is kept');

select pg_temp.expect_lh((select detail from private.login_failures where code = 'SMS-FAIL') !~* '(twilio\.com|evil|https?://)',
    'links and domains a caller wrote are removed');
select pg_temp.expect_lh(not exists (select 1 from private.login_failures where source like '%10.0.0.1%'),
    'the sender address itself is never stored');

-- The caps count the sender's address, which a caller cannot pick: changing the support id does not help.
set role anon;
select set_config('request.headers', '{"x-forwarded-for":"10.0.0.2"}', false);
select public.report_login_failure('otp_verify', 'OTP-EXPIRED', 400, 'otp_expired', null, lpad(to_hex(g), 16, '0')) from generate_series(1, 25) g;
select set_config('request.headers', '{"x-forwarded-for":"10.0.0.3"}', false);
select public.report_login_failure('otp_verify', 'OTP-EXPIRED', 400, 'otp_expired', null, 'ffffffffffffffff');
reset role;
select pg_temp.expect_lh((select count(*) from private.login_failures where code = 'OTP-EXPIRED') = 21,
    'one sender reports at most 20 a day whatever support id it claims, and another sender still can');

-- A caller writing its own first X-Forwarded-For hop is still the proxy's last hop, and Cloudflare's address wins.
set role anon;
select set_config('request.headers', json_build_object('x-forwarded-for', '1.1.1.' || g || ', 10.0.0.9')::text, false),
       public.report_login_failure('otp_request', 'NET', 0) from generate_series(1, 25) g;
select set_config('request.headers', json_build_object('x-forwarded-for', '1.1.1.' || g || ', 10.0.0.9', 'cf-connecting-ip', '10.0.0.8')::text, false),
       public.report_login_failure('otp_request', 'LOCAL', 0) from generate_series(1, 25) g;
reset role;
select pg_temp.expect_lh((select count(*) from private.login_failures where code = 'NET') = 20, 'a forged first hop does not escape the cap');
select pg_temp.expect_lh((select count(*) from private.login_failures where code = 'LOCAL') = 20, 'the Cloudflare address is the sender');
delete from private.login_failures where code in ('NET', 'LOCAL');

-- Nobody but an administrator reads it.
select pg_temp.expect_lh(not has_table_privilege('anon', 'private.login_failures', 'select')
    and not has_table_privilege('authenticated', 'private.login_failures', 'select'), 'the table is closed to clients');
select pg_temp.expect_lh(not has_function_privilege('anon', 'public.admin_login_health(int)', 'execute'), 'anon cannot read the card');

insert into auth.users (id, email, raw_app_meta_data, last_sign_in_at)
values ('54000000-0000-0000-0000-000000000001', 'lh-admin@example.test', '{"provider":"google","providers":["google"]}'::jsonb, now());
insert into public.admins (user_id) values ('54000000-0000-0000-0000-000000000001');
insert into auth.users (id, email) values ('54000000-0000-0000-0000-000000000002', 'lh-driver@example.test');

set role authenticated;
select set_config('request.jwt.claim.sub', '54000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_login_health(7);
    raise exception 'EXPECTATION FAILED: a driver read the sign-in failures';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', '54000000-0000-0000-0000-000000000001', false);
create temp table lh as select public.admin_login_health(7) r;
reset role;
select pg_temp.expect_lh((select jsonb_array_length(r -> 'groups') from lh) = 3, 'failures grouped by cause');
select pg_temp.expect_lh((select (g ->> 'n')::int from lh, jsonb_array_elements(r -> 'groups') g where g ->> 'code' = 'OTP-EXPIRED') = 21,
    'a group counts its reports');
select pg_temp.expect_lh((select (g ->> 'devices')::int from lh, jsonb_array_elements(r -> 'groups') g where g ->> 'code' = 'OTP-EXPIRED') = 2,
    'devices are counted by sender, not by the support ids a caller claims');
select pg_temp.expect_lh((select (r -> 'signins' ->> 'google_users')::int from lh) >= 1, 'successful sign-ins are counted');
select pg_temp.expect_lh((select jsonb_array_length(r -> 'recent') from lh) = 23, 'the latest failures are listed');

delete from private.login_failures;
delete from public.admins where user_id = '54000000-0000-0000-0000-000000000001';
delete from auth.users where id in ('54000000-0000-0000-0000-000000000001', '54000000-0000-0000-0000-000000000002');
