-- Self-service device transfer. Run after bootstrap.sql, all migrations and the earlier
-- suites on a fresh local PostgreSQL database.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then
        raise exception 'EXPECTATION FAILED: %', p_what;
    end if;
end;
$$;
grant execute on function pg_temp.expect(boolean, text) to authenticated, anon;

insert into auth.users (id, email, phone, phone_confirmed_at, raw_app_meta_data, raw_user_meta_data) values
    ('40000000-0000-0000-0000-000000000001', 'mover@example.test', null, null,
     '{"provider":"google","providers":["google"]}'::jsonb, '{"full_name":"Device Mover"}'::jsonb),
    ('40000000-0000-0000-0000-000000000002', null, '+966512377002', now(),
     '{"provider":"phone","providers":["phone"]}'::jsonb, '{}'::jsonb);

set role anon;
do $$ begin
    perform public.transfer_device('device-transfer-anon-01');
    raise exception 'EXPECTATION FAILED: anon moved a device';
exception when insufficient_privilege then null;
end $$;
reset role;

set role authenticated;
set request.jwt.claim.sub = '40000000-0000-0000-0000-000000000001';
select public.ensure_driver_profile();
-- First device binds on the first license check.
select public.license_status('device-transfer-AAAA-01', 6);
select pg_temp.expect(public.license_status('device-transfer-BBBB-02', 6) ->> 'state' = 'device_mismatch',
    'a second device is refused before a transfer');

-- Same device: nothing moves and nothing is counted.
select pg_temp.expect((public.transfer_device('device-transfer-AAAA-01') ->> 'transferred')::boolean = false,
    'transferring to the bound device is a no-op');

-- Move to B, then back to A: both allowed.
select pg_temp.expect((public.transfer_device('device-transfer-BBBB-02') ->> 'transferred')::boolean,
    'first move to a new device succeeds');
select pg_temp.expect(public.license_status('device-transfer-BBBB-02', 6) ->> 'state' <> 'device_mismatch',
    'the new device is accepted after the move');
select pg_temp.expect(public.license_status('device-transfer-AAAA-01', 6) ->> 'state' = 'device_mismatch',
    'the previous device stops after the move');
select pg_temp.expect((public.transfer_device('device-transfer-AAAA-01') ->> 'transferred')::boolean,
    'second move within 30 days succeeds');

-- A third move within 30 days is refused with the date it becomes possible again.
create temp table third_move as select public.transfer_device('device-transfer-CCCC-03') as r;
select pg_temp.expect((select r ->> 'error' = 'transfer_limit' and (r ->> 'retry_after') is not null from third_move),
    'third move within 30 days is refused: ' || (select r::text from third_move));
select pg_temp.expect(public.license_status('device-transfer-AAAA-01', 6) ->> 'state' <> 'device_mismatch',
    'a refused move leaves the account on its current device');
reset role;

select pg_temp.expect(
    (select count(*) = 2 from public.audit_log where actor = '40000000-0000-0000-0000-000000000001' and action = 'device_transferred'),
    'every move is audited, refused attempts are not counted'
);

-- A banned account cannot move itself.
update public.drivers set status = 'banned' where id = '40000000-0000-0000-0000-000000000001';
set role authenticated;
set request.jwt.claim.sub = '40000000-0000-0000-0000-000000000001';
select pg_temp.expect(public.transfer_device('device-transfer-DDDD-04') ->> 'error' = 'account_blocked',
    'banned account cannot transfer');
reset role;

-- An account without a driver profile gets a clear answer, not an exception.
set role authenticated;
set request.jwt.claim.sub = '40000000-0000-0000-0000-000000000002';
select pg_temp.expect(public.transfer_device('device-transfer-EEEE-05') ->> 'error' = 'unregistered',
    'unregistered account is told so');
reset role;

-- Offer telemetry contract (kept here so the existing CI step runs it).
\ir offer_telemetry_test.sql

-- In-app notification centre contract (kept here so the existing CI step runs it).
\ir driver_notifications_test.sql

-- In-app support conversation contract (kept here so the existing CI step runs it).
\ir support_messages_test.sql

-- Admin view of each driver's Sabbaq build (kept here so the existing CI step runs it).
\ir driver_versions_test.sql

