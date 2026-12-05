-- 0215: 0214 withdrawn (owner 2026-12-04: «هل عمل على عد الخادم فقط لليعرض قيم وهميه»). Its rule turned a «disappeared»
-- tap whose trip followed into an accept, but 22 of its 27 rows were the same offer tapped twice, the second tap already
-- confirmed by the phone: one accept counted twice. The real cause was a first tap on a button Jeeny had not enabled yet
-- (fixed in the reader: JeenyScreenReader.acceptNotReady, RideApps). Applied on production by hand the same day (the rows
-- restored, the job and the function removed); this file keeps every database the same.

do $$
begin
    if exists (select 1 from pg_namespace where nspname = 'cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'late_trip_inferred';
    end if;
end $$;

update public.offer_telemetry_events set stage = 'CONFIRMATION_TIMEOUT', reason_code = 'offer_disappeared_after_click'
where reason_code = 'late_trip_inferred';

drop function if exists private.late_trip_inferred(interval);
