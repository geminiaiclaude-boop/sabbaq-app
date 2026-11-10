-- 0040: one free trial per phone (owner, 2026-11-06). The device ledger trusted one identifier, the
-- Android id, which a factory reset or a different signing key replaces, and it lost a device when the
-- account moved away from it. This adds a second, hardware-derived identifier the phone reports as a
-- one-way digest, in a ledger no deletion can empty, and closes the move. A phone that reports nothing
-- (an older app, or no DRM on the device) keeps the Android-id check and is not refused for that.
-- A modified app can still lie about both: no client-reported identifier can stop that.

create table if not exists private.account_fingerprints (
    account_id  uuid primary key references auth.users (id) on delete cascade,
    fingerprint text not null check (fingerprint ~ '^[0-9a-f]{64}$'),
    reported_at timestamptz not null default now()
);
-- No reference to an account, on purpose: deleting the account must not give the phone a new trial.
create table if not exists private.trial_fingerprint_claims (
    fingerprint text primary key check (fingerprint ~ '^[0-9a-f]{64}$'),
    claimed_at  timestamptz not null default now()
);
revoke all on private.account_fingerprints, private.trial_fingerprint_claims from public, anon, authenticated;

-- A phone that used a trial stays in the ledger whichever account reports it, so a trial taken before
-- this migration fills the ledger as those phones update.
create or replace function public.report_device_fingerprint(p_fingerprint text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid();
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if p_fingerprint is null or p_fingerprint !~ '^[0-9a-f]{64}$' then
        raise exception 'bad_fingerprint' using errcode = '22023';
    end if;
    insert into private.account_fingerprints (account_id, fingerprint) values (v_uid, p_fingerprint)
    on conflict (account_id) do update set fingerprint = excluded.fingerprint, reported_at = now();
    if exists (select 1 from public.trial_claims c where c.account_id = v_uid and c.source <> 'deleted_identity') then
        insert into private.trial_fingerprint_claims (fingerprint) values (p_fingerprint) on conflict (fingerprint) do nothing;
    end if;
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.report_device_fingerprint(text) from public, anon;
grant execute on function public.report_device_fingerprint(text) to authenticated;

-- Whether this account on this device may not take a trial: another account claimed the device, a
-- deleted account did, or the phone's fingerprint already has a trial.
create or replace function private.device_trial_taken(p_uid uuid, p_device text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.trial_device_claims c where c.reported_device_id = p_device and c.account_id <> p_uid)
        or exists (select 1 from public.deleted_identity_tombstones t where t.identity_hash = public.identity_digest('device', p_device))
        or exists (select 1 from private.account_fingerprints f join private.trial_fingerprint_claims l on l.fingerprint = f.fingerprint
                   where f.account_id = p_uid);
$$;
revoke all on function private.device_trial_taken(uuid, text) from public, anon, authenticated;

-- start_trial treats a skipped device claim as "device_trial_already_claimed"; skipping here reuses
-- that path. The ledger insert decides between two accounts claiming at the same moment. An account
-- that already has its trial is only recording a device it moved to (below), so nothing refuses it.
create or replace function public.reject_deleted_device_trial() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_fingerprint text; v_won text;
begin
    if exists (
        select 1 from public.deleted_identity_tombstones t
        where t.identity_hash = public.identity_digest('device', new.reported_device_id)
    ) then
        return null;
    end if;
    if exists (select 1 from public.trial_claims c where c.account_id = new.account_id) then
        return new;
    end if;
    select f.fingerprint into v_fingerprint from private.account_fingerprints f where f.account_id = new.account_id;
    if v_fingerprint is not null then
        insert into private.trial_fingerprint_claims (fingerprint) values (v_fingerprint)
        on conflict (fingerprint) do nothing
        returning fingerprint into v_won;
        if v_won is null then return null; end if;
    end if;
    return new;
end $$;
revoke all on function public.reject_deleted_device_trial() from public, anon, authenticated;

-- An account that used its trial and moves to another device takes the claim with it; otherwise the
-- device it moved to could still give a second account a trial.
create or replace function private.claim_device_on_move() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if octet_length(new.device_id) between 16 and 256
       and exists (select 1 from public.trial_claims c where c.account_id = new.id and c.source <> 'deleted_identity') then
        insert into public.trial_device_claims (reported_device_id, account_id) values (new.device_id, new.id)
        on conflict (reported_device_id) do nothing;
    end if;
    return new;
end $$;
revoke all on function private.claim_device_on_move() from public, anon, authenticated;
drop trigger if exists drivers_claim_device_on_move on public.drivers;
create trigger drivers_claim_device_on_move after update of device_id on public.drivers
    for each row when (new.device_id is not null and new.device_id is distinct from old.device_id)
    execute function private.claim_device_on_move();

-- Two accounts on one phone are one person for a referral reward too.
create or replace function private.referral_same_person(p_a uuid, p_b uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select case
        when exists (select 1 from public.drivers a, public.drivers b
                     where a.id = p_a and b.id = p_b and a.phone is not null and a.phone = b.phone) then 'same_phone'
        when exists (select 1 from public.drivers a, public.drivers b
                     where a.id = p_a and b.id = p_b and a.device_id is not null and a.device_id = b.device_id) then 'same_device'
        when exists (select 1 from public.trial_device_claims ca join public.trial_device_claims cb
                         on ca.reported_device_id = cb.reported_device_id
                     where ca.account_id = p_a and cb.account_id = p_b) then 'same_device'
        when exists (select 1 from public.trial_device_claims c join public.drivers d on d.id = p_b
                     where c.account_id = p_a and c.reported_device_id = d.device_id) then 'same_device'
        when exists (select 1 from public.trial_device_claims c join public.drivers d on d.id = p_a
                     where c.account_id = p_b and c.reported_device_id = d.device_id) then 'same_device'
        when exists (select 1 from private.account_fingerprints a join private.account_fingerprints b on a.fingerprint = b.fingerprint
                     where a.account_id = p_a and b.account_id = p_b) then 'same_device'
        else null end
$$;

-- Unchanged but for trial_eligible, which now agrees with what start_trial would answer: the app no
-- longer offers a trial the server is about to refuse.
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
        -- valid_until is a safe lease boundary, not merely the stored trial date.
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
