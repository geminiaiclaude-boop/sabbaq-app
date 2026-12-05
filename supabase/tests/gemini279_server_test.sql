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
-- Three failures inside the week, the last past the 96-hour wait three failures earn (shifting all three by three days
-- took two of them out of the week, and one failure escalates nothing).
delete from private.autoheal_log where version = '77.7.7';
insert into private.autoheal_log (provider, version, stage, at) values
    ('jeeny', '77.7.7', 'dropped', now() - interval '6 days 12 hours'), ('jeeny', '77.7.7', 'dropped', now() - interval '5 days 12 hours'),
    ('jeeny', '77.7.7', 'dropped', now() - interval '4 days 12 hours');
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

-- #38 (0179): a nonce once a day for the signed-in driver, spent once by its own account; the verdict is kept and the
-- administration reads it; a foreign or old nonce is kept as the problem, never as a pass.
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('17900000-0000-0000-0000-000000000001', 'g179-1@example.test', '{}', '{}'),
    ('17900000-0000-0000-0000-000000000002', 'g179-2@example.test', '{}', '{}'),
    ('17900000-0000-0000-0000-0000000000a1', 'g179-admin@example.test', '{}', '{}');
insert into public.drivers (id, full_name, status) values
    ('17900000-0000-0000-0000-000000000001', 'I One', 'active'), ('17900000-0000-0000-0000-000000000002', 'I Two', 'active');
insert into public.admins (user_id) values ('17900000-0000-0000-0000-0000000000a1');
set role authenticated;
select set_config('request.jwt.claim.sub', '17900000-0000-0000-0000-000000000001', false);
select set_config('g179.n1', public.integrity_nonce(), false);
select set_config('g179.n2', public.integrity_nonce(), false);
reset role;
select pg_temp.expect_g(current_setting('g179.n1') ~ '^[A-Za-z0-9_-]{32,64}$' and current_setting('g179.n1') <> current_setting('g179.n2'), 'a fresh nonce each time');
select pg_temp.expect_g(public.integrity_record('17900000-0000-0000-0000-000000000002', current_setting('g179.n1'),
    array['MEETS_DEVICE_INTEGRITY'], 'UNRECOGNIZED_VERSION', 'UNLICENSED', true) = 'foreign_nonce', 'another account cannot spend it');
select pg_temp.expect_g(public.integrity_record('17900000-0000-0000-0000-000000000001', current_setting('g179.n1'),
    array['MEETS_DEVICE_INTEGRITY'], 'UNRECOGNIZED_VERSION', 'UNLICENSED', true) = 'unknown_nonce', 'a nonce is spent once, tried or not');
select pg_temp.expect_g(public.integrity_record('17900000-0000-0000-0000-000000000001', current_setting('g179.n2'),
    array['MEETS_DEVICE_INTEGRITY', 'not a word'], 'UNRECOGNIZED_VERSION', 'UNLICENSED', true) = 'ok', 'its own fresh nonce passes');
select pg_temp.expect_g((select device = array['MEETS_DEVICE_INTEGRITY'] from private.device_attestations
    where driver_id = '17900000-0000-0000-0000-000000000001' and problem is null), 'only Google''s words are kept');
set role authenticated;
select pg_temp.expect_g(public.integrity_nonce() is null, 'no second check the same day');
select set_config('request.jwt.claim.sub', '17900000-0000-0000-0000-0000000000a1', false);
select set_config('request.path', '', false);
select set_config('g179.r', public.admin_driver_integrity('17900000-0000-0000-0000-000000000001')::text, false);
reset role;
select pg_temp.expect_g((current_setting('g179.r')::jsonb ->> 'device') like '%MEETS_DEVICE_INTEGRITY%', 'the administration reads the newest verdict');
select pg_temp.expect_g(not has_function_privilege('authenticated', 'public.integrity_record(uuid, text, text[], text, text, boolean)', 'execute'),
    'a phone cannot write its own verdict');
delete from private.device_attestations where driver_id::text like '17900000-%';
delete from private.integrity_nonces where driver_id::text like '17900000-%';
delete from public.admins where user_id = '17900000-0000-0000-0000-0000000000a1';
delete from public.drivers where id::text like '17900000-%';
delete from auth.users where id::text like '17900000-%';
select set_config('request.jwt.claim.sub', '', false);

