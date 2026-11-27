-- Audit report 16 (administration, telemetry, zones and scheduled jobs), 2026-11-27.

-- 3.3: publishing the lexicon wrote a new row without the accept ids the fleet had learned (admin_set_accept_id):
-- every phone lost them at the next sync.
create or replace function public.admin_set_shared_lexicon(p_accept text[], p_time text[], p_currency text[], p_noise text[]) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_version int;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if not (private.lexicon_words_ok(p_accept) and private.lexicon_words_ok(p_time)
            and private.lexicon_words_ok(p_currency) and private.lexicon_words_ok(p_noise)) then
        raise exception 'invalid_lexicon' using errcode = '22023';
    end if;
    -- The row is held, and every key the lists do not set (the learned accept ids above all, 0020) is kept.
    perform 1 from public.app_config where key = 'shared_lexicon' for update;
    v_version := (private.shared_lexicon_row() ->> 'version')::int + 1;
    insert into public.app_config (key, value, updated_at)
    values ('shared_lexicon', private.shared_lexicon_row() || jsonb_build_object('version', v_version,
        'accept', to_jsonb(coalesce(p_accept, '{}')), 'time', to_jsonb(coalesce(p_time, '{}')),
        'currency', to_jsonb(coalesce(p_currency, '{}')), 'noise', to_jsonb(coalesce(p_noise, '{}'))), now())
    on conflict (key) do update set value = excluded.value, updated_at = now();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'set_shared_lexicon', v_version::text, private.shared_lexicon_row());
    return private.shared_lexicon_row();
end $$;
revoke all on function public.admin_set_shared_lexicon(text[], text[], text[], text[]) from public, anon;
grant execute on function public.admin_set_shared_lexicon(text[], text[], text[], text[]) to authenticated;

-- 3.6: a single row could carry a million of any stage but the six bounded ones (crashes, missed reads…).
create or replace function private.telemetry_bounds() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_at timestamptz := coalesce(new.received_at, now());
begin
    if new.occurred_at is null or new.occurred_at < v_at - interval '7 days' or new.occurred_at > v_at + interval '5 minutes' then
        new.occurred_at := least(greatest(coalesce(new.occurred_at, v_at), v_at - interval '7 days'), v_at + interval '5 minutes');
    end if;
    if new.stage in ('CLICK_RESULT', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT', 'ACCEPT_DISPATCHED') then
        new.event_count := least(new.event_count, 100);
    elsif new.stage = 'REJECTED' or (new.stage = 'OFFER_DETECTED' and new.reason_code = 'new_offer') then
        new.event_count := least(new.event_count, 1000);
    else
        -- Any other stage: a phone sends its counts every minute (TelemetryUploadPolicy.FLUSH_INTERVAL_MS), so 10 000 in
        -- one row is 166 a second for a whole minute; a row of a million only bends the statistics.
        new.event_count := least(new.event_count, 10000);
    end if;
    return new;
end $$;
revoke all on function private.telemetry_bounds() from public, anon, authenticated;

-- 3.7: two accounts made the same hour placed a shared address.
create or replace function public.geocode_contribute(p_text text, p_lat double precision, p_lng double precision,
                                                     p_near_lat double precision, p_near_lng double precision) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_key text := private.geocode_fold(p_text);
    v_lat double precision;
    v_lng double precision;
    v_cell text;
    v_agree double precision := private.geocode_share_setting('geocode_share_agree_m', 250);
    v_other record;
    v_mid_lat double precision;
    v_mid_lng double precision;
    v_existing public.geocode_cache;
    v_new_votes int;
    v_old_votes int;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'not_eligible'); end if;
    -- An account two days old at least (as the self-repair counts drivers, autoheal_eligible): two accounts opened to
    -- poison an address wait out two days, and each is still one person (referral_same_person below).
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')
                   and d.created_at < now() - interval '2 days') then
        return jsonb_build_object('ok', false, 'error', 'not_eligible');
    end if;
    if private.geocode_share_setting('geocode_share', 1) = 0 then return jsonb_build_object('ok', false, 'error', 'disabled'); end if;
    if p_text is null or char_length(btrim(p_text)) not between 1 and 300 or char_length(coalesce(v_key, '')) not between 1 and 200
       or p_lat is null or p_lng is null or p_near_lat is null or p_near_lng is null
       or p_lat not between -90 and 90 or p_lng not between -180 and 180
       or p_near_lat not between -90 and 90 or p_near_lng not between -180 and 180
       or abs(p_lat - p_near_lat) > 1 or abs(p_lng - p_near_lng) > 1 then
        return jsonb_build_object('ok', false, 'error', 'invalid');
    end if;
    if (select count(*) from private.geocode_contributions c where c.driver_id = v_uid and c.created_at >= current_date)
       >= private.geocode_share_setting('geocode_share_daily_cap', 300) then
        return jsonb_build_object('ok', false, 'error', 'cap');
    end if;
    v_lat := round(p_near_lat * 2) / 2.0;
    v_lng := round(p_near_lng * 2) / 2.0;
    v_cell := v_key || '@' || v_lat || ',' || v_lng;
    insert into private.geocode_contributions (key, driver_id, lat, lng)
    values (v_cell, v_uid, p_lat, p_lng)
    on conflict (key, driver_id) do update set lat = excluded.lat, lng = excluded.lng, created_at = now();
    -- Another person's phone that placed the same address within the agreement distance.
    select c.lat, c.lng into v_other from private.geocode_contributions c
    where c.key = v_cell and c.driver_id <> v_uid
      and private.referral_same_person(v_uid, c.driver_id) is null
      and sqrt(power((c.lat - p_lat) * 110540.0, 2) + power((c.lng - p_lng) * 111320.0 * cos(radians(p_lat)), 2)) <= v_agree
    order by c.created_at desc limit 1;
    if not found then return jsonb_build_object('ok', true, 'shared', false); end if;
    v_mid_lat := (p_lat + v_other.lat) / 2;
    v_mid_lng := (p_lng + v_other.lng) / 2;
    select * into v_existing from public.geocode_cache where key = v_cell for update;
    if not found then
        insert into public.geocode_cache (key, points, source)
        values (v_cell, jsonb_build_array(jsonb_build_object('lat', v_mid_lat, 'lng', v_mid_lng)), 'phones')
        on conflict (key) do nothing;
        return jsonb_build_object('ok', true, 'shared', true);
    end if;
    if v_existing.source <> 'phones' or jsonb_array_length(v_existing.points) <> 1 then
        return jsonb_build_object('ok', true, 'shared', false);
    end if;
    -- The votes near each place; the place more people agree on is the shared one.
    -- People, not accounts: a vote counts only if no earlier voter of the same group is the same person.
    with near as (
        select c.driver_id, c.created_at from private.geocode_contributions c where c.key = v_cell
          and sqrt(power((c.lat - v_mid_lat) * 110540.0, 2) + power((c.lng - v_mid_lng) * 111320.0 * cos(radians(v_mid_lat)), 2)) <= v_agree)
    select count(*) into v_new_votes from near n
    where not exists (select 1 from near m where (m.created_at, m.driver_id) < (n.created_at, n.driver_id)
                      and private.referral_same_person(m.driver_id, n.driver_id) is not null);
    with near as (
        select c.driver_id, c.created_at from private.geocode_contributions c where c.key = v_cell
          and sqrt(power((c.lat - (v_existing.points -> 0 ->> 'lat')::double precision) * 110540.0, 2)
                 + power((c.lng - (v_existing.points -> 0 ->> 'lng')::double precision) * 111320.0
                         * cos(radians((v_existing.points -> 0 ->> 'lat')::double precision)), 2)) <= v_agree)
    select count(*) into v_old_votes from near n
    where not exists (select 1 from near m where (m.created_at, m.driver_id) < (n.created_at, n.driver_id)
                      and private.referral_same_person(m.driver_id, n.driver_id) is not null);
    if v_new_votes > v_old_votes then
        update public.geocode_cache set points = jsonb_build_array(jsonb_build_object('lat', v_mid_lat, 'lng', v_mid_lng)),
                                        created_at = now()
        where key = v_cell;
    end if;
    return jsonb_build_object('ok', true, 'shared', true);
end $$;
revoke all on function public.geocode_contribute(text, double precision, double precision, double precision, double precision) from public, anon;
grant execute on function public.geocode_contribute(text, double precision, double precision, double precision, double precision) to authenticated;

-- 3.9: opening the location settings and an administrator's own address hits wrote audit rows.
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
    -- A write that changes nothing but its counters (a settings read, an address hit) is not a change (audit 16 3.9).
    if tg_op = 'UPDATE' and (to_jsonb(new) - 'hits' - 'last_hit_at' - 'updated_at') = (to_jsonb(old) - 'hits' - 'last_hit_at' - 'updated_at') then
        return new;
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), lower(tg_table_name) || '_' || lower(tg_op),
            coalesce(v_row ->> 'id', v_row ->> 'driver_id', v_row ->> 'key', v_row ->> 'text_key'),
            v_row - 'body' - 'value' - 'google_api_key' - 'places_api_key' - 'nodes');
    return coalesce(new, old);
end $$;
revoke all on function private.audit_admin_change() from public, anon, authenticated;

