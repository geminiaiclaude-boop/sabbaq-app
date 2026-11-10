-- 0038: the engine policy reaches what used to need an app update (owner, 2026-11-04).
-- New data-only parts, schema 2: "reading" (what a Jeeny offer without a minutes number becomes, how
-- unknown minutes meet a time condition, phrases that stand for minutes) and three lists (the
-- post-accept check's two, and the words that make a screen worth reading).
-- Phones already out there refuse unknown keys, so a schema-2 policy must never reach them: the
-- phone now says which schema it reads and engine_policy serves only what it understands. A phone
-- that does not say reads schema 1 and keeps the policy it can read, or its built-in values.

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
        "petra.time_ids": "id",
        "verify.still_offer": "word", "verify.active_ride": "word", "host.offer_signal": "word"
      },
      "timing": {
        "post_accept_timeout_ms": [3000, 15000], "same_ride_cooldown_ms": [500, 10000],
        "post_click_suppress_ms": [1000, 10000], "global_click_cooldown_ms": [50, 2000],
        "late_capture_delay_ms": [0, 300], "turbo_same_offer_ms": [100, 2000]
      },
      "reread": [50, 2000, 3],
      "switches": ["root_tap", "turbo", "partial_reread", "learned_id_fallback", "beside_reject_fallback",
                   "missed_offer_watch", "paused_reminder"],
      "max_entries": 60, "max_word": 40,
      "schema": 2,
      "schema2_lists": ["verify.still_offer", "verify.active_ride", "host.offer_signal"],
      "reading": {"max_fixed_minutes": 60, "max_phrases": 20, "max_phrase_minutes": 120}
    }'::jsonb
$$;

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
        if k not in ('schema', 'lists', 'timing', 'switches', 'reading') then e := e || ('unknown:' || k); end if;
    end loop;
    if p_body ? 'schema' then
        if p_body -> 'schema' not in ('1'::jsonb, '2'::jsonb) then e := e || 'schema'::text; v_schema := null;
        else v_schema := (p_body ->> 'schema')::int; end if;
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
    return e;
end $$;

-- p_schema is new with a default, so the phones out there keep calling with p_app_code alone.
-- The one-argument function must go: with both, PostgREST could not choose between them.
drop function if exists public.engine_policy(integer);
create or replace function public.engine_policy(p_app_code integer default null, p_schema integer default 1) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); c public.engine_policies; a public.engine_policies;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if found and (c.min_app_code is null or coalesce(p_app_code, 0) >= c.min_app_code)
       and coalesce((c.body ->> 'schema')::int, 1) <= coalesce(p_schema, 1)
       and private.engine_policy_serves(c, v_uid) then
        return jsonb_build_object('version', c.version, 'body', c.body, 'role', 'candidate');
    end if;
    select * into a from public.engine_policies where status = 'active';
    if found and (a.min_app_code is null or coalesce(p_app_code, 0) >= a.min_app_code)
       and coalesce((a.body ->> 'schema')::int, 1) <= coalesce(p_schema, 1) then
        return jsonb_build_object('version', a.version, 'body', a.body, 'role', 'active');
    end if;
    return jsonb_build_object('version', 0);
end $$;
revoke all on function public.engine_policy(integer, integer) from public, anon;
grant execute on function public.engine_policy(integer, integer) to authenticated;
