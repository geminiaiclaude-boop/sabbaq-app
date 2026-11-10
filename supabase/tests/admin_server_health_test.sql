-- 0067: the server's health for the administration only.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_sh(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('67000000-0000-0000-0000-000000000001', 'sh-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('67000000-0000-0000-0000-000000000002', 'sh-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('67000000-0000-0000-0000-000000000001');

set role authenticated;
select set_config('request.jwt.claim.sub', '67000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_server_health();
    raise exception 'EXPECTATION FAILED: a driver read the server health';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', '67000000-0000-0000-0000-000000000001', false);
create temp table sh as select public.admin_server_health() s;
reset role;
select pg_temp.expect_sh((select (s ->> 'db_bytes')::bigint > 0 from sh), 'database size');
select pg_temp.expect_sh((select (s ->> 'db_limit_bytes')::bigint = 524288000 from sh), 'the plan limit');
select pg_temp.expect_sh((select (s ->> 'max_connections')::int > 0 from sh), 'connections');
select pg_temp.expect_sh((select jsonb_array_length(s -> 'tables') between 1 and 8 from sh), 'the largest tables');
select pg_temp.expect_sh((select jsonb_typeof(s -> 'cron') = 'array' and jsonb_typeof(s -> 'storage') = 'array' from sh), 'jobs and files, even where the local test has neither');
select pg_temp.expect_sh((select s -> 'push' ? 'stuck' and s -> 'telemetry' ? 'rows_24h' from sh), 'push queue and telemetry');

delete from public.admins where user_id = '67000000-0000-0000-0000-000000000001';
delete from auth.users where id in ('67000000-0000-0000-0000-000000000001', '67000000-0000-0000-0000-000000000002');
