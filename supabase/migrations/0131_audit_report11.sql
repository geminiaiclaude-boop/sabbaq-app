-- Audit report 11 (2026-11-26): the self-repair, the fleet's learning and the timing tune, each on what the phones and
-- the code really do.

-- UPG-05: one driver's share is scaled as a whole, never field by field. Capping taps and confirmations apart turned one
-- driver's 15 confirmed of 40 taps (37%) into 15 of 15 (100%); the same held for failed reads against offers.
create or replace function private.autoheal_weight(p_cap numeric, variadic p_counts numeric[]) returns numeric
language sql immutable set search_path = pg_catalog as $$
    select case when coalesce((select max(c) from unnest(p_counts) c), 0) <= p_cap then 1.0
                else p_cap / (select max(c) from unnest(p_counts) c) end
$$;
revoke all on function private.autoheal_weight(numeric, numeric[]) from public, anon, authenticated;

-- UPG-01: a repair of a version the built-in reader no longer reads is judged by the offers it reads where the built-in
-- reader read none (the phone's «recover», this build on): such a repair «differed» on every screen, and a correct one
-- was dropped after a day. A profile that reads an offer on a trip or non-offer screen reports «differ:fp» and counts
-- against it like any disagreement. 0114's job otherwise, with the scaled shares above and the worst version first.
create or replace function private.autoheal_job() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    c public.engine_policies;
    v_provider text; v_version text; v_id text; v_agree bigint; v_differ bigint; v_recover bigint; v_taps bigint; v_conf bigint;
    v_agree_drivers bigint; v_recover_drivers bigint; v_conf_drivers bigint;
    v_body jsonb; v_new integer; r record;
begin
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    select * into s from private.autoheal_settings where id = 1;
    if not coalesce(s.enabled, false) then return 'off'; end if;

    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if found then
        if c.note not like 'autoheal%' then return 'admin_candidate'; end if;
        v_provider := split_part(split_part(c.note, ' ', 1), ':', 2);
        v_version := split_part(split_part(c.note, ' ', 1), ':', 3);
        v_id := private.autoheal_id(v_provider, v_version);
        if c.note like 'autoheal:%' then
            -- Agreement and recovery are one count, each device's share capped once over both, and the drivers are the
            -- devices that sent either (a device could otherwise fill both caps, and two devices pass as two each).
            select coalesce(sum(least(n, s.per_driver_cap)), 0), count(*), coalesce(sum(least(coalesce(rec, 0), s.per_driver_cap)), 0)
              into v_agree, v_agree_drivers, v_recover
            from (select private.autoheal_source(ingested_by) src, sum(event_count) n,
                         sum(event_count) filter (where reason_code = 'pf:recover:' || v_id) rec
                  from public.offer_telemetry_events
                  where received_at >= c.rollout_at and stage = 'ACCEPT_LEARNED' and config_version = 'ep' || c.version
                    and reason_code in ('pf:agree:' || v_id, 'pf:recover:' || v_id) and private.autoheal_eligible(ingested_by)
                  group by 1) per;
            select total into v_differ from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'ACCEPT_LEARNED', 'pf:differ:' || v_id);
            -- An offer read on a trip or non-offer screen by two devices stops the promotion whatever else agrees: the
            -- profile would tap a screen that is no offer.
            if v_agree_drivers >= s.min_drivers and v_agree + v_differ >= s.shadow_min_reads
               and v_agree * 100 >= s.shadow_agree_pct * (v_agree + v_differ)
               and not exists (select 1 from (select private.autoheal_source(ingested_by) src from public.offer_telemetry_events
                                              where received_at >= c.rollout_at and stage = 'ACCEPT_LEARNED' and config_version = 'ep' || c.version
                                                and reason_code = 'pf:differ:' || v_id and detail = 'f=fp' and private.autoheal_eligible(ingested_by)
                                              group by 1) fp having count(*) >= s.min_drivers) then
                v_body := jsonb_set(c.body, '{profiles}', (select jsonb_agg(case when x ->> 'id' = v_id then x || '{"mode":"live"}'::jsonb else x end)
                                                          from jsonb_array_elements(c.body -> 'profiles') x));
                update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'autoheal:to_live' where version = c.version;
                insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
                values (v_body, left('autoheal-live:' || v_provider || ':' || v_version, 300), 'rollout', 100, now(), c.min_app_code)
                returning version into v_new;
                insert into private.autoheal_log (provider, version, stage, policy, detail)
                values (v_provider, v_version, 'live', v_new, format('agree %s (recovered %s) of %s', v_agree, v_recover, v_agree + v_differ));
                perform private.engine_policy_announce();
                perform private.autoheal_notify('المحرك فعّل ملف الشاشة الجديد',
                    format('قرأ ملف %s العروض في %s من %s قراءة (منها %s لم يقرأها القارئ المدمج)، فصار يقبل به على الجوالات. الحارس يتراجع وحده إن ساء الأداء.',
                           v_id, v_agree, v_agree + v_differ, v_recover));
                return 'to_live';
            end if;
            if c.rollout_at < now() - interval '24 hours' then
                perform private.engine_policy_end(c.version, 'autoheal:shadow_disagrees', null);
                insert into private.autoheal_log (provider, version, stage, policy, detail)
                values (v_provider, v_version, 'dropped', c.version, format('agree %s (recovered %s) of %s in 24h', v_agree, v_recover, v_agree + v_differ));
                perform private.autoheal_notify('المحرك ألغى ملف شاشة لم يثبت',
                    format('ملف %s لم يقرأ العروض بما يكفي خلال 24 ساعة، فأُلغي. أرسل للمطوّر إن استمرت المشكلة.', v_id), 'warning');
                return 'dropped';
            end if;
            return 'shadow_waiting';
        end if;
        select total into v_taps from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'CLICK_RESULT', '%', v_provider, v_version, 'not\_dispatched%');
        select total, drivers into v_conf, v_conf_drivers from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'CONFIRMATION_CONFIRMED', '%', v_provider, v_version);
        if v_conf_drivers >= s.min_drivers and v_taps >= s.live_min_taps and v_conf * 100 >= s.live_confirm_pct * v_taps then
            update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || c.version where status = 'active';
            update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100 where version = c.version;
            insert into private.autoheal_log (provider, version, stage, policy, detail) values (v_provider, v_version, 'approved', c.version, format('confirmed %s of %s', v_conf, v_taps));
            insert into public.audit_log (actor, action, target, detail) values (null, 'engine_policy_promote', c.version::text, '{"by":"autoheal"}'::jsonb);
            perform private.engine_policy_announce();
            perform private.autoheal_notify('المحرك اعتمد إصلاح نسخة تطبيق الرحلات',
                format('تأكد %s من %s نقرة على %s %s بالملف الجديد، فاعتُمد لكل الجوالات.', v_conf, v_taps, v_provider, v_version));
            return 'approved';
        end if;
        if c.rollout_at < now() - interval '48 hours' then
            perform private.engine_policy_end(c.version, 'autoheal:live_unproven', null);
            insert into private.autoheal_log (provider, version, stage, policy, detail) values (v_provider, v_version, 'dropped', c.version, format('confirmed %s of %s in 48h', v_conf, v_taps));
            return 'dropped';
        end if;
        return 'live_waiting';
    end if;

    for r in
        select provider, version, round(sum(taps * w)) taps, round(sum(confirmed * w)) confirmed,
               round(sum(misses * w2)) misses, round(sum(offers * w2)) offers, count(*) drivers
        from (select provider, version, taps, confirmed, misses, offers,
                     private.autoheal_weight(s.per_driver_cap, taps, confirmed) w,
                     private.autoheal_weight(s.per_driver_cap, misses, offers) w2
              from (select provider, version, src, taps, confirmed, private.misses_per_offer(misses, frames, offers) misses, offers
                    from (select provider, target_app_version version, private.autoheal_source(ingested_by) src,
                                 coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                                 coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                                 coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0) misses,
                                 coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0) frames,
                                 coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers
                          from public.offer_telemetry_events
                          where received_at > now() - interval '6 hours' and provider in ('jeeny', 'bolt', 'petra')
                            and target_app_version ~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' and private.autoheal_eligible(ingested_by)
                            and coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
                          group by 1, 2, 3) raw) per_source) weighted
        group by 1, 2
        -- The most harm first: the failed reads and the taps that did not confirm (a version that reads nothing has no
        -- taps at all, and came last).
        order by sum(misses * w2) + greatest(sum(taps * w) - sum(confirmed * w), 0) desc
    loop
        if r.drivers < s.min_drivers then continue; end if;
        if not ((r.taps >= s.min_taps and r.confirmed * 100 < s.max_confirm_pct * r.taps)
                or (r.misses >= s.min_misses and r.offers * 4 < r.misses)) then continue; end if;
        if exists (select 1 from private.autoheal_log l where l.provider = r.provider and l.version = r.version
                   and l.stage <> 'notif_waiting'
                   and ((l.stage in ('waiting', 'shadow', 'live', 'approved', 'dropped', 'invalid') and l.at > now() - interval '24 hours')
                        or l.at > now() - interval '3 hours')) then continue; end if;
        if s.writer = 'edge' then
            insert into private.autoheal_log (provider, version, stage, detail)
            values (r.provider, r.version, 'requested', format('taps %s confirmed %s misses %s offers %s', r.taps, r.confirmed, r.misses, r.offers));
            perform private.autoheal_kick(r.provider, r.version);
            return 'requested:' || r.provider || ':' || r.version;
        end if;
        insert into private.autoheal_log (provider, version, stage, detail)
        values (r.provider, r.version, 'waiting', format('taps %s confirmed %s misses %s offers %s', r.taps, r.confirmed, r.misses, r.offers));
        perform private.autoheal_notify('نسخة تطبيق رحلات تحتاج إصلاحًا',
            format('%s %s: %s نقرة تأكد منها %s، و%s قراءة فاشلة. افتح «الإحصائيات» ← «إصلاح المحرك الذاتي» وانسخ الطلب إلى Claude Code.',
                   r.provider, r.version, r.taps, r.confirmed, r.misses), 'warning');
        return 'waiting:' || r.provider || ':' || r.version;
    end loop;
    return 'healthy';
