-- Schema 7 of the remote engine (0075): how long the accept click may hold ("semantic_cap_ms") passes the server's
-- check exactly when the phones would read it, and needs schema 7 so no older phone is ever sent one.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_v7(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

select pg_temp.expect_v7(private.engine_policy_errors('{"schema":7,"timing":{"semantic_cap_ms":90}}'::jsonb) = '{}', 'a schema-7 cap passes');
select pg_temp.expect_v7('schema_needs_7' = any(private.engine_policy_errors('{"schema":6,"timing":{"semantic_cap_ms":90}}'::jsonb)), 'the cap needs schema 7');
select pg_temp.expect_v7('timing:semantic_cap_ms' = any(private.engine_policy_errors('{"schema":7,"timing":{"semantic_cap_ms":20}}'::jsonb)), 'below the bounds');
select pg_temp.expect_v7('timing:semantic_cap_ms' = any(private.engine_policy_errors('{"schema":7,"timing":{"semantic_cap_ms":5000}}'::jsonb)), 'above the bounds');
select pg_temp.expect_v7(private.engine_policy_errors('{"schema":6,"timing":{"min_tap_hold_ms":60}}'::jsonb) = '{}', 'schema 6 still passes');
select pg_temp.expect_v7('schema' = any(private.engine_policy_errors(jsonb_build_object('schema', (private.engine_policy_spec() ->> 'schema')::int + 1))), 'a schema above the newest is unknown');
select pg_temp.expect_v7((private.engine_policy_spec() ->> 'schema')::int >= 7, 'the spec reads schema 7');
