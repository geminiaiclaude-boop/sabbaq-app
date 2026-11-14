-- 0084: paying during the trial no longer swallows the trial's remaining days (owner, 2026-11-13). An approved transfer,
-- an activation code, the administration's extension and a referral reward all counted from the subscription's end or
-- now, so a driver who paid on day 2 of 7 lost 5 days. They now count from the latest of now, the subscription's end
-- and the trial's end. Taking days away (a negative extension) still counts from the subscription alone, so it never
-- grants paid days during a trial. Everything else as in 0029, 0046, 0021 and 0082.

create or replace function public.admin_review_payment(p_id bigint, p_approve boolean, p_note text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r public.payment_requests; v_until timestamptz; v_note text := nullif(btrim(coalesce(p_note, '')), '');
begin
    perform public.require_admin();
    if p_approve is null or (v_note is not null and char_length(v_note) > 200) then
        raise exception 'bad_review' using errcode = '22023';
    end if;
    select * into r from public.payment_requests where id = p_id for update;
    if not found then raise exception 'no_request' using errcode = '22023'; end if;
    if r.status <> 'pending' then return jsonb_build_object('ok', false, 'error', 'already_' || r.status); end if;
    update public.payment_requests set status = case when p_approve then 'approved' else 'rejected' end,
        admin_note = v_note, reviewed_at = now(), reviewed_by = auth.uid() where id = p_id;
    if p_approve then
        update public.drivers
        set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(months => r.months),
            status = case when status in ('rejected', 'banned') then status else 'active' end
        where id = r.driver_id
        returning pro_until into v_until;
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تمت الموافقة على طلبك ✅',
            'تم تفعيل اشتراكك لمدة ' || r.months || ' شهر حتى ' || to_char(v_until at time zone 'Asia/Riyadh', 'YYYY-MM-DD')
                || '. Your subscription is active.',
            'success', 'open_account', auth.uid());
    else
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تم رفض طلبك',
            coalesce(v_note, 'تم رفض طلبك من قبل الإدارة. يمكنك التواصل مع الدعم للمساعدة.') || ' Your request was not accepted.',
            'warning', 'open_account', auth.uid());
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), case when p_approve then 'payment_approved' else 'payment_rejected' end, r.driver_id::text,
        jsonb_build_object('request', r.id, 'months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency));
    return jsonb_build_object('ok', true, 'pro_until', v_until);
end $$;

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

    v_base := greatest(now(), coalesce(v_d.pro_until, now()), coalesce(v_d.trial_until, now()));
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

create or replace function private.referral_first_payment() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_settings record;
    v_claim public.referral_claims;
    v_referrer public.drivers;
    v_same text;
begin
    if coalesce(current_setting('sabbaq.referral_reward', true), '') = 'on' then return new; end if;
    if new.pro_until is null or new.pro_until <= greatest(now(), coalesce(old.pro_until, '-infinity'::timestamptz)) then return new; end if;
    if old.has_ever_paid then return new; end if;
    new.has_ever_paid := true;
    if new.referred_by is null then return new; end if;

    select * into v_claim from public.referral_claims where referred_id = new.id for update;
    if not found or v_claim.status <> 'awaiting_first_payment' then return new; end if;
    select * into v_settings from private.referral_settings();
    if not v_settings.enabled then return new; end if;
    select * into v_referrer from public.drivers where id = new.referred_by for update;
    if not found or v_referrer.status = 'banned' then return new; end if;
    v_same := case
        when new.phone is not null and new.phone = v_referrer.phone then 'same_phone'
        when new.device_id is not null and new.device_id = v_referrer.device_id then 'same_device'
        else private.referral_same_person(new.id, v_referrer.id) end;
    if v_same is not null then
        update public.referral_claims set status = 'rejected_fraud', rejection_reason = v_same || '_at_payment'
        where referred_id = new.id;
        insert into public.audit_log (actor, action, target, detail)
        values (new.id, 'referral_rejected', v_referrer.id::text, jsonb_build_object('reason', v_same));
        return new;
    end if;

    perform set_config('sabbaq.referral_reward', 'on', true);
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(days => v_settings.reward_days),
        referral_days_earned = referral_days_earned + v_settings.reward_days,
        status = case when status = 'pending' then 'active'::public.driver_status else status end
    where id = v_referrer.id;
    perform set_config('sabbaq.referral_reward', 'off', true);

    update public.referral_claims set status = 'rewarded', reward_days = v_settings.reward_days, rewarded_at = now()
    where referred_id = new.id;
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    values (v_referrer.id, 'حصلت على أيام مجانية 🎁',
            format('اشترك زميلك %s لأول مرة، فأُضيفت %s أيام مجانية إلى اشتراكك.', new.full_name, v_settings.reward_days),
            'success', 'open_account');
    insert into public.audit_log (actor, action, target, detail)
    values (new.id, 'referral_rewarded', v_referrer.id::text, jsonb_build_object('days', v_settings.reward_days));
    return new;
end;
$$;

create or replace function public.admin_grant_days(p_driver uuid, p_days integer) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_days is null or p_days not between -3660 and 3660 or p_days = 0 then
        raise exception 'bad_days' using errcode = '22023';
    end if;
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), case when p_days > 0 then coalesce(trial_until, now()) else now() end) + make_interval(days => p_days),
        status = case when p_days > 0 and status = 'pending' then 'active'::public.driver_status else status end
    where id = p_driver;
    if not found then
        raise exception 'no_driver' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'grant_days', p_driver::text, jsonb_build_object('days', p_days));
end $$;
