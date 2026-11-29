-- Audit 20 (0145): payments, codes, zones and control.
reset role;
create or replace function pg_temp.expect20(ok boolean, what text) returns void language plpgsql as $$
begin
    if ok is not true then raise exception 'EXPECTATION FAILED: %', what; end if;
end $$;
grant execute on function pg_temp.expect20(boolean, text) to authenticated, anon;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('a2010000-0000-0000-0000-000000000001', 'a20-admin@test.invalid', '{"provider":"google"}', '{}'),
    ('a2010000-0000-0000-0000-000000000002', 'a20-driver@test.invalid', '{"provider":"google"}', '{}'),
    ('a2010000-0000-0000-0000-000000000003', 'a20-other@test.invalid', '{"provider":"google"}', '{}'),
    ('a2010000-0000-0000-0000-000000000004', 'a20-new-admin@test.invalid', '{"provider":"google"}', '{}')
on conflict do nothing;
insert into public.drivers (id, full_name, status, trial_until, phone) values
    ('a2010000-0000-0000-0000-000000000002', 'A20 Driver', 'active', now() + interval '3 days', '+966500000201'),
    ('a2010000-0000-0000-0000-000000000003', 'A20 Other', 'active', now() + interval '3 days', '+962790000203')
on conflict (id) do nothing;
insert into public.admins (user_id) values ('a2010000-0000-0000-0000-000000000001') on conflict do nothing;
-- Only an account that signed in once is made an administrator (admin_add_admin).
update auth.users set last_sign_in_at = now() where id = 'a2010000-0000-0000-0000-000000000004';

-- H-01: reading the referral settings writes nothing.
create temp table r20 as select (select updated_at from public.app_config where key = 'referrals') before_read;
set role authenticated;
select set_config('request.jwt.claim.sub', 'a2010000-0000-0000-0000-000000000001', false);
select public.admin_referral_settings();
reset role;
select pg_temp.expect20((select updated_at from public.app_config where key = 'referrals') is not distinct from (select before_read from r20),
    'a read leaves the referral settings untouched');
set role authenticated;

-- H-05: the role comes with the account.
select pg_temp.expect20((public.admin_add_admin('a20-new-admin@test.invalid', 'support') ->> 'error') is null, 'an administrator is added with a role');
reset role;
select pg_temp.expect20((select role = 'support' from public.admins where user_id = 'a2010000-0000-0000-0000-000000000004'), 'the new one has the chosen role');
delete from public.admins where user_id = 'a2010000-0000-0000-0000-000000000004';
set role authenticated;

-- H-04: a save over a stale offer is refused.
select pg_temp.expect20(public.admin_save_offer(true, 3, 9900, 30, null, null, '2000-01-01'::timestamptz) ->> 'error' = 'stale_version',
    'an offer loaded before another save is refused');

-- §8.2 / §8.3 / §8.5: warning signs, the accounts note, the country filter.
reset role;
insert into public.payment_requests (driver_id, country, months, amount_minor, currency, transfer_reference, status, created_at) values
    ('a2010000-0000-0000-0000-000000000002', 'SA', 1, 3000, 'SAR', 'AB-77123456', 'rejected', now() - interval '3 days'),
    ('a2010000-0000-0000-0000-000000000002', 'SA', 1, 3000, 'SAR', 'XY-99123456', 'pending', now()),
    ('a2010000-0000-0000-0000-000000000003', 'JO', 1, 2750, 'JOD', 'JO-555111', 'pending', now());
set role authenticated;
-- Other suites leave requests of their own in this database: only this suite's two drivers are looked at.
create temp table p20 as select x.value as e from jsonb_array_elements(public.admin_payment_requests_page('pending', null, 0, 100, 'SA') -> 'items') x
    where x.value ->> 'driver_id' in ('a2010000-0000-0000-0000-000000000002', 'a2010000-0000-0000-0000-000000000003');
