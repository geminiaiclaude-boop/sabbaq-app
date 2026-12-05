-- 0143 opened the published panel's old signatures; 0170 closes them again (Gemini 279 #22/#27): no account calls one,
-- an administrator included, while the administration app's new forms stay open.
reset role;
do $$
declare sig text;
begin
    foreach sig in array array[
        'public.admin_block_account(uuid, text)', 'public.admin_end_access(uuid, text)',
        'public.admin_set_status(uuid, public.driver_status, text)', 'public.admin_generate_codes(integer, integer, text)',
        'public.admin_notify_segment(text, text, text, text, text, timestamptz)',
        'public.admin_send_notification(uuid, text, text, text, text, timestamptz)',
        'public.admin_publish_announcement(text, text, text, jsonb, text, integer)',
        'public.admin_publish_announcement(text, text, text, jsonb, text, integer, timestamptz)',
        'public.admin_set_global_zones(text, boolean, jsonb)', 'public.admin_set_zone_limits(integer, numeric)',
        'public.admin_onboarding_funnel(integer)', 'public.admin_stuck_drivers(integer)', 'public.admin_grant_days(uuid, integer)'] loop
        if has_function_privilege('authenticated', sig::regprocedure, 'execute') then
            raise exception 'EXPECTATION FAILED: % is still open to accounts', sig;
        end if;
    end loop;
    if not has_function_privilege('authenticated', 'public.admin_grant_days(uuid, integer, text, uuid)'::regprocedure, 'execute') then
        raise exception 'EXPECTATION FAILED: the administration app''s grant_days is closed';
    end if;
end $$;
