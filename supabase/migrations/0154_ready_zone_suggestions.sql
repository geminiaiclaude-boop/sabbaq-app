-- Audit report 31-23: where the ready places («المناطق الجاهزة») can come from, without naming anyone.
--   (a) Road-alert hotspots: the city's reports grouped by about 500 m and counted, with how many different drivers
--       reported there and at which hour most; no reporter is returned.
--   (b) Avoided-area suggestions: a driver who chooses to (a switch, off by default) suggests one of their «أتجنبها»
--       zones by its centre only: no name they wrote, no account. The server keeps a one-way digest of the account with
--       a secret salt to count different drivers, and shows a spot to the administration only once 5 different drivers
--       suggested it.
--   The administration turns a spot into a ready place (a 24-point circle, optional end date). Drivers switch each ready
--   place on themselves, as always; a place past its end date leaves the list on the daily run.

create table if not exists private.suggestion_salt (id boolean primary key default true check (id), salt bytea not null);
insert into private.suggestion_salt (id, salt) values (true, extensions.gen_random_bytes(32)) on conflict (id) do nothing;
revoke all on private.suggestion_salt from public, anon, authenticated;

create table if not exists private.avoid_suggestions (
    driver_hash text not null,
    city        text not null check (city ~ '^[a-z0-9_-]{1,40}$'),
    cell        text not null,
    lat         double precision not null,
    lng         double precision not null,
    at          timestamptz not null default now(),
    primary key (driver_hash, cell)
);
create index if not exists avoid_suggestions_city_idx on private.avoid_suggestions (city, at);
revoke all on private.avoid_suggestions from public, anon, authenticated;

-- About 500 m: the same grid for the suggestions and the hotspots.
create or replace function private.spot_cell(p_lat double precision, p_lng double precision) returns text
language sql immutable as $$
    select (round(p_lat / 0.005) * 0.005)::numeric(9,3)::text || ',' || (round(p_lng / 0.005) * 0.005)::numeric(9,3)::text;
$$;

create or replace function public.submit_anonymous_avoid_suggestion(p_city text, p_lat double precision, p_lng double precision) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public, extensions as $$
declare
    v_uid uuid := auth.uid();
    v_hash text;
    v_today integer;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'not_eligible' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        raise exception 'not_eligible' using errcode = '42501';
    end if;
    if p_city is null or p_city !~ '^[a-z0-9_-]{1,40}$' or p_lat is null or p_lng is null
       or p_lat not between -90 and 90 or p_lng not between -180 and 180 then
        raise exception 'invalid_point' using errcode = '22023';
    end if;
    v_hash := encode(extensions.hmac(convert_to(v_uid::text, 'UTF8'), (select salt from private.suggestion_salt), 'sha256'), 'hex');
    select count(*) into v_today from private.avoid_suggestions where driver_hash = v_hash and at > now() - interval '1 day';
    if v_today >= 20 then return jsonb_build_object('ok', false, 'error', 'daily_cap'); end if;
    insert into private.avoid_suggestions (driver_hash, city, cell, lat, lng) values (v_hash, p_city, private.spot_cell(p_lat, p_lng), p_lat, p_lng)
    on conflict (driver_hash, cell) do update set at = now();
    return jsonb_build_object('ok', true);
end $$;

-- Spots at least 5 different drivers suggested in [p_days] days (never fewer: nobody is singled out).
create or replace function public.admin_avoid_zone_consensus(p_city text, p_days integer default 30) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return coalesce((select jsonb_agg(jsonb_build_object('cell', cell, 'lat', lat, 'lng', lng, 'drivers', drivers) order by drivers desc)
        from (select cell, avg(lat) lat, avg(lng) lng, count(distinct driver_hash) drivers
                from private.avoid_suggestions
               where city = p_city and at > now() - make_interval(days => least(greatest(coalesce(p_days, 30), 1), 90))
               group by cell having count(distinct driver_hash) >= 5) s), '[]'::jsonb);
end $$;

-- The city's road reports by spot: how many, from how many drivers, and the hour most came; the reporters are never sent.
create or replace function public.admin_road_alert_hotspots(p_city text, p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return coalesce((select jsonb_agg(jsonb_build_object('cell', cell, 'lat', lat, 'lng', lng, 'reports', reports,
                'drivers', drivers, 'peak_hour', peak_hour, 'category', category) order by reports desc)
        from (select private.spot_cell(a.lat, a.lng) cell, avg(a.lat) lat, avg(a.lng) lng, count(*) reports,
                     count(distinct a.reporter_id) drivers, mode() within group (order by extract(hour from a.created_at)::int) peak_hour,
                     mode() within group (order by a.category) category
                from public.road_alerts a
               where a.city = p_city and a.created_at > now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30))
               group by 1 order by count(*) desc limit 100) s), '[]'::jsonb);
