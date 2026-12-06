-- 0217: the administration's notices stay out of the drivers' app, even for an administrator who also drives.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_an(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_an(boolean, text) to authenticated, anon;
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('21700000-0000-0000-0000-0000000000a1', 'an-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21700000-0000-0000-0000-000000000001', 'an-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('21700000-0000-0000-0000-0000000000a1');
-- The administrator also has a driver's row (signed in to the drivers' app).
insert into public.drivers (id, full_name, status) values
    ('21700000-0000-0000-0000-0000000000a1', 'Admin Who Drives', 'active'),
    ('21700000-0000-0000-0000-000000000001', 'Plain Driver', 'active');
insert into public.driver_notifications (driver_id, title, body, kind) values
    ('21700000-0000-0000-0000-0000000000a1', 'مهمة مجدولة متوقفة', 'تفاصيل المهمة', 'warning'),
    ('21700000-0000-0000-0000-0000000000a1', 'عنوان لا يطابق أي صفحة', 'نص الإشعار', 'info'),
    ('21700000-0000-0000-0000-000000000001', 'رسالة للسائق', 'نص الرسالة', 'info');
select pg_temp.expect_an((select count(*) = 2 from public.driver_notifications
    where driver_id = '21700000-0000-0000-0000-0000000000a1' and admin_target is not null), 'every notice to an administrator is marked');
set role authenticated;
select set_config('request.path', '', false);
select set_config('request.jwt.claim.sub', '21700000-0000-0000-0000-0000000000a1', false);
select pg_temp.expect_an(not exists (select 1 from jsonb_array_elements(public.my_notifications(50)) e
    where e ->> 'title' in ('مهمة مجدولة متوقفة', 'عنوان لا يطابق أي صفحة')), 'no administration notice in the drivers'' inbox');
select pg_temp.expect_an(public.my_notifications_unread() = 0, 'nor in its unread count');
select pg_temp.expect_an((select count(*) >= 2 from jsonb_array_elements(public.my_admin_notices() -> 'items')), 'the administration app still has them');
select set_config('request.jwt.claim.sub', '21700000-0000-0000-0000-000000000001', false);
select pg_temp.expect_an(exists (select 1 from jsonb_array_elements(public.my_notifications(50)) e where e ->> 'title' = 'رسالة للسائق'),
    'a driver''s own notice is still there');
reset role;
