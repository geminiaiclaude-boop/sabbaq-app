-- Gemini 279 #134: the self-repair's watch reads two days of Bolt and Petra (six hours of Jeeny, as before), and counts
-- the builds that ran when each event came (private.app_build_ran, 0112) rather than today's minimum version.
create or replace function private.autoheal_job() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    c public.engine_policies;
    v_provider text; v_version text; v_id text; v_agree bigint; v_differ bigint; v_recover bigint; v_taps bigint; v_conf bigint;
    v_agree_drivers bigint; v_recover_drivers bigint; v_conf_drivers bigint;
    v_body jsonb; v_new integer; r record; v_failed bigint;
begin
    -- One run at a time (audit 16 §7.2): a slow run and the next one never overlap, nor wait holding a connection.
    if not pg_try_advisory_xact_lock(hashtext('autoheal_job_run')) then return 'busy'; end if;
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
                    and reason_code in ('pf:agree:' || v_id, 'pf:agree:tap:' || v_id, 'pf:recover:' || v_id) and private.autoheal_eligible(ingested_by)
                  group by 1) per;
            select total into v_differ from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'ACCEPT_LEARNED', 'pf:differ:' || private.like_literal(v_id));
            -- An offer read on a trip or non-offer screen by two devices stops the promotion whatever else agrees: the
            -- profile would tap a screen that is no offer.
            if v_agree_drivers >= s.min_drivers and v_agree + v_differ >= s.shadow_min_reads
               and v_agree * 100 >= s.shadow_agree_pct * (v_agree + v_differ)
               and not exists (select 1 from (select private.autoheal_source(ingested_by) src from public.offer_telemetry_events
                                              where received_at >= c.rollout_at and stage = 'ACCEPT_LEARNED' and config_version = 'ep' || c.version
                                                and reason_code = 'pf:differ:' || v_id and detail = 'f=fp' and private.autoheal_eligible(ingested_by)
                                              group by 1) fp having count(*) >= s.min_drivers) then
                v_body := jsonb_set(c.body, '{profiles}', coalesce((select jsonb_agg(case when x ->> 'id' = v_id then x || '{"mode":"live"}'::jsonb else x end)
                                                          from jsonb_array_elements(coalesce(c.body -> 'profiles', '[]'::jsonb)) x), '[]'::jsonb));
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
                          -- Jeeny's six hours; Bolt and Petra two days (Gemini 279 #134: their few offers never filled six
                          -- hours, so a broken version of theirs was never seen); the builds that ran then, not today's floor.
                          where received_at > now() - case when provider = 'jeeny' then interval '6 hours' else interval '48 hours' end
                            and provider = any (private.ride_apps())
                            and target_app_version ~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' and private.autoheal_eligible(ingested_by)
                            and private.app_build_ran(app_version, received_at)
                          group by 1, 2, 3) raw) per_source) weighted
        group by 1, 2
        -- The most harm first: the failed reads and the taps that did not confirm (a version that reads nothing has no
        -- taps at all, and came last).
        order by sum(misses * w2) + greatest(sum(taps * w) - sum(confirmed * w), 0) desc
    loop
        if r.drivers < s.min_drivers then continue; end if;
        -- Taps judged with the same confidence as the guard (0097): the share confirmed is surely under the bound only
        -- when even its Wilson upper limit is (owner 2026-12-01: «jeeny 24.1.1: 6 taps, 2 confirmed» asked for a repair;
        -- 2 of 6 is anything from 10% to 70%, and the fleet confirms about 75%).
        if not ((r.taps >= s.min_taps and private.wilson_upper(r.confirmed, r.taps) * 100 < s.max_confirm_pct)
                or (r.misses >= s.min_misses and r.offers * 4 < r.misses)) then continue; end if;
        -- A version whose repairs keep failing waits longer each time (Gemini 279 #26): a day after a request or a first
        -- failed repair, then twice as long after each further one in seven days, at most seven days; the third failure
        -- tells the administrators at once that this version needs a person, not another automatic try.
        v_failed := (select count(*) from private.autoheal_log l where l.provider = r.provider and l.version = r.version
                     and l.stage in ('dropped', 'invalid') and l.at > now() - interval '7 days');
        if exists (select 1 from private.autoheal_log l where l.provider = r.provider and l.version = r.version
                   and l.stage <> 'notif_waiting'
                   and ((l.stage in ('waiting', 'shadow', 'live', 'approved', 'dropped', 'invalid')
                         and l.at > now() - least(interval '24 hours' * power(2, greatest(v_failed - 1, 0)), interval '7 days'))
                        or l.at > now() - interval '3 hours')) then continue; end if;
        if v_failed >= 3 and not exists (select 1 from private.autoheal_log l where l.provider = r.provider and l.version = r.version
                                         and l.stage = 'requested' and l.detail like 'escalated%' and l.at > now() - interval '7 days') then
            insert into private.autoheal_log (provider, version, stage, detail)
            values (r.provider, r.version, 'requested', format('escalated after %s failed repairs', v_failed));
            perform private.autoheal_notify('عاجل: إصلاح نسخة تطبيق رحلات فشل ثلاث مرات',
                format('%s %s: فشل إصلاحها الآلي %s مرات في 7 أيام. تحتاج مراجعة يدوية لعيّناتها قبل محاولة أخرى.', r.provider, r.version, v_failed), 'warning');
        end if;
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
