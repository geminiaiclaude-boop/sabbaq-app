-- 0100: the offer notification path under remote control (schema 11) and the learning from its samples.
-- Runs after fleet_learning_test.sql and learning_candidates_test.sql and reuses their three active drivers.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_np(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

reset role;
select pg_temp.expect_np((private.engine_policy_spec() ->> 'schema')::int >= 11, 'the spec is schema 11 or newer');
select pg_temp.expect_np(cardinality(private.engine_policy_errors(
    '{"schema":11,"switches":{"notification_accept":false},"timing":{"notif_grace_ms":1200}}'::jsonb)) = 0,
    'schema 11 takes the notification switch and its wait');
select pg_temp.expect_np('schema_needs_11' = any(private.engine_policy_errors('{"schema":10,"switches":{"notification_accept":false}}'::jsonb)),
    'a schema-10 policy never carries the switch (older phones refuse it)');
select pg_temp.expect_np('schema_needs_11' = any(private.engine_policy_errors('{"schema":10,"timing":{"notif_grace_ms":500}}'::jsonb)),
    'nor the wait');
select pg_temp.expect_np('timing:notif_grace_ms' = any(private.engine_policy_errors('{"schema":11,"timing":{"notif_grace_ms":5000}}'::jsonb)),
    'the wait keeps its bounds');
select pg_temp.expect_np('switch:notification_accept' = any(private.engine_policy_errors('{"schema":11,"switches":{"notification_accept":"no"}}'::jsonb)),
    'the switch is a boolean');
select pg_temp.expect_np('schema' = any(private.engine_policy_errors(jsonb_build_object('schema', (private.engine_policy_spec() ->> 'schema')::int + 1))), 'no schema beyond the current one (the current + 1)');
select pg_temp.expect_np(cardinality(private.engine_policy_errors('{"schema":10,"switches":{"turbo":false}}'::jsonb)) = 0,
    'a schema-10 policy without the new keys stays valid');

-- A driver's phone stores a notification sample: lines with no bounds and no node tree.
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000012', false);
select pg_temp.expect_np(public.ingest_screen_sample(jsonb_build_object('provider', 'jeeny', 'app_version', '2.0.6', 'reason', 'notif_no_minutes',
    'signature', '0000000000100aaa', 'nodes', '[{"c":"notif","v":"","b":[0,0,0,0],"k":false,"e":true,"t":"City Ride • قريب","d":0},{"c":"notif","v":"","b":[0,0,0,0],"k":false,"e":true,"t":"ر.س 25.50","d":0}]'::jsonb))
    ->> 'stored' = 'true', 'a notification sample is stored');

-- Learning reads the notification lines as it reads a missed screen: the unit after the minutes number, the word after a fare.
reset role;
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
select ('f1ee0000-0000-0000-0000-00000000001' || n)::uuid, 'jeeny', '2.0.6', r.reason, lpad(to_hex(n * 16 + r.k), 16, '7'), r.nodes
from generate_series(1, 3) n, (values
    (1, 'notif_no_minutes', '[{"c":"notif","v":"","b":[0,0,0,0],"k":false,"e":true,"t":"City Ride • 7 دقيقات","d":0}]'::jsonb),
    (2, 'notif_no_data', '[{"c":"notif","v":"","b":[0,0,0,0],"k":false,"e":true,"t":"مشوار • 4 دقايقو","d":0},{"c":"notif","v":"","b":[0,0,0,0],"k":false,"e":true,"t":"18.75 ريالات","d":0}]'::jsonb),
    (3, 'notif_no_minutes', '[{"c":"notif","v":"","b":[0,0,0,0],"k":false,"e":true,"t":"ACCEPTX","d":0}]'::jsonb)
) r(k, reason, nodes);
create temp table lc100 as select category k, word w, drivers from private.learning_candidates(now() - interval '1 hour');
select pg_temp.expect_np(exists (select 1 from lc100 where w = 'دقيقات' and k = 'time' and drivers >= 3), 'a new time word on the notification is a time candidate');
select pg_temp.expect_np(exists (select 1 from lc100 where w = 'دقايقو' and k = 'time'), 'an unread notification (no fare, no time) teaches its time word');
select pg_temp.expect_np(exists (select 1 from lc100 where w = 'ريالات' and k = 'currency'), 'and its currency word');
select pg_temp.expect_np(not exists (select 1 from lc100 where w = 'ACCEPTX'), 'no accept word is learned from a notification');
