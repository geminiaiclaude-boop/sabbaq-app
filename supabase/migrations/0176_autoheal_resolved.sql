-- Owner 2026-12-01: «بطاقة إصلاح المحرك الذاتي تبلغ دائمًا عن مشكلة». The card shows a ride-app version as waiting while
-- its newest logged step is «waiting» (or «notif_waiting»), and nothing ever logged that a version had healed: jeeny
-- 24.1.0 stayed «waiting» from 2026-11-24 though its taps confirm, and 24.1.1 from the false request 0168 fixed. The
-- self-repair asks again for a version still broken once its wait is over (a day, longer after failed repairs, 0172; the
-- notification watch daily, 0101). A request not repeated by then is healed: it is logged «resolved», and the panel no
-- longer receives the requests it closed, so every panel, published or new, shows nothing waiting. Only while the
-- self-repair runs: with it off nothing is asked again, so nothing is closed.

alter table private.autoheal_log drop constraint if exists autoheal_log_stage_check;
alter table private.autoheal_log add constraint autoheal_log_stage_check check (stage in
    ('requested', 'waiting', 'no_key', 'no_samples', 'model_failed', 'invalid', 'shadow', 'live', 'approved', 'dropped', 'notif_waiting',
     'samples_failed', 'replay_failed', 'submit_failed', 'resolved'));

-- A step's track: the notification path's watch (0101) is its own, as the panel groups it.
create or replace function private.autoheal_track(p_stage text, p_detail text) returns text
language sql immutable as $$
    select case when p_stage = 'notif_waiting' or (p_stage = 'resolved' and coalesce(p_detail, '') like 'notification%') then 'notif' else 'screen' end
$$;

create or replace function private.autoheal_close_healed() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; n integer := 0; v_failed bigint; v_wait interval;
begin
    if not coalesce((select enabled from private.autoheal_settings where id = 1), false) then return 0; end if;
    for r in
        select distinct on (provider, version, private.autoheal_track(stage, detail)) provider, version, stage, at
        from private.autoheal_log
        order by provider, version, private.autoheal_track(stage, detail), at desc
    loop
        continue when r.stage not in ('waiting', 'notif_waiting');
        if r.stage = 'notif_waiting' then
            v_wait := interval '24 hours';
        else
            v_failed := (select count(*) from private.autoheal_log l where l.provider = r.provider and l.version = r.version
                         and l.stage in ('dropped', 'invalid') and l.at > now() - interval '7 days');
            v_wait := least(interval '24 hours' * power(2, greatest(v_failed - 1, 0)), interval '7 days');
        end if;
        -- Two hours past its wait: the job runs every 30 minutes and asks again then if the version is still broken.
        continue when r.at > now() - v_wait - interval '2 hours';
        insert into private.autoheal_log (provider, version, stage, detail)
        values (r.provider, r.version, 'resolved',
                case when r.stage = 'notif_waiting' then 'notification path not asked again: healthy' else 'not asked again: healthy' end);
        n := n + 1;
    end loop;
    return n;
end $$;
revoke all on function private.autoheal_close_healed() from public, anon, authenticated;

-- The panel's log without the requests a later «resolved» closed on the same track.
create or replace function public.admin_autoheal_log(p_limit integer default 30) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'enabled', (select enabled from private.autoheal_settings where id = 1),
        'log', coalesce((select jsonb_agg(l order by l.at desc) from (
            select a.at, a.provider, a.version, a.stage, a.policy, a.detail from private.autoheal_log a
            where not (a.stage in ('waiting', 'notif_waiting') and exists (
                select 1 from private.autoheal_log r where r.stage = 'resolved' and r.provider = a.provider and r.version = a.version
                  and r.at > a.at and private.autoheal_track(r.stage, r.detail) = private.autoheal_track(a.stage, a.detail)))
            order by a.at desc
            limit least(greatest(coalesce(p_limit, 30), 1), 100)) l), '[]'::jsonb));
end $$;
revoke all on function public.admin_autoheal_log(integer) from public, anon;
grant execute on function public.admin_autoheal_log(integer) to authenticated;

select private.autoheal_close_healed();

do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'autoheal_close_healed';
        perform cron.schedule('autoheal_close_healed', '41 * * * *', 'select private.autoheal_close_healed()');
    end if;
end $$;
