-- 0125: three server defects of the batch-12 audit. Runs after learning_candidates_test.sql (reuses its samples, where
-- «انطلقنا» is a new accept word) and login_health_test.sql.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_af(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

-- A7-03: a list holding a JSON null in a policy in force does not stop the learning from offering a new word.
reset role;
begin;
update public.engine_policies set status = 'retired' where status in ('pilot', 'rollout');
insert into public.engine_policies (body, status) values ('{"schema":6,"lists":{"jeeny.accept":{"add":null,"remove":["foo"]}}}'::jsonb, 'pilot');
select pg_temp.expect_af((select count(*) > 0 from private.learning_candidates(now() - interval '1 hour') where word = 'انطلقنا'),
    'a null list in a policy keeps the new words');
insert into public.engine_policies (body, status) values ('{"schema":6,"lists":{"jeeny.time":{"add":["انطلقنا"]}}}'::jsonb, 'draft');
update public.engine_policies set status = 'retired' where status = 'pilot';
update public.engine_policies set status = 'pilot' where status = 'draft' and body -> 'lists' ? 'jeeny.time';
select pg_temp.expect_af((select count(*) = 0 from private.learning_candidates(now() - interval '1 hour') where word = 'انطلقنا'),
    'a word the policy in force already adds is no new word');
rollback;

-- A7-02: an anonymous caller's long text is cut before any pattern; a flood of one cause keeps the newest report.
reset role;
delete from private.login_failures;
set role anon;
select public.report_login_failure('google', 'flood_x', 500, null, repeat('a', 2000000), null, '2.0.7', 'x', 33);
reset role;
select pg_temp.expect_af((select count(*) = 1 and max(length(detail)) <= 200 from private.login_failures where code = 'flood_x'), 'the long text is cut');
do $$ begin
    for i in 1..16 loop
        perform set_config('request.headers', json_build_object('cf-connecting-ip', '10.0.0.' || i)::text, true);
        for j in 1..20 loop
            perform public.report_login_failure('google', 'flood_y', 500, null, 'f', null, '2.0.7', 'x', 33);
        end loop;
    end loop;
    perform set_config('request.headers', json_build_object('cf-connecting-ip', '10.0.9.9')::text, true);
    perform public.report_login_failure('google', 'flood_y', 500, null, 'the real one', null, '2.0.7', 'x', 33);
end $$;
-- The bounds are kept by the 15-minute trim since 0129 (audit 06 F-03).
select private.login_failures_trim();
select pg_temp.expect_af((select count(*) <= 300 from private.login_failures where code = 'flood_y'), 'the bound per cause holds');
select pg_temp.expect_af(exists (select 1 from private.login_failures where code = 'flood_y' and detail = 'the real one'),
    'the newest report gets in after a flood');
delete from private.login_failures;

-- A7-04: a number another account holds is not bound to a new phone account.
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('12500000-0000-0000-0000-000000000001', 'af-a@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12500000-0000-0000-0000-000000000002', 'af-b@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, phone) values ('12500000-0000-0000-0000-000000000001', 'Holder Driver', 'active', '+966512345609');
select pg_temp.expect_af((public.phone_access_bind('+966512345609', '12500000-0000-0000-0000-000000000002', null, null, 'secret-pass-1', 'Second Driver')
    ->> 'error') = 'taken', 'a number another account holds is refused under the lock');
select pg_temp.expect_af(not exists (select 1 from private.phone_accounts where user_id = '12500000-0000-0000-0000-000000000002'),
    'and nothing was bound');
delete from public.drivers where id::text like '12500000-%';
delete from auth.users where id::text like '12500000-%';

-- A8-02: the self-repair's check refuses what the phone refuses.
select pg_temp.expect_af(cardinality(private.profile_errors(
    '{"id":"ok_1","app":"jeeny","when":[{"text":"قبول العرض"}],"accept":{"find":[{"text":"قبول العرض"}],"climb":2},"price":{"find":[{"contains":"ر.س"}]}}'::jsonb)) = 0,
    'a profile the phone reads passes');
select pg_temp.expect_af('accept' = any (private.profile_errors('{"id":"a_1","app":"jeeny","when":[{"text":"x"}],"accept":{"climb":2}}'::jsonb)),
    'an accept rule without its selectors is refused');
select pg_temp.expect_af('accept' = any (private.profile_errors('{"id":"a_2","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}],"climb":"2"}}'::jsonb)),
    'a climb written as text is refused');
select pg_temp.expect_af('price' = any (private.profile_errors('{"id":"a_3","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]},"price":{"find":[]}}'::jsonb)),
    'a field without selectors is refused');
select pg_temp.expect_af('app' = any (private.profile_errors('{"id":"a_4","app":"uber","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}}'::jsonb)),
    'an app the phone does not know is refused');
select pg_temp.expect_af(cardinality(private.profile_errors('{"id":"b_1","app":"jeeny","mode":"block","when":[{"text":"x"}]}'::jsonb)) = 0,
    'a block profile needs no accept rule, as on the phone');

-- A8-01: unregistered numbers asked about count as failures, and the sender is stored keyed, never as given.
reset role;
delete from private.phone_access_attempts;
do $$ begin
    for i in 1..30 loop
        perform public.phone_access_decide('05529900' || lpad(i::text, 2, '0'), null, null, null, null, 'check', 'af-enum');
    end loop;
end $$;
select pg_temp.expect_af(public.phone_access_decide('0552990099', null, null, null, null, 'check', 'af-enum') ->> 'decision' = 'limited',
    'asking about thirty unregistered numbers stops the sender');
select pg_temp.expect_af(not exists (select 1 from private.phone_access_attempts where sender = 'af-enum'), 'the sender is stored keyed');
select pg_temp.expect_af(public.phone_access_decide('0552990098', null, null, null, null, 'check', 'af-other') ->> 'decision' = 'check',
    'another sender is not stopped');
delete from private.phone_access_attempts;

-- A7-05: a wait longer than six digits is no sample (it overflowed int and stopped the tuning).
reset role;
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    reason_code, detail, latency_ms, event_count, ingested_by, received_at)
select gen_random_uuid(), now(), 'a705a705a705a705', 'sabbaq', '2.0.6-20261120.1000', 33, 'jeeny', 'CLICK_RESULT', 'semantic',
       'ph=0,pa=99999999999', 150, 1, d.id, now()
from public.drivers d where d.status = 'active' limit 1;
select pg_temp.expect_af((select count(*) = 0 from private.timing_samples(7) where pa > 999999), 'an overflowing wait is not read');
delete from public.offer_telemetry_events where correlation_id = 'a705a705a705a705';

-- A7-07: misses scaled to offers never grow past the misses; every hash has a share.
select pg_temp.expect_af(private.misses_per_offer(10, 2, 20) = 10, 'misses never multiplied');
select pg_temp.expect_af(private.misses_per_offer(10, 20, 2) = 1, 'misses per offer still scaled down');
select pg_temp.expect_af(mod(abs((-2147483648)::int::bigint), 100) = 48, 'the smallest hash has a bucket');

-- A7-08: the block reason in drivers.note is closed to drivers; the rest of their row is not.
select pg_temp.expect_af(not has_column_privilege('authenticated', 'public.drivers', 'note', 'select'), 'note closed to drivers');
select pg_temp.expect_af(has_column_privilege('authenticated', 'public.drivers', 'id', 'select'), 'their own row still readable');
