-- 0116: a job still running is not «stopped»; a stuck, failed, late or never-run frequent job is.
\set ON_ERROR_STOP on
reset role;
create or replace function pg_temp.expect_cw(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        raise notice 'pg_cron present: cron_watch_test skipped (it builds its own cron tables)';
        return;
    end if;
    create schema if not exists cron;
    create table if not exists cron.job (jobid bigint primary key, jobname text, schedule text, active boolean default true);
    create table if not exists cron.job_run_details (jobid bigint, status text, start_time timestamptz, end_time timestamptz, return_message text);
    insert into cron.job values (1, 'guard_running_now', '*/10 * * * *'), (2, 'cron_watch', '40 */6 * * *'),
        (3, 'stuck', '*/10 * * * *'), (4, 'failed_one', '*/10 * * * *'), (5, 'late', '*/10 * * * *'),
        (6, 'daily_new', '20 3 * * *'), (7, 'frequent_never', '*/5 * * * *'), (8, 'daily_old_never', '30 3 * * *'),
        (9, 'weeks_old', '*/10 * * * *');
    -- The scheduler has run for weeks, as in production (0167: the old rule flagged every new daily job then).
    insert into private.cron_jobs_seen (jobname, first_seen) values ('frequent_never', now() - interval '3 hours'),
        ('daily_old_never', now() - interval '3 days') on conflict (jobname) do update set first_seen = excluded.first_seen;
    insert into cron.job_run_details values
        (1, 'succeeded', now() - interval '10 minutes', now() - interval '10 minutes' + interval '1 second', ''),
        (1, 'running', now() - interval '2 seconds', null, ''),
        (2, 'running', now() - interval '1 second', null, ''),
        (3, 'running', now() - interval '2 hours', null, ''),
        (4, 'failed', now() - interval '5 minutes', now() - interval '5 minutes', 'boom'),
        (5, 'succeeded', now() - interval '3 hours', now() - interval '3 hours', ''),
        (9, 'succeeded', now() - interval '20 days', now() - interval '20 days', ''),
        (9, 'succeeded', now() - interval '5 minutes', now() - interval '5 minutes', '');
end $$;

do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then return; end if;
    perform pg_temp.expect_cw(not exists (select 1 from private.cron_stopped_jobs() where jobname = 'guard_running_now'),
        'a job running right now is judged by its last finished run (the 2026-11-20 false alarm)');
    perform pg_temp.expect_cw(not exists (select 1 from private.cron_stopped_jobs() where jobname = 'cron_watch'),
        'cron_watch never reports itself');
    perform pg_temp.expect_cw(exists (select 1 from private.cron_stopped_jobs() where jobname = 'stuck'), 'a run stuck for over an hour');
    perform pg_temp.expect_cw(exists (select 1 from private.cron_stopped_jobs() where jobname = 'failed_one'), 'a failed run');
    perform pg_temp.expect_cw(exists (select 1 from private.cron_stopped_jobs() where jobname = 'late'), 'a frequent job silent for hours');
    perform pg_temp.expect_cw(not exists (select 1 from private.cron_stopped_jobs() where jobname = 'daily_new'),
        'a daily job added today is not reported before its first run');
    perform pg_temp.expect_cw(exists (select 1 from private.cron_stopped_jobs() where jobname = 'frequent_never'),
        'a frequent job that never ran');
    perform pg_temp.expect_cw(exists (select 1 from private.cron_stopped_jobs() where jobname = 'daily_old_never'),
        'a daily job seen three days ago that never ran');
    perform private.cron_watch();
    perform pg_temp.expect_cw(not exists (select 1 from private.cron_stopped_jobs() where jobname = 'daily_new'),
        'a daily job first seen now is not stopped, even with the scheduler weeks old');
    delete from private.cron_jobs_seen;
    delete from public.driver_notifications where title like 'مهمة مجدولة متوقفة: %';
    drop table cron.job_run_details; drop table cron.job;
end $$;
