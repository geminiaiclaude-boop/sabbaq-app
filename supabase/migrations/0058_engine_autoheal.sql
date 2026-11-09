-- 0058: the engine heals itself (owner, 2026-11-09: «without touching accept speed or the administration»). When a
-- ride-app version breaks accepting or reading (Jeeny 24.1.0, 2026-11-08: 29 taps, none confirmed), a screen profile
-- is written from that screen's field samples. The owner has no model API key (2026-11-09), so by default the writer
-- is Claude Code: the request shows in the administration («Copy for Claude Code»), the owner sends it, and Claude
-- Code follows .claude/skills/engine-repair; with writer = 'edge' and ANTHROPIC_API_KEY set, the engine-autoheal
-- function writes it instead. Either way the profile is checked by the phones' rules and goes to every phone in
-- shadow (read and compare, never tap), becomes live when it agrees with the built-in reader 90% of the time or more,
-- and becomes the approved policy when its taps confirm. The guard (0031) still rolls back anything that does worse.

create table if not exists private.autoheal_secret (
    id      integer primary key default 1 check (id = 1),
    secret  text not null default replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', '')
);
insert into private.autoheal_secret (id) values (1) on conflict (id) do nothing;
alter table private.autoheal_secret enable row level security;
revoke all on private.autoheal_secret from public, anon, authenticated;

-- The owner's switch and the thresholds, in one row.
create table if not exists private.autoheal_settings (
    id                 integer primary key default 1 check (id = 1),
    enabled            boolean not null default true,
    min_taps           integer not null default 5,
    max_confirm_pct    integer not null default 40,
    min_misses         integer not null default 10,
    shadow_agree_pct   integer not null default 90,
    shadow_min_reads   integer not null default 20,
    live_confirm_pct   integer not null default 70,
    live_min_taps      integer not null default 10,
    -- Telemetry and samples are what phones say about themselves: every step needs this many independent drivers
    -- with an active trial or subscription, and one driver counts for at most per_driver_cap events.
    min_drivers        integer not null default 2,
    per_driver_cap     integer not null default 15,
    -- Who writes the profile: Claude Code on the owner's request, or the engine-autoheal function with a model key.
    writer             text not null default 'claude_code' check (writer in ('claude_code', 'edge'))
);
insert into private.autoheal_settings (id) values (1) on conflict (id) do nothing;
alter table private.autoheal_settings enable row level security;
revoke all on private.autoheal_settings from public, anon, authenticated;

create table if not exists private.autoheal_log (
    id          bigserial primary key,
    at          timestamptz not null default now(),
    provider    text not null,
    version     text not null,
    stage       text not null check (stage in ('requested', 'waiting', 'no_key', 'no_samples', 'model_failed', 'invalid', 'shadow', 'live', 'approved', 'dropped')),
    policy      integer,
    detail      text check (detail is null or char_length(detail) <= 500)
);
alter table private.autoheal_log enable row level security;
revoke all on private.autoheal_log from public, anon, authenticated;
create index if not exists autoheal_log_key on private.autoheal_log (provider, version, at);

-- engine-autoheal's question, with its service key only: is this the database's header?
create or replace function public.autoheal_authorized(p_secret text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_secret, '') <> '' and exists (select 1 from private.autoheal_secret where id = 1 and secret = p_secret)
$$;
revoke all on function public.autoheal_authorized(text) from public, anon, authenticated;

