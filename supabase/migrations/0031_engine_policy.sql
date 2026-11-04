-- 0031: the engine policy (owner, 2026-11-03): the administration upgrades and fixes the accept
-- engine without an app update. A policy is data only (words and view ids each reader matches,
-- timings within bounds, switches that turn one engine path off); the phone never runs code it
-- did not ship with. A new policy goes to chosen drivers first (pilot), then to a share of all
-- drivers, then becomes the active one; a guard compares its telemetry with the rest of the fleet
-- every ten minutes and rolls it back by itself when it reads or confirms clearly worse.

create table if not exists public.engine_policies (
    version         serial primary key,
    body            jsonb not null,
    note            text check (note is null or char_length(note) <= 300),
    status          text not null default 'draft' check (status in ('draft', 'pilot', 'rollout', 'active', 'retired', 'rolled_back')),
    rollout_pct     smallint not null default 0 check (rollout_pct between 0 and 100),
    pilot_drivers   uuid[] not null default '{}',
    min_app_code    integer check (min_app_code is null or min_app_code > 0),
    created_by      uuid references auth.users (id) on delete set null,
    created_at      timestamptz not null default now(),
    rollout_at      timestamptz,
    promoted_at     timestamptz,
    ended_at        timestamptz,
    end_reason      text check (end_reason is null or char_length(end_reason) <= 300)
);
-- One active policy and one candidate (pilot or rollout) at a time.
create unique index if not exists engine_policies_one_active on public.engine_policies ((true)) where status = 'active';
create unique index if not exists engine_policies_one_candidate on public.engine_policies ((true)) where status in ('pilot', 'rollout');
alter table public.engine_policies enable row level security;
revoke all on public.engine_policies from public, anon, authenticated;

-- What a policy may change; the phone's EnginePolicy.LISTS / TIMING_BOUNDS / SWITCHES are the same
-- (EnginePolicyServerContractTest). The phone also refuses a list left empty after its removals.
create or replace function private.engine_policy_spec() returns jsonb
language sql immutable as $$
    select '{
      "lists": {
        "jeeny.accept": "word", "jeeny.strong_accept": "word", "jeeny.reject": "word", "jeeny.rule": "word",
        "jeeny.online": "word", "jeeny.active_ride": "word", "jeeny.time_words": "word", "jeeny.time_hints": "word",
        "jeeny.currency": "word", "jeeny.noise": "word", "jeeny.unit": "word", "jeeny.card": "word", "jeeny.cash": "word",
        "jeeny.network": "word",
        "bolt.noise": "word", "bolt.card": "word", "bolt.cash": "word", "bolt.active_words": "word",
        "bolt.accept_words": "word", "bolt.active_ids": "id", "bolt.ignored_ids": "id", "bolt.accept_ids": "id", "bolt.price_ids": "id",
        "petra.noise": "word", "petra.trip_words": "word", "petra.accept_words": "word", "petra.trip_ids": "id", "petra.cancel_ids": "id",
        "petra.ignored_ids": "id", "petra.accept_ids": "id", "petra.reject_ids": "id", "petra.price_ids": "id",
        "petra.time_ids": "id"
      },
      "timing": {
        "post_accept_timeout_ms": [3000, 15000], "same_ride_cooldown_ms": [500, 10000],
        "post_click_suppress_ms": [1000, 10000], "global_click_cooldown_ms": [50, 2000],
        "late_capture_delay_ms": [0, 300], "turbo_same_offer_ms": [100, 2000]
      },
      "reread": [50, 2000, 3],
      "switches": ["root_tap", "turbo", "partial_reread", "learned_id_fallback", "beside_reject_fallback",
                   "missed_offer_watch", "paused_reminder"],
      "max_entries": 60, "max_word": 40
    }'::jsonb
$$;

-- Every reason [p_body] is refused, empty when it is a valid policy body.
create or replace function private.engine_policy_errors(p_body jsonb) returns text[]
language plpgsql immutable set search_path = pg_catalog, public as $$
declare
    s jsonb := private.engine_policy_spec();
    e text[] := '{}';
    k text; v jsonb; kind text; part text; item jsonb; n numeric;
begin
    if p_body is null or jsonb_typeof(p_body) <> 'object' then return array['body']; end if;
    if octet_length(p_body::text) > 60000 then return array['too_large']; end if;
    for k in select jsonb_object_keys(p_body) loop
        if k not in ('schema', 'lists', 'timing', 'switches') then e := e || ('unknown:' || k); end if;
    end loop;
    if p_body ? 'schema' and p_body -> 'schema' <> '1'::jsonb then e := e || 'schema'::text; end if;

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
    return e;
end $$;

-- Every phone hears at once that the policy changed (0026/0027): it syncs and asks again.
create or replace function private.engine_policy_announce() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    insert into public.push_queue (driver_id, reason) values (null, 'engine_policy');
    perform private.push_kick();
