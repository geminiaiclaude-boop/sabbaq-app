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
            -- Not stored, but a blocked one still blocks and a trial still claims it.
            if exists (select 1 from public.trial_claims c where c.account_id = v_uid and c.source <> 'deleted_identity') then
                insert into private.trial_fingerprint_claims (fingerprint) values (p_fingerprint) on conflict (fingerprint) do nothing;
            end if;
            if exists (select 1 from private.blocklist b where b.digest = p_fingerprint) then
                insert into private.block_collateral (account_id, digest) values (v_uid, p_fingerprint) on conflict do nothing;
                perform private.sign_out_account(v_uid);
                return jsonb_build_object('ok', false, 'error', 'account_blocked');
            end if;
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

-- M-01: the day's five requests were counted before any lock; parallel ones all passed.
create or replace function public.submit_payment_request(p_months integer, p_reference text, p_receipt_path text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); s public.payment_settings; v_ref text; v_id bigint; v_status text; v_country text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    -- The driver's row is held first: parallel requests count one after another (audit 14 M-01).
    select status::text into v_status from public.drivers where id = v_uid for update;
    if v_status is null then return jsonb_build_object('ok', false, 'error', 'no_driver'); end if;
    if v_status in ('rejected', 'banned') then return jsonb_build_object('ok', false, 'error', v_status); end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'banned'); end if;
    v_country := coalesce(private.payment_country(v_uid), 'SA');
    select * into s from public.payment_settings where country = v_country;
    if not coalesce(s.enabled and s.account_name is not null and (s.iban is not null or s.cliq is not null), false) then
        return jsonb_build_object('ok', false, 'error', 'transfer_off');
    end if;
    if p_months is null or p_months not between 1 and 24 then return jsonb_build_object('ok', false, 'error', 'bad_months'); end if;
    v_ref := upper(regexp_replace(coalesce(p_reference, ''), '[[:space:]]', '', 'g'));
    if v_ref !~ '^[A-Z0-9-]{3,40}$' then return jsonb_build_object('ok', false, 'error', 'bad_reference'); end if;
    -- A receipt is the driver's own upload: their folder, one photo name, nothing else.
    if p_receipt_path is not null and p_receipt_path !~ ('^' || v_uid::text || '/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.jpg$') then
        return jsonb_build_object('ok', false, 'error', 'bad_receipt');
    end if;
    if exists (select 1 from public.payment_requests where driver_id = v_uid and status = 'pending') then
        return jsonb_build_object('ok', false, 'error', 'pending_exists');
    end if;
    -- A number already used counts as a request: the five a day bound the «is this number used» answers too.
    if (select count(*) from public.payment_requests where driver_id = v_uid and created_at > now() - interval '1 day')
       + (select count(*) from private.payment_reference_misses where driver_id = v_uid and at > now() - interval '1 day') >= 5 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    -- A photo already behind a live request is not a second one's proof (audit 15 M-04).
    if p_receipt_path is not null and exists (select 1 from public.payment_requests where receipt_path = p_receipt_path and status <> 'rejected') then
        return jsonb_build_object('ok', false, 'error', 'receipt_used');
    end if;
    -- An approved number stays used after its account is deleted (audit 15 H-08, private.used_transfer_references, 0138).
    if to_regclass('private.used_transfer_references') is not null
       and exists (select 1 from private.used_transfer_references u where u.ref_hash = encode(sha256(convert_to('transfer:' || v_ref, 'UTF8')), 'hex')) then
        insert into private.payment_reference_misses (driver_id) values (v_uid);
        return jsonb_build_object('ok', false, 'error', 'reference_used');
    end if;
    if exists (select 1 from public.payment_requests where transfer_reference = v_ref and status <> 'rejected') then
        insert into private.payment_reference_misses (driver_id) values (v_uid);
        return jsonb_build_object('ok', false, 'error', 'reference_used');
    end if;
    begin
        insert into public.payment_requests (driver_id, country, months, amount_minor, currency, discount_pct, transfer_reference, receipt_path)
        values (v_uid, v_country, p_months, private.plan_amount(s, p_months), s.currency, private.plan_discount(s, p_months), v_ref, p_receipt_path)
        returning id into v_id;
    exception when unique_violation then
        -- The checks above raced a concurrent request; the indexes decide.
        return jsonb_build_object('ok', false, 'error', case when exists (select 1 from public.payment_requests
            where transfer_reference = v_ref and status <> 'rejected') then 'reference_used' else 'pending_exists' end);
    end;
    insert into public.audit_log (actor, action, target, detail)
    values (v_uid, 'payment_requested', v_id::text, jsonb_build_object('months', p_months, 'country', v_country));
    return jsonb_build_object('ok', true, 'id', v_id);
end $$;
revoke all on function public.submit_payment_request(integer, text, text) from public, anon;
grant execute on function public.submit_payment_request(integer, text, text) to authenticated;

-- M-02: a moved account stayed signed in on the old phone; a reset device kept its sessions, and a blocked
-- account's reset dropped the device a lifted block must find.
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
        if v_d.device_id is null then
            insert into public.audit_log (actor, action, target) values (v_uid, 'device_bound', v_uid::text);
        end if;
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
    -- The old phone keeps no session of the moved account (audit 14 M-02); this call's own session stays.
    perform private.end_other_sessions(v_uid);
    perform private.push_kick();
    return jsonb_build_object('ok', true, 'transferred', true);
end;
$$;
revoke all on function public.transfer_device(text) from public, anon;
grant execute on function public.transfer_device(text) to authenticated;

create or replace function public.admin_reset_device(p_driver uuid) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if private.account_blocked(p_driver) then raise exception 'account_blocked' using errcode = '42501'; end if;
    update public.drivers set device_id = null, device_bound_at = null where id = p_driver;
    if not found then
        raise exception 'no_driver' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target)
    values (auth.uid(), 'reset_device', p_driver::text);
    -- The phone that held it is signed out; the driver signs in on the new one.
    perform private.sign_out_account(p_driver);
    perform private.push_kick();
end $$;
revoke all on function public.admin_reset_device(uuid) from public, anon;
grant execute on function public.admin_reset_device(uuid) to authenticated;

