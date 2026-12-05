-- 0121 (owner, 2026-11-22): the ready zones page sorts its places in tabs, and the administration adds a tab of its
-- own remotely, without an app update. A tab is a zone category: the five built-in ones (airport, hospital, embassy,
-- government, other) and the administration's own, each with an id and its name in Arabic and English, kept in the
-- zone policy beside the countries. The phone shows a tab for every category its city has places in; a phone older
-- than this shows a place of a new category under «other», and the engine never reads the category, so no published
-- version changes what it accepts. A tab that still holds places is not removed. Saving the tabs does not raise the
-- policy version, which tells the phones about new zones.

create or replace function private.zone_category_builtin() returns text[]
language sql immutable as $$ select array['airport', 'hospital', 'embassy', 'government', 'other'] $$;
revoke all on function private.zone_category_builtin() from public, anon, authenticated;

-- The administration's own tabs: up to 30, each {id, ar, en}; the id lowercase like a city id and not a built-in
-- one, unique; the names 1-30 characters.
create or replace function private.zone_categories_ok(p jsonb) returns boolean
language plpgsql immutable as $$
declare c jsonb; v_ids text[] := '{}';
begin
    if p is null or jsonb_typeof(p) <> 'array' or jsonb_array_length(p) > 30 then return false; end if;
    for c in select * from jsonb_array_elements(p) loop
        if jsonb_typeof(c) <> 'object' or jsonb_typeof(c -> 'id') <> 'string' or jsonb_typeof(c -> 'ar') <> 'string'
           or jsonb_typeof(c -> 'en') <> 'string'
           or (c ->> 'id') !~ '^[a-z0-9_-]{1,30}$' or (c ->> 'id') = any (private.zone_category_builtin())
           or (c ->> 'id') = any (v_ids)
           or char_length(btrim(c ->> 'ar')) not between 1 and 30 or char_length(btrim(c ->> 'en')) not between 1 and 30 then
            return false;
        end if;
        v_ids := v_ids || (c ->> 'id');
    end loop;
    return true;
end $$;
revoke all on function private.zone_categories_ok(jsonb) from public, anon, authenticated;

-- Every zone's category is a built-in one or one of [p_categories].
create or replace function private.zone_categories_known(p_zones jsonb, p_categories jsonb) returns boolean
language sql immutable as $$
    select not exists (
        select 1 from jsonb_array_elements(coalesce(p_zones, '[]'::jsonb)) z
        where z ? 'category'
          and (z ->> 'category') <> all (private.zone_category_builtin())
          and not exists (select 1 from jsonb_array_elements(coalesce(p_categories, '[]'::jsonb)) c where c ->> 'id' = z ->> 'category'))
$$;
revoke all on function private.zone_categories_known(jsonb, jsonb) from public, anon, authenticated;

-- 0022's rules with the category any id of the same form; whether it is a known tab is checked on save against the
-- policy's tabs (the shipped lists 0028 and 0072 hold built-in categories only).
create or replace function private.zones_ok(p_zones jsonb) returns boolean
language plpgsql immutable as $$
declare z jsonb; p jsonb;
begin
    if p_zones is null or jsonb_typeof(p_zones) <> 'array' or jsonb_array_length(p_zones) > 500 then return false; end if;
    for z in select * from jsonb_array_elements(p_zones) loop
        if jsonb_typeof(z) <> 'object' or jsonb_typeof(z -> 'name') <> 'string'
            or length(btrim(z ->> 'name')) not between 1 and 60
            or (z ? 'active' and jsonb_typeof(z -> 'active') <> 'boolean')
            or (z ? 'city' and (jsonb_typeof(z -> 'city') <> 'string' or (z ->> 'city') !~ '^[a-z0-9_-]{1,40}$'))
            or (z ? 'category' and (jsonb_typeof(z -> 'category') <> 'string' or (z ->> 'category') !~ '^[a-z0-9_-]{1,30}$'))
            or jsonb_typeof(z -> 'points') <> 'array' or jsonb_array_length(z -> 'points') not between 3 and 100 then
            return false;
        end if;
        for p in select * from jsonb_array_elements(z -> 'points') loop
            if jsonb_typeof(p) <> 'array' or jsonb_array_length(p) <> 2
                or jsonb_typeof(p -> 0) <> 'number' or jsonb_typeof(p -> 1) <> 'number'
                or (p ->> 0)::numeric not between -90 and 90 or (p ->> 1)::numeric not between -180 and 180 then
                return false;
            end if;
        end loop;
    end loop;
    return true;
