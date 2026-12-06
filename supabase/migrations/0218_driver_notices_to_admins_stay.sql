-- 0217 marked every notice to an administrator's account as the administration's (owner 2026-12-05: «تطبيق سايق يعرض
-- اشعارات الادارة»), and so also hid from the drivers' app the notices that administrator gets as a driver: an
-- administration message, a support reply, days added, a payment decision, a referral reward (review 2026-12-06).
-- The administration's notices are the server's own, sent to every administrator with no author (private.tell_admins and
-- the other senders that select from public.admins); a notice a person sent (created_by) or a driver's reward is the
-- driver's, whoever receives it.
create or replace function private.driver_notice_title(p_title text) returns boolean
language sql immutable as $$
    select p_title like 'حصلت على %' or p_title = 'أُلغيت مكافأة تجديد' or p_title = 'صُرفت مستحقاتك'
        or p_title = 'صرت وكيلًا لسبّاق' or p_title = 'طلب الوكالة'
$$;
revoke all on function private.driver_notice_title(text) from public, anon, authenticated;

create or replace function private.admin_notice_fill_target() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.admin_target is null and new.action is null and new.driver_id is not null and new.created_by is null
       and not private.driver_notice_title(new.title)
       and exists (select 1 from public.admins a where a.user_id = new.driver_id) then
        new.admin_target := coalesce(private.admin_notice_target(new.title), 'other');
    end if;
    return new;
end $$;
revoke all on function private.admin_notice_fill_target() from public, anon, authenticated;

-- The driver's notices 0208 and 0217 marked go back to the drivers' app.
update public.driver_notifications n set admin_target = null
 where n.admin_target is not null and n.action is null
   and (n.created_by is not null or private.driver_notice_title(n.title));
