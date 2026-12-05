-- Gemini 279 #139 #132: the guard's fast check also pulls a candidate whose engine package fails (rc_load_fail,
-- rc_read_fail, rc_terminated, rc_blocked) or with which the app crashes (APP_CRASH), on more independent eligible
-- devices than run it cleanly and on at least min_drivers of them: the rule a refused policy already has (0132), no new
-- threshold. The rest of the function is 0180's.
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
        -- Gemini 279 #139 #132: the candidate's engine package failing (load, read, killed, blocked), or the app crashing,
        -- on more independent devices than run it cleanly, by the same rule as a refused policy: pulled at once.
        for r in
            with dev as (
                select private.autoheal_source(e.ingested_by) src,
                       bool_or(e.stage = 'UPDATE_STATE' and split_part(e.reason_code, ':', 1) in ('rc_load_fail', 'rc_read_fail', 'rc_terminated', 'rc_blocked')) rc_bad,
                       bool_or(e.stage = 'UPDATE_STATE' and split_part(e.reason_code, ':', 1) in ('rc_live', 'rc_ready', 'rc_agree')) rc_ok,
                       bool_or(e.stage = 'APP_CRASH') crashed
                from public.offer_telemetry_events e
                where e.received_at >= coalesce(c.rollout_at, c.created_at, now() - interval '7 days') and e.config_version = 'ep' || c.version
                  and e.ingested_by is not null and private.autoheal_eligible(e.ingested_by)
                group by 1)
            select 'code' what, count(*) filter (where rc_bad) bad, count(*) filter (where rc_ok and not rc_bad) good from dev
            union all
            select 'crash', count(*) filter (where crashed), count(*) filter (where not crashed) from dev
        loop
            if r.bad >= coalesce(s.min_drivers, 2) and r.bad > r.good then
                perform private.engine_policy_end(c.version, format('guard:%s_failing (%s devices of %s)', r.what, r.bad, r.bad + r.good), null);
                perform private.engine_policy_tell(case when r.what = 'code' then 'سُحبت سياسة تتعطل حزمة محركها' else 'سُحبت سياسة يتعطل معها التطبيق' end,
                    format('مع السياسة %s %s على %s جوالات مستقلة من %s، فسحبها الحارس فورًا.', c.version,
                           case when r.what = 'code' then 'فشلت حزمة المحرك' else 'تعطل التطبيق' end, r.bad, r.bad + r.good), 'warning');
                return 'rolled_back:' || c.version || ':' || r.what;
            end if;
        end loop;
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
