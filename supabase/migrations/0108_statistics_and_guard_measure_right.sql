-- 0108: statistics that measure what they name, and a guard no noise and no single driver can sway (owner 2026-11-19:
-- «تحقق وعالج اي خلل في الإحصائيات وتحليل البيانات»; the server review of the same day).
--
-- Statistics (0093's four functions, word for word otherwise):
-- 1. Reading. «read_misses» were frames (a phone reports each read that missed, ten or more per card) while «offers»
--    were offers (new_offer, once per card), so the panel's reading rate came out 72-79% where the guard, counting
--    frames on both sides, saw 89-99% on the same rows. The misses are now given in offers: misses × offers ÷ frames read
--    (private.misses_per_offer), so offers ÷ (offers + read_misses) is the frame reading rate, the guard's.
-- 2. The fleet tab's totals (admin_app_stats without p_version) count the builds that run only; each build's tab is
--    unchanged and still lists the stopped ones.
-- 3. Turn-downs of the offer-notification path (REJECTED notif_*) stay out of the window engine's matched/turned-down
--    counts and its «why offers stop» reasons (handbook item 32).
-- Guard (0103/0107 otherwise):
-- 4. The acceptance withdrawal compared the candidate's Wilson upper bound with the baseline's point rate from as few as
--    one outcome: a good policy could be withdrawn on two lucky baseline taps. Now the baseline needs 20 outcomes and the
--    candidate's upper bound must fall below the baseline's lower bound (private.wilson_lower).
-- 5. One heavy driver could decide a verdict alone (200 weighted offers against another's two): a withdrawal or a
--    roll-back after promotion must hold without the candidate's largest driver as well.
-- 6. The fleet baseline counts only the builds the candidate can reach (its min_app_code), not older builds that read
--    and tap with other code.

create or replace function private.misses_per_offer(p_misses numeric, p_frames numeric, p_offers numeric) returns numeric
language sql immutable set search_path = pg_catalog as $$
    select case when coalesce(p_frames, 0) > 0 and coalesce(p_offers, 0) > 0 then round(p_misses * p_offers / p_frames)
                else coalesce(p_misses, 0) end
$$;
revoke all on function private.misses_per_offer(numeric, numeric, numeric) from public, anon, authenticated;

create or replace function private.wilson_lower(p_hits numeric, p_total numeric) returns numeric
language sql immutable set search_path = pg_catalog as $$
    select case when coalesce(p_total, 0) <= 0 then null else
        (p_hits / p_total + 1.9208 / p_total
         - 1.96 * sqrt(greatest(p_hits / p_total * (1 - p_hits / p_total), 0) / p_total + 0.9604 / (p_total * p_total)))
        / (1 + 3.8416 / p_total) end
$$;
revoke all on function private.wilson_lower(numeric, numeric) from public, anon, authenticated;

create or replace function private.engine_policy_rows_from(p_since timestamptz, p_until timestamptz, p_min_code integer) returns table (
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
          -- Only the builds a candidate can reach (its min_app_code): never a baseline of older builds (0108).
          and coalesce(private.app_code_of(e.app_version), 2147483647) >= coalesce(p_min_code, 0)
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
revoke all on function private.engine_policy_rows_from(timestamptz, timestamptz, integer) from public, anon, authenticated;

create or replace function private.engine_policy_rows_between(p_since timestamptz, p_until timestamptz) returns table (
    tag text, driver uuid, offers numeric, misses numeric, accepted numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    select * from private.engine_policy_rows_from(p_since, p_until, 0)
$$;
revoke all on function private.engine_policy_rows_between(timestamptz, timestamptz) from public, anon, authenticated;

drop function if exists private.engine_policy_window(text, boolean, timestamptz, timestamptz);
-- Numbers of one tag, or of every other tag among the builds the tag's policy can reach; [p_exclude] leaves one driver
-- out, [top_driver] is the one with the most offers.
create or replace function private.engine_policy_window(p_tag text, p_others boolean, p_since timestamptz, p_until timestamptz,
                                                        p_exclude uuid default null)
returns table (devices bigint, offers numeric, misses numeric, confirmed numeric, unconfirmed numeric, top_driver uuid)
language sql stable security definer set search_path = pg_catalog, public as $$
    with r as (
        select * from private.engine_policy_rows_from(p_since, p_until,
            case when p_others then coalesce((select p.min_app_code from public.engine_policies p where 'ep' || p.version = p_tag), 0) else 0 end)
        where ((not p_others and tag = p_tag) or (p_others and tag <> p_tag)) and driver is distinct from p_exclude)
    select count(distinct driver), coalesce(sum(offers), 0), coalesce(sum(misses), 0), coalesce(sum(confirmed), 0), coalesce(sum(unconfirmed), 0),
           (select driver from r group by driver order by sum(offers) desc limit 1)
    from r
$$;
revoke all on function private.engine_policy_window(text, boolean, timestamptz, timestamptz, uuid) from public, anon, authenticated;

create or replace function private.engine_policy_worse(c_offers numeric, c_misses numeric, c_conf numeric, c_unconf numeric,
                                                       b_offers numeric, b_misses numeric, b_conf numeric, b_unconf numeric) returns text
language plpgsql immutable as $$
declare cr numeric; br numeric; cc numeric; bc numeric; cu numeric; bl numeric;
begin
    cr := c_offers / nullif(c_offers + c_misses, 0);
    br := b_offers / nullif(b_offers + b_misses, 0);
    cc := c_conf / nullif(c_conf + c_unconf, 0);
    bc := b_conf / nullif(b_conf + b_unconf, 0);
    cu := private.wilson_upper(round(c_conf)::int, round(c_conf + c_unconf)::int);
    bl := private.wilson_lower(round(b_conf)::int, round(b_conf + b_unconf)::int);
    if cr is not null and br is not null and cr < br - 0.15 then return format('guard:read %s%% vs %s%%', round(cr * 100), round(br * 100)); end if;
    if cu is not null and bl is not null and c_conf + c_unconf >= 5 and b_conf + b_unconf >= 20 and cu < bl
    then return format('guard:confirmed %s%% vs %s%%', round(cc * 100), round(bc * 100)); end if;
    return null;
end $$;
revoke all on function private.engine_policy_worse(numeric, numeric, numeric, numeric, numeric, numeric, numeric, numeric) from public, anon, authenticated;

create or replace function private.engine_policy_guard() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    c public.engine_policies;
    a public.engine_policies;
    prev public.engine_policies;
    cand record; base record; pc record; pb record; cand_lo record;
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
        if v_reason is not null then
            select * into cand_lo from private.engine_policy_window('ep' || a.version, false, v_since, now(), pc.top_driver);
            if (cand_lo.devices >= 2 and private.engine_policy_worse(cand_lo.offers, cand_lo.misses, cand_lo.confirmed, cand_lo.unconfirmed,
                    pb.offers, pb.misses, pb.confirmed, pb.unconfirmed) is null)
               or (cand_lo.devices < 2 and cand_lo.offers * 3 < pc.offers) then v_reason := null; end if;
        end if;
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
            -- No single driver decides: the verdict must hold without the candidate's largest one too (0108).
            if v_reason is not null then
                select * into cand_lo from private.engine_policy_window('ep' || c.version, false, now() - interval '6 hours', now(), cand.top_driver);
                -- With two drivers left the other one alone cannot confirm: the largest may then hold two thirds at most.
                if (cand_lo.devices >= 2 and private.engine_policy_worse(cand_lo.offers, cand_lo.misses, cand_lo.confirmed, cand_lo.unconfirmed,
                        base.offers, base.misses, base.confirmed, base.unconfirmed) is null)
                   or (cand_lo.devices < 2 and cand_lo.offers * 3 < cand.offers) then v_reason := null; end if;
            end if;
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
revoke all on function private.engine_policy_guard() from public, anon, authenticated;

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
            where received_at >= v_since and ingested_by is not null and provider in ('jeeny', 'bolt', 'petra')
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

create or replace function public.admin_app_stats(p_days int default 7, p_version text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_days int := least(greatest(coalesce(p_days, 7), 1), 30);
    v_since timestamptz := now() - make_interval(days => v_days);
    v_before timestamptz := now() - make_interval(days => 2 * v_days);
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return (
        with ev as materialized (
            select received_at, (received_at at time zone 'Asia/Riyadh')::date as day, stage, reason_code, detail, event_count,
                   latency_ms, correlation_id, ingested_by, app_version, provider, target_app_version
            from public.offer_telemetry_events
            where received_at >= v_before and (p_version is null or app_version = p_version)),
        per as (
            select received_at >= v_since as is_current, day,
                   count(distinct correlation_id) filter (where stage = 'HEARTBEAT') devices,
                   count(distinct ingested_by) filter (where stage = 'HEARTBEAT' and detail ~ '(^|,)act=1(,|$)') monitoring,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                   coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0) matched,
                   coalesce(sum(event_count) filter (where (stage = 'REJECTED' and coalesce(reason_code, '') not like 'notif\_%')), 0) rejected,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0) unconfirmed,
                   private.misses_per_offer(coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                       and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0),
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0), coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)) read_misses,
                   coalesce(sum(event_count) filter (where stage = 'APP_CRASH'), 0) crashes,
                   coalesce(sum(event_count) filter (where stage = 'PROCESS_EXIT' and reason_code not in
                       ('user_requested', 'user_stopped', 'crash', 'anr', 'exit_self', 'package_updated', 'package_state', 'init_failure')), 0) kills,
                   coalesce(sum(event_count) filter (where stage = 'PROCESS_EXIT' and reason_code = 'anr'), 0) freezes,
                   percentile_disc(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p50,
                   percentile_disc(0.9) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p90
            -- The fleet totals count the builds that run only; a build's own tab counts that build (0108).
            from ev where p_version is not null or private.app_build_runs(app_version)
            group by grouping sets ((received_at >= v_since, day), (received_at >= v_since))),
        totals as (
            select is_current, devices, monitoring, offers, matched, rejected, taps, confirmed, unconfirmed, read_misses, crashes, kills, freezes, tap_p50, tap_p90
            from per where day is null)
        select jsonb_build_object(
            'days', v_days,
            'version', p_version,
            -- Every Sabbaq build of the period, for the tabs: always the whole fleet's list, whichever build is shown.
            'builds', coalesce((select jsonb_agg(b order by b.running desc, b.code desc nulls last, b.devices desc) from (
                select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                       count(distinct correlation_id) filter (where stage = 'HEARTBEAT') devices
                from public.offer_telemetry_events
                where received_at >= v_since and app_version is not null
                group by app_version
                having count(*) filter (where stage in ('HEARTBEAT', 'OFFER_DETECTED', 'CLICK_RESULT')) > 0
                order by 4 desc limit 8) b), '[]'::jsonb),
            'current', (select to_jsonb(t) - 'is_current' from totals t where t.is_current),
            'previous', (select to_jsonb(t) - 'is_current' from totals t where not t.is_current),
            'daily', coalesce((select jsonb_agg(to_jsonb(p) - 'is_current' order by p.day) from per p where p.is_current and p.day is not null), '[]'::jsonb),
            -- Each Sabbaq build's efficiency in the period (0080, owner 2026-11-12: «اجعل إحصائيات حسب إصدار النسخة»):
            -- one total mixed the build the forced update stopped with the ones that run. [running] = at or above the
            -- forced minimum (app_code_of, 0076); a name without a stamp counts as running.
            'by_version', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last, v.devices desc) from (
                select app_version, private.app_code_of(app_version) code,
                       private.app_build_runs(app_version) running,
                       count(distinct correlation_id) filter (where stage = 'HEARTBEAT') devices,
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                       private.misses_per_offer(coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                           and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0),
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0), coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)) read_misses,
                       coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                       coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                       percentile_disc(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p50
                from ev where received_at >= v_since and app_version is not null
                group by app_version
                having count(*) filter (where stage in ('HEARTBEAT', 'OFFER_DETECTED', 'CLICK_RESULT')) > 0
                order by 4 desc limit 8) v), '[]'::jsonb),
            'versions', coalesce((select jsonb_agg(v order by v.devices desc) from (
                select app_version, count(distinct correlation_id) devices from ev
                where received_at >= now() - interval '24 hours' and stage = 'HEARTBEAT' and app_version is not null
                group by app_version order by 2 desc limit 6) v), '[]'::jsonb),
            -- Each ride-app version's taps and confirmations over 48 hours: a new version that breaks accepting
            -- (Jeeny 24.1.0, 2026-11-08: 29 taps, none confirmed) shows here within the hour, not from complaints.
            -- Only the builds that run (0081): the stopped build's misses made Jeeny 24.1.0 look broken.
            'ride_versions', coalesce((select jsonb_agg(r order by r.first_seen desc) from (
                select provider, target_app_version, min(received_at) first_seen, count(distinct ingested_by) drivers,
                       coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                       coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed
                from ev where received_at >= now() - interval '48 hours' and target_app_version is not null
                  and provider in ('jeeny', 'bolt', 'petra')
                  and (p_version is not null or private.app_build_runs(app_version))
                group by provider, target_app_version having count(*) filter (where stage = 'CLICK_RESULT') > 0
                order by min(received_at) desc limit 12) r), '[]'::jsonb),
            -- Screen profiles (schema 5): how each one did on the phones ("pf:<live|block|agree|differ>:<id>").
            'profiles', coalesce((select jsonb_agg(f order by f.n desc) from (
                select split_part(reason_code, ':', 3) id, split_part(reason_code, ':', 2) outcome, sum(event_count) n,
                       count(distinct ingested_by) drivers
                from ev where received_at >= v_since and stage = 'ACCEPT_LEARNED' and reason_code like 'pf:%'
                group by 1, 2 order by 3 desc limit 40) f), '[]'::jsonb),
            'members', jsonb_build_object(
                'new', (select count(*) from public.drivers where created_at >= v_since),
                'new_before', (select count(*) from public.drivers where created_at >= v_before and created_at < v_since),
                'subscribed', (select count(*) from public.drivers where pro_until > now()),
                'trial', (select count(*) from public.drivers where trial_until > now() and (pro_until is null or pro_until <= now()))),
            'login_failures', jsonb_build_object(
                'current', (select count(*) from private.login_failures where at >= v_since),
                'previous', (select count(*) from private.login_failures where at >= v_before and at < v_since))
        ) from (select 1) one
    );
