-- The engine heals itself (0058): a broken ride-app version is found, a profile is checked and published in shadow,
-- becomes live when it agrees, and is approved when its taps confirm; a bad profile is refused; one driver alone, or a
-- driver without a trial or subscription, can never move it.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ah(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

-- One telemetry row for [driver] under [tag].
create or replace function pg_temp.ev(p_driver text, p_stage text, p_reason text, p_n integer, p_tag text) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), now(), 'a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5', 'sabbaq', '2.0.6-x', 34, 'jeeny', p_stage, p_reason, null, p_n, p_driver::uuid, now() + interval '1 second', '24.1.0', p_tag)
$$;

reset role;
-- The self-repair runs with no signed-in user (the writer and the skill use the service key): no account left set by an
-- earlier file in the same run (0136 refuses an autoheal note from a signed-in caller).
select set_config('request.jwt.claim.sub', '', false);
delete from public.engine_policies;
delete from private.autoheal_log;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('58000000-0000-0000-0000-000000000001', 'ah-driver1@example.test', '{}'::jsonb, '{}'::jsonb),
    ('58000000-0000-0000-0000-000000000002', 'ah-driver2@example.test', '{}'::jsonb, '{}'::jsonb),
    ('58000000-0000-0000-0000-000000000003', 'ah-expired@example.test', '{}'::jsonb, '{}'::jsonb),
    ('58000000-0000-0000-0000-000000000004', 'ah-twin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('58000000-0000-0000-0000-000000000005', 'ah-new@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, trial_until) values
    ('58000000-0000-0000-0000-000000000001', 'سائق 1', 'active', now() + interval '3 days'),
    ('58000000-0000-0000-0000-000000000002', 'سائق 2', 'active', now() + interval '3 days'),
    ('58000000-0000-0000-0000-000000000003', 'منتهٍ', 'active', now() - interval '1 day'),
    ('58000000-0000-0000-0000-000000000004', 'حساب ثانٍ على جهاز 1', 'active', now() + interval '3 days'),
    ('58000000-0000-0000-0000-000000000005', 'حساب جديد', 'active', now() + interval '3 days') on conflict (id) do nothing;
-- Accounts at least two days old, each on its own phone; account 4 shares phone 1, account 5 is a day old.
update public.drivers set created_at = now() - interval '10 days', device_id = 'ah-device-' || right(id::text, 1) where id::text like '58000000-%';
update public.drivers set device_id = 'ah-device-1' where id = '58000000-0000-0000-0000-000000000004';
update public.drivers set created_at = now() - interval '1 day' where id = '58000000-0000-0000-0000-000000000005';

-- 0168: two of six taps confirmed on two phones is chance, not a broken screen (the 2026-12-01 false request).
select pg_temp.ev('58000000-0000-0000-0000-000000000001', 'CLICK_RESULT', 'semantic', 4, 'ep0');
select pg_temp.ev('58000000-0000-0000-0000-000000000001', 'CONFIRMATION_CONFIRMED', 'post_click_confirmed', 2, 'ep0');
select pg_temp.ev('58000000-0000-0000-0000-000000000002', 'CLICK_RESULT', 'semantic', 2, 'ep0');
select pg_temp.expect_ah(private.autoheal_job() = 'healthy', 'two of six confirmed asks for no repair');
delete from public.offer_telemetry_events where ingested_by::text like '58000000-%';

-- A driver without access breaking things is no signal.
select pg_temp.ev('58000000-0000-0000-0000-000000000003', 'CLICK_RESULT', 'gesture', 50, 'ep0');
select pg_temp.expect_ah(private.autoheal_job() = 'healthy', 'an expired driver''s telemetry is ignored');

-- Jeeny 24.1.0 breaks accepting: one phone (two accounts on it) and a day-old account are not enough.
select pg_temp.ev('58000000-0000-0000-0000-000000000001', 'CLICK_RESULT', 'gesture', 9, 'ep0');
select pg_temp.ev('58000000-0000-0000-0000-000000000004', 'CLICK_RESULT', 'gesture', 9, 'ep0');
select pg_temp.ev('58000000-0000-0000-0000-000000000005', 'CLICK_RESULT', 'gesture', 9, 'ep0');
select pg_temp.expect_ah(private.autoheal_job() = 'healthy', 'two accounts on one phone and a new account are one source');
-- A second phone sees it too.
select pg_temp.ev('58000000-0000-0000-0000-000000000002', 'CLICK_RESULT', 'gesture', 3, 'ep0');
select pg_temp.expect_ah(private.autoheal_job() = 'waiting:jeeny:24.1.0', 'by default the request waits for Claude Code');
select pg_temp.expect_ah((select stage from private.autoheal_log order by id desc limit 1) = 'waiting', 'logged as waiting');
-- With a model key, the edge writer is asked instead (once the waiting request is a day old).
update private.autoheal_log set at = now() - interval '25 hours';
update private.autoheal_settings set writer = 'edge';
select pg_temp.expect_ah(private.autoheal_job() = 'requested:jeeny:24.1.0', 'the edge writer is asked when chosen');
update private.autoheal_settings set writer = 'claude_code';
delete from private.autoheal_log;
insert into private.autoheal_log (provider, version, stage) values ('jeeny', '24.1.0', 'requested');
select pg_temp.expect_ah(private.autoheal_job() = 'healthy', 'the same version is asked once a day');

-- Only the database's secret opens the door.
do $$ begin
    perform public.autoheal_submit('wrong', 'jeeny', '24.1.0', '{}'::jsonb);
    raise exception 'EXPECTATION FAILED: a wrong secret was let in';
exception when insufficient_privilege then null;
end $$;
create temp table ah_secret as select secret from private.autoheal_secret;

