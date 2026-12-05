-- 0165: the switches page: each switch writes its feature's own setting, refuses to turn on what cannot run, full only.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_fs(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_fs(boolean, text) to authenticated, anon;
reset role;
insert into private.geocode_settings (id) values (true) on conflict (id) do nothing;
update private.geocode_settings set enabled = false, places_enabled = false, google_api_key = null where id;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('16500000-0000-0000-0000-0000000000a1', 'fs-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('16500000-0000-0000-0000-000000000001', 'fs-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('16500000-0000-0000-0000-0000000000a1');
insert into public.drivers (id, full_name, status) values ('16500000-0000-0000-0000-000000000001', 'Switch Driver', 'active');
set role authenticated;
select set_config('request.jwt.claim.sub', '16500000-0000-0000-0000-0000000000a1', false);
select set_config('request.path', '', false);
create temp table fs_list as select public.admin_feature_switches() r;
do $$ begin
    perform public.admin_set_feature_switch('google_places', true);
    raise exception 'EXPECTATION FAILED: Places without a key';
exception when sqlstate '22023' then
    if sqlerrm <> 'needs_google_key' then raise exception 'EXPECTATION FAILED: wrong reason %', sqlerrm; end if;
end $$;
create temp table fs_road as select public.admin_set_feature_switch('road_alerts', false) r;
create temp table fs_tune as select public.admin_set_feature_switch('timing_autotune', false) r;
reset role;
select pg_temp.expect_fs((select jsonb_array_length(r) = 12 from fs_list), 'twelve switches listed (agents since 0216)');
select pg_temp.expect_fs((select (s ->> 'blocked') = 'needs_google_key' from fs_list, jsonb_array_elements(r) s where s ->> 'key' = 'google_geocode'),
    'Google says it needs its key');
select pg_temp.expect_fs((select (value ->> 'enabled')::boolean = false from public.app_config where key = 'road_alerts'), 'road alerts off in their own setting');
select pg_temp.expect_fs(exists (select 1 from public.app_config where key = 'road_alerts' and value ? 'ttl_minutes')
    or not exists (select 1 from public.app_config where key = 'road_alerts' and value ? 'enabled' and jsonb_typeof(value) = 'object' and (value ? 'ttl_minutes') is false),
    'the other road alert settings are kept');
select pg_temp.expect_fs((select value = 'false'::jsonb from public.app_config where key = 'timing_autotune'), 'the timing tuning switch is written');
select pg_temp.expect_fs((select count(*) = 2 from public.audit_log where action = 'set_feature_switch'), 'each change is audited');
set role authenticated;
select set_config('request.jwt.claim.sub', '16500000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.admin_set_feature_switch('road_alerts', true);
    raise exception 'EXPECTATION FAILED: a driver switched a feature';
exception when sqlstate '42501' then null; end $$;
select set_config('request.jwt.claim.sub', '16500000-0000-0000-0000-0000000000a1', false);
set role authenticated;
select public.admin_set_feature_switch('road_alerts', true);
select public.admin_set_feature_switch('timing_autotune', true);
reset role;
