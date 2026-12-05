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
select pg_temp.expect_v6('schema' = any(private.engine_policy_errors(jsonb_build_object('schema', (private.engine_policy_spec() ->> 'schema')::int + 1))), 'a schema above the newest is unknown');
select pg_temp.expect_v6(private.engine_policy_errors('{"schema":5,"zones":{"region_deg":0.5}}'::jsonb) = '{}', 'schema 5 unchanged');
-- The rest of the accept cycle (0074): packages, reading budgets and the tap's hold, holds and the clock limit.
select pg_temp.expect_v6(private.engine_policy_errors('{"schema":6,"lists":{"apps.jeeny_packages":{"add":["com.jeeny.driver"]}},
    "timing":{"subtree_parse_budget_ms":40,"probe_budget_ms":20,"booked_read_idle_budget_ms":60,"late_capture_budget_ms":120,"min_tap_hold_ms":60},
    "decision":{"max_holds":3,"clock_tamper_hours":6}}'::jsonb) = '{}', 'packages, budgets, holds and clock pass');
select pg_temp.expect_v6('entry:apps.bolt_packages' = any(private.engine_policy_errors('{"schema":6,"lists":{"apps.bolt_packages":{"add":["not a package"]}}}'::jsonb)), 'a package name only');
select pg_temp.expect_v6('entry:apps.bolt_packages' = any(private.engine_policy_errors('{"schema":6,"lists":{"apps.bolt_packages":{"add":["nodot"]}}}'::jsonb)), 'a package has a dot');
select pg_temp.expect_v6('schema_needs_6' = any(private.engine_policy_errors('{"schema":5,"lists":{"apps.petra_packages":{"add":["com.petra.x"]}}}'::jsonb)), 'packages need schema 6');
select pg_temp.expect_v6('schema_needs_6' = any(private.engine_policy_errors('{"schema":5,"timing":{"min_tap_hold_ms":60}}'::jsonb)), 'the new timings need schema 6');
select pg_temp.expect_v6('timing:subtree_parse_budget_ms' = any(private.engine_policy_errors('{"schema":6,"timing":{"subtree_parse_budget_ms":500}}'::jsonb)), 'budget bound');
select pg_temp.expect_v6('decision:max_holds' = any(private.engine_policy_errors('{"schema":6,"decision":{"max_holds":9}}'::jsonb)), 'holds bound');
select pg_temp.expect_v6('decision:clock_tamper_hours' = any(private.engine_policy_errors('{"schema":6,"decision":{"clock_tamper_hours":0}}'::jsonb)), 'clock bound');
select pg_temp.expect_v6('entry:apps.jeeny_packages' = any(private.engine_policy_errors('{"schema":6,"lists":{"apps.jeeny_packages":{"add":["com.whatsapp"]}}}'::jsonb)), 'only a package of the ride app itself');
select pg_temp.expect_v6('entry:apps.bolt_packages' = any(private.engine_policy_errors('{"schema":6,"lists":{"apps.bolt_packages":{"add":["com.android.bolt"]}}}'::jsonb)), 'no system package');
select pg_temp.expect_v6('entry:apps.petra_packages' = any(private.engine_policy_errors('{"schema":6,"lists":{"apps.petra_packages":{"add":["app.sabbaq.petra"]}}}'::jsonb)), 'never Sabbaq itself');
