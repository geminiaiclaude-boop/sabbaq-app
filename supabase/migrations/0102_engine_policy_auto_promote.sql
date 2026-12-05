-- 0102: a policy the guard finds healthy is promoted by itself, and the guard still judges a candidate rolled out to every
-- phone (owner 2026-11-19: «لماذا السياسات التي تنشرها لا تعتمد اصلح ذلك»).
--
-- Why policies were never promoted: the guard (0097) only withdrew a worse candidate or answered «healthy»; promoting was
-- the administration's button alone, so a healthy candidate stayed a candidate (v4 since 2026-11-18). And it judged a
-- candidate against «the rest of the fleet» only: rolled out to 100% of the running builds there is no rest, so the
-- guard stopped at «no_baseline» and could neither withdraw nor promote it.
--
-- Now:
--   baseline   the rest of the fleet in the last 6 hours when it has 30 offers; otherwise the active policy's own numbers
--              in the 24 hours before the candidate was rolled out (the same phones before the change).
--   withdraw   as in 0097 (reading 15 points below, or acceptance proven below at 95%).
--   promote    a candidate rolled out to 100% for 24 hours, with 30 offers from 2 phones and 30 tap outcomes, whose
--              acceptance (confirmed of confirmed + unconfirmed) is at least the baseline's (owner 2026-11-18: «إذا كانت
--              نسبة القبول 80% فالجديدة 80% وفوق»), whose reading is at most 2 points below, and which drops nothing that
--              works (0098, unless that was acknowledged). The administrators are told; the audit log records it.
-- A pilot or a partial rollout is never promoted by itself: that step stays the administration's.

