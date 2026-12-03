-- The administration's own notices (owner 2026-12-03: «الإشعارات تفتح مكان البطاقة مباشرة مع عدم ضياعها … طبقة إشعارات
-- كاملة خاصة بلوحة الإدارة»). Every notice the server sends an administrator (the guard, the self-repair, the scheduled
-- jobs, payment and support alerts) carries where it opens: admin_target, set by the sender or, for the senders that name
-- none, from its title in one place (private.admin_notice_target), so the 117 call sites stay as they are. The page reads
-- them by kind, a notice removed from the phone's shade stays here 90 days (the inbox's own retention), and reading one
-- marks it read for this administrator only.

alter table public.driver_notifications add column if not exists admin_target text;
do $$
begin
    if not exists (select 1 from pg_constraint where conname = 'driver_notifications_admin_target_check') then
        alter table public.driver_notifications add constraint driver_notifications_admin_target_check
            check (admin_target is null or admin_target ~ '^[a-z_]{2,24}(:[A-Za-z0-9._:-]{1,80})?$');
    end if;
end $$;

-- The kinds the page has a tab for, in its order.
create or replace function private.admin_notice_categories() returns text[]
language sql immutable as $$
    select array['autoheal', 'engine', 'payments', 'support', 'drivers', 'system']
$$;
revoke all on function private.admin_notice_categories() from public, anon, authenticated;

-- Where a notice opens, by the words its senders write (the titles in 0058, 0097, 0102, 0137–0141, 0199, 0201 …).
create or replace function private.admin_notice_target(p_title text) returns text
language sql immutable as $$
    select case
        when p_title like '%تحويل%' then 'payments'
        when p_title like '%رسالة دعم%' then 'support'
        when p_title like '%سائق سبّاق عنده متوقف%' then 'drivers'
        when p_title like '%مهمة مجدولة%' or p_title like '%قاعدة البيانات%' or p_title like '%دوال الخادم%'
             or p_title like '%إشعارات فورية%' then 'system'
        when p_title like '%إصلاح%' or p_title like '%ملف الشاشة%' or p_title like '%ملف شاشة%' or p_title like '%يعالج نسخة%'
             or p_title like '%إشعارات عروض%' or p_title like '%القبول من إشعار%' then 'autoheal'
        when p_title like '%سياسة%' or p_title like '%ضبط تلقائي%' or p_title like '%المحرك%' then 'engine'
        else null end
$$;
revoke all on function private.admin_notice_target(text) from public, anon, authenticated;

-- The kind of a target: the part before its first colon.
create or replace function private.admin_notice_category(p_target text) returns text
language sql immutable as $$
    select case when split_part(coalesce(p_target, ''), ':', 1) = any (private.admin_notice_categories())
                then split_part(p_target, ':', 1) else 'other' end
$$;
revoke all on function private.admin_notice_category(text) from public, anon, authenticated;

-- A notice to an administrator that names no target gets one from its title; a driver's notice is left as it is.
create or replace function private.admin_notice_fill_target() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.admin_target is null and new.action is null and new.driver_id is not null
       and exists (select 1 from public.admins a where a.user_id = new.driver_id) then
        new.admin_target := private.admin_notice_target(new.title);
    end if;
    return new;
end $$;
revoke all on function private.admin_notice_fill_target() from public, anon, authenticated;
drop trigger if exists admin_notice_fill_target on public.driver_notifications;
create trigger admin_notice_fill_target before insert on public.driver_notifications
    for each row execute function private.admin_notice_fill_target();

-- The administrators' notices already kept get theirs.
update public.driver_notifications n set admin_target = private.admin_notice_target(n.title)
where n.admin_target is null and n.action is null and n.driver_id is not null
  and exists (select 1 from public.admins a where a.user_id = n.driver_id);

-- The self-repair's request names the ride app and its version, so the notice opens the card for it.
create or replace function private.autoheal_notify_at(p_title text, p_body text, p_kind text, p_target text) returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action, admin_target)
    select a.user_id, left(p_title, 80), left(p_body, 500), p_kind, null, p_target
    from public.admins a where a.role = 'full'
