-- 0046: redeem_code also checks the device it is given (owner, 2026-11-07). 0045 checked only what the
-- account already holds, so a new account presenting a blocked device could spend an activation code
-- before its first licence check. It now uses the same check as license_status and start_trial.

create or replace function public.redeem_code(p_code text, p_device_id text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid    uuid := auth.uid();
    v_device text;
    v_d      public.drivers%rowtype;
    v_c      public.activation_codes%rowtype;
    v_code   text;
    v_base   timestamptz;
    v_fails  integer;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;
    if p_device_id is null or octet_length(p_device_id) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;
    v_device := btrim(p_device_id);
    if octet_length(v_device) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;

    select * into v_d from public.drivers where id = v_uid for update;
    if not found then
        return jsonb_build_object('ok', false, 'error', 'unregistered');
    end if;
    if private.account_refused(v_uid, v_device) then return jsonb_build_object('ok', false, 'error', 'banned'); end if;
    if v_d.status in ('rejected', 'banned') then
        return jsonb_build_object('ok', false, 'error', v_d.status::text);
    end if;

    if v_d.device_id is not null and v_d.device_id <> v_device then
        return jsonb_build_object('ok', false, 'error', 'device_mismatch');
    end if;

    select count(*) into v_fails
    from public.redeem_failures
    where driver_id = v_uid and at > now() - interval '1 hour';
    if v_fails >= public.config_int('redeem_failures_per_hour') then
        return jsonb_build_object('ok', false, 'error', 'rate_limited');
    end if;

    -- Avoid regex work on oversized untrusted input while preserving the normal
    -- invalid-code response and rate-limit accounting.
    if p_code is null or octet_length(p_code) > 128 then
        insert into public.redeem_failures (driver_id) values (v_uid);
        return jsonb_build_object('ok', false, 'error', 'invalid_code');
    end if;
    v_code := upper(regexp_replace(p_code, '[[:space:]-]', '', 'g'));
    if v_code !~ '^[0-9A-HJKMNP-TV-Z]{16}$' then
        insert into public.redeem_failures (driver_id) values (v_uid);
        return jsonb_build_object('ok', false, 'error', 'invalid_code');
    end if;
    v_code := substr(v_code, 1, 4) || '-' || substr(v_code, 5, 4) || '-'
           || substr(v_code, 9, 4) || '-' || substr(v_code, 13, 4);

    select * into v_c from public.activation_codes where code = v_code for update;
    if not found or v_c.revoked or v_c.redeemed_by is not null or v_c.redeemed_at is not null then
        insert into public.redeem_failures (driver_id) values (v_uid);
        return jsonb_build_object('ok', false, 'error', 'invalid_code');
    end if;

    v_base := greatest(now(), coalesce(v_d.pro_until, now()));
    update public.activation_codes set redeemed_by = v_uid, redeemed_at = now() where code = v_code;
    update public.drivers
    set pro_until = v_base + make_interval(days => v_c.days),
        status = 'active',
        device_id = coalesce(device_id, v_device),
        device_bound_at = coalesce(device_bound_at, now())
    where id = v_uid;
    insert into public.audit_log (actor, action, target, detail)
    values (v_uid, 'redeem', v_code, jsonb_build_object('days', v_c.days));
    return jsonb_build_object('ok', true, 'pro_until', v_base + make_interval(days => v_c.days));
end $$;