create or replace function public.admin_geocode_settings(p_enabled boolean default null, p_google_api_key text default null,
                                                        p_monthly_cap integer default null, p_driver_daily_cap integer default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_settings private.geocode_settings;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_monthly_cap is not null and p_monthly_cap < 0 or p_driver_daily_cap is not null and p_driver_daily_cap < 0 then
        raise exception 'invalid_cap' using errcode = '22023';
    end if;
    -- A read (every argument empty) reads: no write, no lock (8.8).
    if p_enabled is null and p_google_api_key is null and p_monthly_cap is null and p_driver_daily_cap is null then
        select * into v_settings from private.geocode_settings where id;
    else
    update private.geocode_settings set
        enabled = coalesce(p_enabled, enabled),
        google_api_key = case when p_google_api_key is null then google_api_key
                              when btrim(p_google_api_key) = '' then null else btrim(p_google_api_key) end,
        monthly_cap = coalesce(p_monthly_cap, monthly_cap),
        driver_daily_cap = coalesce(p_driver_daily_cap, driver_daily_cap)
    where id
    returning * into v_settings;
    end if;
    return jsonb_build_object(
        'enabled', v_settings.enabled,
        'has_key', coalesce(v_settings.google_api_key, '') <> '',
        'monthly_cap', v_settings.monthly_cap,
        'driver_daily_cap', v_settings.driver_daily_cap,
        'month_calls', (select coalesce(sum(calls), 0) from private.geocode_usage where day >= date_trunc('month', current_date)::date),
        'cached_addresses', (select count(*) from public.geocode_cache));
end;
$$;
revoke all on function public.admin_geocode_settings(boolean, text, integer, integer) from public, anon;
grant execute on function public.admin_geocode_settings(boolean, text, integer, integer) to authenticated;

create or replace function public.admin_places_settings(p_enabled boolean default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_on boolean;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_enabled is null then
        select places_enabled into v_on from private.geocode_settings where id;
    else
        update private.geocode_settings set places_enabled = p_enabled where id returning places_enabled into v_on;
    end if;
    if p_enabled is not null then
        insert into public.audit_log (actor, action, target, detail)
        values (auth.uid(), 'set_places_enabled', 'geocode_settings', jsonb_build_object('places_enabled', v_on));
    end if;
    return jsonb_build_object('places_enabled', coalesce(v_on, false),
        'cells', (select count(*) from private.places_cells));
end;
$$;
revoke all on function public.admin_places_settings(boolean) from public, anon;
grant execute on function public.admin_places_settings(boolean) to authenticated;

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
    v_cell text;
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

    if p_lat is not null and p_lng is not null and p_lat between -90 and 90 and p_lng between -180 and 180 then
        v_lat := round(p_lat * 2) / 2.0;
        v_lng := round(p_lng * 2) / 2.0;
        v_cell := v_key || '@' || v_lat || ',' || v_lng;
    end if;
    update public.geocode_cache set hits = hits + 1, last_hit_at = now() where key = coalesce(v_cell, v_key) returning points into v_points;
    if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    if v_cell is not null then
        update public.geocode_cache set hits = hits + 1, last_hit_at = now()
        where key = v_key and exists (select 1 from jsonb_array_elements(points) pt
                                      where abs((pt ->> 'lat')::double precision - p_lat) <= 1 and abs((pt ->> 'lng')::double precision - p_lng) <= 1)
        returning points into v_points;
        if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    else
        update public.geocode_cache set hits = hits + 1, last_hit_at = now()
        where key = (select c.key from public.geocode_cache c where c.key like replace(replace(replace(v_key, '\', '\\'), '%', '\%'), '_', '\_') || '@%'
                     order by c.hits desc limit 1)
        returning points into v_points;
        if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    end if;

    if v_settings.id is null or not v_settings.enabled or coalesce(v_settings.google_api_key, '') = '' then
        return jsonb_build_object('status', 'unavailable', 'reason', 'disabled');
    end if;
    select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    if v_month >= v_settings.monthly_cap - 100 then
        -- Another call holds the count (and its Google call): this one answers «busy» at once instead of holding a
        -- connection while it waits (audit 16 3.11); the phone goes on with its free lookups.
        if not pg_try_advisory_xact_lock(hashtext('geocode_cap')) then
            return jsonb_build_object('status', 'unavailable', 'reason', 'busy');
        end if;
        select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    end if;
    if v_month >= v_settings.monthly_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'monthly_cap');
    end if;
    update private.geocode_usage set calls = calls + 1 where driver_id = v_uid and day = current_date;

    if v_cell is not null then v_bounds := format('%s,%s|%s,%s', v_lat - 1, v_lng - 1, v_lat + 1, v_lng + 1); end if;
    v_result := private.geocode_fetch(v_key, v_bounds, v_settings.google_api_key, private.driver_country(v_uid));
    if v_result is null then return jsonb_build_object('status', 'unavailable', 'reason', 'fetch_failed'); end if;

    insert into public.geocode_cache (key, points, source) values (coalesce(v_cell, v_key), v_result -> 'points', 'google')
    on conflict (key) do nothing;
    return jsonb_build_object('status', 'resolved', 'points', v_result -> 'points');
end;
$$;
revoke all on function public.geocode_resolve(text, text, double precision, double precision) from public, anon;
grant execute on function public.geocode_resolve(text, text, double precision, double precision) to authenticated;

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
    -- Near the cap the count is taken again under geocode_resolve's lock, so two calls at once cannot both pass it.
    if v_month >= v_settings.monthly_cap - 100 then
        -- Another call holds the count (and its Google call): this one answers «busy» at once instead of holding a
        -- connection while it waits (audit 16 3.11); the phone goes on with its free lookups.
        if not pg_try_advisory_xact_lock(hashtext('geocode_cap')) then
            return jsonb_build_object('status', 'unavailable', 'reason', 'busy');
        end if;
        select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    end if;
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
revoke all on function public.zone_places(double precision, double precision, integer) from public, anon;
grant execute on function public.zone_places(double precision, double precision, integer) to authenticated;

-- 5.2: a Jordanian driver's address was looked up with Saudi Arabia's region bias.
create or replace function private.geocode_fetch(p_text text, p_bounds text, p_key text, p_country text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_slot boolean := false; v_status integer; v_body text; v_json jsonb; v_points jsonb;
begin
    for i in 1..3 loop
        if pg_try_advisory_xact_lock(hashtext('google_fetch'), i) then v_slot := true; exit; end if;
    end loop;
    if not v_slot then return null; end if;
    if not exists (select 1 from pg_extension where extname = 'http') then return null; end if;
    begin
        execute 'select extensions.http_set_curlopt(''CURLOPT_TIMEOUT_MS'', ''4000'')';
        execute format('select status, content from extensions.http_get(%L)',
            'https://maps.googleapis.com/maps/api/geocode/json?language=ar&region=' || case when upper(coalesce(p_country, '')) = 'JO' then 'jo' else 'sa' end || '&address='
                || private.url_encode(p_text)
                || coalesce('&bounds=' || private.url_encode(p_bounds), '') || '&key=' || private.url_encode(p_key))
            into v_status, v_body;
    exception when others then
        return null;
    end;
    if v_status is distinct from 200 then return null; end if;
    begin
        v_json := v_body::jsonb;
    exception when others then
        return null;
    end;
    if v_json ->> 'status' = 'ZERO_RESULTS' then return jsonb_build_object('points', '[]'::jsonb); end if;
    if v_json ->> 'status' is distinct from 'OK' then return null; end if;
    select coalesce(jsonb_agg(jsonb_build_object(
               'lat', (r -> 'geometry' -> 'location' ->> 'lat')::double precision,
               'lng', (r -> 'geometry' -> 'location' ->> 'lng')::double precision)), '[]'::jsonb)
      into v_points
      from (select r from jsonb_array_elements(v_json -> 'results') r limit 5) s;
    return jsonb_build_object('points', v_points);
end;
$$;
revoke all on function private.geocode_fetch(text, text, text, text) from public, anon, authenticated;
drop function if exists private.geocode_fetch(text, text, text);

-- 4.2: the lists and jobs read these by column and scanned the tables.
create index if not exists driver_notification_reads_notification on public.driver_notification_reads (notification_id);
create index if not exists driver_notifications_created on public.driver_notifications (created_at desc);
create index if not exists audit_log_action_id on public.audit_log (action, id desc);
create index if not exists offer_telemetry_stage_received on public.offer_telemetry_events (stage, received_at desc);
create index if not exists geocode_usage_day on private.geocode_usage (day);
create index if not exists geocode_cache_key_prefix on public.geocode_cache (key text_pattern_ops);
create index if not exists geocode_cache_last_hit on public.geocode_cache (last_hit_at);
create index if not exists geocode_contributions_key_prefix on private.geocode_contributions (key text_pattern_ops);
create index if not exists geocode_contributions_created on private.geocode_contributions (created_at);
create index if not exists push_queue_sent on public.push_queue (sent_at);
create index if not exists push_queue_created on public.push_queue (created_at);
create index if not exists screen_samples_provider_version on public.screen_samples (provider, target_app_version, received_at desc);

-- 4.5: the self-repair's notices were cut to 120 and 1000 characters while a notification holds 80 and 500: a long
-- one failed its insert, and the job with it. The administration's system notices go to full administrators.
create or replace function private.autoheal_notify(p_title text, p_body text, p_kind text default 'info') returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, left(p_title, 80), left(p_body, 500), p_kind, null
    from public.admins a where a.role = 'full' and exists (select 1 from public.drivers d where d.id = a.user_id)
$$;
revoke all on function private.autoheal_notify(text, text, text) from public, anon, authenticated;
create or replace function private.engine_policy_tell(p_title text, p_body text, p_kind text) returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, left(p_title, 80), left(p_body, 500), p_kind, null
    from public.admins a where a.role = 'full' and exists (select 1 from public.drivers d where d.id = a.user_id)
$$;
revoke all on function private.engine_policy_tell(text, text, text) from public, anon, authenticated;
create or replace function private.tell_admins(p_roles text[], p_title text, p_body text, p_kind text) returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, left(p_title, 80), left(p_body, 500), p_kind, null from public.admins a
    where a.role = any (p_roles) and exists (select 1 from public.drivers d where d.id = a.user_id)
$$;
revoke all on function private.tell_admins(text[], text, text, text) from public, anon, authenticated;

create or replace function private.cron_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_told integer := 0;
begin
    if not exists (select 1 from pg_extension where extname = 'pg_cron') then return 'no_cron'; end if;
    -- One pass: each job's newest run stays, older ones go after 14 days, a run that never ended too (audit 16 4.5).
    delete from cron.job_run_details d
    where coalesce(d.end_time, d.start_time) < now() - interval '14 days'
      and d.runid not in (select distinct on (l.jobid) l.runid from cron.job_run_details l order by l.jobid, l.start_time desc nulls last);
    for r in
        select s.* from private.cron_stopped_jobs() s
        where not exists (select 1 from public.driver_notifications n
                          where n.title = 'مهمة مجدولة متوقفة: ' || s.jobname and n.created_at > now() - interval '1 day')
    loop
        perform private.engine_policy_tell('مهمة مجدولة متوقفة: ' || r.jobname,
            format('آخر تشغيل: %s · %s. %s',
                   coalesce(r.end_time::timestamp(0)::text, case when r.start_time is null then 'لم تعمل'
                                                                 else 'بدأ ' || r.start_time::timestamp(0)::text || ' ولم ينتهِ' end),
                   coalesce(r.status, '—'), r.msg), 'warning');
        v_told := v_told + 1;
    end loop;
    return 'told:' || v_told;
end $$;
revoke all on function private.cron_watch() from public, anon, authenticated;

create or replace function private.cron_stopped_jobs()
returns table (jobname text, status text, start_time timestamptz, end_time timestamptz, msg text)
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    return query
        select j.jobname::text, l.status::text, l.start_time, l.end_time, left(coalesce(l.return_message, ''), 160)::text
        from cron.job j
        left join lateral (select d.status, d.start_time, d.end_time, d.return_message from cron.job_run_details d
                           where d.jobid = j.jobid
                             and not (d.end_time is null and d.start_time > now() - interval '1 hour')
                           order by d.start_time desc limit 1) l on true
        where j.active
          and j.jobname <> 'cron_watch'
          and (l.status = 'failed'
               or (l.start_time is not null and l.end_time is null)
               or (l.start_time is null and (j.schedule like '*/%' or j.schedule like '* %'))
               -- A daily or hourly job that never ran while the scheduler has run two days (audit 16 4.5).
               or (l.start_time is null and (select min(x.start_time) from cron.job_run_details x) < now() - interval '2 days')
               or l.end_time < now() - case when j.schedule like '*/%' or j.schedule like '* %' then interval '1 hour'
                                            when j.schedule ~ '^[0-9,]+ \* ' then interval '3 hours' else interval '2 days' end);
end $$;
revoke all on function private.cron_stopped_jobs() from public, anon, authenticated;

-- 4.6: forgetting an address of punctuation alone forgot every shared one; forgetting only its votes said «none».
create or replace function public.admin_geocode_forget(p_text text) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_key text := private.geocode_fold(p_text); v_like text; v_found boolean;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    -- An address that folds to nothing (punctuation only) matches nothing (it matched «@…», every cell).
    if coalesce(v_key, '') = '' then return false; end if;
    v_like := replace(replace(replace(v_key, '\', '\\'), '%', '\%'), '_', '\_') || '@%';
    delete from public.geocode_cache where key = v_key or key like v_like;
    v_found := found;
    delete from private.geocode_contributions where key like v_like;
    return v_found or found;
end;
$$;
revoke all on function public.admin_geocode_forget(text) from public, anon;
grant execute on function public.admin_geocode_forget(text) to authenticated;

create or replace function private.like_literal(p_text text) returns text
language sql immutable set search_path = pg_catalog as $$
    select replace(replace(replace(coalesce(p_text, ''), '\', '\\'), '%', '\%'), '_', '\_')
$$;
revoke all on function private.like_literal(text) from public, anon, authenticated;

-- 4.6 and 4.11: a repair id's «_» matched any letter in the counts; a policy without profiles made a null body.
create or replace function private.autoheal_job() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    c public.engine_policies;
    v_provider text; v_version text; v_id text; v_agree bigint; v_differ bigint; v_recover bigint; v_taps bigint; v_conf bigint;
    v_agree_drivers bigint; v_recover_drivers bigint; v_conf_drivers bigint;
    v_body jsonb; v_new integer; r record;
begin
    -- One run at a time (audit 16 §7.2): a slow run and the next one never overlap, nor wait holding a connection.
    if not pg_try_advisory_xact_lock(hashtext('autoheal_job_run')) then return 'busy'; end if;
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    select * into s from private.autoheal_settings where id = 1;
    if not coalesce(s.enabled, false) then return 'off'; end if;

    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if found then
        if c.note not like 'autoheal%' then return 'admin_candidate'; end if;
        v_provider := split_part(split_part(c.note, ' ', 1), ':', 2);
        v_version := split_part(split_part(c.note, ' ', 1), ':', 3);
        v_id := private.autoheal_id(v_provider, v_version);
        if c.note like 'autoheal:%' then
            -- Agreement and recovery are one count, each device's share capped once over both, and the drivers are the
            -- devices that sent either (a device could otherwise fill both caps, and two devices pass as two each).
            select coalesce(sum(least(n, s.per_driver_cap)), 0), count(*), coalesce(sum(least(coalesce(rec, 0), s.per_driver_cap)), 0)
              into v_agree, v_agree_drivers, v_recover
            from (select private.autoheal_source(ingested_by) src, sum(event_count) n,
                         sum(event_count) filter (where reason_code = 'pf:recover:' || v_id) rec
                  from public.offer_telemetry_events
                  where received_at >= c.rollout_at and stage = 'ACCEPT_LEARNED' and config_version = 'ep' || c.version
                    and reason_code in ('pf:agree:' || v_id, 'pf:recover:' || v_id) and private.autoheal_eligible(ingested_by)
                  group by 1) per;
            select total into v_differ from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'ACCEPT_LEARNED', 'pf:differ:' || private.like_literal(v_id));
            -- An offer read on a trip or non-offer screen by two devices stops the promotion whatever else agrees: the
            -- profile would tap a screen that is no offer.
            if v_agree_drivers >= s.min_drivers and v_agree + v_differ >= s.shadow_min_reads
               and v_agree * 100 >= s.shadow_agree_pct * (v_agree + v_differ)
               and not exists (select 1 from (select private.autoheal_source(ingested_by) src from public.offer_telemetry_events
                                              where received_at >= c.rollout_at and stage = 'ACCEPT_LEARNED' and config_version = 'ep' || c.version
                                                and reason_code = 'pf:differ:' || v_id and detail = 'f=fp' and private.autoheal_eligible(ingested_by)
                                              group by 1) fp having count(*) >= s.min_drivers) then
                v_body := jsonb_set(c.body, '{profiles}', coalesce((select jsonb_agg(case when x ->> 'id' = v_id then x || '{"mode":"live"}'::jsonb else x end)
                                                          from jsonb_array_elements(coalesce(c.body -> 'profiles', '[]'::jsonb)) x), '[]'::jsonb));
                update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'autoheal:to_live' where version = c.version;
                insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
                values (v_body, left('autoheal-live:' || v_provider || ':' || v_version, 300), 'rollout', 100, now(), c.min_app_code)
                returning version into v_new;
                insert into private.autoheal_log (provider, version, stage, policy, detail)
                values (v_provider, v_version, 'live', v_new, format('agree %s (recovered %s) of %s', v_agree, v_recover, v_agree + v_differ));
                perform private.engine_policy_announce();
                perform private.autoheal_notify('المحرك فعّل ملف الشاشة الجديد',
                    format('قرأ ملف %s العروض في %s من %s قراءة (منها %s لم يقرأها القارئ المدمج)، فصار يقبل به على الجوالات. الحارس يتراجع وحده إن ساء الأداء.',
                           v_id, v_agree, v_agree + v_differ, v_recover));
                return 'to_live';
            end if;
            if c.rollout_at < now() - interval '24 hours' then
                perform private.engine_policy_end(c.version, 'autoheal:shadow_disagrees', null);
                insert into private.autoheal_log (provider, version, stage, policy, detail)
                values (v_provider, v_version, 'dropped', c.version, format('agree %s (recovered %s) of %s in 24h', v_agree, v_recover, v_agree + v_differ));
                perform private.autoheal_notify('المحرك ألغى ملف شاشة لم يثبت',
                    format('ملف %s لم يقرأ العروض بما يكفي خلال 24 ساعة، فأُلغي. أرسل للمطوّر إن استمرت المشكلة.', v_id), 'warning');
                return 'dropped';
            end if;
            return 'shadow_waiting';
        end if;
        select total into v_taps from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'CLICK_RESULT', '%', v_provider, v_version, 'not\_dispatched%');
        select total, drivers into v_conf, v_conf_drivers from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'CONFIRMATION_CONFIRMED', '%', v_provider, v_version);
        if v_conf_drivers >= s.min_drivers and v_taps >= s.live_min_taps and v_conf * 100 >= s.live_confirm_pct * v_taps then
            update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || c.version where status = 'active';
            update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100 where version = c.version;
            insert into private.autoheal_log (provider, version, stage, policy, detail) values (v_provider, v_version, 'approved', c.version, format('confirmed %s of %s', v_conf, v_taps));
            insert into public.audit_log (actor, action, target, detail) values (null, 'engine_policy_promote', c.version::text, '{"by":"autoheal"}'::jsonb);
            perform private.engine_policy_announce();
            perform private.autoheal_notify('المحرك اعتمد إصلاح نسخة تطبيق الرحلات',
                format('تأكد %s من %s نقرة على %s %s بالملف الجديد، فاعتُمد لكل الجوالات.', v_conf, v_taps, v_provider, v_version));
            return 'approved';
        end if;
        if c.rollout_at < now() - interval '48 hours' then
            perform private.engine_policy_end(c.version, 'autoheal:live_unproven', null);
            insert into private.autoheal_log (provider, version, stage, policy, detail) values (v_provider, v_version, 'dropped', c.version, format('confirmed %s of %s in 48h', v_conf, v_taps));
            return 'dropped';
        end if;
        return 'live_waiting';
    end if;

    for r in
        select provider, version, round(sum(taps * w)) taps, round(sum(confirmed * w)) confirmed,
               round(sum(misses * w2)) misses, round(sum(offers * w2)) offers, count(*) drivers
        from (select provider, version, taps, confirmed, misses, offers,
                     private.autoheal_weight(s.per_driver_cap, taps, confirmed) w,
                     private.autoheal_weight(s.per_driver_cap, misses, offers) w2
              from (select provider, version, src, taps, confirmed, private.misses_per_offer(misses, frames, offers) misses, offers
                    from (select provider, target_app_version version, private.autoheal_source(ingested_by) src,
                                 coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                                 coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                                 coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0) misses,
                                 coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0) frames,
                                 coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers
                          from public.offer_telemetry_events
                          where received_at > now() - interval '6 hours' and provider in ('jeeny', 'bolt', 'petra')
                            and target_app_version ~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' and private.autoheal_eligible(ingested_by)
                            and coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
                          group by 1, 2, 3) raw) per_source) weighted
        group by 1, 2
        -- The most harm first: the failed reads and the taps that did not confirm (a version that reads nothing has no
        -- taps at all, and came last).
        order by sum(misses * w2) + greatest(sum(taps * w) - sum(confirmed * w), 0) desc
    loop
        if r.drivers < s.min_drivers then continue; end if;
        if not ((r.taps >= s.min_taps and r.confirmed * 100 < s.max_confirm_pct * r.taps)
                or (r.misses >= s.min_misses and r.offers * 4 < r.misses)) then continue; end if;
        if exists (select 1 from private.autoheal_log l where l.provider = r.provider and l.version = r.version
                   and l.stage <> 'notif_waiting'
                   and ((l.stage in ('waiting', 'shadow', 'live', 'approved', 'dropped', 'invalid') and l.at > now() - interval '24 hours')
                        or l.at > now() - interval '3 hours')) then continue; end if;
        if s.writer = 'edge' then
            insert into private.autoheal_log (provider, version, stage, detail)
            values (r.provider, r.version, 'requested', format('taps %s confirmed %s misses %s offers %s', r.taps, r.confirmed, r.misses, r.offers));
            perform private.autoheal_kick(r.provider, r.version);
            return 'requested:' || r.provider || ':' || r.version;
        end if;
        insert into private.autoheal_log (provider, version, stage, detail)
        values (r.provider, r.version, 'waiting', format('taps %s confirmed %s misses %s offers %s', r.taps, r.confirmed, r.misses, r.offers));
        perform private.autoheal_notify('نسخة تطبيق رحلات تحتاج إصلاحًا',
            format('%s %s: %s نقرة تأكد منها %s، و%s قراءة فاشلة. افتح «الإحصائيات» ← «إصلاح المحرك الذاتي» وانسخ الطلب إلى Claude Code.',
                   r.provider, r.version, r.taps, r.confirmed, r.misses), 'warning');
        return 'waiting:' || r.provider || ':' || r.version;
    end loop;
    return 'healthy';
end $$;
revoke all on function private.autoheal_job() from public, anon, authenticated;

create or replace function private.autoheal_notification_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    r record;
    v_kind text;
begin
    -- One run at a time (audit 16 4.11): a slow run and the next half hour's no longer overlap.
    if not pg_try_advisory_xact_lock(hashtext('autoheal_notification_watch')) then return 'busy'; end if;
    select * into s from private.autoheal_settings where id = 1;
    if not coalesce(s.enabled, false) then return 'off'; end if;
    for r in
        select version, round(sum(offers * w)) offers, round(sum(misses * w)) misses,
               round(sum(sent * w2)) sent, round(sum(confirmed * w2)) confirmed, count(*) drivers
        from (select version, offers, misses, sent, confirmed,
                     private.autoheal_weight(s.per_driver_cap, offers, misses) w,
                     private.autoheal_weight(s.per_driver_cap, sent, confirmed) w2
              from (select target_app_version version, private.autoheal_source(ingested_by) src,
                           coalesce(sum(event_count) filter (where stage = 'ACCEPT_LEARNED' and reason_code = 'notif_offer'), 0) offers,
                           coalesce(sum(event_count) filter (where stage = 'ACCEPT_LEARNED' and reason_code like 'notif\_miss:%'), 0) misses,
                           coalesce(sum(event_count) filter (where stage = 'ACCEPT_DISPATCHED' and reason_code in ('notif_accept', 'notif_accept_failed')), 0) sent,
                           coalesce(sum(event_count) filter (where stage = 'ACCEPT_LEARNED' and reason_code = 'notif_confirmed'), 0) confirmed
                    from public.offer_telemetry_events
                    where received_at > now() - interval '6 hours' and provider = 'jeeny'
                      and target_app_version ~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' and private.autoheal_eligible(ingested_by)
                      and coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
                    group by 1, 2) per_source) weighted
        group by 1
        order by sum(misses * w) + greatest(sum(sent * w2) - sum(confirmed * w2), 0) desc
    loop
        if r.drivers < s.min_drivers then continue; end if;
        v_kind := case
            when r.misses >= s.min_misses and r.offers * 4 < r.misses then 'read'
            when r.sent >= s.min_taps and r.confirmed * 100 < s.max_confirm_pct * r.sent then 'accept'
        end;
        if v_kind is null then continue; end if;
        if exists (select 1 from private.autoheal_log l where l.provider = 'jeeny' and l.version = r.version
                   and l.stage = 'notif_waiting' and l.at > now() - interval '24 hours') then continue; end if;
        insert into private.autoheal_log (provider, version, stage, detail)
        values ('jeeny', r.version, 'notif_waiting',
                format('notif_%s offers %s misses %s sent %s confirmed %s', v_kind, r.offers, r.misses, r.sent, r.confirmed));
        if v_kind = 'read' then
            perform private.autoheal_notify('إشعارات عروض جيني لا تُقرأ',
                format('جيني %s: %s إشعار عرض لم يُقرأ مقابل %s قُرئ. التعلم يقترح كلماته من عيّناتها؛ افتح «الإحصائيات» ← «إصلاح المحرك الذاتي» وانسخ الطلب إلى Claude Code.',
                       r.version, r.misses, r.offers), 'warning');
        else
            perform private.autoheal_notify('القبول من إشعار جيني لا يتأكد',
                format('جيني %s: %s قبول من الإشعار تأكد منها %s فقط. انسخ الطلب إلى Claude Code، أو أطفئ «القبول من إشعار العرض» في «المحرك عن بعد».',
                       r.version, r.sent, r.confirmed), 'warning');
        end if;
        return 'notif_waiting:' || r.version;
    end loop;
    return 'healthy';
end $$;
revoke all on function private.autoheal_notification_watch() from public, anon, authenticated;

create or replace function public.admin_version_report(p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    -- At most 60 days back (audit 16 4.7: 1970 scanned the whole table).
    p_since := greatest(coalesce(p_since, now() - interval '7 days'), now() - interval '60 days');
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'since', p_since,
        'versions', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last, v.last_seen desc) from (
            select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                   count(distinct correlation_id) devices, count(distinct ingested_by) drivers,
                   min(received_at) first_seen, max(received_at) last_seen,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED'), 0) offer_frames,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                   coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0) accepted,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0) unconfirmed,
                   coalesce(sum(event_count) filter (where (stage = 'REJECTED' and coalesce(reason_code, '') not like 'notif\_%')), 0) rejected_by_conditions,
                   private.misses_per_offer(coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                       and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0),
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0), coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)) read_misses,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                       and reason_code in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0) other_screens,
                   coalesce(sum(event_count) filter (where stage = 'APP_CRASH'), 0) crashes,
                   coalesce(sum(event_count) filter (where stage = 'PROCESS_EXIT' and reason_code not in ('user_requested', 'user_stopped', 'crash', 'anr', 'exit_self', 'package_updated', 'package_state', 'init_failure')), 0) system_kills,
                   percentile_disc(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p50_ms
            from public.offer_telemetry_events where received_at >= p_since
            group by app_version) v), '[]'::jsonb),
        'exit_reasons', coalesce((select jsonb_agg(e order by e.count desc) from (
            select app_version, reason_code, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage = 'PROCESS_EXIT' group by 1, 2) e), '[]'::jsonb),
        'manufacturers', coalesce((select jsonb_agg(m order by m.devices desc) from (
            select dev.manufacturer, count(*) devices, count(*) filter (where dev.at_risk) at_risk,
                   coalesce(sum(k.kills), 0) system_kills
            from (select correlation_id, max(substring(detail from 'mf=([a-z0-9]+)')) manufacturer,
                         bool_or(detail like '%hib=1%' or detail ~ 'bkt=[rx]') at_risk
                  from public.offer_telemetry_events
                  where received_at >= p_since and stage = 'DEVICE_INFO' and detail is not null
                  group by correlation_id) dev
            left join (select correlation_id, sum(event_count) kills from public.offer_telemetry_events
                       where received_at >= p_since and stage = 'PROCESS_EXIT'
                         and reason_code not in ('user_requested', 'user_stopped', 'crash', 'anr', 'exit_self', 'package_updated', 'package_state', 'init_failure')
                       group by correlation_id) k on k.correlation_id = dev.correlation_id
            group by dev.manufacturer) m), '[]'::jsonb));