create or replace function private.autoheal_kick(p_provider text, p_version text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_secret text;
begin
    if exists (select 1 from pg_extension where extname = 'pg_net') then
        select secret into v_secret from private.autoheal_secret where id = 1;
        execute $q$select net.http_post(
            url := 'https://rxioktlmecdpuyokyatl.supabase.co/functions/v1/engine-autoheal',
            headers := jsonb_build_object('Content-Type', 'application/json', 'x-sabbaq-autoheal', $1),
            body := jsonb_build_object('provider', $2, 'version', $3), timeout_milliseconds := 5000)$q$
            using v_secret, p_provider, p_version;
    end if;
exception when others then null;
end $$;
revoke all on function private.autoheal_kick(text, text) from public, anon, authenticated;

-- Tells every administrator what the engine did by itself, in their notifications.
create or replace function private.autoheal_notify(p_title text, p_body text, p_kind text default 'info') returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, left(p_title, 120), left(p_body, 1000), p_kind, null
    from public.admins a where exists (select 1 from public.drivers d where d.id = a.user_id)
$$;
revoke all on function private.autoheal_notify(text, text, text) from public, anon, authenticated;

-- Every selector and field of one profile, by the phones' own rules (ScreenProfile.parse): the policy check (0057)
-- looks at the envelope only, and a profile a phone refuses makes every phone refuse the whole policy.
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
         or (p -> 'accept' ? 'climb' and ((p -> 'accept' ->> 'climb') !~ '^[0-6]$'))
         or (p -> 'accept' ? 'max_share' and (jsonb_typeof(p -> 'accept' -> 'max_share') <> 'number' or (p -> 'accept' ->> 'max_share')::numeric not between 0.05 and 1))
         or (p -> 'accept' ? 'point' and coalesce(p -> 'accept' ->> 'point', '') not in ('target', 'label'))) then e := e || 'accept'::text; end if;
    foreach f in array array['price', 'minutes', 'rating', 'destination', 'pickup', 'addresses'] loop
        if p ? f and (jsonb_typeof(p -> f) <> 'object'
             or exists (select 1 from jsonb_object_keys(p -> f) y where y not in ('find', 'take', 'range', 'pick'))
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
              or not s ? 'find' or jsonb_array_length(s -> 'find') = 0
              or (s ? 'within_ms' and ((s ->> 'within_ms') !~ '^[0-9]+$' or (s ->> 'within_ms')::numeric not between 100 and 5000)))) then
        e := e || 'after_accept'::text;
    end if;
    if jsonb_typeof(p -> 'when') is distinct from 'array' or jsonb_array_length(p -> 'when') = 0 then e := e || 'when'::text; end if;
    if coalesce(p ->> 'kind', 'offer') = 'offer' and jsonb_typeof(p -> 'accept') is distinct from 'object' then e := e || 'accept_required'::text; end if;
    return e;
end $$;
revoke all on function private.profile_errors(jsonb) from public, anon, authenticated;

-- Drivers whose telemetry may move the engine: an active account at least two days old with a running trial or
-- subscription (one free trial per phone, 0039/0040, so new accounts cost a phone each).
create or replace function private.autoheal_eligible(p_driver uuid) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.drivers d where d.id = p_driver and d.status = 'active'
                   and d.created_at < now() - interval '2 days'
                   and greatest(coalesce(d.trial_until, '-infinity'), coalesce(d.pro_until, '-infinity')) > now())
$$;

-- What counts as one independent source: the account's bound device, else the account.
create or replace function private.autoheal_source(p_driver uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce((select d.device_id from public.drivers d where d.id = p_driver), p_driver::text)
$$;
revoke all on function private.autoheal_source(uuid) from public, anon, authenticated;
revoke all on function private.autoheal_eligible(uuid) from public, anon, authenticated;

-- One count per independent source (device), capped after every filter, from eligible drivers only: (total, sources).
create or replace function private.autoheal_count(p_since timestamptz, p_tag text, p_stage text, p_reason_like text,
                                                  p_provider text default null, p_version text default null, p_reason_not_like text default null)
returns table (total bigint, drivers bigint)
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(sum(least(n, (select per_driver_cap from private.autoheal_settings where id = 1))), 0)::bigint, count(*)::bigint
    from (select private.autoheal_source(ingested_by) src, sum(event_count) n from public.offer_telemetry_events
          where received_at >= p_since and stage = p_stage and reason_code like p_reason_like
            and (p_reason_not_like is null or reason_code not like p_reason_not_like)
            and (p_tag is null or config_version = p_tag)
            and (p_provider is null or provider = p_provider) and (p_version is null or target_app_version = p_version)
            and private.autoheal_eligible(ingested_by)
          group by 1) per
$$;
revoke all on function private.autoheal_count(timestamptz, text, text, text, text, text, text) from public, anon, authenticated;

-- The samples the model reads: from eligible drivers only, at most 3 each, and only when two drivers or more sent
-- them, so one modified phone cannot write the screen the model learns from.
create or replace function public.autoheal_samples(p_secret text, p_provider text, p_version text) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_min integer := (select min_drivers from private.autoheal_settings where id = 1);
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    return (with ranked as (
                select s.reason, s.nodes, s.received_at, private.autoheal_source(s.ingested_by) src,
                       row_number() over (partition by private.autoheal_source(s.ingested_by) order by s.received_at desc) rn
                from public.screen_samples s
                where s.provider = p_provider and s.target_app_version = p_version and private.autoheal_eligible(s.ingested_by)),
            final as (select * from ranked where rn <= 3 order by rn, received_at desc limit 10)
            select case when (select count(distinct src) from final) >= v_min
                        then coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'nodes', nodes) order by received_at desc) from final), '[]'::jsonb)
                        else '[]'::jsonb end);
