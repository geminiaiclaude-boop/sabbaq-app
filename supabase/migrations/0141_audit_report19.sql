-- Audit 19 (the administration: drivers, support and communications).
-- H-02: the journeys page showed the newest 1000 drivers of a scope without saying so, and its percentages read as the
-- whole scope's; the answer now carries the scope's own size and the cap (the page says when the list is the newest 1000).

create or replace function public.admin_driver_journeys(p_scope text default 'new', p_days int default 30) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_scope text := coalesce(p_scope, 'new');
    v_days int := least(greatest(coalesce(p_days, 30), 1), 60);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    perform public.require_admin();
    if v_scope not in ('new', 'active') then return jsonb_build_object('ok', false, 'error', 'bad_scope'); end if;
    return (
        with cohort as materialized (
            select d.id, d.full_name, d.phone, d.created_at, d.status::text status,
                   private.plan_state(d.trial_until, d.pro_until) plan,
                   (d.trial_until is not null or d.pro_until is not null) as access,
                   case when v_scope = 'new' then v_since else d.created_at end since
            from public.drivers d
            where not exists (select 1 from public.admins a where a.user_id = d.id)
              and case when v_scope = 'new' then d.created_at >= v_since
                       else d.status = 'active' and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial') end
            order by d.created_at desc
            limit 1000),
        ev as materialized (
            select e.ingested_by,
                   bool_or(e.stage = 'HEARTBEAT') as app_on,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)dis=1') as disclosure,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)a11y=1') as a11y,
                   bool_or(e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
                           and e.detail ~ '(^|,)(pr|tm|inc|exc|zi|ze|sd|pay)=[1-9]') as conditions,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=1(,|$)') as monitoring,
                   bool_or(e.stage = 'OFFER_DETECTED' and e.reason_code = 'new_offer') as saw_offer,
                   min(e.received_at) filter (where e.stage = 'CONFIRMATION_CONFIRMED') as first_accept,
                   bool_or(e.stage = 'CONFIRMATION_CONFIRMED' and e.received_at > now() - interval '3 days') as continuing,
                   max(e.received_at) filter (where e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%') as last_seen
            from public.offer_telemetry_events e
            join cohort c on c.id = e.ingested_by and e.received_at >= c.since
            group by e.ingested_by),
        last_hb as materialized (
            select distinct on (e.ingested_by) e.ingested_by, e.detail
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%'
            order by e.ingested_by, e.received_at desc),
        last_cond as materialized (
            select distinct on (e.ingested_by) e.ingested_by, e.detail
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
            order by e.ingested_by, e.received_at desc),
        recent as materialized (
            select e.ingested_by,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=1') act30,
                   bool_or(e.stage = 'OFFER_DETECTED' and e.received_at > now() - interval '3 days') offers3,
                   bool_or(e.stage = 'CONFIRMATION_CONFIRMED' and e.received_at > now() - interval '3 days') confirmed3
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.received_at > now() - interval '30 days' and e.stage in ('HEARTBEAT', 'OFFER_DETECTED', 'CONFIRMATION_CONFIRMED')
            group by e.ingested_by),
        ct as (
            select distinct on (k.driver_id) k.driver_id, k.created_at, k.channel, k.step,
                   count(*) over (partition by k.driver_id) cnt
            from public.driver_journey_contacts k
            where k.driver_id in (select id from cohort)
            order by k.driver_id, k.created_at desc)
        select jsonb_build_object(
            'ok', true, 'scope', v_scope, 'days', v_days,
            'cohort_total', (select count(*) from public.drivers d
            where not exists (select 1 from public.admins a where a.user_id = d.id)
              and case when v_scope = 'new' then d.created_at >= v_since
                       else d.status = 'active' and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial') end),
            'cohort_cap', 1000,
            'median_hours_to_accept', round((percentile_cont(0.5) within group (
                order by extract(epoch from ev.first_accept - c.created_at) / 3600.0)
                filter (where ev.first_accept >= c.created_at))::numeric, 1),
            'drivers', coalesce(jsonb_agg(jsonb_build_object(
                    'id', c.id, 'full_name', c.full_name, 'phone', c.phone, 'created_at', c.created_at,
                    'status', c.status, 'plan', c.plan,
                    'access', c.access,
                    'app_on', coalesce(ev.app_on, false),
                    -- «Start» needs the explanation, a condition and accessibility; reading an offer needs accessibility.
                    'disclosure', coalesce(ev.disclosure or ev.monitoring, false),
                    'a11y', coalesce(ev.a11y or ev.monitoring or ev.saw_offer, false),
                    'conditions', coalesce(ev.conditions or ev.monitoring, false),
                    'monitoring', coalesce(ev.monitoring, false),
                    'saw_offer', coalesce(ev.saw_offer, false),
                    'first_accept', ev.first_accept,
                    'continuing', coalesce(ev.continuing, false),
                    'last_seen', ev.last_seen,
                    'step', private.journey_step_of(c.plan, lh.detail, lc.detail, rc.act30, rc.offers3, rc.confirmed3),
                    'contact_at', ct.created_at, 'contact_channel', ct.channel, 'contact_step', ct.step,
                    'contacts', coalesce(ct.cnt, 0))
                order by c.created_at desc), '[]'::jsonb))
        from cohort c left join ev on ev.ingested_by = c.id left join ct on ct.driver_id = c.id
             left join last_hb lh on lh.ingested_by = c.id left join last_cond lc on lc.ingested_by = c.id
             left join recent rc on rc.ingested_by = c.id);
end $$;
revoke all on function public.admin_driver_journeys(text, int) from public, anon;
grant execute on function public.admin_driver_journeys(text, int) to authenticated;
