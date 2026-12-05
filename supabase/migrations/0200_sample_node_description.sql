-- Gemini 279 #135: a sample node may carry its description apart from its text («cd»), with the text's own checks and
-- the same 40-character bound on a trip screen. Older phones send none and are read as before. A sample may also
-- carry «meta»: the screen's width and height in pixels and the phone's language (two to eight letters), nothing else.
alter table public.screen_samples add column if not exists meta jsonb;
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
    -- One account's samples one at a time: parallel uploads read the same count and passed the daily cap.
    perform pg_advisory_xact_lock(hashtext('screen_samples:' || v_uid::text));
    if (select count(*) from public.screen_samples where ingested_by = v_uid and day = (now() at time zone 'utc')::date) >= c_daily_cap then
        return jsonb_build_object('stored', false, 'reason', 'daily_cap');
    end if;
    select bool_and(
               jsonb_typeof(n) = 'object'
               and (n - array['c','v','b','k','e','t','d','p','cd']) = '{}'::jsonb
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
               and private.screen_text_ok(n ->> 't')
               and coalesce(jsonb_typeof(n -> 'cd'), 'string') = 'string'
               and private.screen_text_ok(n ->> 'cd'))
      into v_ok
      from jsonb_array_elements(case when jsonb_typeof(v_nodes) = 'array' then v_nodes else '[]'::jsonb end) n;
    if not coalesce(v_ok, false) then raise exception 'invalid_sample' using errcode = '22023'; end if;
    if (p_sample -> 'meta') is not null and not (jsonb_typeof(p_sample -> 'meta') = 'object'
            and ((p_sample -> 'meta') - array['sw', 'sh', 'loc']) = '{}'::jsonb
            and coalesce(jsonb_typeof(p_sample -> 'meta' -> 'sw'), 'number') = 'number' and coalesce((p_sample -> 'meta' ->> 'sw')::numeric, 0) between 0 and 10000
            and coalesce(jsonb_typeof(p_sample -> 'meta' -> 'sh'), 'number') = 'number' and coalesce((p_sample -> 'meta' ->> 'sh')::numeric, 0) between 0 and 10000
            and coalesce(p_sample -> 'meta' ->> 'loc', '') ~ '^[a-z]{0,8}$') then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    if p_sample ->> 'reason' in ('no_directions', 'trip_mode_stuck')
       and exists (select 1 from jsonb_array_elements(v_nodes) n where length(n ->> 't') > 40 or length(n ->> 'cd') > 40) then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    insert into public.screen_samples (ingested_by, provider, target_app_version, app_version, reason, signature, nodes, capped, meta)
    values (v_uid, p_sample ->> 'provider', nullif(p_sample ->> 'target_app_version', ''), p_sample ->> 'app_version',
            p_sample ->> 'reason', p_sample ->> 'signature', v_nodes, coalesce((p_sample ->> 'capped')::boolean, false), p_sample -> 'meta')
    on conflict do nothing
    returning id into v_id;
    return jsonb_build_object('stored', v_id is not null, 'reason', case when v_id is null then 'duplicate' end);
exception when check_violation or not_null_violation or invalid_text_representation then
    raise exception 'invalid_sample' using errcode = '22023';
end $$;
