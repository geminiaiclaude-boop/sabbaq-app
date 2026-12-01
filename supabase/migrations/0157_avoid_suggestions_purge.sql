-- Avoided-area suggestions (0154) leave after 90 days, the longest window the administration reads, as the privacy
-- policy says (2026-12-01); a daily job, nothing else reads them.
create or replace function private.avoid_suggestions_purge() returns void
language sql security definer set search_path = pg_catalog, public as $$
    delete from private.avoid_suggestions where at < now() - interval '90 days';
$$;
revoke all on function private.avoid_suggestions_purge() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'avoid_suggestions_purge';
        perform cron.schedule('avoid_suggestions_purge', '29 3 * * *', 'select private.avoid_suggestions_purge()');
    end if;
end $$;
