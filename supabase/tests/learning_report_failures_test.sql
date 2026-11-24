-- The learning report's «where reading fails» lists failures of running builds only (0079).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_lr(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

-- Earlier suites in the chain define their own ev with other parameter names.
drop function if exists pg_temp.ev(text, text, text, integer);
create or replace function pg_temp.ev(p_app text, p_stage text, p_reason text, p_n integer) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, detail, event_count, ingested_by, received_at, target_app_version, config_version)
    values (gen_random_uuid(), now(), 'd8d8d8d8d8d8d8d8d8d8d8d8d8d8d8d8', 'sabbaq', p_app, 34, 'jeeny', p_stage, p_reason, null, p_n, null, now(), '99.9.9', 'ep0')
$$;

reset role;
update public.app_config set value = '3609444'::jsonb where key = 'min_version_code';
select pg_temp.ev('2.0.4-20261112.2000', 'OFFER_NOT_PARSED', 'online_screen', 500);
select pg_temp.ev('2.0.4-20261112.2000', 'ROOT_UNAVAILABLE', 'other_app', 400);
select pg_temp.ev('2.0.3-20261104.1518', 'OFFER_NOT_PARSED', 'no_accept', 300);
select pg_temp.ev('2.0.4-20261112.2000', 'OFFER_NOT_PARSED', 'no_accept', 7);

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('5d000000-0000-0000-0000-000000000001', 'lr-admin@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.admins (user_id) values ('5d000000-0000-0000-0000-000000000001') on conflict do nothing;
select set_config('request.jwt.claims', '{"sub":"5d000000-0000-0000-0000-000000000001","role":"authenticated"}', false);
select set_config('request.jwt.claim.sub', '5d000000-0000-0000-0000-000000000001', false);

create temp table lr as select m from jsonb_array_elements(public.admin_learning_report() -> 'misses') m where m ->> 'target_app_version' = '99.9.9';
select pg_temp.expect_lr((select count(*) from lr) = 1, 'only the running build''s real failure is listed');
select pg_temp.expect_lr((select (m ->> 'count')::int from lr) = 7 and (select m ->> 'reason_code' from lr) = 'no_accept', 'it is the no_accept of 2.0.4');

reset role;
update public.app_config set value = '1'::jsonb where key = 'min_version_code';
delete from public.offer_telemetry_events where correlation_id = 'd8d8d8d8d8d8d8d8d8d8d8d8d8d8d8d8';
delete from public.admins where user_id = '5d000000-0000-0000-0000-000000000001';