end $$;
revoke all on function public.admin_version_report(timestamptz) from public, anon;
grant execute on function public.admin_version_report(timestamptz) to authenticated;

create or replace function public.admin_learning_report(p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    -- At most 60 days back (audit 16 4.7: 1970 scanned the whole table).
    p_since := greatest(coalesce(p_since, now() - interval '7 days'), now() - interval '60 days');
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'lexicon', private.shared_lexicon_row(),
        'accept_signatures', coalesce((select jsonb_agg(a order by a.count desc) from (
            select provider, target_app_version, detail, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage = 'ACCEPT_LEARNED' group by 1, 2, 3
            order by sum(event_count) desc limit 100) a), '[]'::jsonb),
        'misses', coalesce((select jsonb_agg(m order by m.count desc) from (
            select provider, target_app_version, stage, reason_code, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage in ('OFFER_NOT_PARSED', 'CONFIRMATION_TIMEOUT', 'ROOT_UNAVAILABLE', 'TREE_REJECTED')
              -- Not failures: the ride app's waiting screen, a trip, a cancel screen, another app in front (0079).
              and reason_code not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')
              -- Only builds that still run: a stopped build's misses are not the ride app's (0076, 0079).
              and coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
            group by 1, 2, 3, 4 order by sum(event_count) desc limit 100) m), '[]'::jsonb),
        'samples', jsonb_build_object(
            'new', (select count(*) from public.screen_samples where status = 'new'),
            'by_reason', coalesce((select jsonb_agg(r order by r.count desc) from (
                select provider, target_app_version, reason, count(*) count from public.screen_samples
                where received_at >= p_since group by 1, 2, 3) r), '[]'::jsonb)),
        -- What the hourly learning would propose (0087), three drivers or a manual accept, with its kind.
        'candidate_words', coalesce((select jsonb_agg(jsonb_build_object('word', c.word, 'category', c.category,
                'on_button', c.category = 'accept', 'count', c.samples, 'drivers', c.drivers) order by c.drivers desc, c.samples desc)
            from (select * from private.learning_candidates(p_since) x where x.drivers >= 3 or x.manual limit 40) c), '[]'::jsonb));
