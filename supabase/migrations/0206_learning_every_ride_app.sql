-- Gemini 279 #133 (the rest of UPG-04): the fleet's learning for every ride app, a candidate search without a cross join,
-- and every word adopted through a policy the guard watches.
--  1. Bolt's and Petra's missed offers propose their accept words and accept-button ids (categories named by their policy
--     list, «bolt.accept_words» …). Their readers read the policy's lists, not the shared lexicon, so the phone tries them
--     there in the shadow (ShadowCheck.rideAppHits), reported as letters b, x, p, y.
--  2. A label inside the accept button is found by its parents (the sample's «p» index) and, in a sample without them (older
--     builds), by the few low wide buttons of that sample, never by comparing every pair of nodes; a node with no bounds or
--     parent is not in the button (it was taken as in it).
--  3. A proven or approved word is not written into the shared lexicon: it goes into a policy candidate (the active body with
--     the word added to its list), served to every phone and promoted by the guard after its soak (0202), rolled back by it
--     on harm. A revert is the same with the word removed explicitly. Words adopted before stay in the shared lexicon, and
--     their revert still removes them there.

do $$
declare c record;
begin
    for c in select conname from pg_constraint where conrelid = 'public.lexicon_proposals'::regclass and contype = 'c' loop
        execute format('alter table public.lexicon_proposals drop constraint %I', c.conname);
    end loop;
    for c in select conname from pg_constraint where conrelid = 'public.shadow_slots'::regclass and contype = 'c' loop
        execute format('alter table public.shadow_slots drop constraint %I', c.conname);
    end loop;
end $$;

create or replace function private.learning_categories() returns text[]
language sql immutable as $$
    select array['accept', 'time', 'currency', 'bolt.accept_words', 'bolt.accept_ids', 'petra.accept_words', 'petra.accept_ids']
$$;
revoke all on function private.learning_categories() from public, anon, authenticated;

alter table public.lexicon_proposals add column if not exists policy_version integer;
alter table public.lexicon_proposals add column if not exists queued_status text;
alter table public.lexicon_proposals add column if not exists end_note text;
alter table public.lexicon_proposals add constraint lexicon_proposals_category_check
    check (category = any (private.learning_categories()));
alter table public.lexicon_proposals add constraint lexicon_proposals_word_check
    check (word = btrim(word) and case when category like '%\_ids' then word ~ '^[a-z0-9_]{2,32}$'
                                      else length(word) between 1 and 24 and word !~ '[0-9٠-٩,@]' end);
alter table public.lexicon_proposals add constraint lexicon_proposals_status_check
    check (status in ('shadow', 'adopted', 'awaiting_approval', 'approved', 'rejected', 'reverted', 'expired', 'queued', 'adopting'));
alter table public.lexicon_proposals add constraint lexicon_proposals_queued_check
    check (queued_status is null or queued_status in ('adopted', 'approved', 'reverted'));
alter table public.lexicon_proposals add constraint lexicon_proposals_end_note_check
    check (end_note is null or char_length(end_note) <= 200);
alter table public.shadow_slots add constraint shadow_slots_category_check
    check (category = any (private.learning_categories()));

-- The policy list a category's words go into.
create or replace function private.learning_list_key(p_category text) returns text
language sql immutable as $$
    select case p_category when 'accept' then 'jeeny.accept' when 'time' then 'jeeny.time_words' when 'currency' then 'jeeny.currency'
                           else p_category end
$$;
revoke all on function private.learning_list_key(text) from public, anon, authenticated;

