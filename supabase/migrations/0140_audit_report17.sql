-- Audit report 17 (the server functions' master report), 2026-11-27: what its catalogue still lacked.

create or replace function public.admin_grant_days(p_driver uuid, p_days integer, p_reason text default null) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_reason text := nullif(left(btrim(coalesce(p_reason, '')), 200), '');
begin
    perform public.require_admin();
    if p_days is null or p_days not between -3660 and 3660 or p_days = 0 then
        raise exception 'bad_days' using errcode = '22023';
    end if;
    if abs(p_days) > 24 * 31 and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'limited_days' using errcode = '22023';
    end if;
    -- Days taken away end or shorten a subscription, which the payments role does not do (admin_end_access is not
    -- its); a full administrator's (audit 14 H-05).
    if p_days < 0 and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'full_admin_only' using errcode = '42501';
    end if;
    if p_days > 0 and p_driver = auth.uid() and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'self_grant' using errcode = '22023';
    end if;
    if p_days > 0 and (private.account_blocked(p_driver)
                       or exists (select 1 from public.drivers where id = p_driver and status in ('banned', 'rejected'))) then
        raise exception 'driver_blocked' using errcode = '22023';
    end if;
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), case when p_days > 0 then coalesce(trial_until, now()) else now() end) + make_interval(days => p_days),
        status = case when p_days > 0 and status = 'pending' then 'active'::public.driver_status else status end
    where id = p_driver;
    if not found then
        raise exception 'no_driver' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'grant_days', p_driver::text, jsonb_build_object('days', p_days, 'reason', v_reason));
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
    values (p_driver,
            case when p_days > 0 then 'أُضيفت ' || p_days || ' يومًا إلى اشتراكك' else 'خُصمت ' || abs(p_days) || ' يومًا من اشتراكك' end,
            coalesce(v_reason || ' ', '') || case when p_days > 0 then p_days || ' days were added to your subscription.'
                                                   else abs(p_days) || ' days were taken from your subscription.' end,
            'account', 'open_account', auth.uid());
    -- More than 90 days at once is told to the full administrators (audit 17 §3.6): a mistake or a misuse is seen.
    if abs(p_days) > 90 then
        perform private.engine_policy_tell(format('منح كبير: %s يومًا', p_days),
            format('%s لحساب %s. السبب: %s', case when p_days > 0 then 'أُضيفت' else 'خُصمت' end,
                   coalesce((select full_name from public.drivers where id = p_driver), p_driver::text), coalesce(v_reason, '—')), 'warning');
    end if;
end $$;
revoke all on function public.admin_grant_days(uuid, integer, text) from public, anon, authenticated;

create or replace function public.admin_refund_payment(p_id bigint, p_reason text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r public.payment_requests; v_reason text := nullif(left(btrim(coalesce(p_reason, '')), 200), ''); v_until timestamptz;
begin
    perform public.require_admin();
    if v_reason is null then raise exception 'bad_reason' using errcode = '22023'; end if;
    select * into r from public.payment_requests where id = p_id for update;
    if not found then raise exception 'no_request' using errcode = '22023'; end if;
    if r.status <> 'approved' then return jsonb_build_object('ok', false, 'error', 'not_approved'); end if;
    perform 1 from public.drivers where id = r.driver_id for update;
    update public.payment_requests set status = 'refunded', admin_note = v_reason, reviewed_at = now(), reviewed_by = auth.uid() where id = p_id;
    update public.drivers
    set pro_until = case when pro_until is null then null
                         else greatest(least(pro_until, now()), pro_until - make_interval(months => r.months)) end
    where id = r.driver_id
    returning pro_until into v_until;
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
    values (r.driver_id, 'أُلغي تحويل مقبول',
            v_reason || ' — خُصمت مدة هذا التحويل من اشتراكك. A transfer was reversed and its time taken back.',
            'warning', 'open_account', auth.uid());
    -- The inviter's reward this first payment paid is taken back when no other approved payment remains (audit 17 §3.7).
    declare c public.referral_claims;
    begin
        select * into c from public.referral_claims where referred_id = r.driver_id and status = 'rewarded' for update;
        if found and not exists (select 1 from public.payment_requests q where q.driver_id = r.driver_id and q.status = 'approved') then
            perform set_config('sabbaq.referral_reward', 'on', true);
            update public.drivers
            set pro_until = case when pro_until is null then null else greatest(least(pro_until, now()), pro_until - make_interval(days => c.reward_days)) end,
                referral_days_earned = greatest(referral_days_earned - c.reward_days, 0)
            where id = c.referrer_id;
            perform set_config('sabbaq.referral_reward', 'off', true);
            update public.referral_claims set status = 'rejected_fraud', rejection_reason = 'refunded' where referred_id = r.driver_id;
            insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
            values (c.referrer_id, 'أُلغيت مكافأة دعوة', 'استُرد اشتراك زميلك الأول، فخُصمت أيام المكافأة. A referral reward was reversed.',
                    'warning', 'open_account', auth.uid());
            insert into public.audit_log (actor, action, target, detail)
            values (auth.uid(), 'referral_reversed', c.referrer_id::text, jsonb_build_object('days', c.reward_days, 'referred', r.driver_id));
        end if;
    end;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'payment_refunded', r.driver_id::text,
            jsonb_build_object('request', r.id, 'months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency, 'reason', v_reason));
    return jsonb_build_object('ok', true, 'pro_until', v_until);
end $$;
revoke all on function public.admin_refund_payment(bigint, text) from public, anon;
grant execute on function public.admin_refund_payment(bigint, text) to authenticated;

create or replace function public.admin_blocklist_inspect(p_query text) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_q text := btrim(coalesce(p_query, '')); v_digests text[];
begin
    perform public.require_admin();
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    if char_length(v_q) not between 3 and 200 then raise exception 'bad_search' using errcode = '22023'; end if;
    v_digests := array_remove(array[
        case when v_q ~ '^[0-9a-f]{64}$' then v_q end,
        case when position('@' in v_q) > 0 then public.identity_digest('email', v_q) end,
        public.identity_digest('phone', private.phone_e164(v_q)),
        case when v_q ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', v_q) end], null);
    return coalesce((select jsonb_agg(jsonb_build_object('digest', b.digest, 'kind', b.kind, 'reason', b.reason, 'blocked_at', b.blocked_at,
        'accounts', coalesce((select jsonb_agg(jsonb_build_object('id', d.id, 'name', d.full_name, 'status', d.status))
            from public.drivers d where exists (select 1 from private.person_digests(d.id) pd where pd.digest = b.digest)
               or exists (select 1 from private.block_collateral bc where bc.account_id = d.id and bc.digest = b.digest)), '[]'::jsonb))
        order by b.blocked_at desc)
        from private.blocklist b where b.digest = any (v_digests)), '[]'::jsonb);
end $$;
revoke all on function public.admin_blocklist_inspect(text) from public, anon;
grant execute on function public.admin_blocklist_inspect(text) to authenticated;