end $$;
revoke all on function public.admin_learning_report(timestamptz) from public, anon;
grant execute on function public.admin_learning_report(timestamptz) to authenticated;

create or replace function public.admin_offer_telemetry_overview(p_since timestamptz default now() - interval '24 hours') returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    -- At most 60 days back (audit 16 4.7: 1970 scanned the whole table).
    p_since := greatest(coalesce(p_since, now() - interval '7 days'), now() - interval '60 days');
    perform public.require_admin();
    return jsonb_build_object(
        'since', p_since,
        'response_ms', (select jsonb_build_object(
                'p50', percentile_cont(0.5) within group (order by latency_ms),
                'p90', percentile_cont(0.9) within group (order by latency_ms),
                'samples', count(*))
            from public.offer_telemetry_events
            where received_at >= p_since and stage = 'CLICK_RESULT' and latency_ms is not null and private.app_build_runs(app_version)),
        'by_version', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last) from (
                select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                       count(distinct correlation_id) devices,
                       percentile_cont(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p50,
                       percentile_cont(0.9) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p90,
                       count(*) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) samples
                from public.offer_telemetry_events
                where received_at >= p_since and app_version is not null
                group by app_version order by count(distinct correlation_id) desc limit 8) v), '[]'::jsonb),
        'funnel', coalesce((select jsonb_agg(jsonb_build_object('stage', stage, 'reason_code', reason_code, 'count', total, 'devices', devices) order by total desc)
            from (select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices
                  from public.offer_telemetry_events where received_at >= p_since
                  group by stage, reason_code order by sum(event_count) desc limit 100) f), '[]'::jsonb),
        'devices', coalesce((select jsonb_agg(d order by d.last_seen desc)
            from (select g.correlation_id, g.last_seen, g.app_version, g.target_app_version, g.events,
                         hb.detail last_heartbeat, private.live_state(hb.received_at, hb.detail) live_state
                  from (select correlation_id, max(received_at) last_seen, max(app_version) app_version,
                               max(target_app_version) target_app_version, sum(event_count) events
                        from public.offer_telemetry_events where received_at >= p_since
                        group by correlation_id order by max(received_at) desc limit 50) g
                  left join (select distinct on (correlation_id) correlation_id, received_at, detail
                             from public.offer_telemetry_events
                             where received_at >= p_since and stage = 'HEARTBEAT' and coalesce(detail, '') not like 'diag:%'
                             order by correlation_id, received_at desc) hb on hb.correlation_id = g.correlation_id) d), '[]'::jsonb),
        'states', (select jsonb_build_object(
                'devices', count(*),
                'monitoring', count(*) filter (where private.live_state(h.at, h.detail) = 'monitoring'),
                'online', count(*) filter (where private.live_state(h.at, h.detail) = 'online'),
                'offline', count(*) filter (where private.live_state(h.at, h.detail) in ('offline', 'never')),
                'a11y_off', count(*) filter (where h.detail ~ '(^|,)a11y=0(,|$)'))
            from (select distinct on (correlation_id) correlation_id, received_at at, detail
                  from public.offer_telemetry_events
                  where received_at >= p_since and stage = 'HEARTBEAT' and coalesce(detail, '') not like 'diag:%'
                  order by correlation_id, received_at desc) h),
        'pipeline', (select jsonb_build_object(
                'offers', coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0),
                'read_misses', private.misses_per_offer(coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0),
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0), coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)),
                'matched', coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0),
                'rejected', coalesce(sum(event_count) filter (where (stage = 'REJECTED' and coalesce(reason_code, '') not like 'notif\_%')), 0),
                'blocked', coalesce(sum(event_count) filter (where stage = 'GATE_BLOCKED'), 0),
                'taps', coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0),
                'confirmed', coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0),
                'unconfirmed', coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0),
                'drivers', count(distinct ingested_by) filter (where stage = 'OFFER_DETECTED'))
            from public.offer_telemetry_events
            where received_at >= p_since and private.app_build_runs(app_version)),
        'reasons', coalesce((select jsonb_agg(r order by r.stage, r.total desc) from (
                select stage, reason_code, total, devices from (
                    select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices,
                           row_number() over (partition by stage order by sum(event_count) desc) n
                    from public.offer_telemetry_events
                    where received_at >= p_since and private.app_build_runs(app_version)
                      and ((stage in ('REJECTED', 'GATE_BLOCKED') and coalesce(reason_code, '') not like 'notif\_%')
                           or private.telemetry_is_read_miss(stage, reason_code))
                    group by stage, reason_code) x
                where n <= 5) r), '[]'::jsonb)
    );
end $$;
revoke all on function public.admin_offer_telemetry_overview(timestamptz) from public, anon;
grant execute on function public.admin_offer_telemetry_overview(timestamptz) to authenticated;

