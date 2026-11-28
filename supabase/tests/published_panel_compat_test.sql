-- 0143: every signature the published panel calls answers an administrator again, and none answers a driver.
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('a1430000-0000-0000-0000-000000000001', 'a143-admin@test.invalid', '{"provider":"google"}', '{}'),
    ('a1430000-0000-0000-0000-000000000002', 'a143-driver@test.invalid', '{"provider":"google"}', '{}')
on conflict do nothing;
insert into public.drivers (id, full_name, phone, status, trial_until) values
    ('a1430000-0000-0000-0000-000000000002', 'Compat Driver', '+966551430002', 'active', now() + interval '3 days')
on conflict (id) do nothing;
insert into public.admins (user_id) values ('a1430000-0000-0000-0000-000000000001') on conflict do nothing;

do $$
declare sig text;
begin
    -- Every published signature is executable by accounts (the body then checks the administrator).
    foreach sig in array array[
        'public.admin_block_account(uuid, text)', 'public.admin_end_access(uuid, text)',
        'public.admin_set_status(uuid, public.driver_status, text)', 'public.admin_generate_codes(integer, integer, text)',
        'public.admin_notify_segment(text, text, text, text, text, timestamptz)',
        'public.admin_send_notification(uuid, text, text, text, text, timestamptz)',
        'public.admin_publish_announcement(text, text, text, jsonb, text, integer)',
        'public.admin_publish_announcement(text, text, text, jsonb, text, integer, timestamptz)',
        'public.admin_set_global_zones(text, boolean, jsonb)', 'public.admin_set_zone_limits(integer, numeric)',
        'public.admin_onboarding_funnel(integer)', 'public.admin_stuck_drivers(integer)', 'public.admin_grant_days(uuid, integer)'] loop
        if not has_function_privilege('authenticated', sig::regprocedure, 'execute') then
            raise exception 'EXPECTATION FAILED: % is closed to the published panel', sig;
        end if;
    end loop;
end $$;

set role authenticated;
select set_config('request.jwt.claim.sub', 'a1430000-0000-0000-0000-000000000001', false);
-- As the published panel calls them: they answer.
select public.admin_grant_days('a1430000-0000-0000-0000-000000000002', 5);
do $$ begin
    if jsonb_typeof(public.admin_onboarding_funnel(30)) is null then raise exception 'EXPECTATION FAILED: the funnel'; end if;
    if jsonb_typeof(public.admin_stuck_drivers(3)) is null then raise exception 'EXPECTATION FAILED: the stuck drivers'; end if;
    perform public.admin_send_notification('a1430000-0000-0000-0000-000000000002', 'Compat title', 'Compat body', 'info', null, null);
    perform public.admin_end_access('a1430000-0000-0000-0000-000000000002', 'compat test');
    perform public.admin_set_status('a1430000-0000-0000-0000-000000000002', 'active', 'compat test');
end $$;

-- A driver is refused by the bodies, as before.
select set_config('request.jwt.claim.sub', 'a1430000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_grant_days('a1430000-0000-0000-0000-000000000002', 5);
    raise exception 'EXPECTATION FAILED: a driver granted days';
exception when sqlstate '42501' then null;
end $$;
reset role;
