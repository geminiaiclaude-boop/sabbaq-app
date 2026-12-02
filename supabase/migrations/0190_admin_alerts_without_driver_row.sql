-- Gemini 279 #170 (R16 4.5): the administration app signs an administrator in without a driver row (audit 18 M2), and
-- every server alert (the guard, the self-repair, the scheduled jobs, payment requests) went to full administrators
-- "with a driver row" only, into a table keyed to public.drivers; the inbox refused an account with no driver row. An
-- administrator who never used the drivers' app received no alert at all.
--
-- The inbox rows now belong to the account (auth.users), the three senders reach every administrator of the role, and
-- the inbox reads an administrator's own rows. Broadcasts (driver_id null) stay for drivers: an administrator without a
-- driver row sees only what was sent to the account. The push queue stays keyed to drivers: the administration app has
-- no FCM and reads its inbox every 30 minutes (AdminInboxJob), so no wake-up is queued for an account with no driver row.

do $$
declare c record;
begin
    for c in select con.conname, rel.relname from pg_constraint con
             join pg_class rel on rel.oid = con.conrelid
             join pg_namespace n on n.oid = rel.relnamespace
             where n.nspname = 'public' and con.contype = 'f'
               and rel.relname in ('driver_notifications', 'driver_notification_reads')
               and con.confrelid = 'public.drivers'::regclass
    loop
        execute format('alter table public.%I drop constraint %I', c.relname, c.conname);
    end loop;
end $$;
alter table public.driver_notifications
    add constraint driver_notifications_driver_id_fkey foreign key (driver_id) references auth.users (id) on delete cascade;
alter table public.driver_notification_reads
    add constraint driver_notification_reads_driver_id_fkey foreign key (driver_id) references auth.users (id) on delete cascade;

create or replace function private.queue_push_for_notification() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.driver_id is not null and not exists (select 1 from public.drivers d where d.id = new.driver_id) then
        return new;
    end if;
    insert into public.push_queue (driver_id, reason) values (new.driver_id, 'admin_message');
    -- A group message inserts many rows; it wakes push-send once when it is done.
    if coalesce(current_setting('sabbaq.bulk_notify', true), '') <> 'on' then perform private.push_kick(); end if;
    return new;
end $$;
revoke all on function private.queue_push_for_notification() from public, anon, authenticated;

create or replace function private.autoheal_notify(p_title text, p_body text, p_kind text default 'info') returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, left(p_title, 80), left(p_body, 500), p_kind, null
    from public.admins a where a.role = 'full'
$$;
revoke all on function private.autoheal_notify(text, text, text) from public, anon, authenticated;

create or replace function private.engine_policy_tell(p_title text, p_body text, p_kind text) returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, left(p_title, 80), left(p_body, 500), p_kind, null
    from public.admins a where a.role = 'full'
$$;
revoke all on function private.engine_policy_tell(text, text, text) from public, anon, authenticated;

create or replace function private.tell_admins(p_roles text[], p_title text, p_body text, p_kind text) returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, left(p_title, 80), left(p_body, 500), p_kind, null from public.admins a
    where a.role = any (p_roles)
$$;
revoke all on function private.tell_admins(text[], text, text, text) from public, anon, authenticated;

-- Who reads an inbox: a driver (with the broadcasts since joining), or an administrator with no driver row (own rows only).
create or replace function public.my_notifications(p_limit integer default 50) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_since timestamptz; v_admin boolean; result jsonb;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return '[]'::jsonb; end if;
    select created_at into v_since from public.drivers where id = v_uid;
    v_admin := v_since is null and exists (select 1 from public.admins a where a.user_id = v_uid);
    if v_since is null and not v_admin then return '[]'::jsonb; end if;
    select coalesce(jsonb_agg(jsonb_build_object(
            'id', n.id, 'title', n.title, 'body', n.body, 'kind', n.kind, 'action', n.action,
            'created_at', n.created_at, 'read', r.notification_id is not null) order by n.created_at desc), '[]'::jsonb)
    into result
    from (select * from public.driver_notifications
          where (driver_id = v_uid or (not v_admin and driver_id is null and created_at >= v_since - interval '1 day'))
            and (expires_at is null or expires_at > now())
            and created_at > now() - interval '90 days'
          order by created_at desc
          limit least(greatest(coalesce(p_limit, 50), 1), 100)) n
    left join public.driver_notification_reads r on r.notification_id = n.id and r.driver_id = v_uid;
    return result;
end $$;

create or replace function public.my_notifications_unread() returns integer
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_since timestamptz; v_admin boolean;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return 0; end if;
    select created_at into v_since from public.drivers where id = v_uid;
    v_admin := v_since is null and exists (select 1 from public.admins a where a.user_id = v_uid);
    if v_since is null and not v_admin then return 0; end if;
    return (select count(*) from public.driver_notifications n
            where (n.driver_id = v_uid or (not v_admin and n.driver_id is null and n.created_at >= v_since - interval '1 day'))
              and (n.expires_at is null or n.expires_at > now())
              and n.created_at > now() - interval '90 days'
              and not exists (select 1 from public.driver_notification_reads r where r.driver_id = v_uid and r.notification_id = n.id));
end $$;

create or replace function public.mark_notifications_read(p_ids uuid[]) returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_count integer; v_driver boolean;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if p_ids is null or cardinality(p_ids) = 0 then return 0; end if;
    if cardinality(p_ids) > 200 then raise exception 'too_many_ids' using errcode = '22023'; end if;
    if private.account_blocked(v_uid) then return 0; end if;
    v_driver := exists (select 1 from public.drivers where id = v_uid);
    if not v_driver and not exists (select 1 from public.admins a where a.user_id = v_uid) then return 0; end if;
    insert into public.driver_notification_reads (driver_id, notification_id)
    select v_uid, n.id from public.driver_notifications n
    where n.id = any (p_ids) and (n.driver_id = v_uid or (v_driver and n.driver_id is null))
    on conflict do nothing;
    get diagnostics v_count = row_count;
    return v_count;
end $$;
