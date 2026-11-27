-- 0114: the verified server review's fixes, each on the case that failed before it (E = engine, A = accounts).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect14(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

-- One telemetry row, received (and occurred) at p_at.
create or replace function pg_temp.ev14(p_driver text, p_build text, p_tag text, p_stage text, p_reason text, p_n integer,
                                        p_at timestamptz, p_detail text default null, p_target text default null) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
        reason_code, detail, event_count, config_version, ingested_by, received_at, target_app_version)
    values (gen_random_uuid(), p_at, 'b114b114b114b114', 'sabbaq', p_build, 33, 'jeeny', p_stage, p_reason, p_detail, p_n, p_tag,
            ('b1140000-0000-0000-0000-0000000000' || p_driver)::uuid, p_at, p_target)
$$;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
select ('b1140000-0000-0000-0000-0000000000' || n)::uuid, 'sr114-' || n || '@example.test', '{}'::jsonb, '{}'::jsonb
from unnest(array['01','02','03','04','05','06','07','08','09','10','11','12','13','14','15','16','17','a1','a2']) n
on conflict (id) do nothing;
insert into public.drivers (id, full_name, status, trial_until)
select ('b1140000-0000-0000-0000-0000000000' || n)::uuid, 'سائق ' || n, 'active', now() + interval '3 days'
from unnest(array['01','02','03','04','05','06','08','09','10','14','15','a2']) n
on conflict (id) do update set status = 'active', trial_until = excluded.trial_until;
update public.drivers set created_at = now() - interval '10 days', device_id = null where id::text like 'b1140000-%';
insert into public.admins (user_id) values ('b1140000-0000-0000-0000-0000000000a1'), ('b1140000-0000-0000-0000-0000000000a2')
on conflict do nothing;
update public.app_config set value = '1'::jsonb where key = 'min_version_code';
delete from public.engine_policies;

-- E3. One heavy driver who confirms everything cannot hide a regression three others all show.
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at) values (11401, '{"schema":1}', 'active', 100, now() - interval '5 days');
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at) values (11402, '{"schema":1}', 'rollout', 100, now() - interval '1 hour');
select pg_temp.ev14('01', '2.1', 'ep11402', 'OFFER_DETECTED', null, 200, now() - interval '30 minutes');
select pg_temp.ev14('01', '2.1', 'ep11402', 'CONFIRMATION_CONFIRMED', null, 100, now() - interval '30 minutes');
select pg_temp.ev14('01', '2.1', 'ep11402', 'CONFIRMATION_CONFIRMED', null, 100, now() - interval '29 minutes');
select pg_temp.ev14(d, '2.1', 'ep11402', s, null, n, now() - interval '30 minutes')
from unnest(array['02','03','04']) d cross join (values ('OFFER_DETECTED', 20), ('CONFIRMATION_CONFIRMED', 6), ('CONFIRMATION_TIMEOUT', 14)) v(s, n);
select pg_temp.ev14(d, '2.1', 'ep11401', s, null, n, now() - interval '30 minutes')
from unnest(array['05','06']) d cross join (values ('OFFER_DETECTED', 100), ('CONFIRMATION_CONFIRMED', 90), ('CONFIRMATION_TIMEOUT', 10)) v(s, n);
select pg_temp.expect14(private.engine_policy_guard() like 'guard:confirmed%', 'a heavy driver does not prevent the withdrawal');
select pg_temp.expect14((select status from public.engine_policies where version = 11402) = 'rolled_back', 'the candidate is withdrawn');

-- E4. A candidate on one build is not judged against another build's numbers (no min_app_code): no baseline.
delete from public.offer_telemetry_events where correlation_id = 'b114b114b114b114';
delete from public.engine_policies;
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at) values
    (11411, '{"schema":1,"lists":{"jeeny.accept":{"add":["خذ","وافق"]}}}', 'active', 100, now() - interval '5 days');
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at, drops_ack) values
    (11412, '{"schema":1}', 'rollout', 100, now() - interval '26 hours', true);
