-- 0120: an address two drivers' phones placed in the same spot is served to every driver; one phone alone, a far
-- answer, a blocked or unpaid account, a switched-off share and a full daily cap share nothing; paid answers stay.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_gs(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_gs(boolean, text) to authenticated, anon;

reset role;
insert into private.geocode_settings (id) values (true) on conflict (id) do nothing;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('12000000-0000-0000-0000-000000000001', 'gs-a@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12000000-0000-0000-0000-000000000002', 'gs-b@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12000000-0000-0000-0000-000000000003', 'gs-c@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12000000-0000-0000-0000-000000000004', 'gs-expired@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, trial_until) values
    ('12000000-0000-0000-0000-000000000001', 'Driver Alpha', 'active', now() + interval '3 days'),
    ('12000000-0000-0000-0000-000000000002', 'Driver Bravo', 'active', now() + interval '3 days'),
    ('12000000-0000-0000-0000-000000000003', 'Driver Charlie', 'active', now() + interval '3 days'),
    ('12000000-0000-0000-0000-000000000004', 'Driver Expired', 'active', now() - interval '3 days');
-- Only accounts two days old or more share addresses (0139, audit 16).
update public.drivers set created_at = now() - interval '3 days' where id::text like '12000000-0000-0000-0000-00000000000%';
-- Gemini 279 #163 (0197): a subscriber among the people who agree, or one person more.
update public.drivers set pro_until = now() + interval '30 days' where id = '12000000-0000-0000-0000-000000000001';
insert into public.geocode_cache (key, points, source) values
    (private.geocode_fold('Paid Place') || '@24.5,46.5', '[{"lat":24.6,"lng":46.6}]'::jsonb, 'google');

set role authenticated;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000001', false);
create temp table gs_a as select public.geocode_contribute('King Fahd Rd Olaya', 24.6901, 46.6852, 24.7, 46.6) r;
create temp table gs_far as select public.geocode_contribute('Far Away Road', 26.5, 46.6852, 24.7, 46.6) r;
create temp table gs_paid as select public.geocode_contribute('Paid Place', 24.70, 46.70, 24.7, 46.6) r;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000004', false);
create temp table gs_unpaid as select public.geocode_contribute('King Fahd Rd Olaya', 24.6901, 46.6852, 24.7, 46.6) r;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000003', false);
create temp table gs_alone as select public.geocode_resolve('k', 'King Fahd Rd Olaya', 24.5, 46.5) r;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000002', false);
create temp table gs_wrong as select public.geocode_contribute('Paid Place', 24.71, 46.71, 24.7, 46.6) r;
create temp table gs_b as select public.geocode_contribute('king fahd rd olaya', 24.6905, 46.6849, 24.7, 46.6) r;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000003', false);
create temp table gs_served as select public.geocode_resolve('k', 'King Fahd Rd Olaya', 24.5, 46.5) r;
create temp table gs_paid_kept as select public.geocode_resolve('k', 'Paid Place', 24.5, 46.5) r;
-- A third phone far from the agreed spot does not move it.
create temp table gs_c as select public.geocode_contribute('King Fahd Rd Olaya', 24.80, 46.80, 24.7, 46.6) r;
reset role;

select pg_temp.expect_gs((select (r ->> 'ok')::boolean and not (r ->> 'shared')::boolean from gs_a), 'one phone alone is kept, not shared');
select pg_temp.expect_gs((select r ->> 'error' = 'invalid' from gs_far), 'a point beyond a degree of the driver is refused');
select pg_temp.expect_gs((select r ->> 'error' = 'not_eligible' from gs_unpaid), 'an account without a trial or plan shares nothing');
select pg_temp.expect_gs((select r ->> 'status' <> 'resolved' from gs_alone), 'one phone''s answer reaches nobody');
select pg_temp.expect_gs((select (r ->> 'shared')::boolean from gs_b), 'a second phone agreeing within the distance shares it, whatever the case of the text');
select pg_temp.expect_gs((select r ->> 'status' = 'resolved' and abs((r -> 'points' -> 0 ->> 'lat')::double precision - 24.6903) < 0.001 from gs_served),
    'every driver is served the agreed point');
select pg_temp.expect_gs((select (r -> 'points' -> 0 ->> 'lat')::double precision = 24.6 from gs_paid_kept), 'a paid answer is never overwritten');
select pg_temp.expect_gs((select source = 'phones' from public.geocode_cache where key = private.geocode_fold('King Fahd Rd Olaya') || '@24.5,46.5'), 'marked as the phones''');
select pg_temp.expect_gs((select (points -> 0 ->> 'lat')::double precision < 24.7 from public.geocode_cache where key = private.geocode_fold('King Fahd Rd Olaya') || '@24.5,46.5'),
    'a later far answer does not move the shared point');

-- The switch and the daily cap.
insert into public.app_config (key, value) values ('geocode_share', 'false'::jsonb) on conflict (key) do update set value = excluded.value;
set role authenticated;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000001', false);
create temp table gs_off as select public.geocode_contribute('Another Road', 24.69, 46.68, 24.7, 46.6) r;
reset role;
delete from public.app_config where key = 'geocode_share';
insert into public.app_config (key, value) values ('geocode_share_daily_cap', '2'::jsonb) on conflict (key) do update set value = excluded.value;
set role authenticated;
create temp table gs_capped as select public.geocode_contribute('Third Road', 24.69, 46.68, 24.7, 46.6) r;
reset role;
delete from public.app_config where key = 'geocode_share_daily_cap';
select pg_temp.expect_gs((select r ->> 'error' = 'disabled' from gs_off), 'the switch stops sharing');
select pg_temp.expect_gs((select r ->> 'error' = 'cap' from gs_capped), 'the daily cap holds');

-- 0160 (audit 06 H-05): a quorum of three people keeps two agreeing phones private until a third agrees.
reset role;
insert into public.app_config (key, value) values ('geocode_share_quorum', '3'::jsonb) on conflict (key) do update set value = excluded.value;
set role authenticated;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000001', false);
create temp table gq_a as select public.geocode_contribute('Quorum Street', 24.6001, 46.6001, 24.7, 46.6) r;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000002', false);
create temp table gq_b as select public.geocode_contribute('Quorum Street', 24.6003, 46.6003, 24.7, 46.6) r;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000003', false);
create temp table gq_c as select public.geocode_contribute('Quorum Street', 24.6002, 46.6002, 24.7, 46.6) r;
reset role;
select pg_temp.expect_gs((select not (r ->> 'shared')::boolean from gq_b), 'quorum three: two people share nothing');
select pg_temp.expect_gs((select (r ->> 'shared')::boolean from gq_c), 'quorum three: the third person shares it');
select pg_temp.expect_gs((select abs((points -> 0 ->> 'lat')::double precision - 24.6002) < 0.0001 from public.geocode_cache
    where key = private.geocode_fold('Quorum Street') || '@24.5,46.5'), 'the shared point is the centre of the three');
delete from public.app_config where key = 'geocode_share_quorum';

-- Gemini 279 #163: two trial accounts alone share nothing; a third person shares it.
set role authenticated;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000002', false);
create temp table gt_a as select public.geocode_contribute('Trial Only Road', 24.6101, 46.6101, 24.7, 46.6) r;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000003', false);
create temp table gt_b as select public.geocode_contribute('Trial Only Road', 24.6102, 46.6102, 24.7, 46.6) r;
reset role;
select pg_temp.expect_gs((select not (r ->> 'shared')::boolean from gt_b), 'two trial accounts alone share nothing');

-- Blocked: refused. Deleted account: its votes go with it.
reset role;
update public.drivers set status = 'banned' where id = '12000000-0000-0000-0000-000000000002';
set role authenticated;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000002', false);
create temp table gs_banned as select public.geocode_contribute('Fourth Road', 24.69, 46.68, 24.7, 46.6) r;
reset role;
select pg_temp.expect_gs((select r ->> 'error' = 'not_eligible' from gs_banned), 'a banned account shares nothing');
select pg_temp.expect_gs(not has_table_privilege('authenticated', 'private.geocode_contributions', 'select'), 'the votes are closed to drivers');
insert into public.admins (user_id) values ('12000000-0000-0000-0000-000000000003') on conflict do nothing;
set role authenticated;
select set_config('request.jwt.claim.sub', '12000000-0000-0000-0000-000000000003', false);
select public.admin_geocode_forget('King Fahd Rd Olaya');
reset role;
delete from public.admins where user_id = '12000000-0000-0000-0000-000000000003';
select pg_temp.expect_gs((select count(*) = 0 from public.geocode_cache where key like private.geocode_fold('King Fahd Rd Olaya') || '@%'), 'forgotten: the shared point is gone');
select pg_temp.expect_gs((select count(*) = 0 from private.geocode_contributions where key like private.geocode_fold('King Fahd Rd Olaya') || '@%'), 'forgotten: and its votes, so it does not come back');

delete from public.geocode_cache where key like private.geocode_fold('King Fahd Rd Olaya') || '@%' or key like private.geocode_fold('Paid Place') || '@%';
delete from private.geocode_usage where driver_id::text like '12000000-%';
delete from public.drivers where id::text like '12000000-%';
delete from auth.users where id::text like '12000000-%';
select pg_temp.expect_gs((select count(*) = 0 from private.geocode_contributions where driver_id::text like '12000000-%'), 'votes go with the account');

