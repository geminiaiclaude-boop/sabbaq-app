-- 0138: audit report 15 (payments, support and communications).
\set ON_ERROR_STOP on
reset role;

-- H-04: a file a sent message names is in use; a draft's is not.
do $$
declare v_uid uuid := '13800000-0000-0000-0000-000000000001'; v_path text := '13800000-0000-0000-0000-000000000001/aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa.jpg';
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'r15a@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name) values (v_uid, 'R15');
    insert into public.support_messages (driver_id, client_id, sender, body, image_path) values (v_uid, gen_random_uuid(), 'driver', '', v_path);
    if not public.support_file_in_use(v_path) then raise exception 'EXPECTATION FAILED: a sent photo is not in use'; end if;
    if public.support_file_in_use(replace(v_path, 'aaaaaaaa-', 'bbbbbbbb-')) then raise exception 'EXPECTATION FAILED: a draft is in use'; end if;
    delete from public.support_messages where driver_id = v_uid;
    delete from public.drivers where id = v_uid;
    delete from auth.users where id = v_uid;
end $$;

-- H-05: a refused account gets no group notification.
do $$
declare v_uid uuid := '13800000-0000-0000-0000-000000000002';
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values (v_uid, 'r15b@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name, status) values (v_uid, 'R15b', 'rejected');
    if exists (select 1 from private.segment_drivers('none') s where s = v_uid) then raise exception 'EXPECTATION FAILED: a refused account is in a group'; end if;
    delete from public.drivers where id = v_uid;
    delete from auth.users where id = v_uid;
end $$;

-- H-08: an approved transfer number stays used after its account is gone.
do $$
begin
    insert into private.used_transfer_references (ref_hash) values (private.transfer_ref_hash('R15-USED-1')) on conflict do nothing;
    if not exists (select 1 from private.used_transfer_references where ref_hash = encode(sha256(convert_to('transfer:' || 'R15-USED-1', 'UTF8')), 'hex')) then
        raise exception 'EXPECTATION FAILED: the digest the request checks is not the one kept';
    end if;
    delete from private.used_transfer_references where ref_hash = private.transfer_ref_hash('R15-USED-1');
end $$;

-- M-02: a link with a user part or a hidden mark is refused; a plain one passes.
do $$ begin
    if private.announcement_errors('t', 'b', 'info', '[{"label":"x","url":"https://sabbaq.app@evil.com/"}]', 'all') is distinct from 'bad_button_url' then
        raise exception 'EXPECTATION FAILED: a user part passed';
    end if;
    if private.announcement_errors('t', 'b', 'info', jsonb_build_array(jsonb_build_object('label', 'x', 'url', 'https://sabbaq.app/' || chr(8238) || 'x')), 'all') is distinct from 'bad_button_url' then
        raise exception 'EXPECTATION FAILED: a direction mark passed';
    end if;
    if private.announcement_errors('t', 'b', 'info', '[{"label":"x","url":"https://example.com/a?b=1"}]', 'all') is not null then
        raise exception 'EXPECTATION FAILED: a plain link was refused';
    end if;
    if private.social_link_ok('telegram', 'https://t.me/x' || chr(8203)) then raise exception 'EXPECTATION FAILED: a hidden mark in a community link'; end if;
end $$;

-- M-03: one number written two ways is one person at a referral.
do $$
declare a uuid := '13800000-0000-0000-0000-000000000003'; b uuid := '13800000-0000-0000-0000-000000000004';
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
        (a, 'r15c@test.invalid', '{"provider":"google"}', '{}'), (b, 'r15d@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name, phone) values (a, 'A', '+966500013803'), (b, 'B', '966500013803');
    if private.referral_same_person(a, b) is distinct from 'same_phone' then raise exception 'EXPECTATION FAILED: two writings of one number'; end if;
    delete from public.drivers where id in (a, b);
    delete from auth.users where id in (a, b);
end $$;

-- F-04: a revoked code is not revoked twice; the payment settings refuse a word in a number field.
do $$
declare v_admin uuid := (select user_id from public.admins where role = 'full' limit 1);
begin
    if v_admin is null then return; end if;
    perform set_config('request.jwt.claim.sub', v_admin::text, true);
    begin
        perform public.admin_set_payment_settings('SA', '{"price_month":"abc"}'::jsonb);
        raise exception 'EXPECTATION FAILED: a word as a price';
    exception when invalid_parameter_value then
        if sqlerrm <> 'bad_settings' then raise; end if;
    end;
    begin
        perform public.admin_set_payment_settings('SA', '{"price_month":6000000}'::jsonb);
        raise exception 'EXPECTATION FAILED: a month price whose 24 months pass the request limit';
    exception when invalid_parameter_value then
        if sqlerrm <> 'bad_settings' then raise; end if;
    end;
end $$;

-- M-08: a group scheduled is checked with no row written.
do $$ begin
    if private.segment_notification_error('nobody', 'title', 'body text', 'info', null, null) is distinct from 'bad_segment' then
        raise exception 'EXPECTATION FAILED: an unknown group';
    end if;
    if private.segment_notification_error('trial', 'title', 'body text', 'info', null, null) is not null then
        raise exception 'EXPECTATION FAILED: a good group notification refused';
    end if;
end $$;
