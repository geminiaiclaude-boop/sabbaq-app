-- 0023: learning from offers the driver accepted by hand after Sabbaq missed them (2026-11-02).
--
-- When the ride app moves to a trip that Sabbaq did not tap, right after an offer Sabbaq read only
-- in part, the phone sends that offer's redacted screen as "manual_<miss>" (manual_no_minutes,
-- manual_no_price, manual_no_accept). That is proof the screen was a real offer, so one driver is
-- enough to propose its new word, where a plain miss needs three. Because the evidence comes from
-- fewer drivers, such a word is never adopted automatically: after two shadow reads it waits for
-- the administration, whatever its category.

alter table public.lexicon_proposals add column if not exists confirmed_by_manual boolean not null default false;

create or replace function private.learn_from_fleet() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_reserved text[] := private.reserved_words();
    v_live text[];
    v_proposed int := 0; v_adopted int := 0; v_awaiting int := 0; v_expired int := 0;
    r record;
begin
    select coalesce(array_agg(lower(w)), '{}') into v_live from (
        select jsonb_array_elements_text(l -> k) w from (select private.shared_lexicon_row() l) s, unnest(array['accept', 'time', 'currency', 'noise']) k) x;

    -- 1. Proposals from the samples of the last 14 days: three drivers saw the word, or one driver
    --    accepted its offer by hand ("manual_" samples).
    for r in
        with toks as (
            select s.ingested_by, regexp_replace(s.reason, '^manual_', 'miss_') reason, s.reason like 'manual\_%' manual,
                   btrim(n ->> 't') t, coalesce(n ->> 'c', '') c,
                   coalesce(n -> 'k' = 'true'::jsonb, false) k, coalesce(n -> 'e' = 'true'::jsonb, true) e
            from public.screen_samples s join public.drivers dr on dr.id = s.ingested_by, jsonb_array_elements(s.nodes) n
            where s.received_at > now() - interval '14 days' and s.provider = 'jeeny' and n ? 't'
              and dr.status = 'active' and private.plan_state(dr.trial_until, dr.pro_until) in ('subscribed', 'trial')),
        cand as (
            select 'time' category,
                   coalesce(substring(t from '^[0-9]{1,3}\s*([^\s0-9]{2,24})$'), substring(t from '^([^\s0-9]{2,24})\s*[0-9]{1,3}$')) word,
                   ingested_by, manual
            from toks where reason = 'miss_no_minutes'
            union all
            select 'currency',
                   coalesce(substring(t from '^[0-9]+[.,][0-9]{1,2}\s*([^\s0-9.,]{1,12})$'), substring(t from '^([^\s0-9.,]{1,12})\s*[0-9]+[.,][0-9]{1,2}$')),
                   ingested_by, manual
            from toks where reason = 'miss_no_price'
            union all
            select 'accept', t, ingested_by, manual
            from toks where reason = 'miss_no_accept' and k and e and c ~ '(Button|Chip)$' and t !~ '[0-9٠-٩]'
              and length(t) <= 24 and array_length(regexp_split_to_array(t, '\s+'), 1) <= 3)
        select category, word, count(*)::int samples, count(distinct ingested_by)::int drivers, bool_or(manual) manual
        from cand
        where word is not null and word ~ '[A-Za-zء-ي]' and word !~ '^[اa ]+$' and word !~ '[0-9٠-٩,@]'
          and not (lower(word) = any (v_live))
          and not exists (select 1 from unnest(regexp_split_to_array(lower(word), '\s+')) p where p = any (v_reserved))
        group by 1, 2
        having count(distinct ingested_by) >= 3 or bool_or(manual)
    loop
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
revoke all on function private.learn_from_fleet() from public, anon, authenticated;

-- The administration sees which proposals come from an offer a driver accepted by hand.
create or replace function public.admin_lexicon_proposals() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return coalesce((select jsonb_agg(p order by p.status = 'awaiting_approval' desc, p.status = 'shadow' desc, p.shadow_hits desc, p.drivers desc) from (
        select id, category, word, status, drivers, samples, shadow_hits, shadow_drivers, confirmed_by_manual, created_at, decided_at
        from public.lexicon_proposals
        where status in ('shadow', 'awaiting_approval', 'adopted', 'approved') or decided_at > now() - interval '30 days'
        limit 100) p), '[]'::jsonb);
end $$;
revoke all on function public.admin_lexicon_proposals() from public, anon;
grant execute on function public.admin_lexicon_proposals() to authenticated;
