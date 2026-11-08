-- 0055: the home page's fleet card shows new members today (since midnight, Saudi time) and over the last 24 hours,
-- and the drivers list gets the matching «new» filter (created within 24 hours) so the number opens its list
-- (owner, 2026-11-08). Both functions are 0030's, with only these additions. The driver page adds the top rejection
-- reasons of the last 24 hours beside the week's (admin_driver_detail is 0024's with that one key).

create or replace function public.admin_driver_list(
    p_search text default null, p_filter text default 'all', p_offset integer default 0, p_limit integer default 50)
returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_search text := nullif(btrim(coalesce(p_search, '')), '');
    v_filter text := coalesce(p_filter, 'all');
    v_items jsonb;
    v_total integer;
    v_counts jsonb;
begin
    perform public.require_admin();
    if v_filter not in ('all', 'subscribed', 'trial', 'expired', 'none', 'monitoring', 'online', 'offline', 'pending', 'banned',
                        'expiring', 'awaiting_payment', 'new') then
        raise exception 'bad_filter' using errcode = '22023';
    end if;
    if p_offset is null or p_offset < 0 or p_limit is null or p_limit not between 1 and 100 then
        raise exception 'bad_page' using errcode = '22023';
    end if;
    if v_search is not null and char_length(v_search) > 40 then raise exception 'bad_search' using errcode = '22023'; end if;

    with rows as materialized (
        select r.*,
               (r.plan in ('subscribed', 'trial') and greatest(coalesce(r.pro_until, '-infinity'), coalesce(r.trial_until, '-infinity'))
                    <= now() + interval '3 days') as ending,
               exists (select 1 from public.payment_requests q where q.driver_id = r.id and q.status = 'pending') as awaiting
        from private.admin_driver_rows() r),
    picked as (
        select * from rows r
        where (v_search is null
               or r.full_name ilike '%' || replace(replace(v_search, '%', ''), '_', '') || '%'
               or (regexp_replace(v_search, '[^0-9]', '', 'g') <> ''
                   and r.phone like '%' || regexp_replace(v_search, '[^0-9]', '', 'g') || '%'))
          and case v_filter
                when 'all' then true
                when 'subscribed' then r.plan = 'subscribed'
                when 'trial' then r.plan = 'trial'
                when 'expired' then r.plan = 'expired'
                when 'none' then r.plan = 'none'
                when 'monitoring' then r.live = 'monitoring'
                when 'online' then r.live in ('monitoring', 'online')
                when 'offline' then r.live in ('offline', 'never')
                when 'pending' then r.status = 'pending'
                when 'banned' then r.status = 'banned'
                when 'expiring' then r.ending
                when 'awaiting_payment' then r.awaiting
                when 'new' then r.created_at > now() - interval '24 hours'
              end
    )
    select
        (select jsonb_build_object(
            'all', count(*),
            'subscribed', count(*) filter (where plan = 'subscribed'),
            'trial', count(*) filter (where plan = 'trial'),
            'expired', count(*) filter (where plan = 'expired'),
            'none', count(*) filter (where plan = 'none'),
            'monitoring', count(*) filter (where live = 'monitoring'),
            'online', count(*) filter (where live in ('monitoring', 'online')),
            'offline', count(*) filter (where live in ('offline', 'never')),
            'pending', count(*) filter (where status = 'pending'),
            'banned', count(*) filter (where status = 'banned'),
            'expiring', count(*) filter (where ending),
            'awaiting_payment', count(*) filter (where awaiting),
            'new', count(*) filter (where created_at > now() - interval '24 hours')) from rows),
        (select count(*) from picked),
        coalesce((select jsonb_agg(to_jsonb(p) - 'ending' - 'awaiting' order by p.last_seen desc nulls last, p.created_at desc, p.id)
                  from (select * from picked order by last_seen desc nulls last, created_at desc, id
                        offset p_offset limit p_limit) p), '[]'::jsonb)
    into v_counts, v_total, v_items;

    return jsonb_build_object('items', v_items, 'total', v_total, 'counts', v_counts,
                              'has_more', p_offset + p_limit < v_total);
end $$;

-- The home page: the fleet at a glance and what waits for the administration.
create or replace function public.admin_home() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_month timestamptz := date_trunc('month', now() at time zone 'Asia/Riyadh') at time zone 'Asia/Riyadh';
    v_today timestamptz := date_trunc('day', now() at time zone 'Asia/Riyadh') at time zone 'Asia/Riyadh';
begin
    perform public.require_admin();
    return (
        with rows as materialized (select * from private.admin_driver_rows())
        select jsonb_build_object(
            'drivers', (select count(*) from rows),
            'new_7d', (select count(*) from rows where created_at > now() - interval '7 days'),
            'new_today', (select count(*) from rows where created_at >= v_today),
            'new_24h', (select count(*) from rows where created_at > now() - interval '24 hours'),
            'monitoring', (select count(*) from rows where live = 'monitoring'),
            'online', (select count(*) from rows where live in ('monitoring', 'online')),
            'trial', (select count(*) from rows where plan = 'trial'),
            'subscribed', (select count(*) from rows where plan = 'subscribed'),
            'expired', (select count(*) from rows where plan = 'expired'),
            'banned', (select count(*) from rows where status = 'banned'),
            'expiring_3d', (select count(*) from rows where plan in ('subscribed', 'trial')
                and greatest(coalesce(pro_until, '-infinity'), coalesce(trial_until, '-infinity')) <= now() + interval '3 days'),
            'pending_payments', (select count(*) from public.payment_requests where status = 'pending'),
            'support_unread', (select coalesce(sum(admin_unread), 0) from public.support_threads),
            'support_open', (select count(*) from public.support_threads where admin_unread > 0),
            'learning_waiting', (select count(*) from public.lexicon_proposals where status = 'awaiting_approval'),
            'month_approved', (select count(*) from public.payment_requests where status = 'approved' and reviewed_at >= v_month),
            'month_revenue', coalesce((select jsonb_object_agg(currency, total) from (
                select currency, sum(amount_minor) as total from public.payment_requests
                where status = 'approved' and reviewed_at >= v_month group by currency) s), '{}'::jsonb),
            'month_codes', (select count(*) from public.activation_codes where redeemed_at >= v_month))
    );
