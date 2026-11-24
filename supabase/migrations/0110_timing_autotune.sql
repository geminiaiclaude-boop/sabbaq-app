-- 0110: the waits before a tap are measured in the field and tuned remotely to the best value (owner 2026-11-19: «الية
-- إحصائيات للقياس وضبط … عن بعد بافضل اعداد»; offers are raced by other drivers and apps, the fastest takes them).
--
-- From the next build every tap's CLICK_RESULT carries what its offer waited for (0105's WaitLog: ph, dh, zh, rr, rd, n,
-- sd) and when the fare and the destination it waited for actually showed (pa, da, ms after the offer). Here:
-- 1. private.timing_samples(days): those numbers per tap of the running builds, by ride app.
-- 2. public.admin_timing_report(days): per ride app the arrival times (median, 90th, 95th percentile), the waits in force,
--    the value the tuning would set, how many taps waited for each, the smart delay's share and the reads' times.
-- 3. private.timing_autotune(), daily: a wait whose 95th percentile of arrivals (+20 ms, rounded up to 10 ms, within the
--    policy's bounds) differs from the one in force by 20 ms and 15% or more, on 50 arrivals from 3 drivers at least,
--    is rolled out as a new policy that is the active one with that wait changed: the guard promotes it (it drops
--    nothing, 0103), watches it 48 hours and puts the previous one back by itself if acceptance or reading got worse.
--    Administrators are told. Never while another candidate is out, never twice in 24 hours; off with
--    app_config 'timing_autotune' = false. The driver's own smart delay is reported, never changed.
-- The published builds send none of these numbers, so nothing is tuned until the next build runs.

create or replace function private.timing_samples(p_days integer)
returns table (provider text, driver uuid, app_version text, pa integer, da integer, ph integer, dh integer, zh integer,
               rr integer, rd integer, reads integer, sd integer, latency integer)
language sql stable security definer set search_path = pg_catalog, public as $$
    select e.provider, e.ingested_by, e.app_version,
           substring(e.detail from '(?:^|,)pa=([0-9]+)')::int, substring(e.detail from '(?:^|,)da=([0-9]+)')::int,
           substring(e.detail from '(?:^|,)ph=([0-9]+)')::int, substring(e.detail from '(?:^|,)dh=([0-9]+)')::int,
           substring(e.detail from '(?:^|,)zh=([0-9]+)')::int, substring(e.detail from '(?:^|,)rr=([0-9]+)')::int,
           substring(e.detail from '(?:^|,)rd=([0-9]+)')::int, substring(e.detail from '(?:^|,)n=([0-9]+)')::int,
           substring(e.detail from '(?:^|,)sd=([0-9]+)')::int, e.latency_ms::int
    from public.offer_telemetry_events e
    where e.stage = 'CLICK_RESULT' and e.received_at > now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30))
      and e.detail ~ '(^|,)ph=[0-9]+' and e.ingested_by is not null and private.app_build_runs(e.app_version)
$$;
revoke all on function private.timing_samples(integer) from public, anon, authenticated;

