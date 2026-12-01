-- 0169 (Gemini 279 #6, #8): the self-repair's failure notes are kept, and a support file's use is told only to its owner
-- or an administrator.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_g(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_g(boolean, text) to authenticated, anon;
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('16900000-0000-0000-0000-000000000001', 'g1@example.test', '{}'::jsonb, '{}'::jsonb),
    ('16900000-0000-0000-0000-000000000002', 'g2@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values
    ('16900000-0000-0000-0000-000000000001', 'G One', 'active'), ('16900000-0000-0000-0000-000000000002', 'G Two', 'active');
insert into public.support_threads (driver_id) values ('16900000-0000-0000-0000-000000000001') on conflict do nothing;
insert into public.support_messages (driver_id, client_id, sender, body, image_path)
values ('16900000-0000-0000-0000-000000000001', gen_random_uuid(), 'driver', 'photo', '16900000-0000-0000-0000-000000000001/16900000-0000-0000-0000-0000000000aa.jpg');
set role authenticated;
select set_config('request.jwt.claim.sub', '16900000-0000-0000-0000-000000000001', false);
select pg_temp.expect_g(public.support_file_in_use('16900000-0000-0000-0000-000000000001/16900000-0000-0000-0000-0000000000aa.jpg'), 'the owner learns their file is in use');
select set_config('request.jwt.claim.sub', '16900000-0000-0000-0000-000000000002', false);
select pg_temp.expect_g(not public.support_file_in_use('16900000-0000-0000-0000-000000000001/16900000-0000-0000-0000-0000000000aa.jpg'), 'another driver learns nothing of it');
reset role;
select pg_temp.expect_g(private.support_file_used('16900000-0000-0000-0000-000000000001/16900000-0000-0000-0000-0000000000aa.jpg'), 'the sweeps still see the file in use with no caller');
select public.autoheal_note((select secret from private.autoheal_secret), 'jeeny', '9.9.9', 'samples_failed', 'x');
select pg_temp.expect_g(exists (select 1 from private.autoheal_log where version = '9.9.9' and stage = 'samples_failed'), 'a failed sample read is logged');
delete from private.autoheal_log where version = '9.9.9';
delete from public.support_messages where driver_id = '16900000-0000-0000-0000-000000000001';
delete from public.support_threads where driver_id = '16900000-0000-0000-0000-000000000001';
delete from public.drivers where id::text like '16900000-%';
delete from auth.users where id::text like '16900000-%';
