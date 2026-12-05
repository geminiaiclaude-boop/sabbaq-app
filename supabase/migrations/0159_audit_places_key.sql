-- Audit 29 H-02: switching Google Places wrote two audit rows (the trigger's and set_places_enabled), and a changed or
-- cleared Google key left no trace (the key is stripped from the row, rightly). The trigger leaves the Places switch to its
-- own row and marks a key rotation by «key: changed|cleared», never the key.
create or replace function private.audit_admin_change() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb := to_jsonb(coalesce(new, old));
begin
    if current_setting('sabbaq.erasing_account', true) = 'on' then return coalesce(new, old); end if;
    -- A bulk send writes its own one summary row (notify_segment, journey_guide, renew_expired): one audit row per
    -- driver's notification beside it filled the log and its export limit (audit 06 F-01).
    if tg_table_name = 'driver_notifications' and coalesce(current_setting('sabbaq.bulk_notify', true), '') = 'on' then
        return coalesce(new, old);
    end if;
    if auth.uid() is null or not public.is_admin() then return coalesce(new, old); end if;
    -- Places switched on or off writes its own readable row (set_places_enabled): not a second one here (audit 29 H-02).
    if tg_table_name = 'geocode_settings' and tg_op = 'UPDATE'
       and (to_jsonb(new) - 'places_enabled') = (to_jsonb(old) - 'places_enabled') then
        return new;
    end if;
    -- A write that changes nothing but its counters (a settings read, an address hit) is not a change (audit 16 3.9).
    if tg_op = 'UPDATE' and (to_jsonb(new) - 'hits' - 'last_hit_at' - 'updated_at') = (to_jsonb(old) - 'hits' - 'last_hit_at' - 'updated_at') then
        return new;
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), lower(tg_table_name) || '_' || lower(tg_op),
            coalesce(v_row ->> 'id', v_row ->> 'driver_id', v_row ->> 'key', v_row ->> 'text_key'),
            (v_row - 'body' - 'value' - 'google_api_key' - 'places_api_key' - 'nodes')
            -- The key itself never; that it changed or was cleared, so a key rotation shows in the log (audit 29 H-02).
            || case when tg_table_name = 'geocode_settings' and tg_op = 'UPDATE'
                         and (to_jsonb(new) ->> 'google_api_key') is distinct from (to_jsonb(old) ->> 'google_api_key')
                    then jsonb_build_object('key', case when coalesce(to_jsonb(new) ->> 'google_api_key', '') = '' then 'cleared' else 'changed' end)
                    else '{}'::jsonb end);
    return coalesce(new, old);
end $$;
revoke all on function private.audit_admin_change() from public, anon, authenticated;
