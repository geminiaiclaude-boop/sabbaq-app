-- 0060 (owner, 2026-11-09): sign in with a phone number and a password, without an SMS code (the SMS provider is on a
-- trial account). A number that is not registered opens the sign-up page (name and password), a registered one the
-- sign-in page; the password opens the account from any phone. It is kept here as a bcrypt hash (pgcrypto), never in
-- Supabase Auth, whose users stay password-less (0004/0053). The number shows to the administration as unverified until
-- an administrator confirms it after speaking to its owner as Sabbaq; a confirmed number is a verified identity.
-- A forgotten password: the administration makes a six-digit code (30 minutes, five tries) and gives it to the account's
-- own number only (WhatsApp, or a plain call when the number has no WhatsApp), never to whoever wrote from another
-- number; the code then sets a new password. A number already on another account cannot be registered again.
-- Limits: 30 tries an hour from one network address; on one number, 10 wrong passwords an hour and 20 a day. Someone who
-- knows a number can lock its password that way, never its recovery: the administration's code is outside the number's
-- limits (five tries per code), and making a code clears the number's wrong tries.
-- The Edge function phone-access (service role) decides here, creates the account and opens the session.

create table if not exists private.phone_accounts (
    phone text primary key check (phone ~ '^\+(9665[0-9]{8}|9627[789][0-9]{7})$'),
    user_id uuid not null unique references auth.users(id) on delete cascade,
    password_hash text not null,
    device_digest text,
    fingerprint text,
    reset_hash text,
    reset_until timestamptz,
    reset_tries int not null default 0,
    created_at timestamptz not null default now(),
    last_login_at timestamptz,
    verified_at timestamptz,
    verified_by uuid
);
alter table private.phone_accounts enable row level security;
revoke all on private.phone_accounts from public, anon, authenticated;

create table if not exists private.phone_access_attempts (
    at timestamptz not null default now(),
    sender text not null,
    phone text,
    outcome text not null
);
create index if not exists phone_access_attempts_at on private.phone_access_attempts (at);
alter table private.phone_access_attempts enable row level security;
revoke all on private.phone_access_attempts from public, anon, authenticated;

-- +9665XXXXXXXX / +9627XXXXXXXX from 05… / 07…, 9665… / 9627…, with spaces, dashes or Arabic digits; null otherwise.
create or replace function private.phone_e164(p_raw text) returns text
language sql immutable set search_path = pg_catalog as $$
    with d as (select regexp_replace(translate(coalesce(p_raw, ''), '٠١٢٣٤٥٦٧٨٩', '0123456789'), '[^0-9]', '', 'g') v)
    select case
        when v ~ '^05[0-9]{8}$' then '+966' || substr(v, 2)
        when v ~ '^9665[0-9]{8}$' then '+' || v
        when v ~ '^00?9665[0-9]{8}$' then '+' || ltrim(v, '0')
        when v ~ '^07[789][0-9]{7}$' then '+962' || substr(v, 2)
        when v ~ '^9627[789][0-9]{7}$' then '+' || v
        when v ~ '^00?9627[789][0-9]{7}$' then '+' || ltrim(v, '0')
    end from d
$$;

-- A password the driver can type: 6 to 72 characters (bcrypt reads 72 bytes at most).
create or replace function private.phone_password_ok(p text) returns boolean
language sql immutable set search_path = pg_catalog as $$
    select p is not null and char_length(p) between 6 and 72 and octet_length(p) <= 72 and p !~ '^\s|\s$'
$$;

/*
 * The Edge function's question: what may this caller do with this number? Never an error for a guess: the answer is one
 * word.
 *   check    → registered true/false
 *   login    → login (with the account and its e-mail) | not_registered | wrong_password | weak_password
 *              With p_reset (the administration's code) the password becomes p_password.
 *   register → register (the Edge function creates the account, then calls phone_access_bind) | taken | weak_password
 */
create or replace function public.phone_access_decide(p_phone text, p_device text, p_fingerprint text, p_password text, p_reset text, p_action text, p_sender text)
returns jsonb language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text := private.phone_e164(p_phone);
    v_device text := case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end;
    v_fp text := case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end;
    v_sender text := left(coalesce(nullif(p_sender, ''), 'unknown'), 64);
    a private.phone_accounts%rowtype;
    v_found boolean;
    v_ok boolean := false;
    v_email text;
