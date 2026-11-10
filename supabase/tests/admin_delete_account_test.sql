-- The administration deletes an account permanently (0039).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_del(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_del(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, phone, phone_confirmed_at, raw_app_meta_data, raw_user_meta_data) values
    ('fb000000-0000-0000-0000-000000000001', 'del-boss@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fb000000-0000-0000-0000-000000000002', 'del-other-admin@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fb000000-0000-0000-0000-000000000003', null, '+966512390003', now(), '{"provider":"phone","providers":["phone"]}'::jsonb, '{}'::jsonb),
    ('fb000000-0000-0000-0000-000000000004', 'del-former-admin@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fb000000-0000-0000-0000-000000000005', 'del-former-admin2@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fb000000-0000-0000-0000-000000000006', null, '+966512390006', now(), '{"provider":"phone","providers":["phone"]}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fb000000-0000-0000-0000-000000000001'), ('fb000000-0000-0000-0000-000000000002');
update public.commercial_policy set trial_enabled = true, trial_days = 3 where singleton;

-- A driver who consumed a trial and paid once, with a message the administration sent.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000003', false);
select public.ensure_driver_profile('Driver To Delete');
select public.license_status('device-admin-del-0001', 1);
select pg_temp.expect_del((public.start_trial('device-admin-del-0001', 1) ->> 'created')::boolean, 'the driver consumed a trial');
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000006', false);
select public.ensure_driver_profile('Other Driver');
reset role;
insert into public.payment_requests (driver_id, months, amount_minor, transfer_reference, status)
values ('fb000000-0000-0000-0000-000000000003', 1, 10000, 'DEL-0039-A', 'approved'),
       ('fb000000-0000-0000-0000-000000000003', 1, 10000, 'DEL-0039-B', 'pending');
update public.drivers set has_ever_paid = true where id = 'fb000000-0000-0000-0000-000000000003';
-- Written as an administrator: the audit trigger copies the row, and the copy names the driver.
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000001', false);
insert into public.driver_notifications (driver_id, title, body)
values ('fb000000-0000-0000-0000-000000000003', 'A title', 'A message body');
select pg_temp.expect_del(exists (select 1 from public.audit_log where detail::text like '%fb000000-0000-0000-0000-000000000003%'),
    'the audit log names the driver before the deletion');

-- Nobody but the administration has a route.
set role anon;
do $$ begin
    perform public.admin_delete_account('fb000000-0000-0000-0000-000000000006', 'DELETE');
    raise exception 'EXPECTATION FAILED: anon deleted an account';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    perform public.admin_account_deletion_check('fb000000-0000-0000-0000-000000000006');
    raise exception 'EXPECTATION FAILED: anon read a deletion check';
exception when insufficient_privilege then null;
end $$;
set role authenticated;
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000006', false);
do $$ begin
    perform public.admin_delete_account('fb000000-0000-0000-0000-000000000003', 'DELETE');
    raise exception 'EXPECTATION FAILED: a driver deleted an account';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    perform public.admin_account_deletion_check('fb000000-0000-0000-0000-000000000003');
    raise exception 'EXPECTATION FAILED: a driver read a deletion check';
exception when insufficient_privilege then null;
end $$;

-- What the administrator reads before confirming, and what is refused.
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_del(
    (public.admin_account_deletion_check('fb000000-0000-0000-0000-000000000003') ->> 'approved_transfers')::int = 1
    and (public.admin_account_deletion_check('fb000000-0000-0000-0000-000000000003') ->> 'pending_transfers')::int = 1
    and (public.admin_account_deletion_check('fb000000-0000-0000-0000-000000000003') ->> 'ok')::boolean, 'the check counts what goes');
select pg_temp.expect_del(public.admin_account_deletion_check('fb000000-0000-0000-0000-000000000001') ->> 'error' = 'self', 'not oneself (check)');
select pg_temp.expect_del(public.admin_delete_account('fb000000-0000-0000-0000-000000000001', 'DELETE') ->> 'error' = 'self', 'not oneself');
select pg_temp.expect_del(public.admin_delete_account('fb000000-0000-0000-0000-000000000002', 'DELETE') ->> 'error' = 'admin_account', 'not an administrator');
select pg_temp.expect_del(public.admin_delete_account('fb000000-0000-0000-0000-0000000000ff', 'DELETE') ->> 'error' = 'not_found', 'an unknown account');
select pg_temp.expect_del(public.admin_delete_account('fb000000-0000-0000-0000-000000000003', 'delete') ->> 'error' = 'confirmation_required'
    and public.admin_delete_account('fb000000-0000-0000-0000-000000000003', null) ->> 'error' = 'confirmation_required', 'the exact word only');
reset role;
select pg_temp.expect_del((select count(*) = 3 from auth.users where id in ('fb000000-0000-0000-0000-000000000001',
    'fb000000-0000-0000-0000-000000000002', 'fb000000-0000-0000-0000-000000000003')), 'a refusal deletes nothing');

create temp table del_baseline as select (select count(*) from public.deleted_identity_tombstones) as tombstones;
grant select on del_baseline to authenticated;

-- The deletion.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_del((public.admin_delete_account('fb000000-0000-0000-0000-000000000003', 'DELETE') ->> 'ok')::boolean, 'the administrator deletes the account');
select pg_temp.expect_del(public.admin_delete_account('fb000000-0000-0000-0000-000000000003', 'DELETE') ->> 'error' = 'not_found', 'deleted once');
reset role;
select pg_temp.expect_del(
    not exists (select 1 from auth.users where id = 'fb000000-0000-0000-0000-000000000003')
    and not exists (select 1 from public.drivers where id = 'fb000000-0000-0000-0000-000000000003')
    and not exists (select 1 from public.trial_claims where account_id = 'fb000000-0000-0000-0000-000000000003')
    and not exists (select 1 from public.payment_requests where driver_id = 'fb000000-0000-0000-0000-000000000003')
    and not exists (select 1 from public.driver_notifications where driver_id = 'fb000000-0000-0000-0000-000000000003'),
    'every row keyed to the account is gone');
select pg_temp.expect_del(exists (select 1 from public.drivers where id = 'fb000000-0000-0000-0000-000000000006'), 'another driver is untouched');
select pg_temp.expect_del(
    not exists (select 1 from public.audit_log where actor = 'fb000000-0000-0000-0000-000000000003'
        or target = 'fb000000-0000-0000-0000-000000000003' or detail::text like '%fb000000-0000-0000-0000-000000000003%'),
    'no audit row names the deleted account, not even the rows the deletion itself removed');
select pg_temp.expect_del((select actor = 'fb000000-0000-0000-0000-000000000001' and target is null and (detail ->> 'approved_transfers')::int = 1
        and (detail ->> 'has_paid')::boolean and (detail ->> 'trial_consumed')::boolean
    from public.audit_log where action = 'admin_account_deleted' order by id desc limit 1), 'the acting administrator is on record');
select pg_temp.expect_del((select count(*) from public.deleted_identity_tombstones) = (select tombstones from del_baseline) + 2,
    'the phone and the device cannot take a second trial');

-- The trigger audits administrators again after the erasure ended.
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000001', false);
create temp table del_after as select count(*) as n from public.audit_log where action = 'driver_notifications_insert';
insert into public.driver_notifications (driver_id, title, body) values ('fb000000-0000-0000-0000-000000000006', 'Next title', 'Next body');
select pg_temp.expect_del((select count(*) from public.audit_log where action = 'driver_notifications_insert') = (select n from del_after) + 1, 'auditing resumes');

-- A former administrator's generated codes do not block a deletion, by the administration or by themselves.
insert into public.activation_codes (code, days, created_by) values
    ('DE39-0000-0000-0001', 30, 'fb000000-0000-0000-0000-000000000004'),
    ('DE39-0000-0000-0002', 30, 'fb000000-0000-0000-0000-000000000005');
set role authenticated;
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_del((public.admin_delete_account('fb000000-0000-0000-0000-000000000004', 'DELETE') ->> 'ok')::boolean, 'a former administrator is deleted');
select set_config('request.jwt.claim.sub', 'fb000000-0000-0000-0000-000000000005', false);
select pg_temp.expect_del((public.delete_my_account('DELETE') ->> 'ok')::boolean, 'a former administrator deletes their own account');
reset role;
select pg_temp.expect_del((select count(*) = 2 and bool_and(created_by is null) from public.activation_codes where code like 'DE39-%'), 'the codes stay, without their creator');

select pg_temp.expect_del(not has_function_privilege('authenticated', 'private.erase_account(uuid)', 'execute'), 'erasure is not client-callable');
select set_config('request.jwt.claim.sub', '', false);