end $$;
revoke all on function public.admin_home() from public, anon;
grant execute on function public.admin_home() to authenticated;

create or replace function public.admin_driver_detail(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    d public.drivers%rowtype;
    v_row record;
    v_email text;
begin
    perform public.require_admin();
    select * into d from public.drivers where id = p_driver;
    if not found then raise exception 'driver_not_found' using errcode = 'P0002'; end if;
    select * into v_row from private.admin_driver_rows() r where r.id = p_driver;
    select u.email into v_email from auth.users u where u.id = p_driver;

    return jsonb_build_object(
        'account', jsonb_build_object(
            'id', d.id, 'full_name', d.full_name, 'phone', d.phone, 'email', v_email,
            'status', d.status, 'note', d.note, 'created_at', d.created_at,
            'device_id', d.device_id, 'device_bound_at', d.device_bound_at,
            'referral_code', d.referral_code, 'max_active_zones', d.max_active_zones),
        'plan', jsonb_build_object(
            'state', v_row.plan, 'trial_until', d.trial_until, 'pro_until', d.pro_until,
            'codes', coalesce((select jsonb_agg(jsonb_build_object('code', c.code, 'days', c.days, 'batch', c.batch, 'redeemed_at', c.redeemed_at)
                                                order by c.redeemed_at desc)
                               from public.activation_codes c where c.redeemed_by = d.id), '[]'::jsonb)),
        'live', jsonb_build_object(
            'state', v_row.live, 'heartbeat_at', v_row.heartbeat_at, 'issue', v_row.issue,
            'last_seen', v_row.last_seen, 'licence_check_at', d.last_seen_at,
            'version_code', d.app_version, 'version_name', v_row.version_name,
            'flags', (select e.detail from public.offer_telemetry_events e
                      where e.ingested_by = d.id and e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=[01](,|$)' order by e.received_at desc limit 1),
            'device', (select e.detail from public.offer_telemetry_events e
                       where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code is distinct from 'conditions'
                       order by e.received_at desc limit 1),
            -- Which of the driver's conditions are on, flags only (ConditionFlags), so a rejection is explained without asking.
            'conditions', (select jsonb_build_object('flags', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                           where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
                           order by e.received_at desc limit 1),
            'android_api', (select e.android_api from public.offer_telemetry_events e
                            where e.ingested_by = d.id order by e.received_at desc limit 1),
            'ride_app_version', (select e.target_app_version from public.offer_telemetry_events e
                                 where e.ingested_by = d.id and e.target_app_version is not null order by e.received_at desc limit 1)),
        'activity', jsonb_build_object(
            'day', private.driver_activity(d.id, interval '24 hours'),
            'week', private.driver_activity(d.id, interval '7 days'),
            -- A current app appends the side, distance and fare source to the reason ("failed_price.p-lo-25-cur"):
            -- the reasons list groups by the plain reason, the insight keeps the detail for the verdict.
            'reject_reasons', coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'count', total) order by total desc)
                                        from (select split_part(reason_code, '.', 1) reason, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '7 days'
                                                and reason_code is not null
                                              group by 1 order by sum(event_count) desc limit 5) r), '[]'::jsonb),
            -- The same reasons over the last 24 hours, beside the week (owner, 2026-11-08).
            'reject_reasons_day', coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'count', total) order by total desc)
                                        from (select split_part(reason_code, '.', 1) reason, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '24 hours'
                                                and reason_code is not null
                                              group by 1 order by sum(event_count) desc limit 5) r), '[]'::jsonb),
            'reject_insight', coalesce((select jsonb_agg(jsonb_build_object('reason', reason_code, 'count', total) order by total desc)
                                        from (select reason_code, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '7 days'
                                                and reason_code like 'failed\_%.%'
                                              group by 1 order by 2 desc limit 40) r), '[]'::jsonb)),
        'referrals', jsonb_build_object(
            'referred_by', (select jsonb_build_object('id', r.id, 'full_name', r.full_name) from public.drivers r where r.id = d.referred_by),
            'invited', (select count(*) from public.referral_claims where referrer_id = d.id),
            'rewarded', (select count(*) from public.referral_claims where referrer_id = d.id and status = 'rewarded')),
        'support', (select jsonb_build_object('status', t.status, 'admin_unread', t.admin_unread, 'last_message_at', t.last_message_at,
                                              'messages', (select count(*) from public.support_messages m where m.driver_id = t.driver_id))
                    from public.support_threads t where t.driver_id = d.id),
        'notifications_30d', (select count(*) from public.driver_notifications n
                              where n.driver_id = d.id and n.created_at >= now() - interval '30 days'));
end $$;
revoke all on function public.admin_driver_detail(uuid) from public, anon;
grant execute on function public.admin_driver_detail(uuid) to authenticated;
