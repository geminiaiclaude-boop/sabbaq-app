-- The administration's full control (0030): home numbers, new list filters, revenue, the audit
-- log, administrators, a message to one group of drivers, and the drivers file.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_v2(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_v2(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, phone, raw_app_meta_data, raw_user_meta_data) values
    ('fa500000-0000-0000-0000-000000000001', 'v2-admin@example.test', null, '{}'::jsonb, '{}'::jsonb),
    ('fa500000-0000-0000-0000-000000000002', 'v2-helper@example.test', null, '{}'::jsonb, '{}'::jsonb),
    ('fa500000-0000-0000-0000-000000000003', null, '966500000531', '{}'::jsonb, '{}'::jsonb),
    ('fa500000-0000-0000-0000-000000000004', null, '966500000532', '{}'::jsonb, '{}'::jsonb),
    ('fa500000-0000-0000-0000-000000000005', null, '966500000533', '{}'::jsonb, '{}'::jsonb),
    ('fa500000-0000-0000-0000-000000000006', null, '966500000534', '{}'::jsonb, '{}'::jsonb);
-- Signed in: the administrator, the helper and the first driver; the twin addresses make one ambiguous e-mail.
update auth.users set last_sign_in_at = now() where id in ('fa500000-0000-0000-0000-000000000001', 'fa500000-0000-0000-0000-000000000002',
    'fa500000-0000-0000-0000-000000000003');
insert into auth.users (id, email, last_sign_in_at, raw_app_meta_data, raw_user_meta_data) values
    ('fa500000-0000-0000-0000-000000000007', 'v2-twin@example.test', now(), '{}'::jsonb, '{}'::jsonb),
    ('fa500000-0000-0000-0000-000000000008', 'V2-Twin@example.test', now(), '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fa500000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, status, trial_until, pro_until, phone) values
    ('fa500000-0000-0000-0000-000000000003', 'زد ينتهي قريبا', 'active', now() + interval '2 days', null, '+966500000531'),
    ('fa500000-0000-0000-0000-000000000004', 'زد مشترك طويل', 'active', null, now() + interval '60 days', '+966500000532'),
    ('fa500000-0000-0000-0000-000000000005', 'زد ينتظر الدفع', 'pending', null, null, '+966500000533'),
    ('fa500000-0000-0000-0000-000000000006', 'زد موقوف', 'banned', now() + interval '1 day', null, '+966500000534')
on conflict (id) do update set full_name = excluded.full_name, status = excluded.status, trial_until = excluded.trial_until,
    pro_until = excluded.pro_until, phone = excluded.phone;
insert into public.payment_requests (driver_id, months, amount_minor, transfer_reference) values
    ('fa500000-0000-0000-0000-000000000005', 1, 10000, 'V2PENDING1');
insert into public.payment_requests (driver_id, months, amount_minor, transfer_reference, status, reviewed_at) values
    ('fa500000-0000-0000-0000-000000000004', 3, 27000, 'V2APPROVED1', 'approved', now()),
    ('fa500000-0000-0000-0000-000000000004', 12, 96000, 'V2APPROVED2', 'approved', now());

-- A driver reaches none of it.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa500000-0000-0000-0000-000000000004', false);
do $$
declare v_call text;
begin
    foreach v_call in array array[
        'select public.admin_home()', 'select public.admin_revenue_report(6)', 'select public.admin_audit_log()',
        'select public.admin_list_admins()', $q$select public.admin_add_admin('v2-helper@example.test')$q$,
        $q$select public.admin_remove_admin('fa500000-0000-0000-0000-000000000001')$q$,
        $q$select public.admin_segment_count('trial')$q$, $q$select public.admin_notify_segment('trial', 'عنوان', 'نص الرسالة')$q$,
        'select public.admin_export_drivers()'] loop
        begin
            execute v_call;
            raise exception 'EXPECTATION FAILED: a driver ran %', v_call;
        exception when insufficient_privilege then null;
        end;
    end loop;
end $$;

select set_config('request.jwt.claim.sub', 'fa500000-0000-0000-0000-000000000001', false);

-- The two new filters: ending within three days (not the long subscription), and a transfer waiting.
select pg_temp.expect_v2((select bool_or(i ->> 'id' = 'fa500000-0000-0000-0000-000000000003')
        and not bool_or(i ->> 'id' = 'fa500000-0000-0000-0000-000000000004')
        from jsonb_array_elements(public.admin_driver_list('زد', 'expiring', 0, 100) -> 'items') i), 'expiring filter');
select pg_temp.expect_v2((select array_agg(i ->> 'id') = array['fa500000-0000-0000-0000-000000000005']
        from jsonb_array_elements(public.admin_driver_list('زد', 'awaiting_payment', 0, 100) -> 'items') i), 'awaiting payment filter');
select pg_temp.expect_v2((public.admin_driver_list(null, 'all', 0, 1) #>> '{counts,awaiting_payment}')::int >= 1
    and (public.admin_driver_list(null, 'all', 0, 1) #>> '{counts,expiring}')::int >= 2, 'counts carry the new filters');
select pg_temp.expect_v2(not (public.admin_driver_list('زد', 'all', 0, 100) -> 'items' -> 0 ? 'ending'), 'no helper columns leak');
do $$ begin
    perform public.admin_driver_list(null, 'bogus', 0, 10);
    raise exception 'EXPECTATION FAILED: an unknown filter was accepted';
exception when invalid_parameter_value then null;
end $$;

-- Home: numbers and what waits.
select pg_temp.expect_v2((public.admin_home() ->> 'pending_payments')::int >= 1
    and (public.admin_home() ->> 'expiring_3d')::int >= 2
    and (public.admin_home() ->> 'month_approved')::int >= 2
    and (public.admin_home() #>> '{month_revenue,SAR}')::int >= 123000
    and public.admin_home() ?& array['drivers', 'monitoring', 'trial', 'subscribed', 'support_unread', 'learning_waiting', 'month_codes'],
    'home numbers');

-- Revenue: this month first, by currency and plan length; the month count is bounded.
select pg_temp.expect_v2(jsonb_array_length(public.admin_revenue_report(3)) = 3
    and public.admin_revenue_report(3) -> 0 ->> 'month' = to_char(now() at time zone 'Asia/Riyadh', 'YYYY-MM')
    and (select (t ->> 'month_3')::int >= 1 and (t ->> 'month_12')::int >= 1 and (t ->> 'amount_minor')::int >= 123000
         from jsonb_array_elements(public.admin_revenue_report(3) -> 0 -> 'transfers') t where t ->> 'currency' = 'SAR'), 'revenue report');
do $$ begin
    perform public.admin_revenue_report(25);
    raise exception 'EXPECTATION FAILED: 25 months accepted';
exception when invalid_parameter_value then null;
end $$;

-- Administrators: unknown account, added by e-mail, twice refused, never oneself, removed and audited.
select pg_temp.expect_v2(public.admin_add_admin('nobody@example.test') ->> 'error' = 'no_account', 'unknown account');
select pg_temp.expect_v2((public.admin_add_admin('V2-Helper@example.test') ->> 'ok')::boolean, 'added by e-mail, any case');
select pg_temp.expect_v2(public.admin_add_admin('v2-helper@example.test') ->> 'error' = 'already_admin', 'already an administrator');
select pg_temp.expect_v2(public.admin_add_admin('0500000532') ->> 'error' = 'no_account', 'an account that never signed in is not found');
-- A Jordanian local number is read as sign-in reads it (0137, audit 14 N-02): no account has it here.
select pg_temp.expect_v2(public.admin_add_admin('0790000043') ->> 'error' = 'no_account', 'a Jordanian local number is read like sign-in');
select pg_temp.expect_v2(public.admin_add_admin('500000531') ->> 'error' = 'bad_identity', 'a partial number never matches');
select pg_temp.expect_v2(public.admin_add_admin('v2-twin@example.test') ->> 'error' = 'ambiguous', 'two accounts, none chosen');
select pg_temp.expect_v2(public.admin_add_admin('0500000531') ->> 'phone' = '966500000531', 'added by a Saudi local number, the account named back');
select pg_temp.expect_v2((select count(*) from jsonb_array_elements(public.admin_list_admins()) a
        where a ->> 'user_id' like 'fa500000%') = 3
    and (select bool_or((a ->> 'me')::boolean) from jsonb_array_elements(public.admin_list_admins()) a), 'list of administrators');
select pg_temp.expect_v2(public.admin_remove_admin('fa500000-0000-0000-0000-000000000001') ->> 'error' = 'self', 'never oneself');
select pg_temp.expect_v2((public.admin_remove_admin('fa500000-0000-0000-0000-000000000002') ->> 'ok')::boolean
    and (public.admin_remove_admin('fa500000-0000-0000-0000-000000000003') ->> 'ok')::boolean, 'removed');
select pg_temp.expect_v2(public.admin_remove_admin('fa500000-0000-0000-0000-000000000002') ->> 'error' = 'not_admin', 'removed once');

-- The audit log: newest first with who did it, filtered by action, paged back.
select pg_temp.expect_v2(public.admin_audit_log(null, 1, 'remove_admin') #>> '{items,0,actor}' = 'v2-admin@example.test'
    and public.admin_audit_log(null, 1, 'remove_admin') #>> '{items,0,target}' = 'fa500000-0000-0000-0000-000000000003'
    and public.admin_audit_log(null, 1, 'remove_admin') #>> '{items,0,target_name}' = 'زد ينتهي قريبا'
    and public.admin_audit_log() -> 'actions' ? 'add_admin', 'audit log with actor and target');
select pg_temp.expect_v2((select count(*) from jsonb_array_elements(public.admin_audit_log(
        (public.admin_audit_log(null, 1, 'remove_admin') #>> '{items,0,id}')::bigint, 100, 'remove_admin') -> 'items')) >= 1, 'paged back');
do $$ begin
    perform public.admin_audit_log(null, 10, 'DROP TABLE');
    raise exception 'EXPECTATION FAILED: a bad action filter was accepted';
exception when invalid_parameter_value then null;
end $$;

-- A message to drivers whose access ends soon: the banned one is left out; one row and one wake-up each.
reset role;
select set_config('test.push_before', (select count(*) from public.push_queue)::text, false);
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa500000-0000-0000-0000-000000000001', false);
select pg_temp.expect_v2(public.admin_notify_segment('expiring', 'x', 'نص الرسالة', 'info', null, null, gen_random_uuid()) ->> 'error' = 'bad_text', 'title too short');
do $$ begin
    perform public.admin_notify_segment('everyone', 'تنبيه', 'نص الرسالة', 'info', null, null, gen_random_uuid());
    raise exception 'EXPECTATION FAILED: an unknown group was accepted';
exception when invalid_parameter_value then null;
end $$;
select set_config('test.segment', public.admin_segment_count('expiring')::text, false);
select pg_temp.expect_v2((public.admin_notify_segment('expiring', 'اشتراكك ينتهي', 'جدّد اشتراكك الآن', 'account', 'open_account', 3, gen_random_uuid()) ->> 'count')::int
    = current_setting('test.segment')::int, 'every driver of the group');
reset role;
select pg_temp.expect_v2(exists (select 1 from public.driver_notifications where driver_id = 'fa500000-0000-0000-0000-000000000003' and title = 'اشتراكك ينتهي'
        and action = 'open_account' and expires_at > now() + interval '2 days')
    and not exists (select 1 from public.driver_notifications where driver_id = 'fa500000-0000-0000-0000-000000000006' and title = 'اشتراكك ينتهي')
    and not exists (select 1 from public.driver_notifications where driver_id = 'fa500000-0000-0000-0000-000000000004' and title = 'اشتراكك ينتهي'),
    'reached the group only');
select pg_temp.expect_v2((select count(*) from public.push_queue) - current_setting('test.push_before')::int = current_setting('test.segment')::int,
    'one queued wake-up per driver');
select pg_temp.expect_v2(coalesce(current_setting('sabbaq.bulk_notify', true), 'off') <> 'on', 'bulk flag cleared');
select pg_temp.expect_v2(exists (select 1 from public.audit_log where action = 'notify_segment' and target = 'expiring'), 'group message audited');
-- The minute job only kicks when something waits; without pg_net it is a no-op either way.
select private.push_retry();

-- The drivers file: every driver once, audited.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa500000-0000-0000-0000-000000000001', false);
select pg_temp.expect_v2((select count(*) from jsonb_array_elements(public.admin_export_drivers_page(null, null, 1000, null, null) -> 'rows') r
    where r ->> 'name' like 'زد %') = 4, 'drivers file');
reset role;
select pg_temp.expect_v2(exists (select 1 from public.audit_log where action = 'export_drivers'), 'export audited');
