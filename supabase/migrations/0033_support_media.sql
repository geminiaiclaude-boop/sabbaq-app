-- 0033: the support conversation as the reference app has it (owner, 2026-11-03): a message may
-- carry a photo or a voice note, either side may react to a message with one emoji, and each side
-- sees when the other has read the conversation. Files live in the private «support» bucket, in
-- the driver's folder only; the administration reads and writes every folder.

alter table public.support_messages add column if not exists image_path text;
alter table public.support_messages add column if not exists audio_path text;
alter table public.support_messages add column if not exists audio_ms integer;
alter table public.support_messages add column if not exists driver_reaction text;
alter table public.support_messages add column if not exists admin_reaction text;
alter table public.support_messages drop constraint if exists support_messages_body_check;
alter table public.support_messages drop constraint if exists support_messages_media_check;
alter table public.support_messages add constraint support_messages_media_check check (
    char_length(body) <= 1000
    and (char_length(btrim(body)) >= 1 or image_path is not null or audio_path is not null)
    and (image_path is null or image_path ~ '^[0-9a-f-]{36}/[0-9a-f-]{36}\.jpg$')
    and (audio_path is null or (audio_path ~ '^[0-9a-f-]{36}/[0-9a-f-]{36}\.m4a$' and audio_ms between 500 and 120000))
    and (driver_reaction is null or driver_reaction in ('👍', '❤️', '😂', '😮', '😢', '🙏'))
    and (admin_reaction is null or admin_reaction in ('👍', '❤️', '😂', '😮', '😢', '🙏')));

alter table public.support_threads add column if not exists driver_read_at timestamptz;
alter table public.support_threads add column if not exists admin_read_at timestamptz;

-- A file path a message may carry: in [p_driver]'s folder, a photo (.jpg) or a voice note (.m4a).
create or replace function private.support_file_ok(p_driver uuid, p_path text, p_ext text) returns boolean
language sql immutable as $$
    select p_path is null or p_path ~ ('^' || p_driver::text || '/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.' || p_ext || '$')
$$;

-- What the inbox and the notification say for a message without words.
create or replace function private.support_preview(p_body text, p_image text, p_audio text) returns text
language sql immutable as $$
    select case when char_length(btrim(coalesce(p_body, ''))) > 0 then left(btrim(p_body), 140)
                when p_image is not null then '📷 صورة'
                when p_audio is not null then '🎤 رسالة صوتية'
                else '' end
$$;

create or replace function public.support_thread_json(p_driver uuid, p_limit integer) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'status', coalesce(t.status, 'open'),
        'driver_unread', coalesce(t.driver_unread, 0),
        'admin_unread', coalesce(t.admin_unread, 0),
        'driver_read_at', t.driver_read_at,
        'admin_read_at', t.admin_read_at,
        'messages', coalesce((
            select jsonb_agg(jsonb_build_object('id', m.id, 'client_id', m.client_id, 'sender', m.sender,
                                                'body', m.body, 'created_at', m.created_at, 'image_path', m.image_path,
                                                'audio_path', m.audio_path, 'audio_ms', m.audio_ms,
                                                'driver_reaction', m.driver_reaction, 'admin_reaction', m.admin_reaction,
                                                'auto', m.auto) order by m.created_at, m.id)
            from (select * from public.support_messages where driver_id = p_driver
                  order by created_at desc, id desc limit least(greatest(coalesce(p_limit, 100), 1), 200)) m), '[]'::jsonb))
    from (select 1) one
    left join public.support_threads t on t.driver_id = p_driver;
$$;
revoke all on function public.support_thread_json(uuid, integer) from public, anon, authenticated;

-- Opening the conversation marks the administration's replies read, and says when.
create or replace function public.support_my_thread(p_limit integer default 100) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); result jsonb;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) then raise exception 'unregistered' using errcode = '42501'; end if;
    update public.support_threads set driver_unread = 0, driver_read_at = now() where driver_id = v_uid;
    result := public.support_thread_json(v_uid, p_limit);
    return result;
end $$;
revoke all on function public.support_my_thread(integer) from public, anon;
grant execute on function public.support_my_thread(integer) to authenticated;

create or replace function public.admin_support_thread(p_driver uuid, p_limit integer default 200) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare result jsonb;
begin
    perform public.require_admin();
    if p_driver is null or not exists (select 1 from public.drivers where id = p_driver) then
        raise exception 'unknown_driver' using errcode = '22023';
    end if;
    update public.support_threads set admin_unread = 0, admin_read_at = now() where driver_id = p_driver;
    result := public.support_thread_json(p_driver, p_limit) || (
        select jsonb_build_object('driver_name', d.full_name, 'driver_phone', d.phone,
                                  'last_app_version', t.last_app_version, 'last_correlation_id', t.last_correlation_id)
        from public.drivers d left join public.support_threads t on t.driver_id = d.id where d.id = p_driver);
    return result;
