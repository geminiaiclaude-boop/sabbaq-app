-- 0208: the administration's own notices: each carries where it opens (named by its sender, or from its title), the page
-- reads them by kind with the unread count of each, a notice read is read for that administrator only, and a driver
-- reads none of them.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_an(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_an(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('20800000-0000-0000-0000-000000000001', 'an-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('20800000-0000-0000-0000-000000000002', 'an-admin2@example.test', '{}'::jsonb, '{}'::jsonb),
    ('20800000-0000-0000-0000-000000000003', 'an-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values ('20800000-0000-0000-0000-000000000003', 'Notice Driver', 'active');
insert into public.admins (user_id) values ('20800000-0000-0000-0000-000000000001'), ('20800000-0000-0000-0000-000000000002')
on conflict do nothing;

-- The senders as they are: the target comes from the title.
select private.tell_admins(array['full'], 'نسخة تطبيق رحلات تحتاج إصلاحًا', 'jeeny 24.1.1: 6 نقرات تأكد منها 2.', 'warning');
select private.tell_admins(array['full'], 'تراجع تلقائي عن سياسة المحرك', 'أُوقفت السياسة 9.', 'warning');
select private.tell_admins(array['full'], 'طلب تحويل جديد', 'سائق أرسل تحويلًا.', 'info');
select private.tell_admins(array['full'], 'مهمة مجدولة متوقفة: purge', 'لم تعمل منذ ساعة.', 'warning');
select private.tell_admins(array['full'], 'سائق سبّاق عنده متوقف منذ ساعات', 'تفاصيل.', 'info');
select private.tell_admins(array['full'], 'رسالة دعم بانتظار الرد', 'سائق كتب.', 'info');
select private.tell_admins(array['full'], 'ملاحظة عامة', 'بلا مكان.', 'info');
-- A sender that names its target keeps it.
select private.autoheal_notify_at('المحرك يعالج نسخة تطبيق رحلات جديدة', 'bolt 6.1', 'info', 'autoheal:bolt:6.1');
-- A driver's own notice is never given an administration target.
insert into public.driver_notifications (driver_id, title, body) values ('20800000-0000-0000-0000-000000000003', 'طلب تحويل وصل', 'نص للسائق.');

select pg_temp.expect_an((select admin_target from public.driver_notifications
                          where driver_id = '20800000-0000-0000-0000-000000000001' and title = 'نسخة تطبيق رحلات تحتاج إصلاحًا') = 'autoheal',
    'a repair request opens the self-repair card');
select pg_temp.expect_an((select admin_target from public.driver_notifications
                          where driver_id = '20800000-0000-0000-0000-000000000001' and title = 'تراجع تلقائي عن سياسة المحرك') = 'engine',
    'a guard notice opens the remote engine');
select pg_temp.expect_an((select admin_target from public.driver_notifications
                          where driver_id = '20800000-0000-0000-0000-000000000001' and title like 'مهمة مجدولة%') = 'system',
    'a stopped job opens the server health');
select pg_temp.expect_an((select admin_target from public.driver_notifications
                          where driver_id = '20800000-0000-0000-0000-000000000001' and title = 'المحرك يعالج نسخة تطبيق رحلات جديدة') = 'autoheal:bolt:6.1',
    'a named target is kept');
select pg_temp.expect_an((select admin_target from public.driver_notifications
                          where driver_id = '20800000-0000-0000-0000-000000000003') is null, 'a driver''s notice gets no target');
select pg_temp.expect_an((select admin_target from public.driver_notifications
                          where driver_id = '20800000-0000-0000-0000-000000000001' and title = 'ملاحظة عامة') = 'other',
    'a notice of no place is still marked the administration''s (0217), with no page to open');

set role authenticated;
select set_config('request.jwt.claim.sub', '20800000-0000-0000-0000-000000000001', false);
create temp table an_all as select public.my_admin_notices() r;
select pg_temp.expect_an(jsonb_array_length((select r -> 'items' from an_all)) = 8, 'the administrator reads all eight of their notices');
select pg_temp.expect_an(((select r -> 'unread' ->> 'all' from an_all))::int = 8, 'all unread at first');
select pg_temp.expect_an(((select r -> 'unread' ->> 'autoheal' from an_all))::int = 2, 'two self-repair notices unread');
select pg_temp.expect_an(((select r -> 'unread' ->> 'other' from an_all))::int = 1, 'the notice of no place counts as other');
select pg_temp.expect_an(jsonb_array_length(public.my_admin_notices('autoheal') -> 'items') = 2, 'a kind reads its own notices only');
select pg_temp.expect_an(jsonb_array_length(public.my_admin_notices(null, null, 3) -> 'items') = 3
                         and (public.my_admin_notices(null, null, 3) ->> 'has_more')::boolean, 'pages of a given size say there is more');
select pg_temp.expect_an(jsonb_array_length(public.my_admin_notices(null,
        ((public.my_admin_notices(null, null, 3) -> 'items' -> 2 ->> 'created_at'))::timestamptz, 50) -> 'items') >= 1,
    'the next page starts before the last one read');
do $$ begin
    perform public.my_admin_notices('nothing');
    raise exception 'EXPECTATION FAILED: an unknown kind was read';
exception when invalid_parameter_value then null;
end $$;

-- Reading one marks it for this administrator only; «all of a kind» marks the kind.
select pg_temp.expect_an(public.my_admin_notices_read(array[(select (r -> 'items' -> 0 ->> 'id')::uuid from an_all)]) = 1, 'one read');
select pg_temp.expect_an(((public.my_admin_notices() -> 'unread' ->> 'all'))::int = 7, 'seven left unread');
select pg_temp.expect_an(public.my_admin_notices_read(null, 'autoheal', true) >= 1, 'a kind read at once');
select pg_temp.expect_an(coalesce(((public.my_admin_notices() -> 'unread' ->> 'autoheal'))::int, 0) = 0, 'no self-repair notice unread');
select pg_temp.expect_an(jsonb_array_length(public.my_admin_notices(null, null, 50, true) -> 'items')
                         = ((public.my_admin_notices() -> 'unread' ->> 'all'))::int, 'the unread view holds the unread count');
select set_config('request.jwt.claim.sub', '20800000-0000-0000-0000-000000000002', false);
select pg_temp.expect_an(((public.my_admin_notices() -> 'unread' ->> 'all'))::int = 8, 'the other administrator''s notices are untouched');

-- A driver reads none, and marks none.
select set_config('request.jwt.claim.sub', '20800000-0000-0000-0000-000000000003', false);
select pg_temp.expect_an(jsonb_array_length(public.my_admin_notices() -> 'items') = 0, 'a driver reads no administration notice');
select pg_temp.expect_an(public.my_admin_notices_read(null, null, true) = 0, 'a driver marks nothing');
reset role;
select set_config('request.jwt.claim.sub', '', false);
