-- A receipt or a support file is recorded only when it was uploaded (0034).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_uf(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_uf(boolean, text) to authenticated, anon;

reset role;
-- The local database has no storage schema; a minimal one stands in for Supabase Storage here.
create schema if not exists storage;
create table if not exists storage.objects (bucket_id text, name text);
insert into storage.objects (bucket_id, name) values
    ('support', 'fa800000-0000-0000-0000-000000000002/44444444-4444-4444-8444-444444444444.jpg');

select pg_temp.expect_uf(private.storage_object_exists('support', 'fa800000-0000-0000-0000-000000000002/44444444-4444-4444-8444-444444444444.jpg'), 'an uploaded file exists');
select pg_temp.expect_uf(not private.storage_object_exists('support', 'fa800000-0000-0000-0000-000000000002/55555555-5555-4555-8555-555555555555.jpg'), 'a missing file does not');
select pg_temp.expect_uf(private.storage_object_exists('receipts', null), 'no file is fine');

-- Through the real RPC as the driver: the uploaded photo is accepted, a never-uploaded one is refused.
grant usage on schema storage to authenticated;
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000002', false);
select pg_temp.expect_uf(not (public.support_send('00000000-0000-4000-8000-0000000008c1', null, null, null,
    'fa800000-0000-0000-0000-000000000002/44444444-4444-4444-8444-444444444444.jpg') ->> 'duplicate')::boolean, 'uploaded photo accepted');
do $$ begin
    perform public.support_send('00000000-0000-4000-8000-0000000008c2', null, null, null,
        'fa800000-0000-0000-0000-000000000002/55555555-5555-4555-8555-555555555555.jpg');
    raise exception 'EXPECTATION FAILED: a never-uploaded photo was recorded';
exception when invalid_parameter_value then null;
end $$;
reset role;
drop table storage.objects;
drop schema storage;
