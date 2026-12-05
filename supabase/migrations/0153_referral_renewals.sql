-- Audit report 31-18 (owner, 2026-11-30: as the report): the inviter is rewarded for the invited driver's renewals too.
-- The first paid period keeps its reward as before (referral_first_payment). Every later paid month the invited driver
-- buys (an approved transfer counts its months, a redeemed code one unit per 30 days) is one unit to the inviter; each
-- 5 units give the inviter 30 days. The same guards as the first reward: referrals switched on, an inviter who is not
-- refused or blocked, not the same person (phone, device, trial device), and each payment counted once.
create table if not exists private.referral_renewal_events (
    source_kind text not null check (source_kind in ('transfer', 'code')),
    source_ref  text not null,
    referred_id uuid not null references public.drivers (id) on delete cascade,
    referrer_id uuid not null references public.drivers (id) on delete cascade,
    units       integer not null check (units > 0),
    at          timestamptz not null default now(),
    primary key (source_kind, source_ref)
);
create index if not exists referral_renewal_events_referrer_idx on private.referral_renewal_events (referrer_id);
revoke all on private.referral_renewal_events from public, anon, authenticated;

create table if not exists private.referral_renewal_awards (
    referrer_id uuid not null references public.drivers (id) on delete cascade,
    award_no    integer not null check (award_no > 0),
    days        integer not null,
    at          timestamptz not null default now(),
    primary key (referrer_id, award_no)
);
revoke all on private.referral_renewal_awards from public, anon, authenticated;

create or replace function private.referral_count_renewal(p_kind text, p_ref text, p_driver uuid, p_units integer) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_settings record;
    v_me public.drivers;
    v_referrer public.drivers;
    v_total integer;
    v_due integer;
    v_given integer;
    v_units_per_award constant integer := 5;
    v_award_days constant integer := 30;
begin
    if p_units is null or p_units <= 0 then return; end if;
    select * into v_me from public.drivers where id = p_driver;
    if not found or v_me.referred_by is null then return; end if;
    -- A renewal only: the driver paid before this payment (the first paid period has its own reward).
    if not (exists (select 1 from public.payment_requests p where p.driver_id = p_driver and p.status = 'approved'
                     and not (p_kind = 'transfer' and p.id::text = p_ref))
            or exists (select 1 from public.activation_codes c where c.redeemed_by = p_driver and coalesce(c.days, 0) > 0
                       and not (p_kind = 'code' and c.code = p_ref))) then
        return;
    end if;
    -- The invitation stands (not refused as the same person or a refused inviter).
    if not exists (select 1 from public.referral_claims rc where rc.referred_id = p_driver and rc.status = 'rewarded') then return; end if;
    select * into v_settings from private.referral_settings();
    if not v_settings.enabled then return; end if;
    select * into v_referrer from public.drivers where id = v_me.referred_by for update;
    if not found or v_referrer.status in ('banned', 'rejected') or private.account_blocked(v_referrer.id) then return; end if;
    if private.referral_same_person(p_driver, v_referrer.id) is not null
       or (v_me.device_id is not null and v_me.device_id = v_referrer.device_id) then return; end if;

    insert into private.referral_renewal_events (source_kind, source_ref, referred_id, referrer_id, units)
    values (p_kind, p_ref, p_driver, v_referrer.id, p_units)
    on conflict (source_kind, source_ref) do nothing;
    if not found then return; end if;

    select coalesce(sum(units), 0) into v_total from private.referral_renewal_events where referrer_id = v_referrer.id;
    select count(*) into v_given from private.referral_renewal_awards where referrer_id = v_referrer.id;
    v_due := v_total / v_units_per_award;
    while v_given < v_due loop
        v_given := v_given + 1;
        insert into private.referral_renewal_awards (referrer_id, award_no, days) values (v_referrer.id, v_given, v_award_days);
        perform set_config('sabbaq.referral_reward', 'on', true);
        update public.drivers
        set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(days => v_award_days),
            referral_days_earned = referral_days_earned + v_award_days,
            status = case when status = 'pending' then 'active'::public.driver_status else status end
        where id = v_referrer.id;
        perform set_config('sabbaq.referral_reward', 'off', true);
        insert into public.driver_notifications (driver_id, title, body, kind, action)
        values (v_referrer.id, 'حصلت على 30 يومًا مجانًا 🎁',
                format('جدّد من دعوتهم %s أشهر، فأُضيف إلى اشتراكك %s يومًا.', v_given * v_units_per_award, v_award_days),
                'success', 'open_account');
        insert into public.audit_log (actor, action, target, detail)
        values (p_driver, 'referral_renewal_rewarded', v_referrer.id::text, jsonb_build_object('award', v_given, 'days', v_award_days));
    end loop;
