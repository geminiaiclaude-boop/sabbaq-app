-- Learning from offers a driver accepted by hand (0023). Run after fleet_learning_test.sql.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_manual(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then
        raise exception 'EXPECTATION FAILED: %', p_what;
    end if;
end;
$$;
grant execute on function pg_temp.expect_manual(boolean, text) to authenticated, anon;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
values ('f1ea0000-0000-0000-0000-000000000001', 'manual-1@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
       ('f1ea0000-0000-0000-0000-000000000002', 'manual-2@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, status, trial_until)
values ('f1ea0000-0000-0000-0000-000000000001', 'active', now() + interval '3 days'),
       ('f1ea0000-0000-0000-0000-000000000002', 'active', now() + interval '3 days')
on conflict (id) do update set status = 'active', trial_until = excluded.trial_until;
-- The fleet learns from drivers older than two days, one count per device (0131).
update public.drivers set created_at = now() - interval '3 days' where id::text like 'f1ea0000-%';

-- One driver's plain miss proposes nothing; one driver's manual accept does.
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
values ('f1ea0000-0000-0000-0000-000000000002', 'jeeny', '2.0.5', 'miss_no_minutes', 'e1e1e1e1e1e1e1e1', '[{"c":"TextView","t":"4 دقايقه"}]'::jsonb),
       ('f1ea0000-0000-0000-0000-000000000001', 'jeeny', '2.0.5', 'manual_no_minutes', 'e2e2e2e2e2e2e2e2', '[{"c":"TextView","t":"6 دقيقتان"}]'::jsonb),
       ('f1ea0000-0000-0000-0000-000000000001', 'jeeny', '2.0.5', 'manual_no_accept', 'e3e3e3e3e3e3e3e3',
        '[{"c":"MaterialButton","k":true,"e":true,"t":"وافق على الرحلة"}]'::jsonb);
select private.learn_from_fleet();
select pg_temp.expect_manual(not exists (select 1 from public.lexicon_proposals where word = 'دقايقه'), 'one driver''s plain miss proposes nothing');
select pg_temp.expect_manual((select confirmed_by_manual and status = 'shadow' from public.lexicon_proposals where word = 'دقيقتان'),
    'a manual accept proposes its time word from one driver');
select pg_temp.expect_manual((select confirmed_by_manual from public.lexicon_proposals where word = 'وافق على الرحلة'),
    'a manual accept proposes its accept word');

-- 0047: what Jeeny's Compose screen really sends: a plain TextView label, and a time word after a known word.
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
values ('f1ea0000-0000-0000-0000-000000000001', 'jeeny', '2.0.6', 'manual_no_accept', 'e4e4e4e4e4e4e4e4',
        '[{"c":"View","k":true,"b":[0,2000,1080,2200],"p":-1},{"c":"TextView","t":"وافق الان","b":[100,2050,900,2150],"p":0},{"c":"TextView","t":"اااا, ااا"},{"c":"TextView","t":"aaaa."}]'::jsonb),
       ('f1ea0000-0000-0000-0000-000000000001', 'jeeny', '2.0.6', 'manual_no_minutes', 'e5e5e5e5e5e5e5e5',
        '[{"c":"TextView","t":"يبعُد 7 دقيقتين"}]'::jsonb);
select private.learn_from_fleet();
select pg_temp.expect_manual(exists (select 1 from public.lexicon_proposals where word = 'وافق الان' and category = 'accept'), 'a Compose label is proposed');
select pg_temp.expect_manual(exists (select 1 from public.lexicon_proposals where word = 'دقيقتين' and category = 'time'), 'a time word after a known word is proposed');
select pg_temp.expect_manual(not exists (select 1 from public.lexicon_proposals where word in ('اااا, ااا', 'aaaa.')), 'a mask with punctuation is never proposed');

-- Two shadow reads: the word waits for the administration, it is never adopted on its own.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, event_count, detail, ingested_by)
select gen_random_uuid(), now(), 'c0ffee00c0ffee00c0ffee00c0ffeea1', 'app.sabbaq', '2.0.5', 34, 'jeeny', 'ACCEPT_LEARNED',
       'shadow_hit:' || sl.version || ':t' || sl.idx, 2,
       'lv=' || sl.version || ',c=t,i=' || sl.idx, 'f1ea0000-0000-0000-0000-000000000001'
from public.shadow_slots sl join public.lexicon_proposals p on p.id = sl.proposal_id
where p.word = 'دقيقتان' and sl.version = (private.shadow_lexicon_row() ->> 'version')::int;
select private.learn_from_fleet();
select pg_temp.expect_manual((select status from public.lexicon_proposals where word = 'دقيقتان') = 'awaiting_approval',
    'a manual-only time word waits for the administration');
select pg_temp.expect_manual(not ((private.shared_lexicon_row() -> 'time') @> '["دقيقتان"]'), 'not live before approval');

-- The administration sees where the proposal came from (admin of fleet_learning_test.sql).
set role authenticated;
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000001', false);
select pg_temp.expect_manual(exists (select 1 from jsonb_array_elements(public.admin_lexicon_proposals()) e
    where e ->> 'word' = 'دقيقتان' and (e -> 'confirmed_by_manual')::boolean), 'administration sees the manual-accept origin');
reset role;
