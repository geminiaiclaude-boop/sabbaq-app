-- 0107: the guard never promotes a self-repair candidate, and the guard and the self-repair never write at once.
--
-- 0103 promoted at once every candidate out to every phone that drops nothing from the active policy. The self-repair's
-- candidate (0058: active policy + one shadow screen profile, rolled out 100%) is exactly that, so the guard made it
-- active ten minutes after it was submitted: autoheal_job then found no candidate, the shadow profile never went live
-- and the version was asked to be repaired again every day (found by the 2026-11-19 review of the server). The guard
-- now leaves a candidate whose note starts with «autoheal» to the self-repair (its withdrawal still applies), promotes
-- only a candidate still in rollout, and both jobs take one transaction lock before they write (they both run at :00 and
-- :30). 0103's guard and 0101's autoheal_job otherwise, word for word.

create or replace function private.engine_policy_guard() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    c public.engine_policies;
    a public.engine_policies;
    prev public.engine_policies;
    cand record; base record; pc record; pb record;
    v_reason text; v_base text := 'fleet'; v_span interval; v_dropped text[]; v_since timestamptz;
    c_read numeric; b_read numeric; c_conf numeric; b_conf numeric; v_outcomes numeric := 0;
begin
    -- One writer of engine_policies at a time: the guard (every 10 min) and the self-repair (every 30) meet at :00 and :30.
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    select * into a from public.engine_policies where status = 'active';
    select * into c from public.engine_policies where status in ('pilot', 'rollout');

    if c.version is null then
        -- Watch: a policy promoted in the last 48 hours against the one it replaced, before its rollout.
        if a.version is null or a.promoted_at is null or a.promoted_at < now() - interval '48 hours' then return 'no_candidate'; end if;
        select * into prev from public.engine_policies where status = 'retired' and end_reason = 'replaced:' || a.version
        order by ended_at desc limit 1;
        if prev.version is null then return 'no_candidate'; end if;
        v_since := coalesce(a.rollout_at, a.promoted_at);
        select * into pc from private.engine_policy_window('ep' || a.version, false, v_since, now());
        if pc.offers < 30 or pc.devices < 2 then return 'watching'; end if;
        v_span := least(greatest(now() - v_since, interval '24 hours'), interval '7 days');
        select * into pb from private.engine_policy_window('ep' || prev.version, false, v_since - v_span, v_since);
        if pb.offers < 30 then return 'watching'; end if;
        v_reason := private.engine_policy_worse(pc.offers, pc.misses, pc.confirmed, pc.unconfirmed, pb.offers, pb.misses, pb.confirmed, pb.unconfirmed);
        if v_reason is null then return 'watching'; end if;
        update public.engine_policies set status = 'rolled_back', ended_at = now(), end_reason = v_reason where version = a.version;
        update public.engine_policies set status = 'active', ended_at = null, end_reason = null where version = prev.version;
        insert into public.audit_log (actor, action, target, detail)
        values (null, 'engine_policy_rollback', a.version::text, jsonb_build_object('auto', true, 'reason', v_reason, 'restored', prev.version));
        perform private.engine_policy_announce();
        perform private.engine_policy_tell('تراجع تلقائي عن سياسة المحرك',
            format('أُوقفت السياسة %s بعد اعتمادها لأن أداءها أسوأ من السياسة %s قبلها (%s). عادت الهواتف إلى السياسة %s.',
                   a.version, prev.version, substr(v_reason, 7), prev.version), 'warning');
        return v_reason;
    end if;

    -- Withdraw: the last 6 hours, when they hold enough traffic.
    select * into cand from private.engine_policy_window('ep' || c.version, false, now() - interval '6 hours', now());
    if cand.offers >= 30 and cand.devices >= 2 then
        select * into base from private.engine_policy_window('ep' || c.version, true, now() - interval '6 hours', now());
        if base.offers < 30 and a.version is not null and c.rollout_at is not null then
            select * into base from private.engine_policy_window('ep' || a.version, false, c.rollout_at - interval '24 hours', c.rollout_at);
            v_base := 'before';
        end if;
        if base.offers >= 30 then
            v_reason := private.engine_policy_worse(cand.offers, cand.misses, cand.confirmed, cand.unconfirmed,
                                                    base.offers, base.misses, base.confirmed, base.unconfirmed);
            if v_reason is not null then
                perform private.engine_policy_end(c.version, v_reason, null);
                perform private.engine_policy_tell('تراجع تلقائي عن سياسة المحرك',
                    format('أُوقفت السياسة %s لأن أداءها أسوأ من %s (%s). عادت الهواتف إلى السياسة السابقة.', c.version,
                           case v_base when 'fleet' then 'بقية الأسطول' else 'السياسة المعتمدة قبل طرحها' end, substr(v_reason, 7)), 'warning');
                return v_reason;
            end if;
        end if;
    end if;

    if c.status <> 'rollout' or coalesce(c.rollout_pct, 0) < 100 or c.rollout_at is null then
        return case when cand.offers >= 30 and cand.devices >= 2 then 'healthy' else 'too_little' end;
    end if;
    v_dropped := case when a.version is null then '{}'::text[] else private.engine_policy_dropped(a.body, c.body) end;

    -- A self-repair candidate is the self-repair's: it goes shadow → live → approved on its own proof (0058, 0101),
    -- which an instant upgrade promotion skipped. The withdrawal above still guards it.
    if c.note like 'autoheal%' then return 'healthy:autoheal_owns'; end if;

    if cardinality(v_dropped) = 0 then
        -- Upgrade: it keeps all the active policy has; out to every phone, it is promoted at once and watched 48 hours.
        v_base := 'upgrade';
    else
        -- Judge: a policy that drops something waits a day and is judged on all its traffic since the rollout.
        if not c.drops_ack then return 'healthy:drops_live'; end if;
        if c.rollout_at > now() - interval '24 hours' then return 'healthy'; end if;
        select * into pc from private.engine_policy_window('ep' || c.version, false, c.rollout_at, now());
        if pc.offers < 30 or pc.devices < 2 or pc.confirmed + pc.unconfirmed < 30 then return 'healthy:waiting'; end if;
        select * into pb from private.engine_policy_window('ep' || c.version, true, c.rollout_at, now());
        if pb.offers < 30 or pb.confirmed + pb.unconfirmed < 10 then
            if a.version is null then return 'no_baseline'; end if;
            v_span := least(greatest(now() - c.rollout_at, interval '24 hours'), interval '7 days');
            select * into pb from private.engine_policy_window('ep' || a.version, false, c.rollout_at - v_span, c.rollout_at);
            v_base := 'before';
            if pb.offers < 30 or pb.confirmed + pb.unconfirmed < 10 then return 'no_baseline'; end if;
        end if;
        c_read := pc.offers / nullif(pc.offers + pc.misses, 0);
        b_read := pb.offers / nullif(pb.offers + pb.misses, 0);
        c_conf := pc.confirmed / nullif(pc.confirmed + pc.unconfirmed, 0);
        b_conf := pb.confirmed / nullif(pb.confirmed + pb.unconfirmed, 0);
        if c_conf < b_conf or c_read < b_read - 0.02 then return 'healthy:not_better'; end if;
        v_outcomes := pc.confirmed + pc.unconfirmed;
    end if;

    update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || c.version
    where status = 'active';
    update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100 where version = c.version and status = 'rollout';
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_policy_promote', c.version::text, jsonb_build_object('auto', true, 'base', v_base,
            'confirmed_pct', round(c_conf * 100), 'base_confirmed_pct', round(b_conf * 100),
            'outcomes', v_outcomes, 'dropped', to_jsonb(v_dropped)));
    perform private.engine_policy_announce();
    if v_base = 'upgrade' then
        perform private.engine_policy_tell('اعتماد تلقائي لسياسة المحرك',
            format('اعتُمدت السياسة %s فورًا: ترقية لا تُسقط شيئًا من السياسة السابقة. يراقبها الحارس 48 ساعة ويعيد السابقة وحده إن ساء القبول أو القراءة.', c.version), 'info');
    else
        perform private.engine_policy_tell('اعتماد تلقائي لسياسة المحرك',
            format('اعتُمدت السياسة %s: القبول %s%% مقابل %s%%، والقراءة %s%% مقابل %s%% (%s، %s نتيجة نقر منذ طرحها).', c.version,
                   round(c_conf * 100), round(b_conf * 100), round(c_read * 100), round(b_read * 100),
                   case v_base when 'fleet' then 'بقية الأسطول' else 'السياسة المعتمدة قبل طرحها' end, v_outcomes), 'info');
    end if;
    return 'promoted:' || c.version;
