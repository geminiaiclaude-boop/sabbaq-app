-- The engine policy (0031): drafts are checked, rollouts reach only the chosen phones, promotion,
-- rollback (restoring the one before), the guard's own rollback, and the administration only.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ep(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ep(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fa600000-0000-0000-0000-000000000001', 'ep-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('fa600000-0000-0000-0000-000000000002', 'ep-pilot@example.test', '{}'::jsonb, '{}'::jsonb),
    ('fa600000-0000-0000-0000-000000000003', 'ep-other@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fa600000-0000-0000-0000-000000000001');
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fa600000-0000-0000-0000-000000000004', 'ep-fourth@example.test', '{}'::jsonb, '{}'::jsonb),
    ('fa600000-0000-0000-0000-000000000005', 'ep-expired@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, phone, pro_until) values
    ('fa600000-0000-0000-0000-000000000001', 'مدير السياسة', 'active', '+966500000601', now() + interval '30 days'),
    ('fa600000-0000-0000-0000-000000000002', 'سائق تجريبي', 'active', '+966500000602', now() + interval '30 days'),
    ('fa600000-0000-0000-0000-000000000003', 'سائق آخر', 'active', '+966500000603', now() + interval '30 days'),
    ('fa600000-0000-0000-0000-000000000004', 'سائق رابع', 'active', '+966500000604', now() + interval '30 days'),
    ('fa600000-0000-0000-0000-000000000005', 'سائق منتهٍ', 'active', '+966500000605', now() - interval '1 day')
on conflict (id) do update set full_name = excluded.full_name, status = excluded.status, phone = excluded.phone, pro_until = excluded.pro_until;

-- A driver reaches none of the administration's functions, and sees no policy yet.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000002', false);
select pg_temp.expect_ep(public.engine_policy(100) = '{"version": 0}'::jsonb, 'no policy: version 0');
do $$
declare v_call text;
begin
    foreach v_call in array array['select public.admin_engine_policies()', $q$select public.admin_save_engine_policy('{}'::jsonb)$q$,
        $q$select public.admin_engine_policy_rollout(1, '{}', 100)$q$, 'select public.admin_engine_policy_promote(1)',
        'select public.admin_engine_policy_rollback(1)', 'select public.admin_engine_policy_stats()'] loop
        begin
            execute v_call;
            raise exception 'EXPECTATION FAILED: a driver ran %', v_call;
        exception when insufficient_privilege then null;
        end;
    end loop;
end $$;

-- Drafts: anything unknown or out of bounds is refused with its reasons; a good one is saved.
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ep((public.admin_save_engine_policy('{"lists":{"jeeny.acept":{"add":["x"]}},"timing":{"post_accept_timeout_ms":100},
    "switches":{"turbo":"off"},"speed":1}'::jsonb) -> 'errors') ?& array['unknown_list:jeeny.acept', 'timing:post_accept_timeout_ms',
    'switch:turbo', 'unknown:speed'], 'reasons for a bad draft');
select pg_temp.expect_ep(public.admin_save_engine_policy('{"lists":{"petra.accept_ids":{"add":["accept button"]}}}'::jsonb)
    -> 'errors' ? 'entry:petra.accept_ids', 'an id with a space');
select pg_temp.expect_ep(public.admin_save_engine_policy('{"timing":{"reread_delays_ms":[100,200,300,400]}}'::jsonb)
    -> 'errors' ? 'timing:reread_delays_ms', 'four rereads');