-- M-03: the phone sign-ins read Supabase's phone provider, which no number-and-password account has since 0060.
create or replace function public.admin_login_health(p_days int default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_since timestamptz := now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30));
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'since', v_since,
        'groups', coalesce((select jsonb_agg(g order by g.last_at desc) from (
            select stage, code, http, provider_code, count(*) n, count(distinct source) devices, max(at) last_at,
                   (array_agg(detail order by at desc) filter (where detail is not null))[1] detail,
                   (array_agg(app_version order by at desc) filter (where app_version is not null))[1] app_version
            from private.login_failures where at >= v_since
            group by stage, code, http, provider_code
            order by max(at) desc limit 40) g), '[]'::jsonb),
        'recent', coalesce((select jsonb_agg(r order by r.at desc) from (
            select at, stage, code, http, provider_code, detail, support_id, app_version, maker, sdk
            from private.login_failures order by at desc limit 30) r), '[]'::jsonb),
        'signins', (select jsonb_build_object(
            'google_users', count(*) filter (where u.raw_app_meta_data -> 'providers' ? 'google'),
            -- A number-and-password account (0060) signs in by e-mail link: its sign-ins are private.phone_accounts'.
            'phone_users', count(*) filter (where (u.raw_app_meta_data -> 'providers' ? 'phone' and u.phone_confirmed_at is not null)
                                           or exists (select 1 from private.phone_accounts pa where pa.user_id = u.id)),
            'last_google', max(u.last_sign_in_at) filter (where u.raw_app_meta_data -> 'providers' ? 'google'),
            'last_phone', greatest(max(u.last_sign_in_at) filter (where u.raw_app_meta_data -> 'providers' ? 'phone'),
                                   (select max(pa.last_login_at) from private.phone_accounts pa)),
            'new_24h', count(*) filter (where u.created_at > now() - interval '24 hours'),
            'signins_24h', count(*) filter (where u.last_sign_in_at > now() - interval '24 hours'))
            from auth.users u)
    );
end;
$$;

-- M-04: ending access wrote a subscription end on an account that never had one.
create or replace function public.admin_end_access(p_driver uuid, p_note text default null) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_note text := nullif(btrim(coalesce(p_note, '')), '');
begin
    perform public.require_admin();
    if v_note is not null and char_length(v_note) > 200 then raise exception 'bad_note' using errcode = '22023'; end if;
    -- A never-paid account keeps no subscription date (audit 14 M-04: it became expired and was renewed in bulk).
    update public.drivers set pro_until = case when pro_until is null then null else least(pro_until, now()) end,
        trial_until = case when trial_until is null then null else least(trial_until, now()) end
    where id = p_driver;
    if not found then raise exception 'no_driver' using errcode = '22023'; end if;
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
    values (p_driver, 'انتهى اشتراكك', coalesce(v_note, 'أنهت الإدارة اشتراكك. للمتابعة جدّد الاشتراك من صفحة حسابي.') || ' Your access was ended.',
        'account', 'open_account', auth.uid());
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'end_access', p_driver::text, jsonb_build_object('note', v_note));
end $$;

-- M-05: lifting a block answered done while a shared digest of another blocked account still refused the driver.
create or replace function public.admin_unblock_account(p_driver uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if not exists (select 1 from public.drivers d where d.id = p_driver) then
        return jsonb_build_object('ok', false, 'error', 'not_found');
    end if;
    -- A banned account's block is lifted by its trigger when the status leaves banned (0043); a refused one by hand.
    if exists (select 1 from public.drivers d where d.id = p_driver and d.status = 'banned') then
        update public.drivers set status = 'active' where id = p_driver;
    else
        perform private.lift_block(p_driver);
    end if;
    insert into public.audit_log (actor, action, target)
    values (auth.uid(), 'unblock_account', p_driver::text);
    perform private.push_kick();
    -- Still refused through another blocked account sharing its phone, number or fingerprint: said, not done.
    if private.account_blocked(p_driver) then
        return jsonb_build_object('ok', false, 'error', 'still_blocked_by_other');
    end if;
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_unblock_account(uuid) from public, anon;
grant execute on function public.admin_unblock_account(uuid) to authenticated;

-- M-06: a self-deletion checked the block before holding the account; refresh tokens of no session outlived
-- the sessions ended.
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
    -- The account and its row are held before the checks: a block written meanwhile is seen (audit 14 M-06).
    perform 1 from auth.users u where u.id = v_uid for update;
    perform 1 from public.drivers d where d.id = v_uid for update;
    if exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'banned') then
        return jsonb_build_object('ok', false, 'error', 'account_blocked');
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
revoke all on function public.delete_my_account(text) from public, anon;
grant execute on function public.delete_my_account(text) to authenticated;

create or replace function private.end_other_sessions(p_uid uuid) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_session text := nullif(current_setting('request.jwt.claims', true), '')::jsonb ->> 'session_id';
begin
    if to_regclass('auth.sessions') is null then return; end if;
    execute 'delete from auth.sessions where user_id = $1 and ($2 is null or id::text <> $2)' using p_uid, v_session;
    -- A refresh token tied to no session goes with them (one tied to a session goes with it).
    if to_regclass('auth.refresh_tokens') is not null then
        execute 'delete from auth.refresh_tokens where user_id::text = $1 and session_id is null' using p_uid::text;
    end if;
end $$;
revoke all on function private.end_other_sessions(uuid) from public, anon, authenticated;

-- M-07: the four signatures 0115 wraps stayed callable, skipping its checks (a stale save, a send twice, an end past
-- 365 days). They stay for the wrappers, which run as their owner; no account calls them directly. The in-app panel of
-- the published drivers' APK (before 0115) used them: the administration app replaces it.
revoke all on function public.admin_set_global_zones(text, boolean, jsonb) from public, anon, authenticated;
revoke all on function public.admin_set_zone_limits(integer, numeric) from public, anon, authenticated;
revoke all on function public.admin_send_notification(uuid, text, text, text, text, timestamptz) from public, anon, authenticated;
revoke all on function public.admin_notify_segment(text, text, text, text, text, timestamptz) from public, anon, authenticated;

