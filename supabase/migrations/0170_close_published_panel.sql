-- Gemini 279 #22 / #27 (R14 M-07, R15 M-05, R16 3.10): 0143 opened the old administration signatures again for the panel
-- inside the published drivers' apps. They pass by the request id that stops a double send (p_client_id), the value a
-- change expects (p_expected) and the 365-day cap. The administration app (app.sabbaq.admin) calls only the new forms,
-- so once the owner works from it they are closed to accounts again; their bodies stay for the server's own use.
--
-- PRODUCTION: applied only after the owner has installed the administration app and stopped using the panel inside the
-- drivers' app (the old panel's account actions, codes, notifications, announcements and zones fail after it).

revoke all on function public.admin_block_account(uuid, text) from public, anon, authenticated;
revoke all on function public.admin_end_access(uuid, text) from public, anon, authenticated;
revoke all on function public.admin_set_status(uuid, public.driver_status, text) from public, anon, authenticated;
revoke all on function public.admin_generate_codes(integer, integer, text) from public, anon, authenticated;
revoke all on function public.admin_notify_segment(text, text, text, text, text, timestamptz) from public, anon, authenticated;
revoke all on function public.admin_send_notification(uuid, text, text, text, text, timestamptz) from public, anon, authenticated;
revoke all on function public.admin_publish_announcement(text, text, text, jsonb, text, integer) from public, anon, authenticated;
revoke all on function public.admin_publish_announcement(text, text, text, jsonb, text, integer, timestamptz) from public, anon, authenticated;
revoke all on function public.admin_set_global_zones(text, boolean, jsonb) from public, anon, authenticated;
revoke all on function public.admin_set_zone_limits(integer, numeric) from public, anon, authenticated;
revoke all on function public.admin_onboarding_funnel(integer) from public, anon, authenticated;
revoke all on function public.admin_stuck_drivers(integer) from public, anon, authenticated;
revoke all on function public.admin_grant_days(uuid, integer) from public, anon, authenticated;

-- Gemini 279 #167 (moved here from 0191, with the panel they belong to): the one-call exports of 20 000 rows; the
-- administration app reads both files page by page (admin_export_drivers_page, admin_export_audit_page).
revoke all on function public.admin_export_drivers() from public, anon, authenticated;
revoke all on function public.admin_export_audit(integer, text, text) from public, anon, authenticated;
