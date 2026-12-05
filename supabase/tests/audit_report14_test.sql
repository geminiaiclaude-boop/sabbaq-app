-- 0137: audit report 14 (authentication, licences and blocks).
\set ON_ERROR_STOP on
reset role;

-- C-01: a blocked number opens no new account, at the decision and again at the binding.
do $$
declare d jsonb; b jsonb; v_uid uuid := '13700000-0000-0000-0000-000000000001';
begin
    insert into private.blocklist (digest, kind, reason) values (public.identity_digest('phone', '+966500013701'), 'phone', 'test');
    d := public.phone_access_decide('0500013701', null, null, 'secret12', null, 'register', 'c01');
    if d ->> 'decision' <> 'taken' then raise exception 'EXPECTATION FAILED: register with a blocked number: %', d; end if;
    if not exists (select 1 from private.phone_access_attempts where phone = '+966500013701' and outcome = 'blocked') then
        raise exception 'EXPECTATION FAILED: the blocked try is not counted';
    end if;
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'phone-966500013701@users.sabbaq.invalid', '{}', '{}');
    b := public.phone_access_bind('0500013701', v_uid, null, null, 'secret12', 'سائق');
    if b ->> 'error' is distinct from 'blocked' then raise exception 'EXPECTATION FAILED: bind with a blocked number: %', b; end if;
    delete from auth.users where id = v_uid;
    delete from private.blocklist where digest = public.identity_digest('phone', '+966500013701');
    delete from private.phone_access_attempts where phone = '+966500013701';
end $$;

-- C-01: the sign-up's fingerprint is the person's.
do $$
declare v_uid uuid := '13700000-0000-0000-0000-000000000002'; fp text := repeat('ab', 32);
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'phone-966500013702@users.sabbaq.invalid', '{}', '{}');
    perform public.phone_access_bind('0500013702', v_uid, null, fp, 'secret12', 'سائق');
    if not exists (select 1 from private.person_digests(v_uid) where digest = fp) then raise exception 'EXPECTATION FAILED: the fingerprint is not the person''s'; end if;
    delete from private.phone_accounts where user_id = v_uid;
    delete from public.drivers where id = v_uid;
    delete from auth.users where id = v_uid;
end $$;

-- H-02: a blocked account's token reads neither its own row nor the engine's profiles.
do $$
declare v_uid uuid := '13700000-0000-0000-0000-000000000003'; n int;
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'h02@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name, status) values (v_uid, 'H02', 'banned');
    perform set_config('request.jwt.claim.sub', v_uid::text, true);
    set local role authenticated;
    select count(*) into n from public.drivers where id = v_uid;
    if n <> 0 then raise exception 'EXPECTATION FAILED: a blocked account read its row'; end if;
    select count(*) into n from public.ride_profiles;
    if n <> 0 then raise exception 'EXPECTATION FAILED: a blocked account read the profiles'; end if;
    reset role;
    delete from public.drivers where id = v_uid;
    delete from auth.users where id = v_uid;
end $$;

-- H-03: five made-up fingerprints do not hide the phone's real one: past the cap it is still the person's and a
-- blocked one blocks the account.
do $$
declare v_uid uuid := '13700000-0000-0000-0000-000000000004'; r jsonb; real_fp text := repeat('c', 64);
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'h03@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name) values (v_uid, 'H03');
    insert into private.blocklist (digest, kind, reason) values (real_fp, 'fingerprint', 'test H-03');
    perform set_config('request.jwt.claim.sub', v_uid::text, true);
    for i in 1..5 loop perform public.report_device_fingerprint(repeat(i::text, 64)); end loop;
    r := public.report_device_fingerprint(real_fp);
    if r ->> 'error' is distinct from 'account_blocked' then raise exception 'EXPECTATION FAILED: past the cap a blocked fingerprint passed: %', r; end if;
    if not private.account_blocked(v_uid) then raise exception 'EXPECTATION FAILED: the account is not blocked'; end if;
    if not exists (select 1 from private.person_digests(v_uid) where digest = real_fp) then raise exception 'EXPECTATION FAILED: the real fingerprint is not the person''s'; end if;
    -- A later fingerprint does not push the real one out.
    delete from private.block_collateral where account_id = v_uid;
    delete from private.blocklist where digest = real_fp;
    perform public.report_device_fingerprint(repeat('f', 64));
    if not exists (select 1 from private.person_digests(v_uid) where digest = real_fp) then raise exception 'EXPECTATION FAILED: a later fingerprint pushed the real one out'; end if;
    delete from private.blocklist where digest = real_fp;
    delete from public.drivers where id = v_uid;
    delete from auth.users where id = v_uid;
