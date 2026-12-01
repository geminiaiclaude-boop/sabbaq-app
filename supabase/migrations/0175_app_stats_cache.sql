-- Owner 2026-12-01: «الإحصائيات» ← 7 أيام and شهر said «تعذر تحميل الإحصائيات». 0174 took the per-row build checks off
-- (7 days ~2.5 s), but a month reads the last 60 days of telemetry (250 000 wide rows) in one request, 7 to 20 seconds
-- depending on the disk, past the 8 seconds a signed-in request may run. The 7-day and month figures are now computed
-- every 15 minutes by the server's own job, which has no such limit, and the panel reads them; «اليوم» and any other
-- period stay live. Without a fresh copy (the job stopped) the panel computes live as before.

-- The two statistics functions as they are, without the administrator check (the job runs with no user): copied from
-- their live definitions, so they never drift from what the panel would compute.
do $$
declare
    d text;
    v_check text := 'if not public.is_admin() then raise exception ''not_admin'' using errcode = ''42501''; end if;';
begin
    d := pg_get_functiondef('public.admin_app_stats_0112(integer,text)'::regprocedure);
    if position(v_check in d) = 0 then raise exception 'admin_app_stats_0112: administrator check not found'; end if;
    d := replace(replace(d, 'FUNCTION public.admin_app_stats_0112(', 'FUNCTION private.app_stats_0112_body('), v_check, '');
    execute d;
    d := pg_get_functiondef('public.admin_app_stats(integer,text)'::regprocedure);
    if position(v_check in d) = 0 then raise exception 'admin_app_stats: administrator check not found'; end if;
    d := replace(replace(replace(d, 'FUNCTION public.admin_app_stats(', 'FUNCTION private.app_stats_body('), v_check, ''),
                 'public.admin_app_stats_0112(', 'private.app_stats_0112_body(');
    execute d;
end $$;
revoke all on function private.app_stats_0112_body(integer, text) from public, anon, authenticated;
revoke all on function private.app_stats_body(integer, text) from public, anon, authenticated;

create table if not exists private.app_stats_cache (
    days integer not null,
    version text not null default '',
    body jsonb not null,
    at timestamptz not null default now(),
    primary key (days, version)
);
alter table private.app_stats_cache enable row level security;
revoke all on private.app_stats_cache from public, anon, authenticated;

-- The fleet's 7 days and month, and each Sabbaq build the fleet's tabs list, kept fresh.
create or replace function private.refresh_app_stats() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare d integer; v_body jsonb; b jsonb; n integer := 0;
begin
    if not pg_try_advisory_xact_lock(hashtext('refresh_app_stats')) then return 0; end if;
    foreach d in array array[7, 30] loop
        v_body := private.app_stats_body(d, null);
        insert into private.app_stats_cache (days, version, body, at) values (d, '', v_body, now())
        on conflict (days, version) do update set body = excluded.body, at = excluded.at;
        n := n + 1;
        for b in select x from jsonb_array_elements(coalesce(v_body -> 'builds', '[]'::jsonb)) x loop
            continue when coalesce(b ->> 'app_version', '') = '';
            insert into private.app_stats_cache (days, version, body, at)
            values (d, b ->> 'app_version', private.app_stats_body(d, b ->> 'app_version'), now())
            on conflict (days, version) do update set body = excluded.body, at = excluded.at;
            n := n + 1;
        end loop;
    end loop;
    delete from private.app_stats_cache where at < now() - interval '1 day';
    return n;
end $$;
revoke all on function private.refresh_app_stats() from public, anon, authenticated;

-- The panel's call: a copy younger than 30 minutes for 7 days and a month, else computed now as before.
create or replace function public.admin_app_stats(p_days integer default 7, p_version text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_days int := least(greatest(coalesce(p_days, 7), 1), 30); c private.app_stats_cache;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if v_days in (7, 30) then
        select * into c from private.app_stats_cache where days = v_days and version = coalesce(p_version, '')
          and at > now() - interval '30 minutes';
        if found then return c.body || jsonb_build_object('computed_at', c.at); end if;
    end if;
    return private.app_stats_body(v_days, p_version);
end $$;
revoke all on function public.admin_app_stats(integer, text) from public, anon;
grant execute on function public.admin_app_stats(integer, text) to authenticated;

do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'app_stats_cache';
        perform cron.schedule('app_stats_cache', '*/15 * * * *', 'select private.refresh_app_stats()');
    end if;
end $$;
