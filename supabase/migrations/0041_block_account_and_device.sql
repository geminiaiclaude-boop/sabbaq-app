-- 0041: the administration blocks a person, not only an account (owner, 2026-11-06). Banning an
-- account stops that account; a competitor opens a new Google account on the same phone and is back.
-- This keeps a blocklist of one-way digests of what identifies the person — the bound device, every
-- device a trial was claimed on, the hardware fingerprint (0040), and the verified email and phone —
-- so any account that signs in with any of them is refused access, now and in the future. The ledger
-- holds digests only; no raw identifier, and a deletion of the account never empties it.

create table if not exists private.blocklist (
    digest     text primary key check (digest ~ '^[0-9a-f]{64}$'),
    kind       text not null check (kind in ('device', 'fingerprint', 'email', 'phone')),
    reason     text check (reason is null or char_length(reason) <= 200),
    blocked_by uuid references auth.users (id) on delete set null,
    blocked_at timestamptz not null default now()
);
revoke all on private.blocklist from public, anon, authenticated;

-- Every digest that identifies this account's person: its verified email and phone, every device it
-- bound or claimed a trial on, and its hardware fingerprint. verified_identity_digests (0005) covers
-- only a provider-verified email or a confirmed Saudi phone, so a typed, unverified value is never
-- blocked and an innocent third party is never caught by it.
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
    select f.fingerprint, 'fingerprint' from private.account_fingerprints f where f.account_id = p_uid;
$$;
revoke all on function private.person_digests(uuid) from public, anon, authenticated;

