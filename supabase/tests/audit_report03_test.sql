-- 0127: the server parts of the Gemini audit report 03.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_r3(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_r3(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
select ('a1270000-0000-0000-0000-00000000000' || n)::uuid, 'report03-' || n || '@example.test',
       '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb
from generate_series(1, 2) n on conflict (id) do nothing;

-- H-05: a driver's sign-out removes its own token, never another driver's.
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1270000-0000-0000-0000-000000000001', false);
select public.ensure_driver_profile('Report Three One');
select public.register_push_token('fcmTokenReport03One:APA91b-aaaa_1');
select set_config('request.jwt.claim.sub', 'a1270000-0000-0000-0000-000000000002', false);
select public.ensure_driver_profile('Report Three Two');
select public.register_push_token('fcmTokenReport03Two:APA91b-bbbb_2');
select public.unregister_push_token('fcmTokenReport03One:APA91b-aaaa_1');
reset role;
select pg_temp.expect_r3((select count(*) from public.push_tokens where token = 'fcmTokenReport03One:APA91b-aaaa_1') = 1,
    'another driver cannot unlink a token that is not theirs');
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1270000-0000-0000-0000-000000000001', false);
select public.unregister_push_token('fcmTokenReport03One:APA91b-aaaa_1');
reset role;
select pg_temp.expect_r3((select count(*) from public.push_tokens where token = 'fcmTokenReport03One:APA91b-aaaa_1') = 0,
    'the signed-out driver''s token is gone');
select pg_temp.expect_r3((select count(*) from public.push_tokens where token = 'fcmTokenReport03Two:APA91b-bbbb_2') = 1,
    'the other driver keeps theirs');
select pg_temp.expect_r3(not has_function_privilege('anon', 'public.unregister_push_token(text)', 'execute'), 'not for anon');
