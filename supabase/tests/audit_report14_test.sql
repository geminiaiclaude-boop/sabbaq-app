-- 0137: audit report 14 (authentication, licences and blocks).
\set ON_ERROR_STOP on
reset role;

-- C-01: a blocked number opens no new account, at the decision and again at the binding.
do $$
declare d jsonb; b jsonb; v_uid uuid := '13700000-0000-0000-0000-000000000001';
begin
    insert into private.blocklist (digest, kind, reason) values (public.identity_digest('phone', '+966500013701'), 'phone', 'test');
    d := public.phone_access_decide('0500013701', null, null, 'secret12', null, 'register', 'c01');
    if d ->> 'decision' <> 'blocked' then raise exception 'EXPECTATION FAILED: register with a blocked number: %', d; end if;
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'phone-966500013701@users.sabbaq.invalid', '{}', '{}');
    b := public.phone_access_bind('0500013701', v_uid, null, null, 'secret12', 'سائق');
    if b ->> 'error' is distinct from 'blocked' then raise exception 'EXPECTATION FAILED: bind with a blocked number: %', b; end if;
    delete from auth.users where id = v_uid;
    delete from private.blocklist where digest = public.identity_digest('phone', '+966500013701');
    delete from private.phone_access_attempts where phone = '+966500013701';
end $$;

-- C-01: the sign-up's fingerprint is the person's.
do $$
declare v_uid uuid := '13700000-0000-0000-0000-000000000002'; fp text := repeat('ab', 32);
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'phone-966500013702@users.sabbaq.invalid', '{}', '{}');
    perform public.phone_access_bind('0500013702', v_uid, null, fp, 'secret12', 'سائق');
    if not exists (select 1 from private.person_digests(v_uid) where digest = fp) then raise exception 'EXPECTATION FAILED: the fingerprint is not the person''s'; end if;
    delete from private.phone_accounts where user_id = v_uid;
    delete from public.drivers where id = v_uid;
    delete from auth.users where id = v_uid;
end $$;
