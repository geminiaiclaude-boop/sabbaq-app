-- Audit report 14 (authentication, licences and blocks), 2026-11-26.

-- C-01: a blocked person or phone signed up again (a number, a device or a fingerprint in the block list) and got a
-- session; the sign-up's own device and fingerprint were no part of the person a block takes.
-- H-03: fingerprints past the five kept, still the person's (read by blocks and trials); 50 an account at most.
create table if not exists private.account_fingerprint_overflow (
    account_id uuid not null references auth.users (id) on delete cascade,
    fingerprint text not null check (fingerprint ~ '^[0-9a-f]{64}$'),
    reported_at timestamptz not null default now(),
    primary key (account_id, fingerprint)
);
alter table private.account_fingerprint_overflow enable row level security;
revoke all on private.account_fingerprint_overflow from public, anon, authenticated;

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
    select pa.fingerprint, 'fingerprint' from private.phone_accounts pa where pa.user_id = p_uid and pa.fingerprint is not null
    union
    -- The fingerprints the phone reported past the five kept (audit 14 H-03).
    select af.fingerprint, 'fingerprint' from private.account_fingerprints af where af.account_id = p_uid and af.fingerprint is not null
    union
    select o.fingerprint, 'fingerprint' from private.account_fingerprint_overflow o where o.account_id = p_uid;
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

-- H-02: a blocked account's token reads none of the engine's profiles, its own row or its receipts while it lives (up
-- to an hour after the block). ensure_driver_profile stays open: it runs at every sign-in, and refusing it would show
-- the blocked driver a sign-in failure instead of «حسابك موقوف»; app_update_info is the public release, served to anyone
-- by the public download page and bucket.
drop policy if exists profiles_read on public.ride_profiles;
create policy profiles_read on public.ride_profiles for select to authenticated
    using (public.is_admin() or (enabled and public.account_not_blocked()));
drop policy if exists drivers_read on public.drivers;
create policy drivers_read on public.drivers for select to authenticated
    using (public.is_admin() or (id = auth.uid() and public.account_not_blocked()));
do $$
begin
    if to_regclass('storage.objects') is not null then
        drop policy if exists receipts_read on storage.objects;
        create policy receipts_read on storage.objects for select to authenticated
            using (bucket_id = 'receipts' and (public.is_admin()
                or ((storage.foldername(name))[1] = auth.uid()::text and public.account_not_blocked())));
    end if;
end $$;

