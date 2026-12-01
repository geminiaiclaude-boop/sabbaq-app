-- Audit 13 §8.8: ops-health needed a secret pasted into the Edge settings. The server keeps only the SHA-256 of the
-- outside checker's token (as private.push_secret keeps push-send's): the function asks it here, so no person copies
-- the token anywhere. The digest is written by the operator with the owner's word (2026-12-01), never by a driver.
create table if not exists private.ops_health_key (
    id boolean primary key default true check (id),
    digest text not null check (digest ~ '^[0-9a-f]{64}$')
);
alter table private.ops_health_key enable row level security;
revoke all on private.ops_health_key from public, anon, authenticated;

create or replace function public.ops_health_authorized(p_digest text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_digest ~ '^[0-9a-f]{64}$' and exists (select 1 from private.ops_health_key k where k.digest = p_digest), false)
$$;
revoke all on function public.ops_health_authorized(text) from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.ops_health_authorized(text) to service_role';
    end if;
end $$;
