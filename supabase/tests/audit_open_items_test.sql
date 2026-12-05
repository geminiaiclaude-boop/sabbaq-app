-- 0142: the drivers' export of what the table shows, and schema 14 (how a rooted phone writes its touch).
reset role;
create or replace function pg_temp.expect142(ok boolean, what text) returns void language plpgsql as $$
begin
    if ok is not true then raise exception 'EXPECTATION FAILED: %', what; end if;
end $$;
grant execute on function pg_temp.expect142(boolean, text) to authenticated, anon;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('a1420000-0000-0000-0000-000000000001', 'a142-admin@test.invalid', '{"provider":"google"}', '{}'),
    ('a1420000-0000-0000-0000-000000000002', 'a142-trial@test.invalid', '{"provider":"google"}', '{}'),
    ('a1420000-0000-0000-0000-000000000003', 'a142-banned@test.invalid', '{"provider":"google"}', '{}')
on conflict do nothing;
insert into public.drivers (id, full_name, phone, status, trial_until) values
    ('a1420000-0000-0000-0000-000000000002', 'Export Trial Driver', '+966551420002', 'active', now() + interval '2 days'),
    ('a1420000-0000-0000-0000-000000000003', 'Export Banned Driver', '+966551420003', 'banned', null)
on conflict (id) do nothing;
insert into public.admins (user_id) values ('a1420000-0000-0000-0000-000000000001') on conflict do nothing;

set role authenticated;
select set_config('request.jwt.claim.sub', 'a1420000-0000-0000-0000-000000000001', false);

-- Every filter, and a search, exports the very drivers the table lists for them.
do $$
declare f text; listed text[]; exported text[]; total int;
begin
    foreach f in array array['all', 'subscribed', 'trial', 'expired', 'none', 'monitoring', 'online', 'offline', 'pending', 'banned',
                             'expiring', 'awaiting_payment', 'new'] loop
        -- The list's own count, and its first page inside the export (the list pages by 100, the export by 1000).
        total := (public.admin_driver_list(null, f, 0, 100) ->> 'total')::int;
        listed := (select array_agg(x ->> 'id') from jsonb_array_elements(public.admin_driver_list(null, f, 0, 100) -> 'items') x);
        exported := (select array_agg(x ->> '_id') from jsonb_array_elements(public.admin_export_drivers_page(null, null, 1000, null, f) -> 'rows') x);
        if coalesce(cardinality(exported), 0) <> least(total, 1000) or not (coalesce(exported, '{}') @> coalesce(listed, '{}')) then
            raise exception 'filter % exports % rows, the list counts %', f, cardinality(exported), total;
        end if;
    end loop;
    exported := (select array_agg(x ->> '_id') from jsonb_array_elements(public.admin_export_drivers_page(null, null, 1000, 'Export Trial', 'all') -> 'rows') x);
    if exported is distinct from array['a1420000-0000-0000-0000-000000000002'] then raise exception 'search exports %', exported; end if;
    exported := (select array_agg(x ->> '_id') from jsonb_array_elements(public.admin_export_drivers_page(null, null, 1000, '0551420003', 'banned') -> 'rows') x);
    if exported is distinct from array['a1420000-0000-0000-0000-000000000003'] then raise exception 'phone search and filter export %', exported; end if;
end $$;

-- A filter the table does not have is refused; the audit log names the filter, never the search.
do $$ begin
    perform public.admin_export_drivers_page(null, null, 10, null, 'everyone');
    raise exception 'an unknown filter exported';
exception when sqlstate '22023' then null;
end $$;
select pg_temp.expect142((select detail from public.audit_log where action = 'export_drivers' order by id desc limit 1) ->> 'searched' = 'true'
    and (select detail::text from public.audit_log where action = 'export_drivers' order by id desc limit 1) not like '%0551420003%',
    'the audit log says a search narrowed it, not what was searched');
-- The panels already published keep their three-argument export.
select pg_temp.expect142(jsonb_typeof(public.admin_export_drivers_page(null, null, 5) -> 'rows') = 'array', 'the old export still answers');

-- Schema 14: «root_write» is a tap key of the newest schema.
reset role;
select pg_temp.expect142(private.engine_policy_errors('{"schema":14,"tap":{"root_write":"binary"}}'::jsonb) = '{}', 'schema 14 takes root_write');
select pg_temp.expect142('schema_needs_14' = any(private.engine_policy_errors('{"schema":13,"tap":{"root_write":"binary"}}'::jsonb)), 'schema 13 cannot carry it');
select pg_temp.expect142('tap:root_write' = any(private.engine_policy_errors('{"schema":14,"tap":{"root_write":"fast"}}'::jsonb)), 'only the known writes');
select pg_temp.expect142((private.engine_policy_spec() ->> 'schema')::int >= 14, 'the spec is 14 or later');

-- 0144: «tap.cycle» is a schema-14 tap key of two values.
select pg_temp.expect142(private.engine_policy_errors('{"schema":14,"tap":{"cycle":"machine"}}'::jsonb) = '{}', 'schema 14 takes the cycle');
select pg_temp.expect142('schema_needs_14' = any(private.engine_policy_errors('{"schema":13,"tap":{"cycle":"machine"}}'::jsonb)), 'schema 13 cannot carry it');
select pg_temp.expect142('tap:cycle' = any(private.engine_policy_errors('{"schema":14,"tap":{"cycle":"js"}}'::jsonb)), 'only phone or machine');
