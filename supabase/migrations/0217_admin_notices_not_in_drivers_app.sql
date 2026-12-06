-- 0217 (owner 2026-12-05: «تطبيق السائق يعرض إشعارات الإدارة حتى لو كان الحساب مدير؛ هذه ثغرة»).
-- The administration's notices (the guard, self-repair, transfers, support…) live in driver_notifications addressed to the
-- administrator's account, and my_notifications served every row of the account, so an administrator signed in to the
-- drivers' app saw them there. Every such notice now carries admin_target ('other' when its title names no page), the
-- old ones are marked too, and the drivers' inbox and its unread count leave them out. The administration app reads
-- them from my_admin_notices as before. Server-side, so the published drivers' versions stop showing them at once.

create or replace function private.admin_notice_fill_target() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.admin_target is null and new.action is null and new.driver_id is not null
       and exists (select 1 from public.admins a where a.user_id = new.driver_id) then
        -- Every notice to an administrator is marked, «other» when its title names no page: the mark is what keeps it
        -- out of the drivers' app.
        new.admin_target := coalesce(private.admin_notice_target(new.title), 'other');
    end if;
    return new;
end $$;
revoke all on function private.admin_notice_fill_target() from public, anon, authenticated;

update public.driver_notifications n set admin_target = 'other'
 where n.admin_target is null and n.action is null and n.driver_id is not null
   and exists (select 1 from public.admins a where a.user_id = n.driver_id);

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
            -- The administration's own notices never reach the drivers' app (owner 2026-12-05): «my_admin_notices» reads them.
            and admin_target is null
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
              and n.admin_target is null
              and not exists (select 1 from public.driver_notification_reads r where r.driver_id = v_uid and r.notification_id = n.id));
end $$;
revoke all on function public.my_notifications(integer) from public, anon;
grant execute on function public.my_notifications(integer) to authenticated;
revoke all on function public.my_notifications_unread() from public, anon;
grant execute on function public.my_notifications_unread() to authenticated;
