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

-- #26 (0172): a version whose repairs keep failing waits longer each time, and the third failure is told at once.
reset role;
select set_config('request.jwt.claim.sub', '', false);
delete from public.engine_policies where status in ('pilot', 'rollout');
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('17200000-0000-0000-0000-000000000001', 'g172-1@test.invalid', '{}', '{}'),
    ('17200000-0000-0000-0000-000000000002', 'g172-2@test.invalid', '{}', '{}') on conflict do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('17200000-0000-0000-0000-000000000001', 'Escalate 1', 'active', now() + interval '3 days'),
    ('17200000-0000-0000-0000-000000000002', 'Escalate 2', 'active', now() + interval '3 days') on conflict (id) do nothing;
update public.drivers set created_at = now() - interval '10 days', device_id = 'g172-device-' || right(id::text, 1) where id::text like '17200000-%';
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, event_count, ingested_by, received_at, target_app_version, config_version)
select gen_random_uuid(), now(), 'a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'CLICK_RESULT', 'gesture', 9, d::uuid, now(), '77.7.7', 'ep0'
from unnest(array['17200000-0000-0000-0000-000000000001', '17200000-0000-0000-0000-000000000002']) d;
delete from private.autoheal_log where version = '77.7.7';
insert into private.autoheal_log (provider, version, stage, at) values
    ('jeeny', '77.7.7', 'dropped', now() - interval '6 days'), ('jeeny', '77.7.7', 'dropped', now() - interval '4 days'),
    ('jeeny', '77.7.7', 'dropped', now() - interval '30 hours');
select pg_temp.expect_g(private.autoheal_job() not like '%77.7.7%', 'three failures: a day and a half later is still inside the wait');
update private.autoheal_log set at = at - interval '3 days' where version = '77.7.7';
select pg_temp.expect_g(private.autoheal_job() = 'waiting:jeeny:77.7.7', 'after the longer wait the version is asked again');
select pg_temp.expect_g(exists (select 1 from private.autoheal_log where version = '77.7.7' and stage = 'requested' and detail like 'escalated%'),
    'the third failure is told to the administrators');
delete from private.autoheal_log where version = '77.7.7';
delete from public.offer_telemetry_events where ingested_by::text like '17200000-%';
delete from public.drivers where id::text like '17200000-%';
delete from auth.users where id::text like '17200000-%';

-- #34 (0177): the audit log drops a row's secret columns by their names, and the phantom «places_api_key» is gone.
reset role;
select pg_temp.expect_g(position('places_api_key' in pg_get_functiondef('private.audit_admin_change()'::regprocedure)) = 0,
    'no column name that no table has');
create table public.g279_secret_probe (id text primary key, webhook_token text, client_secret text, label text);
create trigger g279_secret_probe_audit after insert or update or delete on public.g279_secret_probe
    for each row execute function private.audit_admin_change();
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
values ('17700000-0000-0000-0000-0000000000a1', 'g177@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('17700000-0000-0000-0000-0000000000a1');
select set_config('request.jwt.claim.sub', '17700000-0000-0000-0000-0000000000a1', false);
select set_config('request.path', '', false);
set role authenticated;
select pg_temp.expect_g(public.is_admin(), 'the probe writes as an administrator');
reset role;
-- The trigger reads auth.uid() from the claim, whatever the role that wrote the row.
insert into public.g279_secret_probe values ('p1', 'tok-SHOULD-NOT-LOG', 'sec-SHOULD-NOT-LOG', 'kept');
select pg_temp.expect_g(exists (select 1 from public.audit_log where action = 'g279_secret_probe_insert' and detail ->> 'label' = 'kept'),
    'the row is logged');
select pg_temp.expect_g(not exists (select 1 from public.audit_log where detail::text like '%SHOULD-NOT-LOG%'),
    'a column named as a secret never reaches the log');
drop table public.g279_secret_probe;
delete from public.audit_log where actor = '17700000-0000-0000-0000-0000000000a1';
delete from public.admins where user_id = '17700000-0000-0000-0000-0000000000a1';
delete from auth.users where id = '17700000-0000-0000-0000-0000000000a1';
select set_config('request.jwt.claim.sub', '', false);
