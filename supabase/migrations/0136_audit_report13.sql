-- Audit report 13 (Edge functions and the server behind them), 2026-11-26.

create or replace function public.phone_access_decide(p_phone text, p_device text, p_fingerprint text, p_password text, p_reset text, p_action text, p_sender text)
returns jsonb language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text := private.phone_e164(p_phone);
    v_device text := case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end;
    v_fp text := case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end;
    -- The sender keyed with the server's own salt, so a stored value names no address; with no address at all the
    -- phone is the sender, never one «unknown» every driver shares (audit A8-01).
    v_sender text := left(md5(coalesce(nullif(p_sender, ''), 'device:' || coalesce(v_device, 'none')) || '|' ||
                              coalesce((select salt from private.login_report_salt), '')), 32);
    a private.phone_accounts%rowtype;
    v_found boolean;
    v_ok boolean := false;
    v_email text;
begin
    if p_action not in ('check', 'login', 'register') then return jsonb_build_object('decision', 'bad_request'); end if;
    if v_phone is null then return jsonb_build_object('decision', 'bad_phone'); end if;
    -- One decision at a time per sender and per number (audit 13 EF-05): the limits below were counted before any lock,
    -- so fifty parallel tries all passed «fewer than 10» and ran their bcrypt at once. Sender first, then number, the same
    -- order everywhere.
    perform pg_advisory_xact_lock(hashtext('phone_access_sender:' || v_sender));
    perform pg_advisory_xact_lock(hashtext('phone_access_phone:' || v_phone));
    if (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour'
        and outcome in ('wrong_password', 'wrong_reset', 'not_registered', 'taken', 'check_unknown', 'blocked')) >= coalesce(public.config_int('phone_access_sender_failures'), 30)
       or (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour')
          >= coalesce(public.config_int('phone_access_sender_attempts'), 300)
       -- Feature 3 (audit 13 §8.3): new accounts from one sender in an hour (no SMS proves a number, so a script could
       -- make hundreds). A shared address (a café, a carrier's NAT) still signs up its drivers: the bound is a setting.
       or (p_action = 'register' and (select count(*) from private.phone_access_attempts where sender = v_sender and outcome = 'register'
           and at > now() - interval '1 hour') >= coalesce(public.config_int('phone_access_sender_registers'), 10))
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
        -- A driver checks their own number once; a list of numbers is mostly unregistered: each unregistered number
        -- counts in the failures' bound, so asking about many numbers stops as soon as wrong passwords do (audit A8-01).
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, case when v_found then 'check' else 'check_unknown' end);
        return jsonb_build_object('decision', 'check', 'registered', v_found, 'phone', v_phone);
    end if;

    -- A new password that the rules refuse is answered before anything tells whether the number has an account, and it
    -- counts as a try (audit 13 EF-05: «reset» with «1» answered weak_password or not_registered with nothing counted,
    -- a free scan of which numbers are registered).
    if (p_action = 'register' or (p_action = 'login' and p_reset is not null)) and not private.phone_password_ok(p_password) then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'weak_password');
        return jsonb_build_object('decision', 'weak_password');
    end if;
    if p_action = 'register' then
        -- Never a number another account carries, a typed-in one included: a sign-up proves no possession (no SMS), so
        -- a number held by a squatter is the administration's to resolve (admin_verify_phone, account deletion).
        if v_found or private.phone_taken(v_phone, null, true) then
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'taken');
            return jsonb_build_object('decision', 'taken');
        end if;
        -- A blocked number, device or fingerprint opens no new account (audit 14 C-01; private.identity_blocked, 0137),
        -- answered as a taken number and counted as a failure, so the answer never tells a number is blocked.
        if private.identity_blocked(v_phone, v_device, v_fp) then
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'blocked');
            return jsonb_build_object('decision', 'taken');
        end if;
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'register');
        return jsonb_build_object('decision', 'register', 'phone', v_phone);
    end if;

    -- A sign-in with no password (and no code) is refused the same way for any number, before anything tells whether it
    -- is registered, and with the same bcrypt work (audit 13 EF-23: a registered number skipped it).
    if p_action = 'login' and p_password is null and p_reset is null then
        perform extensions.crypt('', extensions.gen_salt('bf', 10));
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'wrong_password');
        return jsonb_build_object('decision', 'wrong_password');
    end if;
    if not v_found then
        -- The same bcrypt work as a registered number, so the time of the answer tells nothing (audit A8-01).
        perform extensions.crypt(coalesce(p_password, ''), extensions.gen_salt('bf', 10));
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'not_registered');
        return jsonb_build_object('decision', 'not_registered');
    end if;
    if p_reset is not null then
        if a.reset_hash is not null and a.reset_until > now() and a.reset_tries < 5
           and a.reset_hash = encode(sha256(convert_to('reset:' || substr(v_phone, 2) || ':' || p_reset, 'UTF8')), 'hex') then
            -- A blocked account's right code changes nothing (audit A8-05); said only to who holds the code.
            if private.account_blocked(a.user_id) then return jsonb_build_object('decision', 'blocked'); end if;
            update private.phone_accounts set password_hash = extensions.crypt(p_password, extensions.gen_salt('bf', 10)),
                                              reset_hash = null, reset_until = null, reset_tries = 0
            where phone = v_phone;
            insert into public.audit_log (actor, action, target) values (a.user_id, 'phone_password_reset_used', a.user_id::text);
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
    -- After the password, so a blocked number is told only to who knows it (audit A8-05: it logged in and updated itself).
    if private.account_blocked(a.user_id) then return jsonb_build_object('decision', 'blocked'); end if;
    update private.phone_accounts set device_digest = coalesce(v_device, device_digest), fingerprint = coalesce(v_fp, fingerprint),
                                      last_login_at = now()
    where phone = v_phone;
    select email into v_email from auth.users where id = a.user_id;
    insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'login');
    return jsonb_build_object('decision', 'login', 'user_id', a.user_id, 'email', v_email);