end $$;

create or replace function private.autoheal_job() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    c public.engine_policies;
    v_provider text; v_version text; v_id text; v_agree bigint; v_differ bigint; v_taps bigint; v_conf bigint;
    v_agree_drivers bigint; v_conf_drivers bigint;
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
            -- Shadow: how often the profile read what the built-in reader read, on the phones that run it.
            select total, drivers into v_agree, v_agree_drivers from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'ACCEPT_LEARNED', 'pf:agree:' || v_id);
            select total into v_differ from private.autoheal_count(c.rollout_at, 'ep' || c.version, 'ACCEPT_LEARNED', 'pf:differ:' || v_id);
            if v_agree_drivers >= s.min_drivers and v_agree + v_differ >= s.shadow_min_reads
               and v_agree * 100 >= s.shadow_agree_pct * (v_agree + v_differ) then
                v_body := jsonb_set(c.body, '{profiles}', (select jsonb_agg(case when x ->> 'id' = v_id then x || '{"mode":"live"}'::jsonb else x end)
                                                          from jsonb_array_elements(c.body -> 'profiles') x));
                update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'autoheal:to_live' where version = c.version;
                insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
                values (v_body, left('autoheal-live:' || v_provider || ':' || v_version, 300), 'rollout', 100, now(), c.min_app_code)
                returning version into v_new;
                insert into private.autoheal_log (provider, version, stage, policy, detail)
                values (v_provider, v_version, 'live', v_new, format('agree %s of %s', v_agree, v_agree + v_differ));
                perform private.engine_policy_announce();
                perform private.autoheal_notify('المحرك فعّل ملف الشاشة الجديد',
                    format('طابق ملف %s القارئ المدمج في %s من %s قراءة، فصار يقبل به على الجوالات. الحارس يتراجع وحده إن ساء الأداء.', v_id, v_agree, v_agree + v_differ));
                return 'to_live';
            end if;
            if c.rollout_at < now() - interval '24 hours' then
                perform private.engine_policy_end(c.version, 'autoheal:shadow_disagrees', null);
                insert into private.autoheal_log (provider, version, stage, policy, detail)
                values (v_provider, v_version, 'dropped', c.version, format('agree %s of %s in 24h', v_agree, v_agree + v_differ));
                perform private.autoheal_notify('المحرك ألغى ملف شاشة لم يثبت',
                    format('ملف %s لم يطابق القارئ المدمج بما يكفي خلال 24 ساعة، فأُلغي. أرسل للمطوّر إن استمرت المشكلة.', v_id), 'warning');
                return 'dropped';
            end if;
            return 'shadow_waiting';
        end if;
        -- Live: approved once its taps on that version confirm.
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

    -- No candidate: the worst ride-app version of the last 6 hours, unless the engine already tried it today.
    for r in
        select provider, version, sum(least(taps, s.per_driver_cap)) taps, sum(least(confirmed, s.per_driver_cap)) confirmed,
               sum(least(misses, s.per_driver_cap)) misses, sum(least(offers, s.per_driver_cap)) offers, count(*) drivers
        from (select provider, target_app_version version, private.autoheal_source(ingested_by) src,
                     coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                     coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                     coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                         and reason_code not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen')), 0) misses,
                     coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers
              from public.offer_telemetry_events
              where received_at > now() - interval '6 hours' and provider in ('jeeny', 'bolt', 'petra')
                and target_app_version ~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' and private.autoheal_eligible(ingested_by)
                -- A Sabbaq build below the forced minimum taps nothing: its misses are no ride-app fault (0076).
                and coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
              group by 1, 2, 3) per_source
        group by 1, 2
        order by 3 desc, 5 desc
    loop
        if r.drivers < s.min_drivers then continue; end if;
        if not ((r.taps >= s.min_taps and r.confirmed * 100 < s.max_confirm_pct * r.taps)
                or (r.misses >= s.min_misses and r.offers * 4 < r.misses)) then continue; end if;
        -- A conclusive step blocks the version for a day; an attempt that found nothing (no samples yet, no key, the
        -- model failed) is retried after three hours.
        -- A notification-path step (0101) is the other watch's: it never holds back a screen repair.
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
        -- Claude Code writes it: the request waits in the administration until the owner sends it.
        insert into private.autoheal_log (provider, version, stage, detail)
        values (r.provider, r.version, 'waiting', format('taps %s confirmed %s misses %s offers %s', r.taps, r.confirmed, r.misses, r.offers));
        perform private.autoheal_notify('نسخة تطبيق رحلات تحتاج إصلاحًا',
            format('%s %s: %s نقرة تأكد منها %s، و%s قراءة فاشلة. افتح «الإحصائيات» ← «إصلاح المحرك الذاتي» وانسخ الطلب إلى Claude Code.',
                   r.provider, r.version, r.taps, r.confirmed, r.misses), 'warning');
        return 'waiting:' || r.provider || ':' || r.version;
    end loop;
    return 'healthy';
end $$;