end $$;
revoke all on function private.engine_policy_announce() from public, anon, authenticated;

-- Whether the candidate [c] is served to [p_driver]: in its pilot, or in its share of drivers.
create or replace function private.engine_policy_serves(c public.engine_policies, p_driver uuid) returns boolean
language sql immutable as $$
    select c.status in ('pilot', 'rollout') and (p_driver = any (c.pilot_drivers)
        or (c.status = 'rollout' and mod(abs(hashtext(p_driver::text || ':' || c.version)), 100) < c.rollout_pct))
$$;
revoke all on function private.engine_policy_serves(public.engine_policies, uuid) from public, anon, authenticated;

-- The phone's question: which policy applies to me? The candidate when this driver is in its
-- pilot or its share, otherwise the active one; {"version": 0} for none.
create or replace function public.engine_policy(p_app_code integer default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); c public.engine_policies; a public.engine_policies;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if found and (c.min_app_code is null or coalesce(p_app_code, 0) >= c.min_app_code)
       and private.engine_policy_serves(c, v_uid) then
        return jsonb_build_object('version', c.version, 'body', c.body, 'role', 'candidate');
    end if;
    select * into a from public.engine_policies where status = 'active';
    if found and (a.min_app_code is null or coalesce(p_app_code, 0) >= a.min_app_code) then
        return jsonb_build_object('version', a.version, 'body', a.body, 'role', 'active');
    end if;
    return jsonb_build_object('version', 0);
end $$;
revoke all on function public.engine_policy(integer) from public, anon;
grant execute on function public.engine_policy(integer) to authenticated;

-- The administration: every policy, newest first, with who made it.
create or replace function public.admin_engine_policies() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object(
            'version', p.version, 'status', p.status, 'note', p.note, 'body', p.body, 'rollout_pct', p.rollout_pct,
            'pilot_drivers', to_jsonb(p.pilot_drivers), 'min_app_code', p.min_app_code, 'created_at', p.created_at,
            'created_by', u.email, 'rollout_at', p.rollout_at, 'promoted_at', p.promoted_at, 'ended_at', p.ended_at,
            'end_reason', p.end_reason) order by p.version desc)
        from (select * from public.engine_policies order by version desc limit 50) p
        left join auth.users u on u.id = p.created_by), '[]'::jsonb);
end $$;
revoke all on function public.admin_engine_policies() from public, anon;
grant execute on function public.admin_engine_policies() to authenticated;

-- A new draft. Nothing reaches a phone until it is rolled out.
create or replace function public.admin_save_engine_policy(p_body jsonb, p_note text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_errors text[]; v_version integer;
begin
    perform public.require_admin();
    v_errors := private.engine_policy_errors(p_body);
    if cardinality(v_errors) > 0 then return jsonb_build_object('ok', false, 'errors', to_jsonb(v_errors)); end if;
    if (select count(*) from public.engine_policies where status = 'draft') >= 20 then
        return jsonb_build_object('ok', false, 'errors', jsonb_build_array('too_many_drafts'));
    end if;
    insert into public.engine_policies (body, note, created_by)
    values (p_body || '{"schema": 1}'::jsonb, nullif(btrim(coalesce(p_note, '')), ''), auth.uid())
    returning version into v_version;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'engine_policy_draft', v_version::text, jsonb_build_object('note', p_note));
    return jsonb_build_object('ok', true, 'version', v_version);
end $$;
revoke all on function public.admin_save_engine_policy(jsonb, text) from public, anon;
grant execute on function public.admin_save_engine_policy(jsonb, text) to authenticated;

-- A draft or the candidate goes to [p_pilot] drivers and [p_pct]% of all drivers (0 = pilot only).
create or replace function public.admin_engine_policy_rollout(p_version integer, p_pilot uuid[], p_pct integer, p_min_app_code integer default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare p public.engine_policies; v_pilot uuid[] := coalesce(p_pilot, '{}');
begin
    perform public.require_admin();
    if p_pct is null or p_pct not between 0 and 100 or cardinality(v_pilot) > 200
       or (p_min_app_code is not null and p_min_app_code <= 0) then
        return jsonb_build_object('ok', false, 'error', 'bad_rollout');
    end if;
    if p_pct = 0 and cardinality(v_pilot) = 0 then return jsonb_build_object('ok', false, 'error', 'nobody'); end if;
    if exists (select 1 from unnest(v_pilot) d where not exists (select 1 from public.drivers where id = d)) then
        return jsonb_build_object('ok', false, 'error', 'unknown_driver');
    end if;
    select * into p from public.engine_policies where version = p_version for update;
    if not found or p.status not in ('draft', 'pilot', 'rollout') then return jsonb_build_object('ok', false, 'error', 'not_rollable'); end if;
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout') and version <> p_version) then
        return jsonb_build_object('ok', false, 'error', 'other_candidate');
    end if;
    update public.engine_policies
    set status = case when p_pct > 0 then 'rollout' else 'pilot' end, rollout_pct = p_pct, pilot_drivers = v_pilot,
        min_app_code = p_min_app_code, rollout_at = coalesce(rollout_at, now())
    where version = p_version;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'engine_policy_rollout', p_version::text,
            jsonb_build_object('pct', p_pct, 'pilot', cardinality(v_pilot), 'min_app_code', p_min_app_code));
    perform private.engine_policy_announce();
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_engine_policy_rollout(integer, uuid[], integer, integer) from public, anon;
grant execute on function public.admin_engine_policy_rollout(integer, uuid[], integer, integer) to authenticated;

