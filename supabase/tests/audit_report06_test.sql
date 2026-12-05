-- 0129: the server parts of the Gemini audit report 06.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_r6(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_r6(boolean, text) to authenticated, anon;

reset role;
insert into private.geocode_settings (id) values (true) on conflict (id) do nothing;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
select ('12900000-0000-0000-0000-00000000000' || n)::uuid, 'r6-' || n || '@example.test', '{}'::jsonb, '{}'::jsonb
from generate_series(1, 7) n on conflict (id) do nothing;
insert into public.drivers (id, full_name, status, trial_until)
select ('12900000-0000-0000-0000-00000000000' || n)::uuid, 'R6 Driver ' || n, 'active', now() + interval '3 days'
from generate_series(1, 6) n;
-- 7 has an account and no driver row.
update public.drivers set status = 'banned' where id = '12900000-0000-0000-0000-000000000006';

-- H-02: a blocked account and an account with no driver row store no telemetry and read no inbox.
set role authenticated;
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000006', false);
create temp table r6_blocked_tel as select public.ingest_offer_telemetry(jsonb_build_array(jsonb_build_object(
    'eventId', 'a1290000-0000-0000-0000-000000000001', 'occurredAtEpochMs', (extract(epoch from now()) * 1000)::bigint,
    'stage', 'HEARTBEAT', 'appId', 'app.sabbaq.driver'))) r;
create temp table r6_blocked_inbox as select public.my_notifications(50) r;
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000007', false);
create temp table r6_nodriver_tel as select public.ingest_offer_telemetry(jsonb_build_array(jsonb_build_object(
    'eventId', 'a1290000-0000-0000-0000-000000000002', 'occurredAtEpochMs', (extract(epoch from now()) * 1000)::bigint,
    'stage', 'HEARTBEAT', 'appId', 'app.sabbaq.driver'))) r;
reset role;
select pg_temp.expect_r6((select (r ->> 'accepted')::int = 0 from r6_blocked_tel), 'a blocked account stores no telemetry');
select pg_temp.expect_r6((select (r ->> 'accepted')::int = 0 from r6_nodriver_tel), 'an account with no driver row stores none');
select pg_temp.expect_r6(not exists (select 1 from public.offer_telemetry_events where event_id::text like 'a1290000-%'), 'nothing was written');
select pg_temp.expect_r6((select r = '[]'::jsonb from r6_blocked_inbox), 'a blocked account reads no inbox');

-- H-03: a new password ends the account's sessions (the trigger is on every password change).
select pg_temp.expect_r6(exists (select 1 from pg_trigger where tgname = 'phone_password_changed' and not tgisinternal),
    'a password change ends the other sessions');

-- H-04: a chain of referrals that comes back to the caller is refused (1 → 2 → 3, then 3 claims 1).
insert into public.app_config (key, value) values ('referrals', '{"enabled": true}'::jsonb)
on conflict (key) do update set value = public.app_config.value || '{"enabled": true}'::jsonb;
update public.drivers set referral_code = 'SB-R6LOOP2A' where id = '12900000-0000-0000-0000-000000000001' and referral_code is null;
update public.drivers set referred_by = '12900000-0000-0000-0000-000000000002', referred_at = now()
where id = '12900000-0000-0000-0000-000000000001';
update public.drivers set referred_by = '12900000-0000-0000-0000-000000000003', referred_at = now()
where id = '12900000-0000-0000-0000-000000000002';
select set_config('r6.code', (select referral_code from public.drivers where id = '12900000-0000-0000-0000-000000000001'), false);
set role authenticated;
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000003', false);
create temp table r6_loop as select public.claim_referral_code(current_setting('r6.code')) r;
reset role;
select pg_temp.expect_r6((select r ->> 'code' = 'self_referral' from r6_loop), 'a referral circle of three is refused');

-- H-05: a shared point moves to the place more people agree on.
-- Only accounts two days old or more share addresses (0139, audit 16).
update public.drivers set created_at = now() - interval '3 days' where id::text like '12900000-0000-0000-0000-00000000000%';
-- A subscriber in each group that agrees (Gemini 279 #163, 0197).
update public.drivers set pro_until = now() + interval '30 days'
where id in ('12900000-0000-0000-0000-000000000001', '12900000-0000-0000-0000-000000000003');
set role authenticated;
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000001', false);
select public.geocode_contribute('R6 Moving Place', 24.6000, 46.6000, 24.7, 46.6);
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000002', false);
select public.geocode_contribute('R6 Moving Place', 24.6001, 46.6001, 24.7, 46.6);
reset role;
select pg_temp.expect_r6((select abs((points -> 0 ->> 'lat')::double precision - 24.6) < 0.001 from public.geocode_cache
    where key like private.geocode_fold('R6 Moving Place') || '@%'), 'two people share the first place');
set role authenticated;
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000003', false);
select public.geocode_contribute('R6 Moving Place', 24.6500, 46.6500, 24.7, 46.6);
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000004', false);
select public.geocode_contribute('R6 Moving Place', 24.6501, 46.6501, 24.7, 46.6);
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000005', false);
select public.geocode_contribute('R6 Moving Place', 24.6502, 46.6502, 24.7, 46.6);
reset role;
select pg_temp.expect_r6((select abs((points -> 0 ->> 'lat')::double precision - 24.65) < 0.001 from public.geocode_cache
    where key like private.geocode_fold('R6 Moving Place') || '@%'), 'three people move it to where they agree');

-- H-07: positive days never go to a blocked account.
create temp table r6_saved as select * from public.admins;
delete from public.admins;
insert into public.admins (user_id, role) values ('12900000-0000-0000-0000-000000000005', 'full'),
    ('12900000-0000-0000-0000-000000000004', 'support');

-- M-03: the support role's home shows no money. F-04: a limited administrator deletes only their own notes.
insert into private.driver_admin_notes (driver_id, author, body) values
    ('12900000-0000-0000-0000-000000000001', '12900000-0000-0000-0000-000000000005', 'full admin note');
-- The note's id, read here: an account never reads the private notes table.
select set_config('r6.note', (select id::text from private.driver_admin_notes where body = 'full admin note'), false);
set role authenticated;
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000004', false);
select set_config('request.path', '/rpc/admin_home', false);
create temp table r6_home as select public.admin_home() r;
select set_config('request.path', '/rpc/admin_delete_driver_note', false);
do $$ begin
    perform public.admin_delete_driver_note(current_setting('r6.note')::bigint);
    raise exception 'EXPECTATION FAILED: support deleted the full administrator''s note';
exception when sqlstate '22023' then
    if sqlerrm <> 'not_your_note' then raise; end if;
end $$;
select set_config('request.path', '', false);
reset role;
select pg_temp.expect_r6((select r -> 'month_revenue' = '{}'::jsonb and (r ->> 'pending_payments')::int = 0 from r6_home),
    'the support home shows no money');
delete from private.driver_admin_notes where body = 'full admin note';
set role authenticated;
select set_config('request.jwt.claim.sub', '12900000-0000-0000-0000-000000000005', false);
select set_config('request.path', '/rpc/admin_grant_days', false);
do $$ begin
    perform public.admin_grant_days('12900000-0000-0000-0000-000000000006', 30, null, gen_random_uuid());
    raise exception 'EXPECTATION FAILED: days to a blocked account';
exception when sqlstate '22023' then
    if sqlerrm <> 'driver_blocked' then raise; end if;
end $$;
select set_config('request.path', '', false);
reset role;

delete from public.admins;
insert into public.admins select * from r6_saved;
delete from public.geocode_cache where key like private.geocode_fold('R6 Moving Place') || '@%';
delete from private.geocode_contributions where key like private.geocode_fold('R6 Moving Place') || '@%';
update public.drivers set referred_by = null where id::text like '12900000-%';
delete from public.drivers where id::text like '12900000-%';
