-- 0039: the administration deletes an account permanently from the driver's page (owner, 2026-11-06).
-- Both ways of deleting share private.erase_account, so an account deleted by the administration
-- leaves what a self-deleted one leaves: no row keyed to it, a de-identified audit trail, and one-way
-- digests that stop the identity from taking a second trial. An administrator's account is refused:
-- the role is removed first (admin_remove_admin, which protects the last administrator).
-- Stored files do not go with the rows; the app deletes them first (SupabaseClient.adminDeleteDriverFiles).

-- The rows an erasure removes must not be written back into the audit log by the administrator's
-- own trigger: its copy of each row names the driver the erasure is removing. The flag is local to
-- the erasing transaction, and no client can set it.
create or replace function private.audit_admin_change() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb := to_jsonb(coalesce(new, old));
begin
    if current_setting('sabbaq.erasing_account', true) = 'on' then return coalesce(new, old); end if;
    if auth.uid() is null or not public.is_admin() then return coalesce(new, old); end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), lower(tg_table_name) || '_' || lower(tg_op),
            coalesce(v_row ->> 'id', v_row ->> 'driver_id', v_row ->> 'key', v_row ->> 'text_key'),
            v_row - 'body' - 'value' - 'google_api_key' - 'places_api_key' - 'nodes');
    return coalesce(new, old);
end $$;
revoke all on function private.audit_admin_change() from public, anon, authenticated;

-- The digests that stop a second trial are written by a trigger on the auth row, not by the deleting
-- function, so every route leaves them: the app, the administration, the dashboard, or plain SQL.
create or replace function private.tombstone_deleted_account() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if exists (select 1 from public.trial_claims c where c.account_id = old.id) then
        insert into public.deleted_identity_tombstones (identity_hash, kind)
        select v.identity_hash, v.kind
        from public.verified_identity_digests(old.id) v
        where v.identity_hash is not null
        on conflict (identity_hash) do nothing;

        insert into public.deleted_identity_tombstones (identity_hash, kind)
        select distinct public.identity_digest('device', d), 'device'
        from (
            select c.reported_device_id from public.trial_device_claims c where c.account_id = old.id
            union
            select c.reported_device_id from public.trial_claims c where c.account_id = old.id
            union
            select dr.device_id from public.drivers dr where dr.id = old.id
        ) as devices(d)
        where public.identity_digest('device', d) is not null
        on conflict (identity_hash) do nothing;
    end if;
    return old;
end $$;
revoke all on function private.tombstone_deleted_account() from public, anon, authenticated;
drop trigger if exists auth_users_tombstone_deleted on auth.users;
create trigger auth_users_tombstone_deleted before delete on auth.users
    for each row execute function private.tombstone_deleted_account();

-- Returns whether the account had consumed a trial. The caller has locked the auth row.
create or replace function private.erase_account(p_uid uuid) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_had_trial boolean;
begin
    v_had_trial := exists (select 1 from public.trial_claims c where c.account_id = p_uid);

    -- The only reference without a delete rule: a former administrator's generated codes.
    update public.activation_codes set created_by = null where created_by = p_uid;
    update public.audit_log set actor = null where actor = p_uid;
    update public.audit_log set target = null where target = p_uid::text;
    update public.audit_log set detail = null where detail::text like '%' || p_uid::text || '%';

    perform set_config('sabbaq.erasing_account', 'on', true);
    delete from auth.users where id = p_uid;
    perform set_config('sabbaq.erasing_account', 'off', true);
    return v_had_trial;
end $$;
revoke all on function private.erase_account(uuid) from public, anon, authenticated;

create or replace function public.delete_my_account(p_confirmation text) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid       uuid := auth.uid();
    v_had_trial boolean;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;
    if p_confirmation is distinct from 'DELETE' then
        return jsonb_build_object('ok', false, 'error', 'confirmation_required');
    end if;
    -- Admin accounts own generated activation codes and the admin role itself;
    -- removing one is an operator decision, never a self-service tap.
    if exists (select 1 from public.admins a where a.user_id = v_uid) then
        return jsonb_build_object('ok', false, 'error', 'admin_account');
    end if;

    perform 1 from auth.users u where u.id = v_uid for update;
    if not found then
        return jsonb_build_object('ok', false, 'error', 'not_found');
    end if;

    v_had_trial := private.erase_account(v_uid);
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'account_deleted', null, jsonb_build_object('trial_consumed', v_had_trial));
    return jsonb_build_object('ok', true);
end;
$$;
revoke all on function public.delete_my_account(text) from public, anon, authenticated;
grant execute on function public.delete_my_account(text) to authenticated;

-- What stops the administration deleting this account, or null.
create or replace function private.account_deletion_refusal(p_uid uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select case
        when not exists (select 1 from auth.users u where u.id = p_uid) then 'not_found'
        when p_uid = auth.uid() then 'self'
        when exists (select 1 from public.admins a where a.user_id = p_uid) then 'admin_account'
    end;
$$;
revoke all on function private.account_deletion_refusal(uuid) from public, anon, authenticated;

-- What the deletion would take with it, for the administrator to read before confirming.
create or replace function public.admin_account_deletion_check(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_refusal text;
begin
    perform public.require_admin();
    v_refusal := private.account_deletion_refusal(p_driver);
    if v_refusal is not null then return jsonb_build_object('ok', false, 'error', v_refusal); end if;
    return jsonb_build_object(
        'ok', true,
        'active_subscription', exists (select 1 from public.drivers d where d.id = p_driver and d.pro_until > now()),
        'approved_transfers', (select count(*) from public.payment_requests p where p.driver_id = p_driver and p.status = 'approved'),
        'pending_transfers', (select count(*) from public.payment_requests p where p.driver_id = p_driver and p.status = 'pending'),
        'support_messages', (select count(*) from public.support_messages m where m.driver_id = p_driver),
        'referrals', (select count(*) from public.drivers d where d.referred_by = p_driver)
    );
end $$;
revoke all on function public.admin_account_deletion_check(uuid) from public, anon;
grant execute on function public.admin_account_deletion_check(uuid) to authenticated;

create or replace function public.admin_delete_account(p_driver uuid, p_confirmation text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_refusal   text;
    v_approved  bigint;
    v_paid      boolean;
    v_had_trial boolean;
begin
    perform public.require_admin();
    if p_confirmation is distinct from 'DELETE' then
        return jsonb_build_object('ok', false, 'error', 'confirmation_required');
    end if;
    -- Locked before the check, so the account cannot become an administrator's in between.
    perform 1 from auth.users u where u.id = p_driver for update;
    v_refusal := private.account_deletion_refusal(p_driver);
    if v_refusal is not null then return jsonb_build_object('ok', false, 'error', v_refusal); end if;

    select count(*) into v_approved from public.payment_requests p where p.driver_id = p_driver and p.status = 'approved';
    v_paid := exists (select 1 from public.drivers d where d.id = p_driver and d.has_ever_paid);
    v_had_trial := private.erase_account(p_driver);
    -- The acting administrator stays on record; nothing here identifies the deleted account.
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'admin_account_deleted', null,
            jsonb_build_object('trial_consumed', v_had_trial, 'has_paid', coalesce(v_paid, false), 'approved_transfers', v_approved));
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_delete_account(uuid, text) from public, anon;
grant execute on function public.admin_delete_account(uuid, text) to authenticated;
