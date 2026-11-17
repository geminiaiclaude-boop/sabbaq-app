-- Schema 9 of the remote engine (0090): turbo's condition rule passes the server's check exactly when the phones
-- would read it, and needs schema 9 so no older phone is ever sent it.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_v9(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

select pg_temp.expect_v9(private.engine_policy_errors('{"schema":9,"decision":{"turbo_waits_for_every_condition":false}}'::jsonb) = '{}', 'a schema-9 policy passes');
select pg_temp.expect_v9('schema_needs_9' = any(private.engine_policy_errors('{"schema":8,"decision":{"turbo_waits_for_every_condition":false}}'::jsonb)), 'turbo''s rule needs schema 9');
select pg_temp.expect_v9('decision:turbo_waits_for_every_condition' = any(private.engine_policy_errors('{"schema":9,"decision":{"turbo_waits_for_every_condition":"no"}}'::jsonb)), 'turbo''s rule is a switch');
select pg_temp.expect_v9('schema' = any(private.engine_policy_errors(jsonb_build_object('schema', (private.engine_policy_spec()->>'schema')::int + 1))), 'no schema above the current one');
select pg_temp.expect_v9(private.engine_policy_errors('{"schema":8,"decision":{"zone_hold_ms":300,"unread_price_passes":false}}'::jsonb) = '{}', 'schema 8 still passes');
select pg_temp.expect_v9((private.engine_policy_spec() ->> 'schema')::int >= 9, 'the spec reads schema 9');