select set_config('test.v1', (public.admin_save_engine_policy('{"lists":{"jeeny.accept":{"add":["خذها"]}},
    "timing":{"reread_delays_ms":[100,300]},"switches":{"root_tap":false}}'::jsonb, 'زر جيني الجديد') ->> 'version'), false);
select pg_temp.expect_ep(current_setting('test.v1')::int > 0, 'draft saved');
select pg_temp.expect_ep((select p ->> 'status' = 'draft' and p #>> '{body,schema}' = '1'
    from jsonb_array_elements(public.admin_engine_policies()) p where (p ->> 'version')::int = current_setting('test.v1')::int), 'listed as a draft');

-- A draft reaches nobody; a pilot reaches only the chosen driver; the share reaches the rest.
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000002', false);
select pg_temp.expect_ep((public.engine_policy(100) ->> 'version')::int = 0, 'a draft reaches nobody');
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ep(public.admin_engine_policy_rollout(current_setting('test.v1')::int, '{}', 0) ->> 'error' = 'nobody', 'nobody chosen');
select pg_temp.expect_ep(public.admin_engine_policy_rollout(current_setting('test.v1')::int,
    array['fa600000-0000-0000-0000-0000000000ff'::uuid], 0) ->> 'error' = 'unknown_driver', 'unknown pilot driver');
reset role;
select set_config('test.push_before', (select count(*) from public.push_queue where reason = 'engine_policy')::text, false);
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ep((public.admin_engine_policy_rollout(current_setting('test.v1')::int,
    array['fa600000-0000-0000-0000-000000000002'::uuid], 0) ->> 'ok')::boolean, 'pilot');
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000002', false);
select pg_temp.expect_ep(public.engine_policy(100) ->> 'role' = 'candidate'
    and (public.engine_policy(100) ->> 'version')::int = current_setting('test.v1')::int
    and public.engine_policy(100) #>> '{body,switches,root_tap}' = 'false', 'the pilot gets the candidate');
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000003', false);
select pg_temp.expect_ep((public.engine_policy(100) ->> 'version')::int = 0, 'others keep the built-in values');
reset role;
select pg_temp.expect_ep((select count(*) from public.push_queue where reason = 'engine_policy' and driver_id is null)
    > current_setting('test.push_before')::int, 'every phone is told');
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ep((public.admin_engine_policy_rollout(current_setting('test.v1')::int,
    array['fa600000-0000-0000-0000-000000000002'::uuid], 100, 500) ->> 'ok')::boolean, 'everyone, from app 500');
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000003', false);
select pg_temp.expect_ep((public.engine_policy(500) ->> 'version')::int = current_setting('test.v1')::int, '100% reaches the rest');
select pg_temp.expect_ep((public.engine_policy(499) ->> 'version')::int = 0, 'an older app never gets it');

-- Only one candidate; promotion makes it active for all; a second policy then rolls back to it.
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000001', false);
select set_config('test.v2', (public.admin_save_engine_policy('{"lists":{"jeeny.accept":{"add":["التقط"]}}}'::jsonb) ->> 'version'), false);
select pg_temp.expect_ep(public.admin_engine_policy_rollout(current_setting('test.v2')::int, '{}', 50) ->> 'error' = 'other_candidate', 'one candidate');
select pg_temp.expect_ep((public.admin_engine_policy_promote(current_setting('test.v1')::int) ->> 'ok')::boolean, 'promoted');
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000003', false);
select pg_temp.expect_ep(public.engine_policy(500) ->> 'role' = 'active', 'active for every phone');
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ep((public.admin_engine_policy_rollout(current_setting('test.v2')::int, '{}', 100) ->> 'ok')::boolean, 'second candidate');
select pg_temp.expect_ep((public.admin_engine_policy_promote(current_setting('test.v2')::int) ->> 'ok')::boolean, 'second promoted');
select pg_temp.expect_ep((public.admin_engine_policy_rollback(current_setting('test.v2')::int, 'أبطأ') ->> 'restored')::int
    = current_setting('test.v1')::int, 'rolling back the active one restores the one before');
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000003', false);
select pg_temp.expect_ep((public.engine_policy(500) ->> 'version')::int = current_setting('test.v1')::int, 'phones are back on the one before');
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ep(public.admin_engine_policy_rollback(current_setting('test.v2')::int) ->> 'error' = 'not_live', 'ended once');

-- The guard: a candidate that reads far worse than the fleet is rolled back by itself, and the administrator is told.
select set_config('test.v3', (public.admin_save_engine_policy('{"lists":{"jeeny.accept":{"remove":["قبول"]}}}'::jsonb) ->> 'version'), false);
select pg_temp.expect_ep((public.admin_engine_policy_rollout(current_setting('test.v3')::int,
    array['fa600000-0000-0000-0000-000000000002'::uuid, 'fa600000-0000-0000-0000-000000000003'::uuid], 0) ->> 'ok')::boolean, 'third candidate');
reset role;
select pg_temp.expect_ep(private.engine_policy_guard() = 'too_little', 'no verdict without traffic');
-- Forged traffic cannot steer the guard: a driver outside the trial, or without access, saying
-- it runs the candidate counts for nothing.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    event_count, config_version, ingested_by)
select gen_random_uuid(), now(), 'e5e5e5e5e5e5e5e5', 'sabbaq', '2.1', 33, 'jeeny', s.stage, s.n, 'ep' || current_setting('test.v3'), d.id
from (values ('fa600000-0000-0000-0000-000000000004'::uuid), ('fa600000-0000-0000-0000-000000000005'::uuid)) d(id)
cross join (values ('OFFER_DETECTED', 1), ('OFFER_NOT_PARSED', 5000)) s(stage, n);
select pg_temp.expect_ep(private.engine_policy_guard() = 'too_little', 'forged candidate traffic does not count');
-- Invented policy numbers count for nothing, and one driver's share is capped over all tags together.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    event_count, config_version, ingested_by)
select gen_random_uuid(), now(), 'f6f6f6f6f6f6f6f6', 'sabbaq', '2.1', 33, 'jeeny', 'OFFER_DETECTED', 200, 'ep' || (900000 + g),
       'fa600000-0000-0000-0000-000000000004'::uuid
from generate_series(1, 5) g;
select pg_temp.expect_ep(not exists (select 1 from private.engine_policy_rows(6) where tag like 'ep9000%'), 'invented tags are dropped');
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    event_count, config_version, ingested_by)
values (gen_random_uuid(), now(), 'f6f6f6f6f6f6f6f6', 'sabbaq', '2.1', 33, 'jeeny', 'OFFER_DETECTED', 500, 'ep0', 'fa600000-0000-0000-0000-000000000004'),
       (gen_random_uuid(), now(), 'f6f6f6f6f6f6f6f6', 'sabbaq', '2.1', 33, 'jeeny', 'OFFER_DETECTED', 500, 'ep' || current_setting('test.v2'), 'fa600000-0000-0000-0000-000000000004');
select pg_temp.expect_ep((select round(sum(offers)) from private.engine_policy_rows(6)
    where driver = 'fa600000-0000-0000-0000-000000000004') <= 200, 'one driver adds at most 200 over all tags');
delete from public.offer_telemetry_events where correlation_id = 'f6f6f6f6f6f6f6f6';

insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    event_count, config_version, ingested_by)
select gen_random_uuid(), now(), c.cid, 'sabbaq', '2.1', 33, 'jeeny', s.stage, s.n, c.tag, c.driver
from (values ('a1a1a1a1a1a1a1a1', 'ep' || current_setting('test.v3'), 'fa600000-0000-0000-0000-000000000002'::uuid),
             ('b2b2b2b2b2b2b2b2', 'ep' || current_setting('test.v3'), 'fa600000-0000-0000-0000-000000000003'::uuid),
             ('c3c3c3c3c3c3c3c3', 'ep' || current_setting('test.v1'), 'fa600000-0000-0000-0000-000000000001'::uuid),
             ('d4d4d4d4d4d4d4d4', 'ep' || current_setting('test.v1'), 'fa600000-0000-0000-0000-000000000004'::uuid)) c(cid, tag, driver)