end $$;
revoke all on function public.admin_support_thread(uuid, integer) from public, anon;
grant execute on function public.admin_support_thread(uuid, integer) to authenticated;

-- A driver message with words, a photo or a voice note. Older apps keep calling it with the four
-- original arguments, which still match.
drop function if exists public.support_send(uuid, text, text, text);
create or replace function public.support_send(p_client_id uuid, p_body text default null, p_app_version text default null,
    p_correlation_id text default null, p_image_path text default null, p_audio_path text default null, p_audio_ms integer default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_body text := btrim(coalesce(p_body, '')); v_id uuid; v_status text; v_existed boolean;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) then raise exception 'unregistered' using errcode = '42501'; end if;
    if p_client_id is null or char_length(v_body) > 1000
       or (char_length(v_body) = 0 and p_image_path is null and p_audio_path is null)
       or not private.support_file_ok(v_uid, p_image_path, 'jpg') or not private.support_file_ok(v_uid, p_audio_path, 'm4a')
       or (p_audio_path is not null and (p_audio_ms is null or p_audio_ms not between 500 and 120000)) then
        raise exception 'invalid_message' using errcode = '22023';
    end if;
    if p_app_version is not null and p_app_version !~ '^[A-Za-z0-9._-]{1,32}$' then raise exception 'invalid_message' using errcode = '22023'; end if;
    if p_correlation_id is not null and p_correlation_id !~ '^[a-f0-9]{16,64}$' then raise exception 'invalid_message' using errcode = '22023'; end if;

    v_existed := exists (select 1 from public.support_threads where driver_id = v_uid);
    insert into public.support_threads (driver_id) values (v_uid) on conflict (driver_id) do nothing;
    select status into v_status from public.support_threads where driver_id = v_uid for update;
    select id into v_id from public.support_messages where driver_id = v_uid and client_id = p_client_id;
    if v_id is not null then return jsonb_build_object('id', v_id, 'duplicate', true); end if;
    if (select count(*) from public.support_messages
        where driver_id = v_uid and sender = 'driver' and created_at > now() - interval '1 hour') >= 20 then
        raise exception 'rate_limited' using errcode = 'PT429';
    end if;

    insert into public.support_messages (driver_id, client_id, sender, body, image_path, audio_path, audio_ms)
    values (v_uid, p_client_id, 'driver', v_body, p_image_path, p_audio_path, case when p_audio_path is null then null else p_audio_ms end)
    on conflict (driver_id, client_id) do nothing
    returning id into v_id;
    if v_id is null then
        select id into v_id from public.support_messages where driver_id = v_uid and client_id = p_client_id;
        return jsonb_build_object('id', v_id, 'duplicate', true);
    end if;
    if not v_existed or v_status = 'closed' then
        insert into public.support_messages (driver_id, client_id, sender, body, auto, created_at)
        values (v_uid, gen_random_uuid(), 'admin',
                'استلمنا رسالتك ✅ سيرد عليك فريق سبّاق هنا في أقرب وقت خلال ساعات العمل، وسيصلك إشعار عند الرد.',
                true, now() + interval '1 millisecond');
    end if;
    update public.support_threads
    set status = 'open', admin_unread = admin_unread + 1, last_message_at = now(),
        last_app_version = coalesce(p_app_version, last_app_version),
        last_correlation_id = coalesce(p_correlation_id, last_correlation_id)
    where driver_id = v_uid;
    return jsonb_build_object('id', v_id, 'duplicate', false, 'reopened', v_status = 'closed');
end $$;
revoke all on function public.support_send(uuid, text, text, text, text, text, integer) from public, anon;
grant execute on function public.support_send(uuid, text, text, text, text, text, integer) to authenticated;

