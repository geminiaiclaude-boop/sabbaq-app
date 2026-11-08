-- New members today and over 24 hours on the home page, their list filter, and the driver page's rejection
-- reasons of the last 24 hours (0055).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_nm(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('55000000-0000-0000-0000-000000000001', 'nm-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('55000000-0000-0000-0000-000000000002', 'nm-new@example.test', '{}'::jsonb, '{}'::jsonb),
    ('55000000-0000-0000-0000-000000000003', 'nm-old@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('55000000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, status, trial_until) values
    ('55000000-0000-0000-0000-000000000002', 'عضو جديد', 'active', now() + interval '3 days'),
    ('55000000-0000-0000-0000-000000000003', 'عضو قديم', 'active', now() + interval '3 days')
on conflict (id) do update set full_name = excluded.full_name;
update public.drivers set created_at = now() - interval '1 minute' where id = '55000000-0000-0000-0000-000000000002';
update public.drivers set created_at = now() - interval '3 days' where id = '55000000-0000-0000-0000-000000000003';
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at) values
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'REJECTED', 'failed_price.p-lo-10-cur', null, 4, '55000000-0000-0000-0000-000000000002', now() - interval '1 hour'),
    (gen_random_uuid(), now(), 'cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd', 'sabbaq', '2.0.5-x', 34, 'jeeny', 'REJECTED', 'dest_excluded', null, 7, '55000000-0000-0000-0000-000000000002', now() - interval '3 days');

set role authenticated;
select set_config('request.jwt.claim.sub', '55000000-0000-0000-0000-000000000001', false);
create temp table nm_home as select public.admin_home() h;
create temp table nm_list as select public.admin_driver_list('عضو', 'new', 0, 50) l;
create temp table nm_detail as select public.admin_driver_detail('55000000-0000-0000-0000-000000000002') d;
reset role;

select pg_temp.expect_nm((select (h ->> 'new_24h')::int from nm_home) >= 1, 'the home page counts new members of the last 24 hours');
select pg_temp.expect_nm((select (h ->> 'new_today')::int from nm_home) <= (select (h ->> 'new_7d')::int from nm_home), 'today is within the week');
select pg_temp.expect_nm((select h ? 'new_today' from nm_home), 'the home page has new members today');
select pg_temp.expect_nm(exists (select 1 from nm_list, jsonb_array_elements(l -> 'items') i where i ->> 'id' = '55000000-0000-0000-0000-000000000002'),
    'the new filter lists a member created a minute ago');
select pg_temp.expect_nm(not exists (select 1 from nm_list, jsonb_array_elements(l -> 'items') i where i ->> 'id' = '55000000-0000-0000-0000-000000000003'),
    'the new filter leaves out a member of three days');
select pg_temp.expect_nm((select (l -> 'counts' ->> 'new')::int from nm_list) >= (select (l ->> 'total')::int from nm_list), 'the filter count covers its list');
select pg_temp.expect_nm((select d -> 'activity' -> 'reject_reasons_day' -> 0 ->> 'reason' from nm_detail) = 'failed_price',
    'today''s reasons hold today''s rejection');
select pg_temp.expect_nm(jsonb_array_length((select d -> 'activity' -> 'reject_reasons_day' from nm_detail)) = 1,
    'a rejection of three days ago is not today''s');
select pg_temp.expect_nm(jsonb_array_length((select d -> 'activity' -> 'reject_reasons' from nm_detail)) = 2, 'the week keeps both');

delete from public.offer_telemetry_events where ingested_by = '55000000-0000-0000-0000-000000000002';
delete from public.drivers where id in ('55000000-0000-0000-0000-000000000002', '55000000-0000-0000-0000-000000000003');
delete from public.admins where user_id = '55000000-0000-0000-0000-000000000001';
delete from auth.users where id in ('55000000-0000-0000-0000-000000000001', '55000000-0000-0000-0000-000000000002', '55000000-0000-0000-0000-000000000003');