cross join lateral (values ('OFFER_DETECTED', case when c.tag = 'ep' || current_setting('test.v3') then 20 else 40 end),
                           ('OFFER_NOT_PARSED', case when c.tag = 'ep' || current_setting('test.v3') then 30 else 2 end)) s(stage, n);
select pg_temp.expect_ep(private.engine_policy_guard() like 'guard:read%', 'the guard rolls it back');
select pg_temp.expect_ep((select status = 'rolled_back' and end_reason like 'guard:read%' from public.engine_policies
    where version = current_setting('test.v3')::int), 'recorded with its reason');
select pg_temp.expect_ep(exists (select 1 from public.driver_notifications where driver_id = 'fa600000-0000-0000-0000-000000000001'
    and title = 'تراجع تلقائي عن سياسة المحرك'), 'the administrator is told');
select pg_temp.expect_ep((select status from public.engine_policies where version = current_setting('test.v1')::int) = 'active',
    'the active policy is untouched by a candidate rollback');
select pg_temp.expect_ep(exists (select 1 from public.audit_log where action = 'engine_policy_rollback' and actor is null
    and target = current_setting('test.v3')), 'the guard is in the audit log');

-- Numbers per policy for the administration.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa600000-0000-0000-0000-000000000001', false);
-- The driver who forged 5000 misses weighs 200/5002 in every tag since 0081 (one weight per driver), so v1 has
-- 40 + 40 * 0.04 offers.
select pg_temp.expect_ep((select (n ->> 'offers')::int = 42 and (n ->> 'devices')::int = 2
    from jsonb_array_elements(public.admin_engine_policy_stats(6)) n where n ->> 'tag' = 'ep' || current_setting('test.v1')), 'stats per policy');
reset role;
