-- 0088: the first hour of verbatim learning on production (0087, 2026-11-14) offered «الزهراء» — a destination line at the
-- bottom of a missed offer — as an accept label, and «Nov» from a date («09 Nov») as a minutes unit. An accept label is
-- now a text inside a wide clickable control in the lower part of the screen (Jeeny's accept control around its label),
-- not any text down there; and a month name is noise. Same functions and shapes as 0087.

create or replace function private.learning_noise(p_word text) returns boolean
language sql immutable as $$
    select coalesce(p_word, '') = ''
        or exists (select 1 from regexp_split_to_table(p_word, '\s+') p
                   where regexp_replace(p, '[[:punct:]0-9٠-٩#⃁﷼₡]', '', 'g') ~ '^((.)\2*)?$'
                      or p ~ '_'
                      or lower(regexp_replace(p, '[[:punct:]]', '', 'g')) = any (array['شارع', 'طريق', 'حي', 'دوار', 'جسر', 'مخرج',
                          'بناية', 'عمارة', 'street', 'st', 'road', 'rd', 'exit', 'gate', 'ave', 'district', 'dist',
                          -- A date on the screen («14 Nov»): month names, English and Arabic.
                          'jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'sept', 'oct', 'nov', 'dec',
                          'january', 'february', 'march', 'april', 'june', 'july', 'august', 'september', 'october',
                          'november', 'december', 'يناير', 'فبراير', 'مارس', 'أبريل', 'ابريل', 'مايو', 'يونيو', 'يوليو',
                          'أغسطس', 'اغسطس', 'سبتمبر', 'أكتوبر', 'اكتوبر', 'نوفمبر', 'ديسمبر']))
$$;

create or replace function private.learning_candidates(p_since timestamptz)
returns table (category text, word text, samples int, drivers int, manual boolean)
language sql stable security definer set search_path = pg_catalog, public as $$
    with s as (
        select s.id, s.ingested_by, regexp_replace(s.reason, '^manual_', 'miss_') reason, s.reason like 'manual\_%' manual, s.nodes,
               -- The screen's height, from the largest bottom edge; null when the sample carries no bounds.
               (select max((n -> 'b' ->> 3)::int) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') h,
               (select max((n -> 'b' ->> 2)::int) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') w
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
                     and (p -> 'b' ->> 1)::int >= s.h * 0.6 and (p -> 'b' ->> 2)::int - (p -> 'b' ->> 0)::int >= s.w * 0.5
                     and (p -> 'b' ->> 0)::int <= (n -> 'b' ->> 0)::int and (p -> 'b' ->> 1)::int <= (n -> 'b' ->> 1)::int
                     and (p -> 'b' ->> 2)::int >= (n -> 'b' ->> 2)::int and (p -> 'b' ->> 3)::int >= (n -> 'b' ->> 3)::int) end low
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