-- An administration reply with words, a photo or a voice note (files in the driver's folder).
drop function if exists public.admin_support_reply(uuid, uuid, text);
create or replace function public.admin_support_reply(p_driver uuid, p_client_id uuid, p_body text default null,
    p_image_path text default null, p_audio_path text default null, p_audio_ms integer default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_body text := btrim(coalesce(p_body, '')); v_id uuid; v_preview text;
begin
    perform public.require_admin();
    if p_driver is null or not exists (select 1 from public.drivers where id = p_driver) then
        raise exception 'unknown_driver' using errcode = '22023';
    end if;
    if p_client_id is null or char_length(v_body) > 1000
       or (char_length(v_body) = 0 and p_image_path is null and p_audio_path is null)
       or not private.support_file_ok(p_driver, p_image_path, 'jpg') or not private.support_file_ok(p_driver, p_audio_path, 'm4a')
       or (p_audio_path is not null and (p_audio_ms is null or p_audio_ms not between 500 and 120000)) then
        raise exception 'invalid_message' using errcode = '22023';
    end if;
    insert into public.support_threads (driver_id) values (p_driver) on conflict (driver_id) do nothing;
    insert into public.support_messages (driver_id, client_id, sender, body, admin_id, image_path, audio_path, audio_ms)
    values (p_driver, p_client_id, 'admin', v_body, auth.uid(), p_image_path, p_audio_path,
            case when p_audio_path is null then null else p_audio_ms end)
    on conflict (driver_id, client_id) do nothing
    returning id into v_id;
    if v_id is null then
        select id into v_id from public.support_messages where driver_id = p_driver and client_id = p_client_id;
        return jsonb_build_object('id', v_id, 'duplicate', true);
    end if;
    update public.support_threads
    set status = 'open', driver_unread = driver_unread + 1, last_message_at = now()
    where driver_id = p_driver;
    v_preview := private.support_preview(v_body, p_image_path, p_audio_path);
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by, expires_at)
    values (p_driver, 'رد جديد من دعم سبّاق', case when char_length(v_preview) < 2 then 'رد جديد' else v_preview end
            || case when char_length(v_body) > 140 then '…' else '' end,
            'info', 'open_support', auth.uid(), now() + interval '30 days');
    return jsonb_build_object('id', v_id, 'duplicate', false);
end $$;
revoke all on function public.admin_support_reply(uuid, uuid, text, text, text, integer) from public, anon;
grant execute on function public.admin_support_reply(uuid, uuid, text, text, text, integer) to authenticated;

-- One emoji per side on a message; null takes it back.
create or replace function public.support_react(p_message_id uuid, p_reaction text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if p_reaction is not null and p_reaction not in ('👍', '❤️', '😂', '😮', '😢', '🙏') then
        raise exception 'invalid_reaction' using errcode = '22023';
    end if;
    update public.support_messages set driver_reaction = p_reaction where id = p_message_id and driver_id = auth.uid();
    if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.support_react(uuid, text) from public, anon;
grant execute on function public.support_react(uuid, text) to authenticated;

create or replace function public.admin_support_react(p_message_id uuid, p_reaction text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_reaction is not null and p_reaction not in ('👍', '❤️', '😂', '😮', '😢', '🙏') then
        raise exception 'invalid_reaction' using errcode = '22023';
    end if;
    update public.support_messages set admin_reaction = p_reaction where id = p_message_id;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_support_react(uuid, text) from public, anon;
grant execute on function public.admin_support_react(uuid, text) to authenticated;

-- The inbox previews a photo or a voice note in words.
create or replace function public.admin_support_threads(p_status text default 'open', p_limit integer default 100) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare result jsonb;
begin
    perform public.require_admin();
    if p_status is not null and p_status not in ('open', 'closed') then raise exception 'invalid_status' using errcode = '22023'; end if;
    select coalesce(jsonb_agg(jsonb_build_object(
            'driver_id', t.driver_id, 'driver_name', d.full_name, 'driver_phone', d.phone, 'status', t.status,
            'admin_unread', t.admin_unread, 'last_message_at', t.last_message_at,
            'last_app_version', t.last_app_version, 'last_correlation_id', t.last_correlation_id,
            'last_message', (select jsonb_build_object('sender', m.sender, 'body', private.support_preview(m.body, m.image_path, m.audio_path))
                             from public.support_messages m where m.driver_id = t.driver_id and not m.auto
                             order by m.created_at desc, m.id desc limit 1))
            order by t.admin_unread > 0 desc, t.last_message_at desc), '[]'::jsonb)
    into result
    from (select * from public.support_threads
          where p_status is null or status = p_status
          order by admin_unread > 0 desc, last_message_at desc
          limit least(greatest(coalesce(p_limit, 100), 1), 200)) t
    join public.drivers d on d.id = t.driver_id;
    return result;
end $$;
revoke all on function public.admin_support_threads(text, integer) from public, anon;
grant execute on function public.admin_support_threads(text, integer) to authenticated;

-- The «support» bucket: private, a photo (JPEG) or a voice note (AAC in MP4) up to 2 MB. A driver
-- writes, reads and deletes only their own folder; the administration reads and writes every folder.
do $$
begin
    if exists (select 1 from information_schema.tables where table_schema = 'storage' and table_name = 'objects') then
        insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
        values ('support', 'support', false, 2097152, array['image/jpeg', 'audio/mp4', 'audio/aac', 'audio/m4a'])
        on conflict (id) do update set public = false, file_size_limit = excluded.file_size_limit,
            allowed_mime_types = excluded.allowed_mime_types;
        drop policy if exists support_files_insert on storage.objects;
        create policy support_files_insert on storage.objects for insert to authenticated
            with check (bucket_id = 'support' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin()));
        drop policy if exists support_files_read on storage.objects;
        create policy support_files_read on storage.objects for select to authenticated
            using (bucket_id = 'support' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin()));
        -- Deleting the account deletes the driver's support files first (the app does it).
        drop policy if exists support_files_delete on storage.objects;
        create policy support_files_delete on storage.objects for delete to authenticated
            using (bucket_id = 'support' and (storage.foldername(name))[1] = auth.uid()::text);
    end if;
end $$;