-- H-03: five made-up fingerprints sent first filled the account's history, and the phone's real one was then dropped
-- unseen: no trial claim, no block. The count runs under the driver's row; past five the fingerprint is still the
-- account's last (account_fingerprints, which a block takes, person_digests above), it still claims the trial, and a
-- blocked one blocks the account at once; the cap reached is told in the audit once a day.
create or replace function public.report_device_fingerprint(p_fingerprint text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_capped boolean;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'account_blocked' using errcode = '42501'; end if;
    if p_fingerprint is null or p_fingerprint !~ '^[0-9a-f]{64}$' then
        raise exception 'bad_fingerprint' using errcode = '22023';
    end if;
    perform 1 from public.drivers where id = v_uid for update;
    v_capped := not exists (select 1 from private.account_fingerprint_history h where h.account_id = v_uid and h.fingerprint = p_fingerprint)
        and (select count(*) from private.account_fingerprint_history h where h.account_id = v_uid) >= 5;
    if v_capped then
        if exists (select 1 from private.account_fingerprint_overflow o where o.account_id = v_uid and o.fingerprint = p_fingerprint)
           or (select count(*) from private.account_fingerprint_overflow o where o.account_id = v_uid) < 50 then
            insert into private.account_fingerprint_overflow (account_id, fingerprint) values (v_uid, p_fingerprint)
            on conflict (account_id, fingerprint) do update set reported_at = now();
        else
            -- Fifty made-up fingerprints: nothing more is taken from this account, and the administration is told.
            insert into public.audit_log (actor, action, target)
            select v_uid, 'fingerprint_cap_hit', v_uid::text
            where not exists (select 1 from public.audit_log l where l.action = 'fingerprint_cap_hit' and l.target = v_uid::text
                              and l.at > now() - interval '1 day');
            return jsonb_build_object('ok', false, 'error', 'too_many_fingerprints');
        end if;
        if not exists (select 1 from public.audit_log l where l.action = 'fingerprint_cap_hit' and l.target = v_uid::text
                       and l.at > now() - interval '1 day') then
            insert into public.audit_log (actor, action, target) values (v_uid, 'fingerprint_cap_hit', v_uid::text);
        end if;
    else
        insert into private.account_fingerprint_history (account_id, fingerprint) values (v_uid, p_fingerprint)
        on conflict (account_id, fingerprint) do nothing;
    end if;
    insert into private.account_fingerprints (account_id, fingerprint) values (v_uid, p_fingerprint)
    on conflict (account_id) do update set fingerprint = excluded.fingerprint, reported_at = now();
    if exists (select 1 from public.trial_claims c where c.account_id = v_uid and c.source <> 'deleted_identity') then
        insert into private.trial_fingerprint_claims (fingerprint) values (p_fingerprint) on conflict (fingerprint) do nothing;
    end if;
    if exists (select 1 from private.blocklist b where b.digest = p_fingerprint) then
        insert into private.block_collateral (account_id, digest) values (v_uid, p_fingerprint) on conflict do nothing;
        perform private.sign_out_account(v_uid);
        return jsonb_build_object('ok', false, 'error', 'account_blocked');
    end if;
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.report_device_fingerprint(text) from public, anon;
grant execute on function public.report_device_fingerprint(text) to authenticated;

-- H-04: only the last fingerprint was claimed with a check; two accounts on one phone whose last fingerprints differed
-- (one sent a second) each took a trial at the same moment. Every fingerprint of the account is claimed, in one order
-- (no deadlock between two such claims), and one already taken by another account refuses this trial; the ones claimed
-- are the same phone's and stay spent.
create or replace function public.reject_deleted_device_trial() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_expected int; v_inserted int;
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
    with fps as (
        select h.fingerprint from private.account_fingerprint_history h where h.account_id = new.account_id
        union select f.fingerprint from private.account_fingerprints f where f.account_id = new.account_id and f.fingerprint is not null
        union select o.fingerprint from private.account_fingerprint_overflow o where o.account_id = new.account_id
    ), ins as (
        insert into private.trial_fingerprint_claims (fingerprint)
        select fingerprint from fps order by fingerprint
        on conflict (fingerprint) do nothing
        returning 1
    )
    select (select count(*) from fps), (select count(*) from ins) into v_expected, v_inserted;
    if v_inserted < v_expected then return null; end if;
    return new;
end $$;

-- H-05: a limited administrator no longer ends a subscription by negative days. (A blocked account is never
-- extended (0129) nor made an administrator (0129); is_admin does not read the block list: an administrator cannot be
-- blocked (admin_account), and a match by a shared phone would lock the owner out of the panel.)
create or replace function public.admin_grant_days(p_driver uuid, p_days integer) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_days is null or p_days not between -3660 and 3660 or p_days = 0 then
        raise exception 'bad_days' using errcode = '22023';
    end if;
    if abs(p_days) > 24 * 31 and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'limited_days' using errcode = '22023';
    end if;
    -- Days taken away end or shorten a subscription, which the payments role does not do (admin_end_access is not
    -- its); a full administrator's (audit 14 H-05).
    if p_days < 0 and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'full_admin_only' using errcode = '42501';
    end if;
    if p_days > 0 and p_driver = auth.uid() and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'self_grant' using errcode = '22023';
    end if;
    if p_days > 0 and (private.account_blocked(p_driver)
                       or exists (select 1 from public.drivers where id = p_driver and status in ('banned', 'rejected'))) then
        raise exception 'driver_blocked' using errcode = '22023';
    end if;
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), case when p_days > 0 then coalesce(trial_until, now()) else now() end) + make_interval(days => p_days),
        status = case when p_days > 0 and status = 'pending' then 'active'::public.driver_status else status end
    where id = p_driver;
    if not found then
        raise exception 'no_driver' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'grant_days', p_driver::text, jsonb_build_object('days', p_days));
end $$;
revoke all on function public.admin_grant_days(uuid, integer) from public, anon;
grant execute on function public.admin_grant_days(uuid, integer) to authenticated;
