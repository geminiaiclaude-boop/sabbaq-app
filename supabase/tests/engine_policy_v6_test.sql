-- Schema 6 of the remote engine (0074): the «decision» section passes the server's check exactly when the phones
-- would read it, and needs schema 6 so no older phone is ever sent one.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_v6(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

select pg_temp.expect_v6(private.engine_policy_errors('{"schema":6,"decision":{"destination_hold_ms":300,"keep_condition_reason":false,
    "other_language":true,"other_language_whole_word":false,"alias_without_location":false,"bypass_needs_price":false,
    "place_terms":[["الكورنيش الشمالي","north corniche"],["العليا","olaya","al olaya"]]}}'::jsonb) = '{}', 'a valid decision section passes');
select pg_temp.expect_v6('schema_needs_6' = any(private.engine_policy_errors('{"schema":5,"decision":{"destination_hold_ms":300}}'::jsonb)), 'decision needs schema 6');
select pg_temp.expect_v6('decision:destination_hold_ms' = any(private.engine_policy_errors('{"schema":6,"decision":{"destination_hold_ms":900}}'::jsonb)), 'hold bound');
select pg_temp.expect_v6('decision:destination_hold_ms' = any(private.engine_policy_errors('{"schema":6,"decision":{"destination_hold_ms":2.5}}'::jsonb)), 'hold is whole');
select pg_temp.expect_v6('decision:keep_condition_reason' = any(private.engine_policy_errors('{"schema":6,"decision":{"keep_condition_reason":"no"}}'::jsonb)), 'flags are booleans');
select pg_temp.expect_v6('decision:place_terms' = any(private.engine_policy_errors('{"schema":6,"decision":{"place_terms":[["x","airport"]]}}'::jsonb)), 'words of 2 characters at least');
select pg_temp.expect_v6('decision:place_terms' = any(private.engine_policy_errors('{"schema":6,"decision":{"place_terms":[["مطار"]]}}'::jsonb)), 'a group has two words at least');
select pg_temp.expect_v6('unknown_decision:code' = any(private.engine_policy_errors('{"schema":6,"decision":{"code":"x"}}'::jsonb)), 'unknown decision key');
select pg_temp.expect_v6('schema' = any(private.engine_policy_errors('{"schema":7}'::jsonb)), 'schema 7 is unknown');
select pg_temp.expect_v6(private.engine_policy_errors('{"schema":5,"zones":{"region_deg":0.5}}'::jsonb) = '{}', 'schema 5 unchanged');