-- D-01: functions no app calls. admin_driver_versions and admin_set_config go; the new-driver card and the stuck
-- drivers list (0071, 0086) were replaced by the journey page (0118) and serve no account now, kept as the owner's
-- reference the page's tests compare against. None is in a role's list any more. (register_driver went in 0130.)
drop function if exists public.admin_driver_versions(uuid[]);
drop function if exists public.admin_set_config(text, jsonb);
revoke all on function public.admin_stuck_drivers(integer) from public, anon, authenticated;
revoke all on function public.admin_onboarding_funnel(integer) from public, anon, authenticated;
delete from private.admin_role_functions where fn in ('admin_driver_versions', 'admin_stuck_drivers', 'admin_onboarding_funnel', 'admin_set_config');

-- N-02: an administrator's number is read as the sign-in reads it (07 Jordanian, Arabic-Indic digits).
create or replace function public.admin_add_admin(p_identity text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_id text := btrim(coalesce(p_identity, '')); v_phone text; v_ids uuid[]; v_user uuid; v_email text; v_found_phone text;
begin
    perform public.require_admin();
    if char_length(v_id) not between 5 and 120 then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    if position('@' in v_id) = 0 then
        -- The sign-in's own reading of a number (Arabic-Indic digits, 05 and 07 local forms; audit 14 N-02).
        v_phone := ltrim(private.phone_e164(v_id), '+');
        if v_phone is null then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    end if;
    select array_agg(distinct x.id) into v_ids from (
        select u.id from auth.users u
        where u.last_sign_in_at is not null
          and case when v_phone is null then lower(u.email) = lower(v_id)
                   else regexp_replace(coalesce(u.phone, ''), '[^0-9]', '', 'g') = v_phone end
        union
        select u.id from private.phone_accounts pa join auth.users u on u.id = pa.user_id
        where v_phone is not null and u.last_sign_in_at is not null and pa.phone = '+' || v_phone) x;
    if v_ids is null then return jsonb_build_object('ok', false, 'error', 'no_account'); end if;
    if cardinality(v_ids) > 1 then return jsonb_build_object('ok', false, 'error', 'ambiguous'); end if;
    v_user := v_ids[1];
    if exists (select 1 from public.admins where user_id = v_user) then return jsonb_build_object('ok', false, 'error', 'already_admin'); end if;
    -- A blocked or refused account is never made an administrator (it was, with the full role by default).
    if private.account_blocked(v_user) or exists (select 1 from public.drivers where id = v_user and status in ('banned', 'rejected')) then
        return jsonb_build_object('ok', false, 'error', 'blocked_account');
    end if;
    select u.email, coalesce(u.phone, pa.phone) into v_email, v_found_phone
    from auth.users u left join private.phone_accounts pa on pa.user_id = u.id where u.id = v_user;
    insert into public.admins (user_id) values (v_user);
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'add_admin', v_user::text, jsonb_build_object('identity', coalesce(v_email, v_found_phone)));
    return jsonb_build_object('ok', true, 'user_id', v_user, 'email', v_email, 'phone', v_found_phone);
end $$;
revoke all on function public.admin_add_admin(text) from public, anon;
grant execute on function public.admin_add_admin(text) to authenticated;

-- N-03: a backslash in the search ended the LIKE pattern on an escape (an error); %, _ and \ are literal now.
create or replace function public.admin_driver_list(
    p_search text default null, p_filter text default 'all', p_offset integer default 0, p_limit integer default 50)
returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_search text := nullif(btrim(coalesce(p_search, '')), '');
    v_filter text := coalesce(p_filter, 'all');
    v_items jsonb;
    v_total integer;
    v_counts jsonb;
