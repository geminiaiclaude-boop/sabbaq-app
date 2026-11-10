-- 0042: «كلمات جديدة» must not offer redaction masks (owner, 2026-11-06). The sampler masks an address
-- or a name to a run of one letter, so a masked word with punctuation stuck to it (e.g. «aaaaa,») slips
-- past the old guard `w !~ '^[اa]+$'`, which only drops a token that is ENTIRELY alef/«a». The card then
-- offered «aaaaa,» as a word to add to the lexicon — meaningless and, if added, harmful. This trims the
-- punctuation off each token first, drops any token that is a single character repeated (every mask,
-- whatever the mask letter), and drops one-character tokens. Known and reserved words stay excluded.

create or replace function public.admin_learning_report(p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_known text[];
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    select coalesce(array_agg(lower(w)), '{}') into v_known from (
        select jsonb_array_elements_text(l -> k) w
        from (select private.shared_lexicon_row() l) s, unnest(array['accept','time','currency','noise']) k) x;
    return jsonb_build_object(
        'lexicon', private.shared_lexicon_row(),
        'accept_signatures', coalesce((select jsonb_agg(a order by a.count desc) from (
            select provider, target_app_version, detail, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage = 'ACCEPT_LEARNED' group by 1, 2, 3 limit 100) a), '[]'::jsonb),
        'misses', coalesce((select jsonb_agg(m order by m.count desc) from (
            select provider, target_app_version, stage, reason_code, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage in ('OFFER_NOT_PARSED', 'CONFIRMATION_TIMEOUT', 'ROOT_UNAVAILABLE', 'TREE_REJECTED')
            group by 1, 2, 3, 4 limit 100) m), '[]'::jsonb),
        'samples', jsonb_build_object(
            'new', (select count(*) from public.screen_samples where status = 'new'),
            'by_reason', coalesce((select jsonb_agg(r order by r.count desc) from (
                select provider, target_app_version, reason, count(*) count from public.screen_samples
                where received_at >= p_since group by 1, 2, 3) r), '[]'::jsonb)),
        'candidate_words', coalesce((select jsonb_agg(c order by c.drivers desc, c.count desc) from (
            select w word, bool_or(on_button) on_button, count(*) count, count(distinct ingested_by) drivers
            from (
                -- Trim surrounding punctuation and whitespace so a mask with a comma («aaaaa,») is judged
                -- on its letters alone; the character set covers Arabic and Latin sentence punctuation.
                select s.ingested_by,
                       btrim(regexp_split_to_table(coalesce(n ->> 't', ''), '\s+'),
                             E' \t\r\n.,،؛؟!:;()[]{}«»"''`-_/\\|') w,
                       coalesce(n -> 'k' = 'true'::jsonb, false) on_button
                from public.screen_samples s, jsonb_array_elements(s.nodes) n
                where s.received_at >= p_since and s.status = 'new'
            ) toks
            where length(w) >= 2
              and w ~ '[A-Za-zء-ي]'
              -- A single character repeated is a redaction mask, whatever the letter.
              and w !~ '^(.)\1*$'
              and not (lower(w) = any (v_known))
              and not (lower(w) = any (private.reserved_words()))
            group by 1
            -- k-anonymity: a word is a candidate only once three different drivers saw it.
            having count(distinct ingested_by) >= 3
            order by 4 desc, 3 desc limit 40) c), '[]'::jsonb));
end $$;
revoke all on function public.admin_learning_report(timestamptz) from public, anon;
grant execute on function public.admin_learning_report(timestamptz) to authenticated;