$$;
revoke all on function private.autoheal_notify_at(text, text, text, text) from public, anon, authenticated;

-- The administrator's notices: newest first, 50 a page before [p_before], one kind or all, with the unread count of each
-- kind for the tabs. An administrator reads their own rows only; anyone else gets nothing.
create or replace function public.my_admin_notices(p_category text default null, p_before timestamptz default null,
                                                   p_limit integer default 50, p_unread_only boolean default false) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_limit int := least(greatest(coalesce(p_limit, 50), 1), 100); v_items jsonb; v_more boolean;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) or not exists (select 1 from public.admins a where a.user_id = v_uid) then
        return jsonb_build_object('items', '[]'::jsonb, 'unread', '{}'::jsonb, 'has_more', false);
    end if;
    if p_category is not null and p_category <> 'other' and not (p_category = any (private.admin_notice_categories())) then
        raise exception 'bad_category' using errcode = '22023';
    end if;
    with mine as (
        select n.*, private.admin_notice_category(n.admin_target) category,
               exists (select 1 from public.driver_notification_reads r where r.driver_id = v_uid and r.notification_id = n.id) is_read
        from public.driver_notifications n
        where n.driver_id = v_uid and (n.expires_at is null or n.expires_at > now()) and n.created_at > now() - interval '90 days'),
    page as (
        select * from mine
        where (p_category is null or category = p_category) and (p_before is null or created_at < p_before)
          and (not coalesce(p_unread_only, false) or not is_read)
        order by created_at desc, id
        limit v_limit + 1)
    select coalesce(jsonb_agg(jsonb_build_object('id', id, 'title', title, 'body', body, 'kind', kind, 'target', admin_target,
                                                 'category', category, 'read', is_read, 'created_at', created_at)
                              order by created_at desc, id) filter (where rn <= v_limit), '[]'::jsonb),
           count(*) > v_limit
      into v_items, v_more
      from (select page.*, row_number() over (order by created_at desc, id) rn from page) p;
    return jsonb_build_object(
        'items', v_items, 'has_more', v_more,
        'unread', (select coalesce(jsonb_object_agg(category, n), '{}'::jsonb) || jsonb_build_object('all', coalesce(sum(n), 0))
                   from (select private.admin_notice_category(n.admin_target) category, count(*) n
                         from public.driver_notifications n
                         where n.driver_id = v_uid and (n.expires_at is null or n.expires_at > now()) and n.created_at > now() - interval '90 days'
                           and not exists (select 1 from public.driver_notification_reads r where r.driver_id = v_uid and r.notification_id = n.id)
                         group by 1) u));
end $$;
revoke all on function public.my_admin_notices(text, timestamptz, integer, boolean) from public, anon;
grant execute on function public.my_admin_notices(text, timestamptz, integer, boolean) to authenticated;

-- Marks the administrator's own notices read: the ones named, or every unread one of a kind (all kinds when null).
create or replace function public.my_admin_notices_read(p_ids uuid[] default null, p_category text default null, p_all boolean default false)
returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_count integer;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) or not exists (select 1 from public.admins a where a.user_id = v_uid) then return 0; end if;
    if p_ids is not null and cardinality(p_ids) > 200 then raise exception 'too_many_ids' using errcode = '22023'; end if;
    if not coalesce(p_all, false) and (p_ids is null or cardinality(p_ids) = 0) then return 0; end if;
    insert into public.driver_notification_reads (driver_id, notification_id)
    select v_uid, n.id from public.driver_notifications n
    where n.driver_id = v_uid
      and (case when coalesce(p_all, false) then (p_category is null or private.admin_notice_category(n.admin_target) = p_category)
                else n.id = any (p_ids) end)
    on conflict do nothing;
    get diagnostics v_count = row_count;
    return v_count;
end $$;
revoke all on function public.my_admin_notices_read(uuid[], text, boolean) from public, anon;
grant execute on function public.my_admin_notices_read(uuid[], text, boolean) to authenticated;
