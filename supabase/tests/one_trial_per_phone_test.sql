-- One free trial per phone (0039, 0040).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ot(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ot(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, phone, phone_confirmed_at, raw_app_meta_data, raw_user_meta_data)
select ('fc000000-0000-0000-0000-00000000000' || n)::uuid, 'one-trial-' || n || '@example.test', null, null,
       '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb
from generate_series(1, 9) n;
update public.commercial_policy set trial_enabled = true, trial_days = 3 where singleton;

-- A fingerprint is a digest; nothing else is stored, and only the signed-in driver reports one.
set role anon;
do $$ begin
    perform public.report_device_fingerprint(repeat('a', 64));
    raise exception 'EXPECTATION FAILED: anon reported a fingerprint';
exception when insufficient_privilege then null;
end $$;
set role authenticated;
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.report_device_fingerprint('device-raw-value');
    raise exception 'EXPECTATION FAILED: a raw value was accepted';
exception when invalid_parameter_value then null;
end $$;

-- The first account on the phone takes the trial.
select public.ensure_driver_profile('First On Phone');
select public.report_device_fingerprint(repeat('a', 64));
select pg_temp.expect_ot((public.license_status('android-id-first-0001', 1) ->> 'trial_eligible')::boolean, 'the first account is offered the trial');
select pg_temp.expect_ot((public.start_trial('android-id-first-0001', 1) ->> 'created')::boolean, 'the first account takes the trial');

-- The same phone with a new Android id (a factory reset, another signing key) and a new account: refused and not offered.
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000002', false);
select public.ensure_driver_profile('Same Phone New Id');
select public.report_device_fingerprint(repeat('a', 64));
select pg_temp.expect_ot(not (public.license_status('android-id-reset-0002', 1) ->> 'trial_eligible')::boolean, 'a used phone is not offered a trial');
select pg_temp.expect_ot(public.start_trial('android-id-reset-0002', 1) ->> 'error' = 'device_trial_already_claimed', 'a used phone is refused a trial');
select pg_temp.expect_ot(public.license_status('android-id-reset-0002', 1) ->> 'state' <> 'trial', 'no access came with the refusal');

-- The same Android id with no fingerprint (an older app): the device ledger still refuses.
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000003', false);
select public.ensure_driver_profile('Old App Same Id');
select pg_temp.expect_ot(not (public.license_status('android-id-first-0001', 1) ->> 'trial_eligible')::boolean, 'a claimed Android id is not offered a trial');
select pg_temp.expect_ot(public.start_trial('android-id-first-0001', 1) ->> 'error' = 'device_trial_already_claimed', 'a claimed Android id is refused');

-- A different phone is not affected; a phone with no fingerprint still gets its trial.
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000004', false);
select public.ensure_driver_profile('Other Phone');
select public.report_device_fingerprint(repeat('b', 64));
select pg_temp.expect_ot((public.start_trial('android-id-other-0004', 1) ->> 'created')::boolean, 'another phone takes its own trial');
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000005', false);
select public.ensure_driver_profile('No Fingerprint');
select pg_temp.expect_ot((public.start_trial('android-id-nofp-00005', 1) ->> 'created')::boolean, 'no fingerprint never refuses a trial');

-- Moving a used trial to another device takes the claim along.
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ot((public.transfer_device('android-id-moved-0001') ->> 'transferred')::boolean, 'the account moves');
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000006', false);
select public.ensure_driver_profile('After The Move');
select pg_temp.expect_ot(public.start_trial('android-id-moved-0001', 1) ->> 'error' = 'device_trial_already_claimed', 'the device it moved to has no trial left');

-- A trial taken before the fingerprint existed fills the ledger when that phone reports.
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000005', false);
select public.report_device_fingerprint(repeat('c', 64));
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000007', false);
select public.ensure_driver_profile('Late Report');
select public.report_device_fingerprint(repeat('c', 64));
select pg_temp.expect_ot(public.start_trial('android-id-late-00007', 1) ->> 'error' = 'device_trial_already_claimed', 'a late report still closes the phone');

-- Any way of deleting the account leaves the phone closed: a row deleted directly, as from the dashboard.
reset role;
delete from auth.users where id = 'fc000000-0000-0000-0000-000000000004';
select pg_temp.expect_ot(exists (select 1 from public.deleted_identity_tombstones t where t.identity_hash = public.identity_digest('device', 'android-id-other-0004')),
    'a direct deletion leaves the device digest');
select pg_temp.expect_ot(exists (select 1 from public.deleted_identity_tombstones t where t.identity_hash = public.identity_digest('email', 'one-trial-4@example.test')),
    'a direct deletion leaves the verified identity digest');
select pg_temp.expect_ot(exists (select 1 from private.trial_fingerprint_claims where fingerprint = repeat('b', 64)), 'the fingerprint ledger outlives the account');
set role authenticated;
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000008', false);
select public.ensure_driver_profile('After Direct Delete');
select public.report_device_fingerprint(repeat('b', 64));
select pg_temp.expect_ot(not (public.license_status('android-id-next-00008', 1) ->> 'trial_eligible')::boolean, 'the deleted account''s phone is not offered a trial');
select pg_temp.expect_ot(public.start_trial('android-id-next-00008', 1) ->> 'error' = 'device_trial_already_claimed', 'the deleted account''s phone is refused');
select set_config('request.jwt.claim.sub', 'fc000000-0000-0000-0000-000000000009', false);
select public.ensure_driver_profile('Tombstoned Id');
select pg_temp.expect_ot(not (public.license_status('android-id-other-0004', 1) ->> 'trial_eligible')::boolean, 'a tombstoned Android id is not offered a trial');
reset role;

-- Two accounts on one phone are one person for a referral.
select pg_temp.expect_ot(private.referral_same_person('fc000000-0000-0000-0000-000000000001', 'fc000000-0000-0000-0000-000000000002') = 'same_device', 'one phone, one person');
select pg_temp.expect_ot(not has_table_privilege('authenticated', 'private.trial_fingerprint_claims', 'select')
    and not has_table_privilege('authenticated', 'private.account_fingerprints', 'select'), 'the ledgers are closed to clients');
select set_config('request.jwt.claim.sub', '', false);