-- #46 (0181): the hourly cap is counted once per upload and trims the batch in order; the same 300 tap results and
-- 3000 decisions an hour as the per-row trigger, which now steps aside for the upload's own rows.
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values ('18100000-0000-0000-0000-000000000001', 'g181@example.test', '{}', '{}');
insert into public.drivers (id, full_name, status) values ('18100000-0000-0000-0000-000000000001', 'Cap One', 'active');
set role authenticated;
select set_config('request.jwt.claim.sub', '18100000-0000-0000-0000-000000000001', false);
-- 40 tap results of 10 each (400) and 10 decisions of 1: 300 tap results kept, the 31st row trimmed to what is left.
create temp table g181_a as select public.ingest_offer_telemetry((
    select jsonb_agg(jsonb_build_object('eventId', ('181a0000-0000-0000-0000-' || lpad(i::text, 12, '0'))::text,
        'occurredAtEpochMs', (extract(epoch from now()) * 1000)::bigint, 'appId', 'app.sabbaq.driver', 'appVersion', '2.0.6-x', 'androidApi', 34, 'correlationId', 'a1b2c3d4e5f6a7b8', 'provider', 'jeeny',
        'stage', case when i <= 40 then 'CLICK_RESULT' else 'REJECTED' end, 'reasonCode', 'semantic',
        'eventCount', case when i <= 40 then 10 else 1 end) order by i)
    from generate_series(1, 50) i)) r;
create temp table g181_b as select public.ingest_offer_telemetry(jsonb_build_array(jsonb_build_object(
    'eventId', '181b0000-0000-0000-0000-000000000001', 'occurredAtEpochMs', (extract(epoch from now()) * 1000)::bigint,
    'appId', 'app.sabbaq.driver', 'appVersion', '2.0.6-x', 'androidApi', 34, 'correlationId', 'a1b2c3d4e5f6a7b8', 'provider', 'jeeny', 'stage', 'CLICK_RESULT', 'reasonCode', 'semantic', 'eventCount', 5))) r;
reset role;
select pg_temp.expect_g((select sum(event_count) = 300 from public.offer_telemetry_events
    where ingested_by = '18100000-0000-0000-0000-000000000001' and stage = 'CLICK_RESULT'), 'tap results capped at 300 in one upload');
select pg_temp.expect_g((select count(*) = 30 from public.offer_telemetry_events
    where ingested_by = '18100000-0000-0000-0000-000000000001' and stage = 'CLICK_RESULT'), 'the first 30 rows in order, none after');
select pg_temp.expect_g((select sum(event_count) = 10 from public.offer_telemetry_events
    where ingested_by = '18100000-0000-0000-0000-000000000001' and stage = 'REJECTED'), 'another stage is not touched');
select pg_temp.expect_g((select (r ->> 'accepted')::int = 0 from g181_b), 'the next upload of the same stage in the hour is refused');
-- A negative count cannot lower the running sum: the batch is refused whole (security review of 0181).
set role authenticated;
select set_config('request.jwt.claim.sub', '18100000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.ingest_offer_telemetry(jsonb_build_array(jsonb_build_object('eventId', '181d0000-0000-0000-0000-000000000001',
        'occurredAtEpochMs', (extract(epoch from now()) * 1000)::bigint, 'appId', 'app.sabbaq.driver', 'appVersion', '2.0.6-x', 'androidApi', 34, 'correlationId', 'a1b2c3d4e5f6a7b8', 'provider', 'jeeny',
        'stage', 'REJECTED', 'reasonCode', 'x', 'eventCount', -1000)));
    raise exception 'a negative count was taken';
exception when sqlstate '22023' then null;
end $$;
reset role;
-- Any other writer still meets the row trigger's cap.
insert into public.offer_telemetry_events (event_id, occurred_at, app_id, provider, stage, reason_code, event_count, ingested_by)
values ('181c0000-0000-0000-0000-000000000001', now(), 'app.sabbaq.driver', 'jeeny', 'CLICK_RESULT', 'semantic', 7, '18100000-0000-0000-0000-000000000001');
select pg_temp.expect_g(not exists (select 1 from public.offer_telemetry_events where event_id = '181c0000-0000-0000-0000-000000000001'),
    'a direct insert past the cap is dropped by the trigger');
