-- Gemini 279 #161: the administration's home counts its drivers in one pass (eleven scans before), and a segment
-- notification reads its segment once. Same answers, same shape: the published administration app reads them as before.
create or replace function public.admin_home() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_month timestamptz := date_trunc('month', now() at time zone 'Asia/Riyadh') at time zone 'Asia/Riyadh';
    v_today timestamptz := date_trunc('day', now() at time zone 'Asia/Riyadh') at time zone 'Asia/Riyadh';
    v_role text;
    v_money boolean;
    v_support boolean;
begin
    perform public.require_admin();
    -- Each role's home shows its own work: support sees no money, payments no support inbox or learning (0124).
    v_role := coalesce(public.admin_role(), 'full');
    v_money := v_role in ('full', 'payments');
    v_support := v_role in ('full', 'support');
    return (
        -- One pass over the drivers' rows for every count (Gemini 279 #161: eleven scans of the same rows).
        with agg as (
            select count(*) drivers,
                   count(*) filter (where created_at > now() - interval '7 days') new_7d,
                   count(*) filter (where created_at >= v_today) new_today,
                   count(*) filter (where created_at > now() - interval '24 hours') new_24h,
                   count(*) filter (where live = 'monitoring') monitoring,
                   count(*) filter (where live in ('monitoring', 'online')) online,
                   count(*) filter (where plan = 'trial') trial,
                   count(*) filter (where plan = 'subscribed') subscribed,
                   count(*) filter (where plan = 'expired') expired,
                   count(*) filter (where status = 'banned') banned,
                   count(*) filter (where plan in ('subscribed', 'trial')
                       and greatest(coalesce(pro_until, '-infinity'), coalesce(trial_until, '-infinity')) <= now() + interval '3 days') expiring_3d
            from private.admin_driver_rows())
        select jsonb_build_object(
            'drivers', agg.drivers, 'new_7d', agg.new_7d, 'new_today', agg.new_today, 'new_24h', agg.new_24h,
            'monitoring', agg.monitoring, 'online', agg.online, 'trial', agg.trial, 'subscribed', agg.subscribed,
            'expired', agg.expired, 'banned', agg.banned, 'expiring_3d', agg.expiring_3d,
            'pending_payments', case when v_money then (select count(*) from public.payment_requests where status = 'pending') else 0 end,
            'support_unread', case when v_support then (select coalesce(sum(admin_unread), 0) from public.support_threads) else 0 end,
            'support_open', case when v_support then (select count(*) from public.support_threads where admin_unread > 0) else 0 end,
            'learning_waiting', case when v_role = 'full' then (select count(*) from public.lexicon_proposals where status = 'awaiting_approval') else 0 end,
            'month_approved', case when v_money then (select count(*) from public.payment_requests where status = 'approved' and reviewed_at >= v_month) else 0 end,
            'month_revenue', case when v_money then coalesce((select jsonb_object_agg(currency, total) from (
                select currency, sum(amount_minor) as total from public.payment_requests
                where status = 'approved' and reviewed_at >= v_month group by currency) s), '{}'::jsonb) else '{}'::jsonb end,
            'month_codes', case when v_money then (select count(*) from public.activation_codes where redeemed_at >= v_month) else 0 end)
        from agg
    );
end $$;

create or replace function public.admin_notify_segment(
    p_segment text, p_title text, p_body text, p_kind text default 'info', p_action text default null, p_expires_at timestamptz default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_count integer; v_ids uuid[];
begin
    perform public.require_admin();
    if p_segment not in ('trial', 'subscribed', 'expired', 'none', 'expiring', 'monitoring', 'offline') then
        raise exception 'bad_segment' using errcode = '22023';
    end if;
    if char_length(btrim(coalesce(p_title, ''))) not between 2 and 80 or char_length(btrim(coalesce(p_body, ''))) not between 2 and 500 then
        return jsonb_build_object('ok', false, 'error', 'bad_text');
    end if;
    if coalesce(p_kind, 'info') not in ('info', 'warning', 'success', 'account', 'update')
       or (p_action is not null and p_action not in ('open_account', 'open_setup', 'open_filters', 'update_app', 'open_support'))
       or (p_expires_at is not null and p_expires_at <= now()) then
        raise exception 'bad_kind' using errcode = '22023';
    end if;
    -- The segment read once (Gemini 279 #161: it was read twice, for the cap and for the rows).
    v_ids := array(select private.segment_drivers(p_segment));
    if cardinality(v_ids) > 10000 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    perform set_config('sabbaq.bulk_notify', 'on', true);
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by, expires_at)
    select s.driver, btrim(p_title), btrim(p_body), coalesce(p_kind, 'info'), p_action, auth.uid(), p_expires_at
    from unnest(v_ids) as s(driver);
    get diagnostics v_count = row_count;
    perform set_config('sabbaq.bulk_notify', 'off', true);
    perform private.push_kick();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'notify_segment', p_segment, jsonb_build_object('count', v_count, 'title', btrim(p_title)));
    return jsonb_build_object('ok', true, 'count', v_count);
end $$;