-- Is this account, on this device, blocked? The signed-in account's own digests, plus the device it
-- presents right now and its fingerprint, measured against the blocklist.
create or replace function private.identity_is_blocked(p_uid uuid, p_device text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (
        select 1 from private.blocklist b
        where b.digest in (
            select digest from private.person_digests(p_uid)
            union select public.identity_digest('device', p_device)
            union select f.fingerprint from private.account_fingerprints f where f.account_id = p_uid
        )
    );
$$;
revoke all on function private.identity_is_blocked(uuid, text) from public, anon, authenticated;

create or replace function public.admin_block_account(p_driver uuid, p_reason text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_reason text := nullif(btrim(coalesce(p_reason, '')), ''); v_n int;
begin
    perform public.require_admin();
    if v_reason is not null and char_length(v_reason) > 200 then raise exception 'bad_reason' using errcode = '22023'; end if;
    -- An administrator is refused first, so the operator is told to remove the admin role rather than
    -- a confusing «not_found» when the admin account has no driver row.
    if exists (select 1 from public.admins a where a.user_id = p_driver) then
        return jsonb_build_object('ok', false, 'error', 'admin_account');
    end if;
    if not exists (select 1 from public.drivers d where d.id = p_driver) then
        return jsonb_build_object('ok', false, 'error', 'not_found');
    end if;

    update public.drivers set status = 'banned', note = coalesce(v_reason, note) where id = p_driver;
    insert into private.blocklist (digest, kind, reason, blocked_by)
    select d.digest, d.kind, v_reason, auth.uid() from private.person_digests(p_driver) d
    on conflict (digest) do update set reason = coalesce(excluded.reason, private.blocklist.reason);
    get diagnostics v_n = row_count;

    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'block_account', p_driver::text, jsonb_build_object('digests', v_n, 'reason', v_reason));
    -- The instant push makes the blocked phone re-check at once and lose access.
    perform private.push_kick();
    return jsonb_build_object('ok', true, 'digests', v_n);
end $$;
revoke all on function public.admin_block_account(uuid, text) from public, anon;
grant execute on function public.admin_block_account(uuid, text) to authenticated;

-- Lifts the block: removes this person's digests from the blocklist and restores the account. Only
-- digests no other blocked account still needs are removed, so unblocking one never frees another.
create or replace function public.admin_unblock_account(p_driver uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if not exists (select 1 from public.drivers d where d.id = p_driver) then
        return jsonb_build_object('ok', false, 'error', 'not_found');
    end if;
    delete from private.blocklist b
    where b.digest in (select digest from private.person_digests(p_driver))
      and not exists (
          select 1 from public.drivers other
          join private.person_digests(other.id) pd on pd.digest = b.digest
          where other.status = 'banned' and other.id <> p_driver
      );
    update public.drivers set status = 'active' where id = p_driver and status = 'banned';
    insert into public.audit_log (actor, action, target)
    values (auth.uid(), 'unblock_account', p_driver::text);
    perform private.push_kick();
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_unblock_account(uuid) from public, anon;
grant execute on function public.admin_unblock_account(uuid) to authenticated;

-- license_status (on 0040) with one addition: a blocked person is refused on any account they open,
-- and the account they open is marked banned so the block holds even if the server is asked offline
-- later. Nothing else changes.
create or replace function public.license_status(p_device_id text, p_version_code integer default null) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid            uuid := auth.uid();
    v_device         text;
    v_d              public.drivers%rowtype;
    v_policy         public.commercial_policy%rowtype;
    v_state          text;
    v_valid_until    timestamptz;
    v_paid_active    boolean := false;
    v_trial_active   boolean := false;
    v_trial_eligible boolean := false;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;
    if p_device_id is null or octet_length(p_device_id) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;
    v_device := btrim(p_device_id);
    if octet_length(v_device) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;
    if p_version_code is not null and p_version_code < 1 then
        raise exception 'bad_version_code' using errcode = '22023';
    end if;

    select * into v_policy from public.commercial_policy where singleton;
    if not found then
        raise exception 'commercial_policy_missing' using errcode = '55000';
    end if;
    select * into v_d from public.drivers where id = v_uid for update;

    -- A blocked person is refused whatever account they sign in with. The refusal is live, not written
    -- to the account: a collateral account that shares a blocked device must work again the instant the
    -- block is lifted, and must never keep the block alive for itself. Only admin_block_account writes
    -- status = 'banned', and only to the account it was aimed at.
    if v_d.id is not null and v_d.status not in ('rejected', 'banned') and private.identity_is_blocked(v_uid, v_device) then
        v_d.status := 'banned';
    end if;

    if not found then
        v_state := 'unregistered';
    elsif v_d.status in ('rejected', 'banned') then
        v_state := v_d.status::text;
    else
        if v_d.device_id is null then
            update public.drivers
            set device_id = v_device, device_bound_at = now()
            where id = v_uid;
            insert into public.audit_log (actor, action, target)
            values (v_uid, 'device_bound', v_uid::text);
            v_d.device_id := v_device;
        end if;

        if v_d.device_id <> v_device then
            v_state := 'device_mismatch';
        else
            v_paid_active := coalesce(v_d.pro_until, '-infinity'::timestamptz) > now();
            v_trial_active := v_policy.trial_enabled
                              and coalesce(v_d.trial_until, '-infinity'::timestamptz) > now();
            if v_d.status = 'pending' then
                v_state := 'pending';
            elsif v_paid_active then
                v_state := 'active';
                v_valid_until := v_d.pro_until;
            elsif v_trial_active then
                v_state := 'trial';
                v_valid_until := v_d.trial_until;
            else
                v_state := 'expired';
            end if;
        end if;

        v_trial_eligible := v_d.status not in ('rejected', 'banned')
                            and v_d.device_id = v_device
                            and not v_paid_active
                            and public.is_supported_customer_identity(v_uid)
                            and not exists (
                                select 1 from public.trial_claims c where c.account_id = v_uid
                            )
                            and not private.device_trial_taken(v_uid, v_device);
    end if;

    if v_d.id is not null then
        update public.drivers
        set last_seen_at = now(), app_version = coalesce(p_version_code, app_version)
        where id = v_uid;
    end if;

    return jsonb_build_object(
        'state', v_state,
        'valid_until', v_valid_until,
        'server_time', now(),
        'grace_hours', public.config_int('offline_grace_hours'),
        'min_version_code', public.config_int('min_version_code'),
        'full_name', v_d.full_name,
        'announcement', (select value #>> '{}' from public.app_config where key = 'announcement'),
        'trial_until', v_d.trial_until,
        'pro_until', v_d.pro_until,
        'trial_eligible', v_trial_eligible,
        'trial_enabled', v_policy.trial_enabled,
        'trial_days', v_policy.trial_days
    );
end;
$$;