create or replace function public.admin_offer_telemetry(p_correlation_id text, p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare result jsonb; v_driver uuid; v_seen timestamptz; v_build text;
begin
    -- At most 60 days back (audit 16 4.7: 1970 scanned the whole table).
    p_since := greatest(coalesce(p_since, now() - interval '7 days'), now() - interval '60 days');
    perform public.require_admin();
    if p_correlation_id is null or p_correlation_id !~ '^[a-f0-9]{16,64}$' then raise exception 'invalid_correlation_id' using errcode = '22023'; end if;
    -- The account this device reported for last, its build and when; a device seen in no period is still named.
    select ingested_by into v_driver from public.offer_telemetry_events
        where correlation_id = p_correlation_id and ingested_by is not null order by received_at desc limit 1;
    select max(received_at), (array_agg(app_version order by received_at desc))[1] into v_seen, v_build
        from public.offer_telemetry_events where correlation_id = p_correlation_id;
    select jsonb_build_object(
        'correlation_id', p_correlation_id,
        'driver', case when v_driver is not null then private.admin_driver_card(v_driver) end,
        'device_seen', v_seen,
        'device_build', v_build,
        'events', coalesce((select jsonb_agg(to_jsonb(e) - 'event_id' - 'correlation_id' - 'ingested_by' order by e.occurred_at desc)
            from (select * from public.offer_telemetry_events where correlation_id = p_correlation_id and occurred_at >= p_since
                  order by occurred_at desc limit 500) e), '[]'::jsonb),
        'funnel', coalesce((select jsonb_agg(jsonb_build_object('stage', stage, 'reason_code', reason_code, 'count', total, 'last_at', last_at, 'detail', detail) order by total desc)
            from (select stage, reason_code, sum(event_count) total, max(occurred_at) last_at,
                         (array_agg(detail order by occurred_at desc) filter (where detail is not null))[1] detail
                  from public.offer_telemetry_events where correlation_id = p_correlation_id and occurred_at >= p_since
                  group by stage, reason_code) f), '[]'::jsonb),
        'cohorts', coalesce((select jsonb_agg(jsonb_build_object('app_id', app_id, 'app_version', app_version, 'android_api', android_api, 'target_app_version', target_app_version, 'count', total) order by total desc)
            from (select app_id, app_version, android_api, target_app_version, sum(event_count) total
                  from public.offer_telemetry_events where correlation_id = p_correlation_id and occurred_at >= p_since
                  group by app_id, app_version, android_api, target_app_version) c), '[]'::jsonb)
    ) into result;
    return result;
end $$;
revoke all on function public.admin_offer_telemetry(text, timestamptz) from public, anon;
grant execute on function public.admin_offer_telemetry(text, timestamptz) to authenticated;

create or replace function public.admin_run_learning() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    -- The hourly job's lock: a tap while it runs answers «busy» (audit 16 5.3: both ran at once).
    if not pg_try_advisory_xact_lock(hashtext('learn_from_fleet')) then return jsonb_build_object('ok', false, 'error', 'busy'); end if;
    return private.learn_from_fleet();
end $$;
revoke all on function public.admin_run_learning() from public, anon;
grant execute on function public.admin_run_learning() to authenticated;

create or replace function public.admin_delete_driver_note(p_id bigint) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_driver uuid;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    -- A limited administrator deletes their own notes; a full one any (audit 06 F-04: support erased the owner's notes).
    if coalesce(public.admin_role(), 'full') <> 'full'
       and exists (select 1 from private.driver_admin_notes where id = p_id and author is distinct from auth.uid()) then
        raise exception 'not_your_note' using errcode = '22023';
    end if;
    delete from private.driver_admin_notes where id = p_id returning driver_id into v_driver;
    -- The note deleted is named (id and author), not its text (0122).
    if v_driver is null then raise exception 'not_found' using errcode = 'P0002'; end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'driver_note_delete', v_driver::text, jsonb_build_object('note', p_id));
    return private.driver_notes_of(v_driver);
end $$;
revoke all on function public.admin_delete_driver_note(bigint) from public, anon;
grant execute on function public.admin_delete_driver_note(bigint) to authenticated;

-- 6.2: replaced and never called again (0086 stopped the job, 0114 the trigger).
drop function if exists private.paused_drivers_watch();
drop table if exists private.paused_watch_log;
drop function if exists private.telemetry_profile_read_backfill();
-- 6.3: the calibration table takes nothing since 0021; it goes when it holds nothing (rows are kept and kept closed).
do $$
begin
    if to_regclass('public.calibration_captures') is not null and not exists (select 1 from public.calibration_captures) then
        drop table public.calibration_captures cascade;
        drop function if exists public.current_trial_enabled();
    end if;
end $$;
comment on function public.geocode_resolve(text, text, double precision, double precision) is
    'p_key is unused (the folded text is the key since 0114); kept for the phones that still send it.';


-- 8.6 / 3.4: every list, the home page, the groups and the exports read each driver's newest device heartbeat by a
-- lateral scan of the telemetry, the whole fleet each time (a security-definer function is never inlined). The newest
-- one is kept per driver as it arrives.
create table if not exists private.driver_live (
    driver_id   uuid primary key references public.drivers (id) on delete cascade,
    received_at timestamptz not null,
    detail      text,
    reason_code text,
    app_version text
);
alter table private.driver_live enable row level security;
revoke all on private.driver_live from public, anon, authenticated;
create or replace function private.driver_live_keep() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.ingested_by is null or new.stage <> 'HEARTBEAT' or coalesce(new.detail, '') !~ '(^|,)act=[01](,|$)' then return new; end if;
    insert into private.driver_live (driver_id, received_at, detail, reason_code, app_version)
    values (new.ingested_by, new.received_at, new.detail, new.reason_code, new.app_version)
    on conflict (driver_id) do update set received_at = excluded.received_at, detail = excluded.detail,
        reason_code = excluded.reason_code, app_version = excluded.app_version
    where private.driver_live.received_at <= excluded.received_at;
    return new;
exception when foreign_key_violation then return new;
end $$;
revoke all on function private.driver_live_keep() from public, anon, authenticated;
drop trigger if exists driver_live_keep on public.offer_telemetry_events;
create trigger driver_live_keep after insert on public.offer_telemetry_events
    for each row when (new.stage = 'HEARTBEAT') execute function private.driver_live_keep();
insert into private.driver_live (driver_id, received_at, detail, reason_code, app_version)
select distinct on (e.ingested_by) e.ingested_by, e.received_at, e.detail, e.reason_code, e.app_version
from public.offer_telemetry_events e join public.drivers d on d.id = e.ingested_by
where e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=[01](,|$)'
order by e.ingested_by, e.received_at desc
on conflict (driver_id) do nothing;

create or replace function private.admin_driver_rows() returns table (
    id uuid, full_name text, phone text, status text, created_at timestamptz,
    trial_until timestamptz, pro_until timestamptz, plan text,
    device_linked boolean, version_code integer, version_name text,
    heartbeat_at timestamptz, live text, issue text, last_seen timestamptz)
language sql stable security definer set search_path = pg_catalog, public as $$
    select d.id, d.full_name, d.phone, d.status::text, d.created_at,
           d.trial_until, d.pro_until, private.plan_state(d.trial_until, d.pro_until),
           d.device_id is not null, d.app_version, hb.app_version,
           hb.received_at, private.live_state(hb.received_at, hb.detail), hb.reason_code,
           greatest(d.last_seen_at, hb.received_at)
    from public.drivers d
    left join private.driver_live hb on hb.driver_id = d.id
$$;
revoke all on function private.admin_driver_rows() from public, anon, authenticated;
create or replace function private.admin_driver_rows(p_id uuid) returns table (
    id uuid, full_name text, phone text, status text, created_at timestamptz,
    trial_until timestamptz, pro_until timestamptz, plan text,
    device_linked boolean, version_code integer, version_name text,
    heartbeat_at timestamptz, live text, issue text, last_seen timestamptz)
language sql stable security definer set search_path = pg_catalog, public as $$
    select d.id, d.full_name, d.phone, d.status::text, d.created_at,
           d.trial_until, d.pro_until, private.plan_state(d.trial_until, d.pro_until),
           d.device_id is not null, d.app_version, hb.app_version,
           hb.received_at, private.live_state(hb.received_at, hb.detail), hb.reason_code,
           greatest(d.last_seen_at, hb.received_at)
    from public.drivers d
    left join private.driver_live hb on hb.driver_id = d.id
    where d.id = p_id
$$;
revoke all on function private.admin_driver_rows(uuid) from public, anon, authenticated;

-- 3.5: the journey page asked six queries per driver (up to a thousand). The step is computed from values, and the page
-- reads those values for its whole cohort at once.
create or replace function private.journey_step_of(p_plan text, p_hb text, p_cond text, p_act30 boolean, p_offers3 boolean,
                                                   p_confirmed3 boolean) returns text
language sql immutable set search_path = pg_catalog as $$
    select case
        when p_hb is null then 'no_report'
        when not coalesce(p_hb ~ '(^|,)dis=1', false) then 'no_disclosure'
        when not coalesce(p_hb ~ '(^|,)a11y=1', false) then 'a11y_off'
        when p_plan is null or p_plan not in ('subscribed', 'trial') then 'no_access'
        when not (p_cond is null or p_cond ~ '(^|,)(pr|tm|inc|exc|zi|ze|sd|pay)=[1-9]') then 'no_conditions'
        when not coalesce(p_act30, false) then 'not_started'
        when not coalesce(p_hb ~ '(^|,)act=1', false) then 'stopped'
        when not coalesce(p_offers3, false) then 'no_offers'
        when not coalesce(p_confirmed3, false) then 'no_accept'
        else 'ok' end
$$;
revoke all on function private.journey_step_of(text, text, text, boolean, boolean, boolean) from public, anon, authenticated;
create or replace function private.journey_step(p_driver uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select private.journey_step_of(
        (select private.plan_state(d.trial_until, d.pro_until) from public.drivers d where d.id = p_driver),
        (select e.detail from public.offer_telemetry_events e where e.ingested_by = p_driver and e.stage = 'HEARTBEAT'
            and coalesce(e.detail, '') not like 'diag:%' order by e.received_at desc limit 1),
        (select e.detail from public.offer_telemetry_events e where e.ingested_by = p_driver and e.stage = 'DEVICE_INFO'
            and e.reason_code = 'conditions' order by e.received_at desc limit 1),
        exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver and x.stage = 'HEARTBEAT'
                and x.detail ~ '(^|,)act=1' and x.received_at > now() - interval '30 days'),
        exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver and x.stage = 'OFFER_DETECTED'
                and x.received_at > now() - interval '3 days'),
        exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver and x.stage = 'CONFIRMATION_CONFIRMED'
                and x.received_at > now() - interval '3 days'))
$$;
revoke all on function private.journey_step(uuid) from public, anon, authenticated;

create or replace function public.admin_driver_journeys(p_scope text default 'new', p_days int default 30) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_scope text := coalesce(p_scope, 'new');
    v_days int := least(greatest(coalesce(p_days, 30), 1), 60);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    perform public.require_admin();
    if v_scope not in ('new', 'active') then return jsonb_build_object('ok', false, 'error', 'bad_scope'); end if;
    return (
        with cohort as materialized (
            select d.id, d.full_name, d.phone, d.created_at, d.status::text status,
                   private.plan_state(d.trial_until, d.pro_until) plan,
                   (d.trial_until is not null or d.pro_until is not null) as access,
                   case when v_scope = 'new' then v_since else d.created_at end since
            from public.drivers d
            where not exists (select 1 from public.admins a where a.user_id = d.id)
              and case when v_scope = 'new' then d.created_at >= v_since
                       else d.status = 'active' and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial') end
            order by d.created_at desc
            limit 1000),
        ev as materialized (
            select e.ingested_by,
                   bool_or(e.stage = 'HEARTBEAT') as app_on,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)dis=1') as disclosure,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)a11y=1') as a11y,
                   bool_or(e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
                           and e.detail ~ '(^|,)(pr|tm|inc|exc|zi|ze|sd|pay)=[1-9]') as conditions,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=1(,|$)') as monitoring,
                   bool_or(e.stage = 'OFFER_DETECTED' and e.reason_code = 'new_offer') as saw_offer,
                   min(e.received_at) filter (where e.stage = 'CONFIRMATION_CONFIRMED') as first_accept,
                   bool_or(e.stage = 'CONFIRMATION_CONFIRMED' and e.received_at > now() - interval '3 days') as continuing,
                   max(e.received_at) filter (where e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%') as last_seen
            from public.offer_telemetry_events e
            join cohort c on c.id = e.ingested_by and e.received_at >= c.since
            group by e.ingested_by),
        last_hb as materialized (
            select distinct on (e.ingested_by) e.ingested_by, e.detail
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%'
            order by e.ingested_by, e.received_at desc),
        last_cond as materialized (
            select distinct on (e.ingested_by) e.ingested_by, e.detail
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
            order by e.ingested_by, e.received_at desc),
        recent as materialized (
            select e.ingested_by,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=1') act30,
                   bool_or(e.stage = 'OFFER_DETECTED' and e.received_at > now() - interval '3 days') offers3,
                   bool_or(e.stage = 'CONFIRMATION_CONFIRMED' and e.received_at > now() - interval '3 days') confirmed3
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.received_at > now() - interval '30 days' and e.stage in ('HEARTBEAT', 'OFFER_DETECTED', 'CONFIRMATION_CONFIRMED')
            group by e.ingested_by),
        ct as (
            select distinct on (k.driver_id) k.driver_id, k.created_at, k.channel, k.step,
                   count(*) over (partition by k.driver_id) cnt
            from public.driver_journey_contacts k
            where k.driver_id in (select id from cohort)
            order by k.driver_id, k.created_at desc)
        select jsonb_build_object(
            'ok', true, 'scope', v_scope, 'days', v_days,
            'median_hours_to_accept', round((percentile_cont(0.5) within group (
                order by extract(epoch from ev.first_accept - c.created_at) / 3600.0)
                filter (where ev.first_accept >= c.created_at))::numeric, 1),
            'drivers', coalesce(jsonb_agg(jsonb_build_object(
                    'id', c.id, 'full_name', c.full_name, 'phone', c.phone, 'created_at', c.created_at,
                    'status', c.status, 'plan', c.plan,
                    'access', c.access,
                    'app_on', coalesce(ev.app_on, false),
                    -- «Start» needs the explanation, a condition and accessibility; reading an offer needs accessibility.
                    'disclosure', coalesce(ev.disclosure or ev.monitoring, false),
                    'a11y', coalesce(ev.a11y or ev.monitoring or ev.saw_offer, false),
                    'conditions', coalesce(ev.conditions or ev.monitoring, false),
                    'monitoring', coalesce(ev.monitoring, false),
                    'saw_offer', coalesce(ev.saw_offer, false),
                    'first_accept', ev.first_accept,
                    'continuing', coalesce(ev.continuing, false),
                    'last_seen', ev.last_seen,
                    'step', private.journey_step_of(c.plan, lh.detail, lc.detail, rc.act30, rc.offers3, rc.confirmed3),
                    'contact_at', ct.created_at, 'contact_channel', ct.channel, 'contact_step', ct.step,
                    'contacts', coalesce(ct.cnt, 0))
                order by c.created_at desc), '[]'::jsonb))
        from cohort c left join ev on ev.ingested_by = c.id left join ct on ct.driver_id = c.id
             left join last_hb lh on lh.ingested_by = c.id left join last_cond lc on lc.ingested_by = c.id
             left join recent rc on rc.ingested_by = c.id);
end $$;
revoke all on function public.admin_driver_journeys(text, int) from public, anon;
grant execute on function public.admin_driver_journeys(text, int) to authenticated;

-- 3.8: the guard read the full window's numbers, then the verdict read them again.
create or replace function private.engine_policy_verdict(p_tag text, p_since timestamptz, p_until timestamptz, p_top uuid,
                                                         p_base text, p_base_others boolean, p_base_since timestamptz, p_base_until timestamptz,
                                                         p_full jsonb)