end $$;
revoke all on function public.phone_access_decide(text, text, text, text, text, text, text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_decide(text, text, text, text, text, text, text) to service_role';
    end if;
end $$;

-- EF-10: the samples the writer learns from are the broken version's offer screens: not a notification's lines (no
-- tree), not a trip screen (no_directions, trip_mode_stuck), not one the administration marked ignored, from builds that
-- still run and from the last two weeks (a screen the ride app no longer draws taught a profile for nothing).
create or replace function public.autoheal_samples(p_secret text, p_provider text, p_version text) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_min integer := (select min_drivers from private.autoheal_settings where id = 1);
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    return (with ranked as (
                select s.reason, s.nodes, s.received_at, private.autoheal_source(s.ingested_by) src,
                       row_number() over (partition by private.autoheal_source(s.ingested_by) order by s.received_at desc) rn
                from public.screen_samples s
                where s.provider = p_provider and s.target_app_version = p_version and private.autoheal_eligible(s.ingested_by)
                  and s.status <> 'ignored' and s.reason !~ '^notif_' and s.reason not in ('no_directions', 'trip_mode_stuck')
                  and s.received_at > now() - interval '14 days' and private.app_build_runs(s.app_version)),
            final as (select * from ranked where rn <= 3 order by rn, received_at desc limit 10)
            select case when (select count(distinct src) from final) >= v_min
                        then coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'nodes', nodes) order by received_at desc) from final), '[]'::jsonb)
                        else '[]'::jsonb end);
