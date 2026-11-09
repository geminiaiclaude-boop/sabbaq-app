-- The engine heals itself (0058): a broken ride-app version is found, a profile is checked and published in shadow,
-- becomes live when it agrees, and is approved when its taps confirm; a bad profile is refused.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ah(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

reset role;
delete from public.engine_policies;
delete from private.autoheal_log;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('58000000-0000-0000-0000-000000000001', 'ah-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, trial_until) values
    ('58000000-0000-0000-0000-000000000001', 'سائق الإصلاح', 'active', now() + interval '3 days') on conflict (id) do nothing;

-- Jeeny 24.1.0 breaks accepting: 9 taps, none confirmed.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at, target_app_version, config_version) values
    (gen_random_uuid(), now(), 'a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'CLICK_RESULT', 'gesture', null, 9, '58000000-0000-0000-0000-000000000001', now() - interval '1 hour', '24.1.0', 'ep0'),
    (gen_random_uuid(), now(), 'a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'CONFIRMATION_TIMEOUT', 'offer_disappeared_after_click', null, 9, '58000000-0000-0000-0000-000000000001', now() - interval '1 hour', '24.1.0', 'ep0');

select pg_temp.expect_ah(private.autoheal_job() = 'requested:jeeny:24.1.0', 'the broken version is found and the function asked');
select pg_temp.expect_ah(private.autoheal_job() = 'healthy', 'the same version is asked once a day');

-- Only the database's secret opens the door.
do $$ begin
    perform public.autoheal_submit('wrong', 'jeeny', '24.1.0', '{}'::jsonb);
    raise exception 'EXPECTATION FAILED: a wrong secret was let in';
exception when insufficient_privilege then null;
end $$;

create temp table ah_secret as select secret from private.autoheal_secret;
-- A profile that fails the phones' rules is refused and never published.
select pg_temp.expect_ah((public.autoheal_submit((select secret from ah_secret), 'jeeny', '24.1.0',
    '{"when":[{"regex":".*"}],"accept":{"find":[{"starts":"قبول العرض"}]}}'::jsonb) ->> 'error') = 'invalid', 'a bad profile is refused');
select pg_temp.expect_ah(not exists (select 1 from public.engine_policies), 'nothing was published');

-- A good one is published in shadow, whatever mode or id the model wrote.
create temp table ah_res as select public.autoheal_submit((select secret from ah_secret), 'jeeny', '24.1.0',
    '{"id":"evil","mode":"live","when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}],"climb":3,"max_share":0.25,"point":"label"}}'::jsonb, 'claude-opus-5-5') r;
select pg_temp.expect_ah((select (r ->> 'ok')::boolean from ah_res), 'a good profile is accepted');
select pg_temp.expect_ah((select body -> 'profiles' -> 0 ->> 'mode' from public.engine_policies where status = 'rollout') = 'shadow', 'published in shadow only');
select pg_temp.expect_ah((select body -> 'profiles' -> 0 ->> 'id' from public.engine_policies where status = 'rollout') = 'ah_jeeny_24_1_0', 'the engine names the profile');
select pg_temp.expect_ah((select body ->> 'schema' from public.engine_policies where status = 'rollout') = '5', 'schema 5');
select pg_temp.expect_ah(private.autoheal_job() = 'shadow_waiting', 'too few shadow reads to decide');

-- 19 of 20 shadow reads agree: it goes live.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at, target_app_version, config_version)
select gen_random_uuid(), now(), 'a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5', 'sabbaq', '2.0.6-x', 34, 'jeeny', 'ACCEPT_LEARNED', x.reason, null, x.n,
       '58000000-0000-0000-0000-000000000001', now(), '24.1.0', 'ep' || p.version
from public.engine_policies p, (values ('pf:agree:ah_jeeny_24_1_0', 19), ('pf:differ:ah_jeeny_24_1_0', 1)) x(reason, n) where p.status = 'rollout';
select pg_temp.expect_ah(private.autoheal_job() = 'to_live', 'agreeing in shadow makes it live');
select pg_temp.expect_ah((select body -> 'profiles' -> 0 ->> 'mode' from public.engine_policies where status = 'rollout') = 'live', 'the candidate is now live');

-- Its taps confirm on that version: approved for every phone.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at, target_app_version, config_version)
select gen_random_uuid(), now(), 'a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5', 'sabbaq', '2.0.6-x', 34, 'jeeny', x.stage, x.reason, null, x.n,
       '58000000-0000-0000-0000-000000000001', now() + interval '1 second', '24.1.0', 'ep' || p.version
from public.engine_policies p, (values ('CLICK_RESULT', 'semantic', 12), ('CONFIRMATION_CONFIRMED', 'post_click_confirmed', 10)) x(stage, reason, n) where p.status = 'rollout';
select pg_temp.expect_ah(private.autoheal_job() = 'approved', 'confirming taps approve it');
select pg_temp.expect_ah((select body -> 'profiles' -> 0 ->> 'mode' from public.engine_policies where status = 'active') = 'live', 'the approved policy carries the live profile');
select pg_temp.expect_ah((select array_agg(stage order by id) from private.autoheal_log) = array['requested', 'invalid', 'shadow', 'live', 'approved'], 'every step is logged');

-- The owner's switch stops it all.
update private.autoheal_settings set enabled = false;
select pg_temp.expect_ah(private.autoheal_job() = 'off', 'the switch turns it off');
update private.autoheal_settings set enabled = true;

delete from public.offer_telemetry_events where ingested_by = '58000000-0000-0000-0000-000000000001';
delete from public.engine_policies;
delete from private.autoheal_log;
delete from public.drivers where id = '58000000-0000-0000-0000-000000000001';
delete from auth.users where id = '58000000-0000-0000-0000-000000000001';