returns text language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare f record; lo record; v text;
begin
    -- The full window's pair the guard already read (audit 16 3.8: it was read twice).
    if p_full is not null then
        select * into f from jsonb_to_record(p_full) as x(c_offers numeric, c_misses numeric, c_confirmed numeric, c_unconfirmed numeric,
            b_offers numeric, b_misses numeric, b_confirmed numeric, b_unconfirmed numeric, c_devices numeric);
    else
        select * into f from private.engine_policy_pair(p_tag, p_since, p_until, null, p_base, p_base_others, p_base_since, p_base_until);
    end if;
    if f.b_offers < 30 or f.c_offers < 30 then return null; end if;
    v := private.engine_policy_worse(f.c_offers, f.c_misses, f.c_confirmed, f.c_unconfirmed, f.b_offers, f.b_misses, f.b_confirmed, f.b_unconfirmed);
    if p_top is null then return v; end if;
    select * into lo from private.engine_policy_pair(p_tag, p_since, p_until, p_top, p_base, p_base_others, p_base_since, p_base_until);
    if v is not null then
        -- With two drivers left the other one alone cannot confirm: the largest may then hold two thirds at most.
        if (lo.c_devices >= 2 and private.engine_policy_worse(lo.c_offers, lo.c_misses, lo.c_confirmed, lo.c_unconfirmed,
                lo.b_offers, lo.b_misses, lo.b_confirmed, lo.b_unconfirmed) is null)
           or (lo.c_devices < 2 and lo.c_offers * 3 < f.c_offers) then v := null; end if;
    elsif lo.c_devices >= 2 and lo.c_offers >= 30 and lo.b_offers >= 30 then
        v := private.engine_policy_worse(lo.c_offers, lo.c_misses, lo.c_confirmed, lo.c_unconfirmed, lo.b_offers, lo.b_misses, lo.b_confirmed, lo.b_unconfirmed);
    end if;
    return v;
end $$;
revoke all on function private.engine_policy_verdict(text, timestamptz, timestamptz, uuid, text, boolean, timestamptz, timestamptz, jsonb) from public, anon, authenticated;

create or replace function private.engine_policy_guard() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    c public.engine_policies;
    a public.engine_policies;
    prev public.engine_policies;
    cand record; pc record; cp record; v_watch text;
    v_reason text; v_base text := 'fleet'; v_span interval; v_dropped text[]; v_since timestamptz;
    v_btag text; v_bothers boolean; v_bs timestamptz; v_bu timestamptz;
    c_read numeric; b_read numeric; c_conf numeric; b_conf numeric; v_outcomes numeric := 0;
begin
    -- One run at a time (audit 16 §7.2): a slow run and the next one never overlap, nor wait holding a connection.
    if not pg_try_advisory_xact_lock(hashtext('engine_policy_guard_run')) then return 'busy'; end if;
    -- One writer of engine_policies at a time: the guard (every 10 min) and the self-repair (every 30) meet at :00 and :30.
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    select * into a from public.engine_policies where status = 'active';
    select * into c from public.engine_policies where status in ('pilot', 'rollout');

    -- Watch (0112): every tick, a promoted policy against the one it replaced, 48 hours to 7 days.
    if a.version is not null and a.promoted_at is not null and a.promoted_at > now() - interval '7 days' then
        select * into prev from public.engine_policies where status = 'retired' and end_reason = 'replaced:' || a.version
        order by ended_at desc limit 1;
        if prev.version is not null then
            v_since := coalesce(a.rollout_at, a.promoted_at);
            select * into pc from private.engine_policy_window('ep' || a.version, false, v_since, now());
            v_span := least(greatest(now() - v_since, interval '24 hours'), interval '7 days');
            select * into cp from private.engine_policy_pair('ep' || a.version, v_since, now(), null, 'ep' || prev.version, false, v_since - v_span, v_since);
            if pc.offers < 30 or pc.devices < 2 or cp.b_offers < 30 or cp.c_offers < 30 then
                v_watch := 'watching';
            else
                v_reason := private.engine_policy_verdict('ep' || a.version, v_since, now(), pc.top_driver,
                                                          'ep' || prev.version, false, v_since - v_span, v_since, to_jsonb(cp));
                if v_reason is not null then
                    update public.engine_policies set status = 'rolled_back', ended_at = now(), end_reason = v_reason where version = a.version;
                    update public.engine_policies set status = 'active', ended_at = null, end_reason = null where version = prev.version;
                    insert into public.audit_log (actor, action, target, detail)
                    values (null, 'engine_policy_rollback', a.version::text, jsonb_build_object('auto', true, 'reason', v_reason, 'restored', prev.version));
                    perform private.engine_policy_announce();
                    perform private.engine_policy_tell('تراجع تلقائي عن سياسة المحرك',
                        format('أُوقفت السياسة %s بعد اعتمادها لأن أداءها أسوأ من السياسة %s قبلها (%s). عادت الهواتف إلى السياسة %s.',
                               a.version, prev.version, substr(v_reason, 7), prev.version), 'warning');
                    return v_reason;
                end if;
                if a.promoted_at > now() - interval '48 hours' then v_watch := 'watching'; end if;
            end if;
        end if;
    end if;
    if c.version is null then return coalesce(v_watch, 'no_candidate'); end if;

    -- Withdraw: the last 6 hours, when they hold enough traffic.
    select * into cand from private.engine_policy_window('ep' || c.version, false, now() - interval '6 hours', now());
    if cand.offers >= 30 and cand.devices >= 2 then
        v_btag := 'ep' || c.version; v_bothers := true; v_bs := now() - interval '6 hours'; v_bu := now();
        select * into cp from private.engine_policy_pair('ep' || c.version, v_bs, v_bu, null, v_btag, v_bothers, v_bs, v_bu);
        if cp.b_offers < 30 and a.version is not null and c.rollout_at is not null then
            v_btag := 'ep' || a.version; v_bothers := false; v_bs := c.rollout_at - interval '24 hours'; v_bu := c.rollout_at;
            select * into cp from private.engine_policy_pair('ep' || c.version, now() - interval '6 hours', now(), null, v_btag, v_bothers, v_bs, v_bu);
            v_base := 'before';
        end if;
        if cp.b_offers >= 30 and cp.c_offers >= 30 then
            v_reason := private.engine_policy_verdict('ep' || c.version, now() - interval '6 hours', now(), cand.top_driver,
                                                      v_btag, v_bothers, v_bs, v_bu, to_jsonb(cp));
            if v_reason is not null then
                perform private.engine_policy_end(c.version, v_reason, null);
                perform private.engine_policy_tell('تراجع تلقائي عن سياسة المحرك',
                    format('أُوقفت السياسة %s لأن أداءها أسوأ من %s (%s). عادت الهواتف إلى السياسة السابقة.', c.version,
                           case v_base when 'fleet' then 'بقية الأسطول' else 'السياسة المعتمدة قبل طرحها' end, substr(v_reason, 7)), 'warning');
                return v_reason;
            end if;
        end if;
    end if;

    if c.status <> 'rollout' or coalesce(c.rollout_pct, 0) < 100 or c.rollout_at is null then
        return case when cand.offers >= 30 and cand.devices >= 2 then 'healthy' else 'too_little' end;
    end if;
    v_dropped := case when a.version is null then '{}'::text[] else private.engine_policy_dropped(a.body, c.body) end;

    -- A self-repair candidate is the self-repair's (0107). The withdrawal above still guards it.
    if c.note like 'autoheal%' then return 'healthy:autoheal_owns'; end if;

    if cardinality(v_dropped) = 0 then
        v_base := 'upgrade';
    else
        if not c.drops_ack then return 'healthy:drops_live'; end if;
        if c.rollout_at > now() - interval '24 hours' then return 'healthy'; end if;
        select * into pc from private.engine_policy_window('ep' || c.version, false, c.rollout_at, now());
        if pc.offers < 30 or pc.devices < 2 or pc.confirmed + pc.unconfirmed < 30 then return 'healthy:waiting'; end if;
        select * into cp from private.engine_policy_pair('ep' || c.version, c.rollout_at, now(), null, 'ep' || c.version, true, c.rollout_at, now());
        if cp.b_offers < 30 or cp.b_confirmed + cp.b_unconfirmed < 10 or cp.c_offers < 30 or cp.c_confirmed + cp.c_unconfirmed < 10 then
            if a.version is null then return 'no_baseline'; end if;
            v_span := least(greatest(now() - c.rollout_at, interval '24 hours'), interval '7 days');
            select * into cp from private.engine_policy_pair('ep' || c.version, c.rollout_at, now(), null, 'ep' || a.version, false,
                                                             c.rollout_at - v_span, c.rollout_at);
            v_base := 'before';
            if cp.b_offers < 30 or cp.b_confirmed + cp.b_unconfirmed < 10 or cp.c_offers < 30 or cp.c_confirmed + cp.c_unconfirmed < 10 then
                return 'no_baseline';
            end if;
        end if;
        c_read := cp.c_offers / nullif(cp.c_offers + cp.c_misses, 0);
        b_read := cp.b_offers / nullif(cp.b_offers + cp.b_misses, 0);
        c_conf := cp.c_confirmed / nullif(cp.c_confirmed + cp.c_unconfirmed, 0);
        b_conf := cp.b_confirmed / nullif(cp.b_confirmed + cp.b_unconfirmed, 0);
        if c_conf < b_conf or c_read < b_read - 0.02 then return 'healthy:not_better'; end if;
        v_outcomes := pc.confirmed + pc.unconfirmed;
    end if;

    update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || c.version
    where status = 'active';
    update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100 where version = c.version and status = 'rollout';
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_policy_promote', c.version::text, jsonb_build_object('auto', true, 'base', v_base,
            'confirmed_pct', round(c_conf * 100), 'base_confirmed_pct', round(b_conf * 100),
            'outcomes', v_outcomes, 'dropped', to_jsonb(v_dropped)));
    perform private.engine_policy_announce();
    if v_base = 'upgrade' then
        perform private.engine_policy_tell('اعتماد تلقائي لسياسة المحرك',
            format('اعتُمدت السياسة %s فورًا: ترقية لا تُسقط شيئًا من السياسة السابقة. يراقبها الحارس 48 ساعة ويعيد السابقة وحده إن ساء القبول أو القراءة.', c.version), 'info');
    else
        perform private.engine_policy_tell('اعتماد تلقائي لسياسة المحرك',
            format('اعتُمدت السياسة %s: القبول %s%% مقابل %s%%، والقراءة %s%% مقابل %s%% (%s، %s نتيجة نقر منذ طرحها).', c.version,
                   round(c_conf * 100), round(b_conf * 100), round(c_read * 100), round(b_read * 100),
                   case v_base when 'fleet' then 'بقية الأسطول' else 'السياسة المعتمدة قبل طرحها' end, v_outcomes), 'info');
    end if;
    return 'promoted:' || c.version;
end $$;
revoke all on function private.engine_policy_guard() from public, anon, authenticated;

-- 4.9: each of a batch's fifty rows took the account's cap lock again.
create or replace function public.ingest_offer_telemetry(p_events jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_count integer;
    v_recent integer;
    v_room integer;
    c_hourly_limit constant integer := 3000;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if jsonb_typeof(p_events) <> 'array' or jsonb_array_length(p_events) < 1 or jsonb_array_length(p_events) > 50 then raise exception 'invalid_telemetry_batch' using errcode = '22023'; end if;
    if octet_length(p_events::text) > 200000 then raise exception 'telemetry_batch_too_large' using errcode = '22023'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) or private.account_blocked(v_uid) then
        return jsonb_build_object('accepted', 0, 'received', jsonb_array_length(p_events), 'rate_limited', false);
    end if;
    -- One account's batches one at a time (audit 06 M-08): parallel batches read the same count and all passed it.
    perform pg_advisory_xact_lock(hashtext('telemetry:' || v_uid::text));
    -- The per-row cap reads this: its own lock is already held by this batch (audit 16 4.9).
    perform set_config('sabbaq.telemetry_locked', v_uid::text, true);
    select count(*) into v_recent from public.offer_telemetry_events
        where ingested_by = v_uid and received_at > now() - interval '1 hour';
    v_room := greatest(c_hourly_limit - v_recent, 0);
    if v_room = 0 then
        return jsonb_build_object('accepted', 0, 'received', jsonb_array_length(p_events), 'rate_limited', true);
    end if;
    insert into public.offer_telemetry_events(event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, decision_score, latency_ms, latency_bucket, config_version, profile_version, install_cohort, event_count, detail, target_app_version, ingested_by)
    select (x->>'eventId')::uuid, to_timestamp((x->>'occurredAtEpochMs')::bigint / 1000.0), x->>'correlationId', x->>'appId', x->>'appVersion', (x->>'androidApi')::integer, x->>'provider', x->>'stage', nullif(x->>'reasonCode',''), (x->>'decisionScore')::integer, (x->>'latencyMs')::bigint, x->>'latencyBucket', x->>'configVersion', x->>'profileVersion', x->>'installCohort',
        coalesce((x->>'eventCount')::integer, 1), nullif(x->>'detail',''), nullif(x->>'targetAppVersion',''), v_uid
    from (select x from jsonb_array_elements(p_events) x limit v_room) batch
    on conflict (event_id) do nothing;
    get diagnostics v_count = row_count;
    return jsonb_build_object('accepted', v_count, 'received', jsonb_array_length(p_events), 'rate_limited', v_room < jsonb_array_length(p_events));
