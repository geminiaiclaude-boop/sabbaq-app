-- Blocking a person, not only an account (0041).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_blk(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_blk(boolean, text) to authenticated, anon;

reset role;
select pg_temp.expect_blk(missing is null, 'private tables without row level security: ' || coalesce(missing, ''))
from (select string_agg(c.relname, ', ') missing from pg_class c join pg_namespace n on n.oid = c.relnamespace
      where n.nspname = 'private' and c.relkind in ('r', 'p') and not c.relrowsecurity
        and c.relname !~ '_stub_calls$') s; -- other suites' test doubles

reset role;
insert into auth.users (id, email, phone, phone_confirmed_at, raw_app_meta_data, raw_user_meta_data) values
    ('fd000000-0000-0000-0000-000000000001', 'blk-admin@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    -- The competitor and a second Google account the same person opens on the same phone.
    ('fd000000-0000-0000-0000-000000000002', 'rival@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fd000000-0000-0000-0000-000000000003', 'rival-second@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fd000000-0000-0000-0000-000000000004', 'innocent@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fd000000-0000-0000-0000-000000000001');
update public.commercial_policy set trial_enabled = true, trial_days = 3 where singleton;

set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000002', false);
select public.ensure_driver_profile('Rival');
select public.report_device_fingerprint(repeat('e', 64));
select public.license_status('rival-android-id-0002', 1);

-- Only the administration may block, and never an administrator.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_block_account('fd000000-0000-0000-0000-000000000002', 'test reason', gen_random_uuid());
    raise exception 'EXPECTATION FAILED: a driver blocked an account';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_blk(public.admin_block_account('fd000000-0000-0000-0000-000000000001', 'test reason', gen_random_uuid()) ->> 'error' = 'admin_account', 'an administrator is never blocked');
select pg_temp.expect_blk(public.admin_block_account('fd000000-0000-0000-0000-0000000000ff', 'test reason', gen_random_uuid()) ->> 'error' = 'not_found', 'an unknown account');

-- Block the rival: the account is banned and its digests are on the blocklist.
select pg_temp.expect_blk((public.admin_block_account('fd000000-0000-0000-0000-000000000002', 'competitor', gen_random_uuid()) ->> 'ok')::boolean, 'the rival is blocked');
reset role;
select pg_temp.expect_blk((select status = 'banned' from public.drivers where id = 'fd000000-0000-0000-0000-000000000002'), 'the account is banned');
select pg_temp.expect_blk(exists (select 1 from private.blocklist where kind = 'email'
    and digest = public.identity_digest('email', 'rival@example.test')), 'the verified email is blocked');
select pg_temp.expect_blk(exists (select 1 from private.blocklist where kind = 'device'
    and digest = public.identity_digest('device', 'rival-android-id-0002')), 'the device is blocked');
select pg_temp.expect_blk(exists (select 1 from private.blocklist where kind = 'fingerprint' and digest = repeat('e', 64)), 'the fingerprint is blocked');

-- A second Google account on the same phone (same fingerprint) is refused access.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000003', false);
select public.ensure_driver_profile('Rival Second');
select public.report_device_fingerprint(repeat('e', 64));
select pg_temp.expect_blk(public.license_status('rival-new-android-0003', 1) ->> 'state' = 'banned', 'the same phone is refused on a new account');
-- Enforced at every gate, not only license_status: the collateral account gets no trial and cannot move device.
select pg_temp.expect_blk(public.start_trial('rival-new-android-0003', 1) ->> 'error' = 'banned', 'a blocked collateral account gets no trial');
select pg_temp.expect_blk(public.transfer_device('rival-moved-android-0003') ->> 'error' = 'account_blocked', 'a blocked collateral account cannot move device');
-- The refusal is durable, not written to the collateral account''s status, so the cascade frees it on unblock.
reset role;
select pg_temp.expect_blk((select status <> 'banned' from public.drivers where id = 'fd000000-0000-0000-0000-000000000003'), 'the collateral account itself is not written banned');
select pg_temp.expect_blk(exists (select 1 from private.block_collateral where account_id = 'fd000000-0000-0000-0000-000000000003'), 'the collateral refusal is recorded durably');
set role authenticated;

-- An unrelated driver on another phone is untouched.
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000004', false);
select public.ensure_driver_profile('Innocent');
select public.report_device_fingerprint(repeat('f', 64));
select pg_temp.expect_blk(public.license_status('innocent-android-0004', 1) ->> 'state' <> 'banned', 'an unrelated driver is not blocked');

-- Unblocking lifts it: the rival and everyone caught by the shared device can work again.
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_blk((public.admin_unblock_account('fd000000-0000-0000-0000-000000000002') ->> 'ok')::boolean, 'the block is lifted');
reset role;
select pg_temp.expect_blk(not exists (select 1 from private.blocklist where digest = public.identity_digest('email', 'rival@example.test')), 'the digests are gone');
select pg_temp.expect_blk((select status = 'active' from public.drivers where id = 'fd000000-0000-0000-0000-000000000002'), 'the account is active again');
-- The second account is no longer forced to banned on its next check (status cleared as the server would).
reset role;
update public.drivers set status = 'active' where id = 'fd000000-0000-0000-0000-000000000003';
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000003', false);
select pg_temp.expect_blk(public.license_status('rival-new-android-0003', 1) ->> 'state' <> 'banned', 'the lifted block no longer refuses the phone');
reset role;

-- 0043: a block signs the account out, and lifting it opens sign-in again.
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fd000000-0000-0000-0000-000000000011', 'out@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fd000000-0000-0000-0000-000000000012', 'out-second@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fd000000-0000-0000-0000-000000000013', 'kept@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.engine_policies (body, status) select '{"schema":1}'::jsonb, 'active'
where not exists (select 1 from public.engine_policies where status = 'active');
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000011', false);
select public.ensure_driver_profile('Out');
select public.license_status('out-android-id-00011', 1);
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000012', false);
select public.ensure_driver_profile('Out Second');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000013', false);
select public.ensure_driver_profile('Kept');
select pg_temp.expect_blk((public.engine_policy(99999999, 9) ->> 'version')::int > 0, 'an account in good standing reads the engine policy');
reset role;
insert into auth.sessions (id, user_id) values
    ('fe000000-0000-0000-0000-000000000011', 'fd000000-0000-0000-0000-000000000011'),
    ('fe000000-0000-0000-0000-000000000012', 'fd000000-0000-0000-0000-000000000012'),
    ('fe000000-0000-0000-0000-000000000013', 'fd000000-0000-0000-0000-000000000013');
insert into auth.refresh_tokens (user_id, session_id) values
    ('fd000000-0000-0000-0000-000000000011', 'fe000000-0000-0000-0000-000000000011'),
    ('fd000000-0000-0000-0000-000000000011', null),
    ('fd000000-0000-0000-0000-000000000012', 'fe000000-0000-0000-0000-000000000012'),
    ('fd000000-0000-0000-0000-000000000013', 'fe000000-0000-0000-0000-000000000013');

set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_block_account('fd000000-0000-0000-0000-000000000011', 'test', gen_random_uuid());
reset role;
select pg_temp.expect_blk(not exists (select 1 from auth.sessions where user_id = 'fd000000-0000-0000-0000-000000000011'), 'a block ends the sessions');
select pg_temp.expect_blk(not exists (select 1 from auth.refresh_tokens where user_id = 'fd000000-0000-0000-0000-000000000011'), 'a block ends every refresh token');
select pg_temp.expect_blk((select banned_until > now() + interval '50 years' from auth.users where id = 'fd000000-0000-0000-0000-000000000011'), 'a block closes sign-in');
select pg_temp.expect_blk(exists (select 1 from auth.sessions where user_id = 'fd000000-0000-0000-0000-000000000013'), 'another account keeps its session');
select pg_temp.expect_blk((select banned_until is null from auth.users where id = 'fd000000-0000-0000-0000-000000000013'), 'another account can still sign in');

-- A token still in the phone's hands reads nothing of the engine.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000011', false);
select pg_temp.expect_blk((public.engine_policy(99999999, 9) ->> 'version')::int = 0, 'a blocked account reads no engine policy');
do $$ begin
    perform public.shared_lexicon();
    raise exception 'EXPECTATION FAILED: a blocked account read the shared words';
exception when insufficient_privilege then null;
end $$;

-- 0044: nothing else answers that token, and it cannot delete the account to shed the ban.
do $$ begin
    perform public.zone_policy();
    raise exception 'EXPECTATION FAILED: a blocked account read the zone policy';
exception when insufficient_privilege then null;
end $$;
select pg_temp.expect_blk(public.delete_my_account('DELETE') ->> 'error' = 'account_blocked', 'a blocked account cannot delete itself');
select pg_temp.expect_blk(public.ingest_screen_sample('{"nodes":[]}'::jsonb) ->> 'reason' = 'blocked', 'a blocked account sends no samples');
reset role;
select pg_temp.expect_blk(exists (select 1 from auth.users where id = 'fd000000-0000-0000-0000-000000000011'), 'the blocked account still exists');
-- An identity on the blocklist is blocked before its first licence check.
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fd000000-0000-0000-0000-000000000014', 'out@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000014', false);
select pg_temp.expect_blk((public.engine_policy(99999999, 9) ->> 'version')::int = 0, 'a blocked identity reads no engine policy before any gate');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000013', false);
select pg_temp.expect_blk((public.engine_policy(99999999, 9) ->> 'version')::int > 0, 'an innocent account still reads the engine policy');
select pg_temp.expect_blk(public.zone_policy() is not null, 'an innocent account still reads the zones');

-- A second account on the blocked device loses its session but is not barred from signing in.
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000012', false);
select pg_temp.expect_blk(public.license_status('out-android-id-00011', 1) ->> 'state' = 'banned', 'the blocked device refuses the second account');
reset role;
select pg_temp.expect_blk(not exists (select 1 from auth.sessions where user_id = 'fd000000-0000-0000-0000-000000000012'), 'the refused account is signed out');
select pg_temp.expect_blk((select banned_until is null from auth.users where id = 'fd000000-0000-0000-0000-000000000012'), 'the refused account is not barred from signing in');

-- 0045: a refused account spends nothing, and can still erase itself.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000012', false);
select pg_temp.expect_blk(public.redeem_code('NOCODE', 'out-android-id-00011') ->> 'error' = 'banned', 'a refused account redeems no code');
select pg_temp.expect_blk(public.submit_payment_request(1, 'REF-123') ->> 'error' = 'banned', 'a refused account sends no transfer request');
select pg_temp.expect_blk(public.claim_referral_code('SOMECODE') ->> 'code' = 'invalid_code', 'a refused account claims no referral');
select pg_temp.expect_blk((public.delete_my_account('DELETE') ->> 'ok')::boolean, 'a refused account can erase itself');
reset role;
select pg_temp.expect_blk(not exists (select 1 from auth.users where id = 'fd000000-0000-0000-0000-000000000012'), 'the refused account is gone');
select pg_temp.expect_blk(exists (select 1 from private.blocklist where digest = public.identity_digest('email', 'out@example.test')), 'the blocklist outlives the erasure');

-- 0046: a new account presenting a blocked device spends no code, before any licence check.
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fd000000-0000-0000-0000-000000000015', 'fresh@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000015', false);
select public.ensure_driver_profile('Fresh');
select pg_temp.expect_blk(public.redeem_code('NOCODE', 'out-android-id-00011') ->> 'error' = 'banned', 'a blocked device spends no code');
reset role;
select pg_temp.expect_blk(exists (select 1 from private.block_collateral where account_id = 'fd000000-0000-0000-0000-000000000015'), 'the refusal is recorded durably');

-- Every function a driver can call either checks the block or is listed here on purpose: support stays
-- open for an appeal, and the rest reveal nothing of the engine. A new function must choose. 0096's two
-- reads (my_phone: the account's own number, masked; my_subscription_history: its own transfers and codes)
-- are like my_referrals; its three writes check the block.
select pg_temp.expect_blk(missing is null, 'driver functions that neither check the block nor are exempt: ' || coalesce(missing, ''))
from (select string_agg(p.proname, ', ') missing
      from pg_proc p join pg_namespace n on n.oid = p.pronamespace
      where n.nspname = 'public' and p.prokind = 'f' and p.proname not like 'admin\_%'
        and p.prorettype not in ('trigger'::regtype, 'event_trigger'::regtype)
        and has_function_privilege('authenticated', p.oid, 'execute')
        and p.proname not in ('app_update_info', 'current_trial_enabled', 'delete_my_account', 'ensure_driver_profile',
                              'ingest_offer_telemetry', 'is_admin', 'mark_notifications_read', 'my_notifications', 'my_referrals',
                              'my_phone', 'my_subscription_history',
                              'account_may_delete_files', 'account_not_blocked', 'public_offer', 'register_push_token', 'unregister_push_token',
                              'report_login_failure',
                              -- 0114: storage policy helpers (the upload count, a receipt a request carries); the policies hold the block.
                              'storage_upload_ok', 'receipt_in_use',
                              -- 0138: the account's older support messages (support stays open for an appeal) and the
                              -- storage policy helper that keeps a file a message carries.
                              'support_my_older', 'support_file_in_use',
                              'social_links', 'support_my_thread', 'support_react', 'support_send', 'support_unread',
                              -- 0151, 0152, 0153: the phone setup wording, the maintenance notice, the account's own renewals.
                              'oem_setup_guides', 'maintenance_notice', 'my_referral_renewals',
                              -- 0210: before any account (the download page, the first launch): they name no one.
                              'agent_link_status', 'agent_install')
        -- 0149: the road-alert functions check the block in their one caller check (private.road_alerts_caller).
        and pg_get_functiondef(p.oid) !~ 'account_blocked|account_refused|road_alerts_caller') s;
select pg_temp.expect_blk(pg_get_functiondef('private.road_alerts_caller()'::regprocedure) ~ 'account_blocked',
    'the road-alert caller check refuses a blocked account');

-- Lifting the block opens sign-in again; the other way to ban signs out too.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_unblock_account('fd000000-0000-0000-0000-000000000011');
reset role;
select pg_temp.expect_blk((select banned_until is null from auth.users where id = 'fd000000-0000-0000-0000-000000000011'), 'lifting the block opens sign-in');
update public.drivers set status = 'banned' where id = 'fd000000-0000-0000-0000-000000000013';
select pg_temp.expect_blk(not exists (select 1 from auth.sessions where user_id = 'fd000000-0000-0000-0000-000000000013'), 'any ban signs out');
update public.drivers set status = 'active' where id = 'fd000000-0000-0000-0000-000000000013';
select pg_temp.expect_blk((select banned_until is null from auth.users where id = 'fd000000-0000-0000-0000-000000000013'), 'any return from a ban opens sign-in');
delete from public.engine_policies where status = 'active' and body = '{"schema":1}'::jsonb;

-- 0048: a blocked account swaps no fingerprint and reads no bank details; reactivating lifts the block;
-- a second account refused on the device can lift it after the banned account was deleted.
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fd000000-0000-0000-0000-000000000021', 'lift@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fd000000-0000-0000-0000-000000000022', 'lift-second@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000021', false);
select public.ensure_driver_profile('Lift');
select public.license_status('lift-android-id-0021', 1);
select public.report_device_fingerprint(repeat('a', 64));
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000022', false);
select public.ensure_driver_profile('Lift Second');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_block_account('fd000000-0000-0000-0000-000000000021', 'test', gen_random_uuid());
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000021', false);
do $$ begin
    perform public.report_device_fingerprint(repeat('b', 64));
    raise exception 'EXPECTATION FAILED: a blocked account swapped its fingerprint';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    perform public.payment_offer();
    raise exception 'EXPECTATION FAILED: a blocked account read the bank details';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_set_status('fd000000-0000-0000-0000-000000000021', 'active', null, gen_random_uuid());
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000021', false);
select pg_temp.expect_blk(public.license_status('lift-android-id-0021', 1) ->> 'state' <> 'banned', 'reactivating lifts the block at every gate');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_block_account('fd000000-0000-0000-0000-000000000021', 'test', gen_random_uuid());
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000022', false);
select pg_temp.expect_blk(public.license_status('lift-android-id-0021', 1) ->> 'state' = 'banned', 'the second account is refused on the device');
reset role;
delete from auth.users where id = 'fd000000-0000-0000-0000-000000000021';
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_unblock_account('fd000000-0000-0000-0000-000000000022');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000022', false);
select pg_temp.expect_blk(public.license_status('lift-android-id-0021', 1) ->> 'state' <> 'banned', 'lifting from the second account frees the device');
reset role;

-- 0050: a banned account keeps its files; its side account, and the administration, may delete.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_block_account('fd000000-0000-0000-0000-000000000022', 'test', gen_random_uuid());
select pg_temp.expect_blk(public.account_may_delete_files(), 'the administration may delete');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000022', false);
select pg_temp.expect_blk(not public.account_may_delete_files(), 'a banned account erases nothing');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_unblock_account('fd000000-0000-0000-0000-000000000022');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000022', false);
select pg_temp.expect_blk(public.account_may_delete_files(), 'lifted: its own files again');
reset role;

-- A fingerprint swapped away before the block still blocks both accounts; flooding stops at five digests.
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fd000000-0000-0000-0000-000000000023', 'swap@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fd000000-0000-0000-0000-000000000024', 'swap-side@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000023', false);
select public.ensure_driver_profile('Swap');
select public.report_device_fingerprint(repeat('c', 64));
select public.report_device_fingerprint(repeat('d', 64));
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000024', false);
select public.ensure_driver_profile('Swap Side');
select public.report_device_fingerprint(repeat('c', 64));
select public.report_device_fingerprint(repeat('e', 64));
select pg_temp.expect_blk(public.account_not_blocked(), 'nothing blocks the side account before the block');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_block_account('fd000000-0000-0000-0000-000000000023', 'test', gen_random_uuid());
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000024', false);
select pg_temp.expect_blk(public.license_status('swap-side-android-0024', 1) ->> 'state' = 'banned', 'a digest swapped away before the block still refuses');
select pg_temp.expect_blk(not public.account_not_blocked(), 'a refused account uploads no receipt');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select public.admin_unblock_account('fd000000-0000-0000-0000-000000000023');
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000023', false);
select public.report_device_fingerprint(repeat('1', 64));
select public.report_device_fingerprint(repeat('2', 64));
select public.report_device_fingerprint(repeat('3', 64));
select public.report_device_fingerprint(repeat('4', 64));
reset role;
select pg_temp.expect_blk((select count(*) from private.account_fingerprint_history where account_id = 'fd000000-0000-0000-0000-000000000023') = 5, 'an account keeps five digests at most');
-- Past five the digest is kept apart (0137, audit 14 H-03): it is the phone's current one and the block still sees it.
select pg_temp.expect_blk((select fingerprint from private.account_fingerprints where account_id = 'fd000000-0000-0000-0000-000000000023') = repeat('4', 64), 'the sixth digest is the current one');
select pg_temp.expect_blk(exists (select 1 from private.account_fingerprint_overflow where account_id = 'fd000000-0000-0000-0000-000000000023' and fingerprint = repeat('4', 64)), 'the sixth digest is kept in the overflow');

select pg_temp.expect_blk(not has_table_privilege('authenticated', 'private.blocklist', 'select'), 'the blocklist is closed to clients');
select set_config('request.jwt.claim.sub', '', false);
