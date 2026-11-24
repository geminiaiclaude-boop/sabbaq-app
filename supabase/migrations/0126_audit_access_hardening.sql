-- 0126: the rest of the batch-12 audit's server findings A7-09 and A7-11, left open in 0125 and closed here with
-- their tests (audit_hardening_0126_test.sql).
--
-- A7-09. Every fingerprint an account reported (0048 keeps up to five) counts for the trial, the deleted-device check
-- and the same-person referral check, not only the newest: a second fingerprint sent before the trial no longer
-- frees it. A number signed in with a password (0060, no SMS) is the account's identity like a confirmed one, so
-- deleting the account leaves its tombstone and a block takes it. A blocked account reads none of its data, gets no
-- pushes and gets no password code from the administration.
--
-- A7-11. A password change takes the account's row, so parallel tries count one after another, and it signs out
-- every other session. A wrong referral code counts against the hourly limit the activation codes use; two accounts
-- cannot refer each other (their payments locked each other's rows); a blocked or refused referrer earns nothing;
-- numbers compare in one form. A transfer number already used counts against the five requests a day, so the
-- server no longer answers unlimited «is this number used» questions.

create or replace function private.device_trial_taken(p_uid uuid, p_device text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.trial_device_claims c where c.reported_device_id = p_device and c.account_id <> p_uid)
        or exists (select 1 from public.deleted_identity_tombstones t where t.identity_hash = public.identity_digest('device', p_device))
        or exists (select 1 from private.account_fingerprint_history f join private.trial_fingerprint_claims l on l.fingerprint = f.fingerprint
                   where f.account_id = p_uid);
$$;

create or replace function public.reject_deleted_device_trial() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_fingerprint text; v_won text;
begin
    if exists (
        select 1 from public.deleted_identity_tombstones t
        where t.identity_hash = public.identity_digest('device', new.reported_device_id)
    ) then
        return null;
    end if;
    if exists (select 1 from public.trial_claims c where c.account_id = new.account_id) then
        return new;
    end if;
    -- Any fingerprint this account ever reported that already took a trial refuses this one.
    if exists (select 1 from private.account_fingerprint_history h join private.trial_fingerprint_claims l on l.fingerprint = h.fingerprint
               where h.account_id = new.account_id) then
        return null;
    end if;
    select f.fingerprint into v_fingerprint from private.account_fingerprints f where f.account_id = new.account_id;
    if v_fingerprint is not null then
        insert into private.trial_fingerprint_claims (fingerprint) values (v_fingerprint)
        on conflict (fingerprint) do nothing
        returning fingerprint into v_won;
        if v_won is null then return null; end if;
    end if;
    -- The others are the same phone's too: each is spent with this trial.
    insert into private.trial_fingerprint_claims (fingerprint)
    select h.fingerprint from private.account_fingerprint_history h where h.account_id = new.account_id
    on conflict (fingerprint) do nothing;
    return new;
end $$;

create or replace function private.referral_same_person(p_a uuid, p_b uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select case
        when exists (select 1 from public.drivers a, public.drivers b
                     where a.id = p_a and b.id = p_b and a.phone is not null and a.phone = b.phone) then 'same_phone'
        when exists (select 1 from public.drivers a, public.drivers b
                     where a.id = p_a and b.id = p_b and a.device_id is not null and a.device_id = b.device_id) then 'same_device'
        when exists (select 1 from public.trial_device_claims ca join public.trial_device_claims cb
                         on ca.reported_device_id = cb.reported_device_id
                     where ca.account_id = p_a and cb.account_id = p_b) then 'same_device'
        when exists (select 1 from public.trial_device_claims c join public.drivers d on d.id = p_b
                     where c.account_id = p_a and c.reported_device_id = d.device_id) then 'same_device'
        when exists (select 1 from public.trial_device_claims c join public.drivers d on d.id = p_a
                     where c.account_id = p_b and c.reported_device_id = d.device_id) then 'same_device'
        when exists (select 1 from private.account_fingerprint_history a join private.account_fingerprint_history b on a.fingerprint = b.fingerprint
                     where a.account_id = p_a and b.account_id = p_b) then 'same_device'
        else null end
$$;

create or replace function public.verified_identity_digests(p_user_id uuid)
returns table (identity_hash text, kind text)
language sql stable security definer set search_path = pg_catalog, public as $$
    select public.identity_digest('phone', u.phone), 'phone'
    from auth.users u
    where u.id = p_user_id and u.phone_confirmed_at is not null and u.phone ~ '^[+]?9665[0-9]{8}$'
    union all
    select public.identity_digest('phone', pa.phone), 'phone'
    from private.phone_accounts pa
    -- A password account owns its number (one account per number, 0060): verified or not, it is the identity.
    where pa.user_id = p_user_id
    union all
    select public.identity_digest('email', u.email), 'email'
    from auth.users u
    where u.id = p_user_id and u.email is not null
      and (coalesce(u.raw_app_meta_data ->> 'provider', '') = 'google'
           or coalesce(u.raw_app_meta_data -> 'providers', '[]'::jsonb) ? 'google');
$$;

create or replace function public.my_referrals() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_me public.drivers; v_settings record;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'account_blocked' using errcode = '42501'; end if;
    select * into v_me from public.drivers where id = v_uid;
    if not found then raise exception 'unregistered' using errcode = '42501'; end if;
    select * into v_settings from private.referral_settings();
    return jsonb_build_object(
        'enabled', v_settings.enabled,
        'my_code', v_me.referral_code,
        'reward_days', v_settings.reward_days,
        'claim_window_days', v_settings.claim_window_days,
        'already_claimed', v_me.referred_by is not null,
        'can_claim', v_settings.enabled and v_me.referred_by is null and not v_me.has_ever_paid
                     and now() <= v_me.created_at + make_interval(days => v_settings.claim_window_days),
        'days_earned', v_me.referral_days_earned,
        'invited', (select count(*) from public.referral_claims where referrer_id = v_uid),
        'rewarded', (select count(*) from public.referral_claims where referrer_id = v_uid and status = 'rewarded'),
        'referrals', coalesce((
            select jsonb_agg(jsonb_build_object(
                'name', d.full_name,
                'phone', case when d.phone is null then null else '••' || right(d.phone, 2) end,
                'claimed_at', c.claimed_at,
                'status', c.status,
                'reward_days', c.reward_days,
                'subscription', case
                    when not d.has_ever_paid then 'awaiting_first_payment'
                    when d.pro_until > now() then 'active' else 'expired' end,
                'pro_until', d.pro_until) order by c.claimed_at desc)
            from public.referral_claims c join public.drivers d on d.id = c.referred_id
            where c.referrer_id = v_uid), '[]'::jsonb));
end;
$$;

create or replace function public.my_phone() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_phone text;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then raise exception 'account_blocked' using errcode = '42501'; end if;
    select phone into v_phone from public.drivers where id = auth.uid();
    return jsonb_build_object('has_phone', v_phone is not null,
        -- Masked like the account label: the last four digits only.
        'masked', case when v_phone is not null then '•••• ' || right(v_phone, 4) end);
end $$;

create or replace function public.my_subscription_history() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then raise exception 'account_blocked' using errcode = '42501'; end if;
    return jsonb_build_object(
        'transfers', coalesce((select jsonb_agg(jsonb_build_object('months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency,
                'status', r.status, 'note', case when r.status = 'rejected' then r.admin_note end,
                'created_at', r.created_at, 'reviewed_at', r.reviewed_at) order by r.created_at desc)
            from (select * from public.payment_requests where driver_id = auth.uid() order by created_at desc limit 20) r), '[]'::jsonb),
        'codes', coalesce((select jsonb_agg(jsonb_build_object('days', c.days, 'redeemed_at', c.redeemed_at) order by c.redeemed_at desc)
            from (select * from public.activation_codes where redeemed_by = auth.uid() order by redeemed_at desc limit 20) c), '[]'::jsonb));
end $$;

create or replace function public.register_push_token(p_token text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid();
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    -- A blocked account is woken for nothing: its tokens go, none is kept.
    if private.account_blocked(v_uid) then delete from public.push_tokens where driver_id = v_uid; return; end if;
    if p_token is null or char_length(p_token) not between 20 and 4096 or p_token !~ '^[A-Za-z0-9_:.-]+$' then
        raise exception 'invalid_token' using errcode = '22023';
    end if;
    if not exists (select 1 from public.drivers where id = v_uid) then return; end if;
    insert into public.push_tokens (token, driver_id, updated_at) values (p_token, v_uid, now())
    on conflict (token) do update set driver_id = excluded.driver_id, updated_at = now();
    -- At most 5 phones per driver: the oldest tokens go.
    delete from public.push_tokens where driver_id = v_uid and token not in (
        select token from public.push_tokens where driver_id = v_uid order by updated_at desc limit 5);
end $$;

create or replace function public.admin_password_reset_code(p_driver uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text;
    v_code text;
begin
    perform public.require_admin();
    -- A blocked account's code would change nothing (0125 refuses its sign-in): it is not issued.
    if private.account_blocked(p_driver) then raise exception 'account_blocked' using errcode = '42501'; end if;
    select phone into v_phone from private.phone_accounts where user_id = p_driver for update;
    if v_phone is null then raise exception 'no_phone_account' using errcode = 'P0002'; end if;
    v_code := lpad((('x' || encode(extensions.gen_random_bytes(4), 'hex'))::bit(32)::bigint % 1000000)::text, 6, '0');
    update private.phone_accounts
    set reset_hash = encode(sha256(convert_to('reset:' || substr(v_phone, 2) || ':' || v_code, 'UTF8')), 'hex'),
        reset_until = now() + interval '30 minutes', reset_tries = 0
    where user_id = p_driver;
    delete from private.phone_access_attempts where phone = v_phone and outcome in ('wrong_password', 'wrong_reset', 'limited');
    insert into public.audit_log (actor, action, target) values (auth.uid(), 'phone_password_reset', p_driver::text);
    return jsonb_build_object('ok', true, 'code', v_code, 'phone', v_phone, 'until', now() + interval '30 minutes');
end $$;

-- Every session of [p_uid] but the caller's ends: its refresh tokens go with it (Supabase Auth's own tables).
create or replace function private.end_other_sessions(p_uid uuid) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_session text := nullif(current_setting('request.jwt.claims', true), '')::jsonb ->> 'session_id';
begin
    if to_regclass('auth.sessions') is null then return; end if;
    execute 'delete from auth.sessions where user_id = $1 and ($2 is null or id::text <> $2)' using p_uid, v_session;
end $$;
revoke all on function private.end_other_sessions(uuid) from public, anon, authenticated;

create or replace function public.change_my_password(p_current text, p_new text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.phone_accounts;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return jsonb_build_object('ok', false, 'error', 'account_blocked'); end if;
    -- The account's row is held: parallel tries count one after another (audit A7-11).
    select * into a from private.phone_accounts where user_id = auth.uid() for update;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_phone_account'); end if;
    delete from private.password_change_tries where at < now() - interval '1 hour';
    if (select count(*) from private.password_change_tries where user_id = auth.uid()) >= 5 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    if p_current is null or extensions.crypt(p_current, a.password_hash) <> a.password_hash then
        insert into private.password_change_tries (user_id) values (auth.uid());
        return jsonb_build_object('ok', false, 'error', 'wrong_password');
    end if;
    if not private.phone_password_ok(p_new) then return jsonb_build_object('ok', false, 'error', 'weak_password'); end if;
    update private.phone_accounts set password_hash = extensions.crypt(p_new, extensions.gen_salt('bf', 10)),
                                      reset_hash = null, reset_until = null, reset_tries = 0
    where user_id = auth.uid();
    delete from private.password_change_tries where user_id = auth.uid();
    insert into public.audit_log (actor, action, target) values (auth.uid(), 'password_changed', auth.uid()::text);
    perform private.end_other_sessions(auth.uid());
    return jsonb_build_object('ok', true);
end $$;

create table if not exists private.referral_claim_failures (
    account_id uuid not null references auth.users (id) on delete cascade,
    at         timestamptz not null default now()
);
create index if not exists referral_claim_failures_account_at on private.referral_claim_failures (account_id, at desc);
alter table private.referral_claim_failures enable row level security;
revoke all on private.referral_claim_failures from public, anon, authenticated;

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
    -- Wrong codes count like wrong activation codes (redeem_failures_per_hour): guessing a code names its owner.
    delete from private.referral_claim_failures where at < now() - interval '1 hour';
    if (select count(*) from private.referral_claim_failures where account_id = v_uid) >= public.config_int('redeem_failures_per_hour') then
        return jsonb_build_object('ok', false, 'code', 'too_many_attempts');
    end if;
    if v_code !~ '^[A-Z0-9-]{4,20}$' then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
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
    if not found or v_referrer.status in ('banned', 'rejected') or private.account_blocked(v_referrer.id) then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    -- Two accounts referring each other are one reward loop, and their first payments locked each other's rows.
    if v_referrer.referred_by = v_me.id then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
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

create or replace function private.referral_first_payment() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_settings record;
    v_claim public.referral_claims;
    v_referrer public.drivers;
    v_same text;
begin
    if coalesce(current_setting('sabbaq.referral_reward', true), '') = 'on' then return new; end if;
    if coalesce(current_setting('sabbaq.pro_source', true), '') = 'renew' then return new; end if;
    if new.pro_until is null or new.pro_until <= greatest(now(), coalesce(old.pro_until, '-infinity'::timestamptz)) then return new; end if;
    if old.has_ever_paid then return new; end if;
    new.has_ever_paid := true;
    if new.referred_by is null then return new; end if;

    select * into v_claim from public.referral_claims where referred_id = new.id for update;
    if not found or v_claim.status <> 'awaiting_first_payment' then return new; end if;
    select * into v_settings from private.referral_settings();
    if not v_settings.enabled then return new; end if;
    select * into v_referrer from public.drivers where id = new.referred_by for update;
    if not found or v_referrer.status in ('banned', 'rejected') or private.account_blocked(v_referrer.id) then return new; end if;
    v_same := case
        when new.phone is not null and coalesce(private.phone_e164(new.phone), new.phone) = coalesce(private.phone_e164(v_referrer.phone), v_referrer.phone) then 'same_phone'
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

create table if not exists private.payment_reference_misses (
    driver_id uuid not null references auth.users (id) on delete cascade,
    at        timestamptz not null default now()
);
create index if not exists payment_reference_misses_driver_at on private.payment_reference_misses (driver_id, at desc);
alter table private.payment_reference_misses enable row level security;
revoke all on private.payment_reference_misses from public, anon, authenticated;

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
    delete from private.payment_reference_misses where at < now() - interval '1 day';
    -- A number already used counts as a request: the five a day bound the «is this number used» answers too.
    if (select count(*) from public.payment_requests where driver_id = v_uid and created_at > now() - interval '1 day')
       + (select count(*) from private.payment_reference_misses where driver_id = v_uid) >= 5 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    if exists (select 1 from public.payment_requests where transfer_reference = v_ref and status <> 'rejected') then
        insert into private.payment_reference_misses (driver_id) values (v_uid);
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
