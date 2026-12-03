-- 0102/0103: an upgrade rolled out to every phone is promoted at once and watched 48 hours; a policy that drops something
-- is judged on its traffic since the rollout; a regression is withdrawn, before or after promotion.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ap(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

-- Two phones' traffic under a tag: offers, confirmed and unconfirmed taps each, received at the given time.
create or replace function pg_temp.traffic(p_tag text, p_at timestamptz, p_offers int, p_conf int, p_unconf int) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
        event_count, config_version, ingested_by, received_at)
    select gen_random_uuid(), p_at, 'a7a7a7a7a7a7a7a7', 'sabbaq', '2.1', 33, 'jeeny', s.stage, s.n, p_tag, d.id, p_at
    from (values ('7a000000-0000-0000-0000-000000000001'::uuid), ('7a000000-0000-0000-0000-000000000002'::uuid)) d(id)
    cross join lateral (values ('OFFER_DETECTED', p_offers), ('CONFIRMATION_CONFIRMED', p_conf), ('CONFIRMATION_TIMEOUT', p_unconf)) s(stage, n)
    where s.n > 0
$$;

create or replace function pg_temp.reset() returns void language sql as $$
    delete from public.offer_telemetry_events where correlation_id = 'a7a7a7a7a7a7a7a7';
    delete from public.engine_policies where version between 900 and 999;
$$;

reset role;
-- The guard and the self-repair run with no signed-in user: no account left set by an earlier file in the same run.
select set_config('request.jwt.claim.sub', '', false);
delete from public.engine_policies;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('7a000000-0000-0000-0000-000000000001', 'ap-driver1@example.test', '{}'::jsonb, '{}'::jsonb),
    ('7a000000-0000-0000-0000-000000000002', 'ap-driver2@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('7a000000-0000-0000-0000-000000000001', 'سائق هـ', 'active', now() + interval '3 days'),
    ('7a000000-0000-0000-0000-000000000002', 'سائق و', 'active', now() + interval '3 days') on conflict (id) do nothing;
update public.app_config set value = '1'::jsonb where key = 'min_version_code';

-- An upgrade (keeps every word the active policy has, adds one) out to every phone: promoted at once, no wait.
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at) values
    (901, '{"schema":1,"lists":{"jeeny.accept":{"add":["خذ"]}}}', 'active', 100, now() - interval '3 days');
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at) values
    (902, '{"schema":1,"lists":{"jeeny.accept":{"add":["خذ"]},"jeeny.rule":{"add":["رسالة قبول"]}}}', 'rollout', 100, now() - interval '10 minutes');
-- Gemini 279 #132 (0202): not on no data; once it read the guard's minimum (30 offers on two phones) under its rollout.
select pg_temp.expect_ap(private.engine_policy_guard() = 'healthy:soaking', 'an upgrade with no reading yet waits');
select pg_temp.traffic('ep902', now() - interval '5 minutes', 15, 0, 0);
select pg_temp.expect_ap(private.engine_policy_guard() = 'promoted:902', 'an upgrade out to every phone is promoted once it read 30 offers on two phones');
select pg_temp.expect_ap((select status from public.engine_policies where version = 902) = 'active', 'it is the active policy');
select pg_temp.expect_ap((select end_reason from public.engine_policies where version = 901) = 'replaced:902', 'the old one is retired, replaced by it');
select pg_temp.expect_ap(exists (select 1 from public.audit_log where action = 'engine_policy_promote' and target = '902' and detail ->> 'base' = 'upgrade'),
    'the promotion is in the audit log as an upgrade');

-- Watched for 48 hours: too little traffic says nothing; worse than the policy before it, the previous one comes back.
select pg_temp.expect_ap(private.engine_policy_guard() = 'watching', 'a fresh promotion is watched');
select pg_temp.traffic('ep901', now() - interval '5 hours', 40, 43, 7);
select pg_temp.traffic('ep902', now() - interval '2 minutes', 40, 24, 16);
select pg_temp.expect_ap(private.engine_policy_guard() = 'guard:confirmed 60% vs 86%', 'a promoted upgrade that is worse is undone');
select pg_temp.expect_ap((select status from public.engine_policies where version = 901) = 'active', 'the previous policy is active again');
select pg_temp.expect_ap((select status from public.engine_policies where version = 902) = 'rolled_back', 'the upgrade is rolled back');
select pg_temp.expect_ap(exists (select 1 from public.audit_log where action = 'engine_policy_rollback' and target = '902' and detail ->> 'auto' = 'true'),
    'the automatic rollback is in the audit log');

