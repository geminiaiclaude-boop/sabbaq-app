-- 0101: the self-repair watches the offer notification path, apart from the window engine's watch.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_na(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

create or replace function pg_temp.nev(p_driver text, p_version text, p_stage text, p_reason text, p_n integer) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), now(), 'c7c7c7c7c7c7c7c7c7c7c7c7c7c7c7c7', 'sabbaq', '2.0.6-20261119.1200', 34, 'jeeny', p_stage, p_reason, null, p_n, p_driver::uuid, now() + interval '1 second', p_version, 'ep0')
$$;

reset role;
delete from private.autoheal_log;
update public.app_config set value = '1'::jsonb where key = 'min_version_code';
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('5c000000-0000-0000-0000-000000000001', 'na-driver1@example.test', '{}'::jsonb, '{}'::jsonb),
    ('5c000000-0000-0000-0000-000000000002', 'na-driver2@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('5c000000-0000-0000-0000-000000000001', 'سائق ج', 'active', now() + interval '3 days'),
    ('5c000000-0000-0000-0000-000000000002', 'سائق د', 'active', now() + interval '3 days') on conflict (id) do nothing;
update public.drivers set created_at = now() - interval '10 days', device_id = 'na-device-' || right(id::text, 1) where id::text like '5c000000-%';

-- One phone whose notifications are not read is no signal (two independent drivers are needed).
select pg_temp.nev('5c000000-0000-0000-0000-000000000001', '24.8.0', 'ACCEPT_LEARNED', 'notif_miss:no_data', 9);
select pg_temp.nev('5c000000-0000-0000-0000-000000000001', '24.8.0', 'ACCEPT_LEARNED', 'notif_offer', 1);
select pg_temp.expect_na(private.autoheal_notification_watch() = 'healthy', 'one driver is no signal');

-- Two: the notification path of Jeeny 24.8.0 is not read, and a request waits, once a day.
select pg_temp.nev('5c000000-0000-0000-0000-000000000002', '24.8.0', 'ACCEPT_LEARNED', 'notif_miss:no_data', 9);
select pg_temp.nev('5c000000-0000-0000-0000-000000000002', '24.8.0', 'ACCEPT_LEARNED', 'notif_offer', 1);
select pg_temp.expect_na(private.autoheal_notification_watch() = 'notif_waiting:24.8.0', 'unread notifications from two drivers ask for a repair');
select pg_temp.expect_na(exists (select 1 from private.autoheal_log where provider = 'jeeny' and version = '24.8.0'
    and stage = 'notif_waiting' and detail like 'notif_read %'), 'the request says the notifications are not read');
select pg_temp.expect_na(private.autoheal_notification_watch() = 'healthy', 'the same version is asked for once a day');

-- The window watch is its own: its taps on the same version still ask for a screen repair beside the notification step.
select pg_temp.nev('5c000000-0000-0000-0000-000000000001', '24.8.0', 'CLICK_RESULT', 'gesture', 6);
select pg_temp.nev('5c000000-0000-0000-0000-000000000002', '24.8.0', 'CLICK_RESULT', 'gesture', 6);
select pg_temp.expect_na(private.autoheal_job() = 'waiting:jeeny:24.8.0', 'a notification step never blocks the window repair');

-- Accepts sent from the notification that Jeeny never confirms ask for a repair too.
select pg_temp.nev('5c000000-0000-0000-0000-000000000001', '24.7.0', 'ACCEPT_DISPATCHED', 'notif_accept', 4);
select pg_temp.nev('5c000000-0000-0000-0000-000000000002', '24.7.0', 'ACCEPT_DISPATCHED', 'notif_accept', 4);
select pg_temp.nev('5c000000-0000-0000-0000-000000000002', '24.7.0', 'ACCEPT_LEARNED', 'notif_confirmed', 1);
select pg_temp.expect_na(private.autoheal_notification_watch() = 'notif_waiting:24.7.0', 'unconfirmed notification accepts ask for a repair');
select pg_temp.expect_na(exists (select 1 from private.autoheal_log where version = '24.7.0' and detail like 'notif_accept %'), 'and say so');

-- Confirmed accepts are healthy; the owner's switch stops the watch.
select pg_temp.nev('5c000000-0000-0000-0000-000000000001', '24.6.0', 'ACCEPT_DISPATCHED', 'notif_accept', 4);
select pg_temp.nev('5c000000-0000-0000-0000-000000000002', '24.6.0', 'ACCEPT_DISPATCHED', 'notif_accept', 4);
select pg_temp.nev('5c000000-0000-0000-0000-000000000001', '24.6.0', 'ACCEPT_LEARNED', 'notif_confirmed', 4);
select pg_temp.nev('5c000000-0000-0000-0000-000000000002', '24.6.0', 'ACCEPT_LEARNED', 'notif_confirmed', 3);
select pg_temp.expect_na(private.autoheal_notification_watch() = 'healthy', 'confirmed notification accepts are healthy');
update private.autoheal_settings set enabled = false where id = 1;
select pg_temp.expect_na(private.autoheal_notification_watch() = 'off', 'the owner''s switch stops it');
update private.autoheal_settings set enabled = true where id = 1;

delete from private.autoheal_log;
delete from public.offer_telemetry_events where correlation_id = 'c7c7c7c7c7c7c7c7c7c7c7c7c7c7c7c7';
