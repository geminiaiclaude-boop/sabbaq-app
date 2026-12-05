-- 0119 (owner, 2026-11-22): how well and how fast the phone places an offer's destination. From the next build each
-- phone sends DEVICE_INFO place_lookup with its counts since the last report (PlaceLookupStats): every new address it
-- saw counted once, by where it was placed — an exact name (ex), a near-spelling guess (fz), a Plus Code or national
-- address (cd), or not placed (no) — and every lookup's time in four bands (under 1 ms, 1–5, 5–20, 20 ms and more).
-- The report sums them over the period, for running builds only, for the fleet and per city (the city the same
-- driver's region report names), so the administration sees where the city files fall short. Nothing new is stored.

create or replace function public.admin_place_lookup_report(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_days int := least(greatest(coalesce(p_days, 7), 1), 30);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    perform public.require_admin();
    return (
        with rows as materialized (
            select e.ingested_by driver, e.received_at,
                   coalesce(substring(e.detail from '(?:^|,)ex=([0-9]+)')::int, 0) ex,
                   coalesce(substring(e.detail from '(?:^|,)fz=([0-9]+)')::int, 0) fz,
                   coalesce(substring(e.detail from '(?:^|,)cd=([0-9]+)')::int, 0) cd,
                   coalesce(substring(e.detail from '(?:^|,)no=([0-9]+)')::int, 0) nf,
                   coalesce(substring(e.detail from '(?:^|,)t1=([0-9]+)')::int, 0) t1,
                   coalesce(substring(e.detail from '(?:^|,)t5=([0-9]+)')::int, 0) t5,
                   coalesce(substring(e.detail from '(?:^|,)t20=([0-9]+)')::int, 0) t20,
                   coalesce(substring(e.detail from '(?:^|,)tx=([0-9]+)')::int, 0) tx,
                   (select substring(r.detail from '(?:^|,)city=([a-z0-9_]+)') from public.offer_telemetry_events r
                    where r.ingested_by = e.ingested_by and r.stage = 'DEVICE_INFO' and r.reason_code = 'region'
                      and r.received_at <= e.received_at + interval '6 hours'
                    order by r.received_at desc limit 1) city
            from public.offer_telemetry_events e
            where e.stage = 'DEVICE_INFO' and e.reason_code = 'place_lookup' and e.received_at >= v_since
              and e.ingested_by is not null and private.app_build_ran(e.app_version, e.received_at)),
        sums as (
            select coalesce(r.city, 'unknown') city, count(distinct r.driver) drivers,
                   sum(r.ex) ex, sum(r.fz) fz, sum(r.cd) cd, sum(r.nf) nf,
                   sum(r.t1) t1, sum(r.t5) t5, sum(r.t20) t20, sum(r.tx) tx
            from rows r group by 1)
        select jsonb_build_object(
            'ok', true, 'days', v_days,
            'drivers', (select count(distinct driver) from rows),
            'total', jsonb_build_object('ex', coalesce(sum(s.ex), 0), 'fz', coalesce(sum(s.fz), 0), 'cd', coalesce(sum(s.cd), 0),
                'no', coalesce(sum(s.nf), 0), 't1', coalesce(sum(s.t1), 0), 't5', coalesce(sum(s.t5), 0),
                't20', coalesce(sum(s.t20), 0), 'tx', coalesce(sum(s.tx), 0)),
            'cities', coalesce(jsonb_agg(jsonb_build_object('city', s.city, 'drivers', s.drivers, 'ex', s.ex, 'fz', s.fz, 'cd', s.cd,
                'no', s.nf, 't1', s.t1, 't5', s.t5, 't20', s.t20, 'tx', s.tx) order by (s.ex + s.fz + s.cd + s.nf) desc), '[]'::jsonb))
        from sums s);
end $$;
revoke all on function public.admin_place_lookup_report(integer) from public, anon;
grant execute on function public.admin_place_lookup_report(integer) to authenticated;
