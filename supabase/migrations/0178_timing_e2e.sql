-- Gemini 279 #35 (audit 31-04): the tap's whole time, from the ride app's event to the tap sent (the phone's «e2e=» in
-- CLICK_RESULT). The tap's latency starts at the frame, so an event delivered late never showed in «tap_p50/p90».
-- Measured on production before this (2026-12-01, 894 taps, 21 drivers, 30 days): a tap after 5 idle minutes is no
-- slower than one within 5 (median 247 against 252 ms, 90% 892 against 888), so no periodic warm-up is built; this
-- number shows the part of the time the frame latency never covered. Same taps as private.timing_samples (the 50
-- newest per driver and ride app, running builds, eligible drivers). Phones before this build send no «e2e=»: then
-- «e2e_taps» is 0 and the percentiles null.
create or replace function private.timing_e2e(p_days integer)
returns table (provider text, taps integer, p50 double precision, p90 double precision)
language sql stable security definer set search_path = pg_catalog, public as $$
    select x.provider, count(x.e2e)::int, percentile_cont(0.5) within group (order by x.e2e), percentile_cont(0.9) within group (order by x.e2e)
    from (
        select e.provider, substring(e.detail from '(?:^|,)e2e=([0-9]{1,6})(?:,|$)')::int e2e,
               row_number() over (partition by e.ingested_by, e.provider order by e.received_at desc) nth
        from public.offer_telemetry_events e
        where e.stage = 'CLICK_RESULT' and e.received_at > now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30))
          and e.detail ~ '(^|,)ph=[0-9]{1,6}(,|$)' and private.app_build_runs(e.app_version)
          and private.autoheal_eligible(e.ingested_by)
    ) x
    where x.nth <= 50
    group by x.provider
$$;
revoke all on function private.timing_e2e(integer) from public, anon, authenticated;

create or replace function public.admin_timing_report(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v jsonb; f jsonb := private.timing_in_force();
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    select coalesce(jsonb_agg(r order by r ->> 'provider'), '[]'::jsonb) into v from (
        select q.r || jsonb_build_object('e2e_taps', coalesce(e.taps, 0), 'e2e_p50', e.p50, 'e2e_p90', e.p90) r
        from (
            select s.provider, jsonb_build_object(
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
            from private.timing_samples(p_days) s group by s.provider
        ) q
        left join private.timing_e2e(p_days) e on e.provider = q.provider) w;
    return jsonb_build_object('days', least(greatest(coalesce(p_days, 7), 1), 30), 'in_force', f, 'apps', v,
        'autotune', coalesce((select value from public.app_config where key = 'timing_autotune'), 'true'::jsonb));
end $$;
revoke all on function public.admin_timing_report(integer) from public, anon;
grant execute on function public.admin_timing_report(integer) to authenticated;
