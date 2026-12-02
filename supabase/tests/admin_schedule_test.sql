-- 0123: a notification scheduled for later is checked now, sent once at its time as the administrator who scheduled
-- it, not sent when cancelled or when its administrator lost the right; an announcement waits for its start; the
-- audit log is exported and the export audited.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_sc(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_sc(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('12300000-0000-0000-0000-000000000001', 'sc-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12300000-0000-0000-0000-000000000002', 'sc-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values
    ('12300000-0000-0000-0000-000000000001', 'Schedule Admin', 'active'),
    ('12300000-0000-0000-0000-000000000002', 'Schedule Driver', 'active');
insert into public.admins (user_id) values ('12300000-0000-0000-0000-000000000001') on conflict do nothing;

set role authenticated;
select set_config('request.jwt.claim.sub', '12300000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.admin_schedule_notification('driver', '12300000-0000-0000-0000-000000000002', null, 'Hello', 'Body text', 'info', null, null, now(), gen_random_uuid());
    raise exception 'EXPECTATION FAILED: a time now is refused';
exception when sqlstate '22023' then null; end $$;
do $$ begin
    perform public.admin_schedule_notification('driver', '12300000-0000-0000-0000-0000000000ff', null, 'Hello', 'Body text', 'info', null, null, now() + interval '1 hour', gen_random_uuid());
    raise exception 'EXPECTATION FAILED: an unknown driver is refused when scheduling, not at its time';
exception when sqlstate '22023' then null; end $$;
create temp table sc_one as select public.admin_schedule_notification('driver', '12300000-0000-0000-0000-000000000002', null,
    'Scheduled hello', 'Body text', 'info', null, null, now() + interval '1 hour', gen_random_uuid()) r;
create temp table sc_two as select public.admin_schedule_notification('driver', '12300000-0000-0000-0000-000000000002', null,
    'Cancelled hello', 'Body text', 'info', null, null, now() + interval '1 hour', gen_random_uuid()) r;
select public.admin_cancel_scheduled_notification((select (r ->> 'id')::bigint from sc_two));
create temp table sc_ann as select public.admin_publish_announcement('Later', 'Body', 'campaign', '[]'::jsonb, 'all', 2, now() + interval '2 hours', gen_random_uuid()) r;
reset role;

select pg_temp.expect_sc((select count(*) = 0 from public.driver_notifications where title in ('Scheduled hello', 'Cancelled hello')),
    'the check sent nothing');
-- Its time comes: sent once, the cancelled one never.
update private.scheduled_notifications set send_at = now() - interval '1 second' where title in ('Scheduled hello', 'Cancelled hello');
-- As the minute job runs it: no caller.
set request.jwt.claim.sub = '';
select private.send_scheduled_notifications();
select private.send_scheduled_notifications();
select pg_temp.expect_sc((select count(*) = 1 from public.driver_notifications where title = 'Scheduled hello'
    and created_by = '12300000-0000-0000-0000-000000000001'), 'sent once, as its administrator');
select pg_temp.expect_sc((select count(*) = 0 from public.driver_notifications where title = 'Cancelled hello'), 'a cancelled one is never sent');
select pg_temp.expect_sc((select status = 'sent' from private.scheduled_notifications where title = 'Scheduled hello'), 'marked sent');
select pg_temp.expect_sc(nullif(current_setting('request.jwt.claim.sub', true), '') is null, 'the sender leaves no identity behind');

-- An administrator removed before the time sends nothing.
set role authenticated;
select set_config('request.jwt.claim.sub', '12300000-0000-0000-0000-000000000001', false);
create temp table sc_three as select public.admin_schedule_notification('all', null, null, 'Lost right', 'Body text', 'info', null, null, now() + interval '1 hour', gen_random_uuid()) r;
reset role;
delete from public.admins where user_id = '12300000-0000-0000-0000-000000000001';
update private.scheduled_notifications set send_at = now() - interval '1 second' where title = 'Lost right';
select private.send_scheduled_notifications();
select pg_temp.expect_sc((select status = 'failed' from private.scheduled_notifications where title = 'Lost right'), 'no longer an administrator: not sent');
select pg_temp.expect_sc((select count(*) = 0 from public.driver_notifications where title = 'Lost right'), 'and nothing reached anyone');

select pg_temp.expect_sc((select a.starts_at > now() + interval '1 hour' and a.ends_at > a.starts_at
    from public.announcements a where a.id = (select (r ->> 'id')::bigint from sc_ann)), 'the announcement waits for its start');
set role authenticated;
select set_config('request.jwt.claim.sub', '12300000-0000-0000-0000-000000000002', false);
select pg_temp.expect_sc((select not exists (select 1 from jsonb_array_elements(public.announcements()) e where e ->> 'title' = 'Later')),
    'drivers do not see it before its start');
reset role;

insert into public.admins (user_id) values ('12300000-0000-0000-0000-000000000001') on conflict do nothing;
set role authenticated;
select set_config('request.jwt.claim.sub', '12300000-0000-0000-0000-000000000001', false);
create temp table sc_export as select public.admin_export_audit_page(1, 'notification_schedule', null, null, 1000) -> 'rows' r;
reset role;
select pg_temp.expect_sc((select jsonb_array_length(r) >= 3 from sc_export), 'the export holds the filtered rows');
select pg_temp.expect_sc((select count(*) >= 1 from public.audit_log where action = 'export_audit' and actor = '12300000-0000-0000-0000-000000000001'),
    'the export is audited');

update public.announcements set active = false where title = 'Later';
delete from private.scheduled_notifications where created_by = '12300000-0000-0000-0000-000000000001';
delete from public.driver_notifications where title = 'Scheduled hello';
delete from public.admins where user_id = '12300000-0000-0000-0000-000000000001';
