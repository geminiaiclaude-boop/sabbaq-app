-- The marketing agents' retention, as the privacy policy states it (2026-12-04): an install from an agent's link that
-- no account took is deleted once it can no longer be tied (the settings' window, 30 days by default), and the daily
-- download fingerprints after 90 days. 0210 kept both for ever. A deleted driver's install loses its account (on delete
-- set null) and goes with the next run; their link to the agent goes with the account (cascade); the agent's
-- commission rows stay for the agent's accounts without the driver (on delete set null).

create or replace function private.agent_purge() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_installs integer; v_downloads integer; v_window integer;
begin
    select window_days into v_window from private.agent_settings;
    delete from private.agent_installs
    where driver_id is null and seen_at < now() - make_interval(days => coalesce(v_window, 30) + 1);
    get diagnostics v_installs = row_count;
    delete from private.agent_downloads where day < (now() at time zone 'utc')::date - 90;
    get diagnostics v_downloads = row_count;
    return jsonb_build_object('installs', v_installs, 'downloads', v_downloads);
end $$;
revoke all on function private.agent_purge() from public, anon, authenticated;

do $$
begin
    if exists (select 1 from pg_namespace where nspname = 'cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'agent_purge';
        perform cron.schedule('agent_purge', '41 3 * * *', 'select private.agent_purge()');
    end if;
end $$;
