-- Audit report 13 (Edge functions and the server behind them), 2026-11-26.

create or replace function public.phone_access_decide(p_phone text, p_device text, p_fingerprint text, p_password text, p_reset text, p_action text, p_sender text)
returns jsonb language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text := private.phone_e164(p_phone);
    v_device text := case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end;
    v_fp text := case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end;
    -- The sender keyed with the server's own salt, so a stored value names no address; with no address at all the
    -- phone is the sender, never one «unknown» every driver shares (audit A8-01).
    v_sender text := left(md5(coalesce(nullif(p_sender, ''), 'device:' || coalesce(v_device, 'none')) || '|' ||
                              coalesce((select salt from private.login_report_salt), '')), 32);
    a private.phone_accounts%rowtype;
    v_found boolean;
    v_ok boolean := false;
    v_email text;
begin
    if p_action not in ('check', 'login', 'register') then return jsonb_build_object('decision', 'bad_request'); end if;
    if v_phone is null then return jsonb_build_object('decision', 'bad_phone'); end if;
    delete from private.phone_access_attempts where at < now() - interval '2 days';
    -- One decision at a time per sender and per number (audit 13 EF-05): the limits below were counted before any lock,
    -- so fifty parallel tries all passed «fewer than 10» and ran their bcrypt at once. Sender first, then number, the same
    -- order everywhere.
    perform pg_advisory_xact_lock(hashtext('phone_access_sender:' || v_sender));
    perform pg_advisory_xact_lock(hashtext('phone_access_phone:' || v_phone));
    if (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour'
        and outcome in ('wrong_password', 'wrong_reset', 'not_registered', 'taken', 'check_unknown')) >= coalesce(public.config_int('phone_access_sender_failures'), 30)
       or (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour')
          >= coalesce(public.config_int('phone_access_sender_attempts'), 300)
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
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'register');
        return jsonb_build_object('decision', 'register', 'phone', v_phone);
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

-- EF-10: the samples the writer learns from are the broken version's offer screens: not a notification's lines (no
-- tree), not a trip screen (no_directions, trip_mode_stuck), not one the administration marked ignored, from builds that
-- still run and from the last two weeks (a screen the ride app no longer draws taught a profile for nothing).
create or replace function public.autoheal_samples(p_secret text, p_provider text, p_version text) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_min integer := (select min_drivers from private.autoheal_settings where id = 1);
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    return (with ranked as (
                select s.reason, s.nodes, s.received_at, private.autoheal_source(s.ingested_by) src,
                       row_number() over (partition by private.autoheal_source(s.ingested_by) order by s.received_at desc) rn
                from public.screen_samples s
                where s.provider = p_provider and s.target_app_version = p_version and private.autoheal_eligible(s.ingested_by)
                  and s.status <> 'ignored' and s.reason !~ '^notif_' and s.reason not in ('no_directions', 'trip_mode_stuck')
                  and s.received_at > now() - interval '14 days' and private.app_build_runs(s.app_version)),
            final as (select * from ranked where rn <= 3 order by rn, received_at desc limit 10)
            select case when (select count(distinct src) from final) >= v_min
                        then coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'nodes', nodes) order by received_at desc) from final), '[]'::jsonb)
                        else '[]'::jsonb end);
end $$;
revoke all on function public.autoheal_samples(text, text, text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.autoheal_samples(text, text, text) to service_role';
    end if;
end $$;
