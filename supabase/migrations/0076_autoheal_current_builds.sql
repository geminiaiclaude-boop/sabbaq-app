-- 0076: the self-healing engine judges a ride-app version only by Sabbaq builds that still run (2026-11-12). On
-- 2026-11-11 it asked to repair Jeeny 24.1.0 from the misses of Sabbaq 2.0.3-20261104.1518, the build the forced update
-- (min_version_code 3609444) had just stopped and that the new build had already fixed; the repair was not needed.
-- A build's version code is the whole minutes since 2020-01-01 UTC of the stamp in its name (app/build.gradle.kts:
-- buildVersionCode and buildStamp), so the name in the telemetry gives the code; a name without a stamp counts as current.

create or replace function private.app_code_of(p_name text) returns integer
language plpgsql immutable set search_path = pg_catalog as $$
declare v text := substring(coalesce(p_name, '') from '-([0-9]{8}[.][0-9]{4})$');
begin
    if v is null then return null; end if;
    return (extract(epoch from make_timestamp(substr(v, 1, 4)::int, substr(v, 5, 2)::int, substr(v, 7, 2)::int,
                                              substr(v, 10, 2)::int, substr(v, 12, 2)::int, 0)
                               - timestamp '2020-01-01 00:00:00') / 60)::integer;
exception when others then
    return null;
end $$;
revoke all on function private.app_code_of(text) from public, anon, authenticated;

create or replace function private.autoheal_job() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    s private.autoheal_settings;
    c public.engine_policies;
    v_provider text; v_version text; v_id text; v_agree bigint; v_differ bigint; v_taps bigint; v_conf bigint;
    v_agree_drivers bigint; v_conf_drivers bigint;
    v_body jsonb; v_new integer; r record;
begin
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
        if exists (select 1 from private.autoheal_log l where l.provider = r.provider and l.version = r.version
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
revoke all on function private.autoheal_job() from public, anon, authenticated;