select pg_temp.ev14(d, '2.0.6-b', 'ep11412', s, null, n, now() - interval '20 hours')
from unnest(array['01','02']) d cross join (values ('OFFER_DETECTED', 40), ('CONFIRMATION_CONFIRMED', 17), ('CONFIRMATION_TIMEOUT', 3)) v(s, n);
select pg_temp.ev14(d, '2.0.6-a', 'ep11411', s, null, n, now() - interval '20 hours')
from unnest(array['05','06']) d cross join (values ('OFFER_DETECTED', 40), ('CONFIRMATION_CONFIRMED', 17), ('CONFIRMATION_TIMEOUT', 3)) v(s, n);
select pg_temp.expect14(private.engine_policy_guard() = 'no_baseline', 'no common build, no baseline');
select pg_temp.expect14((select status from public.engine_policies where version = 11412) = 'rollout', 'not promoted on another build''s numbers');
select pg_temp.expect14((select builds = 0 from private.engine_policy_pair('ep11412', now() - interval '26 hours', now(), null,
    'ep11412', true, now() - interval '26 hours', now())), 'the pair names no common build');
delete from public.offer_telemetry_events where correlation_id = 'b114b114b114b114';
delete from public.engine_policies;

-- E5. Frames of another app are no reading misses for the self-repair.
update private.autoheal_settings set enabled = true, writer = 'claude_code' where id = 1;
insert into private.autoheal_log (provider, version, stage, detail)
select distinct provider, target_app_version, 'waiting', 'sr114' from public.offer_telemetry_events
where received_at > now() - interval '6 hours' and target_app_version is not null and target_app_version <> '24.9.9';
select pg_temp.ev14('01', '2.1', 'ep0', 'OFFER_NOT_PARSED', 'other_app', 20, now(), null, '24.9.9');
select pg_temp.ev14('02', '2.1', 'ep0', 'OFFER_NOT_PARSED', 'other_app', 20, now(), null, '24.9.9');
select pg_temp.ev14('01', '2.1', 'ep0', 'OFFER_DETECTED', 'new_offer', 3, now(), null, '24.9.9');
select pg_temp.ev14('02', '2.1', 'ep0', 'OFFER_DETECTED', 'new_offer', 2, now(), null, '24.9.9');
select pg_temp.expect14(private.autoheal_job() is distinct from 'waiting:jeeny:24.9.9', 'other_app frames ask for no repair');
select pg_temp.expect14(not exists (select 1 from private.autoheal_log where version = '24.9.9'), 'nothing logged for that version');
delete from private.autoheal_log where detail = 'sr114' or version = '24.9.9';
delete from public.offer_telemetry_events where correlation_id = 'b114b114b114b114';

-- E6. 0104's backfill: one statement of 50 live profile reads reclassifies the miss, from a statement trigger.
select pg_temp.ev14('01', '2.0.4-20261114.2044', 'ep11421', 'OFFER_NOT_PARSED', 'no_minutes', 1, now(), 'p=1,m=0,a=1,as=1,t=0');
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    reason_code, event_count, config_version, ingested_by, received_at)
select gen_random_uuid(), now(), 'b114b114b114b114', 'sabbaq', '2.0.4-20261114.2044', 33, 'jeeny', 'ACCEPT_LEARNED', 'pf:live:jeeny_24_1_no_minutes',
       1, 'ep11421', 'b1140000-0000-0000-0000-000000000001', now()
from generate_series(1, 50);
select pg_temp.expect14((select stage = 'FRAME_INCOMPLETE' and reason_code = 'no_minutes.profile_read' from public.offer_telemetry_events
    where correlation_id = 'b114b114b114b114' and config_version = 'ep11421' and stage <> 'ACCEPT_LEARNED'), 'the miss is reclassified');
select pg_temp.expect14((select tgtype & 1 = 0 from pg_trigger where tgname = 'offer_telemetry_profile_read_backfill'
    and tgrelid = 'public.offer_telemetry_events'::regclass), 'once per statement, not per row');
delete from public.offer_telemetry_events where correlation_id = 'b114b114b114b114';

