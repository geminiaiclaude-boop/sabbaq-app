-- 0070: the drivers list finds an account by the ID shown in «حسابي».
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_id(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_id(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('70a1b2c3-0000-0000-0000-000000000001', 'id-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('70d4e5f6-0000-0000-0000-000000000002', 'id-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('70a1b2c3-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name) values ('70d4e5f6-0000-0000-0000-000000000002', 'Id Driver');

set role authenticated;
select set_config('request.jwt.claim.sub', '70a1b2c3-0000-0000-0000-000000000001', false);
select pg_temp.expect_id((select (public.admin_driver_list('70D4E5F6') -> 'items' -> 0 ->> 'id') = '70d4e5f6-0000-0000-0000-000000000002'), 'found by the ID, any case');
select pg_temp.expect_id((select jsonb_array_length(public.admin_driver_list('70d4e5f6') -> 'items') = 1), 'only that account');
select pg_temp.expect_id((select jsonb_array_length(public.admin_driver_list('70d4e') -> 'items') = 0), 'five characters are not enough');
reset role;

delete from public.drivers where id = '70d4e5f6-0000-0000-0000-000000000002';
delete from public.admins where user_id = '70a1b2c3-0000-0000-0000-000000000001';
delete from auth.users where id in ('70a1b2c3-0000-0000-0000-000000000001', '70d4e5f6-0000-0000-0000-000000000002');
