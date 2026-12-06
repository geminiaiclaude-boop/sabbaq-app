-- 0218: an administrator who drives still gets the notices sent to him as a driver; the server's own notices stay out.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_dn(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_dn(boolean, text) to authenticated, anon;
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('21800000-0000-0000-0000-0000000000a1', 'dn-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21800000-0000-0000-0000-0000000000a2', 'dn-admin2@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('21800000-0000-0000-0000-0000000000a1'), ('21800000-0000-0000-0000-0000000000a2');
insert into public.drivers (id, full_name, status) values ('21800000-0000-0000-0000-0000000000a1', 'Admin Who Drives', 'active');
-- Sent by another administrator, a referral reward, and the server's own notice.
insert into public.driver_notifications (driver_id, title, body, kind, created_by) values
    ('21800000-0000-0000-0000-0000000000a1', 'تحديث على اشتراكك', 'نص من الإدارة', 'info', '21800000-0000-0000-0000-0000000000a2');
insert into public.driver_notifications (driver_id, title, body, kind) values
    ('21800000-0000-0000-0000-0000000000a1', 'حصلت على أيام مجانية 🎁', 'اشترك زميلك', 'success'),
    ('21800000-0000-0000-0000-0000000000a1', 'مهمة مجدولة متوقفة', 'تفاصيل المهمة', 'warning');
set role authenticated;
select set_config('request.path', '', false);
select set_config('request.jwt.claim.sub', '21800000-0000-0000-0000-0000000000a1', false);
select pg_temp.expect_dn((select count(*) = 2 from jsonb_array_elements(public.my_notifications(50)) e
    where e ->> 'title' in ('تحديث على اشتراكك', 'حصلت على أيام مجانية 🎁')), 'the notices sent to him as a driver are in the drivers'' app');
select pg_temp.expect_dn(not exists (select 1 from jsonb_array_elements(public.my_notifications(50)) e
    where e ->> 'title' = 'مهمة مجدولة متوقفة'), 'the server''s notice is not');
reset role;
