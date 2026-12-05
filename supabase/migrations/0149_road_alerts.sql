-- Audit report 31-10: road alerts between drivers, as the reference app has them (owner, 2026-11-30): two kinds,
-- «police» and «checkpoint»; «still there» / «gone» votes; each driver picks the distance they are alerted within.
-- Beyond the reference (owner's choice the same day): a report reaches only the drivers who turned alerts on in the
-- same city (the reference woke every phone in the country), and the lifetime is the administration's setting.
--
-- Lifetime: a report lives road_alerts.ttl_minutes (the administration's, 60 to start); each «still there» starts the
-- lifetime again from that moment; «gone» from two different drivers closes it. A reporter removes their own report.
-- Nothing here is read by the engine: alerts never change what Sabbaq accepts.

insert into public.app_config (key, value)
values ('road_alerts', '{"enabled": true, "ttl_minutes": 60}'::jsonb)
on conflict (key) do nothing;

create table if not exists public.road_alerts (
    id               uuid primary key default gen_random_uuid(),
    reporter_id      uuid not null references public.drivers (id) on delete cascade,
    city             text not null check (city ~ '^[a-z0-9_-]{1,40}$'),
    category         text not null check (category in ('police', 'checkpoint')),
    lat              double precision not null check (lat between -90 and 90),
    lng              double precision not null check (lng between -180 and 180),
    place_name       text check (char_length(place_name) <= 80),
    note             text check (char_length(note) <= 140),
    still_there_count integer not null default 0,
    gone_count       integer not null default 0,
    status           text not null default 'active' check (status in ('active', 'cleared', 'removed_by_reporter', 'removed_by_admin')),
    created_at       timestamptz not null default now(),
    expires_at       timestamptz not null
);
create index if not exists road_alerts_city_active_idx on public.road_alerts (city, expires_at) where status = 'active';
create index if not exists road_alerts_reporter_idx on public.road_alerts (reporter_id, created_at desc);
alter table public.road_alerts enable row level security;
revoke all on public.road_alerts from public, anon, authenticated;

create table if not exists private.road_alert_votes (
    alert_id  uuid not null references public.road_alerts (id) on delete cascade,
    driver_id uuid not null references public.drivers (id) on delete cascade,
    vote      text not null check (vote in ('still_there', 'gone')),
    at        timestamptz not null default now(),
    primary key (alert_id, driver_id)
);
revoke all on private.road_alert_votes from public, anon, authenticated;

-- The drivers who want alerts, by the city their phone is in (the phone tells it when alerts are on, or the city changes).
create table if not exists private.road_alert_listeners (
    driver_id  uuid primary key references public.drivers (id) on delete cascade,
    city       text not null check (city ~ '^[a-z0-9_-]{1,40}$'),
    -- Since when this driver listens in this city: a vote counts only for a report made after it (security review).
    city_since timestamptz not null default now(),
    -- Alerts off keeps the row (and its city's time): switching off and on again is no way around the hourly limit.
    active     boolean not null default true,
    updated_at timestamptz not null default now()
);
create index if not exists road_alert_listeners_city_idx on private.road_alert_listeners (city, updated_at);
revoke all on private.road_alert_listeners from public, anon, authenticated;

-- Who may use the alerts: as the reference, an active trial or subscription; never a blocked account.
create or replace function private.road_alerts_caller() returns uuid
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid();
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'not_eligible' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        raise exception 'not_eligible' using errcode = '42501';
    end if;
    if coalesce((select (value ->> 'enabled')::boolean from public.app_config where key = 'road_alerts'), false) is not true then
        raise exception 'road_alerts_off' using errcode = '42501';
    end if;
    return v_uid;
end $$;
revoke all on function private.road_alerts_caller() from public, anon, authenticated;

create or replace function private.road_alerts_ttl() returns interval
language sql stable set search_path = pg_catalog, public as $$
    select make_interval(mins => greatest(5, least(1440, coalesce((select (value ->> 'ttl_minutes')::integer
        from public.app_config where key = 'road_alerts'), 60))));
$$;
revoke all on function private.road_alerts_ttl() from public, anon, authenticated;

create or replace function private.road_alert_json(a public.road_alerts, p_uid uuid) returns jsonb
language sql stable set search_path = pg_catalog, public as $$
    select jsonb_build_object('id', a.id, 'category', a.category, 'lat', a.lat, 'lng', a.lng, 'place_name', a.place_name,
        'note', a.note, 'still_there_count', a.still_there_count, 'gone_count', a.gone_count, 'status', a.status,
        'created_at', a.created_at, 'expires_at', a.expires_at, 'mine', a.reporter_id = p_uid,
        'my_vote', (select v.vote from private.road_alert_votes v where v.alert_id = a.id and v.driver_id = p_uid));
$$;
revoke all on function private.road_alert_json(public.road_alerts, uuid) from public, anon, authenticated;

-- Alerts on: the phone says its city; off: it leaves the list. Read every time the phone asks for alerts too.
create or replace function public.road_alerts_listen(p_city text, p_on boolean) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := private.road_alerts_caller();
begin
    if not coalesce(p_on, false) then
        update private.road_alert_listeners set active = false, updated_at = now() where driver_id = v_uid;
        return jsonb_build_object('ok', true);
    end if;
    if p_city is null or p_city !~ '^[a-z0-9_-]{1,40}$' then raise exception 'invalid_city' using errcode = '22023'; end if;
    -- The city is the phone's to say, so changing it is slowed: once an hour at most (a driver changes city rarely), and
    -- a vote counts only on reports made after the driver listened there (vote_road_alert).
    if exists (select 1 from private.road_alert_listeners where driver_id = v_uid and city <> p_city
               and city_since > now() - interval '1 hour') then
        return jsonb_build_object('ok', false, 'error', 'city_change_too_soon');
    end if;
    insert into private.road_alert_listeners (driver_id, city) values (v_uid, p_city)
    on conflict (driver_id) do update set
        city_since = case when private.road_alert_listeners.city = excluded.city then private.road_alert_listeners.city_since else now() end,
        city = excluded.city, active = true, updated_at = now();
    return jsonb_build_object('ok', true);
end $$;

create or replace function public.create_road_alert(p_category text, p_lat double precision, p_lng double precision,
                                                   p_place_name text, p_note text, p_city text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := private.road_alerts_caller();
    v_today integer;
    v_alert public.road_alerts;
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

create or replace function public.list_active_road_alerts(p_city text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := private.road_alerts_caller();
begin
    if p_city is null or p_city !~ '^[a-z0-9_-]{1,40}$' then raise exception 'invalid_city' using errcode = '22023'; end if;
    return coalesce((select jsonb_agg(private.road_alert_json(a, v_uid) order by a.created_at desc)
                       from (select * from public.road_alerts where city = p_city and status = 'active' and expires_at > now()
                              order by created_at desc limit 200) a), '[]'::jsonb);
end $$;

create or replace function public.list_my_road_alerts() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := private.road_alerts_caller();
begin
    return coalesce((select jsonb_agg(private.road_alert_json(a, v_uid) order by a.created_at desc)
                       from (select * from public.road_alerts where reporter_id = v_uid order by created_at desc limit 50) a), '[]'::jsonb);
end $$;

create or replace function public.delete_my_road_alert(p_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := private.road_alerts_caller();
begin
    update public.road_alerts set status = 'removed_by_reporter' where id = p_id and reporter_id = v_uid and status = 'active';
    return jsonb_build_object('ok', found);
end $$;

create or replace function public.vote_road_alert(p_id uuid, p_vote text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := private.road_alerts_caller();
    v_alert public.road_alerts;
    v_old text;
begin
    if p_vote not in ('still_there', 'gone') then raise exception 'invalid_vote' using errcode = '22023'; end if;
    select * into v_alert from public.road_alerts where id = p_id for update;
    if not found or v_alert.status <> 'active' or v_alert.expires_at <= now() then raise exception 'not_active' using errcode = '22023'; end if;
    if v_alert.reporter_id = v_uid then raise exception 'own_alert' using errcode = '22023'; end if;
    -- Only a driver of the alert's own city votes on it (security review of 0149): someone elsewhere cannot keep a
    -- report alive or close it.
    if not exists (select 1 from private.road_alert_listeners l where l.driver_id = v_uid and l.city = v_alert.city and l.active
                   and l.updated_at > now() - interval '7 days' and l.city_since <= v_alert.created_at) then
        raise exception 'not_in_city' using errcode = '42501';
    end if;
    select vote into v_old from private.road_alert_votes where alert_id = p_id and driver_id = v_uid;
    if v_old is not distinct from p_vote then return private.road_alert_json(v_alert, v_uid); end if;
    insert into private.road_alert_votes (alert_id, driver_id, vote) values (p_id, v_uid, p_vote)
    on conflict (alert_id, driver_id) do update set vote = excluded.vote, at = now();
    update public.road_alerts a set
        still_there_count = (select count(*) from private.road_alert_votes v where v.alert_id = a.id and v.vote = 'still_there'),
        gone_count = (select count(*) from private.road_alert_votes v where v.alert_id = a.id and v.vote = 'gone'),
        -- A driver extends a report once: only their first vote on it, so one account cannot keep a report alive alone.
        expires_at = case when p_vote = 'still_there' and v_old is null then greatest(a.expires_at, now() + private.road_alerts_ttl()) else a.expires_at end
     where a.id = p_id returning * into v_alert;
    if v_alert.gone_count >= 2 then
        update public.road_alerts set status = 'cleared' where id = p_id returning * into v_alert;
    end if;
    return private.road_alert_json(v_alert, v_uid);
end $$;

-- The administration: the switch and lifetime, the active list, and removing a report.
create or replace function public.admin_road_alerts(p_city text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'settings', coalesce((select value from public.app_config where key = 'road_alerts'), '{}'::jsonb),
        'listeners', (select count(*) from private.road_alert_listeners where active and updated_at > now() - interval '7 days'),
        'alerts', coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'city', a.city, 'category', a.category, 'lat', a.lat,
                    'lng', a.lng, 'place_name', a.place_name, 'note', a.note, 'still_there_count', a.still_there_count,
                    'gone_count', a.gone_count, 'status', a.status, 'created_at', a.created_at, 'expires_at', a.expires_at,
                    'reporter', a.reporter_id) order by a.created_at desc)
                from (select * from public.road_alerts where (p_city is null or city = p_city)
                       order by created_at desc limit 300) a), '[]'::jsonb));
end $$;

create or replace function public.admin_set_road_alerts(p_enabled boolean, p_ttl_minutes integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_value jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_enabled is null or p_ttl_minutes is null or p_ttl_minutes not between 5 and 1440 then
        raise exception 'invalid_settings' using errcode = '22023';
    end if;
    v_value := jsonb_build_object('enabled', p_enabled, 'ttl_minutes', p_ttl_minutes);
    insert into public.app_config (key, value) values ('road_alerts', v_value)
    on conflict (key) do update set value = excluded.value;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'set_road_alerts', 'road_alerts', v_value);
    return v_value;
end $$;

create or replace function public.admin_remove_road_alert(p_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    update public.road_alerts set status = 'removed_by_admin' where id = p_id and status = 'active';
    if found then
        insert into public.audit_log (actor, action, target) values (auth.uid(), 'remove_road_alert', p_id::text);
    end if;
    return jsonb_build_object('ok', found);
end $$;

-- Closed and expired reports go after 30 days (the reporter's own list shows the last 50).
create or replace function private.road_alerts_purge() returns void
language sql security definer set search_path = pg_catalog, public as $$
    delete from public.road_alerts where created_at < now() - interval '30 days';
    delete from private.road_alert_listeners where updated_at < now() - interval '30 days';
$$;
revoke all on function private.road_alerts_purge() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'road_alerts_purge';
        perform cron.schedule('road_alerts_purge', '41 3 * * *', 'select private.road_alerts_purge()');
    end if;
end $$;

do $$
declare f text;
begin
    foreach f in array array[
        'public.road_alerts_listen(text, boolean)',
        'public.create_road_alert(text, double precision, double precision, text, text, text)',
        'public.list_active_road_alerts(text)', 'public.list_my_road_alerts()', 'public.delete_my_road_alert(uuid)',
        'public.vote_road_alert(uuid, text)', 'public.admin_road_alerts(text)', 'public.admin_set_road_alerts(boolean, integer)',
        'public.admin_remove_road_alert(uuid)'] loop
        execute format('revoke all on function %s from public, anon', f);
        execute format('grant execute on function %s to authenticated', f);
    end loop;
end $$;

-- Row level security on every private table (the project's rule, block_account_test): no policy, so only the
-- functions that own them read or write them.
alter table private.road_alert_votes enable row level security;
alter table private.road_alert_listeners enable row level security;
