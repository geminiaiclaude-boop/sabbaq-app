-- 0153 (audit 31-18): later paid months of an invited driver count for the inviter; 5 months give 30 days; the first
-- payment never counts twice, nor the same payment twice.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_rr(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('15300000-0000-0000-0000-000000000001', 'rr-a@example.test', '{}'::jsonb, '{}'::jsonb),
    ('15300000-0000-0000-0000-000000000002', 'rr-b@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, trial_until) values
    ('15300000-0000-0000-0000-000000000001', 'Inviter', 'active', now() + interval '3 days'),
    ('15300000-0000-0000-0000-000000000002', 'Invited', 'active', now() + interval '3 days');
update public.drivers set referred_by = '15300000-0000-0000-0000-000000000001', device_id = 'rr-device-b-0000000000'
 where id = '15300000-0000-0000-0000-000000000002';
update public.drivers set device_id = 'rr-device-a-0000000000' where id = '15300000-0000-0000-0000-000000000001';
insert into public.referral_claims (referred_id, referrer_id, status, reward_days, rewarded_at)
values ('15300000-0000-0000-0000-000000000002', '15300000-0000-0000-0000-000000000001', 'rewarded', 7, now());
-- The first paid period (already rewarded by its own rule) is no renewal.
insert into public.payment_requests (driver_id, months, amount_minor, transfer_reference) values ('15300000-0000-0000-0000-000000000002', 1, 2000, 'RR-FIRST');
update public.payment_requests set status = 'approved' where transfer_reference = 'RR-FIRST';
select pg_temp.expect_rr((select count(*) = 0 from private.referral_renewal_events), 'the first payment is not counted as a renewal');
-- Three months, then two: five units, one award of 30 days.
insert into public.payment_requests (driver_id, months, amount_minor, transfer_reference) values ('15300000-0000-0000-0000-000000000002', 3, 6000, 'RR-SECOND');
update public.payment_requests set status = 'approved' where transfer_reference = 'RR-SECOND';
select pg_temp.expect_rr((select count(*) = 0 from private.referral_renewal_awards), 'three months: no award yet');
create temp table rr_before as select pro_until from public.drivers where id = '15300000-0000-0000-0000-000000000001';
insert into public.payment_requests (driver_id, months, amount_minor, transfer_reference) values ('15300000-0000-0000-0000-000000000002', 2, 4000, 'RR-THIRD');
update public.payment_requests set status = 'approved' where transfer_reference = 'RR-THIRD';
select pg_temp.expect_rr((select count(*) = 1 from private.referral_renewal_awards where referrer_id = '15300000-0000-0000-0000-000000000001'), 'five months: one award');
select pg_temp.expect_rr((select d.pro_until >= now() + interval '29 days' from public.drivers d where d.id = '15300000-0000-0000-0000-000000000001'),
    'the inviter got 30 days');
-- The same payment approved again (a status edited back and forth) counts once.
update public.payment_requests set status = 'rejected' where transfer_reference = 'RR-THIRD';
update public.payment_requests set status = 'approved' where transfer_reference = 'RR-THIRD';
select pg_temp.expect_rr((select sum(units) = 5 from private.referral_renewal_events), 'each payment once');
select pg_temp.expect_rr((select count(*) = 1 from private.referral_renewal_awards), 'one award after the payment came back');
-- A refund takes its months back and the award with them.
update public.payment_requests set status = 'rejected' where transfer_reference = 'RR-THIRD';
select pg_temp.expect_rr((select count(*) = 0 from private.referral_renewal_awards), 'the award is taken back with the payment');
select pg_temp.expect_rr((select sum(units) = 3 from private.referral_renewal_events), 'its months leave the count');
