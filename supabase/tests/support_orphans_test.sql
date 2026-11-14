-- Support files no message names any more are listed for deletion (0085), to the administration only, never a file
-- that a message still uses or one uploaded within the day.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_so(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('85000000-0000-0000-0000-000000000001', 'so-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('85000000-0000-0000-0000-000000000002', 'so-driver@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.admins (user_id) values ('85000000-0000-0000-0000-000000000001') on conflict do nothing;

set role authenticated;
select set_config('request.jwt.claim.sub', '85000000-0000-0000-0000-000000000001', false);
select set_config('test.so_list', public.admin_support_orphans(50)::text, false);
select set_config('request.jwt.claim.sub', '85000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_support_orphans(50);
    raise exception 'EXPECTATION FAILED: a driver read the list';
exception when insufficient_privilege or raise_exception then
    if sqlerrm like 'EXPECTATION FAILED%' then raise; end if;
end $$;
reset role;
select pg_temp.expect_so(jsonb_typeof(current_setting('test.so_list')::jsonb) = 'array', 'the administration gets a list');
