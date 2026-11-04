-- Support conversation with photos, voice notes, reactions and read times (0033).
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_sm(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_sm(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fa800000-0000-0000-0000-000000000001', 'sm-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('fa800000-0000-0000-0000-000000000002', 'sm-driver@example.test', '{}'::jsonb, '{}'::jsonb),
    ('fa800000-0000-0000-0000-000000000003', 'sm-other@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fa800000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, status, phone) values
    ('fa800000-0000-0000-0000-000000000002', 'سائق الدعم', 'active', '+966500000802'),
    ('fa800000-0000-0000-0000-000000000003', 'سائق آخر', 'active', '+966500000803')
on conflict (id) do update set full_name = excluded.full_name;

set role authenticated;
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000002', false);

-- A photo alone, a voice note alone, both with words; an older app's four arguments still work.
select pg_temp.expect_sm(not (public.support_send('00000000-0000-4000-8000-0000000008a1', null, null, null,
    'fa800000-0000-0000-0000-000000000002/11111111-1111-4111-8111-111111111111.jpg') ->> 'duplicate')::boolean, 'a photo alone');
select pg_temp.expect_sm(not (public.support_send('00000000-0000-4000-8000-0000000008a2', '', null, null, null,
    'fa800000-0000-0000-0000-000000000002/22222222-2222-4222-8222-222222222222.m4a', 4200) ->> 'duplicate')::boolean, 'a voice note alone');
select pg_temp.expect_sm(not (public.support_send('00000000-0000-4000-8000-0000000008a3', 'نص فقط', '2.1', null) ->> 'duplicate')::boolean, 'an older app');

-- Refused: nothing at all, another driver's folder, a wrong extension, a voice note without its length or too long.
do $$
declare v_call text;
begin
    foreach v_call in array array[
        $q$select public.support_send(gen_random_uuid(), '  ')$q$,
        $q$select public.support_send(gen_random_uuid(), null, null, null, 'fa800000-0000-0000-0000-000000000003/11111111-1111-4111-8111-111111111111.jpg')$q$,
        $q$select public.support_send(gen_random_uuid(), null, null, null, 'fa800000-0000-0000-0000-000000000002/11111111-1111-4111-8111-111111111111.png')$q$,
        $q$select public.support_send(gen_random_uuid(), null, null, null, null, 'fa800000-0000-0000-0000-000000000002/22222222-2222-4222-8222-222222222222.m4a')$q$,
        $q$select public.support_send(gen_random_uuid(), null, null, null, null, 'fa800000-0000-0000-0000-000000000002/22222222-2222-4222-8222-222222222222.m4a', 200000)$q$,
        $q$select public.support_send(gen_random_uuid(), null, null, null, '../fa800000-0000-0000-0000-000000000003/x.jpg')$q$] loop
        begin
            execute v_call;
            raise exception 'EXPECTATION FAILED: accepted %', v_call;
        exception when invalid_parameter_value then null;
        end;
    end loop;
end $$;

-- The thread carries the files, and the inbox previews them in words.
select pg_temp.expect_sm((select count(*) from jsonb_array_elements(public.support_my_thread() -> 'messages') m
    where m ->> 'image_path' is not null or (m ->> 'audio_ms')::int = 4200) = 2, 'files in the thread');
select pg_temp.expect_sm(public.support_my_thread() ->> 'driver_read_at' is not null, 'reading sets the read time');

-- Reactions: the driver on their own messages only; one of the six emojis or none.
select set_config('test.msg', (select m ->> 'id' from jsonb_array_elements(public.support_my_thread() -> 'messages') m
    where m ->> 'body' = 'نص فقط'), false);
select pg_temp.expect_sm((public.support_react(current_setting('test.msg')::uuid, '👍') ->> 'ok')::boolean, 'driver reacts');
do $$ begin
    perform public.support_react(current_setting('test.msg')::uuid, '🤬');
    raise exception 'EXPECTATION FAILED: any emoji';
exception when invalid_parameter_value then null;
end $$;
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000003', false);
select pg_temp.expect_sm(public.support_react(current_setting('test.msg')::uuid, '❤️') ->> 'error' = 'not_found', 'not on another driver''s message');
do $$ begin
    perform public.admin_support_react(current_setting('test.msg')::uuid, '❤️');
    raise exception 'EXPECTATION FAILED: a driver used the admin reaction';
exception when insufficient_privilege then null;
end $$;

-- The administration: reads (its read time), reacts, replies with a voice note; the driver is told in words.
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000001', false);
select pg_temp.expect_sm(public.admin_support_thread('fa800000-0000-0000-0000-000000000002') ->> 'admin_read_at' is not null, 'admin read time');
select pg_temp.expect_sm((public.admin_support_react(current_setting('test.msg')::uuid, '🙏') ->> 'ok')::boolean, 'admin reacts');
select pg_temp.expect_sm(not (public.admin_support_reply('fa800000-0000-0000-0000-000000000002', '00000000-0000-4000-8000-0000000008b1',
    null, null, 'fa800000-0000-0000-0000-000000000002/33333333-3333-4333-8333-333333333333.m4a', 9000) ->> 'duplicate')::boolean, 'voice reply');
select pg_temp.expect_sm((select (t -> 'last_message' ->> 'body') = '🎤 رسالة صوتية'
    from jsonb_array_elements(public.admin_support_threads(null)) t where t ->> 'driver_id' = 'fa800000-0000-0000-0000-000000000002'), 'inbox preview');
do $$ begin
    perform public.admin_support_reply('fa800000-0000-0000-0000-000000000002', gen_random_uuid(), null,
        'fa800000-0000-0000-0000-000000000003/11111111-1111-4111-8111-111111111111.jpg');
    raise exception 'EXPECTATION FAILED: a file from another driver''s folder';
exception when invalid_parameter_value then null;
end $$;
reset role;
select pg_temp.expect_sm((select body = '🎤 رسالة صوتية' from public.driver_notifications
    where driver_id = 'fa800000-0000-0000-0000-000000000002' and action = 'open_support' order by created_at desc limit 1), 'notification in words');
select pg_temp.expect_sm((select driver_reaction = '👍' and admin_reaction = '🙏' from public.support_messages
    where id = current_setting('test.msg')::uuid), 'both reactions kept');

-- The driver sees the reply, both reactions, and when the administration read.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000002', false);
select pg_temp.expect_sm((select count(*) from jsonb_array_elements(public.support_my_thread() -> 'messages') m
    where m ->> 'sender' = 'admin' and (m ->> 'audio_ms')::int = 9000) = 1
    and public.support_my_thread() ->> 'admin_read_at' is not null, 'the driver sees the voice reply and the read time');
reset role;
