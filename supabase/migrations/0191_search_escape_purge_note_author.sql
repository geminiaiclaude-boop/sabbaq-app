-- Gemini 279 #167, #172, #175.
-- #167: the drivers' search replaced a backslash with itself, so a name searched with a backslash read the next
-- character as escaped (a\b matched ab) instead of the backslash itself. It is doubled now, as 0129 does.

create or replace function private.admin_driver_picked(r record, p_search text, p_filter text) returns boolean
language plpgsql stable set search_path = pg_catalog, public as $$
declare v_search text := nullif(btrim(coalesce(p_search, '')), '');
begin
    -- A missing name or phone is no match (NULL), as admin_driver_list's where clause takes it: never «not excluded».
    if not coalesce(v_search is null
            or r.full_name ilike '%' || replace(replace(replace(v_search, '\', '\\'), '%', '\%'), '_', '\_') || '%'
            or (v_search ~* '^[0-9a-f]{6,32}$' and replace(r.id::text, '-', '') like lower(v_search) || '%')
            or (char_length(ltrim(regexp_replace(v_search, '[^0-9]', '', 'g'), '0')) >= 3
                and regexp_replace(coalesce(r.phone, ''), '[^0-9]', '', 'g')
                    like '%' || ltrim(regexp_replace(v_search, '[^0-9]', '', 'g'), '0') || '%'), false) then
        return false;
    end if;
    return coalesce(case coalesce(p_filter, 'all')
        when 'all' then true
        when 'subscribed' then r.plan = 'subscribed'
        when 'trial' then r.plan = 'trial'
        when 'expired' then r.plan = 'expired'
        when 'none' then r.plan = 'none'
        when 'monitoring' then r.live = 'monitoring'
        when 'online' then r.live in ('monitoring', 'online')
        when 'offline' then r.live in ('offline', 'never')
        when 'pending' then r.status = 'pending'
        when 'banned' then r.status = 'banned'
        when 'expiring' then r.plan in ('subscribed', 'trial') and greatest(coalesce(r.pro_until, '-infinity'), coalesce(r.trial_until, '-infinity'))
                                 <= now() + interval '3 days'
        when 'awaiting_payment' then exists (select 1 from public.payment_requests q where q.driver_id = r.id and q.status = 'pending')
        when 'new' then r.created_at > now() - interval '24 hours'
        else false
    end, false);
end $$;

-- #172: an announcement stopped by an administrator with no end date (active = false, ends_at null) was kept forever
-- with its views; it goes 180 days after it was made, as an ended one goes 180 days after its end.
create or replace function private.purge_housekeeping() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v jsonb := '{}'::jsonb; n integer;
begin
    if not pg_try_advisory_xact_lock(hashtext('purge_housekeeping')) then return jsonb_build_object('busy', true); end if;
    delete from public.audit_log where at < now() - interval '400 days'; get diagnostics n = row_count; v := v || jsonb_build_object('audit_log', n);
    delete from private.autoheal_log where at < now() - interval '90 days'; get diagnostics n = row_count; v := v || jsonb_build_object('autoheal_log', n);
    delete from public.driver_journey_contacts where created_at < now() - interval '365 days'; get diagnostics n = row_count; v := v || jsonb_build_object('journey_contacts', n);
    delete from public.announcements where (ends_at is not null and ends_at < now() - interval '180 days')
        or (not active and ends_at is null and created_at < now() - interval '180 days');
    get diagnostics n = row_count; v := v || jsonb_build_object('announcements', n);
    delete from private.phone_access_attempts where at < now() - interval '2 days'; get diagnostics n = row_count; v := v || jsonb_build_object('phone_access_attempts', n);
    perform private.tries_trim();
    return v;
end $$;
revoke all on function private.purge_housekeeping() from public, anon, authenticated;

-- #175: the audit line of a deleted note names its author, as its comment said (0122), never its text.
create or replace function public.admin_delete_driver_note(p_id bigint) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_driver uuid; v_author uuid;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    -- A limited administrator deletes their own notes; a full one any (audit 06 F-04: support erased the owner's notes).
    if coalesce(public.admin_role(), 'full') <> 'full'
       and exists (select 1 from private.driver_admin_notes where id = p_id and author is distinct from auth.uid()) then
        raise exception 'not_your_note' using errcode = '22023';
    end if;
    delete from private.driver_admin_notes where id = p_id returning driver_id, author into v_driver, v_author;
    if v_driver is null then raise exception 'not_found' using errcode = 'P0002'; end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'driver_note_delete', v_driver::text, jsonb_build_object('note', p_id, 'author', v_author));
    return private.driver_notes_of(v_driver);
end $$;

-- #167: the one-call exports (20 000 rows in one answer) are closed; the administration app reads the files page by page
-- (admin_export_drivers_page, admin_export_audit_page), and no other caller is left.
revoke all on function public.admin_export_drivers() from public, anon, authenticated;
revoke all on function public.admin_export_audit(integer, text, text) from public, anon, authenticated;
