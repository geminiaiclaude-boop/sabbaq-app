-- Screen profiles schema 13 (audit 08 UPG-07, 12 §2.3): a field's «exclude» selectors, a node matching any of them is never
-- that field. The same rules as the phone (ScreenProfiles.parse); a policy using it is schema 13, never served to older
-- phones (engine_policy serves the newest policy a phone's schema reads) and left out of older packages (forPackage).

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
            ('price.exclude', p -> 'price' -> 'exclude'), ('minutes.exclude', p -> 'minutes' -> 'exclude'),
            ('rating.exclude', p -> 'rating' -> 'exclude'), ('destination.exclude', p -> 'destination' -> 'exclude'),
            ('pickup.exclude', p -> 'pickup' -> 'exclude'), ('addresses.exclude', p -> 'addresses' -> 'exclude'),
            ('payment.cash', p -> 'payment' -> 'cash'), ('payment.card', p -> 'payment' -> 'card')) x(f, l)
        where x.l is not null
        union all
        select 'after_accept.find', s -> 'find' from jsonb_array_elements(case when jsonb_typeof(p -> 'after_accept') = 'array' then p -> 'after_accept' else '[]'::jsonb end) s
    loop
        if jsonb_typeof(list) <> 'array' or jsonb_array_length(list) > 8 then e := e || f; continue; end if;
        for sel in select * from jsonb_array_elements(list) loop
            if jsonb_typeof(sel) <> 'object' or sel = '{}'::jsonb
               or exists (select 1 from jsonb_object_keys(sel) y where y <> all (sel_keys))
               -- A string, as the phone requires (audit 13 EF-09: «"id": 2131230912» passed here as the text «2131230912»
               -- and the phones refused the whole policy).
               or (sel ? 'id' and (jsonb_typeof(sel -> 'id') <> 'string' or (sel ->> 'id') !~ '^[A-Za-z0-9_]{1,64}$'))
               or (sel ? 'cls' and (jsonb_typeof(sel -> 'cls') <> 'string' or (sel ->> 'cls') !~ '^[A-Za-z0-9_.]{1,64}$'))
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
             or exists (select 1 from jsonb_object_keys(p -> f) y where y not in ('find', 'take', 'range', 'pick', 'exclude'))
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
        if p_body -> 'schema' not in ('1'::jsonb, '2'::jsonb, '3'::jsonb, '4'::jsonb, '5'::jsonb, '6'::jsonb, '7'::jsonb, '8'::jsonb, '9'::jsonb, '10'::jsonb, '11'::jsonb, '12'::jsonb, '13'::jsonb) then e := e || 'schema'::text; v_schema := null;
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
    -- Phones of schema 12 and below refuse a profile field's «exclude» (audit 08 UPG-07): a policy using it is schema 13.
    if v_schema between 1 and 12 and jsonb_typeof(p_body -> 'profiles') = 'array' and exists (
        select 1 from jsonb_array_elements(p_body -> 'profiles') pr, jsonb_each(case when jsonb_typeof(pr) = 'object' then pr else '{}'::jsonb end) fld
        where jsonb_typeof(fld.value) = 'object' and fld.value ? 'exclude')
    then e := e || 'schema_needs_13'::text; end if;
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
                then e := e || ('profile:' || coalesce(item ->> 'id', '?'));
                -- Its selectors, regions, ranges and steps by the phone's own rules (0125 A8-02 made profile_errors match
                -- ScreenProfiles.parse; only autoheal_submit used it, so a profile every phone refuses was saved here).
                elsif cardinality(private.profile_errors(item)) > 0 then e := e || ('profile:' || coalesce(item ->> 'id', '?'));
                end if;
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
revoke all on function private.engine_policy_errors(jsonb) from public, anon, authenticated;

