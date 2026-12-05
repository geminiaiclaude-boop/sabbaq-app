-- 0122: an administrator's note on a driver is kept with its author, seen by administrators only, refused empty,
-- audited without its text, removed by any administrator, and gone with the account.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_dn(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_dn(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('12200000-0000-0000-0000-000000000001', 'dn-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12200000-0000-0000-0000-000000000002', 'dn-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values
    ('12200000-0000-0000-0000-000000000001', 'Notes Admin', 'active'),
    ('12200000-0000-0000-0000-000000000002', 'Notes Driver', 'active');
insert into public.admins (user_id) values ('12200000-0000-0000-0000-000000000001') on conflict do nothing;

set role authenticated;
select set_config('request.jwt.claim.sub', '12200000-0000-0000-0000-000000000001', false);
create temp table dn_one as select public.admin_add_driver_note('12200000-0000-0000-0000-000000000002', '  Called him: Xiaomi battery saver  ', gen_random_uuid()) r;
create temp table dn_two as select public.admin_add_driver_note('12200000-0000-0000-0000-000000000002', 'Second note', gen_random_uuid()) r;
do $$ begin
    perform public.admin_add_driver_note('12200000-0000-0000-0000-000000000002', '   ', gen_random_uuid());
    raise exception 'EXPECTATION FAILED: an empty note is refused';
exception when sqlstate '22023' then null; end $$;
do $$ begin
    perform public.admin_add_driver_note('12200000-0000-0000-0000-0000000000ff', 'x', gen_random_uuid());
    raise exception 'EXPECTATION FAILED: a note on no account is refused';
exception when sqlstate 'P0002' then null; end $$;
create temp table dn_after_delete as
    select public.admin_delete_driver_note((select (r -> 0 ->> 'id')::bigint from dn_two)) r;

select set_config('request.jwt.claim.sub', '12200000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_driver_notes('12200000-0000-0000-0000-000000000002');
    raise exception 'EXPECTATION FAILED: the driver cannot read the notes';
exception when sqlstate '42501' then null; end $$;
reset role;

select pg_temp.expect_dn((select r -> 0 ->> 'body' = 'Called him: Xiaomi battery saver' and r -> 0 ->> 'author' = 'Notes Admin' from dn_one), 'kept trimmed, with its author');
select pg_temp.expect_dn((select jsonb_array_length(r) = 2 and r -> 0 ->> 'body' = 'Second note' from dn_two), 'newest first');
select pg_temp.expect_dn((select jsonb_array_length(r) = 1 from dn_after_delete), 'removed');
-- Both notes audited, neither with its text.
select pg_temp.expect_dn((select count(*) = 2 and bool_and(detail::text not like '%Xiaomi%' and detail::text not like '%Second%')
    from public.audit_log where action = 'driver_note_add' and target = '12200000-0000-0000-0000-000000000002'), 'audited without its text');
select pg_temp.expect_dn(not has_table_privilege('authenticated', 'private.driver_admin_notes', 'select'), 'closed to drivers');

delete from public.admins where user_id = '12200000-0000-0000-0000-000000000001';
delete from public.drivers where id::text like '12200000-%';
delete from auth.users where id = '12200000-0000-0000-0000-000000000002';
select pg_temp.expect_dn((select count(*) = 0 from private.driver_admin_notes where driver_id = '12200000-0000-0000-0000-000000000002'), 'gone with the account');