-- E7. A driver whose trial ended an hour ago still counts for the rows received while it ran.
insert into public.drivers (id, full_name, status, trial_until) values ('b1140000-0000-0000-0000-000000000007', 'انتهت تجربته', 'active', now() - interval '1 hour')
on conflict (id) do update set trial_until = excluded.trial_until, status = 'active';
select pg_temp.ev14('07', '2.1', 'ep0', 'OFFER_DETECTED', null, 10, now() - interval '3 hours');
select pg_temp.expect14(exists (select 1 from private.engine_policy_rows_from(now() - interval '6 hours', now(), 0)
    where driver = 'b1140000-0000-0000-0000-000000000007'), 'access at the time the row arrived');
delete from public.offer_telemetry_events where correlation_id = 'b114b114b114b114';

-- E8. A phone two days behind is in the overview's funnel and devices of the day it reported.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    reason_code, event_count, ingested_by, received_at)
values (gen_random_uuid(), now() - interval '2 days', 'b114b114b114b114', 'sabbaq', '2.1', 33, 'jeeny', 'OFFER_DETECTED', 'sr114_clock',
        900000, 'b1140000-0000-0000-0000-000000000001', now());
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-0000000000a1', false);
create temp table ov14 as select public.admin_offer_telemetry_overview(now() - interval '1 day') r;
reset role;
select pg_temp.expect14(exists (select 1 from ov14, jsonb_array_elements(r -> 'funnel') f where f ->> 'reason_code' = 'sr114_clock'), 'in the funnel');
select pg_temp.expect14(exists (select 1 from ov14, jsonb_array_elements(r -> 'devices') d where d ->> 'correlation_id' = 'b114b114b114b114'), 'in the devices');
delete from public.offer_telemetry_events where correlation_id = 'b114b114b114b114';

-- E9. One phone posting 400 confirmations in an hour keeps 300.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    event_count, ingested_by, received_at)
select gen_random_uuid(), now(), 'b114b114b114b114', 'sabbaq', '2.1', 33, 'jeeny', 'CONFIRMATION_CONFIRMED', 100,
       'b1140000-0000-0000-0000-000000000008', now()
from generate_series(1, 4);
select pg_temp.expect14((select sum(event_count) from public.offer_telemetry_events where ingested_by = 'b1140000-0000-0000-0000-000000000008'
    and stage = 'CONFIRMATION_CONFIRMED') = 300, 'the hourly bound holds within one upload');
delete from public.offer_telemetry_events where correlation_id = 'b114b114b114b114';

