-- Gemini 279 #208 (audit 21 HIGH-04): a ride-app profile reaches every phone, and each publish overwrote the one before
-- it, so a wrong one had no quick way back. Every publish now keeps the profile it replaces (the last 20 per profile),
-- and admin_profile_previous gives the one before the published version; the panel loads it into the editor with the
-- next version number, and it is published through the same checks and confirmation as any other.

create table if not exists private.ride_profile_history (
    id        bigint generated always as identity primary key,
    profile   text not null,
    version   integer not null,
    body      jsonb not null,
    enabled   boolean not null,
    saved_at  timestamptz not null default now(),
    unique (profile, version)
);
alter table private.ride_profile_history enable row level security;
revoke all on private.ride_profile_history from public, anon, authenticated;

create or replace function public.admin_upsert_profile(p_body jsonb, p_enabled boolean default true) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_id           text;
    v_version_text text;
    v_version      integer;
    v_current      public.ride_profiles;
begin
    perform public.require_admin();
    if p_body is null or jsonb_typeof(p_body) <> 'object'
       or octet_length(p_body::text) > 600000
       or coalesce(jsonb_typeof(p_body -> 'id'), '') <> 'string'
       or coalesce(jsonb_typeof(p_body -> 'version'), '') <> 'number'
       or coalesce(jsonb_typeof(p_body -> 'packages'), '') <> 'array'
       or coalesce(jsonb_typeof(p_body -> 'acceptLabels'), '') <> 'array'
       or coalesce(jsonb_typeof(p_body -> 'currencyTokens'), '') <> 'array'
       or p_enabled is null then
        raise exception 'bad_profile' using errcode = '22023';
    end if;

    v_id := p_body ->> 'id';
    v_version_text := p_body ->> 'version';
    if char_length(v_id) not between 2 and 32 or v_id !~ '^[a-z0-9_]{2,32}$'
       or v_version_text !~ '^[1-9][0-9]{0,9}$'
       or v_version_text::numeric > 2147483647 then
        raise exception 'bad_profile' using errcode = '22023';
    end if;
    v_version := v_version_text::integer;

    -- Serialise writers for this profile, including the first insert, so two
    -- administrators cannot publish different bodies at the same version.
    perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(v_id, 0));
    select * into v_current from public.ride_profiles where id = v_id for update;
    if v_current.version is not null and v_version <= v_current.version then
        raise exception 'version_must_increase' using errcode = '22023';
    end if;
    -- The profile replaced is kept, 20 per profile.
    if v_current.version is not null then
        insert into private.ride_profile_history (profile, version, body, enabled)
        values (v_id, v_current.version, v_current.body, v_current.enabled)
        on conflict (profile, version) do nothing;
        delete from private.ride_profile_history h where h.profile = v_id and h.id not in
            (select k.id from private.ride_profile_history k where k.profile = v_id order by k.version desc limit 20);
    end if;

    insert into public.ride_profiles (id, body, version, enabled, updated_at)
    values (v_id, p_body, v_version, p_enabled, now())
    on conflict (id) do update
    set body = excluded.body, version = excluded.version, enabled = excluded.enabled, updated_at = now();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'upsert_profile', v_id, jsonb_build_object('version', v_version));
end $$;

-- The profile before the published one: its version, body and switch, or null when none was kept.
create or replace function public.admin_profile_previous(p_id text) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v jsonb;
begin
    perform public.require_admin();
    select jsonb_build_object('version', h.version, 'body', h.body, 'enabled', h.enabled, 'saved_at', h.saved_at) into v
    from private.ride_profile_history h where h.profile = p_id order by h.version desc limit 1;
    return v;
end $$;
revoke all on function public.admin_profile_previous(text) from public, anon;
grant execute on function public.admin_profile_previous(text) to authenticated;