grant select on p20 to authenticated;
select pg_temp.expect20((select count(*) = 1 from p20), 'the country filter keeps Saudi requests only');
select pg_temp.expect20((select (e ->> 'similar_ref')::int >= 1 from p20), 'the same last six digits on another request is counted');
select pg_temp.expect20((select (e ->> 'driver_rejected_30d')::int = 1 from p20), 'the refused request of the month is counted');
select pg_temp.expect20((select (e ->> 'same_receipt')::int = 0 from p20), 'no Storage, no receipt twins, no error');
select pg_temp.expect20(public.admin_review_payment((select (e ->> 'id')::bigint from p20), false, 'المبلغ ناقص', 'كشف الراجحي 12') ->> 'ok' = 'true',
    'a review with an accounts note');
reset role;
select pg_temp.expect20((select internal_note = 'كشف الراجحي 12' and admin_note = 'المبلغ ناقص' from public.payment_requests where transfer_reference = 'XY-99123456'),
    'the driver''s note and the accounts note are kept apart');
set role authenticated;
select pg_temp.expect20(jsonb_typeof(public.admin_payments_reconcile()) = 'array', 'the reconciliation answers a list');

-- §8.7: a batch with an end; past it, the job revokes and redeeming is refused.
create temp table c20 as select public.admin_generate_codes(30, 3, 'season', gen_random_uuid(), 30) code;
grant select on c20 to authenticated;
select pg_temp.expect20((select count(*) = 3 from c20), 'three codes with an end');
reset role;
select pg_temp.expect20((select bool_and(expires_at is not null) from public.activation_codes where code in (select code from c20)), 'each has its end');
update public.activation_codes set expires_at = now() - interval '1 minute' where code = (select min(code) from c20);
do $$ begin
    update public.activation_codes set redeemed_by = 'a2010000-0000-0000-0000-000000000002', redeemed_at = now()
    where code = (select min(code) from c20);
    raise exception 'EXPECTATION FAILED: an ended code was redeemed';
exception when sqlstate '22023' then null; end $$;
select pg_temp.expect20(private.revoke_expired_codes() >= 1, 'the job revokes the ended code');
select pg_temp.expect20((select revoked from public.activation_codes where code = (select min(code) from c20)), 'it is revoked');
set role authenticated;
do $$ begin
    perform public.admin_generate_codes(30, 1, 'x', gen_random_uuid(), 7);
    raise exception 'EXPECTATION FAILED: an end the panel does not offer was accepted';
exception when sqlstate '22023' then null; end $$;

-- §8.6: the batch and its own file; the low level warns.
select pg_temp.expect20((select (b ->> 'available')::int = 2 and (b ->> 'revoked')::int = 1
    from jsonb_array_elements(public.admin_code_batches() -> 'batches') b where b ->> 'batch' = 'season'), 'the batch counts its codes');
select pg_temp.expect20((public.admin_export_batch('season') ->> 'total')::int = 2
    and jsonb_array_length(public.admin_export_batch('season') -> 'codes') = 2, 'the batch file holds its available codes');
select public.admin_set_codes_low_stock(100000);
select pg_temp.expect20(jsonb_array_length(public.admin_code_batches() -> 'low') >= 1, 'a duration under the level is named');
select public.admin_set_codes_low_stock(null);
select pg_temp.expect20(jsonb_array_length(public.admin_code_batches() -> 'low') = 0, 'no level, no warning');

-- §8.8: the referrers by month answers.
select pg_temp.expect20(jsonb_typeof(public.admin_referral_report(3)) = 'array', 'the referrers report answers a list');

-- §8.10: each change keeps the policy before it; going back is a new version, refused when stale.
reset role;
insert into public.app_config (key, value, updated_at) values ('zone_policy', jsonb_build_object('version', 1, 'countries', jsonb_build_object(
    'SA', jsonb_build_object('enabled', true, 'zones', '[]'::jsonb))), now())
on conflict (key) do update set value = jsonb_set(public.app_config.value, '{version}', to_jsonb(coalesce((public.app_config.value ->> 'version')::int, 0) + 1));
update public.app_config set value = jsonb_set(jsonb_set(value, '{countries,SA,enabled}', 'false'), '{version}',
    to_jsonb((value ->> 'version')::int + 1)) where key = 'zone_policy';
