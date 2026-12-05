-- Default zones by city and category (0022). Run after zone_policy_test.sql.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_zones(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then
        raise exception 'EXPECTATION FAILED: %', p_what;
    end if;
end;
$$;
grant execute on function pg_temp.expect_zones(boolean, text) to authenticated, anon;
-- The country as it is now, as the panel sends it with a save (0115 p_expected; 0137 closed the save without it).
create or replace function pg_temp.zones_now(p_country text) returns jsonb language sql security definer set search_path = pg_catalog, public as $zn$
    select jsonb_build_object('enabled', coalesce((c ->> 'enabled')::boolean, false), 'zones', coalesce(c -> 'zones', '[]'::jsonb))
    from (select coalesce(private.zone_policy_row() -> 'countries' -> p_country, '{}'::jsonb) c) x
$zn$;
grant execute on function pg_temp.zones_now(text) to authenticated, anon;

-- A city and a category are accepted; a zone without them still is (it covers the whole country).
select pg_temp.expect_zones(private.zones_ok(
    '[{"name":"مطار الملك خالد","city":"riyadh","category":"airport","points":[[24.9,46.7],[24.9,46.75],[24.95,46.72]]},
      {"name":"كل الدولة","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb), 'city and category accepted');

-- A bad city id or an unknown category is refused.
select pg_temp.expect_zones(not private.zones_ok(
    '[{"name":"A","city":"Riyadh City","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb), 'city id must be lowercase without spaces');
select pg_temp.expect_zones(not private.zones_ok(
    '[{"name":"A","city":"","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb), 'empty city refused');
-- Since 0121 a category is any id of that form; one that is no built-in and no tab of the policy is refused on save.
select pg_temp.expect_zones(not private.zones_ok(
    '[{"name":"A","category":"Mall Two","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb), 'malformed category refused');
select pg_temp.expect_zones(not private.zone_categories_known(
    '[{"name":"A","category":"mall","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb, '[]'::jsonb), 'unknown category refused');
select pg_temp.expect_zones(not private.zones_ok(
    '[{"name":"A","city":7,"points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]'::jsonb), 'city must be text');

-- 500 zones per country, not 501.
select pg_temp.expect_zones(private.zones_ok((select jsonb_agg(jsonb_build_object('name', 'Z' || n, 'city', 'riyadh',
    'points', '[[24.6,46.6],[24.6,46.7],[24.7,46.7]]'::jsonb)) from generate_series(1, 500) n)), '500 zones accepted');
select pg_temp.expect_zones(not private.zones_ok((select jsonb_agg(jsonb_build_object('name', 'Z' || n,
    'points', '[[24.6,46.6],[24.6,46.7],[24.7,46.7]]'::jsonb)) from generate_series(1, 501) n)), '501 zones refused');

-- The published zones reach the driver with their city and category, untouched.
set role authenticated;
select set_config('request.jwt.claim.sub', '20e00000-0000-0000-0000-000000000001', false);
select public.admin_set_global_zones('SA', true,
    '[{"name":"مطار الملك خالد","city":"riyadh","category":"airport","points":[[24.9,46.7],[24.9,46.75],[24.95,46.72]]}]'::jsonb, pg_temp.zones_now('SA'));
select set_config('request.jwt.claim.sub', '20e00000-0000-0000-0000-000000000002', false);
select pg_temp.expect_zones(public.zone_policy(true) -> 'zones' -> 0 ->> 'city' = 'riyadh'
    and public.zone_policy(true) -> 'zones' -> 0 ->> 'category' = 'airport', 'the driver receives city and category');
reset role;
