-- 0124 (owner, 2026-11-22: «نفذ الثلاثة»): administrators' roles. Every administrator could do everything —
-- delete and block accounts, publish the engine, push an update — so a support agent had the owner's power. An
-- administrator now has a role: «full» (every existing one, and the default, so nothing changes for them), «support»
-- (drivers, their journey and notes, support and diagnosis) or «payments» (drivers, transfer requests, revenue and
-- activation codes).
--
-- One gate decides it, public.is_admin(), which every administration function and policy already asks. A full
-- administrator passes as before. A limited one passes only inside a call to a function its role lists, named by the
-- request path PostgREST sets for the transaction (request.path = '/rpc/<function>'); anything else — another
-- function, a table read, a job, an unknown path — is refused. The role's support or receipt files are opened by
-- storage policies of their own. Only a full administrator changes roles; no one changes their own, and the last
-- full administrator stays full. Published panels keep working: they read is_admin and admin_session_status as before.

alter table public.admins add column if not exists role text not null default 'full';
alter table public.admins drop constraint if exists admins_role_check;
alter table public.admins add constraint admins_role_check check (role in ('full', 'support', 'payments'));

create table if not exists private.admin_role_functions (
    role text not null check (role in ('support', 'payments')),
    fn   text not null check (fn ~ '^[a-z0-9_]{1,63}$'),
    primary key (role, fn)
);
alter table private.admin_role_functions enable row level security;
revoke all on private.admin_role_functions from public, anon, authenticated;

insert into private.admin_role_functions (role, fn)
select r, f from (values
    -- Every limited role: the panel's entry check and home page.
    ('support', 'is_admin'), ('support', 'admin_session_status'), ('support', 'admin_home'),
    ('payments', 'is_admin'), ('payments', 'admin_session_status'), ('payments', 'admin_home'),
    -- Support: drivers, their journey and notes, support, diagnosis, a message to one driver.
    ('support', 'admin_driver_list'), ('support', 'admin_driver_detail'), ('support', 'admin_driver_journey'),
    ('support', 'admin_driver_journeys'), ('support', 'admin_journey_contact'), ('support', 'admin_journey_guide'),
    ('support', 'admin_stuck_drivers'), ('support', 'admin_driver_notes'), ('support', 'admin_add_driver_note'),
    ('support', 'admin_delete_driver_note'), ('support', 'admin_support_inbox'), ('support', 'admin_support_older'),
    ('support', 'admin_support_react'), ('support', 'admin_support_reply'), ('support', 'admin_support_set_status'),
    ('support', 'admin_support_thread'), ('support', 'admin_support_threads'), ('support', 'admin_offer_telemetry_for_driver'),
    ('support', 'admin_driver_versions'), ('support', 'admin_login_health'), ('support', 'admin_announce_to_driver'),
    ('support', 'admin_driver_zone_limit'),
    -- Payments: drivers, transfer requests, revenue and activation codes (not the bank details).
    ('payments', 'admin_driver_list'), ('payments', 'admin_driver_detail'), ('payments', 'admin_driver_notes'),
    ('payments', 'admin_add_driver_note'), ('payments', 'admin_delete_driver_note'), ('payments', 'admin_payment_requests'),
    ('payments', 'admin_review_payment'), ('payments', 'admin_revenue_report'), ('payments', 'admin_code_stats'),
    ('payments', 'admin_generate_codes'), ('payments', 'admin_export_codes'), ('payments', 'admin_revoke_code'),
    ('payments', 'admin_grant_days'), ('payments', 'admin_clear_file')
) v(r, f)
on conflict do nothing;

-- The caller's role, null for an account that is no administrator (storage policies and the panel read it).
create or replace function public.admin_role() returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select role from public.admins where user_id = auth.uid()
$$;
revoke all on function public.admin_role() from public, anon;
grant execute on function public.admin_role() to authenticated;

create or replace function public.is_admin() returns boolean
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_role text; v_fn text;
begin
    select a.role into v_role from public.admins a where a.user_id = auth.uid();
    if v_role is null then return false; end if;
    if v_role = 'full' then return true; end if;
    v_fn := substring(coalesce(current_setting('request.path', true), '') from '^/rpc/([a-z0-9_]+)$');
    return v_fn is not null and exists (select 1 from private.admin_role_functions f where f.role = v_role and f.fn = v_fn);
