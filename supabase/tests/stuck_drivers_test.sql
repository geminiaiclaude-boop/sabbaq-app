-- The administration sees each stuck driver and the step they stopped at (0086), and only the administration.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_sd(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

create or replace function pg_temp.hb(p_driver text, p_detail text) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at)
    values (gen_random_uuid(), now(), 'e8e8e8e8e8e8e8e8e8e8e8e8e8e8e8' || right(p_driver, 2), 'sabbaq', '2.0.4-x', 34, 'jeeny', 'HEARTBEAT', 'ok', p_detail, 1, p_driver::uuid, now())
$$;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('86000000-0000-0000-0000-000000000001', 'sd-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('86000000-0000-0000-0000-000000000002', 'sd-a11y@example.test', '{}'::jsonb, '{}'::jsonb),
    ('86000000-0000-0000-0000-000000000003', 'sd-silent@example.test', '{}'::jsonb, '{}'::jsonb),
    ('86000000-0000-0000-0000-000000000004', 'sd-ok@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.admins (user_id) values ('86000000-0000-0000-0000-000000000001') on conflict do nothing;
insert into public.drivers (id, full_name, phone, status, trial_until) values
    ('86000000-0000-0000-0000-000000000002', 'خدمة الوصول', '+966500000086', 'active', now() + interval '5 days'),
    ('86000000-0000-0000-0000-000000000003', 'صامت', null, 'active', now() + interval '5 days'),
    ('86000000-0000-0000-0000-000000000004', 'يقبل', null, 'active', now() + interval '5 days') on conflict (id) do nothing;
select pg_temp.hb('86000000-0000-0000-0000-000000000002', 'a11y=0,svc=0,act=1,dis=1,ses=1,lic=1');
select pg_temp.hb('86000000-0000-0000-0000-000000000004', 'a11y=1,svc=1,act=1,dis=1,ses=1,lic=1');
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, event_count, ingested_by, received_at)
values (gen_random_uuid(), now(), 'e8e8e8e8e8e8e8e8e8e8e8e8e8e8e804', 'sabbaq', '2.0.4-x', 34, 'jeeny', 'CONFIRMATION_CONFIRMED', 'ok', 1,
        '86000000-0000-0000-0000-000000000004', now());

-- Served to no account since 0137 (audit 14 D-01): read here as the owner, the journey page's reference.
select set_config('request.jwt.claim.sub', '86000000-0000-0000-0000-000000000001', false);
select set_config('test.sd', public.admin_stuck_drivers(30)::text, false);
reset role;
select pg_temp.expect_sd((select x ->> 'step' = 'a11y_off' and x ->> 'phone' = '+966500000086' from jsonb_array_elements(current_setting('test.sd')::jsonb) x
    where x ->> 'id' = '86000000-0000-0000-0000-000000000002'), 'a driver «on» with Accessibility off is at that step');
select pg_temp.expect_sd((select x ->> 'step' = 'no_report' from jsonb_array_elements(current_setting('test.sd')::jsonb) x
    where x ->> 'id' = '86000000-0000-0000-0000-000000000003'), 'a driver whose app never reported is at the first step');
select pg_temp.expect_sd(not exists (select 1 from jsonb_array_elements(current_setting('test.sd')::jsonb) x
    where x ->> 'id' = '86000000-0000-0000-0000-000000000004'), 'a driver with a confirmed accept is not stuck');

set role authenticated;
select set_config('request.jwt.claim.sub', '86000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_stuck_drivers(30);
    raise exception 'EXPECTATION FAILED: a driver read the list';
exception when insufficient_privilege or raise_exception then
    if sqlerrm like 'EXPECTATION FAILED%' then raise; end if;
end $$;
reset role;
delete from public.offer_telemetry_events where ingested_by::text like '86000000-%';
