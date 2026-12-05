-- 0146: audit 21 (the engine, telemetry and statistics in the administration app). New functions only; every published
-- signature stays as it is, so the panels in the published drivers' apps answer as before.

-- HIGH-05.2: what each screen profile is doing on the phones now. A profile counted «live» anywhere in a week read as live
-- although its newest reports were shadow ones; the newest outcome kind decides, with its time.
create or replace function public.admin_profile_latest(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30));
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', x.id, 'mode', x.mode, 'at', x.at)) from (
        select distinct on (id) id, mode, at from (
            select split_part(reason_code, ':', 3) id,
                   case split_part(reason_code, ':', 2) when 'live' then 'live' when 'block' then 'block' when 'cut' then 'cut' else 'shadow' end mode,
                   max(received_at) at
            from public.offer_telemetry_events
            where received_at >= v_since and stage = 'ACCEPT_LEARNED' and reason_code like 'pf:%' and private.app_build_runs(app_version)
            group by 1, 2) m
        where mode <> 'cut' and id <> ''
        order by id, at desc) x), '[]'::jsonb);
end $$;
revoke all on function public.admin_profile_latest(integer) from public, anon;
grant execute on function public.admin_profile_latest(integer) to authenticated;

-- HIGH-05.5: the fleet's way of the offers per ride app in 24 hours (running builds), so Bolt or Petra failing is not
-- hidden behind Jeeny's numbers. The same counts as admin_offer_telemetry_overview's pipeline.
create or replace function public.admin_overview_by_app(p_hours integer default 24) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(hours => least(greatest(coalesce(p_hours, 24), 1), 168));
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('provider', x.provider, 'offers', x.offers,
                'read_misses', private.misses_per_offer(x.misses, x.partials, x.offers),
                'taps', x.taps, 'confirmed', x.confirmed, 'drivers', x.drivers) order by x.offers desc) from (
        select provider,
               coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
               coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0) misses,
               coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0) partials,
               coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
               coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
               count(distinct ingested_by) filter (where stage = 'OFFER_DETECTED') drivers
        from public.offer_telemetry_events
        where received_at >= v_since and provider in ('jeeny', 'bolt', 'petra') and private.app_build_runs(app_version)
        group by provider) x), '[]'::jsonb);
end $$;
revoke all on function public.admin_overview_by_app(integer) from public, anon;
grant execute on function public.admin_overview_by_app(integer) to authenticated;
insert into private.admin_role_functions (role, fn) values ('support', 'admin_overview_by_app') on conflict do nothing;

-- HIGH-06.3: the self-repair's own health beside the server's: on or off, who writes, and the repair requests still
-- waiting for a profile (their newest step not yet shadow, live, approved or dropped) with the oldest one's age.
create or replace function public.admin_autoheal_health() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare s private.autoheal_settings;
begin
    perform public.require_admin();
    select * into s from private.autoheal_settings where id = 1;
    return (select jsonb_build_object('enabled', coalesce(s.enabled, false), 'writer', coalesce(s.writer, 'claude_code'),
                'waiting', count(*), 'oldest_hours', coalesce(floor(extract(epoch from now() - min(x.first_at)) / 3600), 0))
        from (select distinct on (provider, version) provider, version, stage,
                     min(at) over (partition by provider, version) first_at
              from private.autoheal_log where at > now() - interval '7 days'
              order by provider, version, at desc) x
        where x.stage not in ('shadow', 'live', 'approved', 'dropped'));
end $$;
revoke all on function public.admin_autoheal_health() from public, anon;
grant execute on function public.admin_autoheal_health() to authenticated;

-- MED-01: the period's Sabbaq builds alone, as admin_app_stats lists them, so the statistics page picks its tab before
-- the first load instead of loading the fleet and then the first build.
create or replace function public.admin_stats_builds(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30));
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(b order by b.running desc, b.code desc nulls last, b.devices desc) from (
        select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
               count(distinct correlation_id) filter (where stage = 'HEARTBEAT') devices
        from public.offer_telemetry_events
        where received_at >= v_since and app_version is not null
        group by app_version
        having count(*) filter (where stage in ('HEARTBEAT', 'OFFER_DETECTED', 'CLICK_RESULT')) > 0
        order by 4 desc limit 8) b), '[]'::jsonb);
end $$;
revoke all on function public.admin_stats_builds(integer) from public, anon;
grant execute on function public.admin_stats_builds(integer) to authenticated;