begin
    perform public.require_admin();
    if v_filter not in ('all', 'subscribed', 'trial', 'expired', 'none', 'monitoring', 'online', 'offline', 'pending', 'banned',
                        'expiring', 'awaiting_payment', 'new') then
        raise exception 'bad_filter' using errcode = '22023';
    end if;
    if p_offset is null or p_offset < 0 or p_limit is null or p_limit not between 1 and 100 then
        raise exception 'bad_page' using errcode = '22023';
    end if;
    if v_search is not null and char_length(v_search) > 40 then raise exception 'bad_search' using errcode = '22023'; end if;

    with rows as materialized (
        select r.*,
               (r.plan in ('subscribed', 'trial') and greatest(coalesce(r.pro_until, '-infinity'), coalesce(r.trial_until, '-infinity'))
                    <= now() + interval '3 days') as ending,
               exists (select 1 from public.payment_requests q where q.driver_id = r.id and q.status = 'pending') as awaiting
        from private.admin_driver_rows() r),
    picked as (
        select * from rows r
        where (v_search is null
               or r.full_name ilike '%' || replace(replace(replace(v_search, '\', '\\'), '%', '\%'), '_', '\_') || '%'
               or (v_search ~* '^[0-9a-f]{6,32}$' and replace(r.id::text, '-', '') like lower(v_search) || '%')
               or (char_length(ltrim(regexp_replace(v_search, '[^0-9]', '', 'g'), '0')) >= 3
                   and regexp_replace(coalesce(r.phone, ''), '[^0-9]', '', 'g')
                       like '%' || ltrim(regexp_replace(v_search, '[^0-9]', '', 'g'), '0') || '%'))
          and case v_filter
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
                when 'expiring' then r.ending
                when 'awaiting_payment' then r.awaiting
                when 'new' then r.created_at > now() - interval '24 hours'
              end
    )
    select
        (select jsonb_build_object(
            'all', count(*),
            'subscribed', count(*) filter (where plan = 'subscribed'),
            'trial', count(*) filter (where plan = 'trial'),
            'expired', count(*) filter (where plan = 'expired'),
            'none', count(*) filter (where plan = 'none'),
            'monitoring', count(*) filter (where live = 'monitoring'),
            'online', count(*) filter (where live in ('monitoring', 'online')),
            'offline', count(*) filter (where live in ('offline', 'never')),
            'pending', count(*) filter (where status = 'pending'),
            'banned', count(*) filter (where status = 'banned'),
            'expiring', count(*) filter (where ending),
            'awaiting_payment', count(*) filter (where awaiting),
            'new', count(*) filter (where created_at > now() - interval '24 hours')) from rows),
        (select count(*) from picked),
        coalesce((select jsonb_agg(to_jsonb(p) - 'ending' - 'awaiting' order by p.last_seen desc nulls last, p.created_at desc, p.id)
                  from (select * from picked order by last_seen desc nulls last, created_at desc, id
                        offset p_offset limit p_limit) p), '[]'::jsonb)
    into v_counts, v_total, v_items;

    return jsonb_build_object('items', v_items, 'total', v_total, 'counts', v_counts,
                              'has_more', p_offset + p_limit < v_total);
end $$;

-- N-05: a confirmed Jordanian number is an identity too, as a Saudi one.
create or replace function public.verified_identity_digests(p_user_id uuid)
returns table (identity_hash text, kind text)
language sql stable security definer set search_path = pg_catalog, public as $$
    select public.identity_digest('phone', u.phone), 'phone'
    from auth.users u
    where u.id = p_user_id and u.phone_confirmed_at is not null and u.phone ~ '^[+]?(9665[0-9]{8}|9627[789][0-9]{7})$'
    union all
    select public.identity_digest('phone', pa.phone), 'phone'
    from private.phone_accounts pa
    -- A password account owns its number (one account per number, 0060): verified or not, it is the identity.
    where pa.user_id = p_user_id
    union all
    select public.identity_digest('email', u.email), 'email'
    from auth.users u
    where u.id = p_user_id and u.email is not null
      and (coalesce(u.raw_app_meta_data ->> 'provider', '') = 'google'
           or coalesce(u.raw_app_meta_data -> 'providers', '[]'::jsonb) ? 'google');
$$;

-- D-03: start_trial read an owner it never used.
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

-- P-01: a driver's page built every driver's row (the security-definer list cannot be inlined) to keep one.
create or replace function private.admin_driver_rows(p_id uuid) returns table (
    id uuid, full_name text, phone text, status text, created_at timestamptz,
    trial_until timestamptz, pro_until timestamptz, plan text,
    device_linked boolean, version_code integer, version_name text,
    heartbeat_at timestamptz, live text, issue text, last_seen timestamptz)
language sql stable security definer set search_path = pg_catalog, public as $$
    select d.id, d.full_name, d.phone, d.status::text, d.created_at,
           d.trial_until, d.pro_until, private.plan_state(d.trial_until, d.pro_until),
           d.device_id is not null, d.app_version, hb.app_version,
           hb.received_at, private.live_state(hb.received_at, hb.detail), hb.reason_code,
           greatest(d.last_seen_at, hb.received_at)
    from public.drivers d
    left join lateral (
        select e.received_at, e.detail, e.reason_code, e.app_version
        from public.offer_telemetry_events e
        where e.ingested_by = d.id and e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=[01](,|$)'
        order by e.received_at desc limit 1
    ) hb on true
    where d.id = p_id
$$;
revoke all on function private.admin_driver_rows(uuid) from public, anon, authenticated;

create or replace function public.admin_driver_detail(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    d public.drivers%rowtype;
    v_row record;
    v_email text;
begin
    perform public.require_admin();
    select * into d from public.drivers where id = p_driver;
    if not found then raise exception 'driver_not_found' using errcode = 'P0002'; end if;
    select * into v_row from private.admin_driver_rows(p_driver) r;
    select u.email into v_email from auth.users u where u.id = p_driver;

    return jsonb_build_object(
        'account', jsonb_build_object(
            'id', d.id, 'full_name', d.full_name, 'phone', d.phone, 'email', v_email,
            'status', d.status, 'note', d.note, 'created_at', d.created_at,
            'device_id', d.device_id, 'device_bound_at', d.device_bound_at,
            'referral_code', d.referral_code, 'max_active_zones', d.max_active_zones,
            -- The country the app itself uses (0066): the phone number, else the network the phone reported, else SA. A
            -- driver signed in with Google in Jordan showed as Saudi here (audit 06 M-07).
            'country', private.driver_country(d.id),
            'country_source', case when regexp_replace(coalesce(d.phone, ''), '[^0-9]', '', 'g') <> '' then 'phone'
                when exists (select 1 from public.offer_telemetry_events e where e.ingested_by = d.id and e.stage = 'DEVICE_INFO'
                             and e.reason_code = 'region' and e.detail ~ '(^|,)cc=(sa|jo)(,|$)') then 'network'
                else 'default' end,
            -- A number registered without a code (0060): unverified until the administration confirms it.
            'phone_account', (select jsonb_build_object('phone', pa.phone, 'verified_at', pa.verified_at, 'created_at', pa.created_at,
                                                       'last_login_at', pa.last_login_at, 'reset_until', case when pa.reset_until > now() then pa.reset_until end)
                              from private.phone_accounts pa where pa.user_id = d.id)),
        'plan', jsonb_build_object(
            'state', v_row.plan, 'trial_until', d.trial_until, 'pro_until', d.pro_until,
            'codes', coalesce((select jsonb_agg(jsonb_build_object('code', c.code, 'days', c.days, 'batch', c.batch, 'redeemed_at', c.redeemed_at)
                                                order by c.redeemed_at desc)
                               from public.activation_codes c where c.redeemed_by = d.id), '[]'::jsonb)),
        'live', jsonb_build_object(
            'state', v_row.live, 'heartbeat_at', v_row.heartbeat_at, 'issue', v_row.issue,
            'last_seen', v_row.last_seen, 'licence_check_at', d.last_seen_at,
            'version_code', d.app_version, 'version_name', v_row.version_name,
            'flags', (select e.detail from public.offer_telemetry_events e
                      where e.ingested_by = d.id and e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=[01](,|$)' order by e.received_at desc limit 1),
            -- Only the device report itself (periodic, it carries mf=): conditions, setup, ride apps and region are other DEVICE_INFO reasons.
            'device', (select e.detail from public.offer_telemetry_events e
                       where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and (e.reason_code = 'periodic' or e.detail like '%mf=%')
                       order by e.received_at desc limit 1),
            -- Where the driver works and how their zones stand (RegionReport), and which ride apps the phone has (RideAppsReport).
            'region', (select jsonb_build_object('detail', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                       where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'region'
                       order by e.received_at desc limit 1),
            'ride_apps', (select jsonb_build_object('detail', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                          where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'ride_apps'
                          order by e.received_at desc limit 1),
            -- Which of the driver's conditions are on, flags only (ConditionFlags), so a rejection is explained without asking.
            'conditions', (select jsonb_build_object('flags', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                           where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
                           order by e.received_at desc limit 1),
            'android_api', (select e.android_api from public.offer_telemetry_events e
                            where e.ingested_by = d.id order by e.received_at desc limit 1),
            'ride_app_version', (select e.target_app_version from public.offer_telemetry_events e
                                 where e.ingested_by = d.id and e.target_app_version is not null order by e.received_at desc limit 1)),
        'activity', jsonb_build_object(
            'day', private.driver_activity(d.id, interval '24 hours'),
            'week', private.driver_activity(d.id, interval '7 days'),
            -- A current app appends the side, distance and fare source to the reason ("failed_price.p-lo-25-cur"):
            -- the reasons list groups by the plain reason, the insight keeps the detail for the verdict.
            'reject_reasons', coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'count', total) order by total desc)
                                        from (select split_part(reason_code, '.', 1) reason, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '7 days'
                                                and reason_code is not null
                                              group by 1 order by sum(event_count) desc limit 5) r), '[]'::jsonb),
            -- The same reasons over the last 24 hours, beside the week (owner, 2026-11-08).
            'reject_reasons_day', coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'count', total) order by total desc)
                                        from (select split_part(reason_code, '.', 1) reason, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '24 hours'
                                                and reason_code is not null
                                              group by 1 order by sum(event_count) desc limit 5) r), '[]'::jsonb),
            'reject_insight', coalesce((select jsonb_agg(jsonb_build_object('reason', reason_code, 'count', total) order by total desc)
                                        from (select reason_code, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '7 days'
                                                and reason_code like 'failed\_%.%'
                                              group by 1 order by 2 desc limit 40) r), '[]'::jsonb)),
        'referrals', jsonb_build_object(
            'referred_by', (select jsonb_build_object('id', r.id, 'full_name', r.full_name) from public.drivers r where r.id = d.referred_by),
            'invited', (select count(*) from public.referral_claims where referrer_id = d.id),
            'rewarded', (select count(*) from public.referral_claims where referrer_id = d.id and status = 'rewarded')),
        'support', (select jsonb_build_object('status', t.status, 'admin_unread', t.admin_unread, 'last_message_at', t.last_message_at,
                                              'messages', (select count(*) from public.support_messages m where m.driver_id = t.driver_id))
                    from public.support_threads t where t.driver_id = d.id),
        'notifications_30d', (select count(*) from public.driver_notifications n
                              where n.driver_id = d.id and n.created_at >= now() - interval '30 days'));
