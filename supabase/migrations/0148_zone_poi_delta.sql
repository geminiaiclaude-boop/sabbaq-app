-- Audit report 31-09: the shared address memory near the driver's zones, fetched to the phone.
--
-- geocode_resolve answers one address at a time, online, when an offer shows it. The places the fleet already agreed
-- on (0120: a second phone in the same spot) and the paid answers near the driver's active zones are fetched ahead,
-- into the phone's own cache, so the zone stage places those destinations offline and at once. Only what
-- geocode_resolve itself would serve, inside the box the phone asks for, changed since the phone's last fetch.

alter table public.geocode_cache add column if not exists updated_at timestamptz not null default now();
update public.geocode_cache set updated_at = created_at where updated_at > created_at;

-- A moved point (the majority of phones, 0129) counts as changed, so a phone that fetched the old one gets the new one.
create or replace function private.geocode_cache_touch() returns trigger
language plpgsql set search_path = pg_catalog, public as $$
begin
    if new.points is distinct from old.points then new.updated_at := now(); end if;
    return new;
end $$;
drop trigger if exists geocode_cache_touch on public.geocode_cache;
create trigger geocode_cache_touch before update on public.geocode_cache
    for each row execute function private.geocode_cache_touch();

create index if not exists geocode_cache_updated_idx on public.geocode_cache (updated_at);

create or replace function public.fetch_zone_poi_delta(p_min_lat double precision, p_min_lng double precision,
                                                       p_max_lat double precision, p_max_lng double precision,
                                                       p_since timestamptz default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_rows jsonb;
    v_count integer;
    v_until timestamptz;
    v_limit constant integer := 2000;
begin
    -- The same accounts geocode_resolve serves.
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'not_eligible' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        raise exception 'not_eligible' using errcode = '42501';
    end if;
    -- One city's box at most: three degrees each way (Riyadh's zones fit in one).
    if p_min_lat is null or p_min_lng is null or p_max_lat is null or p_max_lng is null
       or p_min_lat not between -90 and 90 or p_max_lat not between -90 and 90
       or p_min_lng not between -180 and 180 or p_max_lng not between -180 and 180
       or p_max_lat < p_min_lat or p_max_lng < p_min_lng
       or p_max_lat - p_min_lat > 3 or p_max_lng - p_min_lng > 3 then
        raise exception 'invalid_bounds' using errcode = '22023';
    end if;

    select coalesce(jsonb_agg(jsonb_build_object('key', split_part(r.key, '@', 1), 'points', r.points) order by r.updated_at), '[]'::jsonb),
           count(*), max(r.updated_at)
      into v_rows, v_count, v_until
      from (select c.key, c.points, c.updated_at
              from public.geocode_cache c
             where (p_since is null or c.updated_at > p_since)
               and jsonb_typeof(c.points) = 'array'
               and exists (select 1 from jsonb_array_elements(c.points) pt
                            where jsonb_typeof(pt -> 'lat') = 'number' and jsonb_typeof(pt -> 'lng') = 'number'
                              and (pt ->> 'lat')::double precision between p_min_lat and p_max_lat
                              and (pt ->> 'lng')::double precision between p_min_lng and p_max_lng)
             order by c.updated_at
             limit v_limit) r;

    -- «until» is the next «since»: the newest row sent, or the caller's own when nothing changed.
    return jsonb_build_object('places', v_rows, 'until', coalesce(v_until, p_since), 'more', v_count >= v_limit);
end;
$$;
revoke all on function public.fetch_zone_poi_delta(double precision, double precision, double precision, double precision, timestamptz) from public, anon;
grant execute on function public.fetch_zone_poi_delta(double precision, double precision, double precision, double precision, timestamptz) to authenticated;