end $$;

-- 0017's policy row, with the tabs.
create or replace function private.zone_policy_row() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'version', coalesce((v ->> 'version')::int, 0),
        'default_max_zones', coalesce((v ->> 'default_max_zones')::int, 0),
        'proximity_km', coalesce((v ->> 'proximity_km')::numeric, 0),
        'countries', coalesce(v -> 'countries', '{}'::jsonb),
        'categories', case when jsonb_typeof(v -> 'categories') = 'array' then v -> 'categories' else '[]'::jsonb end)
    from (select coalesce((select value from public.app_config where key = 'zone_policy'), '{}'::jsonb) v) s
$$;
revoke all on function private.zone_policy_row() from public, anon, authenticated;

-- 0017's save, refusing a zone whose category is not a tab.
create or replace function public.admin_set_global_zones(p_country text, p_enabled boolean, p_zones jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_country is null or p_country not in ('SA', 'JO') or p_enabled is null or not private.zones_ok(p_zones) then
        raise exception 'invalid_zones' using errcode = '22023';
    end if;
    v_row := private.zone_policy_row();
    if not private.zone_categories_known(p_zones, v_row -> 'categories') then
        raise exception 'unknown_zone_category' using errcode = '22023';
    end if;
    v_row := jsonb_set(v_row, '{countries}', (v_row -> 'countries') || jsonb_build_object(p_country,
        jsonb_build_object('enabled', p_enabled, 'zones', p_zones)));
    v_row := jsonb_set(v_row, '{version}', to_jsonb((v_row ->> 'version')::int + 1));
    return private.save_zone_policy(v_row, 'set_global_zones',
        p_country || ':' || jsonb_array_length(p_zones) || ':' || case when p_enabled then 'on' else 'off' end);
end $$;
revoke all on function public.admin_set_global_zones(text, boolean, jsonb) from public, anon;
grant execute on function public.admin_set_global_zones(text, boolean, jsonb) to authenticated;

-- The administration's tabs over [p_expected], the tabs as loaded ('stale_version' when another administrator
-- changed them meanwhile). A tab that still holds places in any country is not removed.
create or replace function public.admin_set_zone_categories(p_categories jsonb, p_expected jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if not private.zone_categories_ok(p_categories) or p_expected is null or jsonb_typeof(p_expected) <> 'array' then
        raise exception 'invalid_categories' using errcode = '22023';
    end if;
    perform 1 from public.app_config where key = 'zone_policy' for update;
    v_row := private.zone_policy_row();
    if (v_row -> 'categories') is distinct from p_expected then raise exception 'stale_version' using errcode = '22023'; end if;
    if exists (select 1 from jsonb_each(v_row -> 'countries') c
               where not private.zone_categories_known(c.value -> 'zones', p_categories)) then
        raise exception 'category_in_use' using errcode = '22023';
    end if;
    v_row := jsonb_set(v_row, '{categories}', p_categories);
    return private.save_zone_policy(v_row, 'set_zone_categories', jsonb_array_length(p_categories)::text);
end $$;
revoke all on function public.admin_set_zone_categories(jsonb, jsonb) from public, anon;
grant execute on function public.admin_set_zone_categories(jsonb, jsonb) to authenticated;

-- 0073's driver answer, with the tabs.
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
        'proximity_km', v_row -> 'proximity_km',
        'categories', v_row -> 'categories');
end $$;
revoke all on function public.zone_policy(boolean) from public, anon;
grant execute on function public.zone_policy(boolean) to authenticated;
