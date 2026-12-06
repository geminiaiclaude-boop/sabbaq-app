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
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir offer_telemetry_test.sql

-- In-app notification centre contract (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir driver_notifications_test.sql

-- In-app support conversation contract (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir support_messages_test.sql

-- Admin view of each driver's Sabbaq build (kept here so the existing CI step runs it).

-- Shared geocode cache for destination zones (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir geocode_cache_test.sql

-- Referrals and rewards (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir referrals_test.sql

-- Fleet health, update channel and shared learning (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir fleet_learning_test.sql

-- Destination zone policy (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir default_zones_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir zone_policy_test.sql

-- Paid Places for zone warming (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir zone_places_test.sql

-- Admin console (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_console_test.sql

-- Review fixes (kept here so the existing CI step runs it).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir review_fixes_test.sql

-- Default zones by city and category (0022).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir zone_cities_test.sql

-- Learning from offers accepted by hand (0023).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir manual_accept_learning_test.sql

-- Instant notifications (0026).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir instant_push_test.sql

-- Paying by bank transfer (0029).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir payment_requests_test.sql

-- The administration's full control (0030).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_console_v2_test.sql

-- The engine policy (0031).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_test.sql

-- Social links (0032).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir social_links_test.sql

-- Support media (0033).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir support_media_test.sql

-- Only uploaded files are recorded (0034).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir uploaded_files_test.sql

-- push-send secret and admin file deletion (0035).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir push_secret_admin_files_test.sql

-- One administration WhatsApp number (0036).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir one_admin_whatsapp_test.sql

-- Learning candidates exclude the engine vocabulary (0037).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir learning_candidates_test.sql

-- Engine policy schema 2 (0038).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_reading_test.sql

-- The administration deletes an account permanently (0039).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_delete_account_test.sql

-- One free trial per phone (0039, 0040).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir one_trial_per_phone_test.sql

-- Blocking a person, not only an account (0041).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir block_account_test.sql

-- A new Saudi number signs up by SMS code (0053).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir phone_otp_signup_test.sql

-- The administration sees why drivers cannot sign in (0054).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir login_health_test.sql

-- New members on the home page and today's rejection reasons (0055).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_new_members_test.sql

-- The app's statistics (0056).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_app_stats_test.sql

-- The remote engine's schema 5: tap rules and screen profiles (0057).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_v5_test.sql

-- The engine heals itself (0058).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_autoheal_test.sql

-- Installed ride apps and the driver page's country, city and zones (0059).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir ride_apps_region_test.sql

-- Phone sign-in without an SMS code (0060).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir phone_sign_in_test.sql

-- The server review's fixes (0066).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir server_review_test.sql

-- The server's health for the administration (0067).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_server_health_test.sql

-- The announcements board (0068).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir announcements_test.sql

-- The account ID in the drivers list (0070).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir driver_list_id_test.sql

-- The new driver's journey (0071).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir onboarding_funnel_test.sql

-- The remote decision rules (0074).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_v6_test.sql

-- The administration counts the builds that run; the guard compares like with like (0081).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_running_builds_test.sql

-- An extension by the administration activates a pending account (0082).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir grant_days_pending_test.sql

-- Schema 8: the place wait, the unread-fare and weak-word rules, the street lists (0083).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_v8_test.sql

-- Paying during the trial keeps its remaining days (0084).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir paid_days_after_trial_test.sql

-- Orphaned support files for deletion (0085).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir support_orphans_test.sql

-- Stuck drivers and their step (0086).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir stuck_drivers_test.sql

-- Schema 9: turbo's condition rule (0090).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_v9_test.sql

-- Decisions on learned words are audited (0091).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_lexicon_decisions_test.sql

-- A driver's journey, renewing every expired subscription, an announcement for one driver (0092).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir driver_journey_renew_targeted_test.sql

-- The statistics one Sabbaq build at a time (0093).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir stats_per_build_test.sql

-- The remote engine package in a policy, schema 10 (0095).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_code_test.sql

-- «حسابي» serves itself: phone, name, password, history (0096).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir account_self_service_test.sql

-- The offer notification path: schema 11 switch and wait, learning from its samples (0100).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir notification_path_test.sql

-- The self-repair watches the offer notification path (0101).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir notification_autoheal_test.sql

-- A healthy full rollout is promoted by itself; a full rollout is judged against the policy before it (0102).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir policy_autopromote_test.sql

-- A card the live screen profile read is no reading miss on the published builds (0104).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir profile_read_miss_test.sql

-- The driver's funnel adds up; the live accept test is no tap (0106).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir driver_funnel_test.sql

-- The waits are measured in the field and tuned remotely (0110).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir timing_autotune_test.sql

-- Schema 12: a wait that cannot change the decision is skipped, switched by the policy (0105).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_schema12_test.sql

-- The audit log is filtered by who did it (0113).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_by_actor_test.sql

-- A job running now is not «stopped» (0116).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir cron_watch_test.sql

-- The verified server review of 2026-11-20: guard by common builds, no single driver, hourly bounds, phones, uploads, pushes (0114).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir server_review_0114_test.sql

-- The administration review of 2026-11-20: exports, stale saves, one notification per client id, IBAN, inbox (0115).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_review_0115_test.sql

-- «Monitoring» needs the accessibility service on and bound (0117).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir live_state_test.sql

-- «رحلة السائق» page: steps, contacts, guidance to one driver or to a step (0118).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir driver_journey_page_test.sql

-- Where phones place destinations and how fast, per city (0119).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir place_lookup_report_test.sql

-- Addresses the phones agree on fill the shared cache (0120).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir geocode_shared_by_phones_test.sql

-- Ready-zones tabs the administration adds (0121).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir ready_zone_tabs_test.sql

-- Administration notes on a driver (0122).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_driver_notes_test.sql

-- Scheduled notifications and announcements, audit export (0123).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_schedule_test.sql

-- Administrators' roles (0124).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_roles_test.sql

-- The batch-12 audit server fixes (0125).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_server_fixes_test.sql

-- Written for 0075-0079 but never chained before the batch-12 audit (A8-08); SqlTestsChainedTest keeps every file chained.
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_policy_v7_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir engine_autoheal_builds_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir learning_report_failures_test.sql

-- The batch-12 audit access hardening (0126).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_hardening_0126_test.sql

-- The Gemini audit report 03 (0127).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report03_test.sql

-- The Gemini audit report 05 (0128).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report05_test.sql

-- The Gemini audit report 06 (0129).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report06_test.sql

-- The Gemini audit report 11 (0131).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report11_test.sql

-- The Gemini audit report 11, reopened (0132).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report11_reopened_test.sql

-- The audit reports 00-11 closure (0133).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_reports_closure_test.sql

-- The Gemini audit report 13 (0136).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report13_test.sql

-- The Gemini audit report 14 (0137).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report14_test.sql

-- The Gemini audit report 15 (0138).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report15_test.sql

-- The Gemini audit report 16 (0139).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report16_test.sql

-- The Gemini audit report 17 (0140).
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report17_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report19_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir ride_apps_one_list_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_open_items_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir published_panel_compat_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report20_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_report21_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir zone_poi_delta_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir road_alerts_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir oem_setup_guides_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir referral_renewals_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir ready_zone_suggestions_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir subscription_timeline_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir audit_places_key_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir ops_health_key_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir feature_switches_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir maps_upload_key_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir gemini279_server_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_notices_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir autoheal_handoff_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir marketing_agents_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir agents_switch_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir admin_notices_not_in_drivers_app_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir driver_notices_to_admins_test.sql
reset role; select set_config('request.jwt.claim.sub', '', false); select set_config('request.path', '', false);
\ir city_broadcasts_test.sql