end $$;
revoke all on function public.admin_driver_detail(uuid) from public, anon;
grant execute on function public.admin_driver_detail(uuid) to authenticated;

-- P-02: a lifted block cascades by digest; a move counts by actor and action; an erased account's mentions are
-- looked for only since it was created.
create index if not exists block_collateral_digest on private.block_collateral (digest);
create index if not exists audit_log_actor_action_at on public.audit_log (actor, action, at desc);

create or replace function private.erase_account(p_uid uuid) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_had_trial boolean;
begin
    v_had_trial := exists (select 1 from public.trial_claims c where c.account_id = p_uid);

    -- The only reference without a delete rule: a former administrator's generated codes.
    update public.activation_codes set created_by = null where created_by = p_uid;
    update public.audit_log set actor = null where actor = p_uid;
    update public.audit_log set target = null where target = p_uid::text;
    update public.audit_log set detail = null
    where at >= coalesce((select u.created_at from auth.users u where u.id = p_uid), '-infinity')
      and detail::text like '%' || p_uid::text || '%';

    perform set_config('sabbaq.erasing_account', 'on', true);
    delete from auth.users where id = p_uid;
    perform set_config('sabbaq.erasing_account', 'off', true);
    return v_had_trial;
end $$;
revoke all on function private.erase_account(uuid) from public, anon, authenticated;