end $$;
revoke all on function private.autoheal_job() from public, anon, authenticated;

-- UPG-05: 0101's notification watch with one driver's share scaled as a whole too.
create or replace function private.autoheal_notification_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    r record;
    v_kind text;
begin
    select * into s from private.autoheal_settings where id = 1;
    if not coalesce(s.enabled, false) then return 'off'; end if;
    for r in
        select version, round(sum(offers * w)) offers, round(sum(misses * w)) misses,
               round(sum(sent * w2)) sent, round(sum(confirmed * w2)) confirmed, count(*) drivers
        from (select version, offers, misses, sent, confirmed,
                     private.autoheal_weight(s.per_driver_cap, offers, misses) w,
                     private.autoheal_weight(s.per_driver_cap, sent, confirmed) w2
              from (select target_app_version version, private.autoheal_source(ingested_by) src,
                           coalesce(sum(event_count) filter (where stage = 'ACCEPT_LEARNED' and reason_code = 'notif_offer'), 0) offers,
                           coalesce(sum(event_count) filter (where stage = 'ACCEPT_LEARNED' and reason_code like 'notif\_miss:%'), 0) misses,
                           coalesce(sum(event_count) filter (where stage = 'ACCEPT_DISPATCHED' and reason_code in ('notif_accept', 'notif_accept_failed')), 0) sent,
                           coalesce(sum(event_count) filter (where stage = 'ACCEPT_LEARNED' and reason_code = 'notif_confirmed'), 0) confirmed
                    from public.offer_telemetry_events
                    where received_at > now() - interval '6 hours' and provider = 'jeeny'
                      and target_app_version ~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' and private.autoheal_eligible(ingested_by)
                      and coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
                    group by 1, 2) per_source) weighted
        group by 1
        order by sum(misses * w) + greatest(sum(sent * w2) - sum(confirmed * w2), 0) desc
    loop
        if r.drivers < s.min_drivers then continue; end if;
        v_kind := case
            when r.misses >= s.min_misses and r.offers * 4 < r.misses then 'read'
            when r.sent >= s.min_taps and r.confirmed * 100 < s.max_confirm_pct * r.sent then 'accept'
        end;
        if v_kind is null then continue; end if;
        if exists (select 1 from private.autoheal_log l where l.provider = 'jeeny' and l.version = r.version
                   and l.stage = 'notif_waiting' and l.at > now() - interval '24 hours') then continue; end if;
        insert into private.autoheal_log (provider, version, stage, detail)
        values ('jeeny', r.version, 'notif_waiting',
                format('notif_%s offers %s misses %s sent %s confirmed %s', v_kind, r.offers, r.misses, r.sent, r.confirmed));
        if v_kind = 'read' then
            perform private.autoheal_notify('إشعارات عروض جيني لا تُقرأ',
                format('جيني %s: %s إشعار عرض لم يُقرأ مقابل %s قُرئ. التعلم يقترح كلماته من عيّناتها؛ افتح «الإحصائيات» ← «إصلاح المحرك الذاتي» وانسخ الطلب إلى Claude Code.',
                       r.version, r.misses, r.offers), 'warning');
        else
            perform private.autoheal_notify('القبول من إشعار جيني لا يتأكد',
                format('جيني %s: %s قبول من الإشعار تأكد منها %s فقط. انسخ الطلب إلى Claude Code، أو أطفئ «القبول من إشعار العرض» في «المحرك عن بعد».',
                       r.version, r.sent, r.confirmed), 'warning');
        end if;
        return 'notif_waiting:' || r.version;
    end loop;
    return 'healthy';