exception when invalid_text_representation or numeric_value_out_of_range or check_violation or not_null_violation then
    raise exception 'invalid_telemetry_event' using errcode = '22023';
end $$;
revoke all on function public.ingest_offer_telemetry(jsonb) from public, anon;
grant execute on function public.ingest_offer_telemetry(jsonb) to authenticated;

create or replace function private.telemetry_hourly_cap() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_at timestamptz := coalesce(new.received_at, now()); v_cap integer; v_used bigint;
begin
    if new.ingested_by is null then return new; end if;
    v_cap := case when new.stage in ('CLICK_RESULT', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT', 'ACCEPT_DISPATCHED') then 300
                  when new.stage = 'REJECTED' or (new.stage = 'OFFER_DETECTED' and new.reason_code = 'new_offer') then 3000 end;
    if v_cap is null then return new; end if;
    if current_setting('sabbaq.telemetry_locked', true) is distinct from new.ingested_by::text then
        perform pg_advisory_xact_lock(hashtext('telemetry_cap:' || new.ingested_by::text));
    end if;
    select coalesce(sum(e.event_count), 0) into v_used from public.offer_telemetry_events e
    where e.ingested_by = new.ingested_by and e.stage = new.stage
      and e.received_at > v_at - interval '1 hour' and e.received_at <= v_at
      and (new.stage <> 'OFFER_DETECTED' or e.reason_code = 'new_offer');
    if v_used >= v_cap then return null; end if;
    new.event_count := least(new.event_count, v_cap - v_used);
    return new;
end $$;
revoke all on function private.telemetry_hourly_cap() from public, anon, authenticated;

-- 4.4: the server card counted every telemetry row on each opening.
create or replace function public.admin_server_health() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_cron jsonb := '[]'::jsonb; v_storage jsonb := '[]'::jsonb;
begin
    perform public.require_admin();
    begin
        select coalesce(jsonb_agg(j order by j.failed_24h desc, j.name), '[]'::jsonb) into v_cron from (
            select jb.jobname name, jb.schedule, jb.active,
                   (select max(d.start_time) from cron.job_run_details d where d.jobid = jb.jobid) last_run,
                   (select d.status from cron.job_run_details d where d.jobid = jb.jobid order by d.start_time desc limit 1) last_status,
                   (select count(*) from cron.job_run_details d where d.jobid = jb.jobid and d.status = 'failed'
                      and d.start_time > now() - interval '24 hours') failed_24h,
                   (select left(d.return_message, 160) from cron.job_run_details d where d.jobid = jb.jobid and d.status = 'failed'
                      order by d.start_time desc limit 1) last_error
            from cron.job jb) j;
    exception when others then v_cron := '[]'::jsonb;
    end;
    begin
        execute $s$select coalesce(jsonb_agg(b order by b.bytes desc), '[]'::jsonb) from (
            select bucket_id bucket, count(*) files, coalesce(sum((metadata ->> 'size')::bigint), 0) bytes
            from storage.objects group by 1) b$s$ into v_storage;
    exception when others then v_storage := '[]'::jsonb;
    end;
    return jsonb_build_object(
        'at', now(),
        'db_bytes', pg_database_size(current_database()),
        'db_limit_bytes', 500 * 1024 * 1024,
        'storage', v_storage,
        'storage_limit_bytes', 1024 * 1024 * 1024,
        'connections', (select count(*) from pg_stat_activity),
        'max_connections', current_setting('max_connections')::int,
        'cache_hit_pct', (select round(100.0 * sum(blks_hit) / nullif(sum(blks_hit + blks_read), 0), 1)
                          from pg_stat_database where datname = current_database()),
        'tables', coalesce((select jsonb_agg(t order by t.bytes desc) from (
            select c.relname name, pg_total_relation_size(c.oid) bytes, s.n_live_tup rows
            from pg_class c join pg_namespace n on n.oid = c.relnamespace
            left join pg_stat_user_tables s on s.relid = c.oid
            where c.relkind = 'r' and n.nspname in ('public', 'private')
            order by pg_total_relation_size(c.oid) desc limit 8) t), '[]'::jsonb),
        'cron', v_cron,
        'push', jsonb_build_object(
            'waiting', (select count(*) from public.push_queue where sent_at is null and created_at > now() - interval '1 hour'),
            'stuck', (select count(*) from public.push_queue where sent_at is null and created_at between now() - interval '1 hour' and now() - interval '5 minutes'),
            'sent_24h', (select count(*) from public.push_queue where sent_at > now() - interval '24 hours'),
            'expired_24h', (select count(*) from public.push_queue where result like 'expired%' and created_at > now() - interval '25 hours')),
        'functions', private.pg_net_health_summary(),
        'telemetry', jsonb_build_object(
            -- The planner's live count (the card already lists it per table), not a scan of the largest table.
            'rows', coalesce((select s.n_live_tup from pg_stat_user_tables s where s.relid = 'public.offer_telemetry_events'::regclass), 0),
            'rows_24h', (select count(*) from public.offer_telemetry_events where received_at > now() - interval '24 hours'),
            'oldest', (select min(received_at) from public.offer_telemetry_events)),
        'accounts', (select count(*) from auth.users),
        'sessions', (select count(*) from auth.sessions));
end $$;
revoke all on function public.admin_server_health() from public, anon;
grant execute on function public.admin_server_health() to authenticated;

-- §7.1: one delete of a day's telemetry held its locks and wrote its WAL at once; it goes ten thousand rows at a time.
create or replace function public.purge_offer_telemetry(p_keep interval default interval '30 days') returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_deleted integer := 0; v_n integer; v_started timestamptz := clock_timestamp();
begin
    loop
        delete from public.offer_telemetry_events where ctid in (
            select ctid from public.offer_telemetry_events where received_at < now() - p_keep limit 10000);
        get diagnostics v_n = row_count;
        v_deleted := v_deleted + v_n;
        exit when v_n < 10000 or clock_timestamp() - v_started > interval '4 minutes';
    end loop;
    return v_deleted;
end $$;
revoke all on function public.purge_offer_telemetry(interval) from public, anon, authenticated;

-- 8.3 / 4.8: the operational tables kept growing toward the database's 500 MB.
create or replace function private.purge_housekeeping() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v jsonb := '{}'::jsonb; n integer;
begin
    if not pg_try_advisory_xact_lock(hashtext('purge_housekeeping')) then return jsonb_build_object('busy', true); end if;
    delete from public.audit_log where at < now() - interval '400 days'; get diagnostics n = row_count; v := v || jsonb_build_object('audit_log', n);
    delete from private.autoheal_log where at < now() - interval '90 days'; get diagnostics n = row_count; v := v || jsonb_build_object('autoheal_log', n);
    delete from public.driver_journey_contacts where created_at < now() - interval '365 days'; get diagnostics n = row_count; v := v || jsonb_build_object('journey_contacts', n);
    delete from public.announcements where ends_at is not null and ends_at < now() - interval '180 days'; get diagnostics n = row_count; v := v || jsonb_build_object('announcements', n);
    delete from private.phone_access_attempts where at < now() - interval '2 days'; get diagnostics n = row_count; v := v || jsonb_build_object('phone_access_attempts', n);
    perform private.tries_trim();
    return v;
end $$;
revoke all on function private.purge_housekeeping() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'purge_housekeeping';
        perform cron.schedule('purge_housekeeping', '53 3 * * *', 'select private.purge_housekeeping()');
    end if;
end $$;

-- 8.4: a database near its limit or pushes piling up were seen only when the owner opened the server card.
create or replace function private.health_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_bytes bigint := pg_database_size(current_database()); v_limit bigint := 500 * 1024 * 1024; v_stuck bigint; v_said text := '';
begin
    select count(*) into v_stuck from public.push_queue where sent_at is null and created_at < now() - interval '30 minutes'
        and created_at > now() - interval '1 day';
    if v_bytes > v_limit * 0.8 and not exists (select 1 from public.audit_log where action = 'health_told' and target = 'db_size'
                                                and at > now() - interval '1 day') then
        insert into public.audit_log (actor, action, target, detail) values (null, 'health_told', 'db_size', jsonb_build_object('bytes', v_bytes));
        perform private.engine_policy_tell('قاعدة البيانات تقترب من حدها',
            format('حجمها %s م.ب من %s. راجع «الخادم وقاعدة البيانات» (أكبر الجداول) قبل أن تتوقف الكتابة.',
                   v_bytes / 1048576, v_limit / 1048576), 'warning');
        v_said := v_said || 'db ';
    end if;
    if v_stuck >= 20 and not exists (select 1 from public.audit_log where action = 'health_told' and target = 'push_queue'
                                     and at > now() - interval '6 hours') then
        insert into public.audit_log (actor, action, target, detail) values (null, 'health_told', 'push_queue', jsonb_build_object('stuck', v_stuck));
        perform private.engine_policy_tell('إشعارات فورية لم تُرسل',
            format('%s إشعارًا ينتظر أكثر من 30 دقيقة. تحقق من دالة push-send وسرها FCM_SERVICE_ACCOUNT.', v_stuck), 'warning');
        v_said := v_said || 'push';
    end if;
    return coalesce(nullif(btrim(v_said), ''), 'ok');
end $$;
revoke all on function private.health_watch() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'health_watch';
        perform cron.schedule('health_watch', '10 */2 * * *', 'select private.health_watch()');
    end if;
end $$;

-- 8.5: the addresses the phones placed (0120) seen and checked: by source, the most used, and the ones the votes
-- disagree on (two people more than 500 m apart).
create or replace function public.admin_geocode_audit(p_limit integer default 50) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_limit integer := least(greatest(coalesce(p_limit, 50), 1), 200);
begin
    perform public.require_admin();
    return jsonb_build_object(
        'by_source', coalesce((select jsonb_object_agg(source, n) from (select source, count(*) n from public.geocode_cache group by source) s), '{}'::jsonb),
        'phones_top', coalesce((select jsonb_agg(x) from (
            select split_part(key, '@', 1) address, hits, last_hit_at, created_at from public.geocode_cache
            where source = 'phones' order by hits desc, last_hit_at desc nulls last limit v_limit) x), '[]'::jsonb),
        'disputed', coalesce((select jsonb_agg(x) from (
            select split_part(a.key, '@', 1) address, count(distinct a.driver_id) voters,
                   round(max(sqrt(power((a.lat - b.lat) * 110540.0, 2) + power((a.lng - b.lng) * 111320.0 * cos(radians(a.lat)), 2)))) spread_m
            from private.geocode_contributions a join private.geocode_contributions b on b.key = a.key and b.driver_id <> a.driver_id
            group by a.key
            having max(sqrt(power((a.lat - b.lat) * 110540.0, 2) + power((a.lng - b.lng) * 111320.0 * cos(radians(a.lat)), 2))) > 500
            order by 2 desc limit v_limit) x), '[]'::jsonb));
end $$;
revoke all on function public.admin_geocode_audit(integer) from public, anon;
grant execute on function public.admin_geocode_audit(integer) to authenticated;

-- 8.7: where the fleet works (each driver's newest region report), to plan city map packs and zone lists.
create or replace function public.admin_region_report(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30));
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(x order by x.drivers desc) from (
        select coalesce(substring(r.detail from '(?:^|,)cc=([a-z]{2})'), '?') country,
               coalesce(substring(r.detail from '(?:^|,)city=([a-z0-9_-]{1,40})'), '?') city,
               count(*) drivers,
               -- Own zones that work: «in=2:1» is two places to go with their switch on (RegionReport: count:on).
               round(avg(coalesce(substring(r.detail from '(?:^|,)in=([0-9]{1,4}):1')::numeric, 0)
                       + coalesce(substring(r.detail from '(?:^|,)ex=([0-9]{1,4}):1')::numeric, 0)), 1) active_zones
        from (select distinct on (e.ingested_by) e.detail from public.offer_telemetry_events e
              where e.stage = 'DEVICE_INFO' and e.reason_code = 'region' and e.received_at > v_since
              order by e.ingested_by, e.received_at desc) r
        group by 1, 2) x), '[]'::jsonb);
end $$;
revoke all on function public.admin_region_report(integer) from public, anon;
grant execute on function public.admin_region_report(integer) to authenticated;