-- Samples from one driver are not enough for the model; from two they are, at most 3 each.
insert into public.screen_samples (ingested_by, provider, target_app_version, app_version, reason, signature, nodes, day)
select '58000000-0000-0000-0000-000000000001'::uuid, 'jeeny', '24.1.0', '2.0.6-x', 'miss_no_accept', lpad(to_hex(g), 16, 'a'), '[{"c":"FrameLayout","b":[0,0,1080,2400],"d":0}]'::jsonb, current_date from generate_series(1, 5) g;
select pg_temp.expect_ah(public.autoheal_samples((select secret from ah_secret), 'jeeny', '24.1.0') = '[]'::jsonb, 'one driver''s samples are not used');
insert into public.screen_samples (ingested_by, provider, target_app_version, app_version, reason, signature, nodes, day)
values ('58000000-0000-0000-0000-000000000002', 'jeeny', '24.1.0', '2.0.6-x', 'miss_no_accept', 'bbbbbbbbbbbbbbbb', '[{"c":"FrameLayout","b":[0,0,1080,2400],"d":0}]'::jsonb, current_date);
select pg_temp.expect_ah(jsonb_array_length(public.autoheal_samples((select secret from ah_secret), 'jeeny', '24.1.0')) = 4, 'two drivers: at most 3 each');

-- A profile that fails the phones' rules is refused and never published.
select pg_temp.expect_ah((public.autoheal_submit((select secret from ah_secret), 'jeeny', '24.1.0',
    '{"when":[{"regex":".*"}],"accept":{"find":[{"starts":"قبول العرض"}]}}'::jsonb) ->> 'error') = 'invalid', 'a bad profile is refused');
select pg_temp.expect_ah(not exists (select 1 from public.engine_policies), 'nothing was published');

-- A good one is published in shadow, whatever mode or id the model wrote.
create temp table ah_res as select public.autoheal_submit((select secret from ah_secret), 'jeeny', '24.1.0',
    '{"id":"evil","mode":"live","when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}],"climb":3,"max_share":0.25,"point":"label"}}'::jsonb, 'claude-opus-5-5') r;
select pg_temp.expect_ah((select (r ->> 'ok')::boolean from ah_res), 'a good profile is accepted');
select pg_temp.expect_ah((select body -> 'profiles' -> 0 ->> 'mode' from public.engine_policies where status = 'rollout') = 'shadow', 'published in shadow only');
select pg_temp.expect_ah((select body -> 'profiles' -> 0 ->> 'id' from public.engine_policies where status = 'rollout') = 'ah_jeeny_24_1_0', 'the engine names the profile');
create temp table ah_tag as select 'ep' || version tag from public.engine_policies where status = 'rollout';

-- One phone sending 500 «agree» reports from two accounts cannot make it live.
select pg_temp.ev('58000000-0000-0000-0000-000000000001', 'ACCEPT_LEARNED', 'pf:agree:ah_jeeny_24_1_0', 500, (select tag from ah_tag));
select pg_temp.ev('58000000-0000-0000-0000-000000000004', 'ACCEPT_LEARNED', 'pf:agree:ah_jeeny_24_1_0', 500, (select tag from ah_tag));
select pg_temp.expect_ah(private.autoheal_job() = 'shadow_waiting', 'one phone alone cannot promote a profile');
-- A second paying driver agrees too (each driver counts at most 15): 30 reads, all agree.
select pg_temp.ev('58000000-0000-0000-0000-000000000002', 'ACCEPT_LEARNED', 'pf:agree:ah_jeeny_24_1_0', 15, (select tag from ah_tag));
select pg_temp.expect_ah(private.autoheal_job() = 'to_live', 'two independent drivers agreeing make it live');
select pg_temp.expect_ah((select body -> 'profiles' -> 0 ->> 'mode' from public.engine_policies where status = 'rollout') = 'live', 'the candidate is now live');
truncate ah_tag; insert into ah_tag select 'ep' || version from public.engine_policies where status = 'rollout';

-- Confirmed taps from one driver are not enough; from two they approve it.
select pg_temp.ev('58000000-0000-0000-0000-000000000001', 'CLICK_RESULT', 'semantic', 12, (select tag from ah_tag));
select pg_temp.ev('58000000-0000-0000-0000-000000000001', 'CONFIRMATION_CONFIRMED', 'post_click_confirmed', 12, (select tag from ah_tag));
select pg_temp.expect_ah(private.autoheal_job() = 'live_waiting', 'one driver''s confirmations do not approve');
select pg_temp.ev('58000000-0000-0000-0000-000000000002', 'CLICK_RESULT', 'semantic', 5, (select tag from ah_tag));
select pg_temp.ev('58000000-0000-0000-0000-000000000002', 'CONFIRMATION_CONFIRMED', 'post_click_confirmed', 5, (select tag from ah_tag));
select pg_temp.expect_ah(private.autoheal_job() = 'approved', 'confirming taps from two drivers approve it');
select pg_temp.expect_ah((select body -> 'profiles' -> 0 ->> 'mode' from public.engine_policies where status = 'active') = 'live', 'the approved policy carries the live profile');
select pg_temp.expect_ah((select array_agg(stage order by id) from private.autoheal_log) = array['requested', 'invalid', 'shadow', 'live', 'approved'], 'every step is logged');

-- The owner's switch stops it all.
update private.autoheal_settings set enabled = false;
select pg_temp.expect_ah(private.autoheal_job() = 'off', 'the switch turns it off');
update private.autoheal_settings set enabled = true;

delete from public.screen_samples where ingested_by::text like '58000000-%';
delete from public.offer_telemetry_events where ingested_by::text like '58000000-%';
delete from public.engine_policies;
delete from private.autoheal_log;
delete from public.drivers where id::text like '58000000-%';
delete from auth.users where id::text like '58000000-%';
