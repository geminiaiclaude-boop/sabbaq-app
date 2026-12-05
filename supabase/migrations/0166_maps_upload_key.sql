-- The city maps reach the public «maps» bucket through the maps-upload function (owner 2026-12-01: the dashboard upload
-- needed the browser, and the monthly refresh the service key on a person's machine). The server keeps only the SHA-256
-- of the uploader's token, as for ops-health (0164); the function writes only map files under a country's folder.
create table if not exists private.maps_upload_key (
    id boolean primary key default true check (id),
    digest text not null check (digest ~ '^[0-9a-f]{64}$')
);
alter table private.maps_upload_key enable row level security;
revoke all on private.maps_upload_key from public, anon, authenticated;

create or replace function public.maps_upload_authorized(p_digest text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_digest ~ '^[0-9a-f]{64}$' and exists (select 1 from private.maps_upload_key k where k.digest = p_digest), false)
$$;
revoke all on function public.maps_upload_authorized(text) from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.maps_upload_authorized(text) to service_role';
    end if;
end $$;
