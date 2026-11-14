-- 0087: the fleet's learning reads the screen as it is (owner, 2026-11-14: «لا تحجب شي يساعد في تطوير التطبيق هذا هدف
-- التعليم»). In fourteen days of missed Jeeny offers every readable word was one the engine already knew; the new ones
-- arrived as masks («ااااا», «aaaa»), so not one word was ever proposed, and the learning screen offered the masks
-- themselves («aaaaaaaaaaaaaaaa0», «aaaa####») and a map button's name (home_btn_map_recenter, from a screen that was
-- no offer). Phones from this version send a learning sample verbatim (ScreenSampler.verbatim: only seven digits or
-- more, e-mail and links, and the name before a rating stay out), so:
--   * a text may hold 120 characters (an address line), a sample 60 000 bytes;
--   * a word is a candidate only by what it is on a missed offer: the accept control's label (a button, or a text in
--     the lower part of the screen where the accept control is), or the unit after a minutes number, or the word
--     beside a fare on a missed fare; never an address part, a mask (letters of one kind, with or without digits),
--     an element name, a built-in or a live word;
--   * the administration's «new words» list shows exactly the words the hourly learning would propose, with their kind.
-- Same keys and shapes as before (candidate_words gains "category"), so the published admin app reads it unchanged.

create or replace function private.screen_text_ok(p_text text) returns boolean
language sql immutable as $$
    select p_text is null or (length(p_text) <= 120
        and length(regexp_replace(p_text, '[^0-9٠-٩۰-۹]', '', 'g')) < 7
        and p_text !~ '@' and p_text !~* 'https?:|www\.')
$$;

do $$
declare v_name text;
begin
    for v_name in select c.conname from pg_constraint c
                  where c.conrelid = 'public.screen_samples'::regclass and c.contype = 'c'
                    and pg_get_constraintdef(c.oid) like '%octet_length(%nodes%' loop
        execute format('alter table public.screen_samples drop constraint %I', v_name);
    end loop;
end $$;
alter table public.screen_samples add constraint screen_samples_nodes_check
    check (jsonb_typeof(nodes) = 'array' and jsonb_array_length(nodes) between 1 and 150 and octet_length(nodes::text) <= 60000);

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
                    and not exists (select 1 from jsonb_array_elements(n -> 'b') e where jsonb_typeof(e) <> 'number')))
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