-- The letter a phone reports a shadow word by (ShadowCheck: a t c for Jeeny's lexicon, b x p y for Bolt's and Petra's lists).
create or replace function private.learning_letter_category(p_letter text) returns text
language sql immutable as $$
    select case p_letter when 'a' then 'accept' when 't' then 'time' when 'c' then 'currency'
                         when 'b' then 'bolt.accept_words' when 'x' then 'bolt.accept_ids'
                         when 'p' then 'petra.accept_words' when 'y' then 'petra.accept_ids' end
$$;
revoke all on function private.learning_letter_category(text) from public, anon, authenticated;

-- Jeeny's three lists as before, and a ride app's list only while it has words (older phones ignore the keys).
create or replace function private.shadow_lexicon_row() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'version', coalesce((v ->> 'version')::int, 0),
        'accept', coalesce(v -> 'accept', '[]'::jsonb), 'time', coalesce(v -> 'time', '[]'::jsonb),
        'currency', coalesce(v -> 'currency', '[]'::jsonb))
        || coalesce((select jsonb_object_agg(k, v -> k) from unnest(private.learning_categories()) k
                     where k like '%.%' and jsonb_typeof(v -> k) = 'array' and jsonb_array_length(v -> k) > 0), '{}'::jsonb)
    from (select coalesce((select value from public.app_config where key = 'shadow_lexicon'), '{}'::jsonb) v) s
$$;
revoke all on function private.shadow_lexicon_row() from public, anon, authenticated;

create or replace function private.rebuild_shadow() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_old jsonb := private.shadow_lexicon_row(); v_new jsonb := '{}'::jsonb; v_list jsonb; v_version int; c text;
begin
    foreach c in array private.learning_categories() loop
        v_list := coalesce((select jsonb_agg(word order by drivers desc, id)
                            from (select * from public.lexicon_proposals where status = 'shadow' and category = c
                                  order by drivers desc, id limit 10) a), '[]'::jsonb);
        if c not like '%.%' or jsonb_array_length(v_list) > 0 then v_new := v_new || jsonb_build_object(c, v_list); end if;
    end loop;
    if v_new = (v_old - 'version') then return; end if;
    v_version := (v_old ->> 'version')::int + 1;
    insert into public.app_config (key, value, updated_at) values ('shadow_lexicon', v_new || jsonb_build_object('version', v_version), now())
    on conflict (key) do update set value = excluded.value, updated_at = now();
    foreach c in array private.learning_categories() loop
        continue when not v_new ? c;
        insert into public.shadow_slots (version, category, idx, proposal_id)
        select v_version, c, (w.ord - 1)::int, p.id
        from jsonb_array_elements_text(v_new -> c) with ordinality w(word, ord)
        join public.lexicon_proposals p on p.category = c and p.word = w.word;
    end loop;
end $$;
revoke all on function private.rebuild_shadow() from public, anon, authenticated;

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

-- Publishes the queued words: each word in flight follows its policy, and when no candidate is out, every queued word (20 at
-- most) goes into one candidate built on the active policy. The guard soaks and promotes it (0202) or rolls it back.
create or replace function private.learning_publish() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v public.lexicon_proposals;
    a public.engine_policies;
    c public.engine_policies;
    v_body jsonb; v_lists jsonb; v_key text; v_add jsonb; v_rem jsonb; v_new int; v_errors text[]; v_ids bigint[] := '{}'; v_words jsonb := '[]'::jsonb;