end $$;
revoke all on function public.autoheal_samples(text, text, text) from public, anon, authenticated;

-- The profile id the engine gives a ride-app version («ah_jeeny_24_1_0»).
create or replace function private.autoheal_id(p_provider text, p_version text) returns text
language sql immutable as $$
    select left('ah_' || p_provider || '_' || regexp_replace(lower(p_version), '[^a-z0-9]+', '_', 'g'), 32)
$$;

-- The function's answer: one profile for [p_provider] [p_version], checked by the phones' rules and published in
-- shadow on top of the approved policy. Refused when it fails a check or another candidate is out.
create or replace function public.autoheal_submit(p_secret text, p_provider text, p_version text, p_profile jsonb, p_model text default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_id text := private.autoheal_id(p_provider, p_version);
    a public.engine_policies;
    v_base jsonb; v_profiles jsonb; v_body jsonb; v_errors text[]; v_version integer;
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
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
    insert into private.autoheal_log (provider, version, stage, policy, detail) values (p_provider, p_version, 'shadow', v_version, p_model);
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_autoheal', v_version::text, jsonb_build_object('provider', p_provider, 'version', p_version, 'stage', 'shadow'));
    perform private.engine_policy_announce();
    perform private.autoheal_notify('المحرك يعالج نسخة تطبيق رحلات جديدة',
        format('ظهرت مشكلة قبول في %s %s، فكتب المحرك ملف شاشة لها (%s) ويجرّبه الآن في الظل على الجوالات دون أن ينقر به. لا يلزمك شيء.', p_provider, p_version, v_id));
    return jsonb_build_object('ok', true, 'policy', v_version, 'profile', v_id);
end $$;
revoke all on function public.autoheal_submit(text, text, text, jsonb, text) from public, anon, authenticated;

-- What the function could not do (no key, no samples, the model failed), for the log.
create or replace function public.autoheal_note(p_secret text, p_provider text, p_version text, p_stage text, p_detail text default null)
returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    if p_stage not in ('no_key', 'no_samples', 'model_failed', 'invalid') then return; end if;
    insert into private.autoheal_log (provider, version, stage, detail) values (left(p_provider, 20), left(p_version, 30), p_stage, left(p_detail, 500));
end $$;
revoke all on function public.autoheal_note(text, text, text, text, text) from public, anon, authenticated;

do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.autoheal_authorized(text) to service_role';
        execute 'grant execute on function public.autoheal_submit(text, text, text, jsonb, text) to service_role';
        execute 'grant execute on function public.autoheal_note(text, text, text, text, text) to service_role';
        execute 'grant execute on function public.autoheal_samples(text, text, text) to service_role';
    end if;
end $$;

-- Every 30 minutes: move the engine's own candidate forward (shadow → live → approved) or drop it, then look for a
-- ride-app version that broke. One step per run, one candidate at a time, never while the administration has one.
create or replace function private.autoheal_job() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    c public.engine_policies;
    v_provider text; v_version text; v_id text; v_agree bigint; v_differ bigint; v_taps bigint; v_conf bigint;
    v_agree_drivers bigint; v_conf_drivers bigint;
    v_body jsonb; v_new integer; r record;
begin
    select * into s from private.autoheal_settings where id = 1;
    if not coalesce(s.enabled, false) then return 'off'; end if;

    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if found then
        if c.note not like 'autoheal%' then return 'admin_candidate'; end if;
        v_provider := split_part(split_part(c.note, ' ', 1), ':', 2);
        v_version := split_part(split_part(c.note, ' ', 1), ':', 3);
        v_id := private.autoheal_id(v_provider, v_version);
        if c.note like 'autoheal:%' then
            -- Shadow: how often the profile read what the built-in reader read, on the phones that run it.
            select total, drivers into v_agree, v_agree_drivers from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'ACCEPT_LEARNED', 'pf:agree:' || v_id);
            select total into v_differ from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'ACCEPT_LEARNED', 'pf:differ:' || v_id);
            if v_agree_drivers >= s.min_drivers and v_agree + v_differ >= s.shadow_min_reads
               and v_agree * 100 >= s.shadow_agree_pct * (v_agree + v_differ) then
                v_body := jsonb_set(c.body, '{profiles}', (select jsonb_agg(case when x ->> 'id' = v_id then x || '{"mode":"live"}'::jsonb else x end)
                                                          from jsonb_array_elements(c.body -> 'profiles') x));
                update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'autoheal:to_live' where version = c.version;
                insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
                values (v_body, left('autoheal-live:' || v_provider || ':' || v_version, 300), 'rollout', 100, now(), c.min_app_code)
                returning version into v_new;
                insert into private.autoheal_log (provider, version, stage, policy, detail)
                values (v_provider, v_version, 'live', v_new, format('agree %s of %s', v_agree, v_agree + v_differ));
                perform private.engine_policy_announce();
                perform private.autoheal_notify('المحرك فعّل ملف الشاشة الجديد',
                    format('طابق ملف %s القارئ المدمج في %s من %s قراءة، فصار يقبل به على الجوالات. الحارس يتراجع وحده إن ساء الأداء.', v_id, v_agree, v_agree + v_differ));
                return 'to_live';
            end if;
            if c.rollout_at < now() - interval '24 hours' then
                perform private.engine_policy_end(c.version, 'autoheal:shadow_disagrees', null);
                insert into private.autoheal_log (provider, version, stage, policy, detail)
                values (v_provider, v_version, 'dropped', c.version, format('agree %s of %s in 24h', v_agree, v_agree + v_differ));
                perform private.autoheal_notify('المحرك ألغى ملف شاشة لم يثبت',
                    format('ملف %s لم يطابق القارئ المدمج بما يكفي خلال 24 ساعة، فأُلغي. أرسل للمطوّر إن استمرت المشكلة.', v_id), 'warning');
                return 'dropped';
            end if;
            return 'shadow_waiting';
        end if;
        -- Live: approved once its taps on that version confirm.
        select total into v_taps from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'CLICK_RESULT', '%', v_provider, v_version, 'not\_dispatched%');
        select total, drivers into v_conf, v_conf_drivers from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'CONFIRMATION_CONFIRMED', '%', v_provider, v_version);
        if v_conf_drivers >= s.min_drivers and v_taps >= s.live_min_taps and v_conf * 100 >= s.live_confirm_pct * v_taps then
            update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || c.version where status = 'active';
            update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100 where version = c.version;
            insert into private.autoheal_log (provider, version, stage, policy, detail) values (v_provider, v_version, 'approved', c.version, format('confirmed %s of %s', v_conf, v_taps));
            insert into public.audit_log (actor, action, target, detail) values (null, 'engine_policy_promote', c.version::text, '{"by":"autoheal"}'::jsonb);
            perform private.engine_policy_announce();
            perform private.autoheal_notify('المحرك اعتمد إصلاح نسخة تطبيق الرحلات',
                format('تأكد %s من %s نقرة على %s %s بالملف الجديد، فاعتُمد لكل الجوالات.', v_conf, v_taps, v_provider, v_version));
            return 'approved';
        end if;
        if c.rollout_at < now() - interval '48 hours' then
            perform private.engine_policy_end(c.version, 'autoheal:live_unproven', null);
            insert into private.autoheal_log (provider, version, stage, policy, detail) values (v_provider, v_version, 'dropped', c.version, format('confirmed %s of %s in 48h', v_conf, v_taps));
            return 'dropped';
        end if;
        return 'live_waiting';
    end if;

    -- No candidate: the worst ride-app version of the last 6 hours, unless the engine already tried it today.
    for r in
        select provider, version, sum(least(taps, s.per_driver_cap)) taps, sum(least(confirmed, s.per_driver_cap)) confirmed,
               sum(least(misses, s.per_driver_cap)) misses, sum(least(offers, s.per_driver_cap)) offers, count(*) drivers
        from (select provider, target_app_version version, private.autoheal_source(ingested_by) src,
                     coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                     coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                     coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                         and reason_code not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen')), 0) misses,
                     coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers
              from public.offer_telemetry_events
              where received_at > now() - interval '6 hours' and provider in ('jeeny', 'bolt', 'petra')
                and target_app_version ~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' and private.autoheal_eligible(ingested_by)
              group by 1, 2, 3) per_source
        group by 1, 2
        order by 3 desc, 5 desc
    loop
        if r.drivers < s.min_drivers then continue; end if;
        if not ((r.taps >= s.min_taps and r.confirmed * 100 < s.max_confirm_pct * r.taps)
                or (r.misses >= s.min_misses and r.offers * 4 < r.misses)) then continue; end if;
        -- A conclusive step blocks the version for a day; an attempt that found nothing (no samples yet, no key, the
        -- model failed) is retried after three hours.
        if exists (select 1 from private.autoheal_log l where l.provider = r.provider and l.version = r.version
                   and ((l.stage in ('waiting', 'shadow', 'live', 'approved', 'dropped', 'invalid') and l.at > now() - interval '24 hours')
                        or l.at > now() - interval '3 hours')) then continue; end if;
        if s.writer = 'edge' then
            insert into private.autoheal_log (provider, version, stage, detail)
            values (r.provider, r.version, 'requested', format('taps %s confirmed %s misses %s offers %s', r.taps, r.confirmed, r.misses, r.offers));
            perform private.autoheal_kick(r.provider, r.version);
            return 'requested:' || r.provider || ':' || r.version;
        end if;
        -- Claude Code writes it: the request waits in the administration until the owner sends it.
        insert into private.autoheal_log (provider, version, stage, detail)
        values (r.provider, r.version, 'waiting', format('taps %s confirmed %s misses %s offers %s', r.taps, r.confirmed, r.misses, r.offers));
        perform private.autoheal_notify('نسخة تطبيق رحلات تحتاج إصلاحًا',
            format('%s %s: %s نقرة تأكد منها %s، و%s قراءة فاشلة. افتح «الإحصائيات» ← «إصلاح المحرك الذاتي» وانسخ الطلب إلى Claude Code.',
                   r.provider, r.version, r.taps, r.confirmed, r.misses), 'warning');
        return 'waiting:' || r.provider || ':' || r.version;
    end loop;
    return 'healthy';
end $$;
revoke all on function private.autoheal_job() from public, anon, authenticated;

do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'engine_autoheal';
        perform cron.schedule('engine_autoheal', '*/30 * * * *', 'select private.autoheal_job()');
    end if;
end $$;

-- The administration sees what the engine did by itself (read only; the switch stays the owner's).
create or replace function public.admin_autoheal_log(p_limit integer default 30) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'enabled', (select enabled from private.autoheal_settings where id = 1),
        'log', coalesce((select jsonb_agg(l order by l.at desc) from (
            select at, provider, version, stage, policy, detail from private.autoheal_log order by at desc
            limit least(greatest(coalesce(p_limit, 30), 1), 100)) l), '[]'::jsonb));
end $$;
revoke all on function public.admin_autoheal_log(integer) from public, anon;
grant execute on function public.admin_autoheal_log(integer) to authenticated;
