-- Gemini 279 #133: the fleet's learning refuses by itself a word that made non-offer screens offers on independent
-- devices (shadow_fp, 0161), instead of leaving it waiting; the rest of learn_from_fleet is 0161's.
create or replace function private.learn_from_fleet() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_proposed int := 0; v_adopted int := 0; v_awaiting int := 0; v_expired int := 0; v_rejected int := 0;
    r record;
begin
    for r in select * from private.learning_candidates(now() - interval '14 days') c where c.drivers >= 3 or c.manual loop
        insert into public.lexicon_proposals (category, word, drivers, samples, confirmed_by_manual)
        values (r.category, r.word, r.drivers, r.samples, r.manual)
        on conflict (category, word) do update
            set drivers = greatest(public.lexicon_proposals.drivers, excluded.drivers),
                samples = greatest(public.lexicon_proposals.samples, excluded.samples),
                confirmed_by_manual = public.lexicon_proposals.confirmed_by_manual or excluded.confirmed_by_manual;
        if found then v_proposed := v_proposed + 1; end if;
    end loop;

    update public.lexicon_proposals p set shadow_hits = h.hits, shadow_drivers = h.drivers
    from (
        select proposal_id, sum(least(n, 3))::int hits, count(*)::int drivers
        from (select sl.proposal_id, private.autoheal_source(e.ingested_by) src, sum(e.event_count) n
              from public.offer_telemetry_events e
              join public.shadow_slots sl
                on sl.version = substring(e.detail from 'lv=([0-9]{1,6})')::int
               and sl.category = case substring(e.detail from 'c=([atc])') when 'a' then 'accept' when 't' then 'time' else 'currency' end
               and sl.idx = substring(e.detail from 'i=([0-9])')::int
              where e.stage = 'ACCEPT_LEARNED' and e.reason_code like 'shadow\_hit:%' and e.received_at > now() - interval '14 days'
                and e.detail ~ '^lv=[0-9]{1,6},c=[atc],i=[0-9]$' and private.autoheal_eligible(e.ingested_by)
              group by 1, 2) per_device
        group by 1) h
    where p.id = h.proposal_id;

    -- Drivers whose phone read a trip or non-offer screen as an offer with the word (audit 11 UPG-04).
    update public.lexicon_proposals p set shadow_fp = coalesce(h.drivers, 0)
    from (
        select sl.proposal_id, count(distinct private.autoheal_source(e.ingested_by))::int drivers
        from public.offer_telemetry_events e
        join public.shadow_slots sl
          on sl.version = substring(e.detail from 'lv=([0-9]{1,6})')::int
         and sl.category = case substring(e.detail from 'c=([atc])') when 'a' then 'accept' when 't' then 'time' else 'currency' end
         and sl.idx = substring(e.detail from 'i=([0-9])')::int
        where e.stage = 'ACCEPT_LEARNED' and e.reason_code like 'shadow\_fp:%' and e.received_at > now() - interval '14 days'
          and e.detail ~ '^lv=[0-9]{1,6},c=[atc],i=[0-9]$' and private.autoheal_eligible(e.ingested_by)
        group by 1) h
    where p.id = h.proposal_id;

    -- Gemini 279 #133: a word that made a non-offer screen an offer on min_drivers independent devices or more is refused
    -- by itself (the self-repair's own count of devices), not left waiting with its count beside it; one device's report
    -- still waits for the administration as before. The administration can approve it again (admin_decide_proposal).
    update public.lexicon_proposals set status = 'rejected', decided_at = now()
    where status in ('shadow', 'awaiting_approval')
      and shadow_fp >= coalesce((select min_drivers from private.autoheal_settings where id = 1), 2);
    get diagnostics v_rejected = row_count;
    if v_rejected > 0 then
        insert into public.audit_log (actor, action, target, detail)
        values (null, 'lexicon_rejected_fp', null, jsonb_build_object('count', v_rejected));
    end if;

    for r in select * from public.lexicon_proposals
             where status = 'shadow' and ((shadow_hits >= 5 and shadow_drivers >= 3) or (confirmed_by_manual and shadow_hits >= 2)) loop
        -- A word that made a non-offer screen an offer waits for the administration, whatever its hits.
        if r.category = 'accept' or r.shadow_fp > 0 or not (r.shadow_hits >= 5 and r.shadow_drivers >= 3) then
            update public.lexicon_proposals set status = 'awaiting_approval' where id = r.id;
            v_awaiting := v_awaiting + 1;
        else
            perform private.lexicon_change(r.category, r.word, true, null);
            update public.lexicon_proposals set status = 'adopted', decided_at = now() where id = r.id;
            v_adopted := v_adopted + 1;
        end if;
    end loop;

    update public.lexicon_proposals set status = 'expired', decided_at = now()
    where status = 'shadow' and created_at < now() - interval '30 days';
    get diagnostics v_expired = row_count;

    perform private.rebuild_shadow();
    return jsonb_build_object('proposed', v_proposed, 'adopted', v_adopted, 'awaiting_approval', v_awaiting, 'expired', v_expired,
                              'rejected_fp', v_rejected,
                              'shadow', private.shadow_lexicon_row());
end $$;
revoke all on function private.learn_from_fleet() from public, anon, authenticated;
