-- Default destination exclusions by city and category (owner, 2026-11-02).
--
-- A shared zone may name its city (the id of the city map pack, e.g. "riyadh", lowercase letters,
-- digits, "_" or "-", 1-40 characters) and its category (airport, hospital, embassy, government,
-- other). A zone without a city applies to the whole country. Each phone keeps only its own city's
-- zones and the country-wide ones; the driver's location never leaves the phone for this.
-- A country may now hold 500 zones (one list for every city), each still 3-100 points.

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
            or (z ? 'category' and (jsonb_typeof(z -> 'category') <> 'string'
                or (z ->> 'category') not in ('airport', 'hospital', 'embassy', 'government', 'other')))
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
