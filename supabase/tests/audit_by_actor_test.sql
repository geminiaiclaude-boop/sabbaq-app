-- 0113: the audit log is filtered by who did it. Reuses admin_console_test.sql's administrator.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_aa(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

reset role;
insert into public.audit_log (actor, action, target, detail) values
    ('ac0e0000-0000-0000-0000-000000000001', 'aa_test_admin', 'x', '{}'::jsonb),
    ((select id from public.drivers where id not in (select user_id from public.admins) limit 1), 'aa_test_driver', 'z', '{}'::jsonb),
    (null, 'aa_test_server', 'y', '{}'::jsonb);

set role authenticated;
select set_config('request.jwt.claim.sub', 'ac0e0000-0000-0000-0000-000000000001', false);
select set_config('request.jwt.claims', '{"sub":"ac0e0000-0000-0000-0000-000000000001","role":"authenticated"}', false);
select set_config('test.aa_admin', public.admin_audit_log(null, 100, null, 'ac0e0000-0000-0000-0000-000000000001')::text, false);
select set_config('test.aa_server', public.admin_audit_log(null, 100, null, 'server')::text, false);
select set_config('test.aa_all', public.admin_audit_log(null, 100, null, null)::text, false);
select set_config('test.aa_page2', public.admin_audit_log(9223372036854775807, 100, null, null)::text, false);
reset role;
select pg_temp.expect_aa((select bool_and(e ->> 'actor_id' = 'ac0e0000-0000-0000-0000-000000000001')
    from jsonb_array_elements(current_setting('test.aa_admin')::jsonb -> 'items') e), 'one administrator''s entries only');
select pg_temp.expect_aa((select count(*) > 0 and bool_and(e -> 'actor_id' = 'null'::jsonb)
    from jsonb_array_elements(current_setting('test.aa_server')::jsonb -> 'items') e), 'the server''s own entries');
select pg_temp.expect_aa((select count(*) = 3 from jsonb_array_elements(current_setting('test.aa_all')::jsonb -> 'items') e
    where e ->> 'action' like 'aa\_test\_%'), 'no filter: everyone, as the published panel asks');
select pg_temp.expect_aa(exists (select 1 from jsonb_array_elements(current_setting('test.aa_all')::jsonb -> 'actors') a where a ->> 'id' = 'server')
    and exists (select 1 from jsonb_array_elements(current_setting('test.aa_all')::jsonb -> 'actors') a where a ->> 'id' = 'ac0e0000-0000-0000-0000-000000000001'),
    'the actors list names the administrator and the server');
select pg_temp.expect_aa(not exists (select 1 from jsonb_array_elements(current_setting('test.aa_all')::jsonb -> 'actors') a
    where a ->> 'id' in (select id::text from public.drivers where id not in (select user_id from public.admins))),
    'a driver who wrote the log is not offered as an actor');
select pg_temp.expect_aa(jsonb_array_length(current_setting('test.aa_page2')::jsonb -> 'actors') = 0, 'later pages skip the actors list');
set role authenticated;
do $$ begin
    perform public.admin_audit_log(null, 10, null, 'not-a-uuid');
    raise exception 'EXPECTATION FAILED: a malformed actor accepted';
exception when invalid_parameter_value then null;
end $$;
reset role;
delete from public.audit_log where action like 'aa\_test\_%';