-- After 48 hours the watch is over.
select pg_temp.reset();
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at, promoted_at) values
    (903, '{"schema":1}', 'active', 100, now() - interval '4 days', now() - interval '3 days');
select pg_temp.expect_ap(private.engine_policy_guard() = 'no_candidate', 'an old promotion is no longer watched');

-- An upgrade out to part of the phones is never promoted by itself.
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at) values (904, '{"schema":1}', 'rollout', 50, now() - interval '2 days');
select pg_temp.expect_ap(private.engine_policy_guard() = 'too_little', 'a partial rollout is not promoted');

-- A policy that drops something waits for the acknowledgement, then for a day of traffic since its rollout.
select pg_temp.reset();
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at) values
    (911, '{"schema":1,"lists":{"jeeny.accept":{"add":["خذ","وافق"]}}}', 'active', 100, now() - interval '5 days');
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at) values
    (912, '{"schema":1,"lists":{"jeeny.accept":{"add":["خذ"]}}}', 'rollout', 100, now() - interval '26 hours');
select pg_temp.expect_ap(private.engine_policy_guard() = 'healthy:drops_live', 'what drops a working word is not promoted unacknowledged');
update public.engine_policies set drops_ack = true where version = 912;
-- A quiet fleet: no 6 hours hold 30 tap outcomes, the day since the rollout does; 89% against 85% before.
select pg_temp.traffic('ep911', now() - interval '30 hours', 40, 17, 3);
select pg_temp.traffic('ep912', now() - interval '20 hours', 20, 6, 1);
select pg_temp.traffic('ep912', now() - interval '12 hours', 20, 5, 0);
select pg_temp.traffic('ep912', now() - interval '2 hours', 20, 6, 1);
select pg_temp.expect_ap(private.engine_policy_guard() = 'promoted:912', 'promotion counts the traffic since the rollout');
select pg_temp.expect_ap(exists (select 1 from public.audit_log where action = 'engine_policy_promote' and target = '912' and (detail ->> 'outcomes')::numeric = 38),
    'the audit log says how many outcomes it was judged on');

-- Lower acceptance than before is never promoted.
select pg_temp.reset();
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at) values
    (921, '{"schema":1,"lists":{"jeeny.accept":{"add":["خذ","وافق"]}}}', 'active', 100, now() - interval '5 days');
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at, drops_ack) values
    (922, '{"schema":1}', 'rollout', 100, now() - interval '26 hours', true);
select pg_temp.traffic('ep921', now() - interval '30 hours', 40, 17, 3);
select pg_temp.traffic('ep922', now() - interval '20 hours', 40, 16, 4);
select pg_temp.expect_ap(private.engine_policy_guard() = 'healthy:not_better', 'a lower acceptance is not promoted');

-- A candidate's regression in its last 6 hours is withdrawn against the policy before it.
select pg_temp.reset();
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at) values (931, '{"schema":1}', 'active', 100, now() - interval '5 days');
insert into public.engine_policies (version, body, status, rollout_pct, rollout_at) values (932, '{"schema":1}', 'rollout', 100, now() - interval '2 hours');
select pg_temp.traffic('ep931', now() - interval '5 hours', 40, 43, 7);
select pg_temp.traffic('ep932', now() - interval '1 hour', 40, 24, 16);
select pg_temp.expect_ap(private.engine_policy_guard() = 'guard:confirmed 60% vs 86%', 'a worse candidate is withdrawn before any promotion');
select pg_temp.expect_ap((select status from public.engine_policies where version = 932) = 'rolled_back', 'recorded as rolled back');

-- A self-repair candidate (0058: the active policy plus a shadow profile, out to every phone) is the self-repair's (0107).
select pg_temp.reset();
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at) values (941, '{"schema":1}', 'active', 100, now() - interval '5 days');
insert into public.engine_policies (version, body, note, status, rollout_pct, rollout_at) values
    (942, '{"schema":1}', 'autoheal:jeeny:24.2.0 · claude-code', 'rollout', 100, now() - interval '10 minutes');
select pg_temp.expect_ap(private.engine_policy_guard() = 'healthy:autoheal_owns', 'the guard leaves a self-repair candidate to the self-repair');
select pg_temp.expect_ap((select status from public.engine_policies where version = 942) = 'rollout', 'still a candidate, so it can go live');

select pg_temp.reset();
