-- Audit 29 (zones on the server, the administration and the map scripts). Items closed earlier are listed in
-- Desktop\sabbaq-code-audit\VERDICTS.md; this file holds what was still open.

-- C-01.3: a shared address used every day never aged out (its last hit renewed it), a wrong one with it, and Google's
-- answers were kept past the 30 days its terms allow for coordinates. Google's points now leave 30 days after they were
-- fetched and the phones' points 90 days after they were agreed, however often read; the next lookup or vote brings a
-- fresh one.
create or replace function public.purge_geocode_cache() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_count integer;
begin
    delete from public.geocode_cache where (points = '[]'::jsonb and created_at < now() - interval '30 days')
        or (source = 'google' and created_at < now() - interval '30 days')
        or (source = 'phones' and created_at < now() - interval '90 days')
        or (source in ('google', 'phones') and coalesce(last_hit_at, created_at) < now() - interval '90 days');
    get diagnostics v_count = row_count;
    delete from private.geocode_usage where day < current_date - 90;
    delete from private.places_cells where created_at < now() - interval '30 days';
    delete from private.geocode_contributions where created_at < now() - interval '90 days';
    return v_count;
end;
$$;
revoke all on function public.purge_geocode_cache() from public, anon, authenticated;

-- H-01.2: two Places calls of 6 s each held a database connection up to 12 s inside the warm-up's transaction.
-- 4 s each, as the geocoder (0139).
create or replace function private.places_fetch(p_lat double precision, p_lng double precision, p_radius integer,
                                                p_key text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_slot boolean := false; v_status integer; v_body text; v_lang text; v_any boolean := false; v_out jsonb := '[]'::jsonb; v_seen text[] := '{}';
        r jsonb; v_name text;
begin
    for i in 1..3 loop
        if pg_try_advisory_xact_lock(hashtext('google_fetch'), i) then v_slot := true; exit; end if;
    end loop;
    if not v_slot then return null; end if;
    if not exists (select 1 from pg_extension where extname = 'http') then return null; end if;
    foreach v_lang in array array['ar', 'en'] loop
        begin
            execute 'select extensions.http_set_curlopt(''CURLOPT_TIMEOUT_MS'', ''4000'')';
            execute 'select status, content from extensions.http((''POST'', $1, array[extensions.http_header(''X-Goog-Api-Key'', $2), '
                 || 'extensions.http_header(''X-Goog-FieldMask'', ''places.displayName,places.location'')], ''application/json'', $3)::extensions.http_request)'
               into v_status, v_body
              using 'https://places.googleapis.com/v1/places:searchNearby', p_key,
                    jsonb_build_object('languageCode', v_lang, 'maxResultCount', 20, 'rankPreference', 'DISTANCE',
                        'locationRestriction', jsonb_build_object('circle', jsonb_build_object(
                            'center', jsonb_build_object('latitude', p_lat, 'longitude', p_lng), 'radius', p_radius)))::text;
        exception when others then
            continue;
        end;
        if v_status is distinct from 200 then continue; end if;
        begin
            for r in select x from jsonb_array_elements(coalesce(v_body::jsonb -> 'places', '[]'::jsonb)) x limit 20 loop
                v_name := btrim(coalesce(r -> 'displayName' ->> 'text', ''));
                if v_name = '' or r -> 'location' -> 'latitude' is null or r -> 'location' -> 'longitude' is null
                   or lower(v_name) = any (v_seen) then continue; end if;
                v_seen := v_seen || lower(v_name);
                v_out := v_out || jsonb_build_array(jsonb_build_object('name', left(v_name, 120),
                    'lat', (r -> 'location' ->> 'latitude')::double precision,
                    'lng', (r -> 'location' ->> 'longitude')::double precision));
            end loop;
            v_any := true;
        exception when others then
            continue;
        end;
    end loop;
    if not v_any then return null; end if;
    return jsonb_build_object('places', v_out);
end;
$$;
revoke all on function private.places_fetch(double precision, double precision, integer, text) from public, anon, authenticated;

-- H-05.1: the server checked a zone's shape only for its numbers' range, so an outline with its latitude and longitude
-- swapped, one of no area, or one crossing itself reached every phone when saved by anything but this panel. The
-- panel's own rules (AdminZoneGeometry): every point inside the country's box, an area of a square metre at least, no
-- two edges that are not neighbours crossing.
create or replace function private.zone_geometry_ok(p_points jsonb, p_country text) returns boolean
language sql immutable set search_path = pg_catalog as $$
    with pts as (
        select (o - 1)::int as i, (e ->> 0)::float8 as lat, (e ->> 1)::float8 as lng
        from jsonb_array_elements(p_points) with ordinality as t(e, o)
    ), n as (select count(*)::int as n, avg(lat) as lat0 from pts),
    box as (
        select case upper(p_country) when 'SA' then 16.0 when 'JO' then 29.0 end as s,
               case upper(p_country) when 'SA' then 33.0 when 'JO' then 34.0 end as nn,
               34.0 as w,
               case upper(p_country) when 'SA' then 56.0 when 'JO' then 40.0 end as e
    ), seg as (
        -- Each edge in kilometres on a local flat projection, as the panel measures.
        select a.i,
               a.lng * 111.320 * cos(radians(n.lat0)) as x1, a.lat * 110.540 as y1,
               b.lng * 111.320 * cos(radians(n.lat0)) as x2, b.lat * 110.540 as y2
        from pts a cross join n join pts b on b.i = (a.i + 1) % n.n
    )
    select (select n from n) >= 3
       and (select bool_and(p.lat between b.s and b.nn and p.lng between b.w and b.e) from pts p cross join box b where b.s is not null)
       and abs((select sum(x1 * y2 - x2 * y1) from seg)) / 2 * 1000000 >= 1
       and not exists (
           select 1 from seg s1 join seg s2 on s2.i > s1.i + 1 and not (s1.i = 0 and s2.i = (select n from n) - 1)
           where greatest(s1.x1, s1.x2) >= least(s2.x1, s2.x2) and greatest(s2.x1, s2.x2) >= least(s1.x1, s1.x2)
             and greatest(s1.y1, s1.y2) >= least(s2.y1, s2.y2) and greatest(s2.y1, s2.y2) >= least(s1.y1, s1.y2)
             and sign((s1.x2 - s1.x1) * (s2.y1 - s1.y1) - (s1.y2 - s1.y1) * (s2.x1 - s1.x1))
               * sign((s1.x2 - s1.x1) * (s2.y2 - s1.y1) - (s1.y2 - s1.y1) * (s2.x2 - s1.x1)) < 0
             and sign((s2.x2 - s2.x1) * (s1.y1 - s2.y1) - (s2.y2 - s2.y1) * (s1.x1 - s2.x1))
               * sign((s2.x2 - s2.x1) * (s1.y2 - s2.y1) - (s2.y2 - s2.y1) * (s1.x2 - s2.x1)) < 0)
$$;
revoke all on function private.zone_geometry_ok(jsonb, text) from public, anon, authenticated;

-- Every save of a country's list goes through here (both admin_set_global_zones, the published panel's and this one's):
-- that country's zones are checked; limits and tabs saves change no shape and are not.
create or replace function private.save_zone_policy(p_value jsonb, p_action text, p_target text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_country text; z jsonb;
begin
    if p_action = 'set_global_zones' then
        v_country := split_part(coalesce(p_target, ''), ':', 1);
        for z in select * from jsonb_array_elements(coalesce(p_value -> 'countries' -> v_country -> 'zones', '[]'::jsonb)) loop
            if not private.zone_geometry_ok(z -> 'points', v_country) then
                raise exception 'zone_shape' using errcode = '22023', detail = left(coalesce(z ->> 'name', ''), 60);
            end if;
        end loop;
    end if;
    insert into public.app_config (key, value, updated_at) values ('zone_policy', p_value, now())
    on conflict (key) do update set value = excluded.value, updated_at = now();
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), p_action, p_target, p_value - 'countries');
    return private.zone_policy_row();
