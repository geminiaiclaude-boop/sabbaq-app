-- 0044: what a blocked account's remaining access token can still do (owner, 2026-11-07, closing the
-- review of 0043). The block now also counts an account whose identity is on the blocklist before its
-- first licence check. Deleting the account would drop the sign-in ban, so a blocked account cannot do
-- it by itself; the administration can. Each function below is its latest version plus one check.

create or replace function private.account_blocked(p_uid uuid) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.drivers d where d.id = p_uid and d.status = 'banned')
        or exists (select 1 from private.block_collateral bc where bc.account_id = p_uid)
        or exists (select 1 from private.matched_block_digests(p_uid, null));
$$;
revoke all on function private.account_blocked(uuid) from public, anon, authenticated;

create or replace function public.zone_policy() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_row jsonb := private.zone_policy_row(); v_country text; v_own int; v_c jsonb;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then raise exception 'account_blocked' using errcode = '42501'; end if;
    select private.zone_country(phone), max_active_zones into v_country, v_own from public.drivers where id = auth.uid();
    v_c := case when v_country is null then null else v_row -> 'countries' -> v_country end;
    return jsonb_build_object(
        'version', v_row -> 'version',
        'country', v_country,
        'zones', case when coalesce((v_c ->> 'enabled')::boolean, false) then coalesce(v_c -> 'zones', '[]'::jsonb) else '[]'::jsonb end,
        'max_active_zones', coalesce(v_own, (v_row ->> 'default_max_zones')::int),
        'proximity_km', v_row -> 'proximity_km');
end $$;

create or replace function public.zone_places(p_lat double precision, p_lng double precision, p_radius integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_settings private.geocode_settings;
    v_today integer;
    v_month integer;
    v_cell text;
    v_places jsonb;
    v_result jsonb;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'not_eligible' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) then raise exception 'unregistered' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        raise exception 'not_eligible' using errcode = '42501';
    end if;
    if p_lat is null or p_lng is null or p_lat not between -90 and 90 or p_lng not between -180 and 180
       or p_radius is null or p_radius not between 250 and 1500 then
        raise exception 'invalid_point' using errcode = '22023';
    end if;

    select * into v_settings from private.geocode_settings where id;
    if v_settings.id is null or not v_settings.enabled or not v_settings.places_enabled
       or coalesce(v_settings.google_api_key, '') = '' then
        return jsonb_build_object('status', 'unavailable', 'reason', 'disabled');
    end if;
    insert into private.geocode_usage (driver_id, day, lookups) values (v_uid, current_date, 1)
    on conflict (driver_id, day) do update set lookups = private.geocode_usage.lookups + 1
    returning lookups into v_today;
    if v_today > v_settings.driver_daily_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'driver_cap');
    end if;

    -- About 110 m cells: neighbouring drivers warming the same zone share one answer.
    v_cell := format('%s,%s,%s', round(p_lat::numeric, 3), round(p_lng::numeric, 3), p_radius);
    select places into v_places from private.places_cells where cell = v_cell and created_at > now() - interval '30 days';
    if found then return jsonb_build_object('status', 'resolved', 'places', v_places); end if;

    select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    if v_month + 2 > v_settings.monthly_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'monthly_cap');
    end if;
    update private.geocode_usage set calls = calls + 2 where driver_id = v_uid and day = current_date;

    v_result := private.places_fetch(p_lat, p_lng, p_radius, v_settings.google_api_key);
    if v_result is null then return jsonb_build_object('status', 'unavailable', 'reason', 'fetch_failed'); end if;
    insert into private.places_cells (cell, places) values (v_cell, v_result -> 'places')
    on conflict (cell) do update set places = excluded.places, created_at = now();
    return jsonb_build_object('status', 'resolved', 'places', v_result -> 'places');
end;
$$;

