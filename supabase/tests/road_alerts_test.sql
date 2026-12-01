-- 0149 (audit 31-10): road alerts for active subscribers, city listeners woken, votes extend or close, the switch.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ra(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ra(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('14900000-0000-0000-0000-000000000001', 'ra-a@example.test', '{}'::jsonb, '{}'::jsonb),
    ('14900000-0000-0000-0000-000000000002', 'ra-b@example.test', '{}'::jsonb, '{}'::jsonb),
    ('14900000-0000-0000-0000-000000000003', 'ra-c@example.test', '{}'::jsonb, '{}'::jsonb),
    ('14900000-0000-0000-0000-000000000004', 'ra-x@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, trial_until) values
    ('14900000-0000-0000-0000-000000000001', 'Road A', 'active', now() + interval '3 days'),
    ('14900000-0000-0000-0000-000000000002', 'Road B', 'active', now() + interval '3 days'),
    ('14900000-0000-0000-0000-000000000003', 'Road C', 'active', now() + interval '3 days'),
    ('14900000-0000-0000-0000-000000000004', 'Road Expired', 'active', now() - interval '3 days');

set role authenticated;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000002', false);
select public.road_alerts_listen('riyadh', true);
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000003', false);
select public.road_alerts_listen('jeddah', true);
reset role;
update private.road_alert_listeners set city_since = now() - interval '2 hours';
set role authenticated;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000001', false);
create temp table ra_made as select public.create_road_alert('checkpoint', 24.7, 46.6, 'King Fahd Rd', null, 'riyadh') r;
reset role;
select pg_temp.expect_ra((select count(*) = 1 from public.push_queue where reason = 'road_alert'
    and driver_id = '14900000-0000-0000-0000-000000000002'), 'the Riyadh listener is woken');
select pg_temp.expect_ra((select count(*) = 0 from public.push_queue where reason = 'road_alert'
    and driver_id in ('14900000-0000-0000-0000-000000000003', '14900000-0000-0000-0000-000000000001')), 'not Jeddah, not the reporter');

set role authenticated;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000002', false);
create temp table ra_list as select public.list_active_road_alerts('riyadh') r;
create temp table ra_still as select public.vote_road_alert((select (r ->> 'id')::uuid from ra_made), 'still_there') r;
create temp table ra_gone1 as select public.vote_road_alert((select (r ->> 'id')::uuid from ra_made), 'gone') r;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000003', false);
do $$ begin
    perform public.vote_road_alert((select (r ->> 'id')::uuid from ra_made), 'gone');
    raise exception 'EXPECTATION FAILED: a Jeddah driver does not vote on a Riyadh report';
exception when sqlstate '42501' then null; end $$;
-- Moving to Riyadh now is no vote on a report made before: a city said after the report does not count.
create temp table ra_move as select public.road_alerts_listen('riyadh', true) r;
do $$ begin
    perform public.vote_road_alert((select (r ->> 'id')::uuid from ra_made), 'gone');
    raise exception 'EXPECTATION FAILED: a driver who came to the city after the report does not vote on it';
exception when sqlstate '42501' then null; end $$;
select public.road_alerts_listen('riyadh', false);
create temp table ra_back as select public.road_alerts_listen('jeddah', true) r;
reset role;
select pg_temp.expect_ra((select (r ->> 'ok')::boolean from ra_move), 'a first move of city is taken');
select pg_temp.expect_ra((select r ->> 'error' = 'city_change_too_soon' from ra_back), 'the city does not change again within the hour, even after switching alerts off and on');
update private.road_alert_listeners set city = 'riyadh', active = true, city_since = now() - interval '2 hours'
 where driver_id = '14900000-0000-0000-0000-000000000003';
set role authenticated;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000003', false);
create temp table ra_gone2 as select public.vote_road_alert((select (r ->> 'id')::uuid from ra_made), 'gone') r;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.create_road_alert('speed_camera', 24.7, 46.6, null, null, 'riyadh');
    raise exception 'EXPECTATION FAILED: only the reference''s two kinds';
exception when sqlstate '22023' then null; end $$;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000004', false);
do $$ begin
    perform public.list_active_road_alerts('riyadh');
    raise exception 'EXPECTATION FAILED: no trial or plan, no alerts';
exception when sqlstate '42501' then null; end $$;
reset role;

select pg_temp.expect_ra((select jsonb_array_length(r) = 1 and r -> 0 ->> 'category' = 'checkpoint' from ra_list), 'the city''s active report is listed');
select pg_temp.expect_ra((select (r ->> 'still_there_count')::int = 1 from ra_still), 'a «still there» vote counts');
select pg_temp.expect_ra((select (r ->> 'gone_count')::int = 1 and r ->> 'status' = 'active' from ra_gone1), 'one «gone» (a changed vote) keeps it');
select pg_temp.expect_ra((select r ->> 'status' = 'cleared' from ra_gone2), '«gone» from two drivers closes it');

-- The administration's switch turns the whole feature off.
update public.app_config set value = '{"enabled": false, "ttl_minutes": 60}'::jsonb where key = 'road_alerts';
set role authenticated;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.list_active_road_alerts('riyadh');
    raise exception 'EXPECTATION FAILED: the switch is off';
exception when sqlstate '42501' then null; end $$;
reset role;
update public.app_config set value = '{"enabled": true, "ttl_minutes": 60}'::jsonb where key = 'road_alerts';
select pg_temp.expect_ra(not has_function_privilege('anon', 'public.create_road_alert(text,double precision,double precision,text,text,text)', 'execute'),
    'not for anonymous callers');

-- 0162 (audit 31-10): a second report of the same checkpoint is a «still there» on the first, no second pin or wake-up.
reset role;
delete from public.push_queue where reason = 'road_alert';
set role authenticated;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000001', false);
create temp table rm_first as select public.create_road_alert('police', 24.8, 46.7, null, null, 'riyadh') r;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000002', false);
create temp table rm_second as select public.create_road_alert('police', 24.8010, 46.7008, null, null, 'riyadh') r;
create temp table rm_far as select public.create_road_alert('police', 24.83, 46.73, null, null, 'riyadh') r;
reset role;
select pg_temp.expect_ra((select (r ->> 'merged')::boolean and r ->> 'id' = (select r ->> 'id' from rm_first) from rm_second), 'a report 130 m away joins the first');
select pg_temp.expect_ra((select (r ->> 'still_there_count')::int = 1 from rm_second), 'as a «still there»');
select pg_temp.expect_ra((select r ->> 'merged' is null from rm_far), 'a report 4 km away is its own');
select pg_temp.expect_ra((select count(*) = 1 from public.push_queue where reason = 'road_alert' and driver_id = '14900000-0000-0000-0000-000000000002'),
    'the merged report woke nobody again');

-- 0163: a driver of another city merging into a Riyadh report does not vote on it.
update private.road_alert_listeners set city = 'jeddah' where driver_id = '14900000-0000-0000-0000-000000000003';
delete from private.road_alert_votes where driver_id = '14900000-0000-0000-0000-000000000003';
set role authenticated;
select set_config('request.jwt.claim.sub', '14900000-0000-0000-0000-000000000003', false);
create temp table rm_outsider as select public.create_road_alert('police', 24.8005, 46.7004, null, null, 'riyadh') r;
reset role;
select pg_temp.expect_ra((select (r ->> 'still_there_count')::int = 1 from rm_outsider), 'a driver of another city adds no vote');
select pg_temp.expect_ra(not exists (select 1 from private.road_alert_votes where driver_id = '14900000-0000-0000-0000-000000000003'),
    'and no vote row is written for them');