create or replace function private.engine_policy_rows_between(p_since timestamptz, p_until timestamptz) returns table (
    tag text, driver uuid, offers numeric, misses numeric, accepted numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    with raw as (
        select coalesce(nullif(e.config_version, ''), 'ep0') as tag, e.ingested_by as driver,
               coalesce(sum(e.event_count) filter (where e.stage = 'OFFER_DETECTED'), 0) as offers,
               coalesce(sum(e.event_count) filter (where e.stage = 'OFFER_NOT_PARSED'
                   and coalesce(e.reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0) as misses,
               coalesce(sum(e.event_count) filter (where e.stage = 'DECISION_ACCEPTED'), 0) as accepted,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_CONFIRMED'), 0) as confirmed,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_TIMEOUT'), 0) as unconfirmed
        from public.offer_telemetry_events e
        join public.drivers d on d.id = e.ingested_by and d.status = 'active'
             and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')
        where e.received_at > p_since and e.received_at <= p_until
          and e.stage in ('OFFER_DETECTED', 'OFFER_NOT_PARSED', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT')
          and private.app_build_runs(e.app_version)
        group by 1, 2
    ), real as (
        select r.* from raw r
        left join public.engine_policies p on r.tag = 'ep' || p.version
        where r.tag = 'ep0'
           or (p.version is not null and (p.status not in ('pilot', 'rollout') or private.engine_policy_serves(p, r.driver)))
    ), weight as (
        -- One factor per driver for every stage: their largest stage over all tags is at most 200.
        select driver, least(1, 200 / nullif(greatest(sum(offers), sum(misses), sum(accepted), sum(confirmed), sum(unconfirmed)), 0)) w
        from real group by driver
    )
    select r.tag, r.driver, r.offers * coalesce(w.w, 0), r.misses * coalesce(w.w, 0), r.accepted * coalesce(w.w, 0),
           r.confirmed * coalesce(w.w, 0), r.unconfirmed * coalesce(w.w, 0)
    from real r join weight w using (driver)
$$;
revoke all on function private.engine_policy_rows_between(timestamptz, timestamptz) from public, anon, authenticated;

-- 0081's function, now the last p_hours of the window above: one definition for both.
create or replace function private.engine_policy_rows(p_hours integer) returns table (
    tag text, driver uuid, offers numeric, misses numeric, accepted numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    select * from private.engine_policy_rows_between(now() - make_interval(hours => p_hours), now())
$$;
revoke all on function private.engine_policy_rows(integer) from public, anon, authenticated;

create or replace function private.engine_policy_guard() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    c public.engine_policies;
    a public.engine_policies;
    cand record; base record;
    c_read numeric; b_read numeric; c_conf numeric; b_conf numeric; c_upper numeric; v_reason text;
    v_base text := 'fleet';
    v_dropped text[];
begin
    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if not found then return 'no_candidate'; end if;
    select * into cand from private.engine_policy_numbers(6) where tag = 'ep' || c.version;
    if not found or cand.offers < 30 or cand.devices < 2 then return 'too_little'; end if;
    -- The rest of the fleet: every real tag but the candidate's, each driver counted once.
    select count(distinct driver) devices, coalesce(sum(offers), 0) offers, coalesce(sum(misses), 0) misses,
           coalesce(sum(confirmed), 0) confirmed, coalesce(sum(unconfirmed), 0) unconfirmed
    into base from private.engine_policy_rows(6) where tag <> 'ep' || c.version;
    -- Rolled out to every phone, nothing is left beside it: the active policy before the rollout is the baseline.
    if base.offers < 30 then
        select * into a from public.engine_policies where status = 'active';
        if found and c.rollout_at is not null then
            select count(distinct driver) devices, coalesce(sum(offers), 0) offers, coalesce(sum(misses), 0) misses,
                   coalesce(sum(confirmed), 0) confirmed, coalesce(sum(unconfirmed), 0) unconfirmed
            into base from private.engine_policy_rows_between(c.rollout_at - interval '24 hours', c.rollout_at) where tag = 'ep' || a.version;
            v_base := 'before';
        end if;
        if base.offers < 30 then return 'no_baseline'; end if;
    end if;
    c_read := cand.offers::numeric / nullif(cand.offers + cand.misses, 0);
    b_read := base.offers::numeric / nullif(base.offers + base.misses, 0);
    c_conf := cand.confirmed::numeric / nullif(cand.confirmed + cand.unconfirmed, 0);
    b_conf := base.confirmed::numeric / nullif(base.confirmed + base.unconfirmed, 0);
    c_upper := private.wilson_upper(cand.confirmed, cand.confirmed + cand.unconfirmed);
    if c_read is not null and b_read is not null and c_read < b_read - 0.15 then
        v_reason := format('guard:read %s%% vs %s%%', round(c_read * 100), round(b_read * 100));
    elsif c_upper is not null and b_conf is not null and cand.confirmed + cand.unconfirmed >= 5 and c_upper < b_conf then
        v_reason := format('guard:confirmed %s%% vs %s%%', round(c_conf * 100), round(b_conf * 100));
    end if;
    if v_reason is not null then
        perform private.engine_policy_end(c.version, v_reason, null);
        insert into public.driver_notifications (driver_id, title, body, kind, action)
        select a2.user_id, 'تراجع تلقائي عن سياسة المحرك',
               format('أُوقفت السياسة %s لأن أداءها أسوأ من %s (%s). عادت الهواتف إلى السياسة السابقة.', c.version,
                      case v_base when 'fleet' then 'بقية الأسطول' else 'السياسة المعتمدة قبل طرحها' end, substr(v_reason, 7)),
               'warning', null
        from public.admins a2 where exists (select 1 from public.drivers d where d.id = a2.user_id);
        return v_reason;
    end if;

    -- Promotion: only a full rollout that held for a day, with enough taps to judge acceptance, never worse.
    if c.status <> 'rollout' or coalesce(c.rollout_pct, 0) < 100 or c.rollout_at is null or c.rollout_at > now() - interval '24 hours' then
        return 'healthy';
    end if;
    if cand.confirmed + cand.unconfirmed < 30 or c_conf is null or b_conf is null or c_read is null or b_read is null then
        return 'healthy:waiting';
    end if;
    if c_conf < b_conf or c_read < b_read - 0.02 then return 'healthy:not_better'; end if;
    v_dropped := private.engine_policy_dropped((select body from public.engine_policies where status = 'active'), c.body);
    if cardinality(v_dropped) > 0 and not c.drops_ack then return 'healthy:drops_live'; end if;
    update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || c.version
    where status = 'active';
    update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100 where version = c.version;
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_policy_promote', c.version::text, jsonb_build_object('auto', true, 'base', v_base,
            'confirmed_pct', round(c_conf * 100), 'base_confirmed_pct', round(b_conf * 100),
            'read_pct', round(c_read * 100), 'base_read_pct', round(b_read * 100)));
    perform private.engine_policy_announce();
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a2.user_id, 'اعتماد تلقائي لسياسة المحرك',
           format('اعتُمدت السياسة %s لكل الهواتف: القبول %s%% مقابل %s%%، والقراءة %s%% مقابل %s%% (%s).', c.version,
                  round(c_conf * 100), round(b_conf * 100), round(c_read * 100), round(b_read * 100),
                  case v_base when 'fleet' then 'بقية الأسطول' else 'السياسة المعتمدة قبل طرحها' end),
           'info', null
    from public.admins a2 where exists (select 1 from public.drivers d where d.id = a2.user_id);
    return 'promoted:' || c.version;
end $$;
revoke all on function private.engine_policy_guard() from public, anon, authenticated;
