-- 0041: the administration blocks a person, not only an account (owner, 2026-11-06). Banning an
-- account stops that account; a competitor opens a new Google account on the same phone and is back.
-- This keeps a blocklist of one-way digests of what identifies the person — the bound device, every
-- device a trial was claimed on, the hardware fingerprint (0040), and the verified email and phone —
-- so any account that signs in with any of them is refused access, now and in the future. The ledger
-- holds digests only; no raw identifier, and a deletion of the account never empties it.
--
-- A collateral account (a second account the blocked person opens on a blocked device) is refused
-- DURABLY: the first match records a row in private.block_collateral, keyed to the matched blocklist
-- digest with ON DELETE CASCADE. Every gate (license_status, start_trial, transfer_device) refuses an
-- account that has such a row, so the refusal does not depend on a client-reported identifier each
-- call, and holds under the offline lease. Lifting the block deletes the digests, the cascade frees
-- the collateral rows, and the account works again. Only admin_block_account writes drivers.status.

create table if not exists private.blocklist (
    digest     text primary key check (digest ~ '^[0-9a-f]{64}$'),
    kind       text not null check (kind in ('device', 'fingerprint', 'email', 'phone')),
    reason     text check (reason is null or char_length(reason) <= 200),
    blocked_by uuid references auth.users (id) on delete set null,
    blocked_at timestamptz not null default now()
);
revoke all on private.blocklist from public, anon, authenticated;

-- A durable record that this account was refused because it matched a blocklist digest. Keyed to the
-- digest with ON DELETE CASCADE, so lifting the block (deleting the digest) frees the account.
create table if not exists private.block_collateral (
    account_id uuid not null references auth.users (id) on delete cascade,
    digest     text not null references private.blocklist (digest) on delete cascade,
    matched_at timestamptz not null default now(),
    primary key (account_id, digest)
);
revoke all on private.block_collateral from public, anon, authenticated;

-- Every table in private has row level security. These four reach no client role; only
-- security-definer functions read them, and their owner bypasses it. 0040 left its two out.
alter table private.account_fingerprints enable row level security;
alter table private.trial_fingerprint_claims enable row level security;
alter table private.blocklist enable row level security;
alter table private.block_collateral enable row level security;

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

-- The blocklist digests this account, on this device, matches right now (its own digests plus the
-- device and fingerprint it presents this call).
create or replace function private.matched_block_digests(p_uid uuid, p_device text)
returns table (digest text)
language sql stable security definer set search_path = pg_catalog, public as $$
    select b.digest from private.blocklist b
    where b.digest in (
        select digest from private.person_digests(p_uid)
        union select public.identity_digest('device', p_device)
        union select f.fingerprint from private.account_fingerprints f where f.account_id = p_uid
    );
$$;
revoke all on function private.matched_block_digests(uuid, text) from public, anon, authenticated;

-- Whether this account is refused, and recording it durably the first time it matches so later calls
-- refuse even offline-then-online and from any gate. Returns true for a refused account. Writes, so a
-- gate calls it as a statement, never inside a read-only query.
create or replace function private.account_refused(p_uid uuid, p_device text) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if exists (select 1 from private.block_collateral bc where bc.account_id = p_uid) then
        return true;
    end if;
    if exists (select 1 from private.matched_block_digests(p_uid, p_device)) then
        insert into private.block_collateral (account_id, digest)
        select p_uid, digest from private.matched_block_digests(p_uid, p_device)
        on conflict do nothing;
        return true;
    end if;
    return false;
end $$;
revoke all on function private.account_refused(uuid, text) from public, anon, authenticated;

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
    -- The blocked account is its own collateral, so it is refused everywhere, not only by its status.
    insert into private.block_collateral (account_id, digest)
    select p_driver, d.digest from private.person_digests(p_driver) d on conflict do nothing;

    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'block_account', p_driver::text, jsonb_build_object('digests', v_n, 'reason', v_reason));
    -- The instant push makes the blocked phone re-check at once and lose access.
    perform private.push_kick();
    return jsonb_build_object('ok', true, 'digests', v_n);
end $$;
revoke all on function public.admin_block_account(uuid, text) from public, anon;
grant execute on function public.admin_block_account(uuid, text) to authenticated;

-- Lifts the block: removes this person's digests from the blocklist (the cascade frees every collateral
-- account that matched only them) and restores the account. Only digests no other deliberately blocked
-- account still needs are removed, so unblocking one person never frees another.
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
-- the refusal is recorded durably (account_refused), and the account is reported banned for this call.
-- Nothing else changes.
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

    -- A blocked person is refused on any account. The refusal is recorded durably (block_collateral,
    -- freed by the cascade when the block is lifted) and only reported as banned for this call; the
    -- collateral account's own status is never written, so it works again the instant the block lifts.
    if v_d.id is not null and v_d.status not in ('rejected', 'banned') and private.account_refused(v_uid, v_device) then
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

