-- 0095: schema 10, "code" (the remote engine's signed package), checked as the phone's EnginePolicy.parseCode checks it.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ec(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

select pg_temp.expect_ec(cardinality(private.engine_policy_errors(
    '{"schema":10,"code":{"version":3,"api":1,"url":"https://x.supabase.co/storage/v1/object/public/engine/e3.js","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","sig":"MEUCIQ+/=","mode":"live"}}'::jsonb)) = 0,
    'a signed package is accepted');
select pg_temp.expect_ec('schema_needs_10' = any(private.engine_policy_errors(
    '{"schema":9,"code":{"version":3,"api":1,"url":"https://h/e.js","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","sig":"QUJD","mode":"shadow"}}'::jsonb)),
    'older schemas never carry a package');
select pg_temp.expect_ec('code:url' = any(private.engine_policy_errors(
    '{"schema":10,"code":{"version":3,"api":1,"url":"http://h/e.js","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","sig":"QUJD","mode":"shadow"}}'::jsonb)), 'https only');
select pg_temp.expect_ec('code:sha256' = any(private.engine_policy_errors(
    '{"schema":10,"code":{"version":3,"api":1,"url":"https://h/e.js","sha256":"XYZ","sig":"QUJD","mode":"shadow"}}'::jsonb)), 'a real SHA-256');
select pg_temp.expect_ec('code:sig' = any(private.engine_policy_errors(
    '{"schema":10,"code":{"version":3,"api":1,"url":"https://h/e.js","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","sig":"not base64!","mode":"shadow"}}'::jsonb)), 'a base64 signature');
select pg_temp.expect_ec('code:mode' = any(private.engine_policy_errors(
    '{"schema":10,"code":{"version":3,"api":1,"url":"https://h/e.js","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","sig":"QUJD","mode":"maybe"}}'::jsonb)), 'shadow or live');
select pg_temp.expect_ec('code:keys' = any(private.engine_policy_errors('{"schema":10,"code":{"version":3}}'::jsonb)), 'all six keys');
select pg_temp.expect_ec((private.engine_policy_spec() ->> 'schema')::int >= 10, 'the spec reads schema 10 (or a later one, 0100)');
