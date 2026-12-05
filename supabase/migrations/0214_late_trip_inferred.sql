-- 0214: a tap the phone judged «disappeared» and whose trip came a moment later is an accept (owner 2026-12-04: «لماذا
-- نسبة القبول حوالى ٧٠٪»).
--
-- 14 days of fleet telemetry: 151 taps ended «offer_disappeared_after_click». In 29 of them Jeeny's trip screen came a
-- median 2.5 s after the verdict, with no trip before the tap and no other offer or tap between: the tap took. The
-- published builds lose the late confirmation (OfferFlow) because the tapped card, read in part while it leaves the
-- screen, erased the verdict as «another offer» (fixed in the code since). Every acceptance statistic, the policy guard
-- and the self-repair counted these accepts as failures.
--
-- Such a row becomes CONFIRMATION_CONFIRMED «late_trip_inferred» when all of these hold, on the phone's own telemetry:
-- Jeeny; the same phone shows a trip screen («active_ride…»/«trip_screen…») within 30 s of the verdict; no other offer
-- («new_offer») and no other tap (CLICK_RESULT) between the verdict and that trip; no trip screen in the three minutes
-- before the tap (a trip already running would prove nothing). The tap's own row and the phone's reports are untouched.

create or replace function private.late_trip_inferred(p_since interval default interval '2 days') returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_n integer;
begin
    with gone as (
        select e.event_id, e.ingested_by u, e.occurred_at at,
               (select max(c.occurred_at) from public.offer_telemetry_events c
                where c.ingested_by = e.ingested_by and c.stage = 'CLICK_RESULT'
                  and c.occurred_at between e.occurred_at - interval '30 seconds' and e.occurred_at) tap_at,
               (select min(t.occurred_at) from public.offer_telemetry_events t
                where t.ingested_by = e.ingested_by and t.occurred_at > e.occurred_at
                  and t.occurred_at <= e.occurred_at + interval '30 seconds'
                  and (t.reason_code like 'active_ride%' or t.reason_code like 'trip_screen%')) trip_at
        from public.offer_telemetry_events e
        where e.stage = 'CONFIRMATION_TIMEOUT' and e.reason_code = 'offer_disappeared_after_click' and e.provider = 'jeeny'
          and e.ingested_by is not null and e.occurred_at > now() - p_since
    ), taken as (
        select g.event_id from gone g
        where g.trip_at is not null and g.tap_at is not null
          and not exists (select 1 from public.offer_telemetry_events x
                          where x.ingested_by = g.u and x.occurred_at > g.at and x.occurred_at < g.trip_at
                            and (x.reason_code = 'new_offer' or x.stage = 'CLICK_RESULT'))
          and not exists (select 1 from public.offer_telemetry_events b
                          where b.ingested_by = g.u and b.occurred_at between g.tap_at - interval '3 minutes' and g.tap_at
                            and (b.reason_code like 'active_ride%' or b.reason_code like 'trip_screen%'))
    )
    update public.offer_telemetry_events e set stage = 'CONFIRMATION_CONFIRMED', reason_code = 'late_trip_inferred'
    from taken where e.event_id = taken.event_id;
    get diagnostics v_n = row_count;
    return v_n;
end $$;
revoke all on function private.late_trip_inferred(interval) from public, anon, authenticated;

-- The phones upload in batches: the trip may arrive minutes after the verdict, so the rows are settled every 10 minutes.
do $$
begin
    if exists (select 1 from pg_namespace where nspname = 'cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'late_trip_inferred';
        perform cron.schedule('late_trip_inferred', '*/10 * * * *', 'select private.late_trip_inferred()');
    end if;
end $$;

-- The rows already received (telemetry is kept 30 days).
select private.late_trip_inferred(interval '30 days');
