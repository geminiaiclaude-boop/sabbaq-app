-- 0035 (code review 2026-11-04):
-- 1. push-send answers only the database (SEC-01). The Edge Function runs without a JWT check, so
--    anyone who knew its address could make it work through the queue. The database now sends a
--    secret header that it generates itself (no person ever sees or types it), and push-send asks
--    the database whether the header is right before doing anything.
-- 2. The administration can delete a receipt photo or a support photo / voice note (LOGIC-01): the
--    storage delete policies admitted only the driver's own folder.

-- 1. The wake-up secret: random, generated here, readable by nothing but these functions.
create table if not exists private.push_secret (
    id      integer primary key default 1 check (id = 1),
    secret  text not null default replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', '')
);
insert into private.push_secret (id) values (1) on conflict (id) do nothing;
alter table private.push_secret enable row level security;
revoke all on private.push_secret from public, anon, authenticated;

create or replace function private.push_kick() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_secret text;
begin
    if exists (select 1 from pg_extension where extname = 'pg_net') then
        select secret into v_secret from private.push_secret where id = 1;
        execute $q$select net.http_post(
            url := 'https://rxioktlmecdpuyokyatl.supabase.co/functions/v1/push-send',
            headers := jsonb_build_object('Content-Type', 'application/json', 'x-sabbaq-push', $1),
            body := '{}'::jsonb, timeout_milliseconds := 5000)$q$ using v_secret;
    end if;
exception when others then null;  -- a push is a bonus: never fail the write that queued it
end $$;
revoke all on function private.push_kick() from public, anon, authenticated;

-- push-send's question, with its service key only: is this the database's header?
create or replace function public.push_send_authorized(p_secret text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_secret, '') <> '' and exists (select 1 from private.push_secret where id = 1 and secret = p_secret)
$$;
revoke all on function public.push_send_authorized(text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.push_send_authorized(text) to service_role';
    end if;
end $$;

-- 2. The administration deletes a stored file: the row forgets it here, the app deletes the object.
do $$
begin
    if exists (select 1 from information_schema.tables where table_schema = 'storage' and table_name = 'objects') then
        drop policy if exists receipts_driver_delete on storage.objects;
        create policy receipts_driver_delete on storage.objects for delete to authenticated
            using (bucket_id = 'receipts' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin()));
        drop policy if exists support_files_delete on storage.objects;
        create policy support_files_delete on storage.objects for delete to authenticated
            using (bucket_id = 'support' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin()));
    end if;
end $$;

-- p_kind: 'receipt' (p_id = the payment request), 'support_image' or 'support_audio' (p_id = the message).
-- Returns the path that was forgotten, so the app deletes exactly that object.
create or replace function public.admin_clear_file(p_kind text, p_id text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_path text; v_driver uuid;
begin
    perform public.require_admin();
    if p_kind = 'receipt' then
        if p_id !~ '^[0-9]{1,18}$' then raise exception 'invalid_id' using errcode = '22023'; end if;
        select receipt_path, driver_id into v_path, v_driver from public.payment_requests where id = p_id::bigint for update;
        if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
        update public.payment_requests set receipt_path = null where id = p_id::bigint;
    elsif p_kind in ('support_image', 'support_audio') then
        if p_id !~ '^[0-9a-f-]{36}$' then raise exception 'invalid_id' using errcode = '22023'; end if;
        select case when p_kind = 'support_image' then image_path else audio_path end, driver_id
          into v_path, v_driver from public.support_messages where id = p_id::uuid for update;
        if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
        -- A message that was only this file keeps a line saying so (a message is never empty).
        update public.support_messages set
            image_path = case when p_kind = 'support_image' then null else image_path end,
            audio_path = case when p_kind = 'support_audio' then null else audio_path end,
            audio_ms   = case when p_kind = 'support_audio' then null else audio_ms end,
            body = case when btrim(body) = ''
                         and (case when p_kind = 'support_image' then audio_path else image_path end) is null
                        then '🗑 حذفت الإدارة هذا الملف.' else body end
        where id = p_id::uuid;
    else
        raise exception 'invalid_kind' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'admin_clear_file', v_driver::text, jsonb_build_object('kind', p_kind, 'id', p_id, 'path', v_path));
    return jsonb_build_object('ok', true, 'path', v_path);
end $$;
revoke all on function public.admin_clear_file(text, text) from public, anon;
grant execute on function public.admin_clear_file(text, text) to authenticated;
