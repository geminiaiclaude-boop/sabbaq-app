-- 0089: one driver could stop the fleet's learning (security review, 2026-11-14). A sample's bounds were checked to be
-- numbers, not integers, and the learning cast them to int: a bound of 1.5 or 1e12 made the cast fail inside the shared
-- aggregate, so the hourly learning and the administration's learning list both failed for everyone. The server now
-- stores integer bounds of six digits at most, and the learning reads a bound through a cast that never raises.

create or replace function private.bound_int(p_node jsonb, p_index int) returns int
language sql immutable as $$
    select case when (p_node -> 'b' ->> p_index) ~ '^-?[0-9]{1,6}$' then (p_node -> 'b' ->> p_index)::int end
$$;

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
    if jsonb_typeof(p_sample) <> 'object' or octet_length(p_sample::text) > 64000 then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    if (select count(*) from public.screen_samples where ingested_by = v_uid and day = (now() at time zone 'utc')::date) >= c_daily_cap then
        return jsonb_build_object('stored', false, 'reason', 'daily_cap');
    end if;
    select bool_and(
               jsonb_typeof(n) = 'object'
               and (n - array['c','v','b','k','e','t','d']) = '{}'::jsonb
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
    -- A running trip's screen (the rider's name is on it) stays redacted: its texts keep the old 40-character bound.
    if p_sample ->> 'reason' in ('no_directions', 'trip_mode_stuck')
       and exists (select 1 from jsonb_array_elements(v_nodes) n where length(n ->> 't') > 40) then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    insert into public.screen_samples (ingested_by, provider, target_app_version, app_version, reason, signature, nodes)
    values (v_uid, p_sample ->> 'provider', nullif(p_sample ->> 'target_app_version', ''), p_sample ->> 'app_version',
            p_sample ->> 'reason', p_sample ->> 'signature', v_nodes)
    on conflict do nothing
    returning id into v_id;
    return jsonb_build_object('stored', v_id is not null, 'reason', case when v_id is null then 'duplicate' end);
exception when check_violation or not_null_violation or invalid_text_representation then
    raise exception 'invalid_sample' using errcode = '22023';
end $$;

create or replace function private.learning_candidates(p_since timestamptz)
returns table (category text, word text, samples int, drivers int, manual boolean)
language sql stable security definer set search_path = pg_catalog, public as $$
    with s as (
        select s.id, s.ingested_by, regexp_replace(s.reason, '^manual_', 'miss_') reason, s.reason like 'manual\_%' manual, s.nodes,
               -- The screen's height, from the largest bottom edge; null when the sample carries no bounds.
               (select max(private.bound_int(n, 3)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') h,
               (select max(private.bound_int(n, 2)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') w
        from public.screen_samples s join public.drivers dr on dr.id = s.ingested_by
        where s.received_at > p_since and s.provider = 'jeeny' and (s.reason like 'miss\_%' or s.reason like 'manual\_%')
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
      and not (lower(word) = any (select lower(jsonb_array_elements_text(l -> k))
                                  from (select private.shared_lexicon_row() l) x, unnest(array['accept', 'time', 'currency', 'noise']) k))
    group by 1, 2
$$;
revoke all on function private.learning_candidates(timestamptz) from public, anon, authenticated;
