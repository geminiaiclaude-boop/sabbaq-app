-- 0045: the review of 0044 (owner, 2026-11-07). Self-deletion is refused only to an account banned on
-- purpose: someone refused for a used phone or a shared identity may still erase their own account, and
-- the blocklist digests outlive it. An activation code, a transfer request and a referral claim now
-- refuse any blocked account, not only a banned one, with the error each app version already knows.

create or replace function public.delete_my_account(p_confirmation text) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid       uuid := auth.uid();
    v_had_trial boolean;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;
    if exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'banned') then
        return jsonb_build_object('ok', false, 'error', 'account_blocked');
    end if;
    if p_confirmation is distinct from 'DELETE' then
        return jsonb_build_object('ok', false, 'error', 'confirmation_required');
    end if;
    -- Admin accounts own generated activation codes and the admin role itself;
    -- removing one is an operator decision, never a self-service tap.
    if exists (select 1 from public.admins a where a.user_id = v_uid) then
        return jsonb_build_object('ok', false, 'error', 'admin_account');
    end if;

    perform 1 from auth.users u where u.id = v_uid for update;
    if not found then
        return jsonb_build_object('ok', false, 'error', 'not_found');
    end if;

    v_had_trial := private.erase_account(v_uid);
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'account_deleted', null, jsonb_build_object('trial_consumed', v_had_trial));
    return jsonb_build_object('ok', true);
end;
$$;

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
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'banned'); end if;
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

create or replace function public.submit_payment_request(p_months integer, p_reference text, p_receipt_path text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); s public.payment_settings; v_ref text; v_id bigint; v_status text; v_country text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    select status::text into v_status from public.drivers where id = v_uid;
    if v_status is null then return jsonb_build_object('ok', false, 'error', 'no_driver'); end if;
    if v_status in ('rejected', 'banned') then return jsonb_build_object('ok', false, 'error', v_status); end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'banned'); end if;
    v_country := coalesce(private.payment_country(v_uid), 'SA');
    select * into s from public.payment_settings where country = v_country;
    if not coalesce(s.enabled and s.account_name is not null and (s.iban is not null or s.cliq is not null), false) then
        return jsonb_build_object('ok', false, 'error', 'transfer_off');
    end if;
    if p_months is null or p_months not between 1 and 24 then return jsonb_build_object('ok', false, 'error', 'bad_months'); end if;
    v_ref := upper(regexp_replace(coalesce(p_reference, ''), '[[:space:]]', '', 'g'));
    if v_ref !~ '^[A-Z0-9-]{3,40}$' then return jsonb_build_object('ok', false, 'error', 'bad_reference'); end if;
    -- A receipt is the driver's own upload: their folder, one photo name, nothing else.
    if p_receipt_path is not null and p_receipt_path !~ ('^' || v_uid::text || '/[0-9a-f-]{36}\.jpg$') then
        return jsonb_build_object('ok', false, 'error', 'bad_receipt');
    end if;
    if exists (select 1 from public.payment_requests where driver_id = v_uid and status = 'pending') then
        return jsonb_build_object('ok', false, 'error', 'pending_exists');
    end if;
    if (select count(*) from public.payment_requests where driver_id = v_uid and created_at > now() - interval '1 day') >= 5 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    if exists (select 1 from public.payment_requests where transfer_reference = v_ref and status <> 'rejected') then
        return jsonb_build_object('ok', false, 'error', 'reference_used');
    end if;
    begin
        insert into public.payment_requests (driver_id, country, months, amount_minor, currency, discount_pct, transfer_reference, receipt_path)
        values (v_uid, v_country, p_months, private.plan_amount(s, p_months), s.currency, private.plan_discount(s, p_months), v_ref, p_receipt_path)
        returning id into v_id;
    exception when unique_violation then
        -- The checks above raced a concurrent request; the indexes decide.
        return jsonb_build_object('ok', false, 'error', case when exists (select 1 from public.payment_requests
            where transfer_reference = v_ref and status <> 'rejected') then 'reference_used' else 'pending_exists' end);
    end;
    insert into public.audit_log (actor, action, target, detail)
    values (v_uid, 'payment_requested', v_id::text, jsonb_build_object('months', p_months, 'country', v_country));
    return jsonb_build_object('ok', true, 'id', v_id);
end $$;

create or replace function public.claim_referral_code(p_code text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_code text := upper(btrim(coalesce(p_code, '')));
    v_me public.drivers;
    v_referrer public.drivers;
    v_settings record;
    v_same text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'code', 'invalid_code'); end if;
    if v_code !~ '^[A-Z0-9-]{4,20}$' then return jsonb_build_object('ok', false, 'code', 'invalid_code'); end if;
    select * into v_settings from private.referral_settings();
    if not v_settings.enabled then return jsonb_build_object('ok', false, 'code', 'referrals_paused'); end if;

    select * into v_me from public.drivers where id = v_uid for update;
    if not found then raise exception 'unregistered' using errcode = '42501'; end if;
    if v_me.referred_by is not null then return jsonb_build_object('ok', false, 'code', 'already_claimed'); end if;
    if v_me.has_ever_paid then return jsonb_build_object('ok', false, 'code', 'already_paid'); end if;
    if now() > v_me.created_at + make_interval(days => v_settings.claim_window_days) then
        return jsonb_build_object('ok', false, 'code', 'claim_window_expired');
    end if;

    select * into v_referrer from public.drivers where referral_code = v_code;
    if not found or v_referrer.status = 'banned' then return jsonb_build_object('ok', false, 'code', 'invalid_code'); end if;
    if v_referrer.id = v_me.id then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
    v_same := private.referral_same_person(v_me.id, v_referrer.id);
    if v_same = 'same_phone' then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
    if v_same = 'same_device' then return jsonb_build_object('ok', false, 'code', 'same_device'); end if;

    update public.drivers set referred_by = v_referrer.id, referred_at = now() where id = v_me.id;
    insert into public.referral_claims (referred_id, referrer_id) values (v_me.id, v_referrer.id)
    on conflict (referred_id) do nothing;
    insert into public.audit_log (actor, action, target, detail)
    values (v_me.id, 'referral_claimed', v_referrer.id::text, jsonb_build_object('code', v_code));
    return jsonb_build_object('ok', true, 'status', 'awaiting_first_payment', 'referrer_name', v_referrer.full_name);
end;
$$;