end $$;
revoke all on function private.referral_count_renewal(text, text, uuid, integer) from public, anon, authenticated;

-- A payment taken back (refunded or rejected after approval, security review of 0153): its months leave the inviter's
-- count, and every award the count no longer reaches is taken back as the first reward is (0140).
create or replace function private.referral_uncount_renewal(p_kind text, p_ref text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_referrer uuid;
    v_total integer;
    v_given integer;
    v_award_days integer;
begin
    delete from private.referral_renewal_events where source_kind = p_kind and source_ref = p_ref returning referrer_id into v_referrer;
    if v_referrer is null then return; end if;
    perform 1 from public.drivers where id = v_referrer for update;
    select coalesce(sum(units), 0) into v_total from private.referral_renewal_events where referrer_id = v_referrer;
    select count(*) into v_given from private.referral_renewal_awards where referrer_id = v_referrer;
    while v_given > v_total / 5 loop
        delete from private.referral_renewal_awards where referrer_id = v_referrer and award_no = v_given returning days into v_award_days;
        perform set_config('sabbaq.referral_reward', 'on', true);
        update public.drivers
        set pro_until = case when pro_until is null then null
                             else greatest(least(pro_until, now()), pro_until - make_interval(days => coalesce(v_award_days, 30))) end,
            referral_days_earned = greatest(referral_days_earned - coalesce(v_award_days, 30), 0)
        where id = v_referrer;
        perform set_config('sabbaq.referral_reward', 'off', true);
        insert into public.driver_notifications (driver_id, title, body, kind, action)
        values (v_referrer, 'أُلغيت مكافأة تجديد', 'استُرد اشتراك ممن دعوتهم، فخُصمت أيام مكافأة التجديد. A renewal reward was reversed.',
                'warning', 'open_account');
        insert into public.audit_log (actor, action, target, detail)
        values (auth.uid(), 'referral_renewal_reversed', v_referrer::text, jsonb_build_object('award', v_given, 'source', p_kind || ':' || p_ref));
        v_given := v_given - 1;
    end loop;
end $$;
revoke all on function private.referral_uncount_renewal(text, text) from public, anon, authenticated;

create or replace function private.referral_renewal_on_transfer() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.status = 'approved' and old.status is distinct from 'approved' then
        perform private.referral_count_renewal('transfer', new.id::text, new.driver_id, coalesce(new.months, 0));
    elsif old.status = 'approved' and new.status is distinct from 'approved' then
        perform private.referral_uncount_renewal('transfer', new.id::text);
    end if;
    return new;
end $$;
revoke all on function private.referral_renewal_on_transfer() from public, anon, authenticated;
drop trigger if exists payment_requests_referral_renewal on public.payment_requests;
create trigger payment_requests_referral_renewal after update of status on public.payment_requests
    for each row execute function private.referral_renewal_on_transfer();

create or replace function private.referral_renewal_on_code() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.redeemed_by is not null and old.redeemed_by is null and coalesce(new.days, 0) >= 30 then
        perform private.referral_count_renewal('code', new.code, new.redeemed_by, new.days / 30);
    elsif old.redeemed_by is not null and new.redeemed_by is null then
        perform private.referral_uncount_renewal('code', new.code);
    end if;
    return new;
end $$;
revoke all on function private.referral_renewal_on_code() from public, anon, authenticated;
drop trigger if exists activation_codes_referral_renewal on public.activation_codes;
create trigger activation_codes_referral_renewal after update of redeemed_by on public.activation_codes
    for each row execute function private.referral_renewal_on_code();

-- The inviter's progress for «الإحالات»: units so far, the next award at, and the days given.
create or replace function public.my_referral_renewals() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'units', coalesce((select sum(units) from private.referral_renewal_events where referrer_id = auth.uid()), 0),
        'per_award', 5, 'award_days', 30,
        'awards', (select count(*) from private.referral_renewal_awards where referrer_id = auth.uid()))
    where auth.uid() is not null;
$$;
revoke all on function public.my_referral_renewals() from public, anon;
grant execute on function public.my_referral_renewals() to authenticated;

-- Row level security on every private table (the project's rule, block_account_test): no policy, so only the
-- functions that own them read or write them.
alter table private.referral_renewal_events enable row level security;
alter table private.referral_renewal_awards enable row level security;
