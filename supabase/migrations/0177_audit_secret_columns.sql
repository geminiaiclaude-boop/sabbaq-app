-- Gemini 279 #34 (audit 29 D-07): the audit trigger stripped a column «places_api_key» that no table has (checked on
-- production 2026-12-01: the only key column of an audited table is private.geocode_settings.google_api_key). The
-- stripping is now by the row's own column names: any column whose name says it is a secret (api_key, secret, token,
-- password) never reaches the log, so a secret column added later is kept out without editing this function, and no
-- phantom name stays in it. Unchanged otherwise from 0159.
create or replace function private.audit_admin_change() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_row jsonb := to_jsonb(coalesce(new, old));
    v_secrets text[];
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
    select coalesce(array_agg(k), '{}') into v_secrets
    from jsonb_object_keys(v_row) k
    where k ~* '(api_key|secret|token|password)';
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), lower(tg_table_name) || '_' || lower(tg_op),
            coalesce(v_row ->> 'id', v_row ->> 'driver_id', v_row ->> 'key', v_row ->> 'text_key'),
            (v_row - 'body' - 'value' - 'nodes' - v_secrets)
            -- The key itself never; that it changed or was cleared, so a key rotation shows in the log (audit 29 H-02).
            || case when tg_table_name = 'geocode_settings' and tg_op = 'UPDATE'
                         and (to_jsonb(new) ->> 'google_api_key') is distinct from (to_jsonb(old) ->> 'google_api_key')
                    then jsonb_build_object('key', case when coalesce(to_jsonb(new) ->> 'google_api_key', '') = '' then 'cleared' else 'changed' end)
                    else '{}'::jsonb end);
    return coalesce(new, old);
end $$;
revoke all on function private.audit_admin_change() from public, anon, authenticated;