-- The waits in force (the active policy's, else the built-in values of EnginePolicy).
create or replace function private.timing_in_force() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'price_hold_ms', coalesce((a.body #>> '{timing,price_hold_ms}')::int, 120),
        'bolt_price_hold_ms', coalesce((a.body #>> '{timing,bolt_price_hold_ms}')::int, 150),
        'destination_hold_ms', coalesce((a.body #>> '{decision,destination_hold_ms}')::int, 250))
    from (select null::int) x left join public.engine_policies a on a.status = 'active'
$$;
revoke all on function private.timing_in_force() from public, anon, authenticated;

-- The tuned value of one wait from its arrivals: 95th percentile + 20 ms, up to the next 10 ms, within [0, p_max].
create or replace function private.timing_tuned(p_arrivals integer[], p_max integer) returns integer
language sql immutable set search_path = pg_catalog as $$
    select case when cardinality(p_arrivals) = 0 then null else
        least(greatest(ceil(((select percentile_cont(0.95) within group (order by v) from unnest(p_arrivals) v) + 20) / 10.0)::int * 10, 0), p_max) end
$$;
revoke all on function private.timing_tuned(integer[], integer) from public, anon, authenticated;

create or replace function public.admin_timing_report(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v jsonb; f jsonb := private.timing_in_force();
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    select coalesce(jsonb_agg(r order by r ->> 'provider'), '[]'::jsonb) into v from (
        select jsonb_build_object(
            'provider', s.provider, 'taps', count(*), 'drivers', count(distinct s.driver),
            'price_waits', count(*) filter (where s.ph > 0), 'price_arrivals', count(s.pa),
            'price_p50', percentile_cont(0.5) within group (order by s.pa), 'price_p90', percentile_cont(0.9) within group (order by s.pa),
            'price_p95', percentile_cont(0.95) within group (order by s.pa),
            'destination_waits', count(*) filter (where s.dh > 0), 'destination_arrivals', count(s.da),
            'destination_p50', percentile_cont(0.5) within group (order by s.da), 'destination_p90', percentile_cont(0.9) within group (order by s.da),
            'destination_p95', percentile_cont(0.95) within group (order by s.da),
            'zone_waits', count(*) filter (where s.zh > 0), 'reread_waits', count(*) filter (where s.rr > 0),
            'read_p50', percentile_cont(0.5) within group (order by s.rd), 'read_p90', percentile_cont(0.9) within group (order by s.rd),
            'reads_p90', percentile_cont(0.9) within group (order by s.reads),
            'smart_delay_taps', count(*) filter (where s.sd > 0),
            'tap_p50', percentile_cont(0.5) within group (order by s.latency), 'tap_p90', percentile_cont(0.9) within group (order by s.latency),
            'price_hold_ms', case when s.provider = 'bolt' then f -> 'bolt_price_hold_ms' else f -> 'price_hold_ms' end,
            'destination_hold_ms', f -> 'destination_hold_ms',
            'price_hold_tuned', private.timing_tuned(array_agg(s.pa) filter (where s.pa is not null), 400),
            'destination_hold_tuned', private.timing_tuned(array_agg(s.da) filter (where s.da is not null), 600)) r
        from private.timing_samples(p_days) s group by s.provider) q;
    return jsonb_build_object('days', least(greatest(coalesce(p_days, 7), 1), 30), 'in_force', f, 'apps', v,
        'autotune', coalesce((select value from public.app_config where key = 'timing_autotune'), 'true'::jsonb));
end $$;
revoke all on function public.admin_timing_report(integer) from public, anon;
grant execute on function public.admin_timing_report(integer) to authenticated;

create or replace function private.timing_autotune() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    a public.engine_policies;
    f jsonb := private.timing_in_force();
    body jsonb; changes text[] := '{}'; v_new integer; r record; cur integer; tuned integer;
begin
    if coalesce((select value from public.app_config where key = 'timing_autotune'), 'true'::jsonb) = 'false'::jsonb then return 'off'; end if;
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout')) then return 'candidate_out'; end if;
    if exists (select 1 from public.engine_policies where note like 'autotune:%' and rollout_at > now() - interval '24 hours') then return 'recent'; end if;
    select * into a from public.engine_policies where status = 'active';
    if a.version is null then return 'no_active'; end if;
    body := a.body;
    for r in
        select k.key, k.provider, k.path, k.max,
               array_agg(case when k.field = 'pa' then s.pa else s.da end) filter (where (case when k.field = 'pa' then s.pa else s.da end) is not null) arr,
               count(distinct s.driver) filter (where (case when k.field = 'pa' then s.pa else s.da end) is not null) drivers
        from (values ('price_hold_ms', 'jeeny', array['timing', 'price_hold_ms'], 400, 'pa'),
                     ('bolt_price_hold_ms', 'bolt', array['timing', 'bolt_price_hold_ms'], 400, 'pa'),
                     ('destination_hold_ms', 'jeeny', array['decision', 'destination_hold_ms'], 600, 'da')) k(key, provider, path, max, field)
        join private.timing_samples(7) s on s.provider = k.provider
        group by k.key, k.provider, k.path, k.max
    loop
        if cardinality(r.arr) < 50 or r.drivers < 3 then continue; end if;
        cur := (f ->> r.key)::int;
        tuned := private.timing_tuned(r.arr, r.max);
        if tuned is null or abs(tuned - cur) < 20 or abs(tuned - cur) < cur * 0.15 then continue; end if;
        if body -> r.path[1] is null then body := jsonb_set(body, array[r.path[1]], '{}'::jsonb); end if;
        body := jsonb_set(body, r.path, to_jsonb(tuned));
        changes := changes || format('%s %s→%s ms', r.key, cur, tuned);
    end loop;
    if cardinality(changes) = 0 then return 'unchanged'; end if;
    -- A tuned destination wait lives in «decision» (schema 6); the rest keeps the active policy's schema.
    body := jsonb_set(body, '{schema}', to_jsonb(greatest(coalesce((body ->> 'schema')::int, 1), 6)));
    if cardinality(private.engine_policy_errors(body)) > 0 then return 'invalid:' || array_to_string(private.engine_policy_errors(body), ','); end if;
    insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
    values (body, left('autotune: ' || array_to_string(changes, ', '), 300), 'rollout', 100, now(), a.min_app_code)
    returning version into v_new;
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_policy_rollout', v_new::text, jsonb_build_object('auto', true, 'autotune', to_jsonb(changes)));
    perform private.engine_policy_announce();
    perform private.engine_policy_tell('ضبط تلقائي لمدد الانتظار',
        format('طُرحت السياسة %s بمدد انتظار من قياس الميدان (%s). يعتمدها الحارس ويراقبها 48 ساعة ويعيد السابقة وحده إن ساء القبول أو القراءة.',
               v_new, array_to_string(changes, '، ')), 'info');
    return 'rolled_out:' || v_new;
end $$;
revoke all on function private.timing_autotune() from public, anon, authenticated;

do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'timing_autotune';
        perform cron.schedule('timing_autotune', '20 3 * * *', 'select private.timing_autotune()');
    end if;
end $$;
