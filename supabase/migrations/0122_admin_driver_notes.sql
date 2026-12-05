-- 0122 (owner, 2026-11-22: «ماذا ينقص لوحة الإدارة»): the administration's own notes on a driver. What one
-- administrator learned or told a driver (a call, a promise, a device quirk) lived nowhere, so the next one asked
-- again. A note is text an administrator writes on the driver's page, with its author and time, seen by every
-- administrator and never by the driver. Notes go with the account (on delete cascade); the audit log records that a
-- note was added or removed, never its text. Nothing on the phone changes.

create table if not exists private.driver_admin_notes (
    id         bigint generated always as identity primary key,
    driver_id  uuid not null references auth.users (id) on delete cascade,
    author     uuid references auth.users (id) on delete set null,
    body       text not null check (char_length(btrim(body)) between 1 and 1000),
    created_at timestamptz not null default now()
);
alter table private.driver_admin_notes enable row level security;
revoke all on private.driver_admin_notes from public, anon, authenticated;
create index if not exists driver_admin_notes_driver on private.driver_admin_notes (driver_id, created_at desc);

create or replace function private.driver_notes_of(p_driver uuid) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(jsonb_agg(jsonb_build_object(
        'id', n.id, 'body', n.body, 'at', n.created_at, 'author_id', n.author,
        'author', coalesce(nullif(btrim(d.full_name), ''), u.email)) order by n.created_at desc, n.id desc), '[]'::jsonb)
    from (select * from private.driver_admin_notes where driver_id = p_driver order by created_at desc, id desc limit 200) n
    left join public.drivers d on d.id = n.author
    left join auth.users u on u.id = n.author
$$;
revoke all on function private.driver_notes_of(uuid) from public, anon, authenticated;

create or replace function public.admin_driver_notes(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return private.driver_notes_of(p_driver);
end $$;
revoke all on function public.admin_driver_notes(uuid) from public, anon;
grant execute on function public.admin_driver_notes(uuid) to authenticated;

create or replace function public.admin_add_driver_note(p_driver uuid, p_body text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_body is null or char_length(btrim(p_body)) not between 1 and 1000 then
        raise exception 'invalid_note' using errcode = '22023';
    end if;
    if not exists (select 1 from auth.users where id = p_driver) then raise exception 'no_driver' using errcode = 'P0002'; end if;
    insert into private.driver_admin_notes (driver_id, author, body) values (p_driver, auth.uid(), btrim(p_body));
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'driver_note_add', p_driver::text, jsonb_build_object('length', char_length(btrim(p_body))));
    return private.driver_notes_of(p_driver);
end $$;
revoke all on function public.admin_add_driver_note(uuid, text) from public, anon;
grant execute on function public.admin_add_driver_note(uuid, text) to authenticated;

create or replace function public.admin_delete_driver_note(p_id bigint) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_driver uuid;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    delete from private.driver_admin_notes where id = p_id returning driver_id into v_driver;
    if v_driver is null then raise exception 'not_found' using errcode = 'P0002'; end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'driver_note_delete', v_driver::text, null);
    return private.driver_notes_of(v_driver);
end $$;
revoke all on function public.admin_delete_driver_note(bigint) from public, anon;
grant execute on function public.admin_delete_driver_note(bigint) to authenticated;
