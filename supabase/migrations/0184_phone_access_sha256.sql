-- Gemini 279 #90 (audit 06 F-03): the phone sign-in's sender key is a SHA-256 of the sender and the server's salt, as in
-- report_login_failure (0129), not MD5. 0136's function otherwise unchanged. Changing the digest starts each sender's
-- hourly count afresh once, at the moment this is applied.

create or replace function public.phone_access_decide(p_phone text, p_device text, p_fingerprint text, p_password text, p_reset text, p_action text, p_sender text)
returns jsonb language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text := private.phone_e164(p_phone);
    v_device text := case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end;
    v_fp text := case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end;
    -- The sender keyed with the server's own salt, so a stored value names no address; with no address at all the
    -- phone is the sender, never one «unknown» every driver shares (audit A8-01).
    v_sender text := left(encode(sha256(convert_to(coalesce(nullif(p_sender, ''), 'device:' || coalesce(v_device, 'none')) || '|' ||
                              coalesce((select salt from private.login_report_salt), ''), 'UTF8')), 'hex'), 32);
    a private.phone_accounts%rowtype;
    v_found boolean;
    v_ok boolean := false;
    v_email text;
begin
    if p_action not in ('check', 'login', 'register') then return jsonb_build_object('decision', 'bad_request'); end if;
    if v_phone is null then return jsonb_build_object('decision', 'bad_phone'); end if;
    -- One decision at a time per sender and per number (audit 13 EF-05): the limits below were counted before any lock,
    -- so fifty parallel tries all passed «fewer than 10» and ran their bcrypt at once. Sender first, then number, the same
    -- order everywhere.
    perform pg_advisory_xact_lock(hashtext('phone_access_sender:' || v_sender));
    perform pg_advisory_xact_lock(hashtext('phone_access_phone:' || v_phone));
    if (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour'
        and outcome in ('wrong_password', 'wrong_reset', 'not_registered', 'taken', 'check_unknown', 'blocked')) >= coalesce(public.config_int('phone_access_sender_failures'), 30)
       or (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour')
          >= coalesce(public.config_int('phone_access_sender_attempts'), 300)
       -- Feature 3 (audit 13 §8.3): new accounts from one sender in an hour (no SMS proves a number, so a script could
       -- make hundreds). A shared address (a café, a carrier's NAT) still signs up its drivers: the bound is a setting.
       or (p_action = 'register' and (select count(*) from private.phone_access_attempts where sender = v_sender and outcome = 'register'
           and at > now() - interval '1 hour') >= coalesce(public.config_int('phone_access_sender_registers'), 10))
       or (p_reset is null and p_action = 'login' and (
           (select count(*) from private.phone_access_attempts where phone = v_phone and outcome = 'wrong_password'
            and at > now() - interval '1 hour') >= 10
           or (select count(*) from private.phone_access_attempts where phone = v_phone and outcome = 'wrong_password'
               and at > now() - interval '1 day') >= 20)) then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'limited');
        return jsonb_build_object('decision', 'limited');
    end if;
    select * into a from private.phone_accounts where phone = v_phone for update;
    v_found := found;

    if p_action = 'check' then
        -- A driver checks their own number once; a list of numbers is mostly unregistered: each unregistered number
        -- counts in the failures' bound, so asking about many numbers stops as soon as wrong passwords do (audit A8-01).
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, case when v_found then 'check' else 'check_unknown' end);
        return jsonb_build_object('decision', 'check', 'registered', v_found, 'phone', v_phone);
    end if;

    -- A new password that the rules refuse is answered before anything tells whether the number has an account, and it
    -- counts as a try (audit 13 EF-05: «reset» with «1» answered weak_password or not_registered with nothing counted,
    -- a free scan of which numbers are registered).
    if (p_action = 'register' or (p_action = 'login' and p_reset is not null)) and not private.phone_password_ok(p_password) then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'weak_password');
        return jsonb_build_object('decision', 'weak_password');
    end if;
    if p_action = 'register' then
        -- Never a number another account carries, a typed-in one included: a sign-up proves no possession (no SMS), so
        -- a number held by a squatter is the administration's to resolve (admin_verify_phone, account deletion).
        if v_found or private.phone_taken(v_phone, null, true) then
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'taken');
            return jsonb_build_object('decision', 'taken');
        end if;
        -- A blocked number, device or fingerprint opens no new account (audit 14 C-01; private.identity_blocked, 0137),
        -- answered as a taken number and counted as a failure, so the answer never tells a number is blocked.
        if private.identity_blocked(v_phone, v_device, v_fp) then
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'blocked');
            return jsonb_build_object('decision', 'taken');
        end if;
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'register');
        return jsonb_build_object('decision', 'register', 'phone', v_phone);
    end if;

    -- A sign-in with no password (and no code) is refused the same way for any number, before anything tells whether it
    -- is registered, and with the same bcrypt work (audit 13 EF-23: a registered number skipped it).
    if p_action = 'login' and p_password is null and p_reset is null then
        perform extensions.crypt('', extensions.gen_salt('bf', 10));
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'wrong_password');
        return jsonb_build_object('decision', 'wrong_password');
    end if;
    if not v_found then
        -- The same bcrypt work as a registered number, so the time of the answer tells nothing (audit A8-01).
        perform extensions.crypt(coalesce(p_password, ''), extensions.gen_salt('bf', 10));
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'not_registered');
        return jsonb_build_object('decision', 'not_registered');
    end if;
    if p_reset is not null then
        if a.reset_hash is not null and a.reset_until > now() and a.reset_tries < 5
           and a.reset_hash = encode(sha256(convert_to('reset:' || substr(v_phone, 2) || ':' || p_reset, 'UTF8')), 'hex') then
            -- A blocked account's right code changes nothing (audit A8-05); said only to who holds the code.
            if private.account_blocked(a.user_id) then return jsonb_build_object('decision', 'blocked'); end if;
            update private.phone_accounts set password_hash = extensions.crypt(p_password, extensions.gen_salt('bf', 10)),
                                              reset_hash = null, reset_until = null, reset_tries = 0
            where phone = v_phone;
            insert into public.audit_log (actor, action, target) values (a.user_id, 'phone_password_reset_used', a.user_id::text);
            v_ok := true;
        else
            update private.phone_accounts set reset_tries = reset_tries + 1 where phone = v_phone;
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'wrong_reset');
            return jsonb_build_object('decision', 'wrong_reset');
        end if;
    elsif p_password is not null and extensions.crypt(p_password, a.password_hash) = a.password_hash then
        v_ok := true;
    end if;
    if not v_ok then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'wrong_password');
        return jsonb_build_object('decision', 'wrong_password');
    end if;
    -- After the password, so a blocked number is told only to who knows it (audit A8-05: it logged in and updated itself).
    if private.account_blocked(a.user_id) then return jsonb_build_object('decision', 'blocked'); end if;
    update private.phone_accounts set device_digest = coalesce(v_device, device_digest), fingerprint = coalesce(v_fp, fingerprint),
                                      last_login_at = now()
    where phone = v_phone;
    select email into v_email from auth.users where id = a.user_id;
    insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'login');
    return jsonb_build_object('decision', 'login', 'user_id', a.user_id, 'email', v_email);
end $$;
revoke all on function public.phone_access_decide(text, text, text, text, text, text, text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_decide(text, text, text, text, text, text, text) to service_role';
    end if;
end $$;
