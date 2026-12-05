-- 0216 (owner 2026-12-05): «تقديم طلب وكيل … لماذا متوقف … وهل الإدارة تقدر تشغيله من لوحة الإدارة».
-- 1. «المفاتيح» gains the agents switch (private.agent_settings.enabled, the same setting «الوكلاء ← الإعدادات» writes).
-- 2. my_agent_application says why joining is closed ('off' or 'admin'); published apps read «open» as before.

create or replace function public.admin_feature_switches() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    g private.geocode_settings;
    a private.autoheal_settings;
    c jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    select * into g from private.geocode_settings where id;
    select * into a from private.autoheal_settings limit 1;
    c := coalesce((select jsonb_object_agg(key, value) from public.app_config
                   where key in ('road_alerts', 'referrals', 'maintenance', 'timing_autotune', 'geocode_share')), '{}'::jsonb);
    return jsonb_build_array(
        jsonb_build_object('key', 'google_geocode', 'on', coalesce(g.enabled, false),
            'blocked', case when coalesce(g.google_api_key, '') = '' then 'needs_google_key' end),
        jsonb_build_object('key', 'google_places', 'on', coalesce(g.places_enabled, false),
            'blocked', case when coalesce(g.google_api_key, '') = '' then 'needs_google_key'
                            when not coalesce(g.enabled, false) then 'needs_google_geocode' end),
        jsonb_build_object('key', 'payments_sa', 'on', coalesce((select enabled from public.payment_settings where country = 'SA'), false),
            'blocked', case when not exists (select 1 from public.payment_settings where country = 'SA' and iban is not null
                                             and account_name is not null) then 'needs_bank_details' end),
        jsonb_build_object('key', 'payments_jo', 'on', coalesce((select enabled from public.payment_settings where country = 'JO'), false),
            'blocked', case when not exists (select 1 from public.payment_settings where country = 'JO' and (iban is not null or cliq is not null)
                                             and account_name is not null) then 'needs_bank_details' end),
        jsonb_build_object('key', 'road_alerts', 'on', coalesce((c -> 'road_alerts' ->> 'enabled')::boolean, false)),
        jsonb_build_object('key', 'referrals', 'on', coalesce((c -> 'referrals' ->> 'enabled')::boolean, false)),
        jsonb_build_object('key', 'maintenance', 'on', coalesce((c -> 'maintenance' ->> 'on')::boolean, false),
            'blocked', case when coalesce(c -> 'maintenance' ->> 'message_ar', '') = '' or coalesce(c -> 'maintenance' ->> 'message_en', '') = ''
                            then 'needs_message' end),
        jsonb_build_object('key', 'timing_autotune', 'on', coalesce(c -> 'timing_autotune', 'true'::jsonb) <> 'false'::jsonb),
        jsonb_build_object('key', 'geocode_share', 'on', coalesce(c -> 'geocode_share', 'true'::jsonb) <> 'false'::jsonb),
        jsonb_build_object('key', 'autoheal', 'on', coalesce(a.enabled, false)),
        jsonb_build_object('key', 'autoheal_edge_writer', 'on', coalesce(a.writer, '') = 'edge'),
        -- The marketing agents (0210): new commissions, the agent links and joining from the driver's page.
        jsonb_build_object('key', 'agents', 'on', coalesce((select enabled from private.agent_settings), true)));
end $$;
revoke all on function public.admin_feature_switches() from public, anon;
grant execute on function public.admin_feature_switches() to authenticated;

create or replace function public.admin_set_feature_switch(p_key text, p_on boolean) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_item jsonb;
    v_cfg jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    if p_on is null then raise exception 'invalid_settings' using errcode = '22023'; end if;
    select s into v_item from jsonb_array_elements(public.admin_feature_switches()) s where s ->> 'key' = p_key;
    if v_item is null then raise exception 'unknown_switch' using errcode = '22023'; end if;
    -- Turning on what cannot run yet is refused with what it needs; turning off is always allowed.
    if p_on and v_item ->> 'blocked' is not null then raise exception '%', v_item ->> 'blocked' using errcode = '22023'; end if;
    if p_key = 'google_geocode' then
        update private.geocode_settings set enabled = p_on where id;
        if not p_on then update private.geocode_settings set places_enabled = false where id; end if;
    elsif p_key = 'google_places' then
        update private.geocode_settings set places_enabled = p_on where id;
    elsif p_key in ('payments_sa', 'payments_jo') then
        update public.payment_settings set enabled = p_on, updated_at = now() where country = upper(right(p_key, 2));
    elsif p_key in ('road_alerts', 'referrals') then
        v_cfg := coalesce((select value from public.app_config where key = p_key), '{}'::jsonb);
        insert into public.app_config (key, value) values (p_key, jsonb_set(v_cfg, '{enabled}', to_jsonb(p_on)))
        on conflict (key) do update set value = excluded.value;
    elsif p_key = 'maintenance' then
        v_cfg := (select value from public.app_config where key = 'maintenance');
        perform public.admin_set_maintenance(p_on, v_cfg ->> 'message_ar', v_cfg ->> 'message_en');
    elsif p_key in ('timing_autotune', 'geocode_share') then
        insert into public.app_config (key, value) values (p_key, to_jsonb(p_on))
        on conflict (key) do update set value = excluded.value;
    elsif p_key = 'autoheal' then
        update private.autoheal_settings set enabled = p_on;
    elsif p_key = 'autoheal_edge_writer' then
        update private.autoheal_settings set writer = case when p_on then 'edge' else 'claude_code' end;
    elsif p_key = 'agents' then
        update private.agent_settings set enabled = p_on, updated_at = now(), updated_by = auth.uid();
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'set_feature_switch', p_key, jsonb_build_object('on', p_on));
    return public.admin_feature_switches();
end $$;
revoke all on function public.admin_set_feature_switch(text, boolean) from public, anon;
grant execute on function public.admin_set_feature_switch(text, boolean) to authenticated;

create or replace function public.my_agent_application() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare s private.agent_settings; ap private.agent_applications;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return null; end if;
    if exists (select 1 from private.agents where driver_id = auth.uid() and status <> 'revoked') then return null; end if;
    select * into s from private.agent_settings;
    select * into ap from private.agent_applications where driver_id = auth.uid() order by created_at desc limit 1;
    return jsonb_build_object(
        'open', s.enabled and not exists (select 1 from public.admins where user_id = auth.uid()),
        -- Why it is closed, for the page to say it: the administration turned agents off, or this account is an
        -- administrator (never an agent). Both read «closed» before, and an administrator took it for agents being off.
        'why', case when not s.enabled then 'off'
                    when exists (select 1 from public.admins where user_id = auth.uid()) then 'admin' end,
        'pct', s.default_pct, 'every_payment', s.every_payment,
        'status', ap.status, 'created_at', ap.created_at, 'decided_at', ap.decided_at, 'reason', ap.reason,
        'again_at', case when ap.status = 'declined' then ap.decided_at + interval '7 days' end);
end $$;
revoke all on function public.my_agent_application() from public, anon;
grant execute on function public.my_agent_application() to authenticated;
