-- 0132: a candidate two independent phones refuse is rolled back at once; the active one is told about once a day.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_11r(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

reset role;
begin;
insert into private.autoheal_settings (id) values (1) on conflict (id) do nothing;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
select ('b1200000-0000-0000-0000-00000000000' || n)::uuid, 'r11b-' || n || '@example.test', '{}'::jsonb, '{}'::jsonb from generate_series(1, 2) n;
insert into public.drivers (id, status, trial_until, created_at)
select ('b1200000-0000-0000-0000-00000000000' || n)::uuid, 'active', now() + interval '3 days', now() - interval '5 days' from generate_series(1, 2) n;
update public.engine_policies set status = 'retired' where status in ('pilot', 'rollout');
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at) values (9201, '{"schema":1}', 'rollout', 100, now());
create or replace function pg_temp.refuse(p_driver text, p_version int) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
        reason_code, detail, event_count, ingested_by, received_at)
    values (gen_random_uuid(), now(), 'b12b12b12b12b12b', 'sabbaq', '2.0.8-x', 34, 'jeeny', 'UPDATE_STATE', 'policy_refused',
            'v=' || p_version || ',e=schema', 1, p_driver::uuid, now() + interval '1 second')
$$;
select pg_temp.refuse('b1200000-0000-0000-0000-000000000001', 9201);
select pg_temp.expect_11r(private.engine_policy_fastfail() = 'ok', 'one phone is not enough');
select pg_temp.refuse('b1200000-0000-0000-0000-000000000002', 9201);
select pg_temp.expect_11r(private.engine_policy_fastfail() = 'rolled_back:9201', 'two independent phones roll the candidate back');
select pg_temp.expect_11r((select status from public.engine_policies where version = 9201) = 'rolled_back', 'it is rolled back');
-- A refusal of another version counts for nothing («v=92011» is not 9201).
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at) values (9202, '{"schema":1}', 'rollout', 100, now());
select pg_temp.refuse('b1200000-0000-0000-0000-000000000001', 92021);
select pg_temp.refuse('b1200000-0000-0000-0000-000000000002', 92021);
select pg_temp.expect_11r(private.engine_policy_fastfail() = 'ok', 'only its own version counts');
rollback;