-- start_trial (0004) with the block guard: a blocked person gets no trial on any account.
create or replace function public.start_trial(p_device_id text, p_version_code integer) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid             uuid := auth.uid();
    v_device          text;
    v_d               public.drivers%rowtype;
    v_policy          public.commercial_policy%rowtype;
    v_claim           public.trial_claims%rowtype;
    v_device_inserted text;
    v_device_owner    uuid;
    v_now             timestamptz := now();
    v_until           timestamptz;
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
    if p_version_code is null or p_version_code < 1 then
        raise exception 'bad_version_code' using errcode = '22023';
    end if;
    if not public.is_supported_customer_identity(v_uid) then
        raise exception 'unsupported_or_unverified_identity' using errcode = '42501';
    end if;

    -- FOR SHARE serialises the policy snapshot with an administrative UPDATE.
    select * into v_policy from public.commercial_policy where singleton for share;
    if not found then
        raise exception 'commercial_policy_missing' using errcode = '55000';
    end if;
    if not v_policy.trial_enabled then
        return jsonb_build_object('ok', false, 'created', false, 'error', 'trial_disabled');
    end if;

    -- The account-row lock makes repeated/concurrent claims idempotent.
    select * into v_d from public.drivers where id = v_uid for update;
    if not found then
        return jsonb_build_object('ok', false, 'created', false, 'error', 'unregistered');
    end if;
    if v_d.status in ('rejected', 'banned') then
        return jsonb_build_object('ok', false, 'created', false, 'error', v_d.status::text);
    end if;
    -- A blocked person is refused a trial on any account (0041).
    if private.account_refused(v_uid, v_device) then
        return jsonb_build_object('ok', false, 'created', false, 'error', 'banned');
    end if;
    if v_d.device_id is not null and v_d.device_id <> v_device then
        return jsonb_build_object('ok', false, 'created', false, 'error', 'device_mismatch');
    end if;
    if coalesce(v_d.pro_until, '-infinity'::timestamptz) > v_now then
        return jsonb_build_object('ok', false, 'created', false, 'error', 'paid_license_active');
    end if;

    select * into v_claim from public.trial_claims where account_id = v_uid;
    if found then
        -- A retry is an idempotent acknowledgement, never a renewed trial. The
        -- client must call license_status because this acknowledgement is no lease.
        return jsonb_build_object(
            'ok', true,
            'created', false,
            'trial_until', v_claim.trial_until
        );
    end if;

    insert into public.trial_device_claims (reported_device_id, account_id)
    values (v_device, v_uid)
    on conflict (reported_device_id) do nothing
    returning reported_device_id into v_device_inserted;
    if v_device_inserted is null then
        select account_id into v_device_owner
        from public.trial_device_claims
        where reported_device_id = v_device;
        return jsonb_build_object('ok', false, 'created', false,
                                  'error', 'device_trial_already_claimed');
    end if;

    v_until := v_now + make_interval(days => v_policy.trial_days);
    insert into public.trial_claims (
        account_id, reported_device_id, policy_trial_days, claimed_at, trial_until, source
    ) values (v_uid, v_device, v_policy.trial_days, v_now, v_until, 'start_trial');

    update public.drivers
    set trial_until = v_until,
        status = 'active',
        device_id = coalesce(device_id, v_device),
        device_bound_at = coalesce(device_bound_at, v_now),
        app_version = p_version_code,
        last_seen_at = v_now
    where id = v_uid;
    if v_d.device_id is null then
        insert into public.audit_log (actor, action, target)
        values (v_uid, 'device_bound', v_uid::text);
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (v_uid, 'start_trial', v_uid::text,
            jsonb_build_object('days', v_policy.trial_days, 'trial_until', v_until));

    return jsonb_build_object('ok', true, 'created', true, 'trial_until', v_until);
end;
$$;
-- transfer_device (0007) with the block guard.
create or replace function public.transfer_device(p_device_id text) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid    uuid := auth.uid();
    v_device text;
    v_d      public.drivers%rowtype;
    v_recent integer;
    v_oldest timestamptz;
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

    select * into v_d from public.drivers where id = v_uid for update;
    if not found then
        return jsonb_build_object('ok', false, 'error', 'unregistered');
    end if;
    if v_d.status in ('rejected', 'banned') then
        return jsonb_build_object('ok', false, 'error', 'account_blocked');
    end if;
    -- A blocked person cannot move a blocked account to a new device (0041).
    if private.account_refused(v_uid, v_device) then
        return jsonb_build_object('ok', false, 'error', 'account_blocked');
    end if;

    -- Already here (or never bound): nothing to move and nothing counted.
    if v_d.device_id is null or v_d.device_id = v_device then
        update public.drivers
        set device_id = v_device, device_bound_at = coalesce(device_bound_at, now())
        where id = v_uid;
        return jsonb_build_object('ok', true, 'transferred', false);
    end if;

    select count(*), min(a.at) into v_recent, v_oldest
    from public.audit_log a
    where a.actor = v_uid and a.action = 'device_transferred' and a.at > now() - interval '30 days';
    if v_recent >= 2 then
        return jsonb_build_object('ok', false, 'error', 'transfer_limit',
                                  'retry_after', v_oldest + interval '30 days');
    end if;

    update public.drivers set device_id = v_device, device_bound_at = now() where id = v_uid;
    insert into public.audit_log (actor, action, target)
    values (v_uid, 'device_transferred', v_uid::text);
    return jsonb_build_object('ok', true, 'transferred', true);
end;
$$;
