-- 0118: the «رحلة السائق» page. Its new drivers give exactly the card's numbers (0071), the added stages never break
-- the chain, each driver's step is the driver page's (0092), the active scope is the stuck drivers' cohort (0086),
-- contacts are kept, guidance reaches only the drivers sent to; for the administration only.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_jp(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_jp(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('11800000-0000-0000-0000-000000000001', 'jp-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('11800000-0000-0000-0000-000000000002', 'jp-ok@example.test', '{}'::jsonb, '{}'::jsonb),
    ('11800000-0000-0000-0000-000000000003', 'jp-a11y@example.test', '{}'::jsonb, '{}'::jsonb),
    ('11800000-0000-0000-0000-000000000004', 'jp-noaccess@example.test', '{}'::jsonb, '{}'::jsonb),
    ('11800000-0000-0000-0000-000000000005', 'jp-banned@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('11800000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, phone, status, trial_until, created_at) values
    ('11800000-0000-0000-0000-000000000001', 'Admin', null, 'active', now() + interval '3 days', now() - interval '1 day'),
    ('11800000-0000-0000-0000-000000000002', 'Accepting', '966500000002', 'active', now() + interval '3 days', now() - interval '2 days'),
    ('11800000-0000-0000-0000-000000000003', 'No a11y', '966500000003', 'active', now() + interval '3 days', now() - interval '1 day'),
    ('11800000-0000-0000-0000-000000000005', 'Banned', null, 'banned', now() + interval '3 days', now() - interval '1 day');
insert into public.drivers (id, full_name, created_at) values ('11800000-0000-0000-0000-000000000004', 'No access', now() - interval '1 day');
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, latency_ms, ingested_by, received_at) values
    (gen_random_uuid(), now(), 'a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'HEARTBEAT', 'ok', 'dis=1,a11y=1,svc=1,act=1', 1, null, '11800000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1', 'sabbaq', '2.0.7-x', 34, 'jeeny', 'OFFER_DETECTED', 'new_offer', null, 1, null, '11800000-0000-0000-0000-000000000002', now() - interval '30 hours'),
    (gen_random_uuid(), now(), 'a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1', 'sabbaq', '2.0.7-x', 34, 'jeeny', 'CONFIRMATION_CONFIRMED', 'ok', null, 1, null, '11800000-0000-0000-0000-000000000002', now() - interval '36 hours'),
    (gen_random_uuid(), now(), 'b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2', 'sabbaq', '2.0.7-x', 34, 'sabbaq', 'HEARTBEAT', 'ok', 'dis=1,a11y=0,act=0', 1, null, '11800000-0000-0000-0000-000000000003', now() - interval '2 hours');

set role authenticated;
select set_config('request.jwt.claim.sub', '11800000-0000-0000-0000-000000000003', false);
do $$ begin
    perform public.admin_driver_journeys('new', 30);
    raise exception 'EXPECTATION FAILED: a driver read the page';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    perform public.admin_journey_guide(array['11800000-0000-0000-0000-000000000003'::uuid], 'a11y_off', 'Title', 'Body text', 'open_setup', gen_random_uuid());
    raise exception 'EXPECTATION FAILED: a driver sent guidance';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    insert into public.driver_journey_contacts (driver_id, step, channel) values (auth.uid(), 'a11y_off', 'call');
    raise exception 'EXPECTATION FAILED: a driver wrote the contacts table';
exception when insufficient_privilege then null;
end $$;

select set_config('request.jwt.claim.sub', '11800000-0000-0000-0000-000000000001', false);
-- The card's function serves no account since 0137 (audit 14 D-01); it stays the reference the page is held to.
reset role;
create temp table jp_card as select public.admin_onboarding_funnel(30) f;
set role authenticated;
create temp table jp_page as select public.admin_driver_journeys('new', 30) p;
create temp table jp_active as select public.admin_driver_journeys('active', 30) p;
create temp table jp_bad as select public.admin_driver_journeys('everyone', 30) p;
create temp table jp_steps as select (d ->> 'id')::uuid id, d ->> 'step' step,
    public.admin_driver_journey((d ->> 'id')::uuid) ->> 'step' page_step
    from jp_page, jsonb_array_elements(p -> 'drivers') d where d ->> 'id' like '11800000-%';
create temp table jp_id as select gen_random_uuid() id;
create temp table jp_send as select public.admin_journey_guide(array['11800000-0000-0000-0000-000000000003'::uuid, '11800000-0000-0000-0000-000000000005'::uuid],
    'a11y_off', 'خطوتك التالية', 'فعّل خدمة الوصول لسبّاق.', 'open_setup', (select id from jp_id)) g;
create temp table jp_again as select public.admin_journey_guide(array['11800000-0000-0000-0000-000000000003'::uuid, '11800000-0000-0000-0000-000000000005'::uuid],
    'a11y_off', 'خطوتك التالية', 'فعّل خدمة الوصول لسبّاق.', 'open_setup', (select id from jp_id)) g;
create temp table jp_banned as select public.admin_journey_guide(array['11800000-0000-0000-0000-000000000005'::uuid], 'a11y_off', 'Hello', 'Open Sabbaq.', null, gen_random_uuid()) g;
create temp table jp_ok_step as select public.admin_journey_guide(array['11800000-0000-0000-0000-000000000002'::uuid], 'ok', 'Hello', 'Open Sabbaq.', null, gen_random_uuid()) g;
create temp table jp_call as select public.admin_journey_contact('11800000-0000-0000-0000-000000000003', 'a11y_off', 'call') c;
create temp table jp_call_bad as select public.admin_journey_contact('11800000-0000-0000-0000-000000000003', 'a11y_off', 'sms') c;
create temp table jp_after as select public.admin_driver_journeys('new', 30) p;
reset role;

-- The page's drivers give the card's numbers, step by step, by the card's own chain (0071).
create temp table jp_rows as select d from jp_page, jsonb_array_elements(p -> 'drivers') d;
select pg_temp.expect_jp((select count(*) from jp_rows) = (select (f ->> 'signed_up')::int from jp_card), 'signed up: the page and the card agree');
select pg_temp.expect_jp((select count(*) filter (where (d ->> 'access')::boolean) from jp_rows) = (select (f ->> 'access')::int from jp_card), 'access agrees');
select pg_temp.expect_jp((select count(*) filter (where (d ->> 'access')::boolean and (d ->> 'app_on')::boolean) from jp_rows) = (select (f ->> 'app_on')::int from jp_card), 'app on agrees');
select pg_temp.expect_jp((select count(*) filter (where (d ->> 'access')::boolean and (d ->> 'app_on')::boolean and (d ->> 'monitoring')::boolean) from jp_rows)
    = (select (f ->> 'monitoring')::int from jp_card), 'monitoring agrees');
select pg_temp.expect_jp((select count(*) filter (where (d ->> 'access')::boolean and (d ->> 'app_on')::boolean and (d ->> 'monitoring')::boolean
    and (d ->> 'saw_offer')::boolean) from jp_rows) = (select (f ->> 'saw_offer')::int from jp_card), 'first offer agrees');
select pg_temp.expect_jp((select count(*) filter (where (d ->> 'access')::boolean and (d ->> 'app_on')::boolean and (d ->> 'monitoring')::boolean
    and (d ->> 'saw_offer')::boolean and d ->> 'first_accept' is not null) from jp_rows) = (select (f ->> 'accepted')::int from jp_card), 'first accept agrees');
select pg_temp.expect_jp((select count(*) = 4 from jp_steps), 'the four new drivers, not the admin');
select pg_temp.expect_jp((select bool_and(not (d ->> 'monitoring')::boolean or ((d ->> 'disclosure')::boolean and (d ->> 'a11y')::boolean and (d ->> 'conditions')::boolean))
    from jp_rows), 'a driver who monitored passed the three stages before it, so the card''s counts stay');
select pg_temp.expect_jp((select (d ->> 'disclosure')::boolean and not (d ->> 'a11y')::boolean and not (d ->> 'monitoring')::boolean
    from jp_rows where d ->> 'id' = '11800000-0000-0000-0000-000000000003'), 'explanation accepted, accessibility not on');
select pg_temp.expect_jp((select (d ->> 'continuing')::boolean from jp_rows where d ->> 'id' = '11800000-0000-0000-0000-000000000002'), 'an accept in 3 days: still accepting');
select pg_temp.expect_jp((select bool_and(step = page_step) from jp_steps), 'each driver''s step is the one on their own page');
select pg_temp.expect_jp((select step = 'ok' from jp_steps where id = '11800000-0000-0000-0000-000000000002'), 'the accepting driver is past every step');
select pg_temp.expect_jp((select step = 'a11y_off' from jp_steps where id = '11800000-0000-0000-0000-000000000003'), 'accessibility off is the step');
select pg_temp.expect_jp((select d ->> 'phone' = '966500000003' and d ->> 'last_seen' is not null from jp_rows where d ->> 'id' = '11800000-0000-0000-0000-000000000003'), 'the driver is named, with the last report');

select pg_temp.expect_jp((select (g ->> 'count')::int = 1 from jp_send), 'the banned driver in the list gets nothing');
select pg_temp.expect_jp((select (g ->> 'duplicate')::boolean from jp_again), 'the same send twice sends once');
select pg_temp.expect_jp((select count(*) = 1 from public.driver_notifications where driver_id = '11800000-0000-0000-0000-000000000003'), 'one notification');
select pg_temp.expect_jp((select count(*) = 0 from public.driver_notifications where driver_id = '11800000-0000-0000-0000-000000000005'), 'none to the banned driver');
select pg_temp.expect_jp((select g ->> 'error' = 'nobody' from jp_banned), 'a banned driver alone: nobody');
select pg_temp.expect_jp((select g ->> 'error' = 'bad_step' from jp_ok_step), 'nobody is guided past the last step');
select pg_temp.expect_jp((select (c ->> 'ok')::boolean from jp_call), 'a call is recorded');
select pg_temp.expect_jp((select c ->> 'error' = 'bad_step' from jp_call_bad), 'an unknown channel is refused');
select pg_temp.expect_jp((select d ->> 'contact_channel' = 'call' and (d ->> 'contacts')::int = 2
    from jp_after, jsonb_array_elements(p -> 'drivers') d where d ->> 'id' = '11800000-0000-0000-0000-000000000003'), 'the newest contact, of two');
select pg_temp.expect_jp((select d ->> 'contact_at' is null and (d ->> 'contacts')::int = 0
    from jp_after, jsonb_array_elements(p -> 'drivers') d where d ->> 'id' = '11800000-0000-0000-0000-000000000004'), 'a driver never reached has no contact');
select pg_temp.expect_jp((select p ->> 'error' = 'bad_scope' from jp_bad), 'an unknown scope is refused');
select pg_temp.expect_jp((select exists (select 1 from jsonb_array_elements(p -> 'drivers') d where d ->> 'id' = '11800000-0000-0000-0000-000000000003')
    and not exists (select 1 from jsonb_array_elements(p -> 'drivers') d where d ->> 'id' in ('11800000-0000-0000-0000-000000000004', '11800000-0000-0000-0000-000000000005'))
    from jp_active), 'the active scope: running trials and plans of active accounts only');
select pg_temp.expect_jp((select count(*) = 1 from public.audit_log where action = 'journey_guide' and actor = '11800000-0000-0000-0000-000000000001'), 'the send is audited once');

delete from public.audit_log where action = 'journey_guide' and actor = '11800000-0000-0000-0000-000000000001';
delete from public.driver_notifications where driver_id::text like '11800000-%';
delete from public.offer_telemetry_events where ingested_by::text like '11800000-%';
delete from public.drivers where id::text like '11800000-%';
delete from public.admins where user_id = '11800000-0000-0000-0000-000000000001';
delete from auth.users where id::text like '11800000-%';
select pg_temp.expect_jp((select count(*) = 0 from public.driver_journey_contacts where driver_id::text like '11800000-%'), 'contacts go with the account');
