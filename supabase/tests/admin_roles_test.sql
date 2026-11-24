-- 0124: an administrator's role. A full one passes everywhere as before; a limited one passes only in the functions
-- its role lists (by the request path PostgREST sets), never without a path; roles are changed by a full
-- administrator only, never one's own, and the last full administrator stays full.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ar(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ar(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('12400000-0000-0000-0000-000000000001', 'ar-full@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12400000-0000-0000-0000-000000000002', 'ar-support@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values
    ('12400000-0000-0000-0000-000000000001', 'Roles Full', 'active'),
    ('12400000-0000-0000-0000-000000000002', 'Roles Support', 'active');
-- Only this test's administrators while it runs; the others come back at the end.
create temp table ar_saved as select * from public.admins;
delete from public.admins;
insert into public.admins (user_id) values ('12400000-0000-0000-0000-000000000001'), ('12400000-0000-0000-0000-000000000002');

select pg_temp.expect_ar((select bool_and(role = 'full') from public.admins), 'an administrator is full by default');

set role authenticated;
select set_config('request.jwt.claim.sub', '12400000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ar(public.is_admin(), 'a full administrator passes without a path');
create temp table ar_set as select public.admin_set_admin_role('12400000-0000-0000-0000-000000000002', 'support') r;
do $$ begin
    perform public.admin_set_admin_role('12400000-0000-0000-0000-000000000001', 'support');
    raise exception 'EXPECTATION FAILED: no one changes their own role';
exception when sqlstate '22023' then null; end $$;

select set_config('request.jwt.claim.sub', '12400000-0000-0000-0000-000000000002', false);
select pg_temp.expect_ar(not public.is_admin(), 'a limited administrator without a path is refused');
select set_config('request.path', '/rpc/admin_support_inbox', false);
select pg_temp.expect_ar(public.is_admin(), 'support passes in a support function');
select set_config('request.path', '/rpc/admin_session_status', false);
select pg_temp.expect_ar((public.admin_session_status() ->> 'role') = 'support', 'the panel learns the role');
select set_config('request.path', '/rpc/admin_grant_days', false);
select pg_temp.expect_ar(not public.is_admin(), 'support is refused in a payments function');
select set_config('request.path', '/rpc/admin_set_admin_role', false);
do $$ begin
    perform public.admin_set_admin_role('12400000-0000-0000-0000-000000000001', 'support');
    raise exception 'EXPECTATION FAILED: support cannot change roles';
exception when sqlstate '42501' then null; end $$;
select set_config('request.path', '/rpc/admin_driver_list_x', false);
select pg_temp.expect_ar(not public.is_admin(), 'only the exact function name passes');
select set_config('request.path', '', false);

select set_config('request.jwt.claim.sub', '12400000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.admin_set_admin_role('12400000-0000-0000-0000-000000000002', 'nobody');
    raise exception 'EXPECTATION FAILED: an unknown role is refused';
exception when sqlstate '22023' then null; end $$;
create temp table ar_remove as select public.admin_remove_admin('12400000-0000-0000-0000-000000000002') r;
reset role;

select pg_temp.expect_ar((select (r ->> 'ok')::boolean from ar_set), 'the role is changed');
select pg_temp.expect_ar((select count(*) = 1 from public.audit_log where action = 'admin_set_role' and target = '12400000-0000-0000-0000-000000000002'),
    'the change is audited');
select pg_temp.expect_ar((select (r ->> 'ok')::boolean from ar_remove), 'a limited administrator is removed');
-- Now the only one left is full: it cannot be demoted or removed.
insert into public.admins (user_id, role) values ('12400000-0000-0000-0000-000000000002', 'support');
set role authenticated;
select set_config('request.jwt.claim.sub', '12400000-0000-0000-0000-000000000001', false);
create temp table ar_last as select public.admin_remove_admin('12400000-0000-0000-0000-000000000001') r;
reset role;
select pg_temp.expect_ar((select r ->> 'error' = 'self' from ar_last), 'one cannot remove oneself');
update public.admins set role = 'full' where user_id = '12400000-0000-0000-0000-000000000002';
set role authenticated;
select set_config('request.jwt.claim.sub', '12400000-0000-0000-0000-000000000002', false);
create temp table ar_demote as select public.admin_set_admin_role('12400000-0000-0000-0000-000000000001', 'payments') r;
do $$ begin
    perform public.admin_set_admin_role('12400000-0000-0000-0000-000000000002', 'payments');
    raise exception 'EXPECTATION FAILED: own role';
exception when sqlstate '22023' then null; end $$;
reset role;
update public.admins set role = 'support' where user_id = '12400000-0000-0000-0000-000000000002';
-- No full administrator is left by a direct update only; the functions above never allow it.
select pg_temp.expect_ar((select (r ->> 'role') = 'payments' from ar_demote), 'a full administrator demotes another while one full remains');

select set_config('request.path', '', false);
delete from public.admins;
insert into public.admins select * from ar_saved;
delete from public.drivers where id::text like '12400000-%';
