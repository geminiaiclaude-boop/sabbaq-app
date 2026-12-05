-- 0128: Gemini audit report 05 (the administration app): its server parts.

-- H-03: the activation codes list as a function. A limited administrator passes is_admin() only inside a function its
-- role lists (0124, by the request path), so the panel's direct read of activation_codes always came back empty for
-- «payments», who may generate, export and revoke codes. Same rows, order and page as that read.
create or replace function public.admin_list_codes(p_limit int default 51, p_offset int default 0) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_limit is null or p_limit not between 1 and 201 or p_offset is null or p_offset not between 0 and 10000000 then
        raise exception 'invalid_page' using errcode = '22023';
    end if;
    return coalesce((
        select jsonb_agg(jsonb_build_object(
                   'code', c.code, 'days', c.days, 'batch', c.batch, 'redeemed_by', c.redeemed_by,
                   'redeemed_at', c.redeemed_at, 'revoked', c.revoked, 'created_at', c.created_at)
               order by c.created_at desc, c.code)
        from (select * from public.activation_codes order by created_at desc, code limit p_limit offset p_offset) c
    ), '[]'::jsonb);
end $$;
revoke all on function public.admin_list_codes(int, int) from public, anon;
grant execute on function public.admin_list_codes(int, int) to authenticated;

-- H-06: what the roles' own pages call. «Support» owns complaint diagnosis (the fleet view and the search by support
-- id) and the support conversations' files; «payments» the receipts. Codes for both are listed above.
insert into private.admin_role_functions (role, fn) values
    ('payments', 'admin_list_codes'),
    ('support', 'admin_offer_telemetry'), ('support', 'admin_offer_telemetry_overview'),
    ('support', 'admin_clear_file')
on conflict do nothing;

-- One role clears only its own files: support the conversations' photos and voice notes, payments the receipts.
create or replace function public.admin_clear_file(p_kind text, p_id text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_path text; v_driver uuid; v_role text := public.admin_role();
begin
    perform public.require_admin();
    if (v_role = 'support' and p_kind = 'receipt') or (v_role = 'payments' and p_kind <> 'receipt') then
        raise exception 'role_scope' using errcode = '42501';
    end if;
    if p_kind = 'receipt' then
        if p_id !~ '^[0-9]{1,18}$' then raise exception 'invalid_id' using errcode = '22023'; end if;
        select receipt_path, driver_id into v_path, v_driver from public.payment_requests where id = p_id::bigint for update;
        if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
        update public.payment_requests set receipt_path = null where id = p_id::bigint;
    elsif p_kind in ('support_image', 'support_audio') then
        if p_id !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then raise exception 'invalid_id' using errcode = '22023'; end if;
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

-- The stored file after its row was cleared: the storage API carries no request path, so is_admin() refused the limited
-- roles and the file stayed behind with nothing pointing at it. Only a file no row names any more.
do $$
begin
    if exists (select 1 from information_schema.tables where table_schema = 'storage' and table_name = 'objects') then
        drop policy if exists support_files_role_delete on storage.objects;
        create policy support_files_role_delete on storage.objects for delete to authenticated
            using (bucket_id = 'support' and public.admin_role() = 'support'
                   and not exists (select 1 from public.support_messages m where m.image_path = name or m.audio_path = name));
        drop policy if exists receipts_role_delete on storage.objects;
        create policy receipts_role_delete on storage.objects for delete to authenticated
            using (bucket_id = 'receipts' and public.admin_role() = 'payments' and not public.receipt_in_use(name));
    end if;
end $$;
