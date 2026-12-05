-- 0216: the agents switch on «المفاتيح» writes agent_settings.enabled, and the driver's page is told why joining is closed.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_as(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_as(boolean, text) to authenticated, anon;
reset role;
insert into private.agent_settings (id) values (true) on conflict (id) do nothing;
update private.agent_settings set enabled = true;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('21600000-0000-0000-0000-0000000000a1', 'as-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21600000-0000-0000-0000-000000000001', 'as-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('21600000-0000-0000-0000-0000000000a1');
insert into public.drivers (id, full_name, status) values ('21600000-0000-0000-0000-000000000001', 'Agent Switch Driver', 'active');
set role authenticated;
select set_config('request.path', '', false);

-- An administrator sees it closed, and why: «admin», not agents being off.
select set_config('request.jwt.claim.sub', '21600000-0000-0000-0000-0000000000a1', false);
select pg_temp.expect_as(not (public.my_agent_application() ->> 'open')::boolean, 'closed to an administrator');
select pg_temp.expect_as(public.my_agent_application() ->> 'why' = 'admin', 'the administrator is told why');
select pg_temp.expect_as(exists (select 1 from jsonb_array_elements(public.admin_feature_switches()) s
    where s ->> 'key' = 'agents' and (s ->> 'on')::boolean), 'the agents switch is listed and on');

-- A driver sees it open with no reason.
select set_config('request.jwt.claim.sub', '21600000-0000-0000-0000-000000000001', false);
select pg_temp.expect_as((public.my_agent_application() ->> 'open')::boolean, 'open to a driver');
select pg_temp.expect_as(public.my_agent_application() ->> 'why' is null, 'no reason while open');

-- Off from «المفاتيح»: the same setting the agents card writes, audited, and the driver is told «off».
select set_config('request.jwt.claim.sub', '21600000-0000-0000-0000-0000000000a1', false);
select public.admin_set_feature_switch('agents', false);
reset role;
select pg_temp.expect_as(not (select enabled from private.agent_settings), 'the switch wrote agent_settings');
select pg_temp.expect_as(exists (select 1 from public.audit_log where action = 'set_feature_switch' and target = 'agents'), 'audited');
set role authenticated;
select set_config('request.jwt.claim.sub', '21600000-0000-0000-0000-000000000001', false);
select pg_temp.expect_as(public.my_agent_application() ->> 'why' = 'off', 'the driver is told the administration turned it off');
select set_config('request.jwt.claim.sub', '21600000-0000-0000-0000-0000000000a1', false);
select public.admin_set_feature_switch('agents', true);
reset role;
select pg_temp.expect_as((select enabled from private.agent_settings), 'and back on');
