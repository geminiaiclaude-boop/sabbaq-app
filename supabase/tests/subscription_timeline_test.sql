-- 0156 (audit 32-11): a period starts when access begins, keeps its start when extended, and is cleared when it ends.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_st(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
values ('15600000-0000-0000-0000-000000000001', 'st1@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, trial_until)
values ('15600000-0000-0000-0000-000000000001', 'Timeline', 'active', now() + interval '3 days');
select pg_temp.expect_st((select access_period_start is not null from public.drivers where id = '15600000-0000-0000-0000-000000000001'), 'a trial starts a period');
update public.drivers set access_period_start = now() - interval '2 days' where id = '15600000-0000-0000-0000-000000000001';
update public.drivers set pro_until = now() + interval '30 days' where id = '15600000-0000-0000-0000-000000000001';
select pg_temp.expect_st((select access_period_start < now() - interval '1 day' from public.drivers where id = '15600000-0000-0000-0000-000000000001'), 'an extension keeps the start');
update public.drivers set pro_until = now() - interval '1 hour', trial_until = now() - interval '1 hour' where id = '15600000-0000-0000-0000-000000000001';
select pg_temp.expect_st((select access_period_start is null from public.drivers where id = '15600000-0000-0000-0000-000000000001'), 'an ended period has no start');
update public.drivers set pro_until = now() + interval '30 days' where id = '15600000-0000-0000-0000-000000000001';
select pg_temp.expect_st((select access_period_start > now() - interval '1 minute' from public.drivers where id = '15600000-0000-0000-0000-000000000001'), 'a renewal after the end starts a new period');
select pg_temp.expect_st(position('plan_kind' in pg_get_functiondef('public.license_status(text, integer)'::regprocedure)) > 0, 'license_status says the plan');