-- NAIVE-02: the policy list carries what the panel needs to say where the guard stands: when the rollout began and what
-- it was confirmed to drop (0098). Same signature and keys as before, two added; the published panel ignores them.
create or replace function public.admin_engine_policies() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object(
            'version', p.version, 'status', p.status, 'note', p.note, 'body', p.body, 'rollout_pct', p.rollout_pct,
            'pilot_drivers', to_jsonb(p.pilot_drivers), 'min_app_code', p.min_app_code, 'created_at', p.created_at,
            'created_by', u.email, 'rollout_at', p.rollout_at, 'promoted_at', p.promoted_at, 'ended_at', p.ended_at,
            'end_reason', p.end_reason, 'drops_ack', to_jsonb(p.drops_ack)) order by p.version desc)
        from (select * from public.engine_policies order by version desc limit 50) p
        left join auth.users u on u.id = p.created_by), '[]'::jsonb);
end $$;
revoke all on function public.admin_engine_policies() from public, anon;
grant execute on function public.admin_engine_policies() to authenticated;

-- NAIVE-03: the period's successful sign-ins, the measure failed sign-ins are judged against (they were judged against
-- new members only, so three wrong passwords on a day with two sign-ups read red).
create or replace function public.admin_sign_ins(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30));
begin
    perform public.require_admin();
    return jsonb_build_object('sign_ins', (select count(*) from auth.users where last_sign_in_at >= v_since));
end $$;
revoke all on function public.admin_sign_ins(integer) from public, anon;
grant execute on function public.admin_sign_ins(integer) to authenticated;

-- §8.2: the code engine (schema 10) on the phones in [p_hours]: each «rc_*» outcome per policy, from the running builds.
create or replace function public.admin_code_engine_stats(p_hours integer default 24) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(hours => least(greatest(coalesce(p_hours, 24), 1), 168));
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('tag', x.tag, 'outcome', x.outcome, 'n', x.n, 'devices', x.devices) order by x.tag, x.n desc) from (
        select coalesce(config_version, 'ep0') tag, split_part(reason_code, ':', 1) outcome, sum(event_count) n, count(distinct correlation_id) devices
        from public.offer_telemetry_events
        where received_at >= v_since and reason_code like 'rc\_%' and private.app_build_runs(app_version)
        group by 1, 2) x), '[]'::jsonb);
end $$;
revoke all on function public.admin_code_engine_stats(integer) from public, anon;
grant execute on function public.admin_code_engine_stats(integer) to authenticated;

-- §8.5: the notification path's own way (schema 11): offers seen, left to the window, accepts sent, confirmed, not
-- confirmed, misses, in [p_days], per ride-app version, apart from the window engine's statistics.
create or replace function public.admin_notification_funnel(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30));
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('version', x.version, 'outcome', x.outcome, 'n', x.n, 'drivers', x.drivers) order by x.version, x.n desc) from (
        select coalesce(target_app_version, '?') version, split_part(reason_code, ':', 1) outcome, sum(event_count) n, count(distinct ingested_by) drivers
        from public.offer_telemetry_events
        where received_at >= v_since and reason_code like 'notif\_%' and provider = 'jeeny' and private.app_build_runs(app_version)
        group by 1, 2) x), '[]'::jsonb);
end $$;
revoke all on function public.admin_notification_funnel(integer) from public, anon;
grant execute on function public.admin_notification_funnel(integer) to authenticated;

-- §8.6: the daily timing tuning switched on or off by a full administrator (app_config «timing_autotune», 0110), audited,
-- and its last ten policies with what they did.
create or replace function public.admin_set_timing_autotune(p_on boolean) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    if p_on is null then raise exception 'bad_value' using errcode = '22023'; end if;
    insert into public.app_config (key, value, updated_at) values ('timing_autotune', to_jsonb(p_on), now())
    on conflict (key) do update set value = excluded.value, updated_at = now();
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'timing_autotune', null, jsonb_build_object('on', p_on));
    return jsonb_build_object('ok', true, 'on', p_on);
end $$;
revoke all on function public.admin_set_timing_autotune(boolean) from public, anon;
grant execute on function public.admin_set_timing_autotune(boolean) to authenticated;

create or replace function public.admin_timing_autotune_history() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('version', p.version, 'note', p.note, 'status', p.status, 'at', p.rollout_at,
                'ended_at', p.ended_at, 'end_reason', p.end_reason) order by p.version desc)
        from (select * from public.engine_policies where note like 'autotune:%' order by version desc limit 10) p), '[]'::jsonb);
end $$;
revoke all on function public.admin_timing_autotune_history() from public, anon;
grant execute on function public.admin_timing_autotune_history() to authenticated;