set role authenticated;
create temp table h20 as select (public.admin_zone_policy_history() -> 0 ->> 'id')::bigint id,
                               (select (public.admin_zone_policy() ->> 'version')::int) v;
grant select on h20 to authenticated;
select pg_temp.expect20((select id is not null from h20), 'the change kept the policy before it');
select pg_temp.expect20(public.admin_zone_policy_rollback((select id from h20), (select v from h20) - 1) ->> 'error' = 'stale_version',
    'going back over a newer policy is refused');
select pg_temp.expect20(public.admin_zone_policy_rollback((select id from h20), (select v from h20)) ->> 'ok' = 'true', 'going back');
select pg_temp.expect20((public.admin_zone_policy() ->> 'version')::int = (select v from h20) + 1, 'as a new version');
select pg_temp.expect20((public.admin_zone_policy() -> 'countries' -> 'SA' ->> 'enabled')::boolean, 'with the kept switch');

-- §8.13: browse by source, forget one, a driver's votes, the newest phones' points.
reset role;
insert into public.geocode_cache (key, points, source) values
    ('a20 street@24.5,46.5', '[{"lat":24.7,"lng":46.6}]', 'phones'),
    ('a20 road@24.5,46.5', '[{"lat":24.71,"lng":46.61}]', 'phones'),
    ('a20 google@24.5,46.5', '[{"lat":24.72,"lng":46.62}]', 'google')
on conflict (key) do nothing;
insert into private.geocode_contributions (key, driver_id, lat, lng) values
    ('a20 street@24.5,46.5', 'a2010000-0000-0000-0000-000000000002', 24.7, 46.6),
    ('a20 street@24.5,46.5', 'a2010000-0000-0000-0000-000000000003', 24.7, 46.6),
    ('a20 road@24.5,46.5', 'a2010000-0000-0000-0000-000000000003', 24.71, 46.61)
on conflict do nothing;
set role authenticated;
select pg_temp.expect20((select count(*) = 2 from jsonb_array_elements(public.admin_geocode_browse('phones', 'a20', 50)) e), 'by source');
select pg_temp.expect20((select (e ->> 'voters')::int = 2 from jsonb_array_elements(public.admin_geocode_browse(null, 'a20 street', 50)) e),
    'with its voters');
select pg_temp.expect20((public.admin_geocode_forget_driver('a2010000-0000-0000-0000-000000000002') ->> 'points')::int = 1,
    'a driver''s votes take the shared point they made');
select pg_temp.expect20((public.admin_geocode_forget_key('a20 google@24.5,46.5') ->> 'removed')::int = 1, 'one address exactly');
select public.admin_geocode_purge_phones(1);
reset role;
select pg_temp.expect20(not exists (select 1 from public.geocode_cache where key like 'a20 %'), 'the newest phones'' points are gone');
-- The purged point's votes go with it; another driver's vote for a point an earlier step removed is that driver's own
-- and stays (only the forgotten driver's votes went).
select pg_temp.expect20(not exists (select 1 from private.geocode_contributions where key = 'a20 road@24.5,46.5'), 'with their votes');
select pg_temp.expect20((select array_agg(driver_id::text) from private.geocode_contributions where key like 'a20 %')
    = array['a2010000-0000-0000-0000-000000000003'], 'only the other driver''s own vote is left');

-- A limited administrator reaches the payments functions of its role only.
select pg_temp.expect20(exists (select 1 from private.admin_role_functions where role = 'payments' and fn = 'admin_payments_reconcile'),
    'the payments role reads the reconciliation');
select pg_temp.expect20(not exists (select 1 from private.admin_role_functions where fn in
    ('admin_geocode_forget_driver', 'admin_geocode_purge_phones', 'admin_zone_policy_rollback', 'admin_set_codes_low_stock')),
    'the cache purges, the rollback and the level stay full-only');