end $$;
revoke all on function private.autoheal_notification_watch() from public, anon, authenticated;

-- UPG-02: a self-repair reaches every phone that reads screen profiles (schema 5 on), not only the newest builds. The
-- repair is written on the active policy, whose schema may be newer than a phone reads; such a phone was served the
-- newest policy it reads instead, and the repair of its broken ride-app version never reached it. Now that phone gets
-- that policy with the repair's profiles added, under the repair's version (its reads count for it), when the result
-- passes the same checks (private.engine_policy_errors) at the phone's schema; otherwise as before.
create or replace function private.engine_policy_with_repairs(p_policy public.engine_policies, p_app_code integer, p_schema integer)
returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare b public.engine_policies; v_repairs jsonb; v_body jsonb;
begin
    if coalesce(p_schema, 1) < 5 then return null; end if;
    select coalesce(jsonb_agg(x), '[]'::jsonb) into v_repairs
    from jsonb_array_elements(case when jsonb_typeof(p_policy.body -> 'profiles') = 'array' then p_policy.body -> 'profiles' else '[]'::jsonb end) x
    where x ->> 'id' like 'ah\_%';
    if jsonb_array_length(v_repairs) = 0 then return null; end if;
    select * into b from public.engine_policies
    where status in ('active', 'retired')
      and (min_app_code is null or coalesce(p_app_code, 0) >= min_app_code)
      and coalesce((body ->> 'schema')::int, 1) <= p_schema
    order by (status = 'active') desc, version desc limit 1;
    v_body := coalesce(b.body, '{}'::jsonb);
    v_body := v_body || jsonb_build_object(
        'schema', greatest(coalesce((v_body ->> 'schema')::int, 1), 5),
        'profiles', coalesce((select jsonb_agg(x) from jsonb_array_elements(
                                 case when jsonb_typeof(v_body -> 'profiles') = 'array' then v_body -> 'profiles' else '[]'::jsonb end) x
                             where not exists (select 1 from jsonb_array_elements(v_repairs) r where r ->> 'id' = x ->> 'id')), '[]'::jsonb)
                    || v_repairs);
    if (v_body ->> 'schema')::int > p_schema or cardinality(private.engine_policy_errors(v_body)) > 0 then return null; end if;
    return v_body;
