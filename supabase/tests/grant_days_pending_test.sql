-- An extension by the administration activates a pending account (0082): a new driver with no trial who is paid for
-- outside the app must be able to work after «extend by days», as after a transfer approval or a code.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_gd(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('82000000-0000-0000-0000-000000000001', 'grant-admin@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{"full_name":"Grant Admin"}'::jsonb),
    ('82000000-0000-0000-0000-000000000002', 'grant-pending@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{"full_name":"Grant Pending"}'::jsonb),
    ('82000000-0000-0000-0000-000000000003', 'grant-banned@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{"full_name":"Grant Banned"}'::jsonb);
insert into public.admins (user_id) values ('82000000-0000-0000-0000-000000000001');

set role authenticated;
select set_config('request.jwt.claim.sub', '82000000-0000-0000-0000-000000000002', false);
select public.ensure_driver_profile('Grant Pending');
select set_config('sabbaq.gd_before', public.license_status('grant-pending-device-0002', 1) ->> 'state', false);
select set_config('request.jwt.claim.sub', '82000000-0000-0000-0000-000000000003', false);
select public.ensure_driver_profile('Grant Banned');

-- The administration extends the new driver by a month: that is a payment recorded outside the app (0066).
select set_config('request.jwt.claim.sub', '82000000-0000-0000-0000-000000000001', false);
select public.admin_grant_days('82000000-0000-0000-0000-000000000002', 30, null, gen_random_uuid());
select set_config('request.jwt.claim.sub', '82000000-0000-0000-0000-000000000002', false);
select set_config('sabbaq.gd_after', public.license_status('grant-pending-device-0002', 1) ->> 'state', false);
select set_config('sabbaq.gd_until', public.license_status('grant-pending-device-0002', 1) ->> 'valid_until', false);
reset role;

select pg_temp.expect_gd(current_setting('sabbaq.gd_before', true) = 'pending', 'a new driver starts pending');
select pg_temp.expect_gd(current_setting('sabbaq.gd_after', true) = 'active', 'an extension by the administration activates a pending account');
select pg_temp.expect_gd(current_setting('sabbaq.gd_until', true)::timestamptz > now() + interval '29 days', 'the extension is the month that was granted');
select pg_temp.expect_gd((select status = 'active' from public.drivers where id = '82000000-0000-0000-0000-000000000002'), 'the account row is active');

-- Days taken away change no status: a suspension by «pending» stays, and so does a ban.
update public.drivers set status = 'pending' where id = '82000000-0000-0000-0000-000000000002';
update public.drivers set status = 'banned' where id = '82000000-0000-0000-0000-000000000003';
set role authenticated;
select set_config('request.jwt.claim.sub', '82000000-0000-0000-0000-000000000001', false);
select public.admin_grant_days('82000000-0000-0000-0000-000000000002', -5, null, gen_random_uuid());
-- A banned account gets no days at all (0133, audit 06): refused, so it is never extended behind the ban.
do $$ begin
    perform public.admin_grant_days('82000000-0000-0000-0000-000000000003', 30, null, gen_random_uuid());
    raise exception 'EXPECTATION FAILED: a banned account was given days';
exception when others then if sqlerrm <> 'driver_blocked' then raise; end if;
end $$;
reset role;
select pg_temp.expect_gd((select status = 'pending' from public.drivers where id = '82000000-0000-0000-0000-000000000002'), 'days taken away activate nothing');
select pg_temp.expect_gd((select status = 'banned' from public.drivers where id = '82000000-0000-0000-0000-000000000003'), 'an extension never lifts a ban');
select pg_temp.expect_gd((select count(*) = 2 from public.audit_log where action = 'grant_days' and actor = '82000000-0000-0000-0000-000000000001'), 'every extension done is in the audit log');
