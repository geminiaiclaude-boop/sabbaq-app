-- 0037: «كلمات جديدة على شاشات لم تُقرأ» lists only words the engine does not know (owner, 2026-11-04).
-- The candidates excluded only the lexicon the administration published, not the engine's built-in
-- vocabulary (private.reserved_words(), equal to ScreenSampler.vocabulary()), so known words such as
-- «قبول», «دقائق», «صافي» and the reject button's «Reject» were offered as new; one wrong tap on
-- «قبول» beside «Reject» would have taught phones to press the reject button.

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
            select w word, bool_or(coalesce(n -> 'k' = 'true'::jsonb, false)) on_button, count(*) count, count(distinct s.ingested_by) drivers
            from public.screen_samples s, jsonb_array_elements(s.nodes) n,
                 regexp_split_to_table(coalesce(n ->> 't', ''), '\s+') w
            where s.received_at >= p_since and s.status = 'new'
              and w ~ '[A-Za-zء-ي]' and w !~ '^[اa]+$' and not (lower(w) = any (v_known)) and not (lower(w) = any (private.reserved_words()))
            group by 1
            -- k-anonymity: a word is a candidate only once three different drivers saw it.
            having count(distinct s.ingested_by) >= 3
            order by 4 desc, 3 desc limit 40) c), '[]'::jsonb));
end $$;
revoke all on function public.admin_learning_report(timestamptz) from public, anon;
grant execute on function public.admin_learning_report(timestamptz) to authenticated;
