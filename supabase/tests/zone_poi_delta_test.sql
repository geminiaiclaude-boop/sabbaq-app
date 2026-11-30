-- 0148 (audit 31-09): the shared address memory in a box, changed since a time, for active subscribers only.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_pd(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_pd(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('14800000-0000-0000-0000-000000000001', 'pd-a@example.test', '{}'::jsonb, '{}'::jsonb),
    ('14800000-0000-0000-0000-000000000002', 'pd-expired@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, trial_until) values
    ('14800000-0000-0000-0000-000000000001', 'Driver Delta', 'active', now() + interval '3 days'),
    ('14800000-0000-0000-0000-000000000002', 'Driver Expired', 'active', now() - interval '3 days');
insert into public.geocode_cache (key, points, source, created_at, updated_at) values
    ('pd olaya@24.5,46.5', '[{"lat":24.69,"lng":46.68}]'::jsonb, 'phones', now() - interval '2 days', now() - interval '2 days'),
    ('pd jeddah@21.5,39.0', '[{"lat":21.5,"lng":39.2}]'::jsonb, 'google', now() - interval '2 days', now() - interval '2 days'),
    ('pd once@24.5,46.5', '[{"lat":24.65,"lng":46.65}]'::jsonb, 'google', now() - interval '2 days', now() - interval '2 days');
update public.geocode_cache set hits = 5 where key = 'pd once@24.5,46.5';

set role authenticated;
select set_config('request.jwt.claim.sub', '14800000-0000-0000-0000-000000000001', false);
create temp table pd_all as select public.fetch_zone_poi_delta(24.0, 46.0, 25.0, 47.0, null) r;
create temp table pd_since as select public.fetch_zone_poi_delta(24.0, 46.0, 25.0, 47.0, now() - interval '1 day') r;
do $$ begin
    perform public.fetch_zone_poi_delta(20.0, 40.0, 25.0, 47.0, null);
    raise exception 'EXPECTATION FAILED: a box wider than three degrees is refused';
exception when sqlstate '22023' then null; end $$;
select set_config('request.jwt.claim.sub', '14800000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.fetch_zone_poi_delta(24.0, 46.0, 25.0, 47.0, null);
    raise exception 'EXPECTATION FAILED: an account without a trial or plan gets nothing';
exception when sqlstate '42501' then null; end $$;
reset role;

select pg_temp.expect_pd((select jsonb_array_length(r -> 'places') = 1 and r -> 'places' -> 0 ->> 'key' = 'pd olaya' from pd_all),
    'the places in the box only, keyed by the address without its cell; a paid answer is never sent in bulk');
select pg_temp.expect_pd((select jsonb_array_length(r -> 'places') = 0 from pd_since), 'nothing changed since the last fetch');
-- A moved point is a change: the phone that fetched before gets it again.
update public.geocode_cache set points = '[{"lat":24.70,"lng":46.69}]'::jsonb where key = 'pd olaya@24.5,46.5';
set role authenticated;
select set_config('request.jwt.claim.sub', '14800000-0000-0000-0000-000000000001', false);
create temp table pd_moved as select public.fetch_zone_poi_delta(24.0, 46.0, 25.0, 47.0, now() - interval '1 day') r;
reset role;
select pg_temp.expect_pd((select jsonb_array_length(r -> 'places') = 1 from pd_moved), 'a moved point is sent again');
-- The daily cap: the 51st call of the day gets nothing.
reset role;
update private.poi_delta_usage set calls = 50 where driver_id = '14800000-0000-0000-0000-000000000001' and day = current_date;
set role authenticated;
select set_config('request.jwt.claim.sub', '14800000-0000-0000-0000-000000000001', false);
create temp table pd_capped as select public.fetch_zone_poi_delta(24.0, 46.0, 25.0, 47.0, null) r;
reset role;
select pg_temp.expect_pd((select r ->> 'reason' = 'daily_cap' and jsonb_array_length(r -> 'places') = 0 from pd_capped), 'past 50 calls a day nothing is sent');
select pg_temp.expect_pd(not has_function_privilege('anon', 'public.fetch_zone_poi_delta(double precision,double precision,double precision,double precision,timestamptz)', 'execute'),
    'not for anonymous callers');
