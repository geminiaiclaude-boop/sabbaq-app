-- Gemini 279 #44 (audit 06 P-06): the ride apps Sabbaq reads are named once, in private.ride_apps() (0142). Six live
-- functions still wrote the list out («in ('jeeny', 'bolt', 'petra')»), so a fourth ride app would have needed each of
-- them found and edited. Each is restated here as its newest definition, word for word, with the list read from
-- private.ride_apps() (immutable, so the planner folds it as it folded the literal). Checked 2026-12-01: these six were
-- the only live definitions with the list; RideAppsListOnceTest keeps it so.

-- private.autoheal_job (from 0172_autoheal_escalating_wait.sql)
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
                    and reason_code in ('pf:agree:' || v_id, 'pf:recover:' || v_id) and private.autoheal_eligible(ingested_by)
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
                          where received_at > now() - interval '6 hours' and provider = any (private.ride_apps())
                            and target_app_version ~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' and private.autoheal_eligible(ingested_by)
                            and coalesce(private.app_code_of(app_version), 2147483647) >= coalesce(public.config_int('min_version_code'), 1)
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

-- private.engine_policy_fastfail (from 0132_audit_report11_reopened.sql)
create or replace function private.engine_policy_fastfail() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    c public.engine_policies;
    a public.engine_policies;
    v_sources bigint;
    v_running bigint;
    v_base record;
    r record;
