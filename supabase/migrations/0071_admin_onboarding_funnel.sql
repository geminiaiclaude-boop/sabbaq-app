-- 0071: the new driver's journey (owner, 2026-11-09, UX review): of the accounts created in the period, how many
-- reached each step from sign-up to the first confirmed accept, where the others stopped, and how long the first
-- accept took. Read from the accounts and the telemetry the phones already send; no new data leaves a phone.

create or replace function public.admin_onboarding_funnel(p_days int default 30) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_days int := least(greatest(coalesce(p_days, 30), 1), 60);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return (
        with cohort as materialized (
            select d.id, d.created_at, (d.trial_until is not null or d.pro_until is not null) as access
            from public.drivers d
            where d.created_at >= v_since and not exists (select 1 from public.admins a where a.user_id = d.id)),
        ev as materialized (
            select e.ingested_by,
                   bool_or(e.stage = 'HEARTBEAT') as app_on,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=1(,|$)') as monitoring,
                   bool_or(e.stage = 'OFFER_DETECTED' and e.reason_code = 'new_offer') as saw_offer,
                   min(e.received_at) filter (where e.stage = 'CONFIRMATION_CONFIRMED') as first_accept
            from public.offer_telemetry_events e
            where e.received_at >= v_since and e.ingested_by in (select id from cohort)
            group by e.ingested_by),
        j as (
            select c.id, c.created_at, c.access, coalesce(ev.app_on, false) app_on, coalesce(ev.monitoring, false) monitoring,
                   coalesce(ev.saw_offer, false) saw_offer, ev.first_accept
            from cohort c left join ev on ev.ingested_by = c.id)
        select jsonb_build_object(
            'days', v_days,
            'signed_up', count(*),
            'access', count(*) filter (where access),
            'app_on', count(*) filter (where access and app_on),
            'monitoring', count(*) filter (where access and app_on and monitoring),
            'saw_offer', count(*) filter (where access and app_on and monitoring and saw_offer),
            'accepted', count(*) filter (where access and app_on and monitoring and saw_offer and first_accept is not null),
            'median_hours_to_accept', round((percentile_cont(0.5) within group (order by extract(epoch from first_accept - created_at) / 3600.0)
                filter (where first_accept is not null))::numeric, 1))
        from j);
end $$;
revoke all on function public.admin_onboarding_funnel(int) from public, anon;
grant execute on function public.admin_onboarding_funnel(int) to authenticated;
