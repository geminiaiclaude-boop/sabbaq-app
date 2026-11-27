-- 0126: the batch-12 audit's A7-09 and A7-11 (every fingerprint counts, a password number is an identity, a blocked
-- account reads nothing, referral guessing and mutual referrals, used transfer numbers counted).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ah(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ah(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
select ('a1260000-0000-0000-0000-00000000000' || n)::uuid, 'hardening-' || n || '@example.test',
       '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb
from generate_series(1, 6) n on conflict (id) do nothing;
update public.commercial_policy set trial_enabled = true, trial_days = 3 where singleton;

-- A7-09: a second fingerprint reported before the trial no longer frees a phone whose first one took a trial.
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1260000-0000-0000-0000-000000000001', false);
select public.ensure_driver_profile('Fingerprint First');
select public.report_device_fingerprint(repeat('7', 64));
create temp table h126_first as select public.start_trial('android-id-h126-0001', 1) r;
select pg_temp.expect_ah((select (r ->> 'created')::boolean from h126_first), 'the first account takes the trial: ' || (select r::text from h126_first));
select set_config('request.jwt.claim.sub', 'a1260000-0000-0000-0000-000000000002', false);
select public.ensure_driver_profile('Fingerprint Swapper');
select public.report_device_fingerprint(repeat('7', 64));
select public.report_device_fingerprint(repeat('8', 64));
select pg_temp.expect_ah(public.start_trial('android-id-h126-0002', 1) ->> 'error' = 'device_trial_already_claimed',
    'a swapped fingerprint still meets the trial its first one took');
reset role;
select pg_temp.expect_ah(private.referral_same_person('a1260000-0000-0000-0000-000000000001', 'a1260000-0000-0000-0000-000000000002') = 'same_device',
    'an earlier fingerprint makes the same person');

-- A7-09: a number signed in with a password is the account's identity, verified by SMS or not.
insert into private.phone_accounts (phone, user_id, password_hash) values ('+966500001260', 'a1260000-0000-0000-0000-000000000003', 'x')
on conflict do nothing;
select pg_temp.expect_ah(exists (select 1 from public.verified_identity_digests('a1260000-0000-0000-0000-000000000003') v
    where v.kind = 'phone' and v.identity_hash = public.identity_digest('phone', '+966500001260')), 'the password number is an identity');

-- A7-09: a blocked account reads nothing of its own and keeps no push token.
insert into private.blocklist (digest, kind, reason) values (repeat('9', 64), 'fingerprint', 'test 0126') on conflict do nothing;
insert into private.block_collateral (account_id, digest) values ('a1260000-0000-0000-0000-000000000003', repeat('9', 64)) on conflict do nothing;
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1260000-0000-0000-0000-000000000003', false);
select public.ensure_driver_profile('Blocked Reader');
do $$ begin
    perform public.my_phone();
    raise exception 'EXPECTATION FAILED: a blocked account read its number';
exception when insufficient_privilege then null; end $$;
do $$ begin
    perform public.my_subscription_history();
    raise exception 'EXPECTATION FAILED: a blocked account read its transfers';
exception when insufficient_privilege then null; end $$;
-- Refused in words since 0137 (audit 14): either way no token is kept.
do $$ begin
    perform public.register_push_token(repeat('t', 40));
exception when others then if sqlerrm <> 'account_blocked' then raise; end if;
end $$;
reset role;
select pg_temp.expect_ah(not exists (select 1 from public.push_tokens where driver_id = 'a1260000-0000-0000-0000-000000000003'),
    'a blocked account keeps no push token');

-- A7-11: two accounts cannot refer each other.
insert into public.app_config (key, value) values ('referrals', '{"enabled": true}'::jsonb)
on conflict (key) do update set value = public.app_config.value || '{"enabled": true}'::jsonb;
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1260000-0000-0000-0000-000000000004', false);
select public.ensure_driver_profile('Referrer Four');
select set_config('request.jwt.claim.sub', 'a1260000-0000-0000-0000-000000000005', false);
select public.ensure_driver_profile('Referrer Five');
reset role;
update public.drivers set referred_by = 'a1260000-0000-0000-0000-000000000005' where id = 'a1260000-0000-0000-0000-000000000004';
select set_config('h126.code', (select referral_code from public.drivers where id = 'a1260000-0000-0000-0000-000000000004'), false);
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1260000-0000-0000-0000-000000000005', false);
create temp table h126_mutual as select public.claim_referral_code(current_setting('h126.code')) r;
select pg_temp.expect_ah((select r ->> 'code' from h126_mutual) = 'self_referral',
    'a referral back to the account it referred is refused: ' || (select r::text from h126_mutual));

-- A7-11: wrong referral codes count like wrong activation codes.
select set_config('request.jwt.claim.sub', 'a1260000-0000-0000-0000-000000000006', false);
select public.ensure_driver_profile('Code Guesser');
reset role;
insert into private.referral_claim_failures (account_id)
select 'a1260000-0000-0000-0000-000000000006' from generate_series(1, public.config_int('redeem_failures_per_hour'));
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1260000-0000-0000-0000-000000000006', false);
select pg_temp.expect_ah(public.claim_referral_code('ZZZZ-0000') ->> 'code' = 'too_many_attempts', 'the guessing stops at the hourly limit');
reset role;
select set_config('request.jwt.claim.sub', '', false);
