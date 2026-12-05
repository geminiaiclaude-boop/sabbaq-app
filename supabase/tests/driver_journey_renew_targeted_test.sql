-- 0092: a driver's journey on their page (the same steps as the stuck drivers page), renewing every expired
-- subscription at once, and an announcement only one driver receives; each for the administration only.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_dj(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;
grant execute on function pg_temp.expect_dj(boolean, text) to authenticated;

create or replace function pg_temp.hb92(p_driver text, p_detail text) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at)
    values (gen_random_uuid(), now(), 'e9e9e9e9e9e9e9e9e9e9e9e9e9e9e9' || right(p_driver, 2), 'sabbaq', '2.0.4-x', 34, 'jeeny', 'HEARTBEAT', 'ok', p_detail, 1, p_driver::uuid, now())
$$;

reset role;
select set_config('request.jwt.claim.sub', '', false);
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('92000000-0000-0000-0000-000000000001', 'dj-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('92000000-0000-0000-0000-000000000002', 'dj-a11y@example.test', '{}'::jsonb, '{}'::jsonb),
    ('92000000-0000-0000-0000-000000000003', 'dj-silent@example.test', '{}'::jsonb, '{}'::jsonb),
    ('92000000-0000-0000-0000-000000000004', 'dj-ok@example.test', '{}'::jsonb, '{}'::jsonb),
    ('92000000-0000-0000-0000-000000000005', 'dj-expired@example.test', '{}'::jsonb, '{}'::jsonb),
    ('92000000-0000-0000-0000-000000000006', 'dj-banned@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.admins (user_id) values ('92000000-0000-0000-0000-000000000001') on conflict do nothing;
insert into public.drivers (id, full_name, phone, status, trial_until, pro_until) values
    ('92000000-0000-0000-0000-000000000002', 'خدمة الوصول', '+966500000092', 'active', now() + interval '5 days', null),
    ('92000000-0000-0000-0000-000000000003', 'صامت', null, 'active', now() + interval '5 days', null),
    ('92000000-0000-0000-0000-000000000004', 'يقبل', null, 'active', now() + interval '5 days', null),
    ('92000000-0000-0000-0000-000000000005', 'منتهٍ', null, 'active', now() - interval '20 days', now() - interval '2 days'),
    ('92000000-0000-0000-0000-000000000006', 'موقوف', null, 'banned', now() - interval '20 days', null) on conflict (id) do nothing;
select pg_temp.hb92('92000000-0000-0000-0000-000000000002', 'a11y=0,svc=0,act=1,dis=1,ses=1,lic=1');
select pg_temp.hb92('92000000-0000-0000-0000-000000000004', 'a11y=1,svc=1,act=1,dis=1,ses=1,lic=1');
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, event_count, ingested_by, received_at)
values (gen_random_uuid(), now(), 'e9e9e9e9e9e9e9e9e9e9e9e9e9e9e904', 'sabbaq', '2.0.4-x', 34, 'jeeny', 'OFFER_DETECTED', 'new_offer', 1,
        '92000000-0000-0000-0000-000000000004', now()),
       (gen_random_uuid(), now(), 'e9e9e9e9e9e9e9e9e9e9e9e9e9e9e904', 'sabbaq', '2.0.4-x', 34, 'jeeny', 'CONFIRMATION_CONFIRMED', 'ok', 1,
        '92000000-0000-0000-0000-000000000004', now());

set role authenticated;
select set_config('request.jwt.claim.sub', '92000000-0000-0000-0000-000000000001', false);
-- 1. The journey: the first missing step, as the stuck drivers page names it, and every step done or not.
select pg_temp.expect_dj(public.admin_driver_journey('92000000-0000-0000-0000-000000000002') ->> 'step' = 'a11y_off', 'Accessibility off is the step');
select pg_temp.expect_dj((public.admin_driver_journey('92000000-0000-0000-0000-000000000002') -> 'checks' ->> 'no_disclosure')::boolean, 'the explanation was accepted');
select pg_temp.expect_dj(not (public.admin_driver_journey('92000000-0000-0000-0000-000000000002') -> 'checks' ->> 'a11y_off')::boolean, 'Accessibility is not done');
select pg_temp.expect_dj(public.admin_driver_journey('92000000-0000-0000-0000-000000000003') ->> 'step' = 'no_report', 'a silent phone is at the first step');
select pg_temp.expect_dj(public.admin_driver_journey('92000000-0000-0000-0000-000000000004') ->> 'step' = 'ok', 'an accepting driver has gone all the way');
select pg_temp.expect_dj(public.admin_driver_journey('92000000-0000-0000-0000-000000000005') ->> 'step' = 'no_report', 'an expired driver who never reported');
select pg_temp.expect_dj(public.admin_driver_journey('92000000-0000-0000-0000-000000000009') is null, 'no such driver');
-- The journey and the stuck drivers page agree on every stuck driver (that function is the owner's reference since 0137).
reset role;
select pg_temp.expect_dj(not exists (
    select 1 from jsonb_array_elements(public.admin_stuck_drivers(30)) s
    where s ->> 'id' like '92000000-%' and s ->> 'step' <> public.admin_driver_journey((s ->> 'id')::uuid) ->> 'step'),
    'the driver page and the stuck drivers page name the same step');
set role authenticated;

-- 2. Renewing every expired subscription: a count first, then the extension; never a banned account.
select pg_temp.expect_dj((public.admin_renew_expired(30) ->> 'applied')::boolean = false, 'without apply it only counts');
select pg_temp.expect_dj((public.admin_renew_expired(30) ->> 'count')::int >= 1, 'the expired driver is counted');
select pg_temp.expect_dj(public.admin_renew_expired(0) ->> 'error' = 'bad_days', 'the days are bounded');
select pg_temp.expect_dj((public.admin_renew_expired(30, true) ->> 'applied')::boolean, 'renewed');
reset role;
select pg_temp.expect_dj((select private.plan_state(trial_until, pro_until) = 'subscribed' and pro_until > now() + interval '29 days'
    from public.drivers where id = '92000000-0000-0000-0000-000000000005'), 'the expired driver now has 30 days');
select pg_temp.expect_dj((select pro_until is null from public.drivers where id = '92000000-0000-0000-0000-000000000006'), 'a banned account is not renewed');
select pg_temp.expect_dj(exists (select 1 from public.audit_log where action = 'renew_expired' and actor = '92000000-0000-0000-0000-000000000001'
    and (detail ->> 'days')::int = 30), 'the renewal is audited once');

-- 3. An announcement for one driver: only that driver receives it.
set role authenticated;
select set_config('request.jwt.claim.sub', '92000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_dj((public.admin_announce_to_driver('92000000-0000-0000-0000-000000000004', 'لك وحدك', 'نص', 'info', 7, gen_random_uuid()) ->> 'ok')::boolean, 'sent to one driver');
select pg_temp.expect_dj(public.admin_announce_to_driver('92000000-0000-0000-0000-000000000004', '', 'نص', 'info', 7, gen_random_uuid()) ->> 'error' = 'bad_title', 'checked like any announcement');
select pg_temp.expect_dj(public.admin_announce_to_driver('92000000-0000-0000-0000-000000000009', 'x', '', 'info', 7, gen_random_uuid()) ->> 'error' = 'no_driver', 'only an existing driver');
select pg_temp.expect_dj(exists (select 1 from jsonb_array_elements(public.admin_announcements()) a
    where a ->> 'title' = 'لك وحدك' and a ->> 'audience' = 'driver' and a ->> 'driver_name' = 'يقبل'), 'the board names the driver');
select set_config('request.jwt.claim.sub', '92000000-0000-0000-0000-000000000004', false);
select pg_temp.expect_dj(exists (select 1 from jsonb_array_elements(public.announcements()) a where a ->> 'title' = 'لك وحدك'), 'the driver receives it');
select set_config('request.jwt.claim.sub', '92000000-0000-0000-0000-000000000002', false);
select pg_temp.expect_dj(not exists (select 1 from jsonb_array_elements(public.announcements()) a where a ->> 'title' = 'لك وحدك'), 'no other driver does');
-- None of it for a driver.
do $$ begin
    perform public.admin_driver_journey('92000000-0000-0000-0000-000000000004');
    raise exception 'EXPECTATION FAILED: a driver read a journey';
exception when insufficient_privilege or raise_exception then
    if sqlerrm like 'EXPECTATION FAILED%' then raise; end if;
end $$;
do $$ begin
    perform public.admin_renew_expired(30, true);
    raise exception 'EXPECTATION FAILED: a driver renewed accounts';
exception when insufficient_privilege or raise_exception then
    if sqlerrm like 'EXPECTATION FAILED%' then raise; end if;
end $$;
do $$ begin
    perform public.admin_announce_to_driver('92000000-0000-0000-0000-000000000004', 'x', '', 'info', 7, gen_random_uuid());
    raise exception 'EXPECTATION FAILED: a driver sent an announcement';
exception when insufficient_privilege or raise_exception then
    if sqlerrm like 'EXPECTATION FAILED%' then raise; end if;
end $$;
reset role;
-- The audience rule: 'driver' always names its driver.
do $$ begin
    insert into public.announcements (title, audience) values ('x', 'driver');
    raise exception 'EXPECTATION FAILED: a driver announcement without a driver';
exception when check_violation then null;
end $$;
delete from public.offer_telemetry_events where ingested_by::text like '92000000-%';
