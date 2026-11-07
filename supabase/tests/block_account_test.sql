-- Blocking a person, not only an account (0041).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_blk(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_blk(boolean, text) to authenticated, anon;

reset role;
select pg_temp.expect_blk(missing is null, 'private tables without row level security: ' || coalesce(missing, ''))
from (select string_agg(c.relname, ', ') missing from pg_class c join pg_namespace n on n.oid = c.relnamespace
      where n.nspname = 'private' and c.relkind in ('r', 'p') and not c.relrowsecurity
        and c.relname !~ '_stub_calls$') s; -- other suites' test doubles

reset role;
insert into auth.users (id, email, phone, phone_confirmed_at, raw_app_meta_data, raw_user_meta_data) values
    ('fd000000-0000-0000-0000-000000000001', 'blk-admin@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    -- The competitor and a second Google account the same person opens on the same phone.
    ('fd000000-0000-0000-0000-000000000002', 'rival@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fd000000-0000-0000-0000-000000000003', 'rival-second@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fd000000-0000-0000-0000-000000000004', 'innocent@example.test', null, null, '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fd000000-0000-0000-0000-000000000001');
update public.commercial_policy set trial_enabled = true, trial_days = 3 where singleton;

set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000002', false);
select public.ensure_driver_profile('Rival');
select public.report_device_fingerprint(repeat('e', 64));
select public.license_status('rival-android-id-0002', 1);

-- Only the administration may block, and never an administrator.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_block_account('fd000000-0000-0000-0000-000000000002');
    raise exception 'EXPECTATION FAILED: a driver blocked an account';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_blk(public.admin_block_account('fd000000-0000-0000-0000-000000000001') ->> 'error' = 'admin_account', 'an administrator is never blocked');
select pg_temp.expect_blk(public.admin_block_account('fd000000-0000-0000-0000-0000000000ff') ->> 'error' = 'not_found', 'an unknown account');

-- Block the rival: the account is banned and its digests are on the blocklist.
select pg_temp.expect_blk((public.admin_block_account('fd000000-0000-0000-0000-000000000002', 'competitor') ->> 'ok')::boolean, 'the rival is blocked');
reset role;
select pg_temp.expect_blk((select status = 'banned' from public.drivers where id = 'fd000000-0000-0000-0000-000000000002'), 'the account is banned');
select pg_temp.expect_blk(exists (select 1 from private.blocklist where kind = 'email'
    and digest = public.identity_digest('email', 'rival@example.test')), 'the verified email is blocked');
select pg_temp.expect_blk(exists (select 1 from private.blocklist where kind = 'device'
    and digest = public.identity_digest('device', 'rival-android-id-0002')), 'the device is blocked');
select pg_temp.expect_blk(exists (select 1 from private.blocklist where kind = 'fingerprint' and digest = repeat('e', 64)), 'the fingerprint is blocked');

-- A second Google account on the same phone (same fingerprint) is refused access.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000003', false);
select public.ensure_driver_profile('Rival Second');
select public.report_device_fingerprint(repeat('e', 64));
select pg_temp.expect_blk(public.license_status('rival-new-android-0003', 1) ->> 'state' = 'banned', 'the same phone is refused on a new account');
-- Enforced at every gate, not only license_status: the collateral account gets no trial and cannot move device.
select pg_temp.expect_blk(public.start_trial('rival-new-android-0003', 1) ->> 'error' = 'banned', 'a blocked collateral account gets no trial');
select pg_temp.expect_blk(public.transfer_device('rival-moved-android-0003') ->> 'error' = 'account_blocked', 'a blocked collateral account cannot move device');
-- The refusal is durable, not written to the collateral account''s status, so the cascade frees it on unblock.
reset role;
select pg_temp.expect_blk((select status <> 'banned' from public.drivers where id = 'fd000000-0000-0000-0000-000000000003'), 'the collateral account itself is not written banned');
select pg_temp.expect_blk(exists (select 1 from private.block_collateral where account_id = 'fd000000-0000-0000-0000-000000000003'), 'the collateral refusal is recorded durably');
set role authenticated;

-- An unrelated driver on another phone is untouched.
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000004', false);
select public.ensure_driver_profile('Innocent');
select public.report_device_fingerprint(repeat('f', 64));
select pg_temp.expect_blk(public.license_status('innocent-android-0004', 1) ->> 'state' <> 'banned', 'an unrelated driver is not blocked');

-- Unblocking lifts it: the rival and everyone caught by the shared device can work again.
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_blk((public.admin_unblock_account('fd000000-0000-0000-0000-000000000002') ->> 'ok')::boolean, 'the block is lifted');
reset role;
select pg_temp.expect_blk(not exists (select 1 from private.blocklist where digest = public.identity_digest('email', 'rival@example.test')), 'the digests are gone');
select pg_temp.expect_blk((select status = 'active' from public.drivers where id = 'fd000000-0000-0000-0000-000000000002'), 'the account is active again');
-- The second account is no longer forced to banned on its next check (status cleared as the server would).
reset role;
update public.drivers set status = 'active' where id = 'fd000000-0000-0000-0000-000000000003';
set role authenticated;
select set_config('request.jwt.claim.sub', 'fd000000-0000-0000-0000-000000000003', false);
select pg_temp.expect_blk(public.license_status('rival-new-android-0003', 1) ->> 'state' <> 'banned', 'the lifted block no longer refuses the phone');
reset role;

select pg_temp.expect_blk(not has_table_privilege('authenticated', 'private.blocklist', 'select'), 'the blocklist is closed to clients');
select set_config('request.jwt.claim.sub', '', false);