begin
    if p_action not in ('check', 'login', 'register') then return jsonb_build_object('decision', 'bad_request'); end if;
    if v_phone is null then return jsonb_build_object('decision', 'bad_phone'); end if;
    delete from private.phone_access_attempts where at < now() - interval '2 days';
    if (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour') >= 30
       or (p_reset is null and p_action = 'login' and (
           (select count(*) from private.phone_access_attempts where phone = v_phone and outcome = 'wrong_password'
            and at > now() - interval '1 hour') >= 10
           or (select count(*) from private.phone_access_attempts where phone = v_phone and outcome = 'wrong_password'
               and at > now() - interval '1 day') >= 20)) then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'limited');
        return jsonb_build_object('decision', 'limited');
    end if;
    select * into a from private.phone_accounts where phone = v_phone for update;
    v_found := found;

    if p_action = 'check' then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'check');
        return jsonb_build_object('decision', 'check', 'registered', v_found, 'phone', v_phone);
    end if;

    if p_action = 'register' then
        if not private.phone_password_ok(p_password) then return jsonb_build_object('decision', 'weak_password'); end if;
        -- Never a number another account already carries: SMS-confirmed, or any driver's number.
        if v_found or exists (select 1 from auth.users u where regexp_replace(coalesce(u.phone, ''), '[^0-9]', '', 'g') = substr(v_phone, 2))
           or exists (select 1 from public.drivers d where private.phone_e164(d.phone) = v_phone) then
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'taken');
            return jsonb_build_object('decision', 'taken');
        end if;
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'register');
        return jsonb_build_object('decision', 'register', 'phone', v_phone);
    end if;

    if not v_found then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'not_registered');
        return jsonb_build_object('decision', 'not_registered');
    end if;
    if p_reset is not null then
        -- The administration's code sets a new password (30 minutes, five tries, once).
        if not private.phone_password_ok(p_password) then return jsonb_build_object('decision', 'weak_password'); end if;
        if a.reset_hash is not null and a.reset_until > now() and a.reset_tries < 5
           and a.reset_hash = encode(sha256(convert_to('reset:' || substr(v_phone, 2) || ':' || p_reset, 'UTF8')), 'hex') then
            update private.phone_accounts set password_hash = extensions.crypt(p_password, extensions.gen_salt('bf', 10)),
                                              reset_hash = null, reset_until = null, reset_tries = 0
            where phone = v_phone;
            v_ok := true;
        else
            update private.phone_accounts set reset_tries = reset_tries + 1 where phone = v_phone;
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'wrong_reset');
            return jsonb_build_object('decision', 'wrong_reset');
        end if;
    elsif p_password is not null and extensions.crypt(p_password, a.password_hash) = a.password_hash then
        v_ok := true;
    end if;
    if not v_ok then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'wrong_password');
        return jsonb_build_object('decision', 'wrong_password');
    end if;
    -- The phone and its hardware are recorded for the administration, never trusted.
    update private.phone_accounts set device_digest = coalesce(v_device, device_digest), fingerprint = coalesce(v_fp, fingerprint),
                                      last_login_at = now()
    where phone = v_phone;
    select email into v_email from auth.users where id = a.user_id;
    insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'login');
    return jsonb_build_object('decision', 'login', 'user_id', a.user_id, 'email', v_email);
end $$;
revoke all on function public.phone_access_decide(text, text, text, text, text, text, text) from public, anon, authenticated;

/* After the Edge function created the account: the number, the password's hash and the driver row, in one step. */
create or replace function public.phone_access_bind(p_phone text, p_user uuid, p_device text, p_fingerprint text, p_password text, p_full_name text)
returns jsonb language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text := private.phone_e164(p_phone);
    v_name text := left(btrim(coalesce(p_full_name, '')), 80);