end $$;

-- 0003's entry check, with the role and what it may call (null: everything).
create or replace function public.admin_session_status() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_role text;
begin
    perform public.require_admin();
    v_role := public.admin_role();
    return jsonb_build_object('is_admin', true, 'role', v_role,
        'functions', case when v_role = 'full' then null else
            (select coalesce(jsonb_agg(fn order by fn), '[]'::jsonb) from private.admin_role_functions where role = v_role) end);
end $$;
revoke all on function public.admin_session_status() from public, anon;
grant execute on function public.admin_session_status() to authenticated;

-- 0030's list, with each administrator's role.
create or replace function public.admin_list_admins() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('user_id', a.user_id, 'email', u.email, 'phone', u.phone,
                'last_sign_in', u.last_sign_in_at, 'me', a.user_id = auth.uid(), 'role', a.role) order by u.email nulls last)
            from public.admins a left join auth.users u on u.id = a.user_id), '[]'::jsonb);
end $$;
revoke all on function public.admin_list_admins() from public, anon;
grant execute on function public.admin_list_admins() to authenticated;

create or replace function public.admin_set_admin_role(p_user uuid, p_role text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_before text;
begin
    perform public.require_admin();
    if public.admin_role() is distinct from 'full' then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_role is null or p_role not in ('full', 'support', 'payments') then raise exception 'bad_role' using errcode = '22023'; end if;
    if p_user = auth.uid() then raise exception 'own_role' using errcode = '22023'; end if;
    -- One change at a time, so two demotions cannot leave no full administrator.
    perform 1 from public.admins where role = 'full' for update;
    select role into v_before from public.admins where user_id = p_user;
    if v_before is null then raise exception 'not_found' using errcode = 'P0002'; end if;
    if v_before = 'full' and p_role <> 'full' and (select count(*) from public.admins where role = 'full') <= 1 then
        raise exception 'last_full_admin' using errcode = '22023';
    end if;
    update public.admins set role = p_role where user_id = p_user;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'admin_set_role', p_user::text, jsonb_build_object('from', v_before, 'to', p_role));
    return jsonb_build_object('ok', true, 'role', p_role);
end $$;
revoke all on function public.admin_set_admin_role(uuid, text) from public, anon;
grant execute on function public.admin_set_admin_role(uuid, text) to authenticated;

-- 0030's removal, which also keeps one full administrator: removing the last one would leave limited ones only, and
-- no one could change roles again. Removing an administrator is a full administrator's act.
create or replace function public.admin_remove_admin(p_user uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if public.admin_role() is distinct from 'full' then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_user is null then return jsonb_build_object('ok', false, 'error', 'bad_user'); end if;
    if p_user = auth.uid() then return jsonb_build_object('ok', false, 'error', 'self'); end if;
    -- Two administrators removing each other at once must not leave none.
    lock table public.admins in share row exclusive mode;
    if (select count(*) from public.admins) <= 1 then return jsonb_build_object('ok', false, 'error', 'last_admin'); end if;
    if exists (select 1 from public.admins where user_id = p_user and role = 'full')
       and (select count(*) from public.admins where role = 'full') <= 1 then
        return jsonb_build_object('ok', false, 'error', 'last_full_admin');
    end if;
    delete from public.admins where user_id = p_user;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_admin'); end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'remove_admin', p_user::text, '{}'::jsonb);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_remove_admin(uuid) from public, anon;
grant execute on function public.admin_remove_admin(uuid) to authenticated;

-- The role's attachments, which the storage API opens without a request path.
do $$
begin
    if exists (select 1 from information_schema.tables where table_schema = 'storage' and table_name = 'objects') then
        drop policy if exists support_files_role_read on storage.objects;
        create policy support_files_role_read on storage.objects for select to authenticated
            using (bucket_id = 'support' and public.admin_role() = 'support');
        drop policy if exists support_files_role_insert on storage.objects;
        create policy support_files_role_insert on storage.objects for insert to authenticated
            with check (bucket_id = 'support' and public.admin_role() = 'support');
        drop policy if exists receipts_role_read on storage.objects;
        create policy receipts_role_read on storage.objects for select to authenticated
            using (bucket_id = 'receipts' and public.admin_role() = 'payments');
    end if;
end $$;
