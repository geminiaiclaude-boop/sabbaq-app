-- Gemini 279 #143 (audit 13 EF-10): the repair writer's samples leave out «offer_disappeared», the screen after a tap (a
-- trip, the home screen), which is no screen of the offer to repair. 0136's function otherwise unchanged.

create or replace function public.autoheal_samples(p_secret text, p_provider text, p_version text) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_min integer := (select min_drivers from private.autoheal_settings where id = 1);
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    return (with ranked as (
                select s.reason, s.nodes, s.received_at, private.autoheal_source(s.ingested_by) src,
                       row_number() over (partition by private.autoheal_source(s.ingested_by) order by s.received_at desc) rn
                from public.screen_samples s
                where s.provider = p_provider and s.target_app_version = p_version and private.autoheal_eligible(s.ingested_by)
                  and s.status <> 'ignored' and s.reason !~ '^notif_' and s.reason not in ('no_directions', 'trip_mode_stuck', 'offer_disappeared')
                  and s.received_at > now() - interval '14 days' and private.app_build_runs(s.app_version)),
            final as (select * from ranked where rn <= 3 order by rn, received_at desc limit 10)
            select case when (select count(distinct src) from final) >= v_min
                        then coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'nodes', nodes) order by received_at desc) from final), '[]'::jsonb)
                        else '[]'::jsonb end);
end $$;
revoke all on function public.autoheal_samples(text, text, text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.autoheal_samples(text, text, text) to service_role';
    end if;
end $$;
