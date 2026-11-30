-- 0151 (audit 31-16): the makers' setup words, read by signed-in phones, written by the administration only.
\set ON_ERROR_STOP on
create or replace function pg_temp.expect_og(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_og(boolean, text) to authenticated, anon;
reset role;
insert into public.oem_setup_guides (family, step, title_ar, title_en, how_ar, how_en)
values ('transsion', 'battery', 'البطارية', 'Battery', 'اختر بدون قيود', 'Choose no restrictions'),
       ('xiaomi', 'cleanup', 'التنظيف', 'Cleanup', 'أطفئه', 'Turn it off');
update public.oem_setup_guides set enabled = false where family = 'xiaomi';
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('15100000-0000-0000-0000-000000000001', 'og@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, trial_until) values
    ('15100000-0000-0000-0000-000000000001', 'Guide Driver', 'active', now() + interval '3 days');
set role authenticated;
select set_config('request.jwt.claim.sub', '15100000-0000-0000-0000-000000000001', false);
create temp table og_read as select public.oem_setup_guides() r;
do $$ begin
    perform public.admin_set_oem_setup_guide('samsung', 'battery', 'a', 'b', 'c', 'd', true);
    raise exception 'EXPECTATION FAILED: a driver does not write the steps';
exception when sqlstate '42501' then null; end $$;
reset role;
select pg_temp.expect_og((select jsonb_array_length(r) = 1 and r -> 0 ->> 'family' = 'transsion' from og_read), 'switched-on steps only');
select pg_temp.expect_og(not has_function_privilege('anon', 'public.oem_setup_guides()', 'execute'), 'not for anonymous callers');
