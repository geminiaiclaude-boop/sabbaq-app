-- Instant notifications (0026): tokens, and a wake-up queued for a message or an account change.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_push(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_push(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
values ('f1eb0000-0000-0000-0000-000000000001', 'push-1@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, status, trial_until) values ('f1eb0000-0000-0000-0000-000000000001', 'active', now() + interval '3 days')
on conflict (id) do update set status = 'active';
delete from public.push_queue;

set role authenticated;
select set_config('request.jwt.claim.sub', 'f1eb0000-0000-0000-0000-000000000001', false);
select public.register_push_token('fcmTokenAbcdefghijklmnop:APA91b-xyz_1');
do $$ begin
    perform public.register_push_token('short');
    raise exception 'EXPECTATION FAILED: a malformed token was saved';
exception when invalid_parameter_value then null;
end $$;
do $$ begin
    perform count(*) from public.push_tokens;
    raise exception 'EXPECTATION FAILED: a driver read the token table';
exception when insufficient_privilege then null;
end $$;
reset role;
select pg_temp.expect_push((select driver_id from public.push_tokens where token = 'fcmTokenAbcdefghijklmnop:APA91b-xyz_1') = 'f1eb0000-0000-0000-0000-000000000001', 'token saved for the signed-in driver');

-- Six phones: only the newest five are kept.
select set_config('request.jwt.claim.sub', 'f1eb0000-0000-0000-0000-000000000001', false);
set role authenticated;
select public.register_push_token('fcmTokenAbcdefghijklmnop:extra' || n) from generate_series(1, 5) n;
reset role;
select pg_temp.expect_push((select count(*) from public.push_tokens where driver_id = 'f1eb0000-0000-0000-0000-000000000001') = 5, 'at most five phones per driver');

-- A message to the driver and an account change each queue a wake-up; an unrelated update does not.
insert into public.driver_notifications (driver_id, title, body) values ('f1eb0000-0000-0000-0000-000000000001', 'مرحبا', 'رسالة للسائق');
update public.drivers set pro_until = now() + interval '30 days' where id = 'f1eb0000-0000-0000-0000-000000000001';
update public.drivers set full_name = 'سائق' where id = 'f1eb0000-0000-0000-0000-000000000001';
select pg_temp.expect_push((select count(*) from public.push_queue where driver_id = 'f1eb0000-0000-0000-0000-000000000001' and reason = 'admin_message') = 1, 'message queued');
select pg_temp.expect_push((select count(*) from public.push_queue where driver_id = 'f1eb0000-0000-0000-0000-000000000001' and reason = 'account_change') = 1, 'one account change queued, the name change is not');
