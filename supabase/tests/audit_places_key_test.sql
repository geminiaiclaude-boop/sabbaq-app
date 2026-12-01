-- 0159 (audit 29 H-02): switching Places writes one audit row, and a changed or cleared Google key leaves a mark, never the key.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_ak(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ak(boolean, text) to authenticated, anon;
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
values ('15900000-0000-0000-0000-0000000000a1', 'akadmin@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('15900000-0000-0000-0000-0000000000a1');
set role authenticated;
select set_config('request.jwt.claim.sub', '15900000-0000-0000-0000-0000000000a1', false);
select set_config('request.path', '', false);
create temp table ak_before as select count(*) n from public.audit_log;
select public.admin_places_settings(true);
select public.admin_places_settings(false);
reset role;
select pg_temp.expect_ak((select count(*) from public.audit_log where actor = '15900000-0000-0000-0000-0000000000a1') = 2,
    'two switches of Places: two rows, not four');
set role authenticated;
select public.admin_geocode_settings(null, 'secret-key-1', null, null);
select public.admin_geocode_settings(null, 'secret-key-2', null, null);
select public.admin_geocode_settings(null, '', null, null);
reset role;
select pg_temp.expect_ak((select count(*) from public.audit_log where actor = '15900000-0000-0000-0000-0000000000a1' and detail ->> 'key' = 'changed') = 2,
    'a set and a changed key are marked changed');
select pg_temp.expect_ak((select count(*) from public.audit_log where actor = '15900000-0000-0000-0000-0000000000a1' and detail ->> 'key' = 'cleared') = 1,
    'a cleared key is marked cleared');
select pg_temp.expect_ak(not exists (select 1 from public.audit_log where detail::text like '%secret-key%'), 'the key itself is never logged');