end $$;
revoke all on function private.save_zone_policy(jsonb, text, text) from public, anon, authenticated;

-- M-02: the server's fold missed what the phone's (DecisionEngine.fold) drops or joins: Persian digits, the invisible
-- direction and width marks a ride app writes into addresses, and the no-break and other Unicode spaces. The same
-- address then had another key here than the one the phone and the votes use.
create or replace function private.geocode_fold(p_text text) returns text
language sql immutable set search_path = pg_catalog as $$
    select btrim(regexp_replace(lower(
        regexp_replace(
            translate(coalesce(p_text, ''), '٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹أإآٱٲٳةىئیکؤ', '01234567890123456789اااااا' || 'هيييكو'),
            '[\u064B-\u0655\u0670\u0640\u0621\u200B-\u200F\u061C\u202A-\u202E\u2066-\u2069\uFEFF]', '', 'g')),
        '[\s\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]+', ' ', 'g'))
$$;
revoke all on function private.geocode_fold(text) from public, anon, authenticated;

-- M-03: the district placements (ds, since the phone counts them apart: audit 27 N-07) are read; every count is six
-- digits at most (a phone's ten-digit number ended the whole report «integer out of range») and bounded; a city id with
-- «-» is read whole; and the city is the driver's region report from the two days before, not any older one (a
-- driver who travelled was counted in the city he left).
create or replace function public.admin_place_lookup_report(p_days integer default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_days int := least(greatest(coalesce(p_days, 7), 1), 30);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    perform public.require_admin();
    return (
        with rows as materialized (
            select e.ingested_by driver, e.received_at,
                   least(coalesce(substring(e.detail from '(?:^|,)ex=([0-9]{1,6})(?:,|$)')::int, 0), 100000) ex,
                   least(coalesce(substring(e.detail from '(?:^|,)fz=([0-9]{1,6})(?:,|$)')::int, 0), 100000) fz,
                   least(coalesce(substring(e.detail from '(?:^|,)cd=([0-9]{1,6})(?:,|$)')::int, 0), 100000) cd,
                   least(coalesce(substring(e.detail from '(?:^|,)ds=([0-9]{1,6})(?:,|$)')::int, 0), 100000) ds,
                   least(coalesce(substring(e.detail from '(?:^|,)no=([0-9]{1,6})(?:,|$)')::int, 0), 100000) nf,
                   least(coalesce(substring(e.detail from '(?:^|,)t1=([0-9]{1,6})(?:,|$)')::int, 0), 100000) t1,
                   least(coalesce(substring(e.detail from '(?:^|,)t5=([0-9]{1,6})(?:,|$)')::int, 0), 100000) t5,
                   least(coalesce(substring(e.detail from '(?:^|,)t20=([0-9]{1,6})(?:,|$)')::int, 0), 100000) t20,
                   least(coalesce(substring(e.detail from '(?:^|,)tx=([0-9]{1,6})(?:,|$)')::int, 0), 100000) tx,
                   reg.city
            from public.offer_telemetry_events e
            left join lateral (
                select substring(r.detail from '(?:^|,)city=([a-z0-9_-]{1,40})(?:,|$)') city from public.offer_telemetry_events r
                where r.ingested_by = e.ingested_by and r.stage = 'DEVICE_INFO' and r.reason_code = 'region'
                  and r.received_at between e.received_at - interval '2 days' and e.received_at + interval '6 hours'
                order by r.received_at desc limit 1) reg on true
            where e.stage = 'DEVICE_INFO' and e.reason_code = 'place_lookup' and e.received_at >= v_since
              and e.ingested_by is not null and private.app_build_ran(e.app_version, e.received_at)),
        sums as (
            select coalesce(r.city, 'unknown') city, count(distinct r.driver) drivers,
                   sum(r.ex) ex, sum(r.fz) fz, sum(r.cd) cd, sum(r.ds) ds, sum(r.nf) nf,
                   sum(r.t1) t1, sum(r.t5) t5, sum(r.t20) t20, sum(r.tx) tx
            from rows r group by 1)
        select jsonb_build_object(
            'ok', true, 'days', v_days,
            'drivers', (select count(distinct driver) from rows),
            'total', jsonb_build_object('ex', coalesce(sum(s.ex), 0), 'fz', coalesce(sum(s.fz), 0), 'cd', coalesce(sum(s.cd), 0),
                'ds', coalesce(sum(s.ds), 0), 'no', coalesce(sum(s.nf), 0), 't1', coalesce(sum(s.t1), 0), 't5', coalesce(sum(s.t5), 0),
                't20', coalesce(sum(s.t20), 0), 'tx', coalesce(sum(s.tx), 0)),
            'cities', coalesce(jsonb_agg(jsonb_build_object('city', s.city, 'drivers', s.drivers, 'ex', s.ex, 'fz', s.fz, 'cd', s.cd,
                'ds', s.ds, 'no', s.nf, 't1', s.t1, 't5', s.t5, 't20', s.t20, 'tx', s.tx)
                order by (s.ex + s.fz + s.cd + s.ds + s.nf) desc), '[]'::jsonb))
        from sums s);
end $$;
revoke all on function public.admin_place_lookup_report(integer) from public, anon;
grant execute on function public.admin_place_lookup_report(integer) to authenticated;

-- M-04.4: the phones' shared addresses (0120) had no switch the panel could reach: a poisoned or wrong batch could be
-- stopped only by SQL. Read (no argument) or set; the set is audited. The answer carries the counts by source and the
-- addresses the votes disagree on (admin_geocode_audit, 0139), so the panel shows what it is switching.
create or replace function public.admin_geocode_share(p_enabled boolean default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_on boolean;
begin
    perform public.require_admin();
    if p_enabled is not null then
        insert into public.app_config (key, value, updated_at) values ('geocode_share', to_jsonb(p_enabled), now())
        on conflict (key) do update set value = excluded.value, updated_at = now();
        insert into public.audit_log (actor, action, target, detail)
        values (auth.uid(), 'set_geocode_share', 'geocode_share', jsonb_build_object('enabled', p_enabled));
    end if;
    v_on := private.geocode_share_setting('geocode_share', 1) <> 0;
    return public.admin_geocode_audit(20) || jsonb_build_object('enabled', v_on,
        'votes', (select count(*) from private.geocode_contributions));
end $$;
revoke all on function public.admin_geocode_share(boolean) from public, anon;
grant execute on function public.admin_geocode_share(boolean) to authenticated;

-- M-07: the seeded Saudi list (0028, 0072) gave fifteen places a city 42 to 325 km away (each zone took the nearest city
-- pack: the drivers of Najran saw Wadi al-Dawasir's airport and nobody in Al-Ula saw his own), and the Dhahran US
-- consulate twice under two names. The fifteen are country-wide (no city, 0022), as the file now has them (docs/default-zones-sa.json,
-- the same 40 km rule build_government_zones.py places a zone by); the second consulate goes. Only those names, only
-- while they still carry the city they were seeded with or are there at all; a list the administration changed keeps
-- its changes. The drivers' switches follow each place's id, which none of this touches.
do $$
declare v_row jsonb := private.zone_policy_row(); v_zones jsonb; v_new jsonb;
begin
    v_zones := v_row -> 'countries' -> 'SA' -> 'zones';
    if v_zones is null or jsonb_typeof(v_zones) <> 'array' then return; end if;
    select coalesce(jsonb_agg(case when z ->> 'name' = any (array['مطار الملك سلمان المحلي', 'مطار العلا الدولي', 'مطار وادي الدواسر', 'مطار طريف', 'مطار خليج نيوم', 'مطار بيشة المحلي', 'مطار الوجه المحلي', 'مطار القريات', 'مطار البحر الأحمر', 'مطار رفحاء', 'مطار شرورة المحلي', 'مركز تفتيش عيبان', 'نقطة تفتيش ام الجماجم', 'تفتيش محافظة المجاردة', 'تفتيش محافظة العرضيات']) then z - 'city' else z end
                              order by o), '[]'::jsonb)
      into v_new
    from jsonb_array_elements(v_zones) with ordinality as t(z, o)
    where not (z ->> 'name' = any (array['القنصلية العامة للولايات المتحدة في الظهران']));
    if v_new = v_zones then return; end if;
    v_row := jsonb_set(v_row, '{countries,SA,zones}', v_new);
    v_row := jsonb_set(v_row, '{version}', to_jsonb((v_row ->> 'version')::int + 1));
    insert into public.app_config (key, value, updated_at) values ('zone_policy', v_row, now())
    on conflict (key) do update set value = excluded.value, updated_at = now();
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'set_global_zones', 'SA:audit29', jsonb_build_object('country_wide', 15, 'removed', 1));
end $$;

-- F-03: a city crosses the 0.5-degree cells the votes are kept by (Riyadh four of them): two drivers placing the same
-- address on either side of a line never agreed, though their points were metres apart. A vote now meets the others
-- of the same address in every cell, the agreement distance decides as before; the shared point is still written under
-- the voter's cell, and the read (geocode_resolve) already takes an entry of a neighbouring cell within a degree.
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
    where c.key like private.like_literal(v_key) || '@%' and c.driver_id <> v_uid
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
        select distinct on (c.driver_id) c.driver_id, c.created_at from private.geocode_contributions c where c.key like private.like_literal(v_key) || '@%'
          and sqrt(power((c.lat - v_mid_lat) * 110540.0, 2) + power((c.lng - v_mid_lng) * 111320.0 * cos(radians(v_mid_lat)), 2)) <= v_agree)
    select count(*) into v_new_votes from near n
    where not exists (select 1 from near m where (m.created_at, m.driver_id) < (n.created_at, n.driver_id)
                      and private.referral_same_person(m.driver_id, n.driver_id) is not null);
    with near as (
        select distinct on (c.driver_id) c.driver_id, c.created_at from private.geocode_contributions c where c.key like private.like_literal(v_key) || '@%'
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

-- D-04: p_key is kept only for the published phones that send it; the key is always folded from p_text here.
comment on function public.geocode_resolve(text, text, double precision, double precision) is
    'p_key is ignored (kept for the published phones that send it); the cache key is private.geocode_fold(p_text).';
