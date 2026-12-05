-- Audit 21 (0146): the engine, telemetry and statistics reads, and the timing tuning switch.
reset role;
create or replace function pg_temp.expect21(ok boolean, what text) returns void language plpgsql as $$
begin
    if ok is not true then raise exception 'EXPECTATION FAILED: %', what; end if;
end $$;
grant execute on function pg_temp.expect21(boolean, text) to authenticated, anon;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data, last_sign_in_at) values
    ('a2110000-0000-0000-0000-000000000001', 'a21-admin@test.invalid', '{"provider":"google"}', '{}', now()),
    ('a2110000-0000-0000-0000-000000000002', 'a21-driver@test.invalid', '{"provider":"google"}', '{}', now()),
    ('a2110000-0000-0000-0000-000000000003', 'a21-support@test.invalid', '{"provider":"google"}', '{}', null)
on conflict do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('a2110000-0000-0000-0000-000000000002', 'A21 Driver', 'active', now() + interval '3 days')
on conflict (id) do nothing;
insert into public.admins (user_id) values ('a2110000-0000-0000-0000-000000000001') on conflict do nothing;
insert into public.admins (user_id, role) values ('a2110000-0000-0000-0000-000000000003', 'support') on conflict do nothing;

create or replace function pg_temp.tel21(p_stage text, p_reason text, p_provider text, p_ago interval, p_n int default 1) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code,
        event_count, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), now() - p_ago, 'f21f21f21f21f21f21f21f21f21f21f2', 'sabbaq', '2.0.9-20261127.1000', 34, p_provider, p_stage, p_reason,
            p_n, 'a2110000-0000-0000-0000-000000000002', now() - p_ago, '24.2.0', 'ep7')
$$;
-- A profile live two days ago and shadow (agree) today: its mode now is shadow.
select pg_temp.tel21('ACCEPT_LEARNED', 'pf:live:p21', 'jeeny', interval '2 days');
select pg_temp.tel21('ACCEPT_LEARNED', 'pf:agree:p21', 'jeeny', interval '1 hour');
select pg_temp.tel21('ACCEPT_LEARNED', 'pf:cut:p21', 'jeeny', interval '30 minutes');
-- Bolt failing beside Jeeny.
select pg_temp.tel21('OFFER_DETECTED', 'new_offer', 'jeeny', interval '1 hour', 20);
select pg_temp.tel21('OFFER_NOT_PARSED', 'no_minutes', 'bolt', interval '1 hour', 15);
select pg_temp.tel21('ACCEPT_LEARNED', 'rc_ready', 'jeeny', interval '1 hour', 3);
select pg_temp.tel21('ACCEPT_LEARNED', 'notif_offer', 'jeeny', interval '1 hour', 4);

set role authenticated;
select set_config('request.jwt.claim.sub', 'a2110000-0000-0000-0000-000000000001', false);

select pg_temp.expect21((select e ->> 'mode' = 'shadow' from jsonb_array_elements(public.admin_profile_latest(7)) e where e ->> 'id' = 'p21'),
    'the newest outcome decides the mode, and a cut is not a mode');
select pg_temp.expect21((select (e ->> 'read_misses')::int > 0 and (e ->> 'offers')::int = 0
    from jsonb_array_elements(public.admin_overview_by_app(24)) e where e ->> 'provider' = 'bolt'), 'Bolt on its own line');
select pg_temp.expect21(jsonb_typeof(public.admin_autoheal_health()) = 'object', 'the self-repair health answers');
select pg_temp.expect21(jsonb_array_length(public.admin_stats_builds(7)) >= 1, 'the builds are listed alone');
select pg_temp.expect21((public.admin_sign_ins(7) ->> 'sign_ins')::int >= 2, 'the sign-ins are counted');
select pg_temp.expect21(exists (select 1 from jsonb_array_elements(public.admin_code_engine_stats(24)) e where e ->> 'outcome' = 'rc_ready' and e ->> 'tag' = 'ep7'),
    'the code engine per policy');
select pg_temp.expect21(exists (select 1 from jsonb_array_elements(public.admin_notification_funnel(7)) e where e ->> 'outcome' = 'notif_offer'),
    'the notification path apart');
select pg_temp.expect21(public.admin_engine_policies() is not null, 'the policy list answers');

-- The timing tuning: a full administrator switches it, audited; a limited one is refused.
select public.admin_set_timing_autotune(false);
reset role;
select pg_temp.expect21((select value = 'false'::jsonb from public.app_config where key = 'timing_autotune'), 'the tuning is off');
select pg_temp.expect21(exists (select 1 from public.audit_log where action = 'timing_autotune'), 'and it is audited');
update public.app_config set value = 'true'::jsonb where key = 'timing_autotune';
set role authenticated;
select set_config('request.jwt.claim.sub', 'a2110000-0000-0000-0000-000000000003', false);
select set_config('request.path', '/rpc/admin_set_timing_autotune', false);
do $$ begin
    perform public.admin_set_timing_autotune(false);
    raise exception 'EXPECTATION FAILED: a support administrator switched the tuning';
exception when sqlstate '42501' then null; end $$;
select set_config('request.path', '/rpc/admin_overview_by_app', false);
select pg_temp.expect21(jsonb_typeof(public.admin_overview_by_app(24)) = 'array', 'support reads the per-app overview');
reset role;
select set_config('request.path', '', false);
delete from public.admins where user_id = 'a2110000-0000-0000-0000-000000000003';
