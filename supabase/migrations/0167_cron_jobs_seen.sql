-- Owner 2026-12-01: «مهمة مجدولة متوقفة» came for every daily job just added (ready_zones_expire, road_alerts_purge,
-- avoid_suggestions_purge, storage_sweep…) before its first scheduled hour: a job that never ran was judged by the
-- scheduler's age (two days), which was always true. Each job is now judged from when cron_watch first saw it, by its
-- own period; the jobs already there are seen from now.
create table if not exists private.cron_jobs_seen (
    jobname text primary key,
    first_seen timestamptz not null default now()
);
alter table private.cron_jobs_seen enable row level security;
revoke all on private.cron_jobs_seen from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        insert into private.cron_jobs_seen (jobname) select jobname from cron.job where jobname is not null on conflict (jobname) do nothing;
    end if;
end $$;

create or replace function private.cron_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_told integer := 0;
begin
    if not exists (select 1 from pg_extension where extname = 'pg_cron') then return 'no_cron'; end if;
    -- One pass: each job's newest run stays, older ones go after 14 days, a run that never ended too (audit 16 4.5).
    delete from cron.job_run_details d
    where coalesce(d.end_time, d.start_time) < now() - interval '14 days'
      and d.runid not in (select distinct on (l.jobid) l.runid from cron.job_run_details l order by l.jobid, l.start_time desc nulls last);
    -- Each job is known from the first pass that sees it: a job that never ran is judged from then, not from the
    -- scheduler's own age (owner 2026-12-01: every new daily job was «stopped» before its first hour came).
    insert into private.cron_jobs_seen (jobname) select j.jobname from cron.job j where j.jobname is not null
    on conflict (jobname) do nothing;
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
               -- A job that never ran, once a whole period has passed since it was first seen (one hour for a job of every
               -- few minutes, three for an hourly one, two days for a daily one); a job not seen yet is too new to judge.
               or (l.start_time is null and coalesce((select k.first_seen from private.cron_jobs_seen k where k.jobname = j.jobname), now())
                   < now() - case when j.schedule like '*/%' or j.schedule like '* %' then interval '1 hour'
                                  when j.schedule ~ '^[0-9,]+ \* ' then interval '3 hours' else interval '2 days' end)
               or l.end_time < now() - case when j.schedule like '*/%' or j.schedule like '* %' then interval '1 hour'
                                            when j.schedule ~ '^[0-9,]+ \* ' then interval '3 hours' else interval '2 days' end);
end $$;
revoke all on function private.cron_watch() from public, anon, authenticated;
revoke all on function private.cron_stopped_jobs() from public, anon, authenticated;