end $$;

create or replace function public.admin_offer_telemetry_overview(p_since timestamptz default now() - interval '24 hours') returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return jsonb_build_object(
        'since', p_since,
        -- The fleet's tap time from the builds that run; each build's own line in "by_version".
        'response_ms', (select jsonb_build_object(
                'p50', percentile_cont(0.5) within group (order by latency_ms),
                'p90', percentile_cont(0.9) within group (order by latency_ms),
                'samples', count(*))
            from public.offer_telemetry_events
            where occurred_at >= p_since and stage = 'CLICK_RESULT' and latency_ms is not null and private.app_build_runs(app_version)),
        'by_version', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last) from (
                select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                       count(distinct correlation_id) devices,
                       percentile_cont(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p50,
                       percentile_cont(0.9) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p90,
                       count(*) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) samples
                from public.offer_telemetry_events
                where occurred_at >= p_since and app_version is not null
                group by app_version order by count(distinct correlation_id) desc limit 8) v), '[]'::jsonb),
        'funnel', coalesce((select jsonb_agg(jsonb_build_object('stage', stage, 'reason_code', reason_code, 'count', total, 'devices', devices) order by total desc)
            from (select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices
                  from public.offer_telemetry_events where occurred_at >= p_since
                  group by stage, reason_code order by sum(event_count) desc limit 100) f), '[]'::jsonb),
        'devices', coalesce((select jsonb_agg(d order by d.last_seen desc)
            from (select correlation_id, max(occurred_at) last_seen, max(app_version) app_version,
                         max(target_app_version) target_app_version, sum(event_count) events,
                         (array_agg(detail order by occurred_at desc) filter (where stage = 'HEARTBEAT'))[1] last_heartbeat
                  from public.offer_telemetry_events where occurred_at >= p_since
                  group by correlation_id order by max(occurred_at) desc limit 50) d), '[]'::jsonb),
        -- Every device of the period by its latest heartbeat (private.live_state, 0020): watching now, connected with
        -- monitoring off, silent for over 12 minutes; and how many of them have the accessibility service off.
        'states', (select jsonb_build_object(
                'devices', count(*),
                'monitoring', count(*) filter (where private.live_state(h.at, h.detail) = 'monitoring'),
                'online', count(*) filter (where private.live_state(h.at, h.detail) = 'online'),
                'offline', count(*) filter (where private.live_state(h.at, h.detail) in ('offline', 'never')),
                'a11y_off', count(*) filter (where h.detail ~ '(^|,)a11y=0(,|$)'))
            from (select distinct on (correlation_id) correlation_id, received_at at, detail
                  from public.offer_telemetry_events
                  where received_at >= p_since and stage = 'HEARTBEAT' and coalesce(detail, '') not like 'diag:%'
                  order by correlation_id, received_at desc) h),
        -- The offers' way, the builds that run only: seen, matched or refused by the driver's conditions, tapped,
        -- confirmed; reads that failed on a real offer (not a screen that is no offer); taps the gate held back.
        'pipeline', (select jsonb_build_object(
                'offers', coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0),
                'read_misses', private.misses_per_offer(coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                    and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0),
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0), coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)),
                'matched', coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0),
                'rejected', coalesce(sum(event_count) filter (where (stage = 'REJECTED' and coalesce(reason_code, '') not like 'notif\_%')), 0),
                'blocked', coalesce(sum(event_count) filter (where stage = 'GATE_BLOCKED'), 0),
                'taps', coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0),
                'confirmed', coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0),
                'unconfirmed', coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0),
                'drivers', count(distinct ingested_by) filter (where stage = 'OFFER_DETECTED'))
            from public.offer_telemetry_events
            where received_at >= p_since and private.app_build_runs(app_version)),
        -- Why offers stop, the five largest of each kind, with how many devices each touches.
        'reasons', coalesce((select jsonb_agg(r order by r.stage, r.total desc) from (
                select stage, reason_code, total, devices from (
                    select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices,
                           row_number() over (partition by stage order by sum(event_count) desc) n
                    from public.offer_telemetry_events
                    where received_at >= p_since and private.app_build_runs(app_version)
                      and ((stage in ('REJECTED', 'GATE_BLOCKED') and coalesce(reason_code, '') not like 'notif\_%')
                           or (stage = 'OFFER_NOT_PARSED' and coalesce(reason_code, '') not in
                               ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')))
                    group by stage, reason_code) x
                where n <= 5) r), '[]'::jsonb)
    );
end $$;

create or replace function public.admin_version_report(p_since timestamptz default now() - interval '7 days') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'since', p_since,
        'versions', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last, v.last_seen desc) from (
            select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                   count(distinct correlation_id) devices, count(distinct ingested_by) drivers,
                   min(received_at) first_seen, max(received_at) last_seen,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED'), 0) offer_frames,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) offers,
                   coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0) accepted,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0) unconfirmed,
                   coalesce(sum(event_count) filter (where (stage = 'REJECTED' and coalesce(reason_code, '') not like 'notif\_%')), 0) rejected_by_conditions,
                   private.misses_per_offer(coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                       and coalesce(reason_code, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0),
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0), coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)) read_misses,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_NOT_PARSED'
                       and reason_code in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')), 0) other_screens,
                   coalesce(sum(event_count) filter (where stage = 'APP_CRASH'), 0) crashes,
                   coalesce(sum(event_count) filter (where stage = 'PROCESS_EXIT' and reason_code not in ('user_requested', 'user_stopped', 'crash', 'anr', 'exit_self', 'package_updated', 'package_state', 'init_failure')), 0) system_kills,
                   percentile_disc(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) tap_p50_ms
            from public.offer_telemetry_events where received_at >= p_since
            group by app_version) v), '[]'::jsonb),
        'exit_reasons', coalesce((select jsonb_agg(e order by e.count desc) from (
            select app_version, reason_code, sum(event_count) count from public.offer_telemetry_events
            where received_at >= p_since and stage = 'PROCESS_EXIT' group by 1, 2) e), '[]'::jsonb),
        'manufacturers', coalesce((select jsonb_agg(m order by m.devices desc) from (
            select dev.manufacturer, count(*) devices, count(*) filter (where dev.at_risk) at_risk,
                   coalesce(sum(k.kills), 0) system_kills
            from (select correlation_id, max(substring(detail from 'mf=([a-z0-9]+)')) manufacturer,
                         bool_or(detail like '%hib=1%' or detail ~ 'bkt=[rx]') at_risk
                  from public.offer_telemetry_events
                  where received_at >= p_since and stage = 'DEVICE_INFO' and detail is not null
                  group by correlation_id) dev
            left join (select correlation_id, sum(event_count) kills from public.offer_telemetry_events
                       where received_at >= p_since and stage = 'PROCESS_EXIT'
                         and reason_code not in ('user_requested', 'user_stopped', 'crash', 'anr', 'exit_self', 'package_updated', 'package_state', 'init_failure')
                       group by correlation_id) k on k.correlation_id = dev.correlation_id
            group by dev.manufacturer) m), '[]'::jsonb));
end $$;
