-- 0086: the drivers who installed Sabbaq but are not accepting, and the step each one stopped at, so the administration
-- can call them at any time (owner, 2026-11-13: of 23 new drivers in 30 days, 9 stopped before Accessibility). Read from
-- what the phones already send (the heartbeat's flags, the conditions report, offers seen, accepts confirmed): an
-- active account that joined in the period or has a running trial or subscription, with no confirmed accept in three
-- days. The first missing step names the driver's place; nothing new is sent from the phone.

create or replace function public.admin_stuck_drivers(p_days integer default 30) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_days int := least(greatest(coalesce(p_days, 30), 1), 90);
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(to_jsonb(s) order by s.step_order, s.created_at desc) from (
        select d.id, d.full_name, d.phone, d.created_at, private.plan_state(d.trial_until, d.pro_until) plan,
               hb.received_at last_seen,
               case
                   when hb.detail is null then 'no_report'
                   when hb.detail !~ '(^|,)dis=1' then 'no_disclosure'
                   when hb.detail !~ '(^|,)a11y=1' then 'a11y_off'
                   when private.plan_state(d.trial_until, d.pro_until) not in ('subscribed', 'trial') then 'no_access'
                   when cond.detail is not null and cond.detail !~ '(^|,)(pr|tm|inc|exc|zi|ze|sd|pay)=[1-9]' then 'no_conditions'
                   when not exists (select 1 from public.offer_telemetry_events x where x.ingested_by = d.id and x.stage = 'HEARTBEAT'
                                    and x.detail ~ '(^|,)act=1' and x.received_at > now() - make_interval(days => v_days)) then 'not_started'
                   when hb.detail !~ '(^|,)act=1' then 'stopped'
                   when not exists (select 1 from public.offer_telemetry_events x where x.ingested_by = d.id and x.stage = 'OFFER_DETECTED'
                                    and x.received_at > now() - interval '3 days') then 'no_offers'
                   else 'no_accept'
               end step,
               case
                   when hb.detail is null then 1
                   when hb.detail !~ '(^|,)dis=1' then 2
                   when hb.detail !~ '(^|,)a11y=1' then 3
                   when private.plan_state(d.trial_until, d.pro_until) not in ('subscribed', 'trial') then 4
                   else 5
               end step_order
        from public.drivers d
        left join lateral (select e.detail, e.received_at from public.offer_telemetry_events e
                           where e.ingested_by = d.id and e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%'
                           order by e.received_at desc limit 1) hb on true
        left join lateral (select e.detail from public.offer_telemetry_events e
                           where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
                           order by e.received_at desc limit 1) cond on true
        where d.status = 'active'
          and not exists (select 1 from public.admins a where a.user_id = d.id)
          and (d.created_at > now() - make_interval(days => v_days)
               or private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial'))
          and not exists (select 1 from public.offer_telemetry_events x where x.ingested_by = d.id
                          and x.stage = 'CONFIRMATION_CONFIRMED' and x.received_at > now() - interval '3 days')
        limit 300) s), '[]'::jsonb);
end $$;
revoke all on function public.admin_stuck_drivers(integer) from public, anon;
grant execute on function public.admin_stuck_drivers(integer) to authenticated;

-- The page replaces the daily «a driver's Sabbaq is stopped» notification to the administrators (0077; owner,
-- 2026-11-13: «اوقف أشعار الإدارة … وابقي في الصفحة فقط»): its job no longer runs. The function stays for a later need.
do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'paused_drivers_watch';
    end if;
end $$;
