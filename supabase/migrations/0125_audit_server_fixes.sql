-- 0125 (owner, 2026-11-22: «عالج كل الصحيح» of the batch-12 audit): three server defects the audit found and the
-- tests below prove.
-- A7-03: learning_candidates dropped every word when any list held a JSON null (NOT (x = ANY (...)) with a null in the
--   set is null, never true); NOT EXISTS over arrays only.
-- A7-02: report_login_failure ran four patterns over an anonymous caller's text before cutting it, and its shared daily
--   bounds refused the newest report once fifteen addresses filled them; the text is cut first and the bounds keep the
--   newest rows.
-- A7-04: phone_access_bind took the number's lock and checked nothing under it.
-- A1-22: a screen sample may name each node's parent («p»), so the admin replay rebuilds the phone's tree.
-- A1-21: a ride app's package is its vendor's name beginning a part of it, as the phone checks (no «thunderbolt»).
-- A8-01: phone_access_decide let one address ask about 300 numbers an hour, answered an unregistered number faster,
--   stored the sender unsalted and let every address-less request share one bound.
-- A8-02: the self-repair's profile check let through what every phone refuses (a rule without selectors, a number
--   written as text, a bad id, app, mode or versions), so its policy reached no phone; it reads them as the phone does.

create or replace function private.learning_candidates(p_since timestamptz)
returns table (category text, word text, samples int, drivers int, manual boolean)
language sql stable security definer set search_path = pg_catalog, public as $$
    with s as (
        select s.id, s.ingested_by, r.reason, s.reason like 'manual\_%' manual, s.nodes,
               -- The screen's height, from the largest bottom edge; null when the sample carries no bounds.
               (select max(private.bound_int(n, 3)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') h,
               (select max(private.bound_int(n, 2)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') w
        from public.screen_samples s join public.drivers dr on dr.id = s.ingested_by
        -- An offer notification's lines (notif_*) teach the time and fare words as a missed screen's do; one whose fare
        -- and time were both unread (notif_no_data) is read for both.
        cross join lateral unnest(case when s.reason = 'notif_no_data' then array['miss_no_minutes', 'miss_no_price']
                                       else array[regexp_replace(s.reason, '^(manual|notif)_', 'miss_')] end) r(reason)
        where s.received_at > p_since and s.provider = 'jeeny'
          and (s.reason like 'miss\_%' or s.reason like 'manual\_%' or s.reason like 'notif\_%')
          and dr.status = 'active' and private.plan_state(dr.trial_until, dr.pro_until) in ('subscribed', 'trial')),
    toks as (
        select s.ingested_by, s.reason, s.manual, btrim(n ->> 't') t, coalesce(n ->> 'c', '') c,
               coalesce(n -> 'k' = 'true'::jsonb, false) k, coalesce(n -> 'e' = 'true'::jsonb, true) e,
               -- Inside a wide clickable control in the lower part of the screen (Jeeny's accept control around its
               -- label); a destination line at the bottom is no control's label. Null when the sample has no bounds.
               case when jsonb_typeof(n -> 'b') = 'array' and s.h > 0 then exists (
                   select 1 from jsonb_array_elements(s.nodes) p
                   where p -> 'k' = 'true'::jsonb and jsonb_typeof(p -> 'b') = 'array'
                     and private.bound_int(p, 1) >= s.h * 0.6 and private.bound_int(p, 2) - private.bound_int(p, 0) >= s.w * 0.5
                     and private.bound_int(p, 0) <= private.bound_int(n, 0) and private.bound_int(p, 1) <= private.bound_int(n, 1)
                     and private.bound_int(p, 2) >= private.bound_int(n, 2) and private.bound_int(p, 3) >= private.bound_int(n, 3)) end low
        from s, jsonb_array_elements(s.nodes) n
        where n ? 't'),
    cand as (
        -- A unit follows its number: «5 دقايق», «12mnt».
        select 'time' category, substring(t from '(?:^|\s)[0-9]{1,3}\s*([^\s0-9]{2,24})$') word, ingested_by, manual
        from toks where reason = 'miss_no_minutes'
        union all
        select 'currency',
               coalesce(substring(t from '^[0-9]+[.,][0-9]{1,2}\s*([^\s0-9.,]{1,12})$'), substring(t from '^([^\s0-9.,]{1,12})\s*[0-9]+[.,][0-9]{1,2}$')),
               ingested_by, manual
        from toks where reason = 'miss_no_price'
        union all
        -- The accept control's label: a button, or a text in the lower part where the control is (Jeeny's Compose label).
        select 'accept', t, ingested_by, manual
        from toks where reason = 'miss_no_accept' and e and (c ~ '(Button|Chip)$' or (c ~ 'TextView$' and coalesce(low, true)))
          and t !~ '[0-9٠-٩،,]' and length(t) <= 24 and array_length(regexp_split_to_array(t, '\s+'), 1) <= 3)
    select category, word, count(*)::int, count(distinct ingested_by)::int, bool_or(manual)
    from cand
    where word is not null and word ~ '[A-Za-zء-ي]' and word !~ '[0-9٠-٩,@]'
      and not private.learning_noise(word)
      and not exists (select 1 from unnest(regexp_split_to_array(lower(word), '\s+')) p where p = any (private.reserved_words()))
      -- NOT EXISTS, not «NOT (x = ANY (...))»: one null in a list made every word unknown-to-be-new and the learning
      -- returned nothing at all (audit A7-03); and a list that is not an array is skipped, never an error.
      and not exists (select 1 from (select private.shared_lexicon_row() l) x, unnest(array['accept', 'time', 'currency', 'noise']) k,
                             jsonb_array_elements_text(case when jsonb_typeof(x.l -> k) = 'array' then x.l -> k else '[]'::jsonb end) w
                      where w is not null and lower(w) = lower(word))
      -- Nor a word the engine policy in force already adds or removes in any list (0111): a remote fix is no new word.
      and not exists (select 1
                      from public.engine_policies a,
                           jsonb_each(case when jsonb_typeof(a.body -> 'lists') = 'object' then a.body -> 'lists' else '{}'::jsonb end) l(k, v),
                           jsonb_array_elements_text(
                               (case when jsonb_typeof(v -> 'add') = 'array' then v -> 'add' else '[]'::jsonb end)
                               || (case when jsonb_typeof(v -> 'remove') = 'array' then v -> 'remove' else '[]'::jsonb end)) w
                      where a.status in ('active', 'pilot', 'rollout') and w is not null and lower(w) = lower(word))
    group by 1, 2
$$;
revoke all on function private.learning_candidates(timestamptz) from public, anon, authenticated;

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
    -- Cut first (audit A7-02): an anonymous caller's megabytes never reach the four patterns below.
    v_detail := left(coalesce(p_detail, ''), 400);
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

    -- One sender stays at 20 a day. The shared bounds no longer refuse the newest report (audit A7-02: fifteen addresses
    -- filled a cause's 300 and hid every real failure for a day): the report goes in and the oldest beyond each bound
    -- goes out, so what the panel shows is always the newest; the bounds still hold the table's size.
    if (select count(*) from private.login_failures where source = v_source and at > now() - interval '1 day') >= 20 then return; end if;
    perform pg_advisory_xact_lock(hashtext('login_failures'));
    delete from private.login_failures where at < now() - interval '30 days';
    insert into private.login_failures (stage, code, http, provider_code, detail, support_id, app_version, maker, sdk, source)
    values (p_stage, p_code, p_http, p_provider_code, v_detail, p_support_id, p_app_version, p_maker, p_sdk, v_source);
    -- Newest by time, then by id: reports of one moment (one transaction) still keep the last one.
    delete from private.login_failures where ctid in (select ctid from private.login_failures
        where stage = p_stage and code = p_code and at > now() - interval '1 day' order by at desc, id desc offset 300);
    delete from private.login_failures where ctid in (select ctid from private.login_failures
        where stage = p_stage and at > now() - interval '1 day' order by at desc, id desc offset 1000);
    delete from private.login_failures where ctid in (select ctid from private.login_failures
        where at > now() - interval '1 day' order by at desc, id desc offset 3000);
end;
$$;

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
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_bind(text, uuid, text, text, text, text) to service_role';
    end if;
end $$;

create or replace function private.profile_errors(p jsonb) returns text[]
language plpgsql immutable set search_path = pg_catalog, public as $$
declare
    e text[] := '{}'; k text; sel jsonb; list jsonb; f text; step jsonb;
    sel_keys text[] := array['id', 'text', 'starts', 'contains', 'cls', 'clickable', 'region', 'in'];
begin
    if jsonb_typeof(p) <> 'object' then return array['profile']; end if;
    for k in select jsonb_object_keys(p) loop
        if k not in ('id', 'app', 'versions', 'mode', 'kind', 'when', 'unless', 'accept', 'price', 'minutes', 'destination', 'pickup',
                     'confirm', 'still_offer', 'addresses', 'payment', 'rating', 'wait_save', 'after_accept') then e := e || ('unknown:' || k); end if;
    end loop;
    if p ? 'kind' and coalesce(p ->> 'kind', '') not in ('offer', 'trip', 'not_offer') then e := e || 'kind'::text; end if;
    -- As the phone reads them (ScreenProfiles.parse): the id, the app, the mode, and versions as dotted numbers.
    if coalesce(p ->> 'id', '') !~ '^[a-z0-9_]{1,32}$' or jsonb_typeof(p -> 'id') is distinct from 'string' then e := e || 'id'::text; end if;
    if coalesce(p ->> 'app', '') not in ('jeeny', 'bolt', 'petra') or jsonb_typeof(p -> 'app') is distinct from 'string' then e := e || 'app'::text; end if;
    if p ? 'mode' and (jsonb_typeof(p -> 'mode') <> 'string' or (p ->> 'mode') not in ('shadow', 'live', 'block')) then e := e || 'mode'::text; end if;
    if p ? 'versions' and (jsonb_typeof(p -> 'versions') <> 'object'
         or exists (select 1 from jsonb_object_keys(p -> 'versions') y where y not in ('from', 'to'))
         or exists (select 1 from jsonb_each(p -> 'versions') v where jsonb_typeof(v.value) <> 'string' or (v.value #>> '{}') !~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$'))
    then e := e || 'versions'::text; end if;
    -- Every list of selectors, wherever it sits.
    for f, list in
        select x.f, x.l from (values
            ('when', p -> 'when'), ('unless', p -> 'unless'), ('confirm', p -> 'confirm'), ('still_offer', p -> 'still_offer'),
            ('wait_save', p -> 'wait_save'), ('accept.find', p -> 'accept' -> 'find'), ('price.find', p -> 'price' -> 'find'),
            ('minutes.find', p -> 'minutes' -> 'find'), ('rating.find', p -> 'rating' -> 'find'), ('destination.find', p -> 'destination' -> 'find'),
            ('pickup.find', p -> 'pickup' -> 'find'), ('addresses.find', p -> 'addresses' -> 'find'),
            ('payment.cash', p -> 'payment' -> 'cash'), ('payment.card', p -> 'payment' -> 'card')) x(f, l)
        where x.l is not null
        union all
        select 'after_accept.find', s -> 'find' from jsonb_array_elements(case when jsonb_typeof(p -> 'after_accept') = 'array' then p -> 'after_accept' else '[]'::jsonb end) s
    loop
        if jsonb_typeof(list) <> 'array' or jsonb_array_length(list) > 8 then e := e || f; continue; end if;
        for sel in select * from jsonb_array_elements(list) loop
            if jsonb_typeof(sel) <> 'object' or sel = '{}'::jsonb
               or exists (select 1 from jsonb_object_keys(sel) y where y <> all (sel_keys))
               or (sel ? 'id' and coalesce(sel ->> 'id', '') !~ '^[A-Za-z0-9_]{1,64}$')
               or (sel ? 'cls' and coalesce(sel ->> 'cls', '') !~ '^[A-Za-z0-9_.]{1,64}$')
               or exists (select 1 from unnest(array['text', 'starts', 'contains']) t where sel ? t and (
                      jsonb_typeof(sel -> t) <> 'string' or char_length(btrim(sel ->> t)) not between 1 and 40 or (sel ->> t) ~ '[[:cntrl:]]'))
               or (sel ? 'clickable' and jsonb_typeof(sel -> 'clickable') <> 'boolean')
               or (sel ? 'in' and sel -> 'in' <> '"accept"'::jsonb)
               or (sel ? 'region' and (jsonb_typeof(sel -> 'region') <> 'array' or jsonb_array_length(sel -> 'region') <> 2
                      or exists (select 1 from jsonb_array_elements(sel -> 'region') r where jsonb_typeof(r) <> 'number' or (r #>> '{}')::numeric not between 0 and 1)
                      or (sel -> 'region' ->> 0)::numeric >= (sel -> 'region' ->> 1)::numeric))
            then e := e || f; exit; end if;
        end loop;
    end loop;
    if p ? 'accept' and (jsonb_typeof(p -> 'accept') <> 'object'
         or exists (select 1 from jsonb_object_keys(p -> 'accept') y where y not in ('find', 'climb', 'max_share', 'point'))
         or (p -> 'accept' ? 'climb' and (jsonb_typeof(p -> 'accept' -> 'climb') <> 'number' or (p -> 'accept' ->> 'climb') !~ '^[0-6]$'))
         -- The phone needs the control's selectors (ScreenProfiles: required): a rule without them refused the policy there.
         or jsonb_typeof(p -> 'accept' -> 'find') is distinct from 'array' or jsonb_array_length(p -> 'accept' -> 'find') = 0
         or (p -> 'accept' ? 'max_share' and (jsonb_typeof(p -> 'accept' -> 'max_share') <> 'number' or (p -> 'accept' ->> 'max_share')::numeric not between 0.05 and 1))
         or (p -> 'accept' ? 'point' and coalesce(p -> 'accept' ->> 'point', '') not in ('target', 'label'))) then e := e || 'accept'::text; end if;
    foreach f in array array['price', 'minutes', 'rating', 'destination', 'pickup', 'addresses'] loop
        if p ? f and (jsonb_typeof(p -> f) <> 'object'
             or exists (select 1 from jsonb_object_keys(p -> f) y where y not in ('find', 'take', 'range', 'pick'))
             or jsonb_typeof(p -> f -> 'find') is distinct from 'array' or jsonb_array_length(p -> f -> 'find') = 0
             or (p -> f ? 'take' and coalesce(p -> f ->> 'take', '') not in ('number', 'currency_number', 'text'))
             or (p -> f ? 'pick' and coalesce(p -> f ->> 'pick', '') not in ('first', 'last'))
             or (p -> f ? 'range' and (jsonb_typeof(p -> f -> 'range') <> 'array' or jsonb_array_length(p -> f -> 'range') <> 2
                  or exists (select 1 from jsonb_array_elements(p -> f -> 'range') r where jsonb_typeof(r) <> 'number' or (r #>> '{}')::numeric not between 0 and 100000)
                  or (p -> f -> 'range' ->> 0)::numeric > (p -> f -> 'range' ->> 1)::numeric))) then e := e || f; end if;
    end loop;
    if p ? 'payment' and (jsonb_typeof(p -> 'payment') <> 'object' or p -> 'payment' = '{}'::jsonb
         or exists (select 1 from jsonb_object_keys(p -> 'payment') y where y not in ('cash', 'card'))) then e := e || 'payment'::text; end if;
    if p ? 'after_accept' and (jsonb_typeof(p -> 'after_accept') <> 'array' or jsonb_array_length(p -> 'after_accept') not between 1 and 3
         or exists (select 1 from jsonb_array_elements(p -> 'after_accept') s where jsonb_typeof(s) <> 'object'
              or exists (select 1 from jsonb_object_keys(s) y where y not in ('find', 'within_ms'))
              or jsonb_typeof(s -> 'find') is distinct from 'array' or jsonb_array_length(s -> 'find') = 0
              or (s ? 'within_ms' and (jsonb_typeof(s -> 'within_ms') <> 'number' or (s ->> 'within_ms') !~ '^[0-9]+$'
                  or (s ->> 'within_ms')::numeric not between 100 and 5000)))) then
        e := e || 'after_accept'::text;
    end if;
    if jsonb_typeof(p -> 'when') is distinct from 'array' or jsonb_array_length(p -> 'when') = 0 then e := e || 'when'::text; end if;
    if coalesce(p ->> 'kind', 'offer') = 'offer' and coalesce(p ->> 'mode', 'shadow') <> 'block'
       and jsonb_typeof(p -> 'accept') is distinct from 'object' then e := e || 'accept_required'::text; end if;
    return e;
end $$;
revoke all on function private.profile_errors(jsonb) from public, anon, authenticated;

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
    delete from private.phone_access_attempts where at < now() - interval '2 days';
    if (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour'
        and outcome in ('wrong_password', 'wrong_reset', 'not_registered', 'taken', 'check_unknown')) >= coalesce(public.config_int('phone_access_sender_failures'), 30)
       or (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour')
          >= coalesce(public.config_int('phone_access_sender_attempts'), 300)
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

    if p_action = 'register' then
        if not private.phone_password_ok(p_password) then return jsonb_build_object('decision', 'weak_password'); end if;
        -- Never a number another account carries, a typed-in one included: a sign-up proves no possession (no SMS), so
        -- a number held by a squatter is the administration's to resolve (admin_verify_phone, account deletion).
        if v_found or private.phone_taken(v_phone, null, true) then
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'taken');
            return jsonb_build_object('decision', 'taken');
        end if;
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'register');
        return jsonb_build_object('decision', 'register', 'phone', v_phone);
    end if;

    if not v_found then
        -- The same bcrypt work as a registered number, so the time of the answer tells nothing (audit A8-01).
        perform extensions.crypt(coalesce(p_password, ''), extensions.gen_salt('bf', 10));
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'not_registered');
        return jsonb_build_object('decision', 'not_registered');
    end if;
    if p_reset is not null then
        if not private.phone_password_ok(p_password) then return jsonb_build_object('decision', 'weak_password'); end if;
        if a.reset_hash is not null and a.reset_until > now() and a.reset_tries < 5
           and a.reset_hash = encode(sha256(convert_to('reset:' || substr(v_phone, 2) || ':' || p_reset, 'UTF8')), 'hex') then
            -- A blocked account's right code changes nothing (audit A8-05); said only to who holds the code.
            if private.account_blocked(a.user_id) then return jsonb_build_object('decision', 'blocked'); end if;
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

create or replace function private.engine_policy_errors(p_body jsonb) returns text[]
language plpgsql immutable set search_path = pg_catalog, public as $$
declare
    s jsonb := private.engine_policy_spec();
    e text[] := '{}';
    k text; v jsonb; kind text; part text; item jsonb; n numeric; v_schema int := 1;
begin
    if p_body is null or jsonb_typeof(p_body) <> 'object' then return array['body']; end if;
    if octet_length(p_body::text) > 60000 then return array['too_large']; end if;
    for k in select jsonb_object_keys(p_body) loop
        if k not in ('schema', 'lists', 'timing', 'switches', 'reading', 'tap', 'profiles', 'zones', 'decision', 'code') then e := e || ('unknown:' || k); end if;
    end loop;
    if p_body ? 'schema' then
        if p_body -> 'schema' not in ('1'::jsonb, '2'::jsonb, '3'::jsonb, '4'::jsonb, '5'::jsonb, '6'::jsonb, '7'::jsonb, '8'::jsonb, '9'::jsonb, '10'::jsonb, '11'::jsonb, '12'::jsonb) then e := e || 'schema'::text; v_schema := null;
        else v_schema := (p_body ->> 'schema')::int; end if;
    end if;
    if v_schema in (1, 2) and jsonb_typeof(p_body -> 'switches') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'switches') x
        where x in (select jsonb_array_elements_text(s -> 'schema3_switches'))) then
        e := e || 'schema'::text;
    end if;
    if v_schema in (1, 2, 3) and exists (
        select 1 from unnest(array['lists', 'timing', 'switches']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema4_keys')))) then
        e := e || 'schema'::text;
    end if;
    -- Phones of schema 4 and below refuse "tap" and "profiles": a policy using them is schema 5.
    if v_schema in (1, 2, 3, 4) and (p_body ? 'tap' or p_body ? 'profiles' or p_body ? 'zones') then e := e || 'schema_needs_5'::text; end if;
    -- Phones of schema 5 and below refuse "decision": a policy using it is schema 6.
    if v_schema in (1, 2, 3, 4, 5) and (p_body ? 'decision' or exists (
        select 1 from unnest(array['lists', 'timing']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema6_keys')))))
    then e := e || 'schema_needs_6'::text; end if;
    -- Phones of schema 6 and below refuse the semantic tap cap: a policy using it is schema 7.
    if v_schema in (1, 2, 3, 4, 5, 6) and jsonb_typeof(p_body -> 'timing') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'timing') x where x in (select jsonb_array_elements_text(s -> 'schema7_keys')))
    then e := e || 'schema_needs_7'::text; end if;
    -- Phones of schema 7 and below refuse the place wait, the two rules and the street lists: a policy using one is schema 8.
    if v_schema in (1, 2, 3, 4, 5, 6, 7) and exists (
        select 1 from unnest(array['decision', 'lists']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema8_keys'))))
    then e := e || 'schema_needs_8'::text; end if;
    -- Phones of schema 8 and below refuse turbo's condition rule: a policy using it is schema 9.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8) and jsonb_typeof(p_body -> 'decision') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'decision') x where x in (select jsonb_array_elements_text(s -> 'schema9_keys')))
    then e := e || 'schema_needs_9'::text; end if;
    -- Phones of schema 9 and below refuse "code": a policy carrying an engine package is schema 10.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9) and p_body ? 'code' then e := e || 'schema_needs_10'::text; end if;
    -- Phones of schema 10 and below refuse the notification path's switch and wait: a policy using one is schema 11.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9, 10) and exists (
        select 1 from unnest(array['timing', 'switches']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema11_keys'))))
    then e := e || 'schema_needs_11'::text; end if;
    -- Phones of schema 11 and below refuse the needless-wait rule: a policy using it is schema 12.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11) and exists (
        select 1 from unnest(array['decision', 'timing']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema12_keys'))))
    then e := e || 'schema_needs_12'::text; end if;
    -- The engine package: exactly its six keys, an https .js link, a SHA-256, a base64 signature (EnginePolicy.parseCode).
    if p_body ? 'code' then
        v := p_body -> 'code';
        if jsonb_typeof(v) <> 'object' then e := e || 'code'::text;
        elsif (select array_agg(x order by x) from jsonb_object_keys(v) x) <> array['api', 'mode', 'sha256', 'sig', 'url', 'version'] then e := e || 'code:keys'::text;
        else
            if jsonb_typeof(v -> 'version') <> 'number' or (v ->> 'version') !~ '^[0-9]+$'
               or (v ->> 'version')::numeric not between (s #>> '{code,version,0}')::numeric and (s #>> '{code,version,1}')::numeric then e := e || 'code:version'::text; end if;
            if jsonb_typeof(v -> 'api') <> 'number' or (v ->> 'api') !~ '^[0-9]+$'
               or (v ->> 'api')::numeric not between (s #>> '{code,api,0}')::numeric and (s #>> '{code,api,1}')::numeric then e := e || 'code:api'::text; end if;
            if jsonb_typeof(v -> 'url') <> 'string' or length(v ->> 'url') > (s #>> '{code,max_url}')::int or (v ->> 'url') !~ '^https://\S+\.js$' then e := e || 'code:url'::text; end if;
            if jsonb_typeof(v -> 'sha256') <> 'string' or (v ->> 'sha256') !~ '^[0-9a-f]{64}$' then e := e || 'code:sha256'::text; end if;
            if jsonb_typeof(v -> 'sig') <> 'string' or length(v ->> 'sig') > (s #>> '{code,max_sig}')::int or (v ->> 'sig') !~ '^[A-Za-z0-9+/]+={0,2}$' then e := e || 'code:sig'::text; end if;
            if jsonb_typeof(v -> 'mode') <> 'string' or not ((s -> 'code' -> 'modes') ? (v ->> 'mode')) then e := e || 'code:mode'::text; end if;
        end if;
    end if;
    -- A policy using a schema-2 part must say so, so that it is never served to older phones.
    if v_schema = 1 and (p_body ? 'reading' or (jsonb_typeof(p_body -> 'lists') = 'object' and exists (
            select 1 from jsonb_object_keys(p_body -> 'lists') x
            where x in (select jsonb_array_elements_text(s -> 'schema2_lists')))))
    then e := e || 'schema_needs_2'::text; end if;

    if p_body ? 'lists' then
        if jsonb_typeof(p_body -> 'lists') <> 'object' then e := e || 'lists'::text;
        else for k, v in select * from jsonb_each(p_body -> 'lists') loop
            kind := s -> 'lists' ->> k;
            if kind is null then e := e || ('unknown_list:' || k); continue; end if;
            if jsonb_typeof(v) <> 'object' or exists (select 1 from jsonb_object_keys(v) x where x not in ('add', 'remove')) then
                e := e || ('list:' || k); continue;
            end if;
            foreach part in array array['add', 'remove'] loop
                if not v ? part or v -> part = 'null'::jsonb then continue; end if;
                if jsonb_typeof(v -> part) <> 'array' or jsonb_array_length(v -> part) > (s ->> 'max_entries')::int then
                    e := e || ('list:' || k); continue;
                end if;
                for item in select * from jsonb_array_elements(v -> part) loop
                    if jsonb_typeof(item) <> 'string'
                       or (kind = 'id' and (item #>> '{}') !~ '^[A-Za-z0-9_]{1,64}$')
                       or (kind = 'package' and (char_length(item #>> '{}') not between 3 and 100
                            or (item #>> '{}') !~ '^[A-Za-z][A-Za-z0-9_]*([.][A-Za-z][A-Za-z0-9_]*)+$'
                            -- Only the ride app's own name: never another app (EnginePolicy.packageOk).
                            or lower(item #>> '{}') ~ '^(app[.]sabbaq|android|com[.]android|com[.]google|com[.]samsung|com[.]miui|com[.]huawei)([.]|$)'
                            or not exists (select 1 from jsonb_array_elements_text(s -> 'package_vendors' -> k) w
                                           where lower(item #>> '{}') ~ ('(^|[.])' || w))))
                       or (kind = 'word' and (char_length(btrim(item #>> '{}')) = 0
                            or char_length(btrim(item #>> '{}')) > (s ->> 'max_word')::int
                            or (item #>> '{}') ~ '[[:cntrl:]]')) then
                        e := e || ('entry:' || k); exit;
                    end if;
                end loop;
            end loop;
        end loop; end if;
    end if;

    if p_body ? 'timing' then
        if jsonb_typeof(p_body -> 'timing') <> 'object' then e := e || 'timing'::text;
        else for k, v in select * from jsonb_each(p_body -> 'timing') loop
            if k = 'reread_delays_ms' then
                if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'reread' ->> 2)::int
                   or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'number'
                              or (x #>> '{}')::numeric <> trunc((x #>> '{}')::numeric)
                              or (x #>> '{}')::numeric not between (s -> 'reread' ->> 0)::numeric and (s -> 'reread' ->> 1)::numeric) then
                    e := e || 'timing:reread_delays_ms'::text;
                end if;
            elsif s -> 'timing' ? k then
                if jsonb_typeof(v) <> 'number' then e := e || ('timing:' || k); continue; end if;
                n := (v #>> '{}')::numeric;
                if n <> trunc(n) or n not between (s -> 'timing' -> k ->> 0)::numeric and (s -> 'timing' -> k ->> 1)::numeric then
                    e := e || ('timing:' || k);
                end if;
            else e := e || ('unknown_timing:' || k);
            end if;
        end loop; end if;
    end if;

    if p_body ? 'switches' then
        if jsonb_typeof(p_body -> 'switches') <> 'object' then e := e || 'switches'::text;
        else for k, v in select * from jsonb_each(p_body -> 'switches') loop
            if not (s -> 'switches') ? k then e := e || ('unknown_switch:' || k);
            elsif jsonb_typeof(v) <> 'boolean' then e := e || ('switch:' || k);
            end if;
        end loop; end if;
    end if;

    if p_body ? 'reading' then
        if jsonb_typeof(p_body -> 'reading') <> 'object' then e := e || 'reading'::text;
        else
            for k in select jsonb_object_keys(p_body -> 'reading') loop
                if k not in ('jeeny_missing_minutes', 'unknown_time', 'jeeny_time_phrases') then e := e || ('unknown_reading:' || k); end if;
            end loop;
            v := p_body -> 'reading' -> 'jeeny_missing_minutes';
            if v is not null and not (
                 v in ('"skip"'::jsonb, '"unknown"'::jsonb)
                 or (jsonb_typeof(v) = 'number' and (v #>> '{}') ~ '^[0-9]+$' and (v #>> '{}')::numeric <= (s -> 'reading' ->> 'max_fixed_minutes')::numeric))
            then e := e || 'reading:jeeny_missing_minutes'::text; end if;
            v := p_body -> 'reading' -> 'unknown_time';
            if v is not null and v not in ('"pass"'::jsonb, '"fail"'::jsonb) then e := e || 'reading:unknown_time'::text; end if;
            v := p_body -> 'reading' -> 'jeeny_time_phrases';
            if v is not null and (jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'reading' ->> 'max_phrases')::int
                 or exists (select 1 from jsonb_array_elements(v) x where
                      jsonb_typeof(x) <> 'object'
                      or exists (select 1 from jsonb_object_keys(x) y where y not in ('text', 'minutes'))
                      or jsonb_typeof(x -> 'text') is distinct from 'string'
                      or char_length(btrim(x ->> 'text')) not between 1 and (s ->> 'max_word')::int
                      or (x ->> 'text') ~ '[[:cntrl:]]'
                      or jsonb_typeof(x -> 'minutes') is distinct from 'number'
                      or (x ->> 'minutes') !~ '^[0-9]+$'
                      or (x ->> 'minutes')::numeric > (s -> 'reading' ->> 'max_phrase_minutes')::numeric))
            then e := e || 'reading:jeeny_time_phrases'::text; end if;
        end if;
    end if;

    if p_body ? 'tap' then
        if jsonb_typeof(p_body -> 'tap') <> 'object' then e := e || 'tap'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'tap') loop
                if k = 'climb_hops' then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'tap' -> 'climb_hops' ->> 0)::numeric and (s -> 'tap' -> 'climb_hops' ->> 1)::numeric
                    then e := e || 'tap:climb_hops'::text; end if;
                elsif k = 'max_target_share' then
                    if jsonb_typeof(v) <> 'number'
                       or (v #>> '{}')::numeric not between (s -> 'tap' -> 'max_target_share' ->> 0)::numeric and (s -> 'tap' -> 'max_target_share' ->> 1)::numeric
                    then e := e || 'tap:max_target_share'::text; end if;
                elsif k = 'methods' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) = 0 or jsonb_array_length(v) > 3
                       or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'string'
                                  or not (s -> 'tap' -> 'methods') ? (x #>> '{}'))
                       or (select count(distinct x #>> '{}') from jsonb_array_elements(v) x) <> jsonb_array_length(v)
                    then e := e || 'tap:methods'::text; end if;
                else e := e || ('unknown_tap:' || k);
                end if;
            end loop;
        end if;
    end if;

    if p_body ? 'zones' then
        if jsonb_typeof(p_body -> 'zones') <> 'object' then e := e || 'zones'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'zones') loop
                if k = 'geocode_order' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) = 0
                       or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'string' or not (s -> 'zones' -> 'geocode_order') ? (x #>> '{}'))
                       or (select count(distinct x #>> '{}') from jsonb_array_elements(v) x) <> jsonb_array_length(v)
                    then e := e || 'zones:geocode_order'::text; end if;
                elsif (s -> 'zones') ? k then
                    if jsonb_typeof(v) <> 'number'
                       or (k in ('verdict_ttl_ms', 'corridor_every_ms') and (v #>> '{}') !~ '^[0-9]+$')
                       or (v #>> '{}')::numeric not between (s -> 'zones' -> k ->> 0)::numeric and (s -> 'zones' -> k ->> 1)::numeric
                    then e := e || ('zones:' || k); end if;
                else e := e || ('unknown_zones:' || k);
                end if;
            end loop;
        end if;
    end if;

    -- Profiles: the envelope here (count, keys, app, mode, kind, ids, sizes); every phone checks each selector
    -- and refuses the whole policy on any fault, keeping the one it had (docs/REMOTE_ENGINE_V5.md).
    if p_body ? 'profiles' then
        if jsonb_typeof(p_body -> 'profiles') <> 'array' or jsonb_array_length(p_body -> 'profiles') > (s -> 'profiles' ->> 'max')::int then
            e := e || 'profiles'::text;
        else
            for item in select * from jsonb_array_elements(p_body -> 'profiles') loop
                if jsonb_typeof(item) <> 'object'
                   or exists (select 1 from jsonb_object_keys(item) x where not (s -> 'profiles' -> 'keys') ? x)
                   or coalesce(item ->> 'id', '') !~ '^[a-z0-9_]{1,32}$'
                   or not (s -> 'profiles' -> 'apps') ? coalesce(item ->> 'app', '')
                   or (item ? 'mode' and not (s -> 'profiles' -> 'modes') ? coalesce(item ->> 'mode', ''))
                   or (item ? 'kind' and not (s -> 'profiles' -> 'kinds') ? coalesce(item ->> 'kind', ''))
                   or jsonb_typeof(item -> 'when') is distinct from 'array'
                   or jsonb_array_length(item -> 'when') not between 1 and (s -> 'profiles' ->> 'max_selectors')::int
                   or (coalesce(item ->> 'kind', 'offer') = 'offer' and coalesce(item ->> 'mode', 'shadow') <> 'block'
                       and jsonb_typeof(item -> 'accept') is distinct from 'object')
                then e := e || ('profile:' || coalesce(item ->> 'id', '?')); end if;
            end loop;
            if (select count(distinct x ->> 'id') from jsonb_array_elements(p_body -> 'profiles') x) <> jsonb_array_length(p_body -> 'profiles') then
                e := e || 'profiles:duplicate_id'::text;
            end if;
        end if;
    end if;
    if p_body ? 'decision' then
        if jsonb_typeof(p_body -> 'decision') <> 'object' then e := e || 'decision'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'decision') loop
                if k in ('destination_hold_ms', 'zone_hold_ms') then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'decision' -> k ->> 0)::numeric
                                                       and (s -> 'decision' -> k ->> 1)::numeric
                    then e := e || ('decision:' || k); end if;
                elsif k in ('max_holds', 'clock_tamper_hours', 'zone_holds') then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'decision' -> k ->> 0)::numeric and (s -> 'decision' -> k ->> 1)::numeric
                    then e := e || ('decision:' || k); end if;
                elsif (s -> 'decision' -> 'flags') ? k then
                    if jsonb_typeof(v) <> 'boolean' then e := e || ('decision:' || k); end if;
                elsif k = 'place_terms' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'decision' -> 'place_terms' ->> 'max_groups')::int
                       or exists (select 1 from jsonb_array_elements(v) g where
                            jsonb_typeof(g) <> 'array'
                            or jsonb_array_length(g) not between (s -> 'decision' -> 'place_terms' -> 'group' ->> 0)::int
                                                             and (s -> 'decision' -> 'place_terms' -> 'group' ->> 1)::int
                            or exists (select 1 from jsonb_array_elements(g) w where
                                 jsonb_typeof(w) <> 'string'
                                 or char_length(btrim(w #>> '{}')) not between (s -> 'decision' -> 'place_terms' -> 'word' ->> 0)::int
                                                                         and (s -> 'decision' -> 'place_terms' -> 'word' ->> 1)::int
                                 or (w #>> '{}') ~ '[[:cntrl:]]'))
                    then e := e || 'decision:place_terms'::text; end if;
                else e := e || ('unknown_decision:' || k);
                end if;
            end loop;
        end if;
    end if;
    -- Every key a schema added, wherever it is (a section, a list, a timing, a switch, a decision flag), asks for that
    -- schema at least: one rule over the spec's schemaN_keys lists, so a key added to its list is never served to older
    -- phones even if its schema's own check above forgets it (0112). Duplicates of the checks above are dropped.
    for kind in select jsonb_object_keys(s) loop
        if kind !~ '^schema[0-9]+_(keys|lists|switches)$' then continue; end if;
        n := substring(kind from '^schema([0-9]+)_')::int;
        if v_schema is not null and v_schema < n and exists (
            select 1 from jsonb_array_elements_text(s -> kind) want
            where p_body ? want
               or exists (select 1 from unnest(array['lists', 'timing', 'switches', 'decision', 'reading']) sect
                          where jsonb_typeof(p_body -> sect) = 'object' and (p_body -> sect) ? want))
           and not (('schema_needs_' || n) = any (e)) and not ('schema' = any (e)) then
            e := e || ('schema_needs_' || n);
        end if;
    end loop;
    return e;
end $$;

create or replace function public.ingest_screen_sample(p_sample jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_nodes jsonb := p_sample -> 'nodes';
    c_daily_cap constant integer := 20;
    v_ok boolean;
    v_id bigint;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('stored', false, 'reason', 'blocked'); end if;
    if jsonb_typeof(p_sample) <> 'object' or octet_length(p_sample::text) > 170000
       or coalesce(jsonb_typeof(p_sample -> 'capped'), 'boolean') <> 'boolean' then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    if jsonb_typeof(v_nodes) = 'array' and jsonb_array_length(v_nodes) > 0
       and not exists (select 1 from jsonb_array_elements(v_nodes) n
                       where jsonb_typeof(n) = 'object' and btrim(coalesce(n ->> 't', '')) <> '') then
        return jsonb_build_object('stored', false, 'reason', 'empty');
    end if;
    if (select count(*) from public.screen_samples where ingested_by = v_uid and day = (now() at time zone 'utc')::date) >= c_daily_cap then
        return jsonb_build_object('stored', false, 'reason', 'daily_cap');
    end if;
    select bool_and(
               jsonb_typeof(n) = 'object'
               and (n - array['c','v','b','k','e','t','d','p']) = '{}'::jsonb
               -- The parent's index (audit A1-22): a whole number, -1 for the root.
               and (n -> 'p' is null or (jsonb_typeof(n -> 'p') = 'number' and (n ->> 'p') ~ '^-?[0-9]{1,4}$' and (n ->> 'p')::int between -1 and 4000))
               and coalesce(n ->> 'c', '') ~ '^[A-Za-z0-9.]{0,40}$'
               and coalesce(n ->> 'v', '') ~ '^[a-z0-9_]{0,64}$'
               and (n -> 'b' is null or (jsonb_typeof(n -> 'b') = 'array' and jsonb_array_length(n -> 'b') = 4
                    and not exists (select 1 from jsonb_array_elements(n -> 'b') e
                                    where jsonb_typeof(e) <> 'number' or e::text !~ '^-?[0-9]{1,6}$')))
               and coalesce(jsonb_typeof(n -> 'k'), 'boolean') = 'boolean'
               and coalesce(jsonb_typeof(n -> 'e'), 'boolean') = 'boolean'
               and (n -> 'd' is null or (jsonb_typeof(n -> 'd') = 'number' and (n ->> 'd')::numeric between 0 and 200))
               and coalesce(jsonb_typeof(n -> 't'), 'string') = 'string'
               and private.screen_text_ok(n ->> 't'))
      into v_ok
      from jsonb_array_elements(case when jsonb_typeof(v_nodes) = 'array' then v_nodes else '[]'::jsonb end) n;
    if not coalesce(v_ok, false) then raise exception 'invalid_sample' using errcode = '22023'; end if;
    if p_sample ->> 'reason' in ('no_directions', 'trip_mode_stuck')
       and exists (select 1 from jsonb_array_elements(v_nodes) n where length(n ->> 't') > 40) then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    insert into public.screen_samples (ingested_by, provider, target_app_version, app_version, reason, signature, nodes, capped)
    values (v_uid, p_sample ->> 'provider', nullif(p_sample ->> 'target_app_version', ''), p_sample ->> 'app_version',
            p_sample ->> 'reason', p_sample ->> 'signature', v_nodes, coalesce((p_sample ->> 'capped')::boolean, false))
    on conflict do nothing
    returning id into v_id;
    return jsonb_build_object('stored', v_id is not null, 'reason', case when v_id is null then 'duplicate' end);
exception when check_violation or not_null_violation or invalid_text_representation then
    raise exception 'invalid_sample' using errcode = '22023';
end $$;


-- A7-05: a tap's waits are read up to six digits (a longer number overflowed int and stopped the tuning and its report for
-- the whole window), only from active unblocked accounts, and at most the minimum sample (50) from any one driver, so one
-- phone never sets the fleet's wait.
create or replace function private.timing_samples(p_days integer)
returns table (provider text, driver uuid, app_version text, pa integer, da integer, ph integer, dh integer, zh integer,
               rr integer, rd integer, reads integer, sd integer, latency integer)
language sql stable security definer set search_path = pg_catalog, public as $$
    select x.provider, x.ingested_by, x.app_version, x.pa, x.da, x.ph, x.dh, x.zh, x.rr, x.rd, x.reads, x.sd, x.latency
    from (
        select e.provider, e.ingested_by, e.app_version,
               substring(e.detail from '(?:^|,)pa=([0-9]{1,6})(?:,|$)')::int pa, substring(e.detail from '(?:^|,)da=([0-9]{1,6})(?:,|$)')::int da,
               substring(e.detail from '(?:^|,)ph=([0-9]{1,6})(?:,|$)')::int ph, substring(e.detail from '(?:^|,)dh=([0-9]{1,6})(?:,|$)')::int dh,
               substring(e.detail from '(?:^|,)zh=([0-9]{1,6})(?:,|$)')::int zh, substring(e.detail from '(?:^|,)rr=([0-9]{1,6})(?:,|$)')::int rr,
               substring(e.detail from '(?:^|,)rd=([0-9]{1,6})(?:,|$)')::int rd, substring(e.detail from '(?:^|,)n=([0-9]{1,6})(?:,|$)')::int reads,
               substring(e.detail from '(?:^|,)sd=([0-9]{1,6})(?:,|$)')::int sd, least(e.latency_ms, 2147483647)::int latency,
               row_number() over (partition by e.ingested_by, e.provider order by e.received_at desc) nth
        from public.offer_telemetry_events e
        join public.drivers d on d.id = e.ingested_by and d.status = 'active'
        where e.stage = 'CLICK_RESULT' and e.received_at > now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30))
          and e.detail ~ '(^|,)ph=[0-9]{1,6}(,|$)' and private.app_build_runs(e.app_version)
          and not exists (select 1 from private.block_collateral bc where bc.account_id = e.ingested_by)
    ) x
    where x.nth <= 50
$$;
revoke all on function private.timing_samples(integer) from public, anon, authenticated;

-- A7-05: a value the guard already rolled back on this baseline is not proposed again (it came back every few days), and
-- the schema rises only as far as the changed waits need (4 for the fare waits, 6 for the destination wait).
create or replace function private.timing_autotune() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    a public.engine_policies;
    f jsonb := private.timing_in_force();
    body jsonb; changes text[] := '{}'; v_new integer; r record; cur integer; tuned integer; v_decision boolean := false;
begin
    if coalesce((select value from public.app_config where key = 'timing_autotune'), 'true'::jsonb) = 'false'::jsonb then return 'off'; end if;
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout')) then return 'candidate_out'; end if;
    if exists (select 1 from public.engine_policies where note like 'autotune:%' and rollout_at > now() - interval '24 hours') then return 'recent'; end if;
    select * into a from public.engine_policies where status = 'active';
    if a.version is null then return 'no_active'; end if;
    body := a.body;
    for r in
        select k.key, k.provider, k.path, k.max,
               array_agg(case when k.field = 'pa' then s.pa else s.da end) filter (where (case when k.field = 'pa' then s.pa else s.da end) is not null) arr,
               count(distinct s.driver) filter (where (case when k.field = 'pa' then s.pa else s.da end) is not null) drivers
        from (values ('price_hold_ms', 'jeeny', array['timing', 'price_hold_ms'], 400, 'pa'),
                     ('bolt_price_hold_ms', 'bolt', array['timing', 'bolt_price_hold_ms'], 400, 'pa'),
                     ('destination_hold_ms', 'jeeny', array['decision', 'destination_hold_ms'], 600, 'da')) k(key, provider, path, max, field)
        join private.timing_samples(7) s on s.provider = k.provider
        group by k.key, k.provider, k.path, k.max
    loop
        if cardinality(r.arr) < 50 or r.drivers < 3 then continue; end if;
        cur := (f ->> r.key)::int;
        tuned := private.timing_tuned(r.arr, r.max);
        if tuned is null or abs(tuned - cur) < 20 or abs(tuned - cur) < cur * 0.15 then continue; end if;
        if exists (select 1 from public.engine_policies p
                   where p.status = 'rolled_back' and p.note like 'autotune:%'
                     and p.ended_at > coalesce(a.promoted_at, a.rollout_at, '-infinity'::timestamptz)
                     and (p.body #>> r.path) = tuned::text) then continue; end if;
        if body -> r.path[1] is null then body := jsonb_set(body, array[r.path[1]], '{}'::jsonb); end if;
        body := jsonb_set(body, r.path, to_jsonb(tuned));
        if r.path[1] = 'decision' then v_decision := true; end if;
        changes := changes || format('%s %s→%s ms', r.key, cur, tuned);
    end loop;
    if cardinality(changes) = 0 then return 'unchanged'; end if;
    -- The fare waits are schema-4 keys, the destination wait a schema-6 one: the schema rises only as far as they need.
    body := jsonb_set(body, '{schema}', to_jsonb(greatest(coalesce((body ->> 'schema')::int, 1), case when v_decision then 6 else 4 end)));
    if cardinality(private.engine_policy_errors(body)) > 0 then return 'invalid:' || array_to_string(private.engine_policy_errors(body), ','); end if;
    insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
    values (body, left('autotune: ' || array_to_string(changes, ', '), 300), 'rollout', 100, now(), a.min_app_code)
    returning version into v_new;
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_policy_rollout', v_new::text, jsonb_build_object('auto', true, 'autotune', to_jsonb(changes)));
    perform private.engine_policy_announce();
    perform private.engine_policy_tell('ضبط تلقائي لمدد الانتظار',
        format('طُرحت السياسة %s بمدد انتظار من قياس الميدان (%s). يعتمدها الحارس ويراقبها 48 ساعة ويعيد السابقة وحده إن ساء القبول أو القراءة.',
               v_new, array_to_string(changes, '، ')), 'info');
    return 'rolled_out:' || v_new;
end $$;
revoke all on function private.timing_autotune() from public, anon, authenticated;

-- A7-07: misses scaled to offers never exceed the misses counted (more offers than follow-up frames multiplied them).
create or replace function private.misses_per_offer(p_misses numeric, p_frames numeric, p_offers numeric) returns numeric
language sql immutable set search_path = pg_catalog as $$
    select case when coalesce(p_frames, 0) > 0 and coalesce(p_offers, 0) > 0 then least(coalesce(p_misses, 0), round(p_misses * p_offers / p_frames))
                else coalesce(p_misses, 0) end
$$;
revoke all on function private.misses_per_offer(numeric, numeric, numeric) from public, anon, authenticated;

-- A7-07: abs() of the smallest int overflowed; as bigint every other hash keeps its bucket, so no driver changes share.
create or replace function private.engine_policy_serves(c public.engine_policies, p_driver uuid) returns boolean
language sql immutable as $$
    select c.status in ('pilot', 'rollout') and (p_driver = any (c.pilot_drivers)
        or (c.status = 'rollout' and mod(abs(hashtext(p_driver::text || ':' || c.version)::bigint), 100) < c.rollout_pct))
$$;
revoke all on function private.engine_policy_serves(public.engine_policies, uuid) from public, anon, authenticated;

-- A7-06: an account matched to a blocked person stays «active» (0041) but moves no engine decision.
create or replace function private.engine_policy_build_rows(p_since timestamptz, p_until timestamptz) returns table (
    tag text, driver uuid, build text, offers numeric, misses numeric, accepted numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    with raw as (
        select coalesce(nullif(e.config_version, ''), 'ep0') as tag, e.ingested_by as driver, coalesce(e.app_version, '') as build,
               coalesce(sum(e.event_count) filter (where e.stage = 'OFFER_DETECTED'), 0) as offers,
               coalesce(sum(e.event_count) filter (where private.telemetry_is_read_miss(e.stage, e.reason_code)), 0) as misses,
               coalesce(sum(e.event_count) filter (where e.stage = 'DECISION_ACCEPTED'), 0) as accepted,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_CONFIRMED'), 0) as confirmed,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_TIMEOUT'), 0) as unconfirmed
        from public.offer_telemetry_events e
        join public.drivers d on d.id = e.ingested_by and d.status = 'active'
        where e.received_at > p_since and e.received_at <= p_until
          and e.stage in ('OFFER_DETECTED', 'OFFER_NOT_PARSED', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT')
          and greatest(d.trial_until, d.pro_until) > e.received_at
          and private.app_build_ran(e.app_version, e.received_at)
          and not exists (select 1 from private.block_collateral bc where bc.account_id = e.ingested_by)
        group by 1, 2, 3
    ), real as (
        select r.* from raw r
        left join public.engine_policies p on r.tag = 'ep' || p.version
        where r.tag = 'ep0'
           or (p.version is not null and (p.status not in ('pilot', 'rollout') or private.engine_policy_serves(p, r.driver)))
    ), weight as (
        select driver, least(1, 200 / nullif(greatest(sum(offers), sum(misses), sum(accepted), sum(confirmed), sum(unconfirmed)), 0)) w
        from real group by driver
    )
    select r.tag, r.driver, r.build, r.offers * coalesce(w.w, 0), r.misses * coalesce(w.w, 0), r.accepted * coalesce(w.w, 0),
           r.confirmed * coalesce(w.w, 0), r.unconfirmed * coalesce(w.w, 0)
    from real r join weight w using (driver)
$$;
revoke all on function private.engine_policy_build_rows(timestamptz, timestamptz) from public, anon, authenticated;

create or replace function private.autoheal_eligible(p_driver uuid) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.drivers d where d.id = p_driver and d.status = 'active'
                   and d.created_at < now() - interval '2 days'
                   and greatest(coalesce(d.trial_until, '-infinity'), coalesce(d.pro_until, '-infinity')) > now())
       and not exists (select 1 from private.block_collateral bc where bc.account_id = p_driver)
$$;
revoke all on function private.autoheal_eligible(uuid) from public, anon, authenticated;

-- A7-06: parallel batches of one account each read the same hour as empty and passed the hourly bound together; the
-- account's rows now count one after another.
create or replace function private.telemetry_hourly_cap() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_at timestamptz := coalesce(new.received_at, now()); v_cap integer; v_used bigint;
begin
    if new.ingested_by is null then return new; end if;
    v_cap := case when new.stage in ('CLICK_RESULT', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT', 'ACCEPT_DISPATCHED') then 300
                  when new.stage = 'REJECTED' or (new.stage = 'OFFER_DETECTED' and new.reason_code = 'new_offer') then 3000 end;
    if v_cap is null then return new; end if;
    perform pg_advisory_xact_lock(hashtext('telemetry_cap:' || new.ingested_by::text));
    select coalesce(sum(e.event_count), 0) into v_used from public.offer_telemetry_events e
    where e.ingested_by = new.ingested_by and e.stage = new.stage
      and e.received_at > v_at - interval '1 hour' and e.received_at <= v_at
      and (new.stage <> 'OFFER_DETECTED' or e.reason_code = 'new_offer');
    if v_used >= v_cap then return null; end if;
    new.event_count := least(new.event_count, v_cap - v_used);
    return new;
end $$;
revoke all on function private.telemetry_hourly_cap() from public, anon, authenticated;

-- A7-06: the self-test turns its tap into ACCEPT_DISPATCHED before the bounds and the hourly cap see it (by name order),
-- so it is bounded as what it is stored as, never against the real taps.
drop trigger if exists offer_telemetry_selftest_is_no_tap on public.offer_telemetry_events;
drop trigger if exists offer_telemetry_a_selftest_is_no_tap on public.offer_telemetry_events;
create trigger offer_telemetry_a_selftest_is_no_tap before insert on public.offer_telemetry_events
    for each row when (new.stage = 'CLICK_RESULT' and new.reason_code like 'selftest\_%')
    execute function private.selftest_is_no_tap();

-- A7-08: every page of the codes export is audited (a caller starting after the smallest code skipped the one audit row).
create or replace function public.admin_export_codes(p_after text, p_limit integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_limit integer := least(greatest(coalesce(p_limit, 1000), 1), 1000);
    v_rows jsonb; v_last text; v_count integer; v_total bigint;
begin
    perform public.require_admin();
    if p_after is not null and p_after !~ '^[0-9A-HJKMNP-TV-Z]{4}(-[0-9A-HJKMNP-TV-Z]{4}){3}$' then
        raise exception 'bad_code' using errcode = '22023';
    end if;
    select coalesce(jsonb_agg(jsonb_build_object('code', c.code, 'days', c.days, 'batch', c.batch) order by c.code), '[]'::jsonb),
           max(c.code), count(*)
    into v_rows, v_last, v_count
    from (select a.code, a.days, a.batch from public.activation_codes a
          where a.redeemed_by is null and a.redeemed_at is null and not a.revoked and (p_after is null or a.code > p_after)
          order by a.code limit v_limit) c;
    if p_after is null then
        select count(*) into v_total from public.activation_codes a
        where a.redeemed_by is null and a.redeemed_at is null and not a.revoked;
        insert into public.audit_log (actor, action, target, detail)
        values (auth.uid(), 'export_codes', 'activation_codes', jsonb_build_object('count', v_total));
    else
        insert into public.audit_log (actor, action, target, detail)
        values (auth.uid(), 'export_codes_page', 'activation_codes', jsonb_build_object('after', p_after, 'count', v_count));
    end if;
    return jsonb_build_object('total', v_total, 'codes', v_rows, 'next', case when v_count = v_limit then v_last end);
end $$;
revoke all on function public.admin_export_codes(text, integer) from public, anon;
grant execute on function public.admin_export_codes(text, integer) to authenticated;

-- A7-08: a driver learns only whether their own receipt is in use, never another account's (a server call has no uid).
create or replace function public.receipt_in_use(p_name text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.payment_requests r where r.receipt_path = p_name and r.status in ('pending', 'approved')
                   and (auth.uid() is null or r.driver_id = auth.uid() or public.is_admin()))
$$;
revoke all on function public.receipt_in_use(text) from public, anon;
grant execute on function public.receipt_in_use(text) to authenticated;

-- A7-08: drivers.note holds the administration's block reason (0041); a driver reads every other column of their own row,
-- never that one. A column added later stays closed until granted.
do $$
declare v_cols text;
begin
    select string_agg(quote_ident(c.column_name), ', ' order by c.ordinal_position) into v_cols
    from information_schema.columns c
    where c.table_schema = 'public' and c.table_name = 'drivers' and c.column_name <> 'note';
    execute 'revoke select on public.drivers from authenticated';
    execute format('grant select (%s) on public.drivers to authenticated', v_cols);
end $$;

-- A7-08: a change of the receiving account is traceable without the audit holding the number: its last four and digest.
create or replace function private.payment_account_audit() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.iban is distinct from old.iban or new.cliq is distinct from old.cliq then
        insert into public.audit_log (actor, action, target, detail)
        values (auth.uid(), 'payment_account_changed', new.country, jsonb_build_object(
            'iban_changed', new.iban is distinct from old.iban, 'iban_last4', right(new.iban, 4),
            'iban_sha256', case when new.iban is not null then encode(sha256(convert_to(new.iban, 'UTF8')), 'hex') end,
            'cliq_changed', new.cliq is distinct from old.cliq));
    end if;
    return new;
end $$;
revoke all on function private.payment_account_audit() from public, anon, authenticated;
drop trigger if exists payment_settings_account_audit on public.payment_settings;
create trigger payment_settings_account_audit after update on public.payment_settings
    for each row execute function private.payment_account_audit();


-- A7-12: the cleanup keeps every job's latest run, so a daily or hourly job stopped for over 14 days still has a last
-- run to be judged by (its deleted history read as «never ran», which only minute jobs were alerted for).
create or replace function private.cron_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_told integer := 0;
begin
    if not exists (select 1 from pg_extension where extname = 'pg_cron') then return 'no_cron'; end if;
    delete from cron.job_run_details d
    where d.end_time < now() - interval '14 days'
      and d.runid <> (select l.runid from cron.job_run_details l where l.jobid = d.jobid order by l.start_time desc nulls last limit 1);
    for r in
        select s.* from private.cron_stopped_jobs() s
        where not exists (select 1 from public.driver_notifications n
                          where n.title = 'مهمة مجدولة متوقفة: ' || s.jobname and n.created_at > now() - interval '1 day')
    loop
        perform private.engine_policy_tell('مهمة مجدولة متوقفة: ' || r.jobname,
            format('آخر تشغيل: %s · %s. %s',
                   coalesce(r.end_time::timestamp(0)::text, case when r.start_time is null then 'لم تعمل'
                                                                 else 'بدأ ' || r.start_time::timestamp(0)::text || ' ولم ينتهِ' end),
                   coalesce(r.status, '—'), r.msg), 'warning');
        v_told := v_told + 1;
    end loop;
    return 'told:' || v_told;
end $$;
revoke all on function private.cron_watch() from public, anon, authenticated;

-- A7-10: a 200 answer that is no JSON (a portal page, a cut body) is a failed fetch, not an error of the driver's call.
create or replace function private.geocode_fetch(p_text text, p_bounds text, p_key text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_status integer; v_body text; v_json jsonb; v_points jsonb;
begin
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

-- A7-10: the two private tables without row security (one holds the Google key) get it like every other (0041).
alter table private.geocode_settings enable row level security;
alter table private.geocode_usage enable row level security;

-- A7-11: a transfer of an account blocked after it was sent is not approved (it extended the blocked account and paid
-- its referrer); the administration rejects it or lifts the block first.
create or replace function public.admin_review_payment(p_id bigint, p_approve boolean, p_note text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r public.payment_requests; v_until timestamptz; v_note text := nullif(btrim(coalesce(p_note, '')), '');
begin
    perform public.require_admin();
    if p_approve is null or (v_note is not null and char_length(v_note) > 200) then
        raise exception 'bad_review' using errcode = '22023';
    end if;
    select * into r from public.payment_requests where id = p_id for update;
    if not found then raise exception 'no_request' using errcode = '22023'; end if;
    if r.status <> 'pending' then return jsonb_build_object('ok', false, 'error', 'already_' || r.status); end if;
    if p_approve and (private.account_blocked(r.driver_id)
                      or exists (select 1 from public.drivers d where d.id = r.driver_id and d.status = 'rejected')) then
        return jsonb_build_object('ok', false, 'error', 'driver_blocked');
    end if;
    update public.payment_requests set status = case when p_approve then 'approved' else 'rejected' end,
        admin_note = v_note, reviewed_at = now(), reviewed_by = auth.uid() where id = p_id;
    if p_approve then
        update public.drivers
        set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(months => r.months),
            status = case when status in ('rejected', 'banned') then status else 'active' end
        where id = r.driver_id
        returning pro_until into v_until;
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تمت الموافقة على طلبك ✅',
            'تم تفعيل اشتراكك لمدة ' || r.months || ' شهر حتى ' || to_char(v_until at time zone 'Asia/Riyadh', 'YYYY-MM-DD')
                || '. Your subscription is active.',
            'success', 'open_account', auth.uid());
    else
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تم رفض طلبك',
            coalesce(v_note, 'تم رفض طلبك من قبل الإدارة. يمكنك التواصل مع الدعم للمساعدة.') || ' Your request was not accepted.',
            'warning', 'open_account', auth.uid());
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), case when p_approve then 'payment_approved' else 'payment_rejected' end, r.driver_id::text,
        jsonb_build_object('request', r.id, 'months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency));
    return jsonb_build_object('ok', true, 'pro_until', v_until);
end $$;
revoke all on function public.admin_review_payment(bigint, boolean, text) from public, anon;
grant execute on function public.admin_review_payment(bigint, boolean, text) to authenticated;


-- A7-15: the renewal applies only to accounts still expired at the update (one who paid meanwhile is not renewed
-- on top) and reports how many it renewed.
create or replace function public.admin_renew_expired(p_days integer, p_apply boolean default false) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_ids uuid[]; v_done integer := 0;
begin
    perform public.require_admin();
    if p_days is null or p_days not between 1 and 365 then return jsonb_build_object('ok', false, 'error', 'bad_days'); end if;
    select coalesce(array_agg(d.id), '{}') into v_ids from public.drivers d
    where d.status in ('active', 'pending')
      and private.plan_state(d.trial_until, d.pro_until) = 'expired'
      and not exists (select 1 from public.admins a where a.user_id = d.id)
      and not private.account_blocked(d.id);
    if not coalesce(p_apply, false) then
        return jsonb_build_object('ok', true, 'count', cardinality(v_ids), 'applied', false);
    end if;
    perform set_config('sabbaq.pro_source', 'renew', true);
    perform set_config('sabbaq.bulk_notify', 'on', true);
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(days => p_days),
        status = case when status = 'pending' then 'active'::public.driver_status else status end
    where id = any(v_ids) and private.plan_state(trial_until, pro_until) = 'expired';
    get diagnostics v_done = row_count;
    perform set_config('sabbaq.bulk_notify', 'off', true);
    perform set_config('sabbaq.pro_source', '', true);
    if v_done > 0 then perform private.push_kick(); end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'renew_expired', null, jsonb_build_object('days', p_days, 'count', v_done));
    return jsonb_build_object('ok', true, 'count', v_done, 'applied', true);
end $$;
revoke all on function public.admin_renew_expired(integer, boolean) from public, anon;
grant execute on function public.admin_renew_expired(integer, boolean) to authenticated;

-- A7-16: a support file id is a real uuid (36 dashes passed the old pattern and failed the cast with a raw error).
create or replace function public.admin_clear_file(p_kind text, p_id text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_path text; v_driver uuid;
begin
    perform public.require_admin();
    if p_kind = 'receipt' then
        if p_id !~ '^[0-9]{1,18}$' then raise exception 'invalid_id' using errcode = '22023'; end if;
        select receipt_path, driver_id into v_path, v_driver from public.payment_requests where id = p_id::bigint for update;
        if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
        update public.payment_requests set receipt_path = null where id = p_id::bigint;
    elsif p_kind in ('support_image', 'support_audio') then
        if p_id !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then raise exception 'invalid_id' using errcode = '22023'; end if;
        select case when p_kind = 'support_image' then image_path else audio_path end, driver_id
          into v_path, v_driver from public.support_messages where id = p_id::uuid for update;
        if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
        -- A message that was only this file keeps a line saying so (a message is never empty).
        update public.support_messages set
            image_path = case when p_kind = 'support_image' then null else image_path end,
            audio_path = case when p_kind = 'support_audio' then null else audio_path end,
            audio_ms   = case when p_kind = 'support_audio' then null else audio_ms end,
            body = case when btrim(body) = ''
                         and (case when p_kind = 'support_image' then audio_path else image_path end) is null
                        then '🗑 حذفت الإدارة هذا الملف.' else body end
        where id = p_id::uuid;
    else
        raise exception 'invalid_kind' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'admin_clear_file', v_driver::text, jsonb_build_object('kind', p_kind, 'id', p_id, 'path', v_path));
    return jsonb_build_object('ok', true, 'path', v_path);
end $$;
revoke all on function public.admin_clear_file(text, text) from public, anon;
grant execute on function public.admin_clear_file(text, text) to authenticated;

-- A7-14: the receipt check of every storage delete and the orphan sweep find the request by its path.
create index if not exists payment_requests_receipt_path_idx on public.payment_requests (receipt_path) where receipt_path is not null;
