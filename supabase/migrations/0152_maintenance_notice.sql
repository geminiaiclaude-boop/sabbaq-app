-- Audit report 31-17: a maintenance notice the administration switches on. Every phone shows it at the top of
-- «حالة العمل» (and once as a dialog) while it is on. It never stops accepting: a subscriber is not stopped because the
-- server is being worked on (handbook rule 1.6); the notice only tells the driver.
insert into public.app_config (key, value)
values ('maintenance', '{"on": false, "message_ar": "", "message_en": ""}'::jsonb)
on conflict (key) do nothing;

create or replace function public.maintenance_notice() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select case when auth.uid() is null then '{"on": false}'::jsonb
                else coalesce((select value from public.app_config where key = 'maintenance'), '{"on": false}'::jsonb) end;
$$;

create or replace function public.admin_set_maintenance(p_on boolean, p_message_ar text, p_message_en text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_value jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_on is null or (p_on and (char_length(btrim(coalesce(p_message_ar, ''))) not between 1 and 300
                                  or char_length(btrim(coalesce(p_message_en, ''))) not between 1 and 300)) then
        raise exception 'invalid_settings' using errcode = '22023';
    end if;
    v_value := jsonb_build_object('on', p_on, 'message_ar', btrim(coalesce(p_message_ar, '')), 'message_en', btrim(coalesce(p_message_en, '')),
        'since', now());
    insert into public.app_config (key, value) values ('maintenance', v_value)
    on conflict (key) do update set value = excluded.value;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'set_maintenance', 'maintenance', v_value);
    -- Every phone hears it at once (the same wake-up an account change sends).
    insert into public.push_queue (driver_id, reason) values (null, 'maintenance');
    perform private.push_kick();
    return v_value;
end $$;

revoke all on function public.maintenance_notice() from public, anon;
grant execute on function public.maintenance_notice() to authenticated;
revoke all on function public.admin_set_maintenance(boolean, text, text) from public, anon;
grant execute on function public.admin_set_maintenance(boolean, text, text) to authenticated;
