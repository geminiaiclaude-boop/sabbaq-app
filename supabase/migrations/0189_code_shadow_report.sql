-- The remote engine's shadow comparison for the administration (owner 2026-12-02: «اجعلها تظهر في لوحة الإدارة»): per
-- policy, how often the package read the screen as the built-in engine did (rc_agree) and when it did not, which field
-- (rc_differ:<field>, «decision» among them, Gemini 279 #126), on how many devices, and the package's median read time
-- (ms= in the detail). Running builds only. admin_code_engine_stats (0146) stays as the published panel reads it.

create or replace function public.admin_code_shadow_report(p_hours integer default 24) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(hours => least(greatest(coalesce(p_hours, 24), 1), 168));
begin
    perform public.require_admin();
    return (
        with ev as (
            select coalesce(e.config_version, 'ep0') tag, e.reason_code, e.event_count, e.correlation_id, e.detail
            from public.offer_telemetry_events e
            where e.received_at >= v_since and (e.reason_code = 'rc_agree' or e.reason_code like 'rc\_differ:%')
              and private.app_build_runs(e.app_version)),
        f as (
            select x.tag, jsonb_object_agg(x.field, x.c) fields
            from (select tag, split_part(reason_code, ':', 2) field, sum(event_count) c from ev
                  where reason_code like 'rc\_differ:%' group by 1, 2) x
            group by x.tag),
        t as (
            select tag,
                   coalesce(sum(event_count) filter (where reason_code = 'rc_agree'), 0) agree,
                   coalesce(sum(event_count) filter (where reason_code like 'rc\_differ:%'), 0) differ,
                   count(distinct correlation_id) devices,
                   percentile_cont(0.5) within group (order by (substring(detail from 'ms=([0-9]{1,6})'))::numeric) ms_p50
            from ev group by tag)
        select coalesce(jsonb_agg(jsonb_build_object('tag', t.tag, 'agree', t.agree, 'differ', t.differ, 'devices', t.devices,
                                                     'ms_p50', round(t.ms_p50), 'fields', coalesce(f.fields, '{}'::jsonb)) order by t.tag), '[]'::jsonb)
        from t left join f using (tag));
end $$;
revoke all on function public.admin_code_shadow_report(integer) from public, anon;
grant execute on function public.admin_code_shadow_report(integer) to authenticated;
