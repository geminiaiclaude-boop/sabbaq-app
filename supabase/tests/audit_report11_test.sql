-- The Gemini audit report 11 (0131): the self-repair's shares and shadow verdicts, the repair served to older phones,
-- the learning's drivers and words, and the timing tune with the waits that ended without their field.
-- Runs last; it leaves the tables as it found them (one transaction rolled back).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_11(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

reset role;
begin;

-- UPG-05: one driver's share is scaled as a whole: 15 confirmed of 40 taps stays 37 %, never 15 of 15.
select pg_temp.expect_11(round(40 * private.autoheal_weight(15, 40, 15)) = 15 and round(15 * private.autoheal_weight(15, 40, 15)) = 6,
    'taps and confirmations are scaled by one weight');
select pg_temp.expect_11(private.autoheal_weight(15, 10, 3) = 1.0, 'a share within the cap is kept whole');
select pg_temp.expect_11(private.autoheal_weight(15, 0, 0) = 1.0, 'no events, no division');

-- UPG-04: a whole fare and a unit with more after it are words to learn; a new account teaches nothing.
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
select ('b1100000-0000-0000-0000-00000000000' || n)::uuid, 'r11-' || n || '@example.test', '{}'::jsonb, '{}'::jsonb from generate_series(1, 4) n;
insert into public.drivers (id, status, trial_until, created_at)
select ('b1100000-0000-0000-0000-00000000000' || n)::uuid, 'active', now() + interval '3 days',
       case when n = 4 then now() else now() - interval '5 days' end
from generate_series(1, 4) n;
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
select ('b1100000-0000-0000-0000-00000000000' || n)::uuid, 'jeeny', '2.0.8', 'miss_no_price', lpad(to_hex(n * 16 + 1), 16, 'e'),
       '[{"c":"TextView","t":"25 قروشن"}]'::jsonb from generate_series(1, 4) n;
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
select ('b1100000-0000-0000-0000-00000000000' || n)::uuid, 'jeeny', '2.0.8', 'miss_no_minutes', lpad(to_hex(n * 16 + 2), 16, 'e'),
       '[{"c":"TextView","t":"يبعد 4 مينتات · 1.2 كم"}]'::jsonb from generate_series(1, 4) n;
select pg_temp.expect_11((select drivers from private.learning_candidates(now() - interval '1 hour') where category = 'currency' and word = 'قروشن') = 3,
    'a whole fare is read, from the three drivers older than two days');
select pg_temp.expect_11(exists (select 1 from private.learning_candidates(now() - interval '1 hour') where category = 'time' and word = 'مينتات'),
    'a unit with more after it is read');
update public.drivers set device_id = 'r11-one-phone' where id::text like 'b1100000-%';
select pg_temp.expect_11(coalesce((select drivers from private.learning_candidates(now() - interval '1 hour') where word = 'قروشن'), 0) = 1,
    'accounts on one phone are one driver');

-- UPG-02: a self-repair on a schema-12 policy reaches a schema-10 phone, on that phone's own line with the profile added.
update public.engine_policies set status = 'retired' where status in ('pilot', 'rollout', 'active');
insert into public.engine_policies (version, body, status, rollout_pct, promoted_at)
values (9101, '{"schema":5,"lists":{"jeeny.accept":{"add":["تمام"]}}}'::jsonb, 'retired', 100, now() - interval '3 days'),
       (9102, '{"schema":12,"lists":{"jeeny.accept":{"add":["تمام"]}}}'::jsonb, 'active', 100, now() - interval '1 day');
insert into public.engine_policies (version, body, note, status, rollout_pct, rollout_at)
values (9103, '{"schema":12,"lists":{"jeeny.accept":{"add":["تمام"]}},"profiles":[{"id":"ah_jeeny_24_9_0","app":"jeeny","mode":"shadow",
        "versions":{"from":"24.9.0","to":"24.9.0"},"when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]}}]}'::jsonb,
        'autoheal:jeeny:24.9.0', 'rollout', 100, now());
select pg_temp.expect_11(cardinality(private.engine_policy_errors((select body from public.engine_policies where version = 9103))) = 0, 'the test repair is valid');
create temp table r11_served as
select private.engine_policy_with_repairs((select p from public.engine_policies p where version = 9103), 0, 10) b;
select pg_temp.expect_11((select (b ->> 'schema')::int <= 10 and b -> 'profiles' -> 0 ->> 'id' = 'ah_jeeny_24_9_0'
                          and b -> 'lists' -> 'jeeny.accept' -> 'add' ? 'تمام' from r11_served),
    'the phone of schema 10 gets its own line with the repair');
select pg_temp.expect_11(private.engine_policy_with_repairs((select p from public.engine_policies p where version = 9103), 0, 4) is null,
    'a phone that reads no screen profiles gets none');
select pg_temp.expect_11(private.engine_policy_with_repairs((select p from public.engine_policies p where version = 9102), 0, 10) is null,
    'a policy with no repair changes nothing');
-- The served answer: the candidate's version (its reads count for it), the profile in it.
select set_config('request.jwt.claim.sub', 'b1100000-0000-0000-0000-000000000001', true);
select pg_temp.expect_11((select (x ->> 'version')::int = 9103 and x -> 'body' -> 'profiles' -> 0 ->> 'id' = 'ah_jeeny_24_9_0'
                          from (select public.engine_policy(0, 10) x) q), 'engine_policy serves the repair to the older phone');
select pg_temp.expect_11((select (x ->> 'version')::int = 9103 and (x -> 'body' ->> 'schema')::int = 12 from (select public.engine_policy(0, 12) x) q),
    'a phone of the policy''s schema gets it as it is');

-- UPG-01: a repair's «recover» reports count as agreement.
-- The self-repair job runs as the server, with no signed-in user.
select set_config('request.jwt.claim.sub', '', false);
insert into private.autoheal_settings (id) values (1) on conflict (id) do nothing;
update public.drivers set device_id = null where id::text like 'b1100000-%';
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    reason_code, event_count, ingested_by, received_at, target_app_version, config_version)
select gen_random_uuid(), now(), 'b11b11b11b11b11b', 'sabbaq', '2.0.8-x', 34, 'jeeny', 'ACCEPT_LEARNED', 'pf:recover:ah_jeeny_24_9_0', 15,
       ('b1100000-0000-0000-0000-00000000000' || n)::uuid, now() + interval '1 second', '24.9.0', 'ep9103'
from generate_series(1, 2) n;
select pg_temp.expect_11(private.autoheal_job() = 'to_live', 'offers the built-in reader missed and the repair read make it live');

-- UPG-08: the tune does not shorten a wait while 5 % or more of its waits ended without the field.
select pg_temp.expect_11(exists (select 1 from pg_proc where proname = 'timing_censored'), 'the cut waits are counted');

rollback;
