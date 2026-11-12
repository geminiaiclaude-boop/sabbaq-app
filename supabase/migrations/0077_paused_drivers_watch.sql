-- 0077: the administration hears of a driver whose Sabbaq has been stopped for hours while offers keep coming
-- (2026-11-12: a driver's start from the floating button failed three times, then 25 661 offers reached a stopped
-- Sabbaq in a day and nobody knew). Every 30 minutes: an active driver with a running trial or subscription whose
-- phone blocked at least 30 ride-app events as «monitoring stopped» in the last 3 hours, and tapped nothing, is named
-- once a day in every administrator's notifications, with the stop's cause when the phone sent one.

create table if not exists private.paused_watch_log (
    driver_id uuid not null references public.drivers (id) on delete cascade,
    at        timestamptz not null default now(),
    blocked   bigint not null,
    cause     text
);
create index if not exists paused_watch_log_driver_at on private.paused_watch_log (driver_id, at desc);
revoke all on private.paused_watch_log from public, anon, authenticated;

create or replace function private.paused_drivers_watch() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_named integer := 0;
begin
    for r in
        select e.ingested_by driver, d.full_name, sum(e.event_count) blocked,
               (select x.reason_code from public.offer_telemetry_events x
                 where x.ingested_by = e.ingested_by and x.stage = 'PAUSED' and x.reason_code like 'monitoring\_off:%'
                   and x.received_at > now() - interval '2 days'
                 order by x.received_at desc limit 1) cause
        from public.offer_telemetry_events e
        join public.drivers d on d.id = e.ingested_by
        where e.received_at > now() - interval '3 hours'
          and e.stage = 'GATE_BLOCKED' and e.reason_code = 'service_paused'
          and d.status = 'active'
          and greatest(coalesce(d.trial_until, '-infinity'), coalesce(d.pro_until, '-infinity')) > now()
          and not exists (select 1 from public.offer_telemetry_events t
                          where t.ingested_by = e.ingested_by and t.received_at > now() - interval '3 hours'
                            and t.stage = 'CLICK_RESULT')
          and not exists (select 1 from private.paused_watch_log l where l.driver_id = e.ingested_by and l.at > now() - interval '24 hours')
        group by e.ingested_by, d.full_name
        having sum(e.event_count) >= 30
    loop
        insert into private.paused_watch_log (driver_id, blocked, cause) values (r.driver, r.blocked, r.cause);
        perform private.autoheal_notify('سائق سبّاق عنده متوقف منذ ساعات',
            format('%s: وصل %s حدثًا من تطبيق الرحلات خلال 3 ساعات وسبّاق متوقف عنده، فلم يقبل أي طلب.%s اتصل به ليشغّل المتابعة من الزر العائم.',
                   coalesce(nullif(btrim(r.full_name), ''), 'سائق'), r.blocked,
                   case when r.cause like 'monitoring_off:bubble_fail.%' then ' آخر محاولة تشغيل من الزر العائم فشلت (' || substr(r.cause, 28) || ').'
                        when r.cause is not null then ' سبب التوقف: ' || substr(r.cause, 16) || '.'
                        else '' end),
            'warning');
        v_named := v_named + 1;
    end loop;
    return v_named;
end $$;
revoke all on function private.paused_drivers_watch() from public, anon, authenticated;

do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'paused_drivers_watch';
        perform cron.schedule('paused_drivers_watch', '*/30 * * * *', 'select private.paused_drivers_watch()');
    end if;
end $$;
