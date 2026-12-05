-- Gemini 279 #38 (audit 31-22): Google Play Integrity on the drivers' phones. Sabbaq is an APK outside Google Play, so
-- the request is the classic one with the Cloud project number (kassab-387401); Google then answers the device's
-- integrity (a real Android device, its OS not modified, an emulator not) and calls the app «unlicensed» and «not
-- recognised» by design. The verdict is a signal for the administration (the driver's page), never a refusal: a rooted
-- phone is no tampering (handbook 5.1.6) and a missing verdict blocks nothing.
--
-- The phone asks for a one-time nonce (integrity_nonce), gets Google's token for it, and sends the token to the Edge
-- function verify-integrity, which decodes it with Google and records the verdict (integrity_record, service role
-- only). A nonce is good once, for 10 minutes, for the account that asked for it; one attestation a day per driver.

create table if not exists private.integrity_nonces (
    nonce      text primary key check (nonce ~ '^[A-Za-z0-9_-]{32,64}$'),
    driver_id  uuid not null references public.drivers (id) on delete cascade,
    created_at timestamptz not null default now()
);
create index if not exists integrity_nonces_driver on private.integrity_nonces (driver_id, created_at desc);

create table if not exists private.device_attestations (
    id           bigserial primary key,
    driver_id    uuid not null references public.drivers (id) on delete cascade,
    checked_at   timestamptz not null default now(),
    -- Google's own words, kept as sent: MEETS_DEVICE_INTEGRITY, MEETS_BASIC_INTEGRITY, MEETS_STRONG_INTEGRITY, …
    device       text[] not null default '{}' check (cardinality(device) <= 8),
    app          text check (app is null or app ~ '^[A-Z_]{1,40}$'),
    account      text check (account is null or account ~ '^[A-Z_]{1,40}$'),
    package_ok   boolean not null,
    -- An answer Google gave but that does not hold (another package, an old or foreign nonce): kept, as the signal.
    problem      text check (problem is null or problem ~ '^[a-z_]{1,40}$')
);
create index if not exists device_attestations_driver on private.device_attestations (driver_id, checked_at desc);
alter table private.integrity_nonces enable row level security;
alter table private.device_attestations enable row level security;
revoke all on private.integrity_nonces, private.device_attestations from public, anon, authenticated;

-- A nonce for the signed-in driver, or null when one is not due (an attestation in the last day, or three nonces asked
-- today: a phone that keeps failing Google's call does not ask Google all day).
create or replace function public.integrity_nonce() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_nonce text;
begin
    if v_uid is null or not exists (select 1 from public.drivers where id = v_uid) then return null; end if;
    if private.account_blocked(v_uid) then return null; end if;
    if exists (select 1 from private.device_attestations where driver_id = v_uid and checked_at > now() - interval '1 day') then return null; end if;
    perform pg_advisory_xact_lock(hashtext('integrity_nonce:' || v_uid::text));
    if (select count(*) from private.integrity_nonces where driver_id = v_uid and created_at > now() - interval '1 day') >= 3 then return null; end if;
    delete from private.integrity_nonces where created_at < now() - interval '1 day';
    v_nonce := translate(encode(extensions.gen_random_bytes(32), 'base64'), '+/=', '-_');
    insert into private.integrity_nonces (nonce, driver_id) values (v_nonce, v_uid);
    return v_nonce;
end $$;
revoke all on function public.integrity_nonce() from public, anon;
grant execute on function public.integrity_nonce() to authenticated;

-- What verify-integrity decoded, for [p_driver] (the token's own caller, checked by the function). The nonce must be
-- the driver's, unused and under 10 minutes old; it is spent here either way.
create or replace function public.integrity_record(p_driver uuid, p_nonce text, p_device text[], p_app text, p_account text,
                                                   p_package_ok boolean) returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row private.integrity_nonces; v_problem text;
begin
    delete from private.integrity_nonces where nonce = p_nonce returning * into v_row;
    if v_row.nonce is null then v_problem := 'unknown_nonce';
    elsif v_row.driver_id <> p_driver then v_problem := 'foreign_nonce';
    elsif v_row.created_at < now() - interval '10 minutes' then v_problem := 'old_nonce';
    elsif not coalesce(p_package_ok, false) then v_problem := 'other_package';
    end if;
    if not exists (select 1 from public.drivers where id = p_driver) then return 'no_driver'; end if;
    insert into private.device_attestations (driver_id, device, app, account, package_ok, problem)
    values (p_driver,
            coalesce((select array_agg(d) from unnest(p_device[1:8]) d where d ~ '^[A-Z_]{1,40}$'), '{}'),
            case when p_app ~ '^[A-Z_]{1,40}$' then p_app end, case when p_account ~ '^[A-Z_]{1,40}$' then p_account end,
            coalesce(p_package_ok, false), v_problem);
    -- The last 20 per driver are enough to see a change; older rows go.
    delete from private.device_attestations where driver_id = p_driver and id not in
        (select id from private.device_attestations where driver_id = p_driver order by checked_at desc limit 20);
    return coalesce(v_problem, 'ok');
end $$;
revoke all on function public.integrity_record(uuid, text, text[], text, text, boolean) from public, anon, authenticated;
-- Only where the role exists (Supabase), as 0114 grants its service functions.
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.integrity_record(uuid, text, text[], text, text, boolean) to service_role';
    end if;
end $$;

-- The driver's page: the newest verdict and how many of the last ones did not meet the device check.
create or replace function public.admin_driver_integrity(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return (
        select jsonb_build_object(
            'checked_at', a.checked_at, 'device', to_jsonb(a.device), 'app', a.app, 'account', a.account,
            'package_ok', a.package_ok, 'problem', a.problem,
            'checks', (select count(*) from private.device_attestations where driver_id = p_driver),
            'failed', (select count(*) from private.device_attestations where driver_id = p_driver
                       and not ('MEETS_DEVICE_INTEGRITY' = any (device))))
        from private.device_attestations a where a.driver_id = p_driver order by a.checked_at desc limit 1);
end $$;
revoke all on function public.admin_driver_integrity(uuid) from public, anon;
grant execute on function public.admin_driver_integrity(uuid) to authenticated;

-- The support role reads drivers' pages: it sees this card too (AdminRoles.FUNCTIONS mirrors this list).
insert into private.admin_role_functions (role, fn) values ('support', 'admin_driver_integrity') on conflict do nothing;
