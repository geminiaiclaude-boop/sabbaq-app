-- Security review of 0162: the merged report wrote a «still there» vote without vote_road_alert's checks, so a driver
-- outside the city could keep its alerts alive and a «gone» could be turned over. The merge now votes only as a vote
-- would count, and never changes a vote already given; otherwise it returns the existing alert untouched.
create or replace function public.create_road_alert(p_category text, p_lat double precision, p_lng double precision,
                                                   p_place_name text, p_note text, p_city text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := private.road_alerts_caller();
    v_today integer;
    v_alert public.road_alerts;
    -- Reports of the same kind this close are one checkpoint (audit 31-10); 0 turns the merge off, from app_config.
    v_merge_m double precision := greatest(0, least(2000, coalesce((select (value ->> 'merge_m')::double precision
        from public.app_config where key = 'road_alerts'), 250)));
    v_old text;
begin
    if p_category not in ('police', 'checkpoint') then raise exception 'invalid_category' using errcode = '22023'; end if;
    if p_lat is null or p_lng is null or p_lat not between -90 and 90 or p_lng not between -180 and 180 then
        raise exception 'invalid_point' using errcode = '22023';
    end if;
    if p_city is null or p_city !~ '^[a-z0-9_-]{1,40}$' then raise exception 'invalid_city' using errcode = '22023'; end if;
    -- An abuse cap, not a quota a driver meets in a shift: 20 reports a day.
    perform pg_advisory_xact_lock(hashtext('road_alert_create:' || v_uid::text));
    select count(*) into v_today from public.road_alerts where reporter_id = v_uid and created_at > now() - interval '1 day';
    if v_today >= 20 then raise exception 'daily_cap' using errcode = '54000'; end if;
    -- A second report of the same checkpoint is the reporter's «still there» on the first: no second pin, no second
    -- wake-up for the city, and the report lives on as a vote would keep it.
    select * into v_alert from public.road_alerts a
     where a.city = p_city and a.category = p_category and a.status = 'active' and a.expires_at > now() and v_merge_m > 0
       and sqrt(power((a.lat - p_lat) * 110540.0, 2) + power((a.lng - p_lng) * 111320.0 * cos(radians(p_lat)), 2)) <= v_merge_m
     order by a.created_at desc limit 1 for update;
    if found then
        -- Only as vote_road_alert lets a vote count (security review of 0162): a driver of the alert's own city since
        -- before it, with no vote of theirs yet (a «gone» already given is never turned into «still there» here).
        select vote into v_old from private.road_alert_votes where alert_id = v_alert.id and driver_id = v_uid;
        if v_alert.reporter_id <> v_uid and v_old is null
           and exists (select 1 from private.road_alert_listeners l where l.driver_id = v_uid and l.city = v_alert.city and l.active
                       and l.updated_at > now() - interval '7 days' and l.city_since <= v_alert.created_at) then
            insert into private.road_alert_votes (alert_id, driver_id, vote) values (v_alert.id, v_uid, 'still_there')
            on conflict (alert_id, driver_id) do nothing;
            update public.road_alerts a set
                still_there_count = (select count(*) from private.road_alert_votes v where v.alert_id = a.id and v.vote = 'still_there'),
                gone_count = (select count(*) from private.road_alert_votes v where v.alert_id = a.id and v.vote = 'gone'),
                expires_at = case when v_old is null then greatest(a.expires_at, now() + private.road_alerts_ttl()) else a.expires_at end
             where a.id = v_alert.id returning * into v_alert;
        end if;
        return private.road_alert_json(v_alert, v_uid) || jsonb_build_object('merged', true);
    end if;
    insert into public.road_alerts (reporter_id, city, category, lat, lng, place_name, note, expires_at)
    values (v_uid, p_city, p_category, p_lat, p_lng, nullif(left(btrim(coalesce(p_place_name, '')), 80), ''),
            nullif(left(btrim(coalesce(p_note, '')), 140), ''), now() + private.road_alerts_ttl())
    returning * into v_alert;
    -- One wake-up for each listener in the city (not the reporter); the phone fetches and alerts within its own distance.
    insert into public.push_queue (driver_id, reason)
    select l.driver_id, 'road_alert' from private.road_alert_listeners l
     where l.city = p_city and l.active and l.driver_id <> v_uid and l.updated_at > now() - interval '7 days';
    perform private.push_kick();
    return private.road_alert_json(v_alert, v_uid);
end $$;
revoke all on function public.create_road_alert(text, double precision, double precision, text, text, text) from public, anon;
grant execute on function public.create_road_alert(text, double precision, double precision, text, text, text) to authenticated;