end $$;

-- A spot becomes a ready place: a circle of [p_radius_km] (0.2–5 km), 24 points, its name and kind, an optional end.
create or replace function public.admin_promote_to_ready_zone(p_country text, p_city text, p_lat double precision, p_lng double precision,
                                                               p_radius_km double precision, p_name text, p_category text,
                                                               p_until timestamptz default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_row jsonb;
    v_zones jsonb;
    v_enabled boolean;
    v_points jsonb := '[]'::jsonb;
    i integer;
    v_a double precision;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_radius_km is null or p_radius_km not between 0.2 and 5 or p_lat not between -90 and 90 or p_lng not between -180 and 180
       or p_name is null or char_length(btrim(p_name)) not between 1 and 60 or p_city !~ '^[a-z0-9_-]{1,40}$'
       or (p_until is not null and p_until <= now()) then
        raise exception 'invalid_zones' using errcode = '22023';
    end if;
    for i in 0..23 loop
        v_a := 2 * pi() * i / 24;
        v_points := v_points || jsonb_build_array(jsonb_build_array(
            round((p_lat + (p_radius_km / 110.54) * cos(v_a))::numeric, 6),
            round((p_lng + (p_radius_km / (111.32 * cos(radians(p_lat)))) * sin(v_a))::numeric, 6)));
    end loop;
    perform 1 from public.app_config where key = 'zone_policy' for update;
    v_row := private.zone_policy_row();
    v_zones := coalesce(v_row -> 'countries' -> p_country -> 'zones', '[]'::jsonb);
    v_enabled := coalesce((v_row -> 'countries' -> p_country ->> 'enabled')::boolean, true);
    v_zones := v_zones || jsonb_build_array(jsonb_strip_nulls(jsonb_build_object('name', btrim(p_name), 'active', true, 'city', p_city,
        'category', coalesce(nullif(p_category, ''), 'other'), 'points', v_points, 'until', p_until)));
    return public.admin_set_global_zones(p_country, v_enabled, v_zones);
end $$;

-- Ready places past their end date leave the list (every phone, the published ones too, by the version they read).
create or replace function private.ready_zones_expire() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_row jsonb;
    c text;
    v_kept jsonb;
    v_changed boolean := false;
begin
    perform 1 from public.app_config where key = 'zone_policy' for update;
    v_row := private.zone_policy_row();
    for c in select jsonb_object_keys(coalesce(v_row -> 'countries', '{}'::jsonb)) loop
        select coalesce(jsonb_agg(z), '[]'::jsonb) into v_kept from jsonb_array_elements(coalesce(v_row -> 'countries' -> c -> 'zones', '[]'::jsonb)) z
         where not (z ? 'until') or (z ->> 'until')::timestamptz > now();
        if v_kept is distinct from coalesce(v_row -> 'countries' -> c -> 'zones', '[]'::jsonb) then
            v_row := jsonb_set(v_row, array['countries', c, 'zones'], v_kept);
            v_changed := true;
        end if;
    end loop;
    if v_changed then
        v_row := jsonb_set(v_row, '{version}', to_jsonb((v_row ->> 'version')::int + 1));
        perform private.save_zone_policy(v_row, 'ready_zones_expired', 'auto');
    end if;
end $$;
revoke all on function private.ready_zones_expire() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'ready_zones_expire';
        perform cron.schedule('ready_zones_expire', '17 0 * * *', 'select private.ready_zones_expire()');
    end if;
end $$;

do $$
declare f text;
begin
    foreach f in array array[
        'public.submit_anonymous_avoid_suggestion(text, double precision, double precision)',
        'public.admin_avoid_zone_consensus(text, integer)', 'public.admin_road_alert_hotspots(text, integer)',
        'public.admin_promote_to_ready_zone(text, text, double precision, double precision, double precision, text, text, timestamptz)'] loop
        execute format('revoke all on function %s from public, anon', f);
        execute format('grant execute on function %s to authenticated', f);
    end loop;
end $$;

-- Row level security on every private table (the project's rule, block_account_test): no policy, so only the
-- functions that own them read or write them.
alter table private.suggestion_salt enable row level security;
alter table private.avoid_suggestions enable row level security;