begin
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    for v in select * from public.lexicon_proposals where status = 'adopting' order by id for update loop
        select * into c from public.engine_policies where version = v.policy_version;
        if c.version is not null and (c.status = 'active' or (c.status = 'retired' and c.end_reason like 'replaced:%')) then
            update public.lexicon_proposals set status = v.queued_status, queued_status = null, decided_at = coalesce(decided_at, now())
            where id = v.id;
        elsif c.version is null or c.status in ('retired', 'rolled_back') then
            -- The guard or an administrator ended it: an added word is not live, a removed one still is.
            update public.lexicon_proposals
            set status = case when v.queued_status = 'reverted' then 'approved' else 'rejected' end, queued_status = null,
                end_note = left('policy_ended:' || coalesce(c.end_reason, 'missing'), 200)
            where id = v.id;
        end if;
    end loop;
    if not exists (select 1 from public.lexicon_proposals where status = 'queued') then return 'idle'; end if;
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout')) then return 'busy'; end if;
    select * into a from public.engine_policies where status = 'active';
    v_body := coalesce(a.body, '{"schema": 1}'::jsonb);
    v_lists := case when jsonb_typeof(v_body -> 'lists') = 'object' then v_body -> 'lists' else '{}'::jsonb end;
    for v in select * from public.lexicon_proposals where status = 'queued' order by decided_at nulls last, id limit 20 for update loop
        v_key := private.learning_list_key(v.category);
        v_add := case when jsonb_typeof(v_lists #> array[v_key, 'add']) = 'array' then v_lists #> array[v_key, 'add'] else '[]'::jsonb end;
        v_rem := case when jsonb_typeof(v_lists #> array[v_key, 'remove']) = 'array' then v_lists #> array[v_key, 'remove'] else '[]'::jsonb end;
        if v.queued_status = 'reverted' then
            -- Removed explicitly, so the guard reads it as the intended change it is, not a word the draft dropped.
            v_add := coalesce((select jsonb_agg(x) from jsonb_array_elements(v_add) x where lower(x #>> '{}') <> lower(v.word)), '[]'::jsonb);
            if not exists (select 1 from jsonb_array_elements_text(v_rem) x where lower(x) = lower(v.word)) then v_rem := v_rem || to_jsonb(v.word); end if;
        else
            v_rem := coalesce((select jsonb_agg(x) from jsonb_array_elements(v_rem) x where lower(x #>> '{}') <> lower(v.word)), '[]'::jsonb);
            if not exists (select 1 from jsonb_array_elements_text(v_add) x where lower(x) = lower(v.word)) then v_add := v_add || to_jsonb(v.word); end if;
        end if;
        v_lists := v_lists || jsonb_build_object(v_key, jsonb_build_object('add', v_add, 'remove', v_rem));
        v_ids := v_ids || v.id;
        v_words := v_words || jsonb_build_object('category', v.category, 'word', v.word, 'op', v.queued_status);
    end loop;
    v_body := v_body || jsonb_build_object('lists', v_lists);
    if a.version is not null and v_body = a.body then
        update public.lexicon_proposals set status = queued_status, queued_status = null, policy_version = a.version where id = any (v_ids);
        return 'already_live';
    end if;
    v_errors := private.engine_policy_errors(v_body);
    if cardinality(v_errors) > 0 then
        update public.lexicon_proposals set status = 'awaiting_approval', queued_status = null,
                                            end_note = left('policy_invalid:' || array_to_string(v_errors, ','), 200)
        where id = any (v_ids);
        return 'invalid:' || array_to_string(v_errors, ',');
    end if;
    insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
    values (v_body, left('learning: ' || (select string_agg(x ->> 'word', ', ') from jsonb_array_elements(v_words) x), 300),
            'rollout', 100, now(), a.min_app_code)
    returning version into v_new;
    update public.lexicon_proposals set status = 'adopting', policy_version = v_new where id = any (v_ids);
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'learning_publish', v_new::text, jsonb_build_object('words', v_words, 'base', a.version));
    perform private.engine_policy_announce();
    return 'published:' || v_new;
end $$;
revoke all on function private.learning_publish() from public, anon, authenticated;

-- 0205's learning, with every ride app's shadow letters, and a proven word queued for a guarded policy.
create or replace function private.learn_from_fleet() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_proposed int := 0; v_adopted int := 0; v_awaiting int := 0; v_expired int := 0; v_rejected int := 0; v_publish text;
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
               and sl.category = private.learning_letter_category(substring(e.detail from 'c=([atcbxpy])'))
               and sl.idx = substring(e.detail from 'i=([0-9])')::int
              where e.stage = 'ACCEPT_LEARNED' and e.reason_code like 'shadow\_hit:%' and e.received_at > now() - interval '14 days'
                and e.detail ~ '^lv=[0-9]{1,6},c=[atcbxpy],i=[0-9]$' and private.autoheal_eligible(e.ingested_by)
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
         and sl.category = private.learning_letter_category(substring(e.detail from 'c=([atcbxpy])'))
         and sl.idx = substring(e.detail from 'i=([0-9])')::int
        where e.stage = 'ACCEPT_LEARNED' and e.reason_code like 'shadow\_fp:%' and e.received_at > now() - interval '14 days'
          and e.detail ~ '^lv=[0-9]{1,6},c=[atcbxpy],i=[0-9]$' and private.autoheal_eligible(e.ingested_by)
        group by 1) h
    where p.id = h.proposal_id;

    -- A word that made a non-offer screen an offer on min_drivers independent devices is refused by itself (0205).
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
        -- Accept words and ids of every ride app, and a word that made a non-offer screen an offer, wait for the administration.
        if r.category not in ('time', 'currency') or r.shadow_fp > 0 or not (r.shadow_hits >= 5 and r.shadow_drivers >= 3) then
            update public.lexicon_proposals set status = 'awaiting_approval' where id = r.id;
            v_awaiting := v_awaiting + 1;
        else
            update public.lexicon_proposals set status = 'queued', queued_status = 'adopted', decided_at = now() where id = r.id;
            v_adopted := v_adopted + 1;
        end if;
    end loop;

    update public.lexicon_proposals set status = 'expired', decided_at = now()
    where status = 'shadow' and created_at < now() - interval '30 days';
    get diagnostics v_expired = row_count;

    perform private.rebuild_shadow();
    v_publish := private.learning_publish();
    return jsonb_build_object('proposed', v_proposed, 'adopted', v_adopted, 'awaiting_approval', v_awaiting, 'expired', v_expired,
                              'rejected_fp', v_rejected, 'publish', v_publish,
                              'shadow', private.shadow_lexicon_row());
end $$;
revoke all on function private.learn_from_fleet() from public, anon, authenticated;

-- The administration's decision goes the same way: an approval or a revert is queued for a guarded policy. A word adopted
-- into the shared lexicon before (no policy) is still removed from it there.
create or replace function public.admin_decide_proposal(p_id bigint, p_decision text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v public.lexicon_proposals;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    select * into v from public.lexicon_proposals where id = p_id for update;
    if not found then raise exception 'not_found' using errcode = 'P0002'; end if;
    if p_decision = 'approve' and v.status in ('shadow', 'awaiting_approval', 'rejected', 'expired', 'reverted') then
        update public.lexicon_proposals set status = 'queued', queued_status = 'approved', end_note = null,
                                            decided_at = now(), decided_by = auth.uid() where id = p_id;
    elsif p_decision = 'reject' and v.status in ('shadow', 'awaiting_approval', 'queued') then
        update public.lexicon_proposals set status = 'rejected', queued_status = null, decided_at = now(), decided_by = auth.uid() where id = p_id;
    elsif p_decision = 'revert' and v.status in ('adopted', 'approved') and v.policy_version is null then
        perform private.lexicon_change(v.category, v.word, false, auth.uid());
        update public.lexicon_proposals set status = 'reverted', decided_at = now(), decided_by = auth.uid() where id = p_id;
    elsif p_decision = 'revert' and v.status in ('adopted', 'approved') then
        update public.lexicon_proposals set status = 'queued', queued_status = 'reverted', decided_at = now(), decided_by = auth.uid() where id = p_id;
    else
        raise exception 'invalid_decision' using errcode = '22023';
    end if;
    -- Audited by the table's own trigger (0091).
    perform private.rebuild_shadow();
    perform private.learning_publish();
    return (select to_jsonb(p) from public.lexicon_proposals p where id = p_id);
end $$;
revoke all on function public.admin_decide_proposal(bigint, text) from public, anon;
grant execute on function public.admin_decide_proposal(bigint, text) to authenticated;