begin
    if v_phone is null or p_user is null or not private.phone_password_ok(p_password) then
        return jsonb_build_object('ok', false, 'error', 'bad_request');
    end if;
    insert into private.phone_accounts (phone, user_id, password_hash, device_digest, fingerprint, last_login_at)
    values (v_phone, p_user, extensions.crypt(p_password, extensions.gen_salt('bf', 10)),
            case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end,
            case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end, now());
    insert into public.drivers (id, full_name, phone) values (p_user, nullif(v_name, ''), v_phone)
    on conflict (id) do update set phone = coalesce(public.drivers.phone, excluded.phone),
                                   full_name = coalesce(public.drivers.full_name, excluded.full_name);
    insert into public.audit_log (actor, action, target) values (p_user, 'phone_register', p_user::text);
    return jsonb_build_object('ok', true);
exception when unique_violation then
    return jsonb_build_object('ok', false, 'error', 'taken');
end $$;
revoke all on function public.phone_access_bind(text, uuid, text, text, text, text) from public, anon, authenticated;

-- Only the Edge function's service role may ask or bind (the local test database has no such role).
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_decide(text, text, text, text, text, text, text) to service_role';
        execute 'grant execute on function public.phone_access_bind(text, uuid, text, text, text, text) to service_role';
    end if;
end $$;

/* The administration confirms (or withdraws) a number after speaking to its owner. */
create or replace function public.admin_verify_phone(p_driver uuid, p_verified boolean) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    update private.phone_accounts set verified_at = case when p_verified then now() end,
                                      verified_by = case when p_verified then auth.uid() end
    where user_id = p_driver;
    if not found then raise exception 'no_phone_account' using errcode = 'P0002'; end if;
    insert into public.audit_log (actor, action, target) values (auth.uid(), case when p_verified then 'phone_verified' else 'phone_unverified' end, p_driver::text);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_verify_phone(uuid, boolean) from public, anon;
grant execute on function public.admin_verify_phone(uuid, boolean) to authenticated;

