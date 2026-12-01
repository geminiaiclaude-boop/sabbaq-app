-- 0166: the maps-upload token is checked against its digest, served to the service role only.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_ok(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
reset role;
insert into private.maps_upload_key (id, digest) values (true, repeat('ab', 32)) on conflict (id) do update set digest = excluded.digest;
select pg_temp.expect_ok(public.maps_upload_authorized(repeat('ab', 32)), 'the kept digest passes');
select pg_temp.expect_ok(not public.maps_upload_authorized(repeat('cd', 32)), 'another digest does not');
select pg_temp.expect_ok(not public.maps_upload_authorized('x'), 'a malformed one does not');
select pg_temp.expect_ok(not has_function_privilege('authenticated', 'public.maps_upload_authorized(text)', 'execute'), 'not for drivers');
select pg_temp.expect_ok(not has_function_privilege('anon', 'public.maps_upload_authorized(text)', 'execute'), 'not for anonymous callers');
select pg_temp.expect_ok(not has_table_privilege('authenticated', 'private.maps_upload_key', 'select'), 'the digest is closed');
delete from private.maps_upload_key;