delete from public.offer_telemetry_events where ingested_by = '18100000-0000-0000-0000-000000000001';
delete from public.drivers where id = '18100000-0000-0000-0000-000000000001';
delete from auth.users where id = '18100000-0000-0000-0000-000000000001';
select set_config('request.jwt.claim.sub', '', false);

-- 0182 (Gemini 279 #88): a blocked limited administrator passes nothing; a full one is not locked out by it.
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('18200000-0000-0000-0000-000000000001', 'g88-support@example.test', '{}'::jsonb, '{}'::jsonb),
    ('18200000-0000-0000-0000-000000000002', 'g88-full@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values
    ('18200000-0000-0000-0000-000000000001', 'G88 Support', 'active'), ('18200000-0000-0000-0000-000000000002', 'G88 Full', 'active');
insert into public.admins (user_id, role) values ('18200000-0000-0000-0000-000000000001', 'support'), ('18200000-0000-0000-0000-000000000002', 'full');
set role authenticated;
select set_config('request.path', '/rpc/admin_support_inbox', false);
select set_config('request.jwt.claim.sub', '18200000-0000-0000-0000-000000000001', false);
select pg_temp.expect_g(public.is_admin() and public.admin_role() = 'support', 'support passes while not blocked');
reset role;
update public.drivers set status = 'banned' where id in ('18200000-0000-0000-0000-000000000001', '18200000-0000-0000-0000-000000000002');
set role authenticated;
select pg_temp.expect_g(not public.is_admin(), 'a blocked support administrator is refused');
select pg_temp.expect_g(public.admin_role() is null, 'and has no role for the storage policies');
select set_config('request.jwt.claim.sub', '18200000-0000-0000-0000-000000000002', false);
select pg_temp.expect_g(public.is_admin() and public.admin_role() = 'full', 'a full administrator is never locked out by a block');
reset role;
delete from public.admins where user_id in ('18200000-0000-0000-0000-000000000001', '18200000-0000-0000-0000-000000000002');
delete from public.drivers where id in ('18200000-0000-0000-0000-000000000001', '18200000-0000-0000-0000-000000000002');
delete from auth.users where id in ('18200000-0000-0000-0000-000000000001', '18200000-0000-0000-0000-000000000002');
select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);

-- 0183 (Gemini 279 #89): views count for a live announcement and one stopped or ended within a day, not older.
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('18300000-0000-0000-0000-000000000001', 'g89@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values ('18300000-0000-0000-0000-000000000001', 'G89', 'active');
insert into public.announcements (id, title, body, icon, buttons, audience, starts_at, ends_at, active, updated_at) overriding system value values
    (918301, 'live', 'b', 'campaign', '[]'::jsonb, 'all', now() - interval '2 days', null, true, now() - interval '2 days'),
    (918302, 'stopped now', 'b', 'campaign', '[]'::jsonb, 'all', now() - interval '2 days', null, false, now() - interval '1 hour'),
    (918303, 'stopped long ago', 'b', 'campaign', '[]'::jsonb, 'all', now() - interval '90 days', null, false, now() - interval '60 days'),
    (918304, 'ended long ago', 'b', 'campaign', '[]'::jsonb, 'all', now() - interval '90 days', now() - interval '30 days', true, now() - interval '90 days');
set role authenticated;
select set_config('request.jwt.claim.sub', '18300000-0000-0000-0000-000000000001', false);
select public.announcement_seen(918301, true), public.announcement_seen(918302, false),
       public.announcement_seen(918303, true), public.announcement_seen(918304, true);
reset role;
select pg_temp.expect_g((select array_agg(announcement_id order by announcement_id) from public.announcement_views
    where user_id = '18300000-0000-0000-0000-000000000001') = array[918301, 918302]::bigint[],
    'live and just-stopped count; long stopped or ended do not');
delete from public.announcement_views where user_id = '18300000-0000-0000-0000-000000000001';
delete from public.announcements where id between 918301 and 918304;
delete from public.drivers where id = '18300000-0000-0000-0000-000000000001';
delete from auth.users where id = '18300000-0000-0000-0000-000000000001';
select set_config('request.jwt.claim.sub', '', false);

-- 0184 (Gemini 279 #90): the phone sign-in's sender key is SHA-256, not MD5.
reset role;
select pg_temp.expect_g((select prosrc from pg_proc where oid = 'public.phone_access_decide(text,text,text,text,text,text,text)'::regprocedure) not like '%md5(%'
    and (select prosrc from pg_proc where oid = 'public.phone_access_decide(text,text,text,text,text,text,text)'::regprocedure) like '%sha256(%',
    'phone_access_decide keys the sender with sha256');

-- 0185 (Gemini 279 #103): the schema is checked against the spec (15 and 16 pass), and a profile's «word» or «bonus» asks for 16.
reset role;
select pg_temp.expect_g(not ('schema' = any (private.engine_policy_errors('{"schema":15,"switches":{"adaptive_tap_order":false}}'::jsonb))),
    'a schema-15 policy is not refused for its schema');
select pg_temp.expect_g('schema' = any (private.engine_policy_errors(jsonb_build_object('schema', (private.engine_policy_spec() ->> 'schema')::int + 1))),
    'a schema above the spec is refused');
select pg_temp.expect_g('schema_needs_16' = any (private.engine_policy_errors(
    '{"schema":15,"profiles":[{"id":"p","app":"jeeny","when":[{"word":"sar"}],"accept":{"find":[{"text":"x"}]}}]}'::jsonb)),
    'a selector «word» needs schema 16');
select pg_temp.expect_g(not ('schema_needs_16' = any (private.engine_policy_errors(
    '{"schema":16,"profiles":[{"id":"p","app":"jeeny","when":[{"word":"sar"}],"accept":{"find":[{"text":"x"}]},"bonus":{"find":[{"contains":"bonus"}],"take":"currency_number"}}]}'::jsonb))),
    'schema 16 takes «word» and «bonus»');
select pg_temp.expect_g(cardinality(private.profile_errors(
    '{"id":"p","app":"jeeny","when":[{"word":"sar"}],"accept":{"find":[{"text":"x"}]},"bonus":{"find":[{"contains":"bonus"}],"take":"currency_number"}}'::jsonb)) = 0,
    'a profile with «word» and «bonus» has no errors');

-- 0186 (Gemini 279 #130): a tap repair's agreements count toward its promotion.
reset role;
select pg_temp.expect_g((select prosrc from pg_proc where oid = 'private.autoheal_job()'::regprocedure) like '%pf:agree:tap:%',
    'autoheal_job counts pf:agree:tap as agreement');

-- 0187 (Gemini 279 #137): the wait tuning lengthens a wait cut too often and moves 40 ms a day at most.
reset role;
select pg_temp.expect_g((select prosrc from pg_proc where oid = 'private.timing_autotune()'::regprocedure) like '%least(cur + 30, r.max)%'
    and (select prosrc from pg_proc where oid = 'private.timing_autotune()'::regprocedure) like '%greatest(cur - 40%',
    'timing_autotune lengthens cut waits and bounds its step');

-- 0190 (Gemini 279 #170): an administrator with no driver row receives the server's alerts in the inbox, and sees no
-- driver broadcast.
reset role;
select set_config('request.jwt.claim.sub', '', false);
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('19000000-0000-0000-0000-0000000000a1', 'g190-admin@test.invalid', '{}', '{}');
insert into public.admins (user_id, role) values ('19000000-0000-0000-0000-0000000000a1', 'full');
select private.tell_admins(array['full'], 'Alert title', 'Alert body', 'warning');
insert into public.driver_notifications (driver_id, title, body) values (null, 'Broadcast', 'For drivers');
set role authenticated;
select set_config('request.jwt.claim.sub', '19000000-0000-0000-0000-0000000000a1', false);
select pg_temp.expect_g(public.my_notifications_unread() >= 1, 'the administrator without a driver row has the alert unread');
select pg_temp.expect_g(exists (select 1 from jsonb_array_elements(public.my_notifications(100)) e where e->>'title' = 'Alert title'),
    'the alert is in the administrator''s inbox');
select pg_temp.expect_g(not exists (select 1 from jsonb_array_elements(public.my_notifications(100)) e where e->>'title' = 'Broadcast'),
    'a driver broadcast is not');
select pg_temp.expect_g(public.mark_notifications_read(array(select (e->>'id')::uuid from jsonb_array_elements(public.my_notifications(100)) e)) >= 1,
    'the administrator marks it read');
select pg_temp.expect_g(public.my_notifications_unread() = 0, 'and nothing is left unread');
reset role;
select pg_temp.expect_g(not exists (select 1 from public.push_queue where driver_id = '19000000-0000-0000-0000-0000000000a1'),
    'no push is queued for an account with no driver row');
delete from public.driver_notifications where title in ('Alert title', 'Broadcast');
delete from public.admins where user_id = '19000000-0000-0000-0000-0000000000a1';
delete from auth.users where id = '19000000-0000-0000-0000-0000000000a1';

-- 0191 (Gemini 279 #167): a backslash in the drivers' search is the character itself.
reset role;
select set_config('request.jwt.claim.sub', '', false);
select pg_temp.expect_g((select private.admin_driver_picked(x, 'a\b', 'all')
    from (select gen_random_uuid() id, 'Za\bc'::text full_name, null::text phone, 'none'::text plan, 'never'::text live, 'active'::text status, null::timestamptz pro_until, null::timestamptz trial_until, now() created_at) x), 'a name with a backslash is found by it');
select pg_temp.expect_g(not (select private.admin_driver_picked(x, 'a\b', 'all')
    from (select gen_random_uuid() id, 'Zabc'::text full_name, null::text phone, 'none'::text plan, 'never'::text live, 'active'::text status, null::timestamptz pro_until, null::timestamptz trial_until, now() created_at) x), 'a backslash escapes nothing');

-- 0191 (#172): an announcement stopped with no end date goes 180 days after it was made.
insert into public.announcements (title, body, icon, audience, active, created_at)
overriding system value values ('Stopped long ago', 'x', 'campaign', 'all', false, now() - interval '200 days');
select private.purge_housekeeping();
select pg_temp.expect_g(not exists (select 1 from public.announcements where title = 'Stopped long ago'),
    'a stopped announcement with no end is purged after 180 days');

-- 0191 (#175): the audit line of a deleted note names its author.
select pg_temp.expect_g((select prosrc from pg_proc where oid = 'public.admin_delete_driver_note(bigint)'::regprocedure)
    like '%''author'', v_author%', 'a deleted note''s author is in the audit line');

-- 0192 (Gemini 279 #208): a published ride-app profile keeps the one it replaced, and the panel reads it back.
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('19200000-0000-0000-0000-0000000000a1', 'g192-admin@test.invalid', '{}', '{}');
insert into public.admins (user_id) values ('19200000-0000-0000-0000-0000000000a1');
set role authenticated;
select set_config('request.jwt.claim.sub', '19200000-0000-0000-0000-0000000000a1', false);
select public.admin_upsert_profile('{"id":"g192_app","version":1,"packages":["a"],"acceptLabels":["x"],"currencyTokens":[]}'::jsonb, true);
select pg_temp.expect_g(public.admin_profile_previous('g192_app') is null, 'a first profile has nothing before it');
select public.admin_upsert_profile('{"id":"g192_app","version":2,"packages":["b"],"acceptLabels":["x"],"currencyTokens":[]}'::jsonb, false);
select pg_temp.expect_g((public.admin_profile_previous('g192_app') ->> 'version')::int = 1
    and public.admin_profile_previous('g192_app') -> 'body' -> 'packages' ->> 0 = 'a'
    and (public.admin_profile_previous('g192_app') ->> 'enabled')::boolean, 'the replaced profile is kept with its switch');
reset role;
delete from private.ride_profile_history where profile = 'g192_app';
delete from public.ride_profiles where id = 'g192_app';
delete from public.admins where user_id = '19200000-0000-0000-0000-0000000000a1';
delete from auth.users where id = '19200000-0000-0000-0000-0000000000a1';

-- 0193 (Gemini 279 #202): each top referrer carries the account id the panel opens.
reset role;
select pg_temp.expect_g((select prosrc from pg_proc where oid = 'public.admin_referral_settings(boolean, integer, integer)'::regprocedure)
    like '%select d.id as id, d.full_name as name%', 'the top referrers name their account');