-- The candidate becomes the policy of every phone; the one before it is kept as retired.
create or replace function public.admin_engine_policy_promote(p_version integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if not exists (select 1 from public.engine_policies where version = p_version and status in ('pilot', 'rollout')) then
        return jsonb_build_object('ok', false, 'error', 'not_candidate');
    end if;
    update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || p_version
    where status = 'active';
    update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100 where version = p_version;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'engine_policy_promote', p_version::text, '{}'::jsonb);
    perform private.engine_policy_announce();
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_engine_policy_promote(integer) from public, anon;
grant execute on function public.admin_engine_policy_promote(integer) to authenticated;

-- Stops [p_version]: a candidate simply ends; the active one ends and the last retired policy
-- (or none: the app's built-in values) becomes active again. Shared by the admin and the guard.
create or replace function private.engine_policy_end(p_version integer, p_reason text, p_actor uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare p public.engine_policies; v_prev integer;
begin
    select * into p from public.engine_policies where version = p_version for update;
    if not found or p.status not in ('pilot', 'rollout', 'active') then return jsonb_build_object('ok', false, 'error', 'not_live'); end if;
    update public.engine_policies set status = 'rolled_back', ended_at = now(), end_reason = left(p_reason, 300) where version = p_version;
    if p.status = 'active' then
        select version into v_prev from public.engine_policies where status = 'retired' order by promoted_at desc nulls last, version desc limit 1;
        if v_prev is not null then
            update public.engine_policies set status = 'active', ended_at = null, end_reason = null where version = v_prev;
        end if;
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (p_actor, 'engine_policy_rollback', p_version::text, jsonb_build_object('reason', left(p_reason, 300), 'restored', v_prev));
    perform private.engine_policy_announce();
    return jsonb_build_object('ok', true, 'restored', v_prev);
end $$;
revoke all on function private.engine_policy_end(integer, text, uuid) from public, anon, authenticated;

create or replace function public.admin_engine_policy_rollback(p_version integer, p_reason text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return private.engine_policy_end(p_version, 'admin:' || coalesce(nullif(btrim(p_reason), ''), '-'), auth.uid());
end $$;
revoke all on function public.admin_engine_policy_rollback(integer, text) from public, anon;
grant execute on function public.admin_engine_policy_rollback(integer, text) to authenticated;

-- What each driver's phone reported under each policy over the last [p_hours]. Telemetry is what
-- phones say about themselves, so one driver must not steer the guard: only signed-in drivers with
-- an active trial or subscription count (as the fleet learning counts them, 0021); only real tags
-- count ("ep0" for the built-in values, or a policy that exists), a candidate's only from drivers
-- the server serves it to; and each driver adds at most 200 per stage over all tags together.
create or replace function private.engine_policy_rows(p_hours integer) returns table (
    tag text, driver uuid, offers numeric, misses numeric, accepted numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    with raw as (
        select coalesce(nullif(e.config_version, ''), 'ep0') as tag, e.ingested_by as driver,
               coalesce(sum(e.event_count) filter (where e.stage = 'OFFER_DETECTED'), 0) as offers,
               coalesce(sum(e.event_count) filter (where e.stage = 'OFFER_NOT_PARSED'), 0) as misses,
               coalesce(sum(e.event_count) filter (where e.stage = 'DECISION_ACCEPTED'), 0) as accepted,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_CONFIRMED'), 0) as confirmed,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_TIMEOUT'), 0) as unconfirmed
        from public.offer_telemetry_events e
        join public.drivers d on d.id = e.ingested_by and d.status = 'active'
             and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')
        where e.received_at > now() - make_interval(hours => p_hours)
          and e.stage in ('OFFER_DETECTED', 'OFFER_NOT_PARSED', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT')
        group by 1, 2
    ), real as (
        select r.* from raw r
        left join public.engine_policies p on r.tag = 'ep' || p.version
        where r.tag = 'ep0'
           or (p.version is not null and (p.status not in ('pilot', 'rollout') or private.engine_policy_serves(p, r.driver)))
    ), total as (
        select driver, sum(offers) o, sum(misses) m, sum(accepted) a, sum(confirmed) c, sum(unconfirmed) u from real group by driver
    )
    -- A driver over 200 in a stage keeps 200 in all, shared between their tags as reported.
    select r.tag, r.driver,
           r.offers * least(1, 200 / nullif(t.o, 0)), r.misses * least(1, 200 / nullif(t.m, 0)),
           r.accepted * least(1, 200 / nullif(t.a, 0)), r.confirmed * least(1, 200 / nullif(t.c, 0)),
           r.unconfirmed * least(1, 200 / nullif(t.u, 0))
    from real r join total t using (driver)
$$;
revoke all on function private.engine_policy_rows(integer) from public, anon, authenticated;

-- One row per policy tag for the administration.
create or replace function private.engine_policy_numbers(p_hours integer) returns table (
    tag text, devices bigint, offers bigint, misses bigint, accepted bigint, confirmed bigint, unconfirmed bigint)
language sql stable security definer set search_path = pg_catalog, public as $$
    select tag, count(distinct driver), round(coalesce(sum(offers), 0))::bigint, round(coalesce(sum(misses), 0))::bigint,
           round(coalesce(sum(accepted), 0))::bigint, round(coalesce(sum(confirmed), 0))::bigint, round(coalesce(sum(unconfirmed), 0))::bigint
    from private.engine_policy_rows(p_hours) group by tag
$$;
revoke all on function private.engine_policy_numbers(integer) from public, anon, authenticated;

create or replace function public.admin_engine_policy_stats(p_hours integer default 24) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_hours is null or p_hours not between 1 and 720 then raise exception 'bad_hours' using errcode = '22023'; end if;
    return coalesce((select jsonb_agg(to_jsonb(n) order by n.tag) from private.engine_policy_numbers(p_hours) n), '[]'::jsonb);
end $$;
revoke all on function public.admin_engine_policy_stats(integer) from public, anon;
grant execute on function public.admin_engine_policy_stats(integer) to authenticated;

-- The guard, every ten minutes: once the candidate has enough of its own traffic (30 offers from
-- 2 phones in 6 hours), it is rolled back when its share of offers read, or of taps confirmed, is
-- 15 points below the rest of the fleet's. The administrators are told in their inbox.
create or replace function private.engine_policy_guard() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    c public.engine_policies;
    cand record; base record;
    c_read numeric; b_read numeric; c_conf numeric; b_conf numeric; v_reason text;
begin
    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if not found then return 'no_candidate'; end if;
    select * into cand from private.engine_policy_numbers(6) where tag = 'ep' || c.version;
    if not found or cand.offers < 30 or cand.devices < 2 then return 'too_little'; end if;
    -- The rest of the fleet: every real tag but the candidate's, each driver counted once.
    select count(distinct driver) devices, coalesce(sum(offers), 0) offers, coalesce(sum(misses), 0) misses,
           coalesce(sum(confirmed), 0) confirmed, coalesce(sum(unconfirmed), 0) unconfirmed
    into base from private.engine_policy_rows(6) where tag <> 'ep' || c.version;
    if base.offers < 30 then return 'no_baseline'; end if;
    c_read := cand.offers::numeric / nullif(cand.offers + cand.misses, 0);
    b_read := base.offers::numeric / nullif(base.offers + base.misses, 0);
    c_conf := cand.confirmed::numeric / nullif(cand.confirmed + cand.unconfirmed, 0);
    b_conf := base.confirmed::numeric / nullif(base.confirmed + base.unconfirmed, 0);
    if c_read is not null and b_read is not null and c_read < b_read - 0.15 then
        v_reason := format('guard:read %s%% vs %s%%', round(c_read * 100), round(b_read * 100));
    elsif c_conf is not null and b_conf is not null and cand.confirmed + cand.unconfirmed >= 5 and c_conf < b_conf - 0.15 then
        v_reason := format('guard:confirmed %s%% vs %s%%', round(c_conf * 100), round(b_conf * 100));
    end if;
    if v_reason is null then return 'healthy'; end if;
    perform private.engine_policy_end(c.version, v_reason, null);
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, 'تراجع تلقائي عن سياسة المحرك',
           format('أُوقفت السياسة %s لأن أداءها أسوأ من بقية الأسطول (%s). عادت الهواتف إلى السياسة السابقة.', c.version, substr(v_reason, 7)),
           'warning', null
    from public.admins a where exists (select 1 from public.drivers d where d.id = a.user_id);
    return v_reason;
end $$;
revoke all on function private.engine_policy_guard() from public, anon, authenticated;

do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'engine_policy_guard';
        perform cron.schedule('engine_policy_guard', '*/10 * * * *', 'select private.engine_policy_guard()');
    end if;
end $$;
