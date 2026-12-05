-- Schema 5 of the remote engine (0057): tap rules and screen profiles pass the server's check exactly when the phones
-- would read them, and need schema 5 so no older phone is ever sent one.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_v5(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

select pg_temp.expect_v5(private.engine_policy_errors('{"schema":5,"tap":{"climb_hops":3,"max_target_share":0.25,"methods":["semantic","gesture"]},
    "profiles":[{"id":"jeeny_24_1_offer","app":"jeeny","versions":{"from":"24.1.0"},"mode":"shadow","when":[{"starts":"قبول العرض"}],
                 "accept":{"find":[{"starts":"قبول العرض"}],"climb":3,"max_share":0.25,"point":"label"}},
                {"id":"jeeny_broken","app":"jeeny","mode":"block","when":[{"text":"x"}]}]}'::jsonb) = '{}', 'a valid schema-5 policy passes');
select pg_temp.expect_v5('schema_needs_5' = any(private.engine_policy_errors('{"schema":4,"tap":{"climb_hops":2}}'::jsonb)), 'tap rules need schema 5');
select pg_temp.expect_v5('schema_needs_5' = any(private.engine_policy_errors('{"profiles":[]}'::jsonb)), 'profiles need schema 5');
select pg_temp.expect_v5('tap:climb_hops' = any(private.engine_policy_errors('{"schema":5,"tap":{"climb_hops":9}}'::jsonb)), 'climb bound');
select pg_temp.expect_v5('tap:max_target_share' = any(private.engine_policy_errors('{"schema":5,"tap":{"max_target_share":0.01}}'::jsonb)), 'share bound');
select pg_temp.expect_v5('tap:methods' = any(private.engine_policy_errors('{"schema":5,"tap":{"methods":["semantic","semantic"]}}'::jsonb)), 'no repeated method');
select pg_temp.expect_v5('tap:methods' = any(private.engine_policy_errors('{"schema":5,"tap":{"methods":["teleport"]}}'::jsonb)), 'only known methods');
select pg_temp.expect_v5('unknown_tap:speed' = any(private.engine_policy_errors('{"schema":5,"tap":{"speed":1}}'::jsonb)), 'unknown tap key');
select pg_temp.expect_v5('profile:a' = any(private.engine_policy_errors('{"schema":5,"profiles":[{"id":"a","app":"uber","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}}]}'::jsonb)), 'unknown app');
select pg_temp.expect_v5('profile:a' = any(private.engine_policy_errors('{"schema":5,"profiles":[{"id":"a","app":"jeeny","mode":"live","when":[{"text":"x"}]}]}'::jsonb)), 'an offer profile needs accept');
select pg_temp.expect_v5('profile:a' = any(private.engine_policy_errors('{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[],"accept":{"find":[{"text":"x"}]}}]}'::jsonb)), 'markers required');
select pg_temp.expect_v5('profile:a' = any(private.engine_policy_errors('{"schema":5,"profiles":[{"id":"a","app":"jeeny","code":"rm -rf","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}}]}'::jsonb)), 'no unknown key');
select pg_temp.expect_v5('profiles:duplicate_id' = any(private.engine_policy_errors('{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}},{"id":"a","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}}]}'::jsonb)), 'ids are unique');
select pg_temp.expect_v5('schema' = any(private.engine_policy_errors(jsonb_build_object('schema', (private.engine_policy_spec() ->> 'schema')::int + 1))), 'a schema above the newest is unknown');
-- A schema-4 policy is still served to schema-4 phones as before.
select pg_temp.expect_v5(private.engine_policy_errors('{"schema":4,"switches":{"trip_mode":false}}'::jsonb) = '{}', 'schema 4 unchanged');
-- Zone and place rules (schema 5).
select pg_temp.expect_v5(private.engine_policy_errors('{"schema":5,"zones":{"unknown_exclude_radius_km":5,"verdict_ttl_ms":60000,"region_deg":0.5,"geocode_order":["phone","server"],"corridor_every_ms":120000}}'::jsonb) = '{}', 'valid zone rules pass');
select pg_temp.expect_v5('zones:unknown_exclude_radius_km' = any(private.engine_policy_errors('{"schema":5,"zones":{"unknown_exclude_radius_km":500}}'::jsonb)), 'radius bound');
select pg_temp.expect_v5('zones:geocode_order' = any(private.engine_policy_errors('{"schema":5,"zones":{"geocode_order":["bing"]}}'::jsonb)), 'known geocoders only');
select pg_temp.expect_v5('unknown_zones:x' = any(private.engine_policy_errors('{"schema":5,"zones":{"x":1}}'::jsonb)), 'unknown zone key');
select pg_temp.expect_v5('schema_needs_5' = any(private.engine_policy_errors('{"schema":4,"zones":{"region_deg":0.5}}'::jsonb)), 'zone rules need schema 5');
select pg_temp.expect_v5(private.engine_policy_errors('{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]},"payment":{"cash":[{"text":"نقدا"}]},"after_accept":[{"find":[{"text":"تأكيد"}]}]}]}'::jsonb) = '{}', 'profile condition fields and follow-up steps pass');