-- 8.2 / 4.1: the audit and drivers exports were one answer of up to 20 000 rows, past the panel's 2 MB answer limit;
-- they are read a thousand rows at a time by key, every page audited (one row per export, its page count).
-- Every export page is audited (a call with a cursor skipped it, security review): one row per administrator and kind
-- in ten minutes, its page count raised by each page.
create or replace function private.audit_export_page(p_action text, p_detail jsonb) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_id bigint;
begin
    select id into v_id from public.audit_log
    where action = p_action and actor is not distinct from auth.uid() and at > now() - interval '10 minutes'
    order by id desc limit 1 for update;
    if v_id is null then
        insert into public.audit_log (actor, action, target, detail) values (auth.uid(), p_action, null, coalesce(p_detail, '{}'::jsonb) || '{"pages":1}'::jsonb);
    else
        update public.audit_log set detail = jsonb_set(coalesce(detail, '{}'::jsonb), '{pages}',
            to_jsonb(coalesce((detail ->> 'pages')::int, 1) + 1)) where id = v_id;
    end if;
end $$;
revoke all on function private.audit_export_page(text, jsonb) from public, anon, authenticated;

create or replace function public.admin_export_audit_page(p_days integer, p_action text, p_actor text, p_before bigint,
                                                          p_limit integer default 1000) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_actor uuid; v_rows jsonb; v_next bigint; v_limit integer := least(greatest(coalesce(p_limit, 1000), 1), 1000);
begin
    perform public.require_admin();
    if p_days is null or p_days not between 1 and 365 then raise exception 'bad_days' using errcode = '22023'; end if;
    if p_action is not null and p_action !~ '^[a-z_]{1,48}$' then raise exception 'bad_action' using errcode = '22023'; end if;
    if p_actor is not null and p_actor <> 'server' then
        begin v_actor := p_actor::uuid; exception when others then raise exception 'bad_actor' using errcode = '22023'; end;
    end if;
    select coalesce(jsonb_agg(jsonb_build_object('at', a.at, 'action', a.action, 'actor', coalesce(u.email, u.phone, d.full_name),
                'target', a.target, 'target_name', td.full_name, 'detail', a.detail) order by a.id desc), '[]'::jsonb),
           min(a.id)
    into v_rows, v_next
    from (select * from public.audit_log
          where at > now() - make_interval(days => p_days) and (p_action is null or action = p_action)
            and (p_actor is null or (p_actor = 'server' and actor is null) or actor = v_actor)
            and (p_before is null or id < p_before)
          order by id desc limit v_limit) a
    left join auth.users u on u.id = a.actor
    left join public.drivers d on d.id = a.actor
    left join public.drivers td on td.id::text = a.target;
    perform private.audit_export_page('export_audit', jsonb_build_object('days', p_days, 'action', p_action, 'actor', p_actor));
    return jsonb_build_object('rows', v_rows, 'next', case when jsonb_array_length(v_rows) = v_limit then v_next end);
end $$;
revoke all on function public.admin_export_audit_page(integer, text, text, bigint, integer) from public, anon;
grant execute on function public.admin_export_audit_page(integer, text, text, bigint, integer) to authenticated;

create or replace function public.admin_export_drivers_page(p_after_created timestamptz, p_after_id uuid, p_limit integer default 1000) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_rows jsonb; v_last record; v_limit integer := least(greatest(coalesce(p_limit, 1000), 1), 1000);
begin
    perform public.require_admin();
    with page as (
        select r.* from private.admin_driver_rows() r
        where p_after_created is null or (r.created_at, r.id) > (p_after_created, p_after_id)
        order by r.created_at, r.id limit v_limit)
    select coalesce(jsonb_agg(jsonb_build_object('name', p.full_name, 'phone', p.phone, 'status', p.status, 'plan', p.plan,
               'trial_until', p.trial_until, 'pro_until', p.pro_until, 'created_at', p.created_at, 'last_seen', p.last_seen,
               'live', p.live, 'version', p.version_name, '_id', p.id) order by p.created_at, p.id), '[]'::jsonb)
    into v_rows from page p;
    perform private.audit_export_page('export_drivers', null);
    return jsonb_build_object('rows', v_rows,
        'next_created', case when jsonb_array_length(v_rows) = v_limit then v_rows -> -1 -> 'created_at' end,
        'next_id', case when jsonb_array_length(v_rows) = v_limit then v_rows -> -1 -> '_id' end);
end $$;
revoke all on function public.admin_export_drivers_page(timestamptz, uuid, integer) from public, anon;
grant execute on function public.admin_export_drivers_page(timestamptz, uuid, integer) to authenticated;

-- 8.7: one set of rules for a notification, read with no write, for every target the schedule takes.
create or replace function private.notification_validate(p_target text, p_driver uuid, p_segment text, p_title text, p_body text,
                                                         p_kind text, p_action text, p_days integer) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select case
        when p_target = 'segment' then private.segment_notification_error(p_segment, p_title, p_body, p_kind, p_action, p_days)
        when p_target = 'driver' and not exists (select 1 from public.drivers where id = p_driver) then 'unknown_driver'
        when char_length(btrim(coalesce(p_title, ''))) not between 2 and 80 or char_length(btrim(coalesce(p_body, ''))) not between 2 and 500 then 'invalid_notification'
        when coalesce(p_kind, 'info') not in ('info', 'warning', 'success', 'account', 'update')
             or (p_action is not null and p_action not in ('open_account', 'open_setup', 'open_filters', 'update_app', 'open_support')) then 'invalid_notification'
    end
$$;
revoke all on function private.notification_validate(text, uuid, text, text, text, text, text, integer) from public, anon, authenticated;

create or replace function public.admin_schedule_notification(p_target text, p_driver uuid, p_segment text, p_title text, p_body text,
                                                             p_kind text, p_action text, p_days integer, p_send_at timestamptz) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_check jsonb; v_error text; v_id bigint;
begin
    perform public.require_admin();
    if p_target is null or p_target not in ('all', 'driver', 'segment')
       or (p_target = 'driver') <> (p_driver is not null) or (p_target = 'segment') <> (p_segment is not null) then
        raise exception 'bad_target' using errcode = '22023';
    end if;
    if p_days is not null and p_days not between 1 and 365 then raise exception 'bad_days' using errcode = '22023'; end if;
    if p_send_at is null or p_send_at < now() + interval '1 minute' or p_send_at > now() + interval '90 days' then
        raise exception 'bad_send_at' using errcode = '22023';
    end if;
    -- The rules read with no write, for every target (audit 16 8.7: no send rolled back any more).
    v_error := private.notification_validate(p_target, p_driver, p_segment, p_title, p_body, p_kind, p_action, p_days);
    -- The refusal the sender gave (unknown_driver, invalid_notification…), as it would give it at the time.
    if v_error is not null then raise exception using message = v_error, errcode = '22023'; end if;
    insert into private.scheduled_notifications (target, driver_id, segment, title, body, kind, action, days, send_at, created_by)
    values (p_target, p_driver, p_segment, btrim(p_title), btrim(p_body), coalesce(p_kind, 'info'), p_action, p_days, p_send_at, auth.uid())
    returning id into v_id;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'notification_schedule', coalesce(p_driver::text, p_segment, 'all'),
            jsonb_build_object('id', v_id, 'send_at', p_send_at, 'title', btrim(p_title)));
    return jsonb_build_object('ok', true, 'id', v_id, 'send_at', p_send_at);
end $$;
revoke all on function public.admin_schedule_notification(text, uuid, text, text, text, text, text, integer, timestamptz) from public, anon, authenticated;

-- 4.7: the learning lists kept a random hundred and sorted those.
create or replace function public.admin_lexicon_proposals() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return coalesce((select jsonb_agg(p order by p.status = 'awaiting_approval' desc, p.status = 'shadow' desc, p.shadow_hits desc, p.drivers desc) from (
        select id, category, word, status, drivers, samples, shadow_hits, shadow_drivers, confirmed_by_manual, created_at, decided_at
        from public.lexicon_proposals
        where status in ('shadow', 'awaiting_approval', 'adopted', 'approved') or decided_at > now() - interval '30 days'
        -- The hundred kept are the ones to decide first (4.7: an unordered limit could drop a waiting word).
        order by status = 'awaiting_approval' desc, status = 'shadow' desc, shadow_hits desc, drivers desc
        limit 100) p), '[]'::jsonb);
end $$;
revoke all on function public.admin_lexicon_proposals() from public, anon;
grant execute on function public.admin_lexicon_proposals() to authenticated;

create or replace function public.admin_app_stats(p_days int default 7, p_version text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    v := public.admin_app_stats_0112(p_days, p_version);
    return v || jsonb_build_object('ride_versions', coalesce((select jsonb_agg(r order by r.first_seen desc) from (
        select provider, target_app_version, min(received_at) first_seen, count(distinct ingested_by) drivers,
               coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
               coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
               coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
               private.misses_per_offer(coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0),
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0),
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)) read_misses
        from public.offer_telemetry_events
        where received_at >= now() - interval '48 hours' and target_app_version is not null
          and provider in ('jeeny', 'bolt', 'petra')
          and (p_version is null or app_version = p_version)
          -- Running then, as every other figure of this card counts it (4.7: the current minimum version alone here).
          and (p_version is not null or private.app_build_ran(app_version, received_at))
        group by provider, target_app_version
        having count(*) filter (where stage = 'CLICK_RESULT') > 0 or count(*) filter (where private.telemetry_is_read_miss(stage, reason_code)) > 0
        order by min(received_at) desc limit 12) r), '[]'::jsonb));
end $$;
revoke all on function public.admin_app_stats(int, text) from public, anon;
grant execute on function public.admin_app_stats(int, text) to authenticated;

-- §7.5: an older audit page listed every action again, and each row's driver was matched as text.
create or replace function public.admin_audit_log(p_before bigint default null, p_limit integer default 50, p_action text default null,
                                                  p_actor text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_actor uuid;
begin
    perform public.require_admin();
    if p_limit is null or p_limit not between 1 and 100 then raise exception 'bad_page' using errcode = '22023'; end if;
    if p_action is not null and p_action !~ '^[a-z_]{1,48}$' then raise exception 'bad_action' using errcode = '22023'; end if;
    if p_actor is not null and p_actor <> 'server' then
        begin v_actor := p_actor::uuid; exception when others then raise exception 'bad_actor' using errcode = '22023'; end;
    end if;
    return jsonb_build_object(
        'items', coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'at', a.at, 'action', a.action, 'target', a.target,
                    'detail', a.detail, 'actor', coalesce(u.email, u.phone, d.full_name), 'actor_id', a.actor, 'target_name', td.full_name) order by a.id desc)
                from (select * from public.audit_log
                      where (p_before is null or id < p_before) and (p_action is null or action = p_action)
                        and (p_actor is null or (p_actor = 'server' and actor is null) or actor = v_actor)
                      order by id desc limit p_limit) a
                left join auth.users u on u.id = a.actor
                left join public.drivers d on d.id = a.actor
                left join public.drivers td on a.target ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' and td.id = a.target::uuid), '[]'::jsonb),
        -- On the first page only, as the actors (§7.5): an older page read 90 days of actions again.
        'actions', case when p_before is not null then '[]'::jsonb else coalesce((select jsonb_agg(action order by action)
                from (select distinct action from public.audit_log where at > now() - interval '90 days') x), '[]'::jsonb) end,
        'actors', case when p_before is not null then '[]'::jsonb else coalesce((select jsonb_agg(jsonb_build_object('id', coalesce(x.actor::text, 'server'),
                    'label', case when x.actor is null then null else coalesce(u.email, u.phone, d.full_name, left(x.actor::text, 8)) end)
                    order by x.actor is null, coalesce(u.email, u.phone, d.full_name))
                from (select distinct l.actor from public.audit_log l
                      where l.at > now() - interval '90 days'
                        and (l.actor is null or exists (select 1 from public.admins m where m.user_id = l.actor))) x
                left join auth.users u on u.id = x.actor
                left join public.drivers d on d.id = x.actor), '[]'::jsonb) end);
end $$;
revoke all on function public.admin_audit_log(bigint, integer, text, text) from public, anon;
grant execute on function public.admin_audit_log(bigint, integer, text, text) to authenticated;

-- §7.3: reports that only read are marked so.
alter function public.admin_offer_telemetry(text, timestamptz) stable;
alter function public.admin_offer_telemetry_for_driver(uuid, timestamptz) stable;
alter function public.admin_offer_telemetry_overview(timestamptz) stable;
