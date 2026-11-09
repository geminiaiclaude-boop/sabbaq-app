-- 0059 (owner, 2026-11-09):
-- 1. «Which side to focus on»: how many drivers have Jeeny, Bolt and Petra (DEVICE_INFO ride_apps, sent every 6 hours by
--    the phone: j/b/p = 1 readable, 2 installed where Sabbaq cannot read it, 0 not installed), how many see offers and get
--    accepts on each, and how many of them pay. Phones that do not report yet are counted from what they did.
-- 2. The driver page shows the country (from the phone number) and the city and zone state the phone reports
--    (DEVICE_INFO region: the city map pack's id, never coordinates), so support can answer zone and place problems.
--    'device' now reads only the device report (mf=): any other DEVICE_INFO reason used to replace it.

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
            'referral_code', d.referral_code, 'max_active_zones', d.max_active_zones,
            -- The country the zones follow (0017): from the phone number; no phone (Google sign-in) is the default, SA.
            'country', private.zone_country(d.phone),
            'country_source', case when regexp_replace(coalesce(d.phone, ''), '[^0-9]', '', 'g') = '' then 'default' else 'phone' end),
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
            -- Only the device report itself (periodic, it carries mf=): conditions, setup, ride apps and region are other DEVICE_INFO reasons.
            'device', (select e.detail from public.offer_telemetry_events e
                       where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and (e.reason_code = 'periodic' or e.detail like '%mf=%')
                       order by e.received_at desc limit 1),
            -- Where the driver works and how their zones stand (RegionReport), and which ride apps the phone has (RideAppsReport).
            'region', (select jsonb_build_object('detail', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                       where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'region'
                       order by e.received_at desc limit 1),
            'ride_apps', (select jsonb_build_object('detail', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                          where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'ride_apps'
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

create or replace function public.admin_ride_app_stats(p_days int default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_days int := least(greatest(coalesce(p_days, 7), 1), 30);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    perform public.require_admin();
    return (
        with latest as (
            -- Each driver's newest installed-apps report in the period.
            select distinct on (ingested_by) ingested_by, detail
            from public.offer_telemetry_events
            where stage = 'DEVICE_INFO' and reason_code = 'ride_apps' and received_at >= v_since and ingested_by is not null
            order by ingested_by, received_at desc),
        apps as (
            select l.ingested_by, p.provider,
                   coalesce(substring(l.detail from '(?:^|,)' || p.k || '=([012])'), '0') state,
                   substring(l.detail from '(?:^|,)' || p.k || '=1:([a-z0-9.]+)') version
            from latest l cross join (values ('jeeny', 'j'), ('bolt', 'b'), ('petra', 'p')) p(provider, k)),
        used as (
            select provider, ingested_by,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed
            from public.offer_telemetry_events
            where received_at >= v_since and ingested_by is not null and provider in ('jeeny', 'bolt', 'petra')
              and stage in ('OFFER_DETECTED', 'CLICK_RESULT', 'CONFIRMATION_CONFIRMED')
            group by provider, ingested_by),
        paying as (
            select id from public.drivers where pro_until > now()),
        per as (
            select p.provider,
                   (select count(*) from apps a where a.provider = p.provider and a.state = '1') installed,
                   (select count(*) from apps a where a.provider = p.provider and a.state = '2') unreadable,
                   (select count(*) from apps a join paying y on y.id = a.ingested_by where a.provider = p.provider and a.state = '1') installed_paying,
                   (select count(*) from used u where u.provider = p.provider and u.offers > 0) seeing_offers,
                   (select count(*) from used u join paying y on y.id = u.ingested_by where u.provider = p.provider and u.offers > 0) seeing_paying,
                   (select coalesce(sum(u.offers), 0) from used u where u.provider = p.provider) offers,
                   (select coalesce(sum(u.taps), 0) from used u where u.provider = p.provider) taps,
                   (select coalesce(sum(u.confirmed), 0) from used u where u.provider = p.provider) confirmed,
                   (select coalesce(jsonb_agg(v order by v.drivers desc), '[]'::jsonb) from (
                        select a.version, count(*) drivers from apps a where a.provider = p.provider and a.state = '1' and a.version is not null
                        group by a.version order by 2 desc limit 4) v) versions
            from (values ('jeeny'), ('bolt'), ('petra')) p(provider))
        select jsonb_build_object(
            'days', v_days,
            'reporting', (select count(*) from latest),
            'active', (select count(distinct ingested_by) from public.offer_telemetry_events
                       where received_at >= v_since and stage = 'HEARTBEAT' and ingested_by is not null),
            'apps', (select jsonb_agg(to_jsonb(per) order by per.provider) from per),
            -- Drivers with two or three of the apps, for the «one driver, several apps» side.
            'multi', (select count(*) from (select ingested_by from apps where state = '1' group by 1 having count(*) >= 2) m))
    );
end $$;
revoke all on function public.admin_ride_app_stats(int) from public, anon;
grant execute on function public.admin_ride_app_stats(int) to authenticated;
