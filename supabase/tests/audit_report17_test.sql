-- 0140: audit report 17 (the server functions' master report).
\set ON_ERROR_STOP on
reset role;

do $$
declare v_admin uuid := '14000000-0000-0000-0000-000000000001'; v_ref uuid := '14000000-0000-0000-0000-000000000002';
        v_new uuid := '14000000-0000-0000-0000-000000000003'; v_req bigint; r jsonb; v_before timestamptz;
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
        (v_admin, 'r17a@test.invalid', '{"provider":"google"}', '{}'), (v_ref, 'r17r@test.invalid', '{"provider":"google"}', '{}'),
        (v_new, 'r17n@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name) values (v_admin, 'R17 admin');
    insert into public.drivers (id, full_name, pro_until, referral_days_earned) values (v_ref, 'R17 inviter', now() + interval '40 days', 7);
    insert into public.drivers (id, full_name, pro_until, referred_by) values (v_new, 'R17 new', now() + interval '30 days', v_ref);
    insert into public.admins (user_id) values (v_admin);
    insert into public.referral_claims (referred_id, referrer_id, status, reward_days, rewarded_at) values (v_new, v_ref, 'rewarded', 7, now());
    insert into public.payment_requests (driver_id, country, months, amount_minor, currency, transfer_reference, status)
    values (v_new, 'SA', 1, 1000, 'SAR', 'R17-REF-1', 'approved') returning id into v_req;
    perform set_config('request.jwt.claim.sub', v_admin::text, true);
    select pro_until into v_before from public.drivers where id = v_ref;

    -- §3.7: the refund takes the inviter's reward back.
    r := public.admin_refund_payment(v_req, 'chargeback');
    if (select status from public.referral_claims where referred_id = v_new) <> 'rejected_fraud' then raise exception 'EXPECTATION FAILED: the claim stays rewarded'; end if;
    if (select pro_until from public.drivers where id = v_ref) > v_before - interval '6 days' then raise exception 'EXPECTATION FAILED: the reward was not taken back'; end if;

    -- §3.6: a grant over 90 days is told.
    perform public.admin_grant_days(v_ref, 120, 'test', gen_random_uuid());
    if not exists (select 1 from public.driver_notifications where driver_id = v_admin and title like 'منح كبير%') then
        raise exception 'EXPECTATION FAILED: a large grant was not told';
    end if;

    -- §3.4: the block list by a number.
    insert into private.blocklist (digest, kind, reason) values (public.identity_digest('phone', '+966500014004'), 'phone', 'test');
    r := public.admin_blocklist_inspect('0500014004');
    if jsonb_array_length(r) <> 1 then raise exception 'EXPECTATION FAILED: the block list lookup: %', r; end if;

    reset role;
    delete from private.blocklist where digest = public.identity_digest('phone', '+966500014004');
    delete from public.driver_notifications where driver_id in (v_admin, v_ref, v_new);
    delete from public.payment_requests where driver_id = v_new;
    delete from public.referral_claims where referred_id = v_new;
    delete from public.admins where user_id = v_admin;
    delete from public.drivers where id in (v_new, v_ref, v_admin);
    delete from auth.users where id in (v_admin, v_ref, v_new);
end $$;