create or replace function public.geocode_resolve(p_key text, p_text text, p_lat double precision default null,
                                                  p_lng double precision default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_key text := private.geocode_fold(p_text);
    v_points jsonb;
    v_settings private.geocode_settings;
    v_month integer;
    v_today integer;
    v_bounds text;
    v_lat double precision;
    v_lng double precision;
    v_result jsonb;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'not_eligible' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) then raise exception 'unregistered' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        raise exception 'not_eligible' using errcode = '42501';
    end if;
    if p_text is null or char_length(btrim(p_text)) not between 1 and 300 or char_length(v_key) not between 1 and 200 then
        raise exception 'invalid_address' using errcode = '22023';
    end if;

    select * into v_settings from private.geocode_settings where id;
    insert into private.geocode_usage (driver_id, day, lookups) values (v_uid, current_date, 1)
    on conflict (driver_id, day) do update set lookups = private.geocode_usage.lookups + 1
    returning lookups into v_today;
    if v_today > coalesce(v_settings.driver_daily_cap, 0) then
        return jsonb_build_object('status', 'unavailable', 'reason', 'driver_cap');
    end if;

    update public.geocode_cache set hits = hits + 1 where key = v_key returning points into v_points;
    if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;

    if v_settings.id is null or not v_settings.enabled or coalesce(v_settings.google_api_key, '') = '' then
        return jsonb_build_object('status', 'unavailable', 'reason', 'disabled');
    end if;
    select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    if v_month >= v_settings.monthly_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'monthly_cap');
    end if;
    update private.geocode_usage set calls = calls + 1 where driver_id = v_uid and day = current_date;

    if p_lat is not null and p_lng is not null and p_lat between -90 and 90 and p_lng between -180 and 180 then
        v_lat := round(p_lat * 2) / 2.0;
        v_lng := round(p_lng * 2) / 2.0;
        v_bounds := format('%s,%s|%s,%s', v_lat - 1, v_lng - 1, v_lat + 1, v_lng + 1);
    end if;
    -- Google is asked for exactly the folded text the key is, so one key always means one query.
    v_result := private.geocode_fetch(v_key, v_bounds, v_settings.google_api_key);
    if v_result is null then return jsonb_build_object('status', 'unavailable', 'reason', 'fetch_failed'); end if;

    insert into public.geocode_cache (key, points, source) values (v_key, v_result -> 'points', 'google')
    on conflict (key) do nothing;
    return jsonb_build_object('status', 'resolved', 'points', v_result -> 'points');
end;
$$;

create or replace function public.ingest_screen_sample(p_sample jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_nodes jsonb := p_sample -> 'nodes';
    c_daily_cap constant integer := 20;
    v_ok boolean;
    v_id bigint;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('stored', false, 'reason', 'blocked'); end if;
    if jsonb_typeof(p_sample) <> 'object' or octet_length(p_sample::text) > 32000 then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    if (select count(*) from public.screen_samples where ingested_by = v_uid and day = (now() at time zone 'utc')::date) >= c_daily_cap then
        return jsonb_build_object('stored', false, 'reason', 'daily_cap');
    end if;
    select bool_and(
               jsonb_typeof(n) = 'object'
               and (n - array['c','v','b','k','e','t','d']) = '{}'::jsonb
               and coalesce(n ->> 'c', '') ~ '^[A-Za-z0-9.]{0,40}$'
               and coalesce(n ->> 'v', '') ~ '^[a-z0-9_]{0,64}$'
               and (n -> 'b' is null or (jsonb_typeof(n -> 'b') = 'array' and jsonb_array_length(n -> 'b') = 4
                    and not exists (select 1 from jsonb_array_elements(n -> 'b') e where jsonb_typeof(e) <> 'number')))
               and coalesce(jsonb_typeof(n -> 'k'), 'boolean') = 'boolean'
               and coalesce(jsonb_typeof(n -> 'e'), 'boolean') = 'boolean'
               and (n -> 'd' is null or (jsonb_typeof(n -> 'd') = 'number' and (n ->> 'd')::numeric between 0 and 200))
               and coalesce(jsonb_typeof(n -> 't'), 'string') = 'string'
               and private.screen_text_ok(n ->> 't'))
      into v_ok
      from jsonb_array_elements(case when jsonb_typeof(v_nodes) = 'array' then v_nodes else '[]'::jsonb end) n;
    if not coalesce(v_ok, false) then raise exception 'invalid_sample' using errcode = '22023'; end if;
    insert into public.screen_samples (ingested_by, provider, target_app_version, app_version, reason, signature, nodes)
    values (v_uid, p_sample ->> 'provider', nullif(p_sample ->> 'target_app_version', ''), p_sample ->> 'app_version',
            p_sample ->> 'reason', p_sample ->> 'signature', v_nodes)
    on conflict do nothing
    returning id into v_id;
    return jsonb_build_object('stored', v_id is not null, 'reason', case when v_id is null then 'duplicate' end);
exception when check_violation or not_null_violation or invalid_text_representation then
    raise exception 'invalid_sample' using errcode = '22023';
end $$;

create or replace function public.delete_my_account(p_confirmation text) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid       uuid := auth.uid();
    v_had_trial boolean;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'account_blocked'); end if;
    if p_confirmation is distinct from 'DELETE' then
        return jsonb_build_object('ok', false, 'error', 'confirmation_required');
    end if;
    -- Admin accounts own generated activation codes and the admin role itself;
    -- removing one is an operator decision, never a self-service tap.
    if exists (select 1 from public.admins a where a.user_id = v_uid) then
        return jsonb_build_object('ok', false, 'error', 'admin_account');
    end if;

    perform 1 from auth.users u where u.id = v_uid for update;
    if not found then
        return jsonb_build_object('ok', false, 'error', 'not_found');
    end if;

    v_had_trial := private.erase_account(v_uid);
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'account_deleted', null, jsonb_build_object('trial_consumed', v_had_trial));
    return jsonb_build_object('ok', true);
end;
$$;
