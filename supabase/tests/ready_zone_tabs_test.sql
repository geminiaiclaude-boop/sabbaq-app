-- 0121: the administration adds a ready-zones tab of its own; a zone may then take it, a zone of an unknown tab is
-- refused, a tab holding places is not removed, a stale save is refused, the tabs reach the driver and the version
-- (which notifies the phones of new zones) does not move.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_zt(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_zt(boolean, text) to authenticated, anon;
-- The country as it is now, as the panel sends it with a save (0115 p_expected; 0137 closed the save without it).
create or replace function pg_temp.zones_now(p_country text) returns jsonb language sql security definer set search_path = pg_catalog, public as $zn$
    select jsonb_build_object('enabled', coalesce((c ->> 'enabled')::boolean, false), 'zones', coalesce(c -> 'zones', '[]'::jsonb))
    from (select coalesce(private.zone_policy_row() -> 'countries' -> p_country, '{}'::jsonb) c) x
$zn$;
grant execute on function pg_temp.zones_now(text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('12100000-0000-0000-0000-000000000001', 'zt-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12100000-0000-0000-0000-000000000002', 'zt-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, phone, trial_until) values
    ('12100000-0000-0000-0000-000000000001', 'Tabs Admin', 'active', '+966500000121', now() + interval '3 days'),
    ('12100000-0000-0000-0000-000000000002', 'Tabs Driver', 'active', '+966500000122', now() + interval '3 days');
insert into public.admins (user_id) values ('12100000-0000-0000-0000-000000000001') on conflict do nothing;
create temp table zt_before as select value from public.app_config where key = 'zone_policy';
grant select on zt_before to authenticated;

set role authenticated;
select set_config('request.jwt.claim.sub', '12100000-0000-0000-0000-000000000001', false);
create temp table zt_v0 as select (public.admin_zone_policy() ->> 'version')::int v, public.admin_zone_policy() -> 'categories' c;

-- Malformed tabs are refused.
do $$ begin
    perform public.admin_set_zone_categories('[{"id":"airport","ar":"مطار","en":"Airport"}]'::jsonb, (select c from zt_v0));
    raise exception 'EXPECTATION FAILED: a built-in id is refused';
exception when sqlstate '22023' then null; end $$;
do $$ begin
    perform public.admin_set_zone_categories('[{"id":"Malls","ar":"مولات","en":"Malls"}]'::jsonb, (select c from zt_v0));
    raise exception 'EXPECTATION FAILED: a capital in the id is refused';
exception when sqlstate '22023' then null; end $$;
do $$ begin
    perform public.admin_set_zone_categories('[{"id":"malls","ar":"مولات","en":"Malls"},{"id":"malls","ar":"x","en":"x"}]'::jsonb, (select c from zt_v0));
    raise exception 'EXPECTATION FAILED: a repeated id is refused';
exception when sqlstate '22023' then null; end $$;
do $$ begin
    perform public.admin_set_zone_categories('[{"id":"malls","ar":"","en":"Malls"}]'::jsonb, (select c from zt_v0));
    raise exception 'EXPECTATION FAILED: an empty name is refused';
exception when sqlstate '22023' then null; end $$;

-- A zone of a tab that does not exist yet is refused.
do $$ begin
    perform public.admin_set_global_zones('SA', true,
        '[{"name":"Mall One","city":"riyadh","category":"malls","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb, pg_temp.zones_now('SA'));
    raise exception 'EXPECTATION FAILED: an unknown tab is refused';
exception when sqlstate '22023' then null; end $$;

create temp table zt_saved as select public.admin_set_zone_categories('[{"id":"malls","ar":"المولات","en":"Malls"}]'::jsonb, (select c from zt_v0)) r;
do $$ begin
    perform public.admin_set_zone_categories('[]'::jsonb, (select c from zt_v0));
    raise exception 'EXPECTATION FAILED: a save over stale tabs is refused';
exception when sqlstate '22023' then null; end $$;
create temp table zt_zones as select public.admin_set_global_zones('SA', true,
    '[{"name":"Mall One","city":"riyadh","category":"malls","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb, pg_temp.zones_now('SA')) r;
do $$ begin
    perform public.admin_set_zone_categories('[]'::jsonb, '[{"id":"malls","ar":"المولات","en":"Malls"}]'::jsonb);
    raise exception 'EXPECTATION FAILED: a tab holding places is not removed';
exception when sqlstate '22023' then
    if sqlerrm <> 'category_in_use' then raise; end if;
end $$;

select set_config('request.jwt.claim.sub', '12100000-0000-0000-0000-000000000002', false);
create temp table zt_driver as select public.zone_policy(true) r;
do $$ begin
    perform public.admin_set_zone_categories('[]'::jsonb, '[]'::jsonb);
    raise exception 'EXPECTATION FAILED: a driver cannot set the tabs';
exception when sqlstate '42501' then null; end $$;
reset role;

select pg_temp.expect_zt((select (r ->> 'version')::int = (select v from zt_v0) from zt_saved), 'saving the tabs does not move the version');
select pg_temp.expect_zt((select r -> 'categories' -> 0 ->> 'id' = 'malls' from zt_saved), 'the tab is saved');
select pg_temp.expect_zt((select r -> 'zones' -> 0 ->> 'category' = 'malls' from zt_driver), 'the zone of the new tab reaches the driver');
select pg_temp.expect_zt((select r -> 'categories' -> 0 ->> 'ar' = 'المولات' from zt_driver), 'the tabs reach the driver');
select pg_temp.expect_zt((select r -> 'countries' -> 'SA' -> 'zones' -> 0 ->> 'name' = 'Mall One' from zt_zones), 'the zones are saved with the tab');
select pg_temp.expect_zt(private.zones_ok('[{"name":"A","category":"airport","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb), 'built-in zones stay valid');
select pg_temp.expect_zt(not private.zones_ok('[{"name":"A","category":"Bad Tab","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb), 'a malformed category stays refused');

-- Back as it was.
delete from public.app_config where key = 'zone_policy';
insert into public.app_config (key, value) select 'zone_policy', value from zt_before;
delete from public.admins where user_id = '12100000-0000-0000-0000-000000000001';
delete from public.drivers where id::text like '12100000-%';
delete from auth.users where id::text like '12100000-%';
