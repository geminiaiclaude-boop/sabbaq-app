-- Default Saudi destination exclusions seeded with the new app (0028). Runs before
-- zone_policy_test.sql, which starts from an empty policy, so it clears the seed when done.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_seed(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then
        raise exception 'EXPECTATION FAILED: %', p_what;
    end if;
end;
$$;
grant execute on function pg_temp.expect_seed(boolean, text) to authenticated, anon;

-- After the migrations Saudi Arabia has the ready list, switched on, valid, and the seed is audited.
select pg_temp.expect_seed((private.zone_policy_row() #>> '{countries,SA,enabled}')::boolean
    and jsonb_array_length(private.zone_policy_row() #> '{countries,SA,zones}') = 16
    and private.zones_ok(private.zone_policy_row() #> '{countries,SA,zones}')
    and (private.zone_policy_row() ->> 'version')::int = 1, 'Saudi default zones seeded and on');
select pg_temp.expect_seed(private.zone_policy_row() #>> '{countries,SA,zones,0,city}' = 'riyadh'
    and private.zone_policy_row() #>> '{countries,SA,zones,0,category}' = 'airport', 'zones keep their city and category');
select pg_temp.expect_seed((select count(*) from public.audit_log where action = 'seed_default_zones') = 1, 'seed audited');
select pg_temp.expect_seed(private.zone_policy_row() #> '{countries,JO}' is null, 'Jordan untouched');

-- A list the administration already set is never replaced by running the seed again.
update public.app_config set value = jsonb_set(value, '{countries,SA,zones}',
    '[{"name":"قائمة الإدارة","points":[[24.6,46.6],[24.6,46.7],[24.7,46.7]]}]') where key = 'zone_policy';
\ir ../migrations/0028_default_zones_sa.sql
select pg_temp.expect_seed(jsonb_array_length(private.zone_policy_row() #> '{countries,SA,zones}') = 1
    and private.zone_policy_row() #>> '{countries,SA,zones,0,name}' = 'قائمة الإدارة'
    and (select count(*) from public.audit_log where action = 'seed_default_zones') = 1, 'an admin list is kept');

-- The zone policy suite starts from nothing published.
delete from public.app_config where key = 'zone_policy';
delete from public.audit_log where action = 'seed_default_zones';