end $$;
revoke all on function private.engine_policy_with_repairs(public.engine_policies, integer, integer) from public, anon, authenticated;

create or replace function public.engine_policy(p_app_code integer default null, p_schema integer default 1) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); c public.engine_policies; a public.engine_policies; v_body jsonb;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('version', 0); end if;
    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if found and (c.min_app_code is null or coalesce(p_app_code, 0) >= c.min_app_code) and private.engine_policy_serves(c, v_uid) then
        if coalesce((c.body ->> 'schema')::int, 1) <= coalesce(p_schema, 1) then
            return jsonb_build_object('version', c.version, 'body', c.body, 'role', 'candidate');
        end if;
        -- A self-repair a phone of an older schema can still read (UPG-02).
        if c.note like 'autoheal%' then
            v_body := private.engine_policy_with_repairs(c, p_app_code, p_schema);
            if v_body is not null then return jsonb_build_object('version', c.version, 'body', v_body, 'role', 'candidate'); end if;
        end if;
    end if;
    select * into a from public.engine_policies where status = 'active'
      and (min_app_code is null or coalesce(p_app_code, 0) >= min_app_code);
    -- The active policy carries an approved repair the phone's own schema line lacks (UPG-02).
    if found and coalesce((a.body ->> 'schema')::int, 1) > coalesce(p_schema, 1) then
        v_body := private.engine_policy_with_repairs(a, p_app_code, p_schema);
        if v_body is not null then return jsonb_build_object('version', a.version, 'body', v_body, 'role', 'active'); end if;
    end if;
    select * into a from public.engine_policies
    where status in ('active', 'retired')
      and (min_app_code is null or coalesce(p_app_code, 0) >= min_app_code)
      and coalesce((body ->> 'schema')::int, 1) <= coalesce(p_schema, 1)
    order by (status = 'active') desc, version desc limit 1;
    if found then
        return jsonb_build_object('version', a.version, 'body', a.body, 'role', 'active');
    end if;
    return jsonb_build_object('version', 0);
