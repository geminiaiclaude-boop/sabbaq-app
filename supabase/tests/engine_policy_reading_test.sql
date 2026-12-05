-- Engine policy schema 2 (0038): the "reading" part and the new lists, checked by the server, and
-- never served to a phone that does not read them. Runs inside its own transaction and rolls back.
\set ON_ERROR_STOP on
reset role;
begin;
create or replace function pg_temp.expect_er(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_er(boolean, text) to authenticated, anon;

select pg_temp.expect_er(cardinality(private.engine_policy_errors('{"schema":2,"reading":{"jeeny_missing_minutes":"unknown","unknown_time":"pass","jeeny_time_phrases":[{"text":"يبعُد دقائق","minutes":0}]},"lists":{"verify.active_ride":{"add":["بدأت الرحلة"]}}}'::jsonb)) = 0, 'a full schema-2 body is valid');
select pg_temp.expect_er(cardinality(private.engine_policy_errors('{"schema":2,"reading":{"jeeny_missing_minutes":5}}'::jsonb)) = 0, 'a fixed number of minutes is valid');
select pg_temp.expect_er('schema_needs_2' = any (private.engine_policy_errors('{"schema":1,"reading":{"unknown_time":"fail"}}'::jsonb)), 'reading needs schema 2');
select pg_temp.expect_er('schema_needs_2' = any (private.engine_policy_errors('{"reading":{"unknown_time":"fail"}}'::jsonb)), 'no schema means 1');
select pg_temp.expect_er('schema_needs_2' = any (private.engine_policy_errors('{"lists":{"host.offer_signal":{"add":["kk"]}}}'::jsonb)), 'a new list needs schema 2');
select pg_temp.expect_er('schema' = any (private.engine_policy_errors(jsonb_build_object('schema', (private.engine_policy_spec() ->> 'schema')::int + 1))), 'unknown schema refused');
select pg_temp.expect_er('schema' = any (private.engine_policy_errors('{"schema":3,"switches":{"trip_mode":false}}'::jsonb)), 'a schema-4 switch needs schema 4');
select pg_temp.expect_er(cardinality(private.engine_policy_errors('{"schema":4,"lists":{"trip.petra_go_offline":{"add":["x"]}},"timing":{"price_hold_ms":0}}'::jsonb)) = 0, 'schema 4 parts accepted');
select pg_temp.expect_er('schema' = any (private.engine_policy_errors('{"schema":2,"switches":{"post_click_retry":false}}'::jsonb)), 'the new switch needs schema 3');
select pg_temp.expect_er(cardinality(private.engine_policy_errors('{"schema":3,"switches":{"post_click_retry":false}}'::jsonb)) = 0, 'schema 3 may use it');
select pg_temp.expect_er('reading:jeeny_missing_minutes' = any (private.engine_policy_errors('{"schema":2,"reading":{"jeeny_missing_minutes":61}}'::jsonb)), 'minutes above the bound');
select pg_temp.expect_er('reading:jeeny_missing_minutes' = any (private.engine_policy_errors('{"schema":2,"reading":{"jeeny_missing_minutes":1.5}}'::jsonb)), 'a fraction is refused');
select pg_temp.expect_er('reading:jeeny_missing_minutes' = any (private.engine_policy_errors('{"schema":2,"reading":{"jeeny_missing_minutes":"never"}}'::jsonb)), 'an unknown word is refused');
select pg_temp.expect_er('reading:unknown_time' = any (private.engine_policy_errors('{"schema":2,"reading":{"unknown_time":true}}'::jsonb)), 'unknown_time is a word');
select pg_temp.expect_er('reading:jeeny_time_phrases' = any (private.engine_policy_errors('{"schema":2,"reading":{"jeeny_time_phrases":[{"text":"x","minutes":121}]}}'::jsonb)), 'phrase minutes bound');
select pg_temp.expect_er('reading:jeeny_time_phrases' = any (private.engine_policy_errors('{"schema":2,"reading":{"jeeny_time_phrases":[{"text":"   ","minutes":1}]}}'::jsonb)), 'blank phrase');
select pg_temp.expect_er('reading:jeeny_time_phrases' = any (private.engine_policy_errors('{"schema":2,"reading":{"jeeny_time_phrases":[{"text":"x","minutes":1,"z":1}]}}'::jsonb)), 'unknown phrase key');
select pg_temp.expect_er('unknown_reading:zz' = any (private.engine_policy_errors('{"schema":2,"reading":{"zz":1}}'::jsonb)), 'unknown reading key');

-- A schema-2 active policy reaches only a phone that reads schema 2; older phones keep version 0.
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fa900000-0000-0000-0000-000000000001', 'er-driver@example.test', '{}'::jsonb, '{}'::jsonb);
delete from public.engine_policies;
insert into public.engine_policies (version, status, body) values
    (9001, 'active', '{"schema":2,"reading":{"unknown_time":"fail"}}'::jsonb);
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa900000-0000-0000-0000-000000000001', true);
select pg_temp.expect_er((public.engine_policy(100) ->> 'version')::int = 0, 'an old phone (no schema) gets no schema-2 policy');
select pg_temp.expect_er((public.engine_policy(100, 1) ->> 'version')::int = 0, 'schema 1 gets none');
select pg_temp.expect_er((public.engine_policy(100, 2) ->> 'version')::int = 9001, 'schema 2 gets it');
reset role;
rollback;
