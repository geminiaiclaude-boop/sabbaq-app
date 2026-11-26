-- 0133: a limited administrator grants at most the longest plan (744 days); a full one keeps 3,660.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_cl(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_cl(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('13300000-0000-0000-0000-000000000001', 'cl-full@example.test', '{}'::jsonb, '{}'::jsonb),
    ('13300000-0000-0000-0000-000000000002', 'cl-pay@example.test', '{}'::jsonb, '{}'::jsonb),
    ('13300000-0000-0000-0000-000000000003', 'cl-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values
    ('13300000-0000-0000-0000-000000000001', 'Closure Full', 'active'),
    ('13300000-0000-0000-0000-000000000002', 'Closure Payments', 'active'),
    ('13300000-0000-0000-0000-000000000003', 'Closure Driver', 'active');
create temp table cl_saved as select * from public.admins;
delete from public.admins;
insert into public.admins (user_id, role) values ('13300000-0000-0000-0000-000000000001', 'full'), ('13300000-0000-0000-0000-000000000002', 'payments');

set role authenticated;
select set_config('request.path', '/rpc/admin_grant_days', false);
select set_config('request.jwt.claim.sub', '13300000-0000-0000-0000-000000000002', false);
select public.admin_grant_days('13300000-0000-0000-0000-000000000003', 744);
do $$ begin
    perform public.admin_grant_days('13300000-0000-0000-0000-000000000003', 745);
    raise exception 'EXPECTATION FAILED: payments granted 745 days';
exception when sqlstate '22023' then
    if sqlerrm <> 'limited_days' then raise; end if;
end $$;
do $$ begin
    perform public.admin_grant_days('13300000-0000-0000-0000-000000000003', -745);
    raise exception 'EXPECTATION FAILED: payments removed 745 days';
exception when sqlstate '22023' then
    if sqlerrm <> 'limited_days' then raise; end if;
end $$;
select set_config('request.jwt.claim.sub', '13300000-0000-0000-0000-000000000001', false);
select public.admin_grant_days('13300000-0000-0000-0000-000000000003', 3660);
reset role;
select pg_temp.expect_cl((select pro_until > now() + interval '4400 days' from public.drivers where id = '13300000-0000-0000-0000-000000000003'),
    'the full administrator granted 3,660 days after the 744');

select set_config('request.path', '', false);
delete from public.admins;
insert into public.admins select * from cl_saved;
delete from public.audit_log where target like '13300000-%';
delete from public.drivers where id::text like '13300000-%';
delete from auth.users where id::text like '13300000-%';