-- A token that teaches nothing: a mask (one letter repeated, digits and marks aside: «aaaa####», «ااااا,»), a single
-- character, an element name (an underscore: home_btn_map_recenter), or a word of a place («شارع», «حي», «Rd»).
create or replace function private.learning_noise(p_word text) returns boolean
language sql immutable as $$
    select coalesce(p_word, '') = ''
        or exists (select 1 from regexp_split_to_table(p_word, '\s+') p
                   where regexp_replace(p, '[[:punct:]0-9٠-٩#⃁﷼₡]', '', 'g') ~ '^((.)\2*)?$'
                      or p ~ '_'
                      or lower(regexp_replace(p, '[[:punct:]]', '', 'g')) = any (array['شارع', 'طريق', 'حي', 'دوار', 'جسر', 'مخرج',
                          'بناية', 'عمارة', 'street', 'st', 'road', 'rd', 'exit', 'gate', 'ave', 'district', 'dist']))
$$;

-- The words the missed offers of [p_since] teach, by kind: the evidence the hourly learning and the administration's
-- list share. Samples of active drivers on a trial or a subscription only (0021).
create or replace function private.learning_candidates(p_since timestamptz)
returns table (category text, word text, samples int, drivers int, manual boolean)
language sql stable security definer set search_path = pg_catalog, public as $$
    with s as (
        select s.id, s.ingested_by, regexp_replace(s.reason, '^manual_', 'miss_') reason, s.reason like 'manual\_%' manual, s.nodes,
               -- The screen's height, from the largest bottom edge; null when the sample carries no bounds.
               (select max((n -> 'b' ->> 3)::int) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') h
        from public.screen_samples s join public.drivers dr on dr.id = s.ingested_by
        where s.received_at > p_since and s.provider = 'jeeny' and (s.reason like 'miss\_%' or s.reason like 'manual\_%')
          and dr.status = 'active' and private.plan_state(dr.trial_until, dr.pro_until) in ('subscribed', 'trial')),
    toks as (
        select s.ingested_by, s.reason, s.manual, btrim(n ->> 't') t, coalesce(n ->> 'c', '') c,
               coalesce(n -> 'k' = 'true'::jsonb, false) k, coalesce(n -> 'e' = 'true'::jsonb, true) e,
               case when jsonb_typeof(n -> 'b') = 'array' and s.h > 0 then (n -> 'b' ->> 1)::int >= s.h * 0.6 end low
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

create or replace function private.learn_from_fleet() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_proposed int := 0; v_adopted int := 0; v_awaiting int := 0; v_expired int := 0;
    r record;
begin
    -- 1. Proposals from the missed offers of the last 14 days: three drivers saw the word, or one driver accepted its
    --    offer by hand ("manual_" samples).
    for r in select * from private.learning_candidates(now() - interval '14 days') c where c.drivers >= 3 or c.manual loop
        insert into public.lexicon_proposals (category, word, drivers, samples, confirmed_by_manual)
        values (r.category, r.word, r.drivers, r.samples, r.manual)
        on conflict (category, word) do update
            set drivers = greatest(public.lexicon_proposals.drivers, excluded.drivers),
                samples = greatest(public.lexicon_proposals.samples, excluded.samples),
                confirmed_by_manual = public.lexicon_proposals.confirmed_by_manual or excluded.confirmed_by_manual;
        if found then v_proposed := v_proposed + 1; end if;
    end loop;

    -- 2. Shadow results reported by the phones: reason "shadow_hit:<version>:<c><i>", detail "lv=<version>,c=<a|t|c>,i=<index>".
    update public.lexicon_proposals p set shadow_hits = h.hits, shadow_drivers = h.drivers
    from (
        select sl.proposal_id, sum(least(e.event_count, 3))::int hits, count(distinct e.ingested_by)::int drivers
        from public.offer_telemetry_events e
        join public.drivers dr on dr.id = e.ingested_by and dr.status = 'active'
             and private.plan_state(dr.trial_until, dr.pro_until) in ('subscribed', 'trial')
        join public.shadow_slots sl
          on sl.version = substring(e.detail from 'lv=([0-9]{1,6})')::int
         and sl.category = case substring(e.detail from 'c=([atc])') when 'a' then 'accept' when 't' then 'time' else 'currency' end
         and sl.idx = substring(e.detail from 'i=([0-9])')::int
        where e.stage = 'ACCEPT_LEARNED' and e.reason_code like 'shadow\_hit:%' and e.received_at > now() - interval '14 days'
          and e.detail ~ '^lv=[0-9]{1,6},c=[atc],i=[0-9]$'
        group by 1) h
    where p.id = h.proposal_id;

    -- 3. Proven words: time and fare words proven by three drivers go live; accept words, and any
    --    word proven only through a manual accept, wait for the administration.
    for r in select * from public.lexicon_proposals
             where status = 'shadow' and ((shadow_hits >= 5 and shadow_drivers >= 3) or (confirmed_by_manual and shadow_hits >= 2)) loop
        if r.category = 'accept' or not (r.shadow_hits >= 5 and r.shadow_drivers >= 3) then
            update public.lexicon_proposals set status = 'awaiting_approval' where id = r.id;
            v_awaiting := v_awaiting + 1;
        else
            perform private.lexicon_change(r.category, r.word, true, null);
            update public.lexicon_proposals set status = 'adopted', decided_at = now() where id = r.id;
            v_adopted := v_adopted + 1;
        end if;
    end loop;

    -- 4. A shadow word unproven after 30 days leaves the shadow list.
    update public.lexicon_proposals set status = 'expired', decided_at = now()
    where status = 'shadow' and created_at < now() - interval '30 days';
    get diagnostics v_expired = row_count;

    perform private.rebuild_shadow();
    return jsonb_build_object('proposed', v_proposed, 'adopted', v_adopted, 'awaiting_approval', v_awaiting, 'expired', v_expired,
                              'shadow', private.shadow_lexicon_row());
end $$;

create or replace function public.admin_learning_report(p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'lexicon', private.shared_lexicon_row(),
        'accept_signatures', coalesce((select jsonb_agg(a order by a.count desc) from (
            select provider, target_app_version, detail, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage = 'ACCEPT_LEARNED' group by 1, 2, 3 limit 100) a), '[]'::jsonb),
        'misses', coalesce((select jsonb_agg(m order by m.count desc) from (
            select provider, target_app_version, stage, reason_code, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage in ('OFFER_NOT_PARSED', 'CONFIRMATION_TIMEOUT', 'ROOT_UNAVAILABLE', 'TREE_REJECTED')
              -- Not failures: the ride app's waiting screen, a trip, a cancel screen, another app in front (0079).
              and reason_code not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')
              -- Only builds that still run: a stopped build's misses are not the ride app's (0076, 0079).
              and coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
            group by 1, 2, 3, 4 limit 100) m), '[]'::jsonb),
        'samples', jsonb_build_object(
            'new', (select count(*) from public.screen_samples where status = 'new'),
            'by_reason', coalesce((select jsonb_agg(r order by r.count desc) from (
                select provider, target_app_version, reason, count(*) count from public.screen_samples
                where received_at >= p_since group by 1, 2, 3) r), '[]'::jsonb)),
        -- What the hourly learning would propose (0087), three drivers or a manual accept, with its kind.
        'candidate_words', coalesce((select jsonb_agg(jsonb_build_object('word', c.word, 'category', c.category,
                'on_button', c.category = 'accept', 'count', c.samples, 'drivers', c.drivers) order by c.drivers desc, c.samples desc)
            from (select * from private.learning_candidates(p_since) x where x.drivers >= 3 or x.manual limit 40) c), '[]'::jsonb));
end $$;
revoke all on function public.admin_learning_report(timestamptz) from public, anon;
grant execute on function public.admin_learning_report(timestamptz) to authenticated;
