-- The learning proposed «دقايق» as a currency word (2026-12-05): a sample missing its fare offered the word after a number,
-- and «10 دقايق» on a passenger-chat screen was taken for a fare. Approved, every phone would read minutes as money. A
-- currency candidate is never a unit of time or distance now, and a proposal already made that way is turned down.

-- Time and distance units, Arabic (with their colloquial spellings) and English, as the word after a number shows them.
create or replace function private.learning_unit_word(p_word text) returns boolean
language sql immutable set search_path = pg_catalog as $$
    select coalesce(lower(btrim(p_word)) ~ ('^(' ||
        'د|دق|دقيقه|دقيقة|دقائق|دقايق|دقيقتين|دقيقتان|دقيق|ساعه|ساعة|ساعات|ساعتين|ثانيه|ثانية|ثواني|ثوان|' ||
        'كم|كيلو|كيلومتر|كيلومترات|متر|م|' ||
        'min|mins|minute|minutes|mn|mnt|m|h|hr|hrs|hour|hours|sec|secs|s|km|kms|kilometer|kilometers|meter|meters|mi|miles?' ||
        ')$'), false)
$$;

create or replace function private.learning_candidates(p_since timestamptz)
returns table (category text, word text, samples int, drivers int, manual boolean)
language sql stable security definer set search_path = pg_catalog, public as $$
    with recursive s as (
        select s.id, s.provider, private.autoheal_source(s.ingested_by) ingested_by, r.reason, s.reason like 'manual\_%' manual, s.nodes,
               (select max(private.bound_int(n, 3)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') h,
               (select max(private.bound_int(n, 2)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') w,
               exists (select 1 from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'p') = 'number') has_p
        from public.screen_samples s
        cross join lateral unnest(case when s.reason = 'notif_no_data' then array['miss_no_minutes', 'miss_no_price']
                                       else array[regexp_replace(s.reason, '^(manual|notif)_', 'miss_')] end) r(reason)
        where s.received_at > p_since and s.provider = any (private.ride_apps())
          and (s.reason like 'miss\_%' or s.reason like 'manual\_%' or s.reason like 'notif\_%')
          and private.autoheal_eligible(s.ingested_by)),
    nodes as (
        select s.id, s.has_p, (o.i - 1)::int idx, o.n,
               case when jsonb_typeof(o.n -> 'p') = 'number' and (o.n ->> 'p') ~ '^-?[0-9]{1,4}$' then (o.n ->> 'p')::int end parent
        from s, jsonb_array_elements(s.nodes) with ordinality o(n, i)),
    -- Where an accept button is: clickable, in the lower part of the screen, at least half its width.
    lowbtn as (
        select n.id, n.idx, private.bound_int(n.n, 0) l, private.bound_int(n.n, 1) t, private.bound_int(n.n, 2) r, private.bound_int(n.n, 3) b
        from nodes n join s on s.id = n.id
        where n.n -> 'k' = 'true'::jsonb and jsonb_typeof(n.n -> 'b') = 'array' and s.h > 0
          and private.bound_int(n.n, 1) >= s.h * 0.6 and private.bound_int(n.n, 2) - private.bound_int(n.n, 0) >= s.w * 0.5),
    -- Each node and its parents by the parent index, a node at most 40 levels deep (a sample has 601 nodes at most).
    up as (
        select id, idx node, idx anc, parent, 0 depth from nodes where has_p
        union all
        select u.id, u.node, x.idx, x.parent, u.depth + 1
        from up u join nodes x on x.id = u.id and x.idx = u.parent
        where u.parent is not null and u.parent >= 0 and u.parent <> u.anc and u.depth < 40),
    lowset as (
        select u.id, u.node idx from up u join lowbtn b on b.id = u.id and b.idx = u.anc
        union
        -- A sample without parent indices: inside one of its low buttons by the bounds, against those buttons only.
        select n.id, n.idx from nodes n join lowbtn b on b.id = n.id
        where not n.has_p and jsonb_typeof(n.n -> 'b') = 'array'
          and b.l <= private.bound_int(n.n, 0) and b.t <= private.bound_int(n.n, 1)
          and b.r >= private.bound_int(n.n, 2) and b.b >= private.bound_int(n.n, 3)),
    toks as (
        select s.ingested_by, s.reason, s.manual, s.provider, btrim(coalesce(n.n ->> 't', '')) t, coalesce(n.n ->> 'c', '') c,
               coalesce(n.n ->> 'v', '') v, coalesce(n.n -> 'k' = 'true'::jsonb, false) k, coalesce(n.n -> 'e' = 'true'::jsonb, true) e,
               l.id is not null low
        from s join nodes n on n.id = s.id left join lowset l on l.id = n.id and l.idx = n.idx),
    cand as (
        -- A unit follows its number, alone or before a separator and more: «5 دقايق», «12mnt», «4 دقايق · 1.2 كم».
        select 'time' category, substring(t from '(?:^|\s)[0-9]{1,3}\s*([^\s0-9·|,،]{2,24})(?:\s*[·|,،].*)?$') word, ingested_by, manual, false is_id
        from toks where reason = 'miss_no_minutes' and provider = 'jeeny' and t <> ''
        union all
        -- A fare with or without its decimals: «25.50 ر.س», «25 ريال», «JOD 18».
        select 'currency',
               coalesce(substring(t from '^[0-9]+(?:[.,][0-9]{1,3})?\s*([^\s0-9.,]{1,12})$'), substring(t from '^([^\s0-9.,]{1,12})\s*[0-9]+(?:[.,][0-9]{1,3})?$')),
               ingested_by, manual, false
        from toks where reason = 'miss_no_price' and provider = 'jeeny' and t <> ''
          -- A unit of time or distance after a number is no currency («10 دقايق», «4 كم», «12 min»; 2026-12-05).
          and not private.learning_unit_word(coalesce(substring(t from '^[0-9]+(?:[.,][0-9]{1,3})?\s*([^\s0-9.,]{1,12})$'),
                                                       substring(t from '^([^\s0-9.,]{1,12})\s*[0-9]+(?:[.,][0-9]{1,3})?$'), ''))
        union all
        select case when provider = 'jeeny' then 'accept' else provider || '.accept_words' end, t, ingested_by, manual, false
        from toks where reason = 'miss_no_accept' and t <> '' and e and (c ~ '(Button|Chip)$' or (c ~ 'TextView$' and low))
          and t !~ '[0-9٠-٩،,]' and length(t) <= 24 and array_length(regexp_split_to_array(t, '\s+'), 1) <= 3
        union all
        -- Bolt's and Petra's buttons carry view ids (Jeeny's Compose buttons have none): the clickable low button's id.
        select provider || '.accept_ids', v, ingested_by, manual, true
        from toks where reason = 'miss_no_accept' and provider <> 'jeeny' and k and e and low and v ~ '^[a-z0-9_]{2,32}$')
    select category, word, count(*)::int, count(distinct ingested_by)::int, bool_or(manual)
    from cand
    where word is not null and category = any (private.learning_categories())
      and case when is_id then word ~ '^[a-z0-9_]{2,32}$'
               else word ~ '[A-Za-zء-ي]' and word !~ '[0-9٠-٩,@]' and not private.learning_noise(word)
                    and not exists (select 1 from unnest(regexp_split_to_array(lower(word), '\s+')) p where p = any (private.reserved_words())) end
      and not exists (select 1 from (select private.shared_lexicon_row() l) x, unnest(array['accept', 'time', 'currency', 'noise', 'accept_ids']) k,
                             jsonb_array_elements_text(case when jsonb_typeof(x.l -> k) = 'array' then x.l -> k else '[]'::jsonb end) w
                      where w is not null and lower(w) = lower(word))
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

-- A currency proposal already made from a unit of time or distance is turned down, never left for an administrator's
-- tap to send it to every phone.
update public.lexicon_proposals
set status = 'rejected', queued_status = null, decided_at = now(), end_note = 'unit_not_currency'
where category = 'currency' and status in ('shadow', 'awaiting_approval', 'queued') and private.learning_unit_word(word);