-- E11. At the monthly cap's edge the check takes the cap's lock.
create table if not exists private.geocode_stub_calls (n serial, text text, bounds text);
create or replace function private.geocode_fetch(p_text text, p_bounds text, p_key text, p_country text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    insert into private.geocode_stub_calls (text, bounds) values (p_text, p_bounds);
    if p_text = 'down' then return null; end if;
    if p_text = 'nowhere' then return jsonb_build_object('points', '[]'::jsonb); end if;
    return jsonb_build_object('points', jsonb_build_array(jsonb_build_object('lat', 24.7, 'lng', 46.6)));
end;
$$;
update private.geocode_settings set enabled = true, google_api_key = 'k', driver_daily_cap = 100000,
    monthly_cap = (select coalesce(sum(calls), 0) from private.geocode_usage where day >= date_trunc('month', current_date)::date) + 1 where id;
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.geocode_resolve('sr114 street', 'sr114 street', 24.71, 46.67);
    if not exists (select 1 from pg_locks where locktype = 'advisory' and pid = pg_backend_pid()) then
        raise exception 'EXPECTATION FAILED: the monthly cap is checked under its lock';
    end if;
end $$;
reset role;
update private.geocode_settings set enabled = false, google_api_key = null, monthly_cap = 9000, driver_daily_cap = 200 where id;
delete from public.geocode_cache where key like 'sr114 street%';

-- E12. A deleted account's screen samples go with it.
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
values ('b1140000-0000-0000-0000-000000000009', 'jeeny', '2.1', 'no_minutes', 'b114b114b114b114', '[{"c":"t","t":"قبول"}]');
select private.erase_account('b1140000-0000-0000-0000-000000000009');
select pg_temp.expect14(not exists (select 1 from public.screen_samples where signature = 'b114b114b114b114'), 'no sample outlives its account');

-- E19. The functions' address is configuration; without it nothing is called.
select pg_temp.expect14(private.functions_url() = 'https://rxioktlmecdpuyokyatl.supabase.co/functions/v1', 'seeded for production');
select pg_temp.expect14(pg_get_functiondef('private.push_kick()'::regprocedure) not like '%rxioktlmecdpuyokyatl%'
    and pg_get_functiondef('private.autoheal_kick(text, text)'::regprocedure) not like '%rxioktlmecdpuyokyatl%', 'no project in the code');
create temp table fu14 as select value from public.app_config where key = 'functions_url';
delete from public.app_config where key = 'functions_url';
select pg_temp.expect14(private.functions_url() is null, 'a database without the key calls nothing');
insert into public.app_config (key, value) select 'functions_url', value from fu14;

-- A1, A7. The bulk renewal is no payment and wakes push-send once.
create table private.sr114_kicks (at timestamptz default now());
create temp table pk14 as select pg_get_functiondef('private.push_kick()'::regprocedure) d;
create or replace function private.push_kick() returns void language sql security definer set search_path = pg_catalog, public as $$
    insert into private.sr114_kicks default values
$$;
update public.drivers set trial_until = now() - interval '1 day', pro_until = null, has_ever_paid = false
where id in ('b1140000-0000-0000-0000-000000000011', 'b1140000-0000-0000-0000-000000000012', 'b1140000-0000-0000-0000-000000000013');
insert into public.drivers (id, full_name, status, trial_until, has_ever_paid)
select ('b1140000-0000-0000-0000-0000000000' || n)::uuid, 'منتهٍ ' || n, 'active', now() - interval '1 day', false
from unnest(array['11','12','13']) n on conflict (id) do nothing;
update public.drivers set referred_by = 'b1140000-0000-0000-0000-000000000010' where id = 'b1140000-0000-0000-0000-000000000011';
insert into public.referral_claims (referred_id, referrer_id) values ('b1140000-0000-0000-0000-000000000011', 'b1140000-0000-0000-0000-000000000010')
on conflict do nothing;
delete from private.sr114_kicks;
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-0000000000a1', false);
create temp table rn14 as select public.admin_renew_expired(3, true) r;
reset role;
select pg_temp.expect14((select (r ->> 'count')::int >= 3 from rn14), 'the expired accounts are renewed');
select pg_temp.expect14((select pro_until > now() + interval '2 days' and not has_ever_paid from public.drivers
    where id = 'b1140000-0000-0000-0000-000000000011'), 'renewed, and no payment recorded');
select pg_temp.expect14((select status from public.referral_claims where referred_id = 'b1140000-0000-0000-0000-000000000011') = 'awaiting_first_payment',
    'no referral reward for a courtesy renewal');
select pg_temp.expect14((select count(*) from private.sr114_kicks) = 1, 'one wake-up for the whole renewal');
do $$ begin execute (select d from pk14); end $$;
drop table private.sr114_kicks;

-- A7. Two claims never take one row.
insert into public.push_queue (driver_id, reason) values (null, 'sr_test'), (null, 'sr_test'), (null, 'sr_test');
create temp table pc1 as select id from public.push_claim(2);
create temp table pc2 as select id from public.push_claim(50);
select pg_temp.expect14((select count(*) from pc1) = 2 and not exists (select 1 from pc1 join pc2 using (id)), 'claims are disjoint');
delete from public.push_queue where reason = 'sr_test';

-- A2. Two accounts cannot both type one number (one normalised check under the number's lock), and a sign-up, which
-- proves no possession, never takes a typed-in number from its account.
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-000000000014', false);
select set_config('request.jwt.claims', '{"sub":"b1140000-0000-0000-0000-000000000014","role":"authenticated"}', false);
create temp table sp14 as select public.set_my_phone('0551140002') r;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-000000000015', false);
select set_config('request.jwt.claims', '{"sub":"b1140000-0000-0000-0000-000000000015","role":"authenticated"}', false);
create temp table sp15 as select public.set_my_phone('0551140002') r;
reset role;
select pg_temp.expect14((select (r ->> 'ok')::boolean from sp14), 'the first account adds it');
select pg_temp.expect14((select r ->> 'error' from sp15) = 'taken', 'a second account cannot add it too');
select pg_temp.expect14((select phone_self_added from public.drivers where id = 'b1140000-0000-0000-0000-000000000014'), 'marked as typed in');
select pg_temp.expect14(public.phone_access_decide('0551140002', null, null, 'pass11402', null, 'register', 'sr114-a') ->> 'decision' = 'taken',
    'a sign-up cannot claim a typed-in number');
select public.phone_access_bind('0551140002', 'b1140000-0000-0000-0000-000000000016', 'dev1140000016', null, 'pass11402', 'مدّعٍ');
select pg_temp.expect14((select phone = '+966551140002' from public.drivers where id = 'b1140000-0000-0000-0000-000000000014'),
    'a sign-up never clears another account''s typed-in number');
delete from private.phone_accounts where user_id = 'b1140000-0000-0000-0000-000000000016';
delete from private.phone_access_attempts;

-- A3. One exit address: successful sign-ins are never limited, thirty failures are.
select public.phone_access_bind('0551140003', 'b1140000-0000-0000-0000-000000000017', 'dev1140000017', null, 'pass11403', 'سائق');
delete from private.phone_access_attempts;
create temp table pa14 (decision text);
do $$ begin
    for i in 1..40 loop
        insert into pa14 select public.phone_access_decide('0551140003', null, null, null, null, 'check', 'sr114-b') ->> 'decision';
        insert into pa14 select public.phone_access_decide('0551140003', null, null, 'pass11403', null, 'login', 'sr114-b') ->> 'decision';
    end loop;
end $$;
select pg_temp.expect14(not exists (select 1 from pa14 where decision = 'limited') and (select count(*) from pa14 where decision = 'login') = 40,
    'forty sign-ins from one address pass');
do $$ begin
    for i in 1..30 loop
        perform public.phone_access_decide('05511450' || lpad(i::text, 2, '0'), null, null, 'pass11403', null, 'login', 'sr114-b');
    end loop;
end $$;
select pg_temp.expect14(public.phone_access_decide('0551145099', null, null, 'pass11403', null, 'login', 'sr114-b') ->> 'decision' = 'limited',
    'thirty failures limit the address');
delete from private.phone_access_attempts;

-- A4. Uploads need a driver row and a daily count below the bound.
select pg_temp.expect14(not private.storage_upload_allowed(gen_random_uuid(), 'support', 0), 'no driver row, no upload');
select pg_temp.expect14(private.storage_upload_allowed('b1140000-0000-0000-0000-000000000001', 'receipts', 0), 'a driver''s first receipt');
select pg_temp.expect14(not private.storage_upload_allowed('b1140000-0000-0000-0000-000000000001', 'receipts', 10), 'the eleventh receipt of the day');
select pg_temp.expect14(private.storage_upload_allowed('b1140000-0000-0000-0000-000000000001', 'support', 59)
    and not private.storage_upload_allowed('b1140000-0000-0000-0000-000000000001', 'support', 60), 'support files, sixty a day');
select pg_temp.expect14(not private.storage_upload_allowed('b1140000-0000-0000-0000-000000000001', 'media', 0), 'only the two buckets');

-- A4, A5 against a storage table, rolled back.
begin;
create schema if not exists storage;
create table if not exists storage.objects (id uuid default gen_random_uuid(), bucket_id text, name text, created_at timestamptz default now());
create or replace function storage.foldername(name text) returns text[] language sql immutable as $$
    select (string_to_array(name, '/'))[1:array_length(string_to_array(name, '/'), 1) - 1]
$$;
insert into storage.objects (bucket_id, name, created_at)
select 'receipts', 'b1140000-0000-0000-0000-000000000001/' || gen_random_uuid() || '.jpg', now() from generate_series(1, 10);
insert into storage.objects (bucket_id, name, created_at)
values ('receipts', 'b1140000-0000-0000-0000-000000000002/b1140000-0000-0000-0000-00000000aaaa.jpg', now() - interval '2 days');
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-000000000001', false);
create temp table so14 as select public.storage_upload_ok('receipts') full_day, public.storage_upload_ok('support') support;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-0000000000a1', false);
create temp table ro14 as select public.admin_receipt_orphans(500) r;
reset role;
select pg_temp.expect14((select not full_day and support from so14), 'ten receipts today stop the eleventh');
select pg_temp.expect14((select r ? 'b1140000-0000-0000-0000-000000000002/b1140000-0000-0000-0000-00000000aaaa.jpg'
    and not r ? (select name from storage.objects where created_at > now() - interval '1 hour' limit 1) from ro14), 'an old unnamed receipt is an orphan, a fresh one is not');
rollback;

-- A6. An administrator is never banned from «إيقاف الحساب», oneself included; a driver still is.
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-0000000000a1', false);
do $$ begin
    perform public.admin_set_status('b1140000-0000-0000-0000-0000000000a1', 'banned', 'test reason', gen_random_uuid());
    raise exception 'EXPECTATION FAILED: banned oneself';
exception when others then if sqlerrm <> 'admin_account' then raise; end if;
end $$;
do $$ begin
    perform public.admin_set_status('b1140000-0000-0000-0000-0000000000a2', 'banned', 'test reason', gen_random_uuid());
    raise exception 'EXPECTATION FAILED: banned another administrator';
exception when others then if sqlerrm <> 'admin_account' then raise; end if;
end $$;
select public.admin_set_status('b1140000-0000-0000-0000-000000000012', 'banned', 'test reason', gen_random_uuid());
reset role;
select pg_temp.expect14((select status from public.drivers where id = 'b1140000-0000-0000-0000-000000000012') = 'banned', 'a driver is still banned');
select pg_temp.expect14((select status from public.drivers where id = 'b1140000-0000-0000-0000-0000000000a2') = 'active', 'the administrator is not');

-- A8. A phone-password account is found by its number; two accounts with it are ambiguous.
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data, last_sign_in_at) values
    ('b1140000-0000-0000-0000-000000000018', 'phone-966551140008@users.sabbaq.invalid', '{"provider":"email"}'::jsonb, '{}'::jsonb, now())
on conflict (id) do nothing;
select public.phone_access_bind('0551140008', 'b1140000-0000-0000-0000-000000000018', 'dev1140000018', null, 'pass11408', 'مدير جديد');
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-0000000000a1', false);
create temp table aa14 as select public.admin_add_admin('0551140008') r;
reset role;
select pg_temp.expect14((select (r ->> 'ok')::boolean and r ->> 'user_id' = 'b1140000-0000-0000-0000-000000000018' and r ->> 'phone' = '+966551140008' from aa14),
    'found by its number');
delete from public.admins where user_id = 'b1140000-0000-0000-0000-000000000018';
insert into auth.users (id, email, phone, raw_app_meta_data, raw_user_meta_data, last_sign_in_at) values
    ('b1140000-0000-0000-0000-000000000019', 'sr114-19@example.test', '966551140008', '{}'::jsonb, '{}'::jsonb, now())
on conflict (id) do nothing;
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-0000000000a1', false);
create temp table ab14 as select public.admin_add_admin('0551140008') r;
reset role;
select pg_temp.expect14((select r ->> 'error' from ab14) = 'ambiguous', 'two accounts with the number add nobody');

-- C2. license_status counts the driver's confirmed accepts, late confirmations in, notification path out.
select pg_temp.ev14('01', '2.1', 'ep0', 'CONFIRMATION_CONFIRMED', 'ok', 3, now());
select pg_temp.ev14('01', '2.1', 'ep0', 'CONFIRMATION_CONFIRMED', 'late_trip_confirmed', 2, now());
select pg_temp.ev14('01', '2.1', 'ep0', 'CONFIRMATION_CONFIRMED', 'notif_confirmed', 4, now());
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-000000000001', false);
select set_config('request.jwt.claims', '{"sub":"b1140000-0000-0000-0000-000000000001","role":"authenticated"}', false);
create temp table ls14 as select public.license_status('sr114-device-000000001', 1) r;
reset role;
select pg_temp.expect14((select (r ->> 'confirmed_accepts')::bigint = 5 from ls14), 'confirmed accepts in the licence answer');
delete from public.offer_telemetry_events where correlation_id = 'b114b114b114b114';

-- C3. A long card is kept whole: 601 nodes with «capped»; 602 are refused.
set role authenticated;
select set_config('request.jwt.claim.sub', 'b1140000-0000-0000-0000-000000000002', false);
select set_config('request.jwt.claims', '{"sub":"b1140000-0000-0000-0000-000000000002","role":"authenticated"}', false);
create temp table ss14 as select public.ingest_screen_sample(jsonb_build_object('provider', 'jeeny', 'app_version', '2.1',
    'reason', 'no_minutes', 'signature', 'b114b114b1140601', 'capped', true,
    'nodes', (select jsonb_agg(jsonb_build_object('c', 'TextView', 't', 'x' || g)) from generate_series(1, 601) g))) r;
do $$ begin
    perform public.ingest_screen_sample(jsonb_build_object('provider', 'jeeny', 'app_version', '2.1',
        'reason', 'no_minutes', 'signature', 'b114b114b1140602',
        'nodes', (select jsonb_agg(jsonb_build_object('c', 'TextView', 't', 'x' || g)) from generate_series(1, 602) g)));
    raise exception 'EXPECTATION FAILED: 602 nodes stored';
exception when sqlstate '22023' then null;
end $$;
reset role;
select pg_temp.expect14((select (r ->> 'stored')::boolean from ss14), '601 nodes are stored');
select pg_temp.expect14((select capped and jsonb_array_length(nodes) = 601 from public.screen_samples where signature = 'b114b114b1140601'),
    'whole, and marked capped');
delete from public.screen_samples where signature like 'b114b114b114%';

-- Clean up.
delete from public.admins where user_id::text like 'b1140000-%';
delete from public.referral_claims where referred_id::text like 'b1140000-%';
delete from public.drivers where id::text like 'b1140000-%';
delete from auth.users where id::text like 'b1140000-%';

-- A5b: the receipt of a pending or approved request is in use; a rejected one's, or a loose photo, is not.
reset role;
do $$
declare v_driver uuid := (select d.id from public.drivers d where not exists (select 1 from public.payment_requests r where r.driver_id = d.id and r.status = 'pending') limit 1);
begin
    if v_driver is null then raise notice 'A5b skipped: no driver row'; return; end if;
    insert into public.payment_requests (driver_id, country, months, amount_minor, currency, discount_pct, transfer_reference, receipt_path, status)
    values (v_driver, 'SA', 1, 1000, 'SAR', 0, 'A5B-PENDING', v_driver::text || '/00000000-0000-0000-0000-00000000a5b1.jpg', 'pending'),
           (v_driver, 'SA', 1, 1000, 'SAR', 0, 'A5B-REJECTED', v_driver::text || '/00000000-0000-0000-0000-00000000a5b2.jpg', 'rejected');
    -- The driver asks about their own receipt (0125 A7-08: another account learns nothing).
    perform set_config('request.jwt.claim.sub', v_driver::text, true);
    if not public.receipt_in_use(v_driver::text || '/00000000-0000-0000-0000-00000000a5b1.jpg') then
        raise exception 'EXPECTATION FAILED: a pending request''s receipt is in use'; end if;
    if public.receipt_in_use(v_driver::text || '/00000000-0000-0000-0000-00000000a5b2.jpg') then
        raise exception 'EXPECTATION FAILED: a rejected request''s receipt is free'; end if;
    if public.receipt_in_use(v_driver::text || '/00000000-0000-0000-0000-00000000a5b3.jpg') then
        raise exception 'EXPECTATION FAILED: a loose photo is free'; end if;
    perform set_config('request.jwt.claim.sub', '00000000-0000-0000-0000-0000000a7080', true);
    if public.receipt_in_use(v_driver::text || '/00000000-0000-0000-0000-00000000a5b1.jpg') then
        raise exception 'EXPECTATION FAILED: another account learns nothing of the receipt'; end if;
    perform set_config('request.jwt.claim.sub', '', true);
    delete from public.payment_requests where transfer_reference in ('A5B-PENDING', 'A5B-REJECTED');
end $$;
