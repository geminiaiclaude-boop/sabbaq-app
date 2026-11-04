-- 0024: the administration's driver page counted screen reads as offers (2026-11-02).
--
-- OFFER_DETECTED is sent for every frame in which an offer was read, about ten per offer, so a
-- driver page showed «575 offers seen» next to «53 rejected» and «7 matched» for the same day. An
-- offer is now counted once: the app sends OFFER_DETECTED "new_offer" once per distinct offer, and
-- for app versions that do not, the decided offers (rejected + matched, or confirmed when more)
-- are the count. The frames stay available as "frames".
--
-- The page also gets "reject_insight": the 7-day tally of rejections with their side of the limit,
-- distance band and fare source (no fare or limit value ever reaches the server), from which the
-- app tells a normal rejection from a reading problem (RejectionInsight.verdict).

create or replace function private.driver_activity(p_driver uuid, p_window interval) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'offers', greatest(n.new_offers, n.rejected + greatest(n.matched, n.confirmed)),
        'frames', n.frames,
        'matched', n.matched, 'rejected', n.rejected, 'taps', n.taps, 'confirmed', n.confirmed)
    from (
        select coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) new_offers,
               coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0) frames,
               coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0) matched,
               coalesce(sum(event_count) filter (where stage = 'REJECTED'), 0) rejected,
               coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT'), 0) taps,
               coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed
        from public.offer_telemetry_events
        where ingested_by = p_driver and received_at >= now() - p_window) n
$$;
revoke all on function private.driver_activity(uuid, interval) from public, anon, authenticated;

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

-- «Monitoring now» read the newest HEARTBEAT of any kind, but the phone also sends HEARTBEAT
-- "diag:<code>" rows without the device flags: when one of those was newest, a monitoring driver
-- showed «connected, monitoring off» (123 such rows in three days, 2026-11-03). Only the device
-- health heartbeat (with act=) tells the state.
-- One row per driver with everything the table shows; the list, its counts and the page share it.
create or replace function private.admin_driver_rows() returns table (
    id uuid, full_name text, phone text, status text, created_at timestamptz,
    trial_until timestamptz, pro_until timestamptz, plan text,
    device_linked boolean, version_code integer, version_name text,
    heartbeat_at timestamptz, live text, issue text, last_seen timestamptz)
language sql stable security definer set search_path = pg_catalog, public as $$
    select d.id, d.full_name, d.phone, d.status::text, d.created_at,
           d.trial_until, d.pro_until, private.plan_state(d.trial_until, d.pro_until),
           d.device_id is not null, d.app_version, hb.app_version,
           hb.received_at, private.live_state(hb.received_at, hb.detail), hb.reason_code,
           greatest(d.last_seen_at, hb.received_at)
    from public.drivers d
    left join lateral (
        select e.received_at, e.detail, e.reason_code, e.app_version
        from public.offer_telemetry_events e
        where e.ingested_by = d.id and e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=[01](,|$)'
        order by e.received_at desc limit 1
    ) hb on true
$$;
revoke all on function private.admin_driver_rows() from public, anon, authenticated;
