-- 0067 (owner, 2026-11-09): «database and server statistics in the administration», so the administration watches the
-- server that runs the app: database size and the plan's limit, file storage per bucket, connections, cache, the largest
-- tables, every scheduled job's last run and failures, the push queue and the telemetry clean-up. Read-only; admins only.
-- The limits are the Supabase free plan's (500 MB database, 1 GB files); a paid plan raises them.
create or replace function public.admin_server_health() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_cron jsonb := '[]'::jsonb; v_storage jsonb := '[]'::jsonb;
begin
    perform public.require_admin();
    begin
        select coalesce(jsonb_agg(j order by j.failed_24h desc, j.name), '[]'::jsonb) into v_cron from (
            select jb.jobname name, jb.schedule, jb.active,
                   (select max(d.start_time) from cron.job_run_details d where d.jobid = jb.jobid) last_run,
                   (select d.status from cron.job_run_details d where d.jobid = jb.jobid order by d.start_time desc limit 1) last_status,
                   (select count(*) from cron.job_run_details d where d.jobid = jb.jobid and d.status = 'failed'
                      and d.start_time > now() - interval '24 hours') failed_24h,
                   (select left(d.return_message, 160) from cron.job_run_details d where d.jobid = jb.jobid and d.status = 'failed'
                      order by d.start_time desc limit 1) last_error
            from cron.job jb) j;
    exception when others then v_cron := '[]'::jsonb;
    end;
    begin
        execute $s$select coalesce(jsonb_agg(b order by b.bytes desc), '[]'::jsonb) from (
            select bucket_id bucket, count(*) files, coalesce(sum((metadata ->> 'size')::bigint), 0) bytes
            from storage.objects group by 1) b$s$ into v_storage;
    exception when others then v_storage := '[]'::jsonb;
    end;
    return jsonb_build_object(
        'at', now(),
        'db_bytes', pg_database_size(current_database()),
        'db_limit_bytes', 500 * 1024 * 1024,
        'storage', v_storage,
        'storage_limit_bytes', 1024 * 1024 * 1024,
        'connections', (select count(*) from pg_stat_activity),
        'max_connections', current_setting('max_connections')::int,
        'cache_hit_pct', (select round(100.0 * sum(blks_hit) / nullif(sum(blks_hit + blks_read), 0), 1)
                          from pg_stat_database where datname = current_database()),
        'tables', coalesce((select jsonb_agg(t order by t.bytes desc) from (
            select c.relname name, pg_total_relation_size(c.oid) bytes, s.n_live_tup rows
            from pg_class c join pg_namespace n on n.oid = c.relnamespace
            left join pg_stat_user_tables s on s.relid = c.oid
            where c.relkind = 'r' and n.nspname in ('public', 'private')
            order by pg_total_relation_size(c.oid) desc limit 8) t), '[]'::jsonb),
        'cron', v_cron,
        'push', jsonb_build_object(
            'waiting', (select count(*) from public.push_queue where sent_at is null and created_at > now() - interval '1 hour'),
            'stuck', (select count(*) from public.push_queue where sent_at is null and created_at between now() - interval '1 hour' and now() - interval '5 minutes'),
            'sent_24h', (select count(*) from public.push_queue where sent_at > now() - interval '24 hours')),
        'telemetry', jsonb_build_object(
            'rows', (select count(*) from public.offer_telemetry_events),
            'rows_24h', (select count(*) from public.offer_telemetry_events where received_at > now() - interval '24 hours'),
            'oldest', (select min(received_at) from public.offer_telemetry_events)),
        'accounts', (select count(*) from auth.users),
        'sessions', (select count(*) from auth.sessions));
end $$;
revoke all on function public.admin_server_health() from public, anon;
grant execute on function public.admin_server_health() to authenticated;
