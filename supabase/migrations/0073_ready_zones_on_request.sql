-- 0073: the ready zones reach only an app that asks for them (owner, 2026-11-11: «أوقف الذي يعمل افتراضيًا في النسخ
-- المنشورة»).
--
-- Apps up to 2.0.3-20261104 apply every ready zone of the driver's city as soon as «مناطق أتجنبها» is on, without the
-- driver choosing any. From batch 8 every ready place is off until the driver switches it on, and the app asks with
-- p_choice => true. Without it (the published apps call zone_policy with no argument) the zones list is empty, so
-- nothing applies by itself on those phones; their own zones, the limit and the proximity still arrive as before.
-- Safe to apply before the release: the new app is the only caller that passes p_choice.

drop function if exists public.zone_policy();

create or replace function public.zone_policy(p_choice boolean default false) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_row jsonb := private.zone_policy_row(); v_country text; v_own int; v_c jsonb;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then raise exception 'account_blocked' using errcode = '42501'; end if;
    select private.driver_country(id), max_active_zones into v_country, v_own from public.drivers where id = auth.uid();
    v_c := case when v_country is null then null else v_row -> 'countries' -> v_country end;
    return jsonb_build_object(
        'version', v_row -> 'version',
        'country', v_country,
        'zones', case when p_choice and coalesce((v_c ->> 'enabled')::boolean, false) then coalesce(v_c -> 'zones', '[]'::jsonb) else '[]'::jsonb end,
        'max_active_zones', coalesce(v_own, (v_row ->> 'default_max_zones')::int),
        'proximity_km', v_row -> 'proximity_km');
end $$;

revoke all on function public.zone_policy(boolean) from public, anon;
grant execute on function public.zone_policy(boolean) to authenticated;