/* A forgotten password: a six-digit code for the account's own number, shown once to the administrator. */
create or replace function public.admin_password_reset_code(p_driver uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text;
    v_code text;
begin
    perform public.require_admin();
    select phone into v_phone from private.phone_accounts where user_id = p_driver for update;
    if v_phone is null then raise exception 'no_phone_account' using errcode = 'P0002'; end if;
    v_code := lpad((('x' || encode(extensions.gen_random_bytes(4), 'hex'))::bit(32)::bigint % 1000000)::text, 6, '0');
    update private.phone_accounts
    set reset_hash = encode(sha256(convert_to('reset:' || substr(v_phone, 2) || ':' || v_code, 'UTF8')), 'hex'),
        reset_until = now() + interval '30 minutes', reset_tries = 0
    where user_id = p_driver;
    delete from private.phone_access_attempts where phone = v_phone and outcome in ('wrong_password', 'wrong_reset', 'limited');
    insert into public.audit_log (actor, action, target) values (auth.uid(), 'phone_password_reset', p_driver::text);
    return jsonb_build_object('ok', true, 'code', v_code, 'phone', v_phone, 'until', now() + interval '30 minutes');
end $$;
revoke all on function public.admin_password_reset_code(uuid) from public, anon;
grant execute on function public.admin_password_reset_code(uuid) to authenticated;

/* A number the administration confirmed is a verified identity like an SMS-confirmed one (0005): bans and trials see it. */
create or replace function public.verified_identity_digests(p_user_id uuid)
returns table (identity_hash text, kind text)
language sql stable security definer set search_path = pg_catalog, public as $$
    select public.identity_digest('phone', u.phone), 'phone'
    from auth.users u
    where u.id = p_user_id and u.phone_confirmed_at is not null and u.phone ~ '^[+]?9665[0-9]{8}$'
    union all
    select public.identity_digest('phone', pa.phone), 'phone'
    from private.phone_accounts pa
    where pa.user_id = p_user_id and pa.verified_at is not null
    union all
    select public.identity_digest('email', u.email), 'email'
    from auth.users u
    where u.id = p_user_id and u.email is not null
      and (coalesce(u.raw_app_meta_data ->> 'provider', '') = 'google'
           or coalesce(u.raw_app_meta_data -> 'providers', '[]'::jsonb) ? 'google');
$$;
revoke all on function public.verified_identity_digests(uuid) from public, anon, authenticated;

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
    select * into v_row from private.admin_driver_rows() r where r.id = p_driver;
    select u.email into v_email from auth.users u where u.id = p_driver;

    return jsonb_build_object(
        'account', jsonb_build_object(
            'id', d.id, 'full_name', d.full_name, 'phone', d.phone, 'email', v_email,
            'status', d.status, 'note', d.note, 'created_at', d.created_at,
            'device_id', d.device_id, 'device_bound_at', d.device_bound_at,
            'referral_code', d.referral_code, 'max_active_zones', d.max_active_zones,
            -- The country the zones follow (0017): from the phone number; no phone (Google sign-in) is the default, SA.
            'country', private.zone_country(d.phone),
            'country_source', case when regexp_replace(coalesce(d.phone, ''), '[^0-9]', '', 'g') = '' then 'default' else 'phone' end,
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

-- The phone sign-in's failures reach «مشاكل الدخول» too (0054).
create or replace function public.report_login_failure(
    p_stage text, p_code text, p_http int, p_provider_code text default null, p_detail text default null,
    p_support_id text default null, p_app_version text default null, p_maker text default null, p_sdk int default null
) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_detail text;
    v_headers json;
    v_ip text;
    v_source text;
begin
    if p_stage is null or p_stage not in ('google', 'otp_request', 'otp_verify', 'phone_access') then return; end if;
    if p_code is null or p_code !~ '^[A-Za-z0-9_-]{2,48}$' then return; end if;
    if p_http is null or p_http < 0 or p_http > 599 then return; end if;
    if p_provider_code is not null and p_provider_code !~ '^[a-z0-9_]{1,48}$' then p_provider_code := null; end if;
    if p_support_id is not null and p_support_id !~ '^[a-f0-9]{16,64}$' then p_support_id := null; end if;
    if p_app_version is not null and p_app_version !~ '^[A-Za-z0-9._-]{1,32}$' then p_app_version := null; end if;
    if p_maker is not null and p_maker !~ '^[a-z0-9 ._-]{1,24}$' then p_maker := null; end if;
    if p_sdk is not null and (p_sdk < 1 or p_sdk > 99) then p_sdk := null; end if;
    v_detail := coalesce(p_detail, '');
    v_detail := regexp_replace(v_detail, '[[:cntrl:]]', ' ', 'g');
    v_detail := regexp_replace(v_detail, '[0-9+]{6,}', '#', 'g');
    v_detail := regexp_replace(v_detail, '(https?://|www\.)[^[:space:]]*', '[link]', 'gi');
    v_detail := regexp_replace(v_detail, '[^[:space:]]+\.(com|net|org|io|me|sa|co|app|dev|info)(/[^[:space:]]*)?', '[link]', 'gi');
    v_detail := nullif(left(v_detail, 200), '');

    begin
        v_headers := nullif(current_setting('request.headers', true), '')::json;
    exception when others then v_headers := null;
    end;
    -- cf-connecting-ip is overwritten by Cloudflare in front of Supabase; without it, the last X-Forwarded-For hop
    -- (appended by the proxy), never the first one, which the caller writes.
    v_ip := coalesce(nullif(trim(v_headers ->> 'cf-connecting-ip'), ''),
        (regexp_split_to_array(coalesce(v_headers ->> 'x-forwarded-for', ''), '\s*,\s*'))[
            array_length(regexp_split_to_array(coalesce(v_headers ->> 'x-forwarded-for', ''), '\s*,\s*'), 1)], '');
    v_source := left(md5(trim(v_ip) || '|' || current_date::text || '|' || (select salt from private.login_report_salt)), 16);

    if (select count(*) from private.login_failures where at > now() - interval '1 day') >= 3000 then return; end if;
    if (select count(*) from private.login_failures where stage = p_stage and at > now() - interval '1 day') >= 1000 then return; end if;
    if (select count(*) from private.login_failures where stage = p_stage and code = p_code and at > now() - interval '1 day') >= 300 then return; end if;
    if (select count(*) from private.login_failures where source = v_source and at > now() - interval '1 day') >= 20 then return; end if;

    delete from private.login_failures where at < now() - interval '30 days';
    insert into private.login_failures (stage, code, http, provider_code, detail, support_id, app_version, maker, sdk, source)
    values (p_stage, p_code, p_http, p_provider_code, v_detail, p_support_id, p_app_version, p_maker, p_sdk, v_source);
end;
$$;