-- The phones' newest schema is 13 (EnginePolicy.SCHEMA, EnginePolicyServerContractTest).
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
        "verify.still_offer": "word", "verify.active_ride": "word", "host.offer_signal": "word",
        "setup.no_restrictions": "word",
        "setup.background": "word",
        "setup.background_text": "word",
        "setup.auto_launch": "word",
        "setup.autostart": "word",
        "setup.vivo_power": "word",
        "setup.quick_freeze": "word",
        "setup.cleanup": "word",
        "setup.never_sleeping": "word",
        "setup.memory_excluded": "word",
        "setup.app_launch": "word",
        "setup.manual_sheet": "word",
        "setup.battery_entry": "word",
        "setup.battery_menu": "word",
        "setup.apps_menu": "word",
        "setup.picker": "word",
        "setup.vivo_battery_menu": "word",
        "setup.special_access": "word",
        "setup.toolbox": "word",
        "setup.main_menu": "word",
        "setup.memory_menu": "word",
        "trip.petra_go_offline": "word",
        "trip.petra_confirm": "word",
        "trip.petra_offline": "word",
        "trip.petra_prompt": "word",
        "trip.jeeny_available": "word",
        "trip.jeeny_busy": "word",
        "trip.jeeny_end": "word",
        "trip.jeeny_offline": "word",
        "trip.jeeny_menu": "word",
        "maps.jeeny": "word",
        "maps.petra": "word",
        "maps.google": "word",
        "maps.bolt_ids": "id",
        "jeeny.earn_words": "word",
        "jeeny.spoken_minutes": "word",
        "bolt.net_words": "word",
        "bolt.trip_length": "word",
        "bolt.offer_evidence": "word",
        "petra.card_ids": "id",
        "petra.point_label_ids": "id",
        "petra.point_subtitle_ids": "id",
        "petra.pickup_labels": "word",
        "petra.dropoff_labels": "word",
        "apps.jeeny_packages": "package",
        "apps.bolt_packages": "package",
        "apps.petra_packages": "package",
        "zones.street_words": "word",
        "zones.son_words": "word"
      },
      "timing": {
        "post_accept_timeout_ms": [3000, 15000], "same_ride_cooldown_ms": [500, 10000],
        "post_click_suppress_ms": [1000, 10000], "global_click_cooldown_ms": [50, 2000],
        "late_capture_delay_ms": [0, 300], "turbo_same_offer_ms": [100, 2000],
        "price_hold_ms": [0, 400],
        "bolt_price_hold_ms": [0, 400],
        "click_retry_gap_ms": [40, 200],
        "click_retry_window_ms": [0, 1000],
        "bolt_click_retry_window_ms": [0, 1500],
        "subtree_parse_budget_ms": [5, 100],
        "probe_budget_ms": [5, 60],
        "booked_read_idle_budget_ms": [10, 200],
        "late_capture_budget_ms": [20, 300],
        "min_tap_hold_ms": [20, 200],
        "semantic_cap_ms": [50, 1000],
        "notif_grace_ms": [0, 3000],
        "retake_after_ms": [0, 6000],
        "retakes": [0, 3]
      },
      "reread": [50, 2000, 3],
      "switches": ["root_tap", "turbo", "partial_reread", "learned_id_fallback", "beside_reject_fallback",
                   "missed_offer_watch", "paused_reminder", "post_click_retry", "split_fare", "trip_mode", "setup_moves", "notification_accept"],
      "max_entries": 60, "max_word": 40,
      "schema": 13,
      "code": {"modes": ["shadow", "live"], "api": [1, 99], "version": [1, 1000000], "max_url": 300, "max_sig": 200},
      "schema7_keys": ["semantic_cap_ms"],
      "schema8_keys": ["zone_hold_ms", "zone_holds", "zones.street_words", "zones.son_words", "unread_price_passes", "weak_accept_not_offer"],
      "schema9_keys": ["turbo_waits_for_every_condition"],
      "schema11_keys": ["notification_accept", "notif_grace_ms"],
      "schema12_keys": ["skip_needless_holds", "retake_after_ms", "retakes"],
      "schema5_keys": ["tap", "profiles", "zones"],
      "package_vendors": {"apps.jeeny_packages": ["jeeny", "easytaxi"], "apps.bolt_packages": ["mtakso", "bolt"], "apps.petra_packages": ["petra"]},
      "package_denied": ["app.sabbaq", "android", "com.android.", "com.google.", "com.samsung.", "com.miui.", "com.huawei."],
      "schema6_keys": ["decision", "apps.jeeny_packages", "apps.bolt_packages", "apps.petra_packages", "subtree_parse_budget_ms", "probe_budget_ms", "booked_read_idle_budget_ms", "late_capture_budget_ms", "min_tap_hold_ms"],
      "decision": {"destination_hold_ms": [0, 600], "zone_hold_ms": [0, 600], "zone_holds": [0, 4],
                   "flags": ["keep_condition_reason", "other_language", "other_language_whole_word", "alias_without_location", "bypass_needs_price",
                             "unread_price_passes", "weak_accept_not_offer", "turbo_waits_for_every_condition",
                             "skip_needless_holds"],
                   "place_terms": {"max_groups": 40, "group": [2, 6], "word": [2, 40]},
                   "max_holds": [0, 4], "clock_tamper_hours": [1, 72]},
      "zones": {"unknown_exclude_radius_km": [1, 50], "verdict_ttl_ms": [0, 3600000], "region_deg": [0.2, 3.0],
                "corridor_every_ms": [30000, 600000], "geocode_order": ["server", "phone", "photon", "nominatim"]},
      "tap": {"climb_hops": [0, 6], "max_target_share": [0.05, 1.0], "methods": ["semantic", "parent", "gesture"]},
      "profiles": {"max": 20, "max_selectors": 8, "max_text": 40, "max_nodes": 2000,
                   "keys": ["id", "app", "versions", "mode", "kind", "when", "unless", "accept", "price", "minutes", "destination", "pickup", "confirm", "still_offer",
                           "addresses", "payment", "rating", "wait_save", "after_accept"],
                   "apps": ["jeeny", "bolt", "petra"], "modes": ["shadow", "live", "block"], "kinds": ["offer", "trip", "not_offer"]},
      "schema4_keys": ["setup.no_restrictions", "setup.background", "setup.background_text", "setup.auto_launch", "setup.autostart", "setup.vivo_power", "setup.quick_freeze", "setup.cleanup", "setup.never_sleeping", "setup.memory_excluded", "setup.app_launch", "setup.manual_sheet", "setup.battery_entry", "setup.battery_menu", "setup.apps_menu", "setup.picker", "setup.vivo_battery_menu", "setup.special_access", "setup.toolbox", "setup.main_menu", "setup.memory_menu", "trip.petra_go_offline", "trip.petra_confirm", "trip.petra_offline", "trip.petra_prompt", "trip.jeeny_available", "trip.jeeny_busy", "trip.jeeny_end", "trip.jeeny_offline", "trip.jeeny_menu", "maps.jeeny", "maps.petra", "maps.google", "maps.bolt_ids", "jeeny.earn_words", "jeeny.spoken_minutes", "bolt.net_words", "bolt.trip_length", "bolt.offer_evidence", "petra.card_ids", "petra.point_label_ids", "petra.point_subtitle_ids", "petra.pickup_labels", "petra.dropoff_labels", "price_hold_ms", "bolt_price_hold_ms", "click_retry_gap_ms", "click_retry_window_ms", "bolt_click_retry_window_ms", "split_fare", "trip_mode", "setup_moves"],
      "schema3_switches": ["post_click_retry"],
      "schema2_lists": ["verify.still_offer", "verify.active_ride", "host.offer_signal"],
      "reading": {"max_fixed_minutes": 60, "max_phrases": 20, "max_phrase_minutes": 120}
    }'::jsonb
$$;
