-- 0110: the waits are measured from the taps and tuned remotely. Reuses policy_autopromote_test.sql's two drivers and adds a third.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ta(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('7a000000-0000-0000-0000-000000000003', 'ap-driver3@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('7a000000-0000-0000-0000-000000000003', 'سائق ز', 'active', now() + interval '3 days') on conflict (id) do nothing;
-- The timing tune counts drivers older than two days (0131).
update public.drivers set created_at = now() - interval '3 days' where id::text like '7a000000-%';
delete from public.engine_policies where version between 900 and 999;
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at) values (951, '{"schema":1}', 'active', 100, now() - interval '5 days');

-- 60 taps of three drivers: the fare showed 30-59 ms after the offer each time they waited for it (built-in wait 120 ms).
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    reason_code, detail, latency_ms, event_count, ingested_by, received_at)
select gen_random_uuid(), now(), 'dadadadadadadada', 'sabbaq', '2.0.6-20261120.1000', 33, 'jeeny', 'CLICK_RESULT', 'semantic',
       format('a=yes,r=0,ck=12,ph=120,dh=0,zh=0,rr=0,rd=20,n=2,sd=0,pa=%s', 30 + (i % 30)), 150, 1,
       ('7a000000-0000-0000-0000-00000000000' || (1 + i % 3))::uuid, now()
from generate_series(0, 59) i;

select pg_temp.expect_ta((select count(*) = 60 and min(pa) = 30 and max(pa) = 59 from private.timing_samples(7) where provider = 'jeeny'), 'the taps are read');
-- 0178 (Gemini 279 #35): builds before e2e send none; then a third of the taps carry it, first of the waits.
select pg_temp.expect_ta((select taps = 0 and p50 is null from private.timing_e2e(7) where provider = 'jeeny'), 'no e2e from builds without it');
update public.offer_telemetry_events set detail = 'a=yes,r=0,ck=12,e2e=' || (200 + (abs(hashtext(event_id::text)) % 3) * 100) || ',' || substring(detail from 'ph=.*')
where correlation_id = 'dadadadadadadada' and abs(hashtext(event_id::text)) % 3 = 0;
select pg_temp.expect_ta((select taps between 1 and 59 and p50 = 200 from private.timing_e2e(7) where provider = 'jeeny'), 'the e2e taps are read');
select pg_temp.expect_ta((select count(*) = 60 from private.timing_samples(7) where provider = 'jeeny'), 'and the waits of those taps still are');
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values ('17800000-0000-0000-0000-0000000000a1', 'g178@example.test', '{}', '{}') on conflict do nothing;
insert into public.admins (user_id) values ('17800000-0000-0000-0000-0000000000a1') on conflict do nothing;
set role authenticated;
select set_config('request.jwt.claim.sub', '17800000-0000-0000-0000-0000000000a1', false);
select set_config('request.path', '', false);
select set_config('g178.report', public.admin_timing_report(7)::text, false);
reset role;
select pg_temp.expect_ta((select (a ->> 'e2e_p50')::numeric = 200 and (a ->> 'e2e_taps')::int > 0
    from jsonb_array_elements(current_setting('g178.report')::jsonb -> 'apps') a where a ->> 'provider' = 'jeeny'), 'the card gets the e2e line');
delete from public.admins where user_id = '17800000-0000-0000-0000-0000000000a1';
delete from auth.users where id = '17800000-0000-0000-0000-0000000000a1';
select set_config('request.jwt.claim.sub', '', false);
select pg_temp.expect_ta(private.timing_tuned(array[30, 40, 59], 400) between 70 and 90, '95th percentile + 20 ms, to the next 10');
select pg_temp.expect_ta(private.timing_autotune() like 'rolled_out:%', 'a wait far from what the field needs is rolled out');
select pg_temp.expect_ta((select (body #>> '{timing,price_hold_ms}')::int = 80 and note like 'autotune:%' and status = 'rollout' and rollout_pct = 100
    from public.engine_policies where note like 'autotune:%'), 'the new policy has the tuned fare wait');
select pg_temp.expect_ta((select cardinality(private.engine_policy_errors(body)) = 0 from public.engine_policies where note like 'autotune:%'), 'and passes the server check');
select pg_temp.expect_ta(private.timing_autotune() = 'candidate_out', 'never while a candidate is out');
-- It reads the guard's minimum first (Gemini 279 #132, 0202): 30 offers on two phones under its tag.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    event_count, config_version, ingested_by, received_at)
select gen_random_uuid(), now(), 'a17817817817817a', 'sabbaq', '2.1', 33, 'jeeny', 'OFFER_DETECTED', 15,
       'ep' || (select version from public.engine_policies where note like 'autotune:%'), d.id, now()
from public.drivers d where d.status = 'active' order by d.created_at limit 2;
select pg_temp.expect_ta(private.engine_policy_guard() like 'promoted:%', 'the guard promotes it (it drops nothing) and watches it');
select pg_temp.expect_ta(private.timing_autotune() in ('recent', 'unchanged'), 'not again within a day');

-- Too few drivers: nothing.
delete from public.engine_policies where note like 'autotune:%';
update public.engine_policies set status = 'active', ended_at = null, end_reason = null where version = 951;
delete from public.offer_telemetry_events where correlation_id = 'dadadadadadadada' and ingested_by <> '7a000000-0000-0000-0000-000000000001';
select pg_temp.expect_ta(private.timing_autotune() = 'unchanged', 'one driver never tunes the fleet');

update public.app_config set value = 'false'::jsonb where key = 'timing_autotune';
insert into public.app_config (key, value) select 'timing_autotune', 'false'::jsonb where not exists (select 1 from public.app_config where key = 'timing_autotune');
select pg_temp.expect_ta(private.timing_autotune() = 'off', 'the switch turns it off');
delete from public.app_config where key = 'timing_autotune';

delete from public.offer_telemetry_events where correlation_id = 'dadadadadadadada';
delete from public.engine_policies where version >= 951;