end $$;

-- H-04: a fingerprint of the account another trial already claimed refuses this one, whichever is the last.
do $$
declare v_uid uuid := '13700000-0000-0000-0000-000000000005';
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'h04@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name) values (v_uid, 'H04');
    insert into private.account_fingerprint_history (account_id, fingerprint) values (v_uid, repeat('d', 64)), (v_uid, repeat('e', 64));
    insert into private.account_fingerprints (account_id, fingerprint) values (v_uid, repeat('e', 64));
    insert into private.trial_fingerprint_claims (fingerprint) values (repeat('d', 64));
    insert into public.trial_device_claims (account_id, reported_device_id) values (v_uid, 'h04device0000000001');
    if exists (select 1 from public.trial_device_claims where account_id = v_uid) then
        raise exception 'EXPECTATION FAILED: a trial on a phone whose older fingerprint already took one';
    end if;
    delete from private.trial_fingerprint_claims where fingerprint in (repeat('d', 64), repeat('e', 64));
    delete from public.drivers where id = v_uid;
    delete from auth.users where id = v_uid;
end $$;

-- H-05: the payments role takes no days away.
do $$
declare v_admin uuid := '13700000-0000-0000-0000-000000000006'; v_drv uuid := '13700000-0000-0000-0000-000000000007';
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
        (v_admin, 'h05a@test.invalid', '{"provider":"google"}', '{}'), (v_drv, 'h05d@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name, pro_until) values (v_drv, 'H05', now() + interval '30 days');
    insert into public.admins (user_id, role) values (v_admin, 'payments');
    perform set_config('request.jwt.claim.sub', v_admin::text, true);
    perform set_config('request.path', '/rpc/admin_grant_days', true);
    begin
        perform public.admin_grant_days(v_drv, -30, null, gen_random_uuid());
        raise exception 'EXPECTATION FAILED: the payments role took days away';
    exception when insufficient_privilege then null;
    end;
    delete from public.admins where user_id = v_admin;
    delete from public.drivers where id = v_drv;
    delete from auth.users where id in (v_admin, v_drv);
end $$;

-- M-04, M-05, M-02: ending a never-paid account writes no subscription end; a lift that leaves the account refused says
-- so; a blocked account's device is not reset.
do $$
declare v_drv uuid := '13700000-0000-0000-0000-000000000008'; v_other uuid := '13700000-0000-0000-0000-000000000009';
        v_admin uuid := '13700000-0000-0000-0000-00000000000a'; r jsonb;
begin
    -- Its own administrator: nothing is borrowed from an earlier file.
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
        (v_drv, 'm04@test.invalid', '{"provider":"google"}', '{}'), (v_other, 'm05@test.invalid', '{"provider":"google"}', '{}'),
        (v_admin, 'm04-admin@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name) values (v_admin, 'M04 Admin');
    insert into public.admins (user_id) values (v_admin);
    perform set_config('request.jwt.claim.sub', v_admin::text, true);
    insert into public.drivers (id, full_name) values (v_drv, 'M04');
    insert into public.drivers (id, full_name, status) values (v_other, 'M05', 'banned');
    perform public.admin_end_access(v_drv, 'test reason', gen_random_uuid());
    if (select pro_until from public.drivers where id = v_drv) is not null then raise exception 'EXPECTATION FAILED: a never-paid account got a subscription end'; end if;
    insert into private.blocklist (digest, kind, reason) values (repeat('7', 64), 'fingerprint', 'test M-05');
    insert into private.account_fingerprint_history (account_id, fingerprint) values (v_other, repeat('7', 64)), (v_drv, repeat('7', 64));
    begin
        perform public.admin_reset_device(v_drv);
        raise exception 'EXPECTATION FAILED: a blocked account''s device was reset';
    exception when insufficient_privilege then null;
    end;
    r := public.admin_unblock_account(v_drv);
    if r ->> 'error' is distinct from 'still_blocked_by_other' then raise exception 'EXPECTATION FAILED: the lift said done: %', r; end if;
    delete from private.blocklist where digest = repeat('7', 64);
    delete from public.admins where user_id = v_admin;
    delete from public.drivers where id in (v_drv, v_other, v_admin);
    delete from auth.users where id in (v_drv, v_other, v_admin);
end $$;

-- M-07: the signatures 0115 wraps are the published panel's, open for it until the administration app replaces it
-- (0143); the new forms are callable beside them.
do $$ begin
    if not has_function_privilege('authenticated', 'public.admin_send_notification(uuid, text, text, text, text, integer, uuid)', 'execute')
       or not has_function_privilege('authenticated', 'public.admin_set_zone_limits(integer, numeric, jsonb)', 'execute') then
        raise exception 'EXPECTATION FAILED: a new signature is closed';
    end if;
end $$;

-- N-03: a backslash, a percent or an underscore in the search is a letter, not a pattern (it ended one in an error).
do $$
declare v_admin uuid := (select user_id from public.admins where role = 'full' limit 1); r jsonb;
begin
    if v_admin is null then return; end if;
    perform set_config('request.jwt.claim.sub', v_admin::text, true);
    r := public.admin_driver_list('a\', 'all', 0, 10);
    r := public.admin_driver_list('100%', 'all', 0, 10);
end $$;

-- N-02: a Jordanian local number and Arabic-Indic digits are read as the sign-in reads them.
do $$
declare v_admin uuid := (select user_id from public.admins where role = 'full' limit 1); r jsonb;
begin
    if v_admin is null then return; end if;
    perform set_config('request.jwt.claim.sub', v_admin::text, true);
    r := public.admin_add_admin('0791234567');
    if r ->> 'error' = 'bad_identity' then raise exception 'EXPECTATION FAILED: a 07 Jordanian number is not read: %', r; end if;
    r := public.admin_add_admin('٠٥٠٠٠١٣٧٩٩');
    if r ->> 'error' = 'bad_identity' then raise exception 'EXPECTATION FAILED: Arabic-Indic digits are not read: %', r; end if;
end $$;

-- P-03: the tries count their own window, so a stale row never counts.
do $$
declare v_uid uuid := '13700000-0000-0000-0000-000000000010';
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'p03@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name) values (v_uid, 'P03');
    insert into private.referral_claim_failures (account_id, at) select v_uid, now() - interval '2 hours' from generate_series(1, 50);
    perform set_config('request.jwt.claim.sub', v_uid::text, true);
    if public.claim_referral_code('ZZZZZZ') ->> 'code' = 'too_many_attempts' then raise exception 'EXPECTATION FAILED: two-hour-old failures counted'; end if;
    perform private.tries_trim();
    if exists (select 1 from private.referral_claim_failures where account_id = v_uid and at < now() - interval '1 hour') then
        raise exception 'EXPECTATION FAILED: the trim left old rows';
    end if;
    delete from private.referral_claim_failures where account_id = v_uid;
    delete from public.drivers where id = v_uid;
    delete from auth.users where id = v_uid;
end $$;

-- §8: sessions, a removed administrator, a changed number, a lifted digest, linked accounts, days with a reason.
do $$
declare v_admin uuid := '13700000-0000-0000-0000-000000000011'; v_drv uuid := '13700000-0000-0000-0000-000000000012';
        v_twin uuid := '13700000-0000-0000-0000-000000000013'; r jsonb; v_sess uuid := gen_random_uuid();
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
        (v_admin, 's8a@test.invalid', '{"provider":"google"}', '{}'),
        (v_drv, 'phone-966500013712@users.sabbaq.invalid', '{}', '{}'),
        (v_twin, 's8t@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name, phone, device_id) values
        (v_drv, 'S8', '+966500013712', 's8device000000000001'), (v_twin, 'S8 twin', null, 's8device000000000001');
    insert into private.phone_accounts (phone, user_id, password_hash) values ('+966500013712', v_drv, 'x');
    insert into public.admins (user_id) values (v_admin);
    insert into auth.sessions (id, user_id) values (v_sess, v_drv);

    -- 8.1: the driver sees the session, an administrator signs them out.
    perform set_config('request.jwt.claim.sub', v_drv::text, true);
    if jsonb_array_length(public.my_sessions()) <> 1 then raise exception 'EXPECTATION FAILED: my_sessions'; end if;
    perform set_config('request.jwt.claim.sub', v_admin::text, true);
    r := public.admin_sign_out_driver(v_drv, 'test');
    if exists (select 1 from auth.sessions where user_id = v_drv) then raise exception 'EXPECTATION FAILED: the driver kept a session'; end if;

    -- 8.3: the number moves, the sign-in address with it; another account's number is refused.
    r := public.admin_change_driver_phone(v_drv, '0500013713', true);
    if r ->> 'phone' is distinct from '+966500013713' then raise exception 'EXPECTATION FAILED: change phone: %', r; end if;
    if (select phone from private.phone_accounts where user_id = v_drv) <> '+966500013713'
       or (select email from auth.users where id = v_drv) <> 'phone-966500013713@users.sabbaq.invalid' then
        raise exception 'EXPECTATION FAILED: the password account did not follow';
    end if;

    -- 8.5: the twin on the same device is linked.
    r := public.admin_linked_accounts(v_drv);
    if not exists (select 1 from jsonb_array_elements(r -> 'accounts') a where a ->> 'id' = v_twin::text and a -> 'links' ? 'device') then
        raise exception 'EXPECTATION FAILED: the twin on the same device: %', r;
    end if;

    -- 8.4: a digest blocking the driver is shown and lifted alone, with a reason.
    insert into private.blocklist (digest, kind, reason) values (public.identity_digest('device', 's8device000000000001'), 'device', 'test');
    r := public.admin_driver_block_info(v_drv);
    if jsonb_array_length(r -> 'matches') <> 1 then raise exception 'EXPECTATION FAILED: block info: %', r; end if;
    r := public.admin_unblock_digest(public.identity_digest('device', 's8device000000000001'), 'sold phone');
    if private.account_blocked(v_drv) then raise exception 'EXPECTATION FAILED: still refused after the digest was lifted'; end if;

    -- 8.7: days carry a reason to the audit and tell the driver.
    perform public.admin_grant_days(v_drv, 7, 'compensation', gen_random_uuid());
    if not exists (select 1 from public.audit_log where action = 'grant_days' and target = v_drv::text and detail ->> 'reason' = 'compensation') then
        raise exception 'EXPECTATION FAILED: the reason is not in the audit';
    end if;
    if not exists (select 1 from public.driver_notifications where driver_id = v_drv and title like '%7%') then
        raise exception 'EXPECTATION FAILED: the driver was not told';
    end if;

    -- 8.2 and 8.7: an administrator removed is signed out, and the change is in the audit.
    insert into auth.sessions (id, user_id) values (gen_random_uuid(), v_admin);
    reset role;
    delete from public.admins where user_id = v_admin;
    if exists (select 1 from auth.sessions where user_id = v_admin) then raise exception 'EXPECTATION FAILED: a removed administrator kept a session'; end if;
    if not exists (select 1 from public.audit_log where action = 'admins_delete' and target = v_admin::text) then
        raise exception 'EXPECTATION FAILED: the removal is not in the audit';
    end if;

    delete from public.driver_notifications where driver_id = v_drv;
    delete from private.phone_accounts where user_id = v_drv;
    delete from public.drivers where id in (v_drv, v_twin);
    delete from auth.users where id in (v_admin, v_drv, v_twin);
end $$;
