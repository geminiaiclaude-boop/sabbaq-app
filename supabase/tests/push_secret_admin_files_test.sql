-- push-send answers only the database's secret; the administration deletes stored files (0035).
-- Runs after support_media_test.sql and reuses its accounts and messages.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_pf(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_pf(boolean, text) to authenticated, anon;

reset role;
-- The secret: generated once, 64 hex characters, the only header push_send_authorized accepts.
select pg_temp.expect_pf((select secret ~ '^[0-9a-f]{64}$' from private.push_secret where id = 1), 'a random 64-character secret');
select pg_temp.expect_pf(public.push_send_authorized((select secret from private.push_secret where id = 1)), 'the database header is accepted');
select pg_temp.expect_pf(not public.push_send_authorized('0000'), 'a wrong header is refused');
select pg_temp.expect_pf(not public.push_send_authorized(''), 'an empty header is refused');
select pg_temp.expect_pf(not public.push_send_authorized(null), 'no header is refused');
-- Nobody but the service key may ask, and nobody may read the secret.
select pg_temp.expect_pf(not has_function_privilege('authenticated', 'public.push_send_authorized(text)', 'execute'), 'drivers cannot ask');
select pg_temp.expect_pf(not has_function_privilege('anon', 'public.push_send_authorized(text)', 'execute'), 'anonymous callers cannot ask');
select pg_temp.expect_pf(not has_table_privilege('authenticated', 'private.push_secret', 'select'), 'drivers cannot read the secret');
-- Queuing a wake-up still never fails (no pg_net here).
select private.push_kick();
select set_config('test.m1', (select id::text from public.support_messages where client_id = '00000000-0000-4000-8000-0000000008a1'), false);
select set_config('test.m2', (select id::text from public.support_messages where client_id = '00000000-0000-4000-8000-0000000008a2'), false);

-- A driver cannot delete files through the administration's function.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_clear_file('support_image', current_setting('test.m1'));
    raise exception 'EXPECTATION FAILED: a driver used admin_clear_file';
exception when insufficient_privilege or raise_exception then
    if sqlerrm like 'EXPECTATION FAILED%' then raise; end if;
end $$;

-- The administration deletes a photo that was the whole message: the message stays, with a line.
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000001', false);
select pg_temp.expect_pf((public.admin_clear_file('support_image',
    current_setting('test.m1')) ->> 'path')
    = 'fa800000-0000-0000-0000-000000000002/11111111-1111-4111-8111-111111111111.jpg', 'the forgotten path is returned');
reset role;
select pg_temp.expect_pf((select image_path is null and body = '🗑 حذفت الإدارة هذا الملف.' from public.support_messages
    where client_id = '00000000-0000-4000-8000-0000000008a1'), 'the photo is gone and the message says so');
-- A voice note: its length goes with it.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000001', false);
select pg_temp.expect_pf((public.admin_clear_file('support_audio',
    current_setting('test.m2')) ->> 'ok')::boolean, 'voice note cleared');
reset role;
select pg_temp.expect_pf((select audio_path is null and audio_ms is null from public.support_messages
    where client_id = '00000000-0000-4000-8000-0000000008a2'), 'the voice note and its length are gone');
select pg_temp.expect_pf(exists (select 1 from public.audit_log where action = 'admin_clear_file'), 'each deletion is audited');
-- Unknown kinds and malformed ids are refused.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa800000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.admin_clear_file('avatar', '1');
    raise exception 'EXPECTATION FAILED: an unknown kind was accepted';
exception when invalid_parameter_value then null;
end $$;
do $$ begin
    perform public.admin_clear_file('receipt', '1; drop table x');
    raise exception 'EXPECTATION FAILED: a malformed id was accepted';
exception when invalid_parameter_value then null;
end $$;
select pg_temp.expect_pf((public.admin_clear_file('receipt', '999999999') ->> 'error') = 'not_found', 'a missing request is reported');
reset role;
