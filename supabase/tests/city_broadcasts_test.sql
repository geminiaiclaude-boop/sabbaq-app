-- 0219: the administration's road alert for a city, and a notification to the drivers of a city.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_cb(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_cb(boolean, text) to authenticated, anon;
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('21900000-0000-0000-0000-0000000000a1', 'cb-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21900000-0000-0000-0000-000000000001', 'cb-riyadh@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21900000-0000-0000-0000-000000000002', 'cb-jeddah@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21900000-0000-0000-0000-000000000003', 'cb-moved@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('21900000-0000-0000-0000-0000000000a1');
insert into public.drivers (id, full_name, status, trial_until) values
    ('21900000-0000-0000-0000-000000000001', 'Riyadh Driver', 'active', now() + interval '3 days'),
    ('21900000-0000-0000-0000-000000000002', 'Jeddah Driver', 'active', now() + interval '3 days'),
    ('21900000-0000-0000-0000-000000000003', 'Moved Driver', 'active', now() + interval '3 days');
-- The phones' region reports: the moved driver was in Riyadh and is in Jeddah now (the newest report counts).
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at) values
    (gen_random_uuid(), now(), 'cbcbcbcbcbcbcbcbcbcbcbcbcbcbcbcb', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'DEVICE_INFO', 'region', 'cc=sa,city=cbtown,fix=3', 1, '21900000-0000-0000-0000-000000000001', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'cbcbcbcbcbcbcbcbcbcbcbcbcbcbcbcb', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'DEVICE_INFO', 'region', 'cc=sa,city=cbport,fix=3', 1, '21900000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'cbcbcbcbcbcbcbcbcbcbcbcbcbcbcbcb', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'DEVICE_INFO', 'region', 'cc=sa,city=cbtown,fix=3', 1, '21900000-0000-0000-0000-000000000003', now() - interval '3 days'),
    (gen_random_uuid(), now(), 'cbcbcbcbcbcbcbcbcbcbcbcbcbcbcbcb', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'DEVICE_INFO', 'region', 'cc=sa,city=cbport,fix=3', 1, '21900000-0000-0000-0000-000000000003', now() - interval '2 hours');

-- A Riyadh driver listens to road alerts.
set role authenticated;
select set_config('request.path', '', false);
select set_config('request.jwt.claim.sub', '21900000-0000-0000-0000-000000000001', false);
select public.road_alerts_listen('cbtown', true);
reset role;
update private.road_alert_listeners set city_since = now() - interval '2 hours';

-- The administration's road alert: a pin in Riyadh, marked «by_admin», wakes the Riyadh listener.
set role authenticated;
select set_config('request.jwt.claim.sub', '21900000-0000-0000-0000-0000000000a1', false);
create temp table cb_alert as select public.admin_create_road_alert('cbtown', 'checkpoint', 24.7, 46.6, 'King Fahd Rd', 'حملة تفتيش', 3) r;
reset role;
select pg_temp.expect_cb((select (r ->> 'ok')::boolean and (r ->> 'listeners')::int = 1 from cb_alert), 'the alert is placed and wakes one listener');
select pg_temp.expect_cb((select by_admin and reporter_id is null and expires_at between now() + interval '170 minutes' and now() + interval '190 minutes'
    from public.road_alerts where id = (select (r ->> 'id')::uuid from cb_alert)), 'by the administration, no reporter, 3 hours');
select pg_temp.expect_cb((select count(*) = 1 from public.push_queue where reason = 'road_alert'
    and driver_id = '21900000-0000-0000-0000-000000000001'), 'the Riyadh listener is woken');
select pg_temp.expect_cb(exists (select 1 from public.audit_log where action = 'create_road_alert'), 'written in the audit log');

-- The driver sees it marked, not as their own, and can say it is still there.
set role authenticated;
select set_config('request.jwt.claim.sub', '21900000-0000-0000-0000-000000000001', false);
create temp table cb_list as select public.list_active_road_alerts('cbtown') r;
create temp table cb_vote as select public.vote_road_alert((select (r ->> 'id')::uuid from cb_alert), 'still_there') r;
reset role;
select pg_temp.expect_cb((select bool_and((e ->> 'by_admin')::boolean and not (e ->> 'mine')::boolean)
    from cb_list, jsonb_array_elements(r) e), 'shown as the administration''s, not the driver''s own');
select pg_temp.expect_cb((select (r ->> 'still_there_count')::int = 1 from cb_vote), 'a driver votes on it as on any report');

-- A driver's own report beside it is their «still there» on it, not a second pin.
set role authenticated;
select set_config('request.jwt.claim.sub', '21900000-0000-0000-0000-000000000001', false);
create temp table cb_merge as select public.create_road_alert('checkpoint', 24.7001, 46.6001, null, null, 'cbtown') r;
reset role;
select pg_temp.expect_cb((select (r ->> 'merged')::boolean from cb_merge), 'merged into the administration''s alert');

-- A driver cannot place one, and the hours are checked.
set role authenticated;
select set_config('request.jwt.claim.sub', '21900000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_create_road_alert('cbtown', 'police', 24.7, 46.6, null, null, 2);
    raise exception 'EXPECTATION FAILED: a driver placed an administration alert';
exception when sqlstate '42501' then null; end $$;
select set_config('request.jwt.claim.sub', '21900000-0000-0000-0000-0000000000a1', false);
do $$ begin
    perform public.admin_create_road_alert('cbtown', 'police', 24.7, 46.6, null, null, 48);
    raise exception 'EXPECTATION FAILED: 48 hours was taken';
exception when sqlstate '22023' then null; end $$;

-- The cities and a notification to one: the newest report decides the moved driver's city.
create temp table cb_cities as select public.admin_driver_cities() r;
create temp table cb_count as select public.admin_segment_count('city:cbport') n;
create temp table cb_send as select public.admin_notify_segment('city:cbport', 'تنبيه جدة', 'نص التنبيه لسائقي جدة', 'info', null, 1,
    '21900000-0000-0000-0000-00000000c001'::uuid) r;
reset role;
select pg_temp.expect_cb((select (e ->> 'drivers')::int = 2 from cb_cities, jsonb_array_elements(r) e where e ->> 'city' = 'cbport'), 'Jeddah holds two drivers');
select pg_temp.expect_cb((select (e ->> 'drivers')::int = 1 from cb_cities, jsonb_array_elements(r) e where e ->> 'city' = 'cbtown'), 'Riyadh one');
select pg_temp.expect_cb((select n = 2 from cb_count), 'the count before sending');
select pg_temp.expect_cb((select (r ->> 'ok')::boolean and (r ->> 'count')::int = 2 from cb_send), 'sent to the two');
select pg_temp.expect_cb((select count(*) = 2 from public.driver_notifications where title = 'تنبيه جدة'
    and driver_id in ('21900000-0000-0000-0000-000000000002', '21900000-0000-0000-0000-000000000003')), 'only Jeddah''s drivers');
set role authenticated;
select set_config('request.jwt.claim.sub', '21900000-0000-0000-0000-0000000000a1', false);
do $$ begin
    perform public.admin_segment_count('city:Bad City');
    raise exception 'EXPECTATION FAILED: a bad city name was taken';
exception when sqlstate '22023' then null; end $$;
reset role;
