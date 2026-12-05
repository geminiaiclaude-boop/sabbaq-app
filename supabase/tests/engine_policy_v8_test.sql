-- Schema 8 of the remote engine (0083): the place wait, the unread-fare and weak-word rules and the street lists pass
-- the server's check exactly when the phones would read them, and need schema 8 so no older phone is ever sent one.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_v8(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

select pg_temp.expect_v8(private.engine_policy_errors('{"schema":8,"decision":{"zone_hold_ms":300,"zone_holds":2,"unread_price_passes":false,"weak_accept_not_offer":false},"lists":{"zones.street_words":{"add":["rdx"]},"zones.son_words":{"add":["bint"]}}}'::jsonb) = '{}', 'a schema-8 policy passes');
select pg_temp.expect_v8('schema_needs_8' = any(private.engine_policy_errors('{"schema":7,"decision":{"zone_hold_ms":300}}'::jsonb)), 'the place wait needs schema 8');
select pg_temp.expect_v8('schema_needs_8' = any(private.engine_policy_errors('{"schema":7,"decision":{"unread_price_passes":false}}'::jsonb)), 'a schema-8 rule needs schema 8');
select pg_temp.expect_v8('schema_needs_8' = any(private.engine_policy_errors('{"schema":7,"lists":{"zones.son_words":{"add":["bint"]}}}'::jsonb)), 'the street lists need schema 8');
select pg_temp.expect_v8('decision:zone_hold_ms' = any(private.engine_policy_errors('{"schema":8,"decision":{"zone_hold_ms":900}}'::jsonb)), 'the place wait stays in bounds');
select pg_temp.expect_v8('decision:zone_holds' = any(private.engine_policy_errors('{"schema":8,"decision":{"zone_holds":9}}'::jsonb)), 'the place waits stay in bounds');
select pg_temp.expect_v8(private.engine_policy_errors('{"schema":7,"timing":{"semantic_cap_ms":90}}'::jsonb) = '{}', 'schema 7 still passes');
select pg_temp.expect_v8((private.engine_policy_spec() ->> 'schema')::int >= 8, 'the spec reads schema 8');
