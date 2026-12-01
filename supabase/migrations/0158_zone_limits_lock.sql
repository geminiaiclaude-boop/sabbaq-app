-- Audit 29 D-05: the two-argument admin_set_zone_limits (kept open for the published embedded panel, 0143) read the zone
-- policy without locking it, so two administrators saving at once could lose one's change. The same body, the policy row
-- locked first, as the three-argument form (0115) and every other zone writer do.
create or replace function public.admin_set_zone_limits(p_default_max integer, p_proximity_km numeric) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_default_max is null or p_default_max not between 0 and 100
        or p_proximity_km is null or p_proximity_km not between 0 and 1000 then
        raise exception 'invalid_limits' using errcode = '22023';
    end if;
    perform 1 from public.app_config where key = 'zone_policy' for update;
    v_row := private.zone_policy_row() || jsonb_build_object('default_max_zones', p_default_max, 'proximity_km', p_proximity_km);
    return private.save_zone_policy(v_row, 'set_zone_limits', p_default_max || ':' || p_proximity_km);
end $$;
