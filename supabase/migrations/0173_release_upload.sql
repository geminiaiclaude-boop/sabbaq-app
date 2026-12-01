-- Owner 2026-12-01: a release APK reaches the public «releases» bucket through the release-upload function, as the city
-- maps do (0166): no browser and no service key on a person's machine. The server keeps only the SHA-256 of the
-- uploader's token; the function writes only a new «sabbaq-<versionName>.apk» and never replaces one.
create table if not exists private.release_upload_key (
    id boolean primary key default true check (id),
    digest text not null check (digest ~ '^[0-9a-f]{64}$')
);
alter table private.release_upload_key enable row level security;
revoke all on private.release_upload_key from public, anon, authenticated;

create or replace function public.release_upload_authorized(p_digest text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_digest ~ '^[0-9a-f]{64}$' and exists (select 1 from private.release_upload_key k where k.digest = p_digest), false)
$$;
revoke all on function public.release_upload_authorized(text) from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.release_upload_authorized(text) to service_role';
    end if;
end $$;