begin
    select * into s from private.autoheal_settings where id = 1;
    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if found then
        -- Only the refusal the phone writes («v=<n>» and its error words), and only when more independent devices refuse
        -- it than run it (telemetry tagged with it): a few accounts' reports cannot roll back a policy the fleet runs.
        select count(distinct private.autoheal_source(e.ingested_by)) into v_sources
        from public.offer_telemetry_events e
        where e.received_at >= coalesce(c.rollout_at, c.created_at, now() - interval '7 days') and e.stage = 'UPDATE_STATE'
          and e.reason_code in ('policy_refused', 'policy_dropped_local')
          and e.detail ~ ('^v=' || c.version || '(,e=[a-z0-9_.:=-]{1,80})?$') and private.autoheal_eligible(e.ingested_by);
        -- Running it: eligible devices whose telemetry carries its tag (any stage: the policy is applied), a device that
        -- refused or dropped it not among them (it ran it, then left it: it counts once, as refusing).
        select count(distinct private.autoheal_source(e.ingested_by)) into v_running
        from public.offer_telemetry_events e
        where e.received_at >= coalesce(c.rollout_at, c.created_at, now() - interval '7 days') and e.config_version = 'ep' || c.version
          and e.ingested_by is not null and private.autoheal_eligible(e.ingested_by)
          and not exists (
              select 1 from public.offer_telemetry_events x
              where x.ingested_by is not null and private.autoheal_source(x.ingested_by) = private.autoheal_source(e.ingested_by)
                and x.received_at >= coalesce(c.rollout_at, c.created_at, now() - interval '7 days') and x.stage = 'UPDATE_STATE'
                and x.reason_code in ('policy_refused', 'policy_dropped_local') and x.detail ~ ('^v=' || c.version || '(,e=[a-z0-9_.:=-]{1,80})?$')
                and private.autoheal_eligible(x.ingested_by));
        if v_sources >= coalesce(s.min_drivers, 2) and v_sources > v_running then
            perform private.engine_policy_end(c.version, format('guard:refused_on_phones (%s devices)', v_sources), null);
            perform private.engine_policy_tell('سُحبت سياسة رفضتها الجوالات',
                format('رفضت %s جوالات مستقلة السياسة %s أو أسقطتها بعد أخطاء القارئ، فسحبها الحارس فورًا. أسباب الرفض في التليمتري (policy_refused).', v_sources, c.version),
                'warning');
            return 'rolled_back:' || c.version;
        end if;
        -- UPG-03 (3): one ride app's accepts collapsing under the candidate while the others hold (Simpson's paradox:
        -- Bolt's few taps vanish in Jeeny's many). Per ride app, on the self-repair's own measures: at least live_min_taps
        -- taps from min_drivers devices, under max_confirm_pct confirmed, where the same ride app confirmed at least
        -- live_confirm_pct of its taps in the week before the candidate.
        for r in
            select provider, sum(t * private.autoheal_weight(s.per_driver_cap, t, cf)) taps, sum(cf * private.autoheal_weight(s.per_driver_cap, t, cf)) confirmed, count(*) sources
            from (select provider, private.autoheal_source(ingested_by) src,
                         coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) t,
                         coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) cf
                  from public.offer_telemetry_events
                  where received_at >= coalesce(c.rollout_at, c.created_at) and config_version = 'ep' || c.version
                    and provider = any (private.ride_apps()) and private.autoheal_eligible(ingested_by)
                  group by 1, 2) per
            group by provider
        loop
            continue when r.sources < s.min_drivers or r.taps < s.live_min_taps or r.confirmed * 100 >= s.max_confirm_pct * r.taps;
            -- The week before, counted as the candidate is: eligible devices, one weighted share each, enough of them.
            select sum(t * private.autoheal_weight(s.per_driver_cap, t, cf)) taps, sum(cf * private.autoheal_weight(s.per_driver_cap, t, cf)) confirmed,
                   count(*) sources into v_base
            from (select private.autoheal_source(ingested_by) src,
                         coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) t,
                         coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) cf
                  from public.offer_telemetry_events
                  where provider = r.provider and received_at between coalesce(c.rollout_at, c.created_at) - interval '7 days' and coalesce(c.rollout_at, c.created_at)
                    and private.app_build_runs(app_version) and private.autoheal_eligible(ingested_by)
                  group by 1) b;
            if v_base.sources >= s.min_drivers and v_base.taps >= s.live_min_taps
               and v_base.confirmed * 100 >= s.live_confirm_pct * v_base.taps then
                perform private.engine_policy_end(c.version, format('guard:%s_collapsed (%s of %s)', r.provider, round(r.confirmed), round(r.taps)), null);
                perform private.engine_policy_tell('سُحبت سياسة هبط معها القبول في تطبيق رحلات',
                    format('مع السياسة %s تأكد %s فقط من %s نقرة على %s، وكان قبلها فوق %s%%، فسحبها الحارس (ولو بقي القبول في غيره سليمًا).',
                           c.version, round(r.confirmed), round(r.taps), r.provider, s.live_confirm_pct), 'warning');
                return 'rolled_back:' || c.version || ':' || r.provider;
            end if;
        end loop;
    end if;
    select * into a from public.engine_policies where status = 'active';
    if found then
        select count(distinct private.autoheal_source(e.ingested_by)) into v_sources
        from public.offer_telemetry_events e
        where e.received_at >= coalesce(a.promoted_at, a.rollout_at, now() - interval '7 days') and e.received_at > now() - interval '24 hours'
          and e.stage = 'UPDATE_STATE' and e.reason_code in ('policy_refused', 'policy_dropped_local')
          and e.detail ~ ('^v=' || a.version || '(,e=[a-z0-9_.:=-]{1,80})?$') and private.autoheal_eligible(e.ingested_by);
        if v_sources >= coalesce(s.min_drivers, 2)
           and not exists (select 1 from public.audit_log l where l.action = 'engine_policy_refused_told' and l.target = a.version::text
                           and l.at > now() - interval '24 hours') then
            insert into public.audit_log (actor, action, target, detail)
            values (null, 'engine_policy_refused_told', a.version::text, jsonb_build_object('devices', v_sources));
            perform private.engine_policy_tell('جوالات ترفض السياسة المعتمدة',
                format('رفضت %s جوالات مستقلة السياسة المعتمدة %s أو أسقطتها، فتعمل بما قبلها. راجع أسباب policy_refused وانشر سياسة تصلحها.', v_sources, a.version),
                'warning');
            return 'told:' || a.version;
        end if;
    end if;
    return 'ok';
end $$;

-- private.profile_errors (from 0135_profile_exclude_schema13.sql)
create or replace function private.profile_errors(p jsonb) returns text[]
language plpgsql immutable set search_path = pg_catalog, public as $$
declare
    e text[] := '{}'; k text; sel jsonb; list jsonb; f text; step jsonb;
    sel_keys text[] := array['id', 'text', 'starts', 'contains', 'cls', 'clickable', 'region', 'in'];
