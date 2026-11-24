-- 0116: «مهمة مجدولة متوقفة» was sent for jobs that were running fine (owner 2026-11-21: «حلل معني اخر اشعارين»).
--
-- 0111's cron_watch read each job's newest run, and a run still in progress has no end_time, so it counted as
-- stopped: cron_watch reported itself («cron_watch · running») and, when its 6-hourly tick fell on the same minute
-- as the 10-minute guard, the guard too («engine_policy_guard · running»). Production: 180 of 180 guard runs and 5
-- of 5 watch runs succeeded in the 30 hours before.
-- Now a run in progress counts only when it has been running for over an hour (stuck); otherwise the newest finished
-- run is judged. A job with no run at all is reported only for a schedule that should have run within the hour, so a
-- daily job added today is not reported before its first time. cron_watch never judges itself.

-- The jobs to report, apart from the sending, so the rule is tested without pg_cron (supabase/tests/cron_watch_test.sql
-- builds cron.job and cron.job_run_details of its own).
create or replace function private.cron_stopped_jobs()
returns table (jobname text, status text, start_time timestamptz, end_time timestamptz, msg text)
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    return query
        select j.jobname::text, l.status::text, l.start_time, l.end_time, left(coalesce(l.return_message, ''), 160)::text
        from cron.job j
        left join lateral (select d.status, d.start_time, d.end_time, d.return_message from cron.job_run_details d
                           where d.jobid = j.jobid
                             and not (d.end_time is null and d.start_time > now() - interval '1 hour')
                           order by d.start_time desc limit 1) l on true
        where j.active
          and j.jobname <> 'cron_watch'
          and (l.status = 'failed'
               or (l.start_time is not null and l.end_time is null)
               or (l.start_time is null and (j.schedule like '*/%' or j.schedule like '* %'))
               or l.end_time < now() - case when j.schedule like '*/%' or j.schedule like '* %' then interval '1 hour'
                                            when j.schedule ~ '^[0-9,]+ \* ' then interval '3 hours' else interval '2 days' end);
end $$;
revoke all on function private.cron_stopped_jobs() from public, anon, authenticated;

create or replace function private.cron_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_told integer := 0;
begin
    if not exists (select 1 from pg_extension where extname = 'pg_cron') then return 'no_cron'; end if;
    delete from cron.job_run_details where end_time < now() - interval '14 days';
    for r in
        select s.* from private.cron_stopped_jobs() s
        where not exists (select 1 from public.driver_notifications n
                          where n.title = 'مهمة مجدولة متوقفة: ' || s.jobname and n.created_at > now() - interval '1 day')
    loop
        perform private.engine_policy_tell('مهمة مجدولة متوقفة: ' || r.jobname,
            format('آخر تشغيل: %s · %s. %s',
                   coalesce(r.end_time::timestamp(0)::text, case when r.start_time is null then 'لم تعمل'
                                                                 else 'بدأ ' || r.start_time::timestamp(0)::text || ' ولم ينتهِ' end),
                   coalesce(r.status, '—'), r.msg), 'warning');
        v_told := v_told + 1;
    end loop;
    return 'told:' || v_told;
end $$;
revoke all on function private.cron_watch() from public, anon, authenticated;
