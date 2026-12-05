-- 0105: schema 12, the rule that skips a fare or destination wait which cannot change the decision.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_s12(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

reset role;
select pg_temp.expect_s12((private.engine_policy_spec() ->> 'schema')::int >= 12, 'the spec is schema 12 or later (13 since 0135)');
select pg_temp.expect_s12(cardinality(private.engine_policy_errors('{"schema":12,"decision":{"skip_needless_holds":false}}'::jsonb)) = 0,
    'schema 12 takes the rule');
select pg_temp.expect_s12('schema_needs_12' = any(private.engine_policy_errors('{"schema":11,"decision":{"skip_needless_holds":false}}'::jsonb)),
    'a schema-11 policy never carries it (older phones refuse it)');
select pg_temp.expect_s12('decision:skip_needless_holds' = any(private.engine_policy_errors('{"schema":12,"decision":{"skip_needless_holds":"no"}}'::jsonb)),
    'the rule is a boolean');
select pg_temp.expect_s12(cardinality(private.engine_policy_errors(
    '{"schema":11,"switches":{"notification_accept":false},"decision":{"turbo_waits_for_every_condition":false}}'::jsonb)) = 0,
    'a schema-11 policy without the rule stays valid');
select pg_temp.expect_s12('schema' = any(private.engine_policy_errors(jsonb_build_object('schema', (private.engine_policy_spec() ->> 'schema')::int + 1))), 'no schema beyond the current one (the current + 1)');
-- The retake of an offer whose card stays in front (0109): timing keys of schema 12, within their bounds.
select pg_temp.expect_s12(cardinality(private.engine_policy_errors('{"schema":12,"timing":{"retake_after_ms":1200,"retakes":3}}'::jsonb)) = 0,
    'schema 12 takes the retake timing');
select pg_temp.expect_s12('schema_needs_12' = any(private.engine_policy_errors('{"schema":11,"timing":{"retake_after_ms":1200}}'::jsonb)),
    'not below schema 12');
select pg_temp.expect_s12('timing:retakes' = any(private.engine_policy_errors('{"schema":12,"timing":{"retakes":9}}'::jsonb)),
    'retakes within 0-3');