-- P-03: the hot paths trimmed their tries tables on every call; the counts read their own window and a job trims.
create or replace function public.change_my_password(p_current text, p_new text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.phone_accounts;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return jsonb_build_object('ok', false, 'error', 'account_blocked'); end if;
    -- The account's row is held: parallel tries count one after another (audit A7-11).
    select * into a from private.phone_accounts where user_id = auth.uid() for update;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_phone_account'); end if;
    if (select count(*) from private.password_change_tries where user_id = auth.uid() and at > now() - interval '1 hour') >= 5 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    if p_current is null or extensions.crypt(p_current, a.password_hash) <> a.password_hash then
        insert into private.password_change_tries (user_id) values (auth.uid());
        return jsonb_build_object('ok', false, 'error', 'wrong_password');
    end if;
    if not private.phone_password_ok(p_new) then return jsonb_build_object('ok', false, 'error', 'weak_password'); end if;
    update private.phone_accounts set password_hash = extensions.crypt(p_new, extensions.gen_salt('bf', 10)),
                                      reset_hash = null, reset_until = null, reset_tries = 0
    where user_id = auth.uid();
    delete from private.password_change_tries where user_id = auth.uid();
    insert into public.audit_log (actor, action, target) values (auth.uid(), 'password_changed', auth.uid()::text);
    perform private.end_other_sessions(auth.uid());
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.change_my_password(text, text) from public, anon;
grant execute on function public.change_my_password(text, text) to authenticated;

create or replace function public.claim_referral_code(p_code text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_code text := upper(btrim(coalesce(p_code, '')));
    v_me public.drivers;
    v_referrer public.drivers;
    v_referrer_id uuid;
    v_settings record;
    v_same text;
    v_hop uuid;
    v_depth int := 0;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'code', 'invalid_code'); end if;
    perform 1 from public.drivers where id = v_uid for update;
    if not found then raise exception 'unregistered' using errcode = '42501'; end if;
    -- Wrong codes count like wrong activation codes (redeem_failures_per_hour): guessing a code names its owner.
    if (select count(*) from private.referral_claim_failures where account_id = v_uid and at > now() - interval '1 hour') >= public.config_int('redeem_failures_per_hour') then
        return jsonb_build_object('ok', false, 'code', 'too_many_attempts');
    end if;
    if v_code !~ '^[A-Z0-9-]{4,20}$' then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    select * into v_settings from private.referral_settings();
    if not v_settings.enabled then return jsonb_build_object('ok', false, 'code', 'referrals_paused'); end if;

    select id into v_referrer_id from public.drivers where referral_code = v_code;
    if v_referrer_id is null then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    if v_referrer_id = v_uid then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
    -- Both rows, lowest id first: two drivers claiming each other at once wait for one another instead of both passing.
    perform 1 from public.drivers where id in (v_uid, v_referrer_id) order by id for update;
    select * into v_me from public.drivers where id = v_uid;
    select * into v_referrer from public.drivers where id = v_referrer_id;
    if v_me.referred_by is not null then return jsonb_build_object('ok', false, 'code', 'already_claimed'); end if;
    if v_me.has_ever_paid then return jsonb_build_object('ok', false, 'code', 'already_paid'); end if;
    if now() > v_me.created_at + make_interval(days => v_settings.claim_window_days) then
        return jsonb_build_object('ok', false, 'code', 'claim_window_expired');
    end if;
    if v_referrer.status in ('banned', 'rejected') or private.account_blocked(v_referrer.id) or v_referrer.referral_code is distinct from v_code then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    -- The referrer's own chain upwards: reaching the caller is a loop (A → B → C → A is one reward circle).
    v_hop := v_referrer.referred_by;
    while v_hop is not null and v_depth < 1000 loop
        if v_hop = v_me.id then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
        select referred_by into v_hop from public.drivers where id = v_hop;
        v_depth := v_depth + 1;
    end loop;
    v_same := private.referral_same_person(v_me.id, v_referrer.id);
    if v_same = 'same_phone' then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
    if v_same = 'same_device' then return jsonb_build_object('ok', false, 'code', 'same_device'); end if;

    update public.drivers set referred_by = v_referrer.id, referred_at = now() where id = v_me.id;
    insert into public.referral_claims (referred_id, referrer_id) values (v_me.id, v_referrer.id)
    on conflict (referred_id) do nothing;
    insert into public.audit_log (actor, action, target, detail)
    values (v_me.id, 'referral_claimed', v_referrer.id::text, jsonb_build_object('code', v_code));
    return jsonb_build_object('ok', true, 'status', 'awaiting_first_payment', 'referrer_name', v_referrer.full_name);
end;
$$;
revoke all on function public.claim_referral_code(text) from public, anon;
grant execute on function public.claim_referral_code(text) to authenticated;

create or replace function private.tries_trim() returns void
language sql security definer set search_path = pg_catalog, public as $$
    delete from private.password_change_tries where at < now() - interval '1 hour';
    delete from private.referral_claim_failures where at < now() - interval '1 hour';
    delete from private.payment_reference_misses where at < now() - interval '1 day';
$$;
revoke all on function private.tries_trim() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'tries_trim';
        perform cron.schedule('tries_trim', '*/15 * * * *', 'select private.tries_trim()');
    end if;
end $$;

-- ============================================================================================================
-- Audit 14 §8: what the server lacked around sessions, numbers, blocks and linked accounts.
-- ============================================================================================================

-- 8.1: a driver sees the phones signed in to the account and ends one or all the others (Google accounts had no way
-- but a password they do not have); an administrator signs a driver out without blocking.
create or replace function public.my_sessions() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_cur text := nullif(current_setting('request.jwt.claims', true), '')::jsonb ->> 'session_id'; v_out jsonb;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'account_blocked' using errcode = '42501'; end if;
    if to_regclass('auth.sessions') is null then return '[]'::jsonb; end if;
    execute $q$
        select coalesce(jsonb_agg(jsonb_build_object(
                   'id', j ->> 'id', 'created_at', j -> 'created_at',
                   'used_at', coalesce(j -> 'refreshed_at', j -> 'updated_at', j -> 'created_at'),
                   'device', left(j ->> 'user_agent', 120), 'current', (j ->> 'id') = $2)
               order by coalesce(j ->> 'refreshed_at', j ->> 'updated_at', j ->> 'created_at') desc), '[]'::jsonb)
        from (select to_jsonb(s) j from auth.sessions s where s.user_id = $1) x $q$
    into v_out using v_uid, v_cur;
    return v_out;
end $$;
revoke all on function public.my_sessions() from public, anon;
grant execute on function public.my_sessions() to authenticated;

create or replace function public.revoke_my_session(p_session uuid default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_n int := 0;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'account_blocked' using errcode = '42501'; end if;
    if to_regclass('auth.sessions') is null then return jsonb_build_object('ok', true, 'ended', 0); end if;
    if p_session is null then
        perform private.end_other_sessions(v_uid);
    else
        execute 'delete from auth.sessions where user_id = $1 and id = $2' using v_uid, p_session;
        get diagnostics v_n = row_count;
        if v_n = 0 then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    end if;
    insert into public.audit_log (actor, action, target) values (v_uid, 'session_revoked', v_uid::text);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.revoke_my_session(uuid) from public, anon;
grant execute on function public.revoke_my_session(uuid) to authenticated;

create or replace function public.admin_sign_out_driver(p_driver uuid, p_reason text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_reason text := nullif(left(btrim(coalesce(p_reason, '')), 200), '');
begin
    perform public.require_admin();
    if not exists (select 1 from public.drivers where id = p_driver) then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    if exists (select 1 from public.admins where user_id = p_driver) and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'full_admin_only' using errcode = '42501';
    end if;
    perform private.sign_out_account(p_driver);
    perform private.push_kick();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'admin_sign_out', p_driver::text, case when v_reason is null then null else jsonb_build_object('reason', v_reason) end);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_sign_out_driver(uuid, text) from public, anon;
grant execute on function public.admin_sign_out_driver(uuid, text) to authenticated;
insert into private.admin_role_functions (role, fn) values ('support', 'admin_sign_out_driver') on conflict do nothing;

-- 8.2: an administrator removed or lowered from full is signed out everywhere: a phone taken with the panel open keeps
-- no session that still reads the old role's data.
create or replace function private.admins_change_sign_out() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if tg_op = 'DELETE' then
        if current_setting('sabbaq.erasing_account', true) is distinct from 'on' then perform private.sign_out_account(old.user_id); end if;
        return old;
    end if;
    if old.role = 'full' and new.role <> 'full' then perform private.sign_out_account(new.user_id); end if;
    return new;
end $$;
revoke all on function private.admins_change_sign_out() from public, anon, authenticated;
drop trigger if exists admins_change_sign_out on public.admins;
create trigger admins_change_sign_out after delete or update of role on public.admins
    for each row execute function private.admins_change_sign_out();

-- 8.3: «changing a number goes through the administration» (0096), and nothing did it. A full administrator moves a
-- driver to a new number: read as the sign-in reads it, never one another account carries nor a blocked one; the
-- password account and its sign-in address follow, the code to reset is void, and the old phone is signed out.
create or replace function public.admin_change_driver_phone(p_driver uuid, p_phone text, p_verified boolean default false) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_phone text := private.phone_e164(p_phone); v_old text;
begin
    perform public.require_admin();
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    if v_phone is null then return jsonb_build_object('ok', false, 'error', 'bad_phone'); end if;
    perform pg_advisory_xact_lock(hashtext('phone:' || v_phone));
    select phone into v_old from public.drivers where id = p_driver for update;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    if v_old is not distinct from v_phone then return jsonb_build_object('ok', false, 'error', 'same_phone'); end if;
    if private.phone_taken(v_phone, p_driver, true) then return jsonb_build_object('ok', false, 'error', 'taken'); end if;
    if private.identity_blocked(v_phone, null, null) then return jsonb_build_object('ok', false, 'error', 'blocked_phone'); end if;
    update public.drivers set phone = v_phone where id = p_driver;
    update private.phone_accounts set phone = v_phone, verified_at = case when p_verified then now() end,
                                      reset_hash = null, reset_until = null, reset_tries = 0
    where user_id = p_driver;
    update auth.users set email = 'phone-' || substr(v_phone, 2) || '@users.sabbaq.invalid'
    where id = p_driver and email like 'phone-%@users.sabbaq.invalid';
    perform private.sign_out_account(p_driver);
    perform private.push_kick();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'change_driver_phone', p_driver::text,
            jsonb_build_object('from_last4', right(coalesce(v_old, ''), 4), 'to_last4', right(v_phone, 4), 'verified', coalesce(p_verified, false)));
    return jsonb_build_object('ok', true, 'phone', v_phone);
exception when unique_violation then
    return jsonb_build_object('ok', false, 'error', 'taken');
end $$;
revoke all on function public.admin_change_driver_phone(uuid, text, boolean) from public, anon;
grant execute on function public.admin_change_driver_phone(uuid, text, boolean) to authenticated;

-- 8.4: why an account is refused, and lifting one digest. A blocked account deleted leaves its digests; a phone sold on
-- refused its innocent buyer with no way to see or lift that one digest.
create or replace function public.admin_driver_block_info(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return jsonb_build_object(
        'banned', exists (select 1 from public.drivers where id = p_driver and status = 'banned'),
        'refused', private.account_blocked(p_driver),
        'matches', coalesce((select jsonb_agg(jsonb_build_object(
            'digest', b.digest, 'kind', b.kind, 'reason', b.reason, 'blocked_at', b.blocked_at,
            'others', coalesce((select jsonb_agg(jsonb_build_object('id', o.id, 'name', o.full_name, 'status', o.status))
                from public.drivers o
                where o.id <> p_driver and o.status = 'banned' and exists (select 1 from private.person_digests(o.id) pd where pd.digest = b.digest)), '[]'::jsonb))
            order by b.blocked_at desc)
            from private.blocklist b
            where b.digest in (select digest from private.matched_block_digests(p_driver, null))
               or b.digest in (select bc.digest from private.block_collateral bc where bc.account_id = p_driver)), '[]'::jsonb));
end $$;
revoke all on function public.admin_driver_block_info(uuid) from public, anon;
grant execute on function public.admin_driver_block_info(uuid) to authenticated;

create or replace function public.admin_unblock_digest(p_digest text, p_reason text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_reason text := nullif(left(btrim(coalesce(p_reason, '')), 200), ''); v_kind text;
begin
    perform public.require_admin();
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    if v_reason is null then raise exception 'bad_reason' using errcode = '22023'; end if;
    delete from private.blocklist where digest = p_digest returning kind into v_kind;
    if v_kind is null then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'unblock_digest', left(p_digest, 12), jsonb_build_object('kind', v_kind, 'reason', v_reason));
    perform private.push_kick();
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_unblock_digest(text, text) from public, anon;
grant execute on function public.admin_unblock_digest(text, text) to authenticated;

-- 8.5: the other accounts on the same phone, device, fingerprint or number, and who referred whom between them: a
-- farm of free trials or a referral loop is seen from the driver's page.
create or replace function public.admin_linked_accounts(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return jsonb_build_object(
        'fingerprints', (select count(*) from private.account_fingerprint_history h where h.account_id = p_driver),
        'fingerprints_past_cap', (select count(*) from private.account_fingerprint_overflow o where o.account_id = p_driver),
        'accounts', coalesce((select jsonb_agg(jsonb_build_object('id', d.id, 'name', d.full_name, 'status', d.status,
                'plan', private.plan_state(d.trial_until, d.pro_until), 'links', l.links) order by d.created_at desc)
            from (
                select x.id, jsonb_agg(distinct x.link) links from (
                    select o.id, 'device' link from public.drivers me join public.drivers o on o.device_id = me.device_id
                        where me.id = p_driver and me.device_id is not null and o.id <> p_driver
                    union all
                    select c.account_id, 'trial_device' from public.trial_device_claims c
                        where c.reported_device_id = (select device_id from public.drivers where id = p_driver) and c.account_id <> p_driver
                    union all
                    select f2.account_id, 'fingerprint' from private.person_digests(p_driver) pd
                        join private.account_fingerprint_history f2 on f2.fingerprint = pd.digest
                        where pd.kind = 'fingerprint' and f2.account_id <> p_driver
                    union all
                    select o.id, 'phone' from public.drivers me join public.drivers o on o.phone = me.phone
                        where me.id = p_driver and me.phone is not null and o.id <> p_driver
                    union all
                    select o.id, 'referral' from public.drivers o
                        where (o.referred_by = p_driver or o.id = (select referred_by from public.drivers where id = p_driver)) and o.id <> p_driver
                ) x group by x.id
            ) l join public.drivers d on d.id = l.id), '[]'::jsonb));
end $$;
revoke all on function public.admin_linked_accounts(uuid) from public, anon;
grant execute on function public.admin_linked_accounts(uuid) to authenticated;
insert into private.admin_role_functions (role, fn) values ('support', 'admin_linked_accounts'), ('payments', 'admin_linked_accounts')
on conflict do nothing;

-- 8.7: days given or taken carry a reason and tell the driver; a change to the administrators, the block list or the
-- offer, made from anywhere (the dashboard too), is in the audit.
drop function if exists public.admin_grant_days(uuid, integer);

create or replace function public.admin_grant_days(p_driver uuid, p_days integer, p_reason text default null) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_reason text := nullif(left(btrim(coalesce(p_reason, '')), 200), '');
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
    values (auth.uid(), 'grant_days', p_driver::text, jsonb_build_object('days', p_days, 'reason', v_reason));
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
    values (p_driver,
            case when p_days > 0 then 'أُضيفت ' || p_days || ' يومًا إلى اشتراكك' else 'خُصمت ' || abs(p_days) || ' يومًا من اشتراكك' end,
            coalesce(v_reason || ' ', '') || case when p_days > 0 then p_days || ' days were added to your subscription.'
                                                   else abs(p_days) || ' days were taken from your subscription.' end,
            'account', 'open_account', auth.uid());
end $$;
revoke all on function public.admin_grant_days(uuid, integer, text) from public, anon;
grant execute on function public.admin_grant_days(uuid, integer, text) to authenticated;

create or replace function private.audit_sensitive_change() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb := to_jsonb(coalesce(new, old));
begin
    if current_setting('sabbaq.erasing_account', true) = 'on' then return coalesce(new, old); end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), lower(tg_table_name) || '_' || lower(tg_op),
            coalesce(v_row ->> 'user_id', left(v_row ->> 'digest', 12), v_row ->> 'id'),
            jsonb_strip_nulls(jsonb_build_object('role', v_row ->> 'role', 'kind', v_row ->> 'kind', 'reason', v_row ->> 'reason',
                                                 'by', case when auth.uid() is null then current_user end)));
    return coalesce(new, old);
end $$;
revoke all on function private.audit_sensitive_change() from public, anon, authenticated;
do $$
declare t text;
begin
    foreach t in array array['public.admins', 'private.blocklist', 'public.commercial_policy'] loop
        if to_regclass(t) is not null then
            execute format('drop trigger if exists audit_sensitive_change on %s', t);
            execute format('create trigger audit_sensitive_change after insert or update or delete on %s for each row execute function private.audit_sensitive_change()', t);
        end if;
    end loop;
end $$;

-- 8.8 (2): the sign-in card shows the number sign-in's day.
create or replace function public.admin_login_health(p_days int default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_since timestamptz := now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30));
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'since', v_since,
        'groups', coalesce((select jsonb_agg(g order by g.last_at desc) from (
            select stage, code, http, provider_code, count(*) n, count(distinct source) devices, max(at) last_at,
                   (array_agg(detail order by at desc) filter (where detail is not null))[1] detail,
                   (array_agg(app_version order by at desc) filter (where app_version is not null))[1] app_version
            from private.login_failures where at >= v_since
            group by stage, code, http, provider_code
            order by max(at) desc limit 40) g), '[]'::jsonb),
        'recent', coalesce((select jsonb_agg(r order by r.at desc) from (
            select at, stage, code, http, provider_code, detail, support_id, app_version, maker, sdk
            from private.login_failures order by at desc limit 30) r), '[]'::jsonb),
        -- 8.8: what the number sign-in met in a day, so a password-guessing or number-listing run is seen.
        'phone_access', (select jsonb_build_object(
            'by_outcome', coalesce((select jsonb_object_agg(outcome, n) from (
                select outcome, count(*) n from private.phone_access_attempts where at > now() - interval '24 hours' group by outcome) o), '{}'::jsonb),
            'senders', (select count(distinct sender) from private.phone_access_attempts where at > now() - interval '24 hours'),
            'limited_senders', (select count(distinct sender) from private.phone_access_attempts
                                where at > now() - interval '24 hours' and outcome = 'limited'),
            'resets_used', (select count(*) from public.audit_log where action = 'phone_password_reset_used' and at > now() - interval '24 hours'))),
        'signins', (select jsonb_build_object(
            'google_users', count(*) filter (where u.raw_app_meta_data -> 'providers' ? 'google'),
            -- A number-and-password account (0060) signs in by e-mail link: its sign-ins are private.phone_accounts'.
            'phone_users', count(*) filter (where (u.raw_app_meta_data -> 'providers' ? 'phone' and u.phone_confirmed_at is not null)
                                           or exists (select 1 from private.phone_accounts pa where pa.user_id = u.id)),
            'last_google', max(u.last_sign_in_at) filter (where u.raw_app_meta_data -> 'providers' ? 'google'),
            'last_phone', greatest(max(u.last_sign_in_at) filter (where u.raw_app_meta_data -> 'providers' ? 'phone'),
                                   (select max(pa.last_login_at) from private.phone_accounts pa)),
            'new_24h', count(*) filter (where u.created_at > now() - interval '24 hours'),
            'signins_24h', count(*) filter (where u.last_sign_in_at > now() - interval '24 hours'))
            from auth.users u)
    );
end;
$$;
