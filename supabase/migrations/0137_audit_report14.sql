-- Audit report 14 (authentication, licences and blocks), 2026-11-26.

-- C-01: a blocked person or phone signed up again (a number, a device or a fingerprint in the block list) and got a
-- session; the sign-up's own device and fingerprint were no part of the person a block takes.
create or replace function private.identity_blocked(p_phone text, p_device_digest text, p_fingerprint text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from private.blocklist b where b.digest in (public.identity_digest('phone', p_phone), p_device_digest, p_fingerprint))
$$;
revoke all on function private.identity_blocked(text, text, text) from public, anon, authenticated;

create or replace function private.person_digests(p_uid uuid)
returns table (digest text, kind text)
language sql stable security definer set search_path = pg_catalog, public as $$
    select v.identity_hash, v.kind from public.verified_identity_digests(p_uid) v where v.identity_hash is not null
    union
    select public.identity_digest('device', d), 'device' from (
        select device_id d from public.drivers where id = p_uid and device_id is not null
        union select reported_device_id from public.trial_device_claims where account_id = p_uid
        union select reported_device_id from public.trial_claims where account_id = p_uid and reported_device_id is not null
    ) s where public.identity_digest('device', d) is not null
    union
    select f.fingerprint, 'fingerprint' from private.account_fingerprint_history f where f.account_id = p_uid
    union
    -- The device and fingerprint a phone sign-up bound (audit 14 C-01), before any license call wrote them elsewhere.
    select pa.device_digest, 'device' from private.phone_accounts pa where pa.user_id = p_uid and pa.device_digest is not null
    union
    select pa.fingerprint, 'fingerprint' from private.phone_accounts pa where pa.user_id = p_uid and pa.fingerprint is not null;
$$;
revoke all on function private.person_digests(uuid) from public, anon, authenticated;

create or replace function public.phone_access_bind(p_phone text, p_user uuid, p_device text, p_fingerprint text, p_password text, p_full_name text)
returns jsonb language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text := private.phone_e164(p_phone);
    v_name text := left(btrim(coalesce(p_full_name, '')), 80);
begin
    if v_phone is null or p_user is null or not private.phone_password_ok(p_password) then
        return jsonb_build_object('ok', false, 'error', 'bad_request');
    end if;
    perform pg_advisory_xact_lock(hashtext('phone:' || v_phone));
    -- Under the same lock as set_my_phone (audit A7-04): the check before, in phone_access_decide, ran in another
    -- transaction, so a number added to another account in between was bound twice.
    if private.phone_taken(v_phone, p_user, true) then return jsonb_build_object('ok', false, 'error', 'taken'); end if;
    -- Under the lock again (audit 14 C-01): a block written between the decision and this call is still honoured.
    if private.identity_blocked(v_phone, case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end,
                                case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end) then
        return jsonb_build_object('ok', false, 'error', 'blocked');
    end if;
    insert into private.phone_accounts (phone, user_id, password_hash, device_digest, fingerprint, last_login_at)
    values (v_phone, p_user, extensions.crypt(p_password, extensions.gen_salt('bf', 10)),
            case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end,
            case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end, now());
    insert into public.drivers (id, full_name, phone) values (p_user, nullif(v_name, ''), v_phone)
    on conflict (id) do update set phone = coalesce(public.drivers.phone, excluded.phone),
                                   full_name = coalesce(public.drivers.full_name, excluded.full_name);
    -- The phone's fingerprint is the account's from its first minute (audit 14 C-01): a block takes it with the rest.
    if p_fingerprint ~ '^[0-9a-f]{64}$' then
        insert into private.account_fingerprint_history (account_id, fingerprint) values (p_user, p_fingerprint)
        on conflict (account_id, fingerprint) do update set reported_at = now();
    end if;
    insert into public.audit_log (actor, action, target) values (p_user, 'phone_register', p_user::text);
    return jsonb_build_object('ok', true);
exception when unique_violation then
    return jsonb_build_object('ok', false, 'error', 'taken');
end $$;
revoke all on function public.phone_access_bind(text, uuid, text, text, text, text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_bind(text, uuid, text, text, text, text) to service_role';
    end if;
end $$;
