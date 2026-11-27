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
    if p_receipt_path is not null and p_receipt_path !~ ('^' || v_uid::text || '/[0-9a-f-]{36}\.jpg$') then
        return jsonb_build_object('ok', false, 'error', 'bad_receipt');
    end if;
    if exists (select 1 from public.payment_requests where driver_id = v_uid and status = 'pending') then
        return jsonb_build_object('ok', false, 'error', 'pending_exists');
    end if;
    delete from private.payment_reference_misses where at < now() - interval '1 day';
    -- A number already used counts as a request: the five a day bound the «is this number used» answers too.
    if (select count(*) from public.payment_requests where driver_id = v_uid and created_at > now() - interval '1 day')
       + (select count(*) from private.payment_reference_misses where driver_id = v_uid) >= 5 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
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
    perform private.lift_block(p_driver);
    update public.drivers set status = 'active' where id = p_driver and status = 'banned';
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
