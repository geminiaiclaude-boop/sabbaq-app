-- 0128: the server parts of the Gemini audit report 05 (the administration app's roles).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_r5(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_r5(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('12800000-0000-0000-0000-000000000001', 'r5-full@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12800000-0000-0000-0000-000000000002', 'r5-support@example.test', '{}'::jsonb, '{}'::jsonb),
    ('12800000-0000-0000-0000-000000000003', 'r5-payments@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status) values
    ('12800000-0000-0000-0000-000000000001', 'R5 Full', 'active'),
    ('12800000-0000-0000-0000-000000000002', 'R5 Support', 'active'),
    ('12800000-0000-0000-0000-000000000003', 'R5 Payments', 'active');
create temp table r5_saved as select * from public.admins;
delete from public.admins;
insert into public.admins (user_id, role) values
    ('12800000-0000-0000-0000-000000000001', 'full'),
    ('12800000-0000-0000-0000-000000000002', 'support'),
    ('12800000-0000-0000-0000-000000000003', 'payments');
insert into public.activation_codes (code, days, batch) values
    ('R5AA-0000-0000-0001', 30, 'r5'), ('R5AA-0000-0000-0002', 30, 'r5');

-- H-03: «payments» reads the codes through the function its role lists (the table read was refused).
set role authenticated;
select set_config('request.jwt.claim.sub', '12800000-0000-0000-0000-000000000003', false);
select set_config('request.path', '/rpc/admin_list_codes', false);
create temp table r5_codes as select public.admin_list_codes(200, 0) c;
do $$ begin
    perform public.admin_list_codes(0, 0);
    raise exception 'EXPECTATION FAILED: a page of no rows is refused';
exception when sqlstate '22023' then null; end $$;

-- H-06: «support» diagnoses complaints and may not clear a receipt; «payments» may not clear a support file.
select set_config('request.jwt.claim.sub', '12800000-0000-0000-0000-000000000002', false);
select set_config('request.path', '/rpc/admin_offer_telemetry_overview', false);
select pg_temp.expect_r5(public.is_admin(), 'support passes in the fleet diagnosis');
select set_config('request.path', '/rpc/admin_offer_telemetry', false);
select pg_temp.expect_r5(public.is_admin(), 'support passes in the diagnosis by support id');
select set_config('request.path', '/rpc/admin_clear_file', false);
do $$ begin
    perform public.admin_clear_file('receipt', '1');
    raise exception 'EXPECTATION FAILED: support clears no receipt';
exception when sqlstate '42501' then null; end $$;
select set_config('request.jwt.claim.sub', '12800000-0000-0000-0000-000000000003', false);
do $$ begin
    perform public.admin_clear_file('support_image', '00000000-0000-0000-0000-000000000000');
    raise exception 'EXPECTATION FAILED: payments clears no support file';
exception when sqlstate '42501' then null; end $$;
-- A full administrator keeps every kind (an unknown message is «not found», not a refusal).
select set_config('request.jwt.claim.sub', '12800000-0000-0000-0000-000000000001', false);
create temp table r5_full as select public.admin_clear_file('support_image', '00000000-0000-0000-0000-000000000000') r;
reset role;

select pg_temp.expect_r5((select jsonb_array_length(c) >= 2 from r5_codes), 'payments sees the codes');
select pg_temp.expect_r5((select c -> 0 ? 'redeemed_by' and c -> 0 ? 'revoked' from r5_codes), 'the rows carry what the panel reads');
select pg_temp.expect_r5((select r ->> 'error' = 'not_found' from r5_full), 'a full administrator clears any kind');
select pg_temp.expect_r5(not has_function_privilege('anon', 'public.admin_list_codes(int, int)', 'execute'), 'not for anon');

select set_config('request.path', '', false);
delete from public.activation_codes where batch = 'r5';
delete from public.admins;
insert into public.admins select * from r5_saved;
delete from public.drivers where id::text like '12800000-%';