end $$;
revoke all on function public.autoheal_samples(text, text, text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.autoheal_samples(text, text, text) to service_role';
    end if;
end $$;

-- EF-14: the writer's profile is submitted without taps after the accept, and its model name fits the log.
create or replace function public.autoheal_submit(p_secret text, p_provider text, p_version text, p_profile jsonb, p_model text default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_id text := private.autoheal_id(p_provider, p_version);
    a public.engine_policies;
    v_base jsonb; v_profiles jsonb; v_body jsonb; v_errors text[]; v_version integer;
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    if p_provider not in ('jeeny', 'bolt', 'petra') or coalesce(p_version, '') !~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' then
        return jsonb_build_object('ok', false, 'error', 'bad_target');
    end if;
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout')) then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', 'candidate_busy');
        return jsonb_build_object('ok', false, 'error', 'candidate_busy');
    end if;
    if jsonb_typeof(p_profile) <> 'object' then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', 'not_an_object');
        return jsonb_build_object('ok', false, 'error', 'not_an_object');
    end if;
    -- The engine's own id, app and version, and shadow: the model decides how the screen is read, never how it is published.
    -- Taps after the accept are a person's to write (A8-02), whoever calls this: dropped here too, not only in the
    -- function that asks the model (audit 13 EF-14).
    p_profile := p_profile - 'after_accept';
    p_profile := p_profile || jsonb_build_object('id', v_id, 'app', p_provider, 'mode', 'shadow',
        'versions', jsonb_build_object('from', p_version, 'to', p_version));
    select * into a from public.engine_policies where status = 'active';
    v_base := coalesce(a.body, '{}'::jsonb);
    v_profiles := coalesce((select jsonb_agg(x) from jsonb_array_elements(coalesce(v_base -> 'profiles', '[]'::jsonb)) x where x ->> 'id' <> v_id), '[]'::jsonb)
        || jsonb_build_array(p_profile);
    v_body := v_base || jsonb_build_object('schema', greatest(coalesce((v_base ->> 'schema')::int, 1), 5), 'profiles', v_profiles);
    v_errors := private.profile_errors(p_profile) || private.engine_policy_errors(v_body);
    if cardinality(v_errors) > 0 then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', left(array_to_string(v_errors, ', '), 500));
        return jsonb_build_object('ok', false, 'error', 'invalid', 'errors', to_jsonb(v_errors));
    end if;
    insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
    values (v_body, left('autoheal:' || p_provider || ':' || p_version || coalesce(' · ' || p_model, ''), 300), 'rollout', 100, now(), a.min_app_code)
    returning version into v_version;
    insert into private.autoheal_log (provider, version, stage, policy, detail) values (p_provider, p_version, 'shadow', v_version, left(p_model, 500));
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_autoheal', v_version::text, jsonb_build_object('provider', p_provider, 'version', p_version, 'stage', 'shadow'));
    perform private.engine_policy_announce();
    perform private.autoheal_notify('المحرك يعالج نسخة تطبيق رحلات جديدة',
        format('ظهرت مشكلة قبول في %s %s، فكتب المحرك ملف شاشة لها (%s) ويجرّبه الآن في الظل على الجوالات دون أن ينقر به. لا يلزمك شيء.', p_provider, p_version, v_id));
    return jsonb_build_object('ok', true, 'policy', v_version, 'profile', v_id);
end $$;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.autoheal_submit(text, text, text, jsonb, text) to service_role';
    end if;
end $$;

-- EF-12: a blocked account keeps no push token (its broadcasts woke it), and is told so when it sends one.
create or replace function public.register_push_token(p_token text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid();
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    -- A blocked account is woken for nothing: its tokens go, none is kept.
    -- Refused, not a silent success (audit 13 EF-12): the phone kept the token as sent and never sent it again after
    -- the block was lifted.
    if private.account_blocked(v_uid) then
        delete from public.push_tokens where driver_id = v_uid;
        raise exception 'account_blocked' using errcode = '42501';
    end if;
    if p_token is null or char_length(p_token) not between 20 and 4096 or p_token !~ '^[A-Za-z0-9_:.-]+$' then
        raise exception 'invalid_token' using errcode = '22023';
    end if;
    if not exists (select 1 from public.drivers where id = v_uid) then return; end if;
    insert into public.push_tokens (token, driver_id, updated_at) values (p_token, v_uid, now())
    on conflict (token) do update set driver_id = excluded.driver_id, updated_at = now();
    -- At most 5 phones per driver: the oldest tokens go.
    delete from public.push_tokens where driver_id = v_uid and token not in (
        select token from public.push_tokens where driver_id = v_uid order by updated_at desc limit 5);
end $$;
revoke all on function public.register_push_token(text) from public, anon;
grant execute on function public.register_push_token(text) to authenticated;
create or replace function private.push_tokens_on_ban() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    delete from public.push_tokens where driver_id = new.id;
    return new;
end $$;
revoke all on function private.push_tokens_on_ban() from public, anon, authenticated;
drop trigger if exists drivers_ban_drops_push_tokens on public.drivers;
create trigger drivers_ban_drops_push_tokens after update of status on public.drivers
    for each row when (new.status = 'banned' and old.status is distinct from new.status)
    execute function private.push_tokens_on_ban();
delete from public.push_tokens t using public.drivers d where d.id = t.driver_id and d.status = 'banned';

-- EF-18: the attempts' two days are kept by the quarter-hour trim, not by a delete in every anonymous sign-in call.
create or replace function private.phone_access_attempts_trim() returns void
language sql security definer set search_path = pg_catalog, public as $$
    delete from private.phone_access_attempts where at < now() - interval '2 days';
$$;
revoke all on function private.phone_access_attempts_trim() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'phone_access_attempts_trim';
        perform cron.schedule('phone_access_attempts_trim', '7,22,37,52 * * * *', 'select private.phone_access_attempts_trim()');
    end if;
end $$;

-- EF-17: Persian digits are digits here as on the phone (NetworkInputValidator.mobileE164 reads both sets).
create or replace function private.phone_e164(p_raw text) returns text
language sql immutable set search_path = pg_catalog as $$
    with d as (select regexp_replace(translate(coalesce(p_raw, ''), '٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹', '01234567890123456789'), '[^0-9]', '', 'g') v)
    select case
        when v ~ '^05[0-9]{8}$' then '+966' || substr(v, 2)
        when v ~ '^9665[0-9]{8}$' then '+' || v
        when v ~ '^00?9665[0-9]{8}$' then '+' || ltrim(v, '0')
        when v ~ '^07[789][0-9]{7}$' then '+962' || substr(v, 2)
        when v ~ '^9627[789][0-9]{7}$' then '+' || v
        when v ~ '^00?9627[789][0-9]{7}$' then '+' || ltrim(v, '0')
    end from d
$$;
-- The form with one leading zero stays read as before (EF-23): numbers already stored keep their meaning, and the phone
-- never sends it (NetworkInputValidator.mobileE164). An index built on this function is rebuilt with it.
reindex index public.drivers_phone_e164;

-- EF-17: an account the function created and could not bind or remove frees its number after 3 minutes, not 10. A
-- sign-up still in flight (another call creating the same account) cannot be older: an Edge function lives 150 s.
create or replace function public.phone_access_squatter(p_email text) returns uuid
language sql stable security definer set search_path = pg_catalog, public as $$
    select u.id from auth.users u
    where lower(u.email) = lower(p_email)
      and lower(p_email) ~ '^phone-[0-9]{11,15}@users\.sabbaq\.invalid$'
      and u.created_at < now() - interval '3 minutes'
      and not exists (select 1 from private.phone_accounts pa where pa.user_id = u.id)
    limit 1
$$;
revoke all on function public.phone_access_squatter(text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_squatter(text) to service_role';
    end if;
end $$;

-- EF-20: a policy whose note starts with «autoheal» is the self-repair's (autoheal_job, the guard and engine_policy read
-- the note so). The prefix is the server's own: a note an administrator writes never starts with it, so no draft is ever
-- taken for a repair, whatever the save path (a signed-in caller; the server's jobs and the writer run with no user).
create or replace function private.engine_policy_note_reserved() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if auth.uid() is not null and new.note is not null and lower(btrim(new.note)) like 'autoheal%'
       and (tg_op = 'INSERT' or new.note is distinct from old.note) then
        raise exception 'reserved_note' using errcode = '22023';
    end if;
    return new;
end $$;
revoke all on function private.engine_policy_note_reserved() from public, anon, authenticated;
drop trigger if exists engine_policies_note_reserved on public.engine_policies;
create trigger engine_policies_note_reserved before insert or update of note on public.engine_policies
    for each row execute function private.engine_policy_note_reserved();

-- EF-22 (1): every claim counts an attempt, and a row an hour old that no phone was reached by is closed with its reason
-- («expired after N attempts»), not left with no result for the health card to read as stuck.
alter table public.push_queue add column if not exists attempts integer not null default 0;
-- Feature 2 (audit 13 §8.2): a growing wait between attempts (1, 2, 4, 8, then 15 minutes) so an FCM outage is not hit
-- every two minutes, and the last failure's reason kept on the row.
alter table public.push_queue add column if not exists next_attempt_at timestamptz;
alter table public.push_queue add column if not exists last_error text check (last_error is null or char_length(last_error) <= 80);
create or replace function public.push_claim(p_limit integer default 50) returns table (id bigint, driver_id uuid, reason text)
language sql security definer set search_path = pg_catalog, public as $$
    update public.push_queue q set claimed_at = now(), attempts = q.attempts + 1,
        next_attempt_at = now() + interval '1 minute' * least(power(2, q.attempts)::int, 15)
    where q.id in (select p.id from public.push_queue p
                   where p.sent_at is null and p.created_at >= now() - interval '1 hour'
                     and (p.claimed_at is null or p.claimed_at < now() - interval '2 minutes')
                     and (p.next_attempt_at is null or p.next_attempt_at <= now())
                   order by p.id limit least(greatest(coalesce(p_limit, 50), 1), 200)
                   for update skip locked)
    returning q.id, q.driver_id, q.reason
$$;
revoke all on function public.push_claim(integer) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.push_claim(integer) to service_role';
    end if;
end $$;

create or replace function private.push_retry() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    update public.push_queue set result = 'expired after ' || attempts || ' attempts'
    where sent_at is null and result is null and created_at <= now() - interval '1 hour';
    if exists (select 1 from public.push_queue where sent_at is null and created_at > now() - interval '1 hour'
               and created_at < now() - interval '30 seconds'
               and (claimed_at is null or claimed_at < now() - interval '2 minutes')
               and (next_attempt_at is null or next_attempt_at <= now())) then
        perform private.push_kick();
    end if;
end $$;
revoke all on function private.push_retry() from public, anon, authenticated;

-- EF-22 (2): one wake-up per transaction: a block or unblock queued its push through the drivers' trigger and woke the
-- function again itself; the queued rows are all taken by the first call.
create or replace function private.push_kick() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_secret text; v_url text := private.functions_url();
begin
    if current_setting('sabbaq.push_kicked', true) = txid_current()::text then return; end if;
    perform set_config('sabbaq.push_kicked', txid_current()::text, true);
    if v_url is not null and exists (select 1 from pg_extension where extname = 'pg_net') then
        select secret into v_secret from private.push_secret where id = 1;
        execute $q$select net.http_post(
            url := $2 || '/push-send',
            headers := jsonb_build_object('Content-Type', 'application/json', 'x-sabbaq-push', $1),
            body := '{}'::jsonb, timeout_milliseconds := 5000)$q$ using v_secret, v_url;
    end if;
exception when others then null;  -- a push is a bonus: never fail the write that queued it
end $$;
revoke all on function private.push_kick() from public, anon, authenticated;

-- Feature 1 (audit 13 §8.1): the database's calls to the Edge functions (pg_net, fire and forget) were read by nobody: a
-- wrong deployment, a lost secret or a refused call stayed silent. Their last 24 hours in the server card, and the
-- administration told once in six hours when they keep failing.
create or replace function private.pg_net_health_summary() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v jsonb;
begin
    if to_regclass('net._http_response') is null then return jsonb_build_object('available', false); end if;
    execute $q$
        select jsonb_build_object('available', true,
            'calls_24h', count(*),
            'errors_24h', count(*) filter (where error_msg is not null or coalesce(status_code, 0) >= 400),
            'errors_1h', count(*) filter (where (error_msg is not null or coalesce(status_code, 0) >= 400) and created > now() - interval '1 hour'),
            'last_error', (select left(coalesce(error_msg, 'http ' || status_code), 160) from net._http_response
                           where error_msg is not null or coalesce(status_code, 0) >= 400 order by created desc limit 1))
        from net._http_response where created > now() - interval '24 hours'
    $q$ into v;
    return v;
exception when others then return jsonb_build_object('available', false);
end $$;
revoke all on function private.pg_net_health_summary() from public, anon, authenticated;

create or replace function private.pg_net_health_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v jsonb := private.pg_net_health_summary();
begin
    -- Three failed calls in an hour: one is a passing network blip, three is a function that does not answer.
    if coalesce((v ->> 'errors_1h')::int, 0) >= 3
       and not exists (select 1 from public.audit_log where action = 'pg_net_told' and at > now() - interval '6 hours') then
        insert into public.audit_log (actor, action, target, detail) values (null, 'pg_net_told', 'edge', v);
        perform private.engine_policy_tell('دوال الخادم لا تجيب',
            format('فشلت %s نداءات من قاعدة البيانات إلى دوال Edge (push-send أو engine-autoheal) في الساعة الأخيرة. آخر خطأ: %s. تحقق من نشر الدوال وأسرارها.',
                   v ->> 'errors_1h', coalesce(v ->> 'last_error', '—')), 'warning');
        return 'told';
    end if;
    return 'ok';
end $$;
revoke all on function private.pg_net_health_watch() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'pg_net_health_watch';
        perform cron.schedule('pg_net_health_watch', '4,19,34,49 * * * *', 'select private.pg_net_health_watch()');
    end if;
end $$;

create or replace function public.admin_server_health() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_cron jsonb := '[]'::jsonb; v_storage jsonb := '[]'::jsonb;
begin
    perform public.require_admin();
    begin
        select coalesce(jsonb_agg(j order by j.failed_24h desc, j.name), '[]'::jsonb) into v_cron from (
            select jb.jobname name, jb.schedule, jb.active,
                   (select max(d.start_time) from cron.job_run_details d where d.jobid = jb.jobid) last_run,
                   (select d.status from cron.job_run_details d where d.jobid = jb.jobid order by d.start_time desc limit 1) last_status,
                   (select count(*) from cron.job_run_details d where d.jobid = jb.jobid and d.status = 'failed'
                      and d.start_time > now() - interval '24 hours') failed_24h,
                   (select left(d.return_message, 160) from cron.job_run_details d where d.jobid = jb.jobid and d.status = 'failed'
                      order by d.start_time desc limit 1) last_error
            from cron.job jb) j;
    exception when others then v_cron := '[]'::jsonb;
    end;
    begin
        execute $s$select coalesce(jsonb_agg(b order by b.bytes desc), '[]'::jsonb) from (
            select bucket_id bucket, count(*) files, coalesce(sum((metadata ->> 'size')::bigint), 0) bytes
            from storage.objects group by 1) b$s$ into v_storage;
    exception when others then v_storage := '[]'::jsonb;
    end;
    return jsonb_build_object(
        'at', now(),
        'db_bytes', pg_database_size(current_database()),
        'db_limit_bytes', 500 * 1024 * 1024,
        'storage', v_storage,
        'storage_limit_bytes', 1024 * 1024 * 1024,
        'connections', (select count(*) from pg_stat_activity),
        'max_connections', current_setting('max_connections')::int,
        'cache_hit_pct', (select round(100.0 * sum(blks_hit) / nullif(sum(blks_hit + blks_read), 0), 1)
                          from pg_stat_database where datname = current_database()),
        'tables', coalesce((select jsonb_agg(t order by t.bytes desc) from (
            select c.relname name, pg_total_relation_size(c.oid) bytes, s.n_live_tup rows
            from pg_class c join pg_namespace n on n.oid = c.relnamespace
            left join pg_stat_user_tables s on s.relid = c.oid
            where c.relkind = 'r' and n.nspname in ('public', 'private')
            order by pg_total_relation_size(c.oid) desc limit 8) t), '[]'::jsonb),
        'cron', v_cron,
        'push', jsonb_build_object(
            'waiting', (select count(*) from public.push_queue where sent_at is null and created_at > now() - interval '1 hour'),
            'stuck', (select count(*) from public.push_queue where sent_at is null and created_at between now() - interval '1 hour' and now() - interval '5 minutes'),
            'sent_24h', (select count(*) from public.push_queue where sent_at > now() - interval '24 hours'),
            'expired_24h', (select count(*) from public.push_queue where result like 'expired%' and created_at > now() - interval '25 hours')),
        'functions', private.pg_net_health_summary(),
        'telemetry', jsonb_build_object(
            'rows', (select count(*) from public.offer_telemetry_events),
            'rows_24h', (select count(*) from public.offer_telemetry_events where received_at > now() - interval '24 hours'),
            'oldest', (select min(received_at) from public.offer_telemetry_events)),
        'accounts', (select count(*) from auth.users),
        'sessions', (select count(*) from auth.sessions));
end $$;
revoke all on function public.admin_server_health() from public, anon;
grant execute on function public.admin_server_health() to authenticated;

-- Feature 3: an account the function created and could neither bind nor remove (two failed deletes after a failed
-- bind) is removed a day later: a synthetic phone address, no number bound, never signed in.
create or replace function private.phone_orphans_sweep() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_n integer;
begin
    delete from auth.users u
    where lower(u.email) ~ '^phone-[0-9]{11,15}@users\.sabbaq\.invalid$'
      and u.created_at < now() - interval '1 day' and u.last_sign_in_at is null
      and not exists (select 1 from private.phone_accounts pa where pa.user_id = u.id);
    get diagnostics v_n = row_count;
    return v_n;
end $$;
revoke all on function private.phone_orphans_sweep() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'phone_orphans_sweep';
        perform cron.schedule('phone_orphans_sweep', '41 3 * * *', 'select private.phone_orphans_sweep()');
    end if;
end $$;

-- Feature 4 (audit 13 §8.4): the database's two internal secrets (push-send, engine-autoheal) are rotated without a
-- stop: the new one at once for every new call, the previous one still accepted for 10 minutes (a call already sent).
alter table private.push_secret add column if not exists previous_secret text;
alter table private.push_secret add column if not exists previous_until timestamptz;
alter table private.push_secret add column if not exists rotated_at timestamptz;
alter table private.autoheal_secret add column if not exists previous_secret text;
alter table private.autoheal_secret add column if not exists previous_until timestamptz;
alter table private.autoheal_secret add column if not exists rotated_at timestamptz;

create or replace function public.push_send_authorized(p_secret text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_secret, '') <> '' and exists (select 1 from private.push_secret where id = 1
        and (sha256(convert_to(secret, 'UTF8')) = sha256(convert_to(p_secret, 'UTF8'))
             or (previous_secret is not null and previous_until > now()
                 and sha256(convert_to(previous_secret, 'UTF8')) = sha256(convert_to(p_secret, 'UTF8')))))
$$;
create or replace function public.autoheal_authorized(p_secret text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_secret, '') <> '' and exists (select 1 from private.autoheal_secret where id = 1
        and (sha256(convert_to(secret, 'UTF8')) = sha256(convert_to(p_secret, 'UTF8'))
             or (previous_secret is not null and previous_until > now()
                 and sha256(convert_to(previous_secret, 'UTF8')) = sha256(convert_to(p_secret, 'UTF8')))))
$$;

create or replace function public.admin_rotate_internal_secrets() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    update private.push_secret set previous_secret = secret, previous_until = now() + interval '10 minutes', rotated_at = now(),
        secret = replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', '') where id = 1;
    update private.autoheal_secret set previous_secret = secret, previous_until = now() + interval '10 minutes', rotated_at = now(),
        secret = replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', '') where id = 1;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'rotate_internal_secrets', 'push,autoheal', null);
    return jsonb_build_object('ok', true, 'rotated_at', now());
end $$;
revoke all on function public.admin_rotate_internal_secrets() from public, anon;
grant execute on function public.admin_rotate_internal_secrets() to authenticated;

-- Feature 7 (audit 13 §8.7): Google is asked from inside the database, holding a connection up to 4 s per call; at most
-- three such calls at once (a pool of 60 connections stays for everything else). A call that finds no free slot answers
-- «no answer» as a failed fetch does, and the phone goes on with its free lookups. The protocol phones use is unchanged.
create or replace function private.geocode_fetch(p_text text, p_bounds text, p_key text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_slot boolean := false; v_status integer; v_body text; v_json jsonb; v_points jsonb;
begin
    for i in 1..3 loop
        if pg_try_advisory_xact_lock(hashtext('google_fetch'), i) then v_slot := true; exit; end if;
    end loop;
    if not v_slot then return null; end if;
    if not exists (select 1 from pg_extension where extname = 'http') then return null; end if;
    begin
        execute 'select extensions.http_set_curlopt(''CURLOPT_TIMEOUT_MS'', ''4000'')';
        execute format('select status, content from extensions.http_get(%L)',
            'https://maps.googleapis.com/maps/api/geocode/json?language=ar&region=sa&address='
                || private.url_encode(p_text)
                || coalesce('&bounds=' || private.url_encode(p_bounds), '') || '&key=' || private.url_encode(p_key))
            into v_status, v_body;
    exception when others then
        return null;
    end;
    if v_status is distinct from 200 then return null; end if;
    begin
        v_json := v_body::jsonb;
    exception when others then
        return null;
    end;
    if v_json ->> 'status' = 'ZERO_RESULTS' then return jsonb_build_object('points', '[]'::jsonb); end if;
    if v_json ->> 'status' is distinct from 'OK' then return null; end if;
    select coalesce(jsonb_agg(jsonb_build_object(
               'lat', (r -> 'geometry' -> 'location' ->> 'lat')::double precision,
               'lng', (r -> 'geometry' -> 'location' ->> 'lng')::double precision)), '[]'::jsonb)
      into v_points
      from (select r from jsonb_array_elements(v_json -> 'results') r limit 5) s;
    return jsonb_build_object('points', v_points);
end;
$$;
revoke all on function private.geocode_fetch(text, text, text) from public, anon, authenticated;

create or replace function private.places_fetch(p_lat double precision, p_lng double precision, p_radius integer,
                                                p_key text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_slot boolean := false; v_status integer; v_body text; v_lang text; v_any boolean := false; v_out jsonb := '[]'::jsonb; v_seen text[] := '{}';
        r jsonb; v_name text;
begin
    for i in 1..3 loop
        if pg_try_advisory_xact_lock(hashtext('google_fetch'), i) then v_slot := true; exit; end if;
    end loop;
    if not v_slot then return null; end if;
    if not exists (select 1 from pg_extension where extname = 'http') then return null; end if;
    foreach v_lang in array array['ar', 'en'] loop
        begin
            execute 'select extensions.http_set_curlopt(''CURLOPT_TIMEOUT_MS'', ''6000'')';
            execute 'select status, content from extensions.http((''POST'', $1, array[extensions.http_header(''X-Goog-Api-Key'', $2), '
                 || 'extensions.http_header(''X-Goog-FieldMask'', ''places.displayName,places.location'')], ''application/json'', $3)::extensions.http_request)'
               into v_status, v_body
              using 'https://places.googleapis.com/v1/places:searchNearby', p_key,
                    jsonb_build_object('languageCode', v_lang, 'maxResultCount', 20, 'rankPreference', 'DISTANCE',
                        'locationRestriction', jsonb_build_object('circle', jsonb_build_object(
                            'center', jsonb_build_object('latitude', p_lat, 'longitude', p_lng), 'radius', p_radius)))::text;
        exception when others then
            continue;
        end;
        if v_status is distinct from 200 then continue; end if;
        -- A 200 that is not the JSON asked for (a portal's page, a cut answer), or a place without both coordinates, is
        -- skipped like a failed call (audit 06 M-02; geocode_fetch got the same in 0125).
        begin
            for r in select x from jsonb_array_elements(coalesce(v_body::jsonb -> 'places', '[]'::jsonb)) x limit 20 loop
                v_name := btrim(coalesce(r -> 'displayName' ->> 'text', ''));
                if v_name = '' or r -> 'location' -> 'latitude' is null or r -> 'location' -> 'longitude' is null
                   or lower(v_name) = any (v_seen) then continue; end if;
                v_seen := v_seen || lower(v_name);
                v_out := v_out || jsonb_build_array(jsonb_build_object('name', left(v_name, 120),
                    'lat', (r -> 'location' ->> 'latitude')::double precision,
                    'lng', (r -> 'location' ->> 'longitude')::double precision));
            end loop;
            v_any := true;
        exception when others then
            continue;
        end;
    end loop;
    if not v_any then return null; end if;
    return jsonb_build_object('places', v_out);
end;
$$;

revoke all on function private.places_fetch(double precision, double precision, integer, text) from public, anon, authenticated;

-- Feature 8 (audit 13 §8.8): the server's health in one answer for a check that runs outside it (the ops-health Edge
-- function), so a database, cron or push failure is told even when the administration's inbox cannot be reached.
-- Served to the service key only (the ops-health function), never to a signed-in or anonymous caller.
create or replace function public.ops_health_probe() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_cron_failed bigint := 0; v_cron_late bigint := 0; v_net jsonb := private.pg_net_health_summary();
begin
    begin
        select count(*) filter (where d.status = 'failed'), 0 into v_cron_failed, v_cron_late
        from cron.job_run_details d where d.start_time > now() - interval '1 hour';
    exception when others then v_cron_failed := 0;
    end;
    return jsonb_build_object(
        'at', now(),
        'db_bytes', pg_database_size(current_database()),
        'db_limit_bytes', 500 * 1024 * 1024,
        'cron_failed_1h', v_cron_failed,
        'push_stuck', (select count(*) from public.push_queue where sent_at is null and created_at between now() - interval '1 hour' and now() - interval '5 minutes'),
        'functions_errors_1h', coalesce((v_net ->> 'errors_1h')::int, 0));
end $$;
revoke all on function public.ops_health_probe() from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.ops_health_probe() to service_role';
    end if;
end $$;