end $$;
revoke all on function public.engine_policy(integer, integer) from public, anon;
grant execute on function public.engine_policy(integer, integer) to authenticated;

-- UPG-04: what the fleet teaches counts eligible drivers by their device (private.autoheal_eligible, autoheal_source):
-- three new trial accounts, or three accounts on one phone, could propose and then adopt a time or fare word for every
-- phone, the shadow hits being the phones' own reports. And a whole fare («25 ريال») and a unit with more after it
-- («يبعد 4 دقايق · 1.2 كم») are read as the words they hold.
create or replace function private.learning_candidates(p_since timestamptz)
returns table (category text, word text, samples int, drivers int, manual boolean)
language sql stable security definer set search_path = pg_catalog, public as $$
    with s as (
        select s.id, private.autoheal_source(s.ingested_by) ingested_by, r.reason, s.reason like 'manual\_%' manual, s.nodes,
               (select max(private.bound_int(n, 3)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') h,
               (select max(private.bound_int(n, 2)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') w
        from public.screen_samples s
        cross join lateral unnest(case when s.reason = 'notif_no_data' then array['miss_no_minutes', 'miss_no_price']
                                       else array[regexp_replace(s.reason, '^(manual|notif)_', 'miss_')] end) r(reason)
        where s.received_at > p_since and s.provider = 'jeeny'
          and (s.reason like 'miss\_%' or s.reason like 'manual\_%' or s.reason like 'notif\_%')
          and private.autoheal_eligible(s.ingested_by)),
    toks as (
        select s.ingested_by, s.reason, s.manual, btrim(n ->> 't') t, coalesce(n ->> 'c', '') c,
               coalesce(n -> 'k' = 'true'::jsonb, false) k, coalesce(n -> 'e' = 'true'::jsonb, true) e,
               case when jsonb_typeof(n -> 'b') = 'array' and s.h > 0 then exists (
                   select 1 from jsonb_array_elements(s.nodes) p
                   where p -> 'k' = 'true'::jsonb and jsonb_typeof(p -> 'b') = 'array'
                     and private.bound_int(p, 1) >= s.h * 0.6 and private.bound_int(p, 2) - private.bound_int(p, 0) >= s.w * 0.5
                     and private.bound_int(p, 0) <= private.bound_int(n, 0) and private.bound_int(p, 1) <= private.bound_int(n, 1)
                     and private.bound_int(p, 2) >= private.bound_int(n, 2) and private.bound_int(p, 3) >= private.bound_int(n, 3)) end low
        from s, jsonb_array_elements(s.nodes) n
        where n ? 't'),
    cand as (
        -- A unit follows its number, alone or before a separator and more: «5 دقايق», «12mnt», «4 دقايق · 1.2 كم».
        select 'time' category, substring(t from '(?:^|\s)[0-9]{1,3}\s*([^\s0-9·|,،]{2,24})(?:\s*[·|,،].*)?$') word, ingested_by, manual
        from toks where reason = 'miss_no_minutes'
        union all
        -- A fare with or without its decimals: «25.50 ر.س», «25 ريال», «JOD 18».
        select 'currency',
               coalesce(substring(t from '^[0-9]+(?:[.,][0-9]{1,3})?\s*([^\s0-9.,]{1,12})$'), substring(t from '^([^\s0-9.,]{1,12})\s*[0-9]+(?:[.,][0-9]{1,3})?$')),
               ingested_by, manual
        from toks where reason = 'miss_no_price'
        union all
        select 'accept', t, ingested_by, manual
        from toks where reason = 'miss_no_accept' and e and (c ~ '(Button|Chip)$' or (c ~ 'TextView$' and coalesce(low, true)))
          and t !~ '[0-9٠-٩،,]' and length(t) <= 24 and array_length(regexp_split_to_array(t, '\s+'), 1) <= 3)
    select category, word, count(*)::int, count(distinct ingested_by)::int, bool_or(manual)
    from cand
    where word is not null and word ~ '[A-Za-zء-ي]' and word !~ '[0-9٠-٩,@]'
      and not private.learning_noise(word)
      and not exists (select 1 from unnest(regexp_split_to_array(lower(word), '\s+')) p where p = any (private.reserved_words()))
      and not exists (select 1 from (select private.shared_lexicon_row() l) x, unnest(array['accept', 'time', 'currency', 'noise']) k,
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

-- UPG-04: 0087's learning with the shadow hits counted the same way (eligible drivers, one count per device).
create or replace function private.learn_from_fleet() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_proposed int := 0; v_adopted int := 0; v_awaiting int := 0; v_expired int := 0;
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

    update public.lexicon_proposals set status = 'expired', decided_at = now()
    where status = 'shadow' and created_at < now() - interval '30 days';
    get diagnostics v_expired = row_count;

    perform private.rebuild_shadow();
    return jsonb_build_object('proposed', v_proposed, 'adopted', v_adopted, 'awaiting_approval', v_awaiting, 'expired', v_expired,
                              'shadow', private.shadow_lexicon_row());
end $$;
revoke all on function private.learn_from_fleet() from public, anon, authenticated;

-- UPG-07: a changed shared list reaches the phones with the push (their sync now asks for the words too); it waited for
-- the six-hour refresh.
create or replace function private.lexicon_change(p_category text, p_word text, p_add boolean, p_actor uuid) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb := private.shared_lexicon_row(); v_list jsonb;
begin
    v_list := coalesce(v_row -> p_category, '[]'::jsonb);
    if p_add then
        if v_list @> to_jsonb(array[p_word]) or jsonb_array_length(v_list) >= 30 then return; end if;
        v_list := v_list || to_jsonb(array[p_word]);
    else
        if not (v_list @> to_jsonb(array[p_word])) then return; end if;
        v_list := coalesce((select jsonb_agg(x) from jsonb_array_elements(v_list) x where x <> to_jsonb(p_word)), '[]'::jsonb);
    end if;
    insert into public.app_config (key, value, updated_at)
    values ('shared_lexicon', (v_row - 'version') || jsonb_build_object(p_category, v_list, 'version', (v_row ->> 'version')::int + 1), now())
    on conflict (key) do update set value = excluded.value, updated_at = now();
    insert into public.audit_log (actor, action, target, detail)
    values (p_actor, case when p_add then 'lexicon_add' else 'lexicon_remove' end, p_category,
            jsonb_build_object('word', p_word, 'version', (v_row ->> 'version')::int + 1));
    perform private.engine_policy_announce();
end $$;
revoke all on function private.lexicon_change(text, text, boolean, uuid) from public, anon, authenticated;

-- UPG-08: the timing tune counts eligible drivers only, and never shortens a wait while the field it waits for keeps not
-- coming in time. The arrivals (pa, da) are cut at the wait in force: a fare that came after it, or never, was not in
-- them, so their 95th percentile sat below the wait and only ever pulled it down. The phones of this build say a wait
-- that ended without its field (pc=1, dc=1); when 5 % or more did, the 95th percentile is beyond the wait, and the wait
-- is not shortened (it is not lengthened either: a field that never shows would push it to its bound).
create or replace function private.timing_samples(p_days integer)
returns table (provider text, driver uuid, app_version text, pa integer, da integer, ph integer, dh integer, zh integer,
               rr integer, rd integer, reads integer, sd integer, latency integer)
language sql stable security definer set search_path = pg_catalog, public as $$
    select x.provider, x.ingested_by, x.app_version, x.pa, x.da, x.ph, x.dh, x.zh, x.rr, x.rd, x.reads, x.sd, x.latency
    from (
        select e.provider, e.ingested_by, e.app_version,
               substring(e.detail from '(?:^|,)pa=([0-9]{1,6})(?:,|$)')::int pa, substring(e.detail from '(?:^|,)da=([0-9]{1,6})(?:,|$)')::int da,
               substring(e.detail from '(?:^|,)ph=([0-9]{1,6})(?:,|$)')::int ph, substring(e.detail from '(?:^|,)dh=([0-9]{1,6})(?:,|$)')::int dh,
               substring(e.detail from '(?:^|,)zh=([0-9]{1,6})(?:,|$)')::int zh, substring(e.detail from '(?:^|,)rr=([0-9]{1,6})(?:,|$)')::int rr,
               substring(e.detail from '(?:^|,)rd=([0-9]{1,6})(?:,|$)')::int rd, substring(e.detail from '(?:^|,)n=([0-9]{1,6})(?:,|$)')::int reads,
               substring(e.detail from '(?:^|,)sd=([0-9]{1,6})(?:,|$)')::int sd, least(e.latency_ms, 2147483647)::int latency,
               row_number() over (partition by e.ingested_by, e.provider order by e.received_at desc) nth
        from public.offer_telemetry_events e
        where e.stage = 'CLICK_RESULT' and e.received_at > now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30))
          and e.detail ~ '(^|,)ph=[0-9]{1,6}(,|$)' and private.app_build_runs(e.app_version)
          and private.autoheal_eligible(e.ingested_by)
    ) x
    where x.nth <= 50
$$;
revoke all on function private.timing_samples(integer) from public, anon, authenticated;

-- The waits that ended without their field, by ride app, from the same taps as timing_samples.
create or replace function private.timing_censored(p_days integer)
returns table (provider text, price_cut integer, destination_cut integer)
language sql stable security definer set search_path = pg_catalog, public as $$
    select x.provider, count(*) filter (where x.detail ~ '(^|,)pc=1(,|$)')::int, count(*) filter (where x.detail ~ '(^|,)dc=1(,|$)')::int
    from (
        select e.provider, e.detail, row_number() over (partition by e.ingested_by, e.provider order by e.received_at desc) nth
        from public.offer_telemetry_events e
        where e.stage = 'CLICK_RESULT' and e.received_at > now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30))
          and e.detail ~ '(^|,)ph=[0-9]{1,6}(,|$)' and private.app_build_runs(e.app_version)
          and private.autoheal_eligible(e.ingested_by)
    ) x
    where x.nth <= 50
    group by x.provider
$$;
revoke all on function private.timing_censored(integer) from public, anon, authenticated;

create or replace function private.timing_autotune() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    a public.engine_policies;
    f jsonb := private.timing_in_force();
    body jsonb; changes text[] := '{}'; v_new integer; r record; cur integer; tuned integer; v_decision boolean := false; v_cut integer;
begin
    if coalesce((select value from public.app_config where key = 'timing_autotune'), 'true'::jsonb) = 'false'::jsonb then return 'off'; end if;
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout')) then return 'candidate_out'; end if;
    if exists (select 1 from public.engine_policies where note like 'autotune:%' and rollout_at > now() - interval '24 hours') then return 'recent'; end if;
    select * into a from public.engine_policies where status = 'active';
    if a.version is null then return 'no_active'; end if;
    body := a.body;
    for r in
        select k.key, k.provider, k.path, k.max, k.field,
               array_agg(case when k.field = 'pa' then s.pa else s.da end) filter (where (case when k.field = 'pa' then s.pa else s.da end) is not null) arr,
               count(distinct s.driver) filter (where (case when k.field = 'pa' then s.pa else s.da end) is not null) drivers
        from (values ('price_hold_ms', 'jeeny', array['timing', 'price_hold_ms'], 400, 'pa'),
                     ('bolt_price_hold_ms', 'bolt', array['timing', 'bolt_price_hold_ms'], 400, 'pa'),
                     ('destination_hold_ms', 'jeeny', array['decision', 'destination_hold_ms'], 600, 'da')) k(key, provider, path, max, field)
        join private.timing_samples(7) s on s.provider = k.provider
        group by k.key, k.provider, k.path, k.max, k.field
    loop
        if cardinality(r.arr) < 50 or r.drivers < 3 then continue; end if;
        cur := (f ->> r.key)::int;
        tuned := private.timing_tuned(r.arr, r.max);
        if tuned is null or abs(tuned - cur) < 20 or abs(tuned - cur) < cur * 0.15 then continue; end if;
        select case when r.field = 'pa' then c.price_cut else c.destination_cut end into v_cut
        from private.timing_censored(7) c where c.provider = r.provider;
        if tuned < cur and coalesce(v_cut, 0) * 100 >= 5 * (cardinality(r.arr) + coalesce(v_cut, 0)) then continue; end if;
        if exists (select 1 from public.engine_policies p
                   where p.status = 'rolled_back' and p.note like 'autotune:%'
                     and p.ended_at > coalesce(a.promoted_at, a.rollout_at, '-infinity'::timestamptz)
                     and (p.body #>> r.path) = tuned::text) then continue; end if;
        if body -> r.path[1] is null then body := jsonb_set(body, array[r.path[1]], '{}'::jsonb); end if;
        body := jsonb_set(body, r.path, to_jsonb(tuned));
        if r.path[1] = 'decision' then v_decision := true; end if;
        changes := changes || format('%s %s→%s ms', r.key, cur, tuned);
    end loop;
    if cardinality(changes) = 0 then return 'unchanged'; end if;
    body := jsonb_set(body, '{schema}', to_jsonb(greatest(coalesce((body ->> 'schema')::int, 1), case when v_decision then 6 else 4 end)));
    if cardinality(private.engine_policy_errors(body)) > 0 then return 'invalid:' || array_to_string(private.engine_policy_errors(body), ','); end if;
    insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
    values (body, left('autotune: ' || array_to_string(changes, ', '), 300), 'rollout', 100, now(), a.min_app_code)
    returning version into v_new;
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_policy_rollout', v_new::text, jsonb_build_object('auto', true, 'autotune', to_jsonb(changes)));
    perform private.engine_policy_announce();
    perform private.engine_policy_tell('ضبط تلقائي لمدد الانتظار',
        format('طُرحت السياسة %s بمدد انتظار من قياس الميدان (%s). يعتمدها الحارس ويراقبها 48 ساعة ويعيد السابقة وحده إن ساء القبول أو القراءة.',
               v_new, array_to_string(changes, '، ')), 'info');
    return 'rolled_out:' || v_new;
end $$;
revoke all on function private.timing_autotune() from public, anon, authenticated;

-- UPG-12: the statistics' ride-app versions list a version whose screens are not read too (no taps, only failed reads);
-- it was left out, and the version that broke reading was the one the card never showed. 0112's function under another
-- name, its «ride_versions» rebuilt with each version's offers and failed reads (the self-repair's own rule).
do $$ begin
    if to_regprocedure('public.admin_app_stats_0112(integer, text)') is null then
        alter function public.admin_app_stats(integer, text) rename to admin_app_stats_0112;
    end if;
end $$;
revoke all on function public.admin_app_stats_0112(integer, text) from public, anon, authenticated;

create or replace function public.admin_app_stats(p_days int default 7, p_version text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    v := public.admin_app_stats_0112(p_days, p_version);
    return v || jsonb_build_object('ride_versions', coalesce((select jsonb_agg(r order by r.first_seen desc) from (
        select provider, target_app_version, min(received_at) first_seen, count(distinct ingested_by) drivers,
               coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
               coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
               coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
               private.misses_per_offer(coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0),
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0),
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)) read_misses
        from public.offer_telemetry_events
        where received_at >= now() - interval '48 hours' and target_app_version is not null
          and provider in ('jeeny', 'bolt', 'petra')
          and (p_version is null or app_version = p_version)
          and (p_version is not null or private.app_build_runs(app_version))
        group by provider, target_app_version
        having count(*) filter (where stage = 'CLICK_RESULT') > 0 or count(*) filter (where private.telemetry_is_read_miss(stage, reason_code)) > 0
        order by min(received_at) desc limit 12) r), '[]'::jsonb));
end $$;
revoke all on function public.admin_app_stats(integer, text) from public, anon;
grant execute on function public.admin_app_stats(integer, text) to authenticated;