-- Shared geocode cache for destination zones (kept here so the existing CI step runs it).
\ir geocode_cache_test.sql

-- Referrals and rewards (kept here so the existing CI step runs it).
\ir referrals_test.sql

-- Fleet health, update channel and shared learning (kept here so the existing CI step runs it).
\ir fleet_learning_test.sql

-- Destination zone policy (kept here so the existing CI step runs it).
\ir default_zones_test.sql
\ir zone_policy_test.sql

-- Paid Places for zone warming (kept here so the existing CI step runs it).
\ir zone_places_test.sql

-- Admin console (kept here so the existing CI step runs it).
\ir admin_console_test.sql

-- Review fixes (kept here so the existing CI step runs it).
\ir review_fixes_test.sql

-- Default zones by city and category (0022).
\ir zone_cities_test.sql

-- Learning from offers accepted by hand (0023).
\ir manual_accept_learning_test.sql

-- Instant notifications (0026).
\ir instant_push_test.sql

-- Paying by bank transfer (0029).
\ir payment_requests_test.sql

-- The administration's full control (0030).
\ir admin_console_v2_test.sql

-- The engine policy (0031).
\ir engine_policy_test.sql

-- Social links (0032).
\ir social_links_test.sql

-- Support media (0033).
\ir support_media_test.sql

-- Only uploaded files are recorded (0034).
\ir uploaded_files_test.sql

-- push-send secret and admin file deletion (0035).
\ir push_secret_admin_files_test.sql

-- One administration WhatsApp number (0036).
\ir one_admin_whatsapp_test.sql

-- Learning candidates exclude the engine vocabulary (0037).
\ir learning_candidates_test.sql

-- Engine policy schema 2 (0038).
\ir engine_policy_reading_test.sql

-- The administration deletes an account permanently (0039).
\ir admin_delete_account_test.sql

-- One free trial per phone (0039, 0040).
\ir one_trial_per_phone_test.sql

-- Blocking a person, not only an account (0041).
\ir block_account_test.sql

-- A new Saudi number signs up by SMS code (0053).
\ir phone_otp_signup_test.sql

-- The administration sees why drivers cannot sign in (0054).
\ir login_health_test.sql

-- New members on the home page and today's rejection reasons (0055).
\ir admin_new_members_test.sql

-- The app's statistics (0056).
\ir admin_app_stats_test.sql

-- The remote engine's schema 5: tap rules and screen profiles (0057).
\ir engine_policy_v5_test.sql

-- The engine heals itself (0058).
\ir engine_autoheal_test.sql

-- Installed ride apps and the driver page's country, city and zones (0059).
\ir ride_apps_region_test.sql

-- Phone sign-in without an SMS code (0060).
\ir phone_sign_in_test.sql

-- The server review's fixes (0066).
\ir server_review_test.sql

-- The server's health for the administration (0067).
\ir admin_server_health_test.sql

-- The announcements board (0068).
\ir announcements_test.sql

-- The account ID in the drivers list (0070).
\ir driver_list_id_test.sql

-- The new driver's journey (0071).
\ir onboarding_funnel_test.sql

-- The remote decision rules (0074).
\ir engine_policy_v6_test.sql

-- The administration counts the builds that run; the guard compares like with like (0081).
\ir admin_running_builds_test.sql

-- An extension by the administration activates a pending account (0082).
\ir grant_days_pending_test.sql

-- Schema 8: the place wait, the unread-fare and weak-word rules, the street lists (0083).
\ir engine_policy_v8_test.sql

-- Paying during the trial keeps its remaining days (0084).
\ir paid_days_after_trial_test.sql

-- Orphaned support files for deletion (0085).
\ir support_orphans_test.sql

-- Stuck drivers and their step (0086).
\ir stuck_drivers_test.sql

-- Schema 9: turbo's condition rule (0090).
\ir engine_policy_v9_test.sql

-- Decisions on learned words are audited (0091).
\ir audit_lexicon_decisions_test.sql

-- A driver's journey, renewing every expired subscription, an announcement for one driver (0092).
\ir driver_journey_renew_targeted_test.sql

-- The statistics one Sabbaq build at a time (0093).
\ir stats_per_build_test.sql

-- The remote engine package in a policy, schema 10 (0095).
\ir engine_policy_code_test.sql