begin
    if jsonb_typeof(p) <> 'object' then return array['profile']; end if;
    for k in select jsonb_object_keys(p) loop
        if k not in ('id', 'app', 'versions', 'mode', 'kind', 'when', 'unless', 'accept', 'price', 'minutes', 'destination', 'pickup',
                     'confirm', 'still_offer', 'addresses', 'payment', 'rating', 'wait_save', 'after_accept') then e := e || ('unknown:' || k); end if;
    end loop;
    if p ? 'kind' and coalesce(p ->> 'kind', '') not in ('offer', 'trip', 'not_offer') then e := e || 'kind'::text; end if;
    -- As the phone reads them (ScreenProfiles.parse): the id, the app, the mode, and versions as dotted numbers.
    if coalesce(p ->> 'id', '') !~ '^[a-z0-9_]{1,32}$' or jsonb_typeof(p -> 'id') is distinct from 'string' then e := e || 'id'::text; end if;
    if coalesce(p ->> 'app', '') <> all (private.ride_apps()) or jsonb_typeof(p -> 'app') is distinct from 'string' then e := e || 'app'::text; end if;
    if p ? 'mode' and (jsonb_typeof(p -> 'mode') <> 'string' or (p ->> 'mode') not in ('shadow', 'live', 'block')) then e := e || 'mode'::text; end if;
    if p ? 'versions' and (jsonb_typeof(p -> 'versions') <> 'object'
         or exists (select 1 from jsonb_object_keys(p -> 'versions') y where y not in ('from', 'to'))
         or exists (select 1 from jsonb_each(p -> 'versions') v where jsonb_typeof(v.value) <> 'string' or (v.value #>> '{}') !~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$'))
    then e := e || 'versions'::text; end if;
    -- Every list of selectors, wherever it sits.
    for f, list in
        select x.f, x.l from (values
            ('when', p -> 'when'), ('unless', p -> 'unless'), ('confirm', p -> 'confirm'), ('still_offer', p -> 'still_offer'),
            ('wait_save', p -> 'wait_save'), ('accept.find', p -> 'accept' -> 'find'), ('price.find', p -> 'price' -> 'find'),
            ('minutes.find', p -> 'minutes' -> 'find'), ('rating.find', p -> 'rating' -> 'find'), ('destination.find', p -> 'destination' -> 'find'),
            ('pickup.find', p -> 'pickup' -> 'find'), ('addresses.find', p -> 'addresses' -> 'find'),
            ('price.exclude', p -> 'price' -> 'exclude'), ('minutes.exclude', p -> 'minutes' -> 'exclude'),
            ('rating.exclude', p -> 'rating' -> 'exclude'), ('destination.exclude', p -> 'destination' -> 'exclude'),
            ('pickup.exclude', p -> 'pickup' -> 'exclude'), ('addresses.exclude', p -> 'addresses' -> 'exclude'),
            ('payment.cash', p -> 'payment' -> 'cash'), ('payment.card', p -> 'payment' -> 'card')) x(f, l)
        where x.l is not null
        union all
        select 'after_accept.find', s -> 'find' from jsonb_array_elements(case when jsonb_typeof(p -> 'after_accept') = 'array' then p -> 'after_accept' else '[]'::jsonb end) s
    loop
        if jsonb_typeof(list) <> 'array' or jsonb_array_length(list) > 8 then e := e || f; continue; end if;
        for sel in select * from jsonb_array_elements(list) loop
            if jsonb_typeof(sel) <> 'object' or sel = '{}'::jsonb
               or exists (select 1 from jsonb_object_keys(sel) y where y <> all (sel_keys))
               -- A string, as the phone requires (audit 13 EF-09: «"id": 2131230912» passed here as the text «2131230912»
               -- and the phones refused the whole policy).
               or (sel ? 'id' and (jsonb_typeof(sel -> 'id') <> 'string' or (sel ->> 'id') !~ '^[A-Za-z0-9_]{1,64}$'))
               or (sel ? 'cls' and (jsonb_typeof(sel -> 'cls') <> 'string' or (sel ->> 'cls') !~ '^[A-Za-z0-9_.]{1,64}$'))
               or exists (select 1 from unnest(array['text', 'starts', 'contains']) t where sel ? t and (
                      jsonb_typeof(sel -> t) <> 'string' or char_length(btrim(sel ->> t)) not between 1 and 40 or (sel ->> t) ~ '[[:cntrl:]]'))
               or (sel ? 'clickable' and jsonb_typeof(sel -> 'clickable') <> 'boolean')
               or (sel ? 'in' and sel -> 'in' <> '"accept"'::jsonb)
               or (sel ? 'region' and (jsonb_typeof(sel -> 'region') <> 'array' or jsonb_array_length(sel -> 'region') <> 2
                      or exists (select 1 from jsonb_array_elements(sel -> 'region') r where jsonb_typeof(r) <> 'number' or (r #>> '{}')::numeric not between 0 and 1)
                      or (sel -> 'region' ->> 0)::numeric >= (sel -> 'region' ->> 1)::numeric))
            then e := e || f; exit; end if;
        end loop;
    end loop;
    if p ? 'accept' and (jsonb_typeof(p -> 'accept') <> 'object'
         or exists (select 1 from jsonb_object_keys(p -> 'accept') y where y not in ('find', 'climb', 'max_share', 'point'))
         or (p -> 'accept' ? 'climb' and (jsonb_typeof(p -> 'accept' -> 'climb') <> 'number' or (p -> 'accept' ->> 'climb') !~ '^[0-6]$'))
         -- The phone needs the control's selectors (ScreenProfiles: required): a rule without them refused the policy there.
         or jsonb_typeof(p -> 'accept' -> 'find') is distinct from 'array' or jsonb_array_length(p -> 'accept' -> 'find') = 0
         or (p -> 'accept' ? 'max_share' and (jsonb_typeof(p -> 'accept' -> 'max_share') <> 'number' or (p -> 'accept' ->> 'max_share')::numeric not between 0.05 and 1))
         or (p -> 'accept' ? 'point' and coalesce(p -> 'accept' ->> 'point', '') not in ('target', 'label'))) then e := e || 'accept'::text; end if;
    foreach f in array array['price', 'minutes', 'rating', 'destination', 'pickup', 'addresses'] loop
        if p ? f and (jsonb_typeof(p -> f) <> 'object'
             or exists (select 1 from jsonb_object_keys(p -> f) y where y not in ('find', 'take', 'range', 'pick', 'exclude'))
             or jsonb_typeof(p -> f -> 'find') is distinct from 'array' or jsonb_array_length(p -> f -> 'find') = 0
             or (p -> f ? 'take' and coalesce(p -> f ->> 'take', '') not in ('number', 'currency_number', 'text'))
             or (p -> f ? 'pick' and coalesce(p -> f ->> 'pick', '') not in ('first', 'last'))
             or (p -> f ? 'range' and (jsonb_typeof(p -> f -> 'range') <> 'array' or jsonb_array_length(p -> f -> 'range') <> 2
                  or exists (select 1 from jsonb_array_elements(p -> f -> 'range') r where jsonb_typeof(r) <> 'number' or (r #>> '{}')::numeric not between 0 and 100000)
                  or (p -> f -> 'range' ->> 0)::numeric > (p -> f -> 'range' ->> 1)::numeric))) then e := e || f; end if;
    end loop;
    if p ? 'payment' and (jsonb_typeof(p -> 'payment') <> 'object' or p -> 'payment' = '{}'::jsonb
         or exists (select 1 from jsonb_object_keys(p -> 'payment') y where y not in ('cash', 'card'))) then e := e || 'payment'::text; end if;
    if p ? 'after_accept' and (jsonb_typeof(p -> 'after_accept') <> 'array' or jsonb_array_length(p -> 'after_accept') not between 1 and 3
         or exists (select 1 from jsonb_array_elements(p -> 'after_accept') s where jsonb_typeof(s) <> 'object'
              or exists (select 1 from jsonb_object_keys(s) y where y not in ('find', 'within_ms'))
              or jsonb_typeof(s -> 'find') is distinct from 'array' or jsonb_array_length(s -> 'find') = 0
              or (s ? 'within_ms' and (jsonb_typeof(s -> 'within_ms') <> 'number' or (s ->> 'within_ms') !~ '^[0-9]+$'
                  or (s ->> 'within_ms')::numeric not between 100 and 5000)))) then
        e := e || 'after_accept'::text;
    end if;
    if jsonb_typeof(p -> 'when') is distinct from 'array' or jsonb_array_length(p -> 'when') = 0 then e := e || 'when'::text; end if;
    if coalesce(p ->> 'kind', 'offer') = 'offer' and coalesce(p ->> 'mode', 'shadow') <> 'block'
       and jsonb_typeof(p -> 'accept') is distinct from 'object' then e := e || 'accept_required'::text; end if;
    return e;
end $$;

-- public.admin_overview_by_app (from 0146_audit_report21.sql)
create or replace function public.admin_overview_by_app(p_hours integer default 24) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := now() - make_interval(hours => least(greatest(coalesce(p_hours, 24), 1), 168));
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('provider', x.provider, 'offers', x.offers,
                'read_misses', private.misses_per_offer(x.misses, x.partials, x.offers),
                'taps', x.taps, 'confirmed', x.confirmed, 'drivers', x.drivers) order by x.offers desc) from (
        select provider,
               coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
               coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0) misses,
               coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0) partials,
               coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
               coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
               count(distinct ingested_by) filter (where stage = 'OFFER_DETECTED') drivers
        from public.offer_telemetry_events
        where received_at >= v_since and provider = any (private.ride_apps()) and private.app_build_runs(app_version)
        group by provider) x), '[]'::jsonb);
end $$;

-- public.admin_ride_app_stats (from 0108_statistics_and_guard_measure_right.sql)
create or replace function public.admin_ride_app_stats(p_days int default 7, p_version text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_days int := least(greatest(coalesce(p_days, 7), 1), 30);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    perform public.require_admin();
    return (
        with latest as (
            -- Each driver's newest installed-apps report in the period.
            select distinct on (ingested_by) ingested_by, detail
            from public.offer_telemetry_events
            where stage = 'DEVICE_INFO' and reason_code = 'ride_apps' and received_at >= v_since and ingested_by is not null
              and (p_version is null or app_version = p_version)
            order by ingested_by, received_at desc),
        apps as (
            select l.ingested_by, p.provider,
                   coalesce(substring(l.detail from '(?:^|,)' || p.k || '=([012])'), '0') state,
                   substring(l.detail from '(?:^|,)' || p.k || '=1:([a-z0-9.]+)') version
            from latest l cross join (values ('jeeny', 'j'), ('bolt', 'b'), ('petra', 'p')) p(provider, k)),
        ev as materialized (
            select provider, ingested_by, app_version, private.app_build_runs(app_version) running, stage, reason_code, event_count
            from public.offer_telemetry_events
            where received_at >= v_since and ingested_by is not null and provider = any (private.ride_apps())
              and (p_version is null or app_version = p_version)
              and stage in ('OFFER_DETECTED', 'CLICK_RESULT', 'CONFIRMATION_CONFIRMED')),
        used as (
            select provider, ingested_by,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                   coalesce(sum(event_count) filter (where running and stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps_running,
                   coalesce(sum(event_count) filter (where running and stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed_running
            from ev group by provider, ingested_by),
        paying as (
            select id from public.drivers where pro_until > now()),
        per as (
            select p.provider,
                   (select count(*) from apps a where a.provider = p.provider and a.state = '1') installed,
                   (select count(*) from apps a where a.provider = p.provider and a.state = '2') unreadable,
                   (select count(*) from apps a join paying y on y.id = a.ingested_by where a.provider = p.provider and a.state = '1') installed_paying,
                   (select count(*) from used u where u.provider = p.provider and u.offers > 0) seeing_offers,
                   (select count(*) from used u join paying y on y.id = u.ingested_by where u.provider = p.provider and u.offers > 0) seeing_paying,
                   (select coalesce(sum(u.offers), 0) from used u where u.provider = p.provider) offers,
                   (select coalesce(sum(u.taps), 0) from used u where u.provider = p.provider) taps,
                   (select coalesce(sum(u.confirmed), 0) from used u where u.provider = p.provider) confirmed,
                   (select coalesce(sum(u.taps_running), 0) from used u where u.provider = p.provider) taps_running,
                   (select coalesce(sum(u.confirmed_running), 0) from used u where u.provider = p.provider) confirmed_running,
                   (select coalesce(jsonb_agg(b order by b.running desc, b.code desc nulls last), '[]'::jsonb) from (
                        select e.app_version, private.app_code_of(e.app_version) code, bool_or(e.running) running,
                               coalesce(sum(e.event_count) filter (where e.stage = 'CLICK_RESULT' and e.reason_code not like 'not\_dispatched%'), 0) taps,
                               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed
                        from ev e where e.provider = p.provider and e.app_version is not null
                        group by e.app_version having count(*) filter (where e.stage = 'CLICK_RESULT') > 0
                        order by 2 desc nulls last limit 4) b) builds,
                   (select coalesce(jsonb_agg(v order by v.drivers desc), '[]'::jsonb) from (
                        select a.version, count(*) drivers from apps a where a.provider = p.provider and a.state = '1' and a.version is not null
                        group by a.version order by 2 desc limit 4) v) versions
            from (values ('jeeny'), ('bolt'), ('petra')) p(provider))
        select jsonb_build_object(
            'days', v_days,
            'version', p_version,
            'reporting', (select count(*) from latest),
            'active', (select count(distinct ingested_by) from public.offer_telemetry_events
                       where received_at >= v_since and stage = 'HEARTBEAT' and ingested_by is not null
                         and (p_version is null or app_version = p_version)),
            'apps', (select jsonb_agg(to_jsonb(per) order by per.provider) from per),
            -- Drivers with two or three of the apps, for the «one driver, several apps» side.
            'multi', (select count(*) from (select ingested_by from apps where state = '1' group by 1 having count(*) >= 2) m))
    );
end $$;

-- public.autoheal_submit (from 0136_audit_report13.sql)
create or replace function public.autoheal_submit(p_secret text, p_provider text, p_version text, p_profile jsonb, p_model text default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_id text := private.autoheal_id(p_provider, p_version);
    a public.engine_policies;
    v_base jsonb; v_profiles jsonb; v_body jsonb; v_errors text[]; v_version integer;
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    if p_provider <> all (private.ride_apps()) or coalesce(p_version, '') !~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' then
        return jsonb_build_object('ok', false, 'error', 'bad_target');
    end if;
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout')) then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', 'candidate_busy');
        return jsonb_build_object('ok', false, 'error', 'candidate_busy');
    end if;
    if jsonb_typeof(p_profile) <> 'object' then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', 'not_an_object');
        return jsonb_build_object('ok', false, 'error', 'not_an_object');
    end if;
    -- The engine's own id, app and version, and shadow: the model decides how the screen is read, never how it is published.
    -- Taps after the accept are a person's to write (A8-02), whoever calls this: dropped here too, not only in the
    -- function that asks the model (audit 13 EF-14).
    p_profile := p_profile - 'after_accept';
    p_profile := p_profile || jsonb_build_object('id', v_id, 'app', p_provider, 'mode', 'shadow',
        'versions', jsonb_build_object('from', p_version, 'to', p_version));
    select * into a from public.engine_policies where status = 'active';
    v_base := coalesce(a.body, '{}'::jsonb);
    v_profiles := coalesce((select jsonb_agg(x) from jsonb_array_elements(coalesce(v_base -> 'profiles', '[]'::jsonb)) x where x ->> 'id' <> v_id), '[]'::jsonb)
        || jsonb_build_array(p_profile);
    v_body := v_base || jsonb_build_object('schema', greatest(coalesce((v_base ->> 'schema')::int, 1), 5), 'profiles', v_profiles);
    v_errors := private.profile_errors(p_profile) || private.engine_policy_errors(v_body);
    if cardinality(v_errors) > 0 then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', left(array_to_string(v_errors, ', '), 500));
        return jsonb_build_object('ok', false, 'error', 'invalid', 'errors', to_jsonb(v_errors));
    end if;
    insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
    values (v_body, left('autoheal:' || p_provider || ':' || p_version || coalesce(' · ' || p_model, ''), 300), 'rollout', 100, now(), a.min_app_code)
    returning version into v_version;
    insert into private.autoheal_log (provider, version, stage, policy, detail) values (p_provider, p_version, 'shadow', v_version, left(p_model, 500));
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_autoheal', v_version::text, jsonb_build_object('provider', p_provider, 'version', p_version, 'stage', 'shadow'));
    perform private.engine_policy_announce();
    perform private.autoheal_notify('المحرك يعالج نسخة تطبيق رحلات جديدة',
        format('ظهرت مشكلة قبول في %s %s، فكتب المحرك ملف شاشة لها (%s) ويجرّبه الآن في الظل على الجوالات دون أن ينقر به. لا يلزمك شيء.', p_provider, p_version, v_id));
    return jsonb_build_object('ok', true, 'policy', v_version, 'profile', v_id);
end $$;

-- The self-repair's notes take a ride app of the list only: engine-autoheal now checks a provider's shape and leaves
-- the list to the database (it named its own copy), so a note for another name is dropped here (audit 06 M-04 kept).
create or replace function public.autoheal_note(p_secret text, p_provider text, p_version text, p_stage text, p_detail text default null)
returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    if p_stage not in ('no_key', 'no_samples', 'model_failed', 'invalid', 'samples_failed', 'replay_failed', 'submit_failed') then return; end if;
    if p_provider is null or p_provider <> all (private.ride_apps()) then return; end if;
    insert into private.autoheal_log (provider, version, stage, detail) values (left(p_provider, 20), left(p_version, 30), p_stage, left(p_detail, 500));
end $$;
revoke all on function public.autoheal_note(text, text, text, text, text) from public, anon, authenticated;
