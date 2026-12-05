-- 0154 (audit 31-23): avoided-area suggestions are shown only from 5 different drivers, never naming one; a spot becomes
-- a ready place and leaves the list after its end date.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_rs(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_rs(boolean, text) to authenticated, anon;
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
values ('15400000-0000-0000-0000-0000000000a1', 'rsadmin@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('15400000-0000-0000-0000-0000000000a1');
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
select ('15400000-0000-0000-0000-00000000000' || i)::uuid, 'rs' || i || '@example.test', '{}'::jsonb, '{}'::jsonb from generate_series(1, 5) i;
insert into public.drivers (id, full_name, status, trial_until)
select ('15400000-0000-0000-0000-00000000000' || i)::uuid, 'Suggest ' || i, 'active', now() + interval '3 days' from generate_series(1, 5) i;
set role authenticated;
do $$ declare i int; begin
    for i in 1..4 loop
        perform set_config('request.jwt.claim.sub', '15400000-0000-0000-0000-00000000000' || i, false);
        perform public.submit_anonymous_avoid_suggestion('riyadh', 24.7001, 46.6801);
    end loop;
end $$;
reset role;
select pg_temp.expect_rs((select count(*) = 4 from private.avoid_suggestions), 'four suggestions kept');
select pg_temp.expect_rs(not exists (select 1 from private.avoid_suggestions where driver_hash like '15400000%'), 'no account id is kept');
set role authenticated;
select set_config('request.jwt.claim.sub', '15400000-0000-0000-0000-0000000000a1', false);
create temp table rs_four as select public.admin_avoid_zone_consensus('riyadh', 30) r;
reset role;
set role authenticated;
select set_config('request.jwt.claim.sub', '15400000-0000-0000-0000-000000000005', false);
select public.submit_anonymous_avoid_suggestion('riyadh', 24.7002, 46.6802);
reset role;
set role authenticated;
select set_config('request.jwt.claim.sub', '15400000-0000-0000-0000-0000000000a1', false);
create temp table rs_five as select public.admin_avoid_zone_consensus('riyadh', 30) r;
select public.admin_promote_to_ready_zone('SA', 'riyadh', 24.70, 46.68, 0.5, 'Test spot', 'other', now() + interval '1 day');
reset role;
select pg_temp.expect_rs((select jsonb_array_length(r) = 0 from rs_four), 'four drivers: nothing shown');
select pg_temp.expect_rs((select jsonb_array_length(r) = 1 and (r -> 0 ->> 'drivers')::int = 5 from rs_five), 'five drivers: the spot is shown');
-- A promoted place with an end date in the past is gone after the daily run.
select pg_temp.expect_rs((select exists (select 1 from jsonb_array_elements(value -> 'countries' -> 'SA' -> 'zones') z where z ->> 'name' = 'Test spot')
    from public.app_config where key = 'zone_policy'), 'the place is added');
update public.app_config set value = jsonb_set(value, '{countries,SA,zones}',
    (select jsonb_agg(case when z ->> 'name' = 'Test spot' then jsonb_set(z, '{until}', to_jsonb(now() - interval '1 hour')) else z end)
       from jsonb_array_elements(value -> 'countries' -> 'SA' -> 'zones') z)) where key = 'zone_policy';
select private.ready_zones_expire();
select pg_temp.expect_rs((select not exists (select 1 from jsonb_array_elements(value -> 'countries' -> 'SA' -> 'zones') z where z ->> 'name' = 'Test spot')
    from public.app_config where key = 'zone_policy'), 'past its end date it leaves the list');
-- 0157: suggestions older than 90 days are deleted by the daily run.
update private.avoid_suggestions set at = now() - interval '91 days' where driver_hash = (select driver_hash from private.avoid_suggestions limit 1);
select private.avoid_suggestions_purge();
select pg_temp.expect_rs((select count(*) = 4 from private.avoid_suggestions), 'a suggestion older than 90 days is gone');
