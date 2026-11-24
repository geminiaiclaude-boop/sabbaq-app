-- 0112: the four findings of the 2026-11-19 server review that needed a redesign (owner: «نفذ بقيت أربع نتائج تحتاج
-- إعادة تصميم»).
--
-- A. A build ran or not by the forced minimum IN FORCE THEN. app_build_runs read today's minimum, so raising it emptied
--    every past window of the builds that ran in it: the guard's «before» baseline found no rows and a just-promoted
--    bad policy was never rolled back; the statistics' previous period shrank. private.min_version_history keeps each
--    minimum from the moment it is set (a trigger on app_config; today's value stands for the time before), and
--    private.app_build_ran(name, at) is used by the guard's rows and the fleet totals. The «running» label of a build
--    tab stays today's.
-- B. The guard's watch after a promotion ran only while no candidate was out, and for 48 hours whatever its evidence:
--    a second rollout two hours later stopped it, and a quiet weekend never judged it. It now runs every tick, a
--    candidate out or not, until judged on its evidence (48 hours at least, 7 days at most).
-- C. The schema ladder in engine_policy_errors was one hand-written block per schema: a key added to its schemaN list
--    but forgotten in its block passed with a lower schema and reached older phones, which refused the whole policy.
--    One generic rule now covers every schemaN_keys/lists/switches list of the spec, wherever the key is.
-- D. Places were cached by their text alone, whoever asked: a street name first resolved in Jeddah answered Riyadh with
--    Jeddah's points, which the phone drops, so it was never resolved there. The cache key now carries the asker's
--    half-degree cell; the old text-only entry still serves where one of its points is within a degree. Unused Google
--    entries go after 90 days (last_hit_at).

-- A.
create table if not exists private.min_version_history (
    effective_at timestamptz primary key,
    min_code integer not null
);
alter table private.min_version_history enable row level security;
revoke all on private.min_version_history from public, anon, authenticated;
insert into private.min_version_history (effective_at, min_code)
values ('-infinity', coalesce(public.config_int('min_version_code'), 1)) on conflict do nothing;

create or replace function private.min_version_record() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.key = 'min_version_code' and (tg_op = 'INSERT' or new.value is distinct from old.value) then
        insert into private.min_version_history (effective_at, min_code)
        values (now(), coalesce((new.value #>> '{}')::integer, 1))
        on conflict (effective_at) do update set min_code = excluded.min_code;
    end if;
    return new;
end $$;
revoke all on function private.min_version_record() from public, anon, authenticated;
drop trigger if exists app_config_min_version_history on public.app_config;
create trigger app_config_min_version_history after insert or update on public.app_config
    for each row execute function private.min_version_record();

create or replace function private.app_build_ran(p_name text, p_at timestamptz) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(private.app_code_of(p_name), 2147483647) >= coalesce(
        (select h.min_code from private.min_version_history h where h.effective_at <= p_at order by h.effective_at desc limit 1),
        public.config_int('min_version_code'), 1)
$$;
revoke all on function private.app_build_ran(text, timestamptz) from public, anon, authenticated;

-- D.
alter table public.geocode_cache add column if not exists last_hit_at timestamptz;
alter table public.geocode_cache drop constraint if exists geocode_cache_key_check;
alter table public.geocode_cache add constraint geocode_cache_key_check check (char_length(key) between 1 and 240);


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
          and private.app_build_ran(e.app_version, e.received_at)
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
            from ev where p_version is not null or private.app_build_ran(app_version, received_at)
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

create or replace function private.engine_policy_guard() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    c public.engine_policies;
    a public.engine_policies;
    prev public.engine_policies;
    cand record; base record; pc record; pb record; cand_lo record; v_watch text;
    v_reason text; v_base text := 'fleet'; v_span interval; v_dropped text[]; v_since timestamptz;
    c_read numeric; b_read numeric; c_conf numeric; b_conf numeric; v_outcomes numeric := 0;
begin
    -- One writer of engine_policies at a time: the guard (every 10 min) and the self-repair (every 30) meet at :00 and :30.
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    select * into a from public.engine_policies where status = 'active';
    select * into c from public.engine_policies where status in ('pilot', 'rollout');

    -- Watch (0112): every tick, a candidate out or not, a promoted policy against the one it replaced, until it has
    -- been judged on its evidence (48 hours at least, 7 days at most); a rollback ends the tick.
    if a.version is not null and a.promoted_at is not null and a.promoted_at > now() - interval '7 days' then
        select * into prev from public.engine_policies where status = 'retired' and end_reason = 'replaced:' || a.version
        order by ended_at desc limit 1;
        if prev.version is not null then
            v_since := coalesce(a.rollout_at, a.promoted_at);
            select * into pc from private.engine_policy_window('ep' || a.version, false, v_since, now());
            v_span := least(greatest(now() - v_since, interval '24 hours'), interval '7 days');
            select * into pb from private.engine_policy_window('ep' || prev.version, false, v_since - v_span, v_since);
            if pc.offers < 30 or pc.devices < 2 or pb.offers < 30 then
                v_watch := 'watching';
            else
                v_reason := private.engine_policy_worse(pc.offers, pc.misses, pc.confirmed, pc.unconfirmed, pb.offers, pb.misses, pb.confirmed, pb.unconfirmed);
                if v_reason is not null then
                    select * into cand_lo from private.engine_policy_window('ep' || a.version, false, v_since, now(), pc.top_driver);
                    if (cand_lo.devices >= 2 and private.engine_policy_worse(cand_lo.offers, cand_lo.misses, cand_lo.confirmed, cand_lo.unconfirmed,
                            pb.offers, pb.misses, pb.confirmed, pb.unconfirmed) is null)
                       or (cand_lo.devices < 2 and cand_lo.offers * 3 < pc.offers) then v_reason := null; end if;
                end if;
                if v_reason is not null then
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
                if a.promoted_at > now() - interval '48 hours' then v_watch := 'watching'; end if;
            end if;
        end if;
    end if;
    if c.version is null then return coalesce(v_watch, 'no_candidate'); end if;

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

create or replace function private.engine_policy_errors(p_body jsonb) returns text[]
language plpgsql immutable set search_path = pg_catalog, public as $$
declare
    s jsonb := private.engine_policy_spec();
    e text[] := '{}';
    k text; v jsonb; kind text; part text; item jsonb; n numeric; v_schema int := 1;
begin
    if p_body is null or jsonb_typeof(p_body) <> 'object' then return array['body']; end if;
    if octet_length(p_body::text) > 60000 then return array['too_large']; end if;
    for k in select jsonb_object_keys(p_body) loop
        if k not in ('schema', 'lists', 'timing', 'switches', 'reading', 'tap', 'profiles', 'zones', 'decision', 'code') then e := e || ('unknown:' || k); end if;
    end loop;
    if p_body ? 'schema' then
        if p_body -> 'schema' not in ('1'::jsonb, '2'::jsonb, '3'::jsonb, '4'::jsonb, '5'::jsonb, '6'::jsonb, '7'::jsonb, '8'::jsonb, '9'::jsonb, '10'::jsonb, '11'::jsonb, '12'::jsonb) then e := e || 'schema'::text; v_schema := null;
        else v_schema := (p_body ->> 'schema')::int; end if;
    end if;
    if v_schema in (1, 2) and jsonb_typeof(p_body -> 'switches') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'switches') x
        where x in (select jsonb_array_elements_text(s -> 'schema3_switches'))) then
        e := e || 'schema'::text;
    end if;
    if v_schema in (1, 2, 3) and exists (
        select 1 from unnest(array['lists', 'timing', 'switches']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema4_keys')))) then
        e := e || 'schema'::text;
    end if;
    -- Phones of schema 4 and below refuse "tap" and "profiles": a policy using them is schema 5.
    if v_schema in (1, 2, 3, 4) and (p_body ? 'tap' or p_body ? 'profiles' or p_body ? 'zones') then e := e || 'schema_needs_5'::text; end if;
    -- Phones of schema 5 and below refuse "decision": a policy using it is schema 6.
    if v_schema in (1, 2, 3, 4, 5) and (p_body ? 'decision' or exists (
        select 1 from unnest(array['lists', 'timing']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema6_keys')))))
    then e := e || 'schema_needs_6'::text; end if;
    -- Phones of schema 6 and below refuse the semantic tap cap: a policy using it is schema 7.
    if v_schema in (1, 2, 3, 4, 5, 6) and jsonb_typeof(p_body -> 'timing') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'timing') x where x in (select jsonb_array_elements_text(s -> 'schema7_keys')))
    then e := e || 'schema_needs_7'::text; end if;
    -- Phones of schema 7 and below refuse the place wait, the two rules and the street lists: a policy using one is schema 8.
    if v_schema in (1, 2, 3, 4, 5, 6, 7) and exists (
        select 1 from unnest(array['decision', 'lists']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema8_keys'))))
    then e := e || 'schema_needs_8'::text; end if;
    -- Phones of schema 8 and below refuse turbo's condition rule: a policy using it is schema 9.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8) and jsonb_typeof(p_body -> 'decision') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'decision') x where x in (select jsonb_array_elements_text(s -> 'schema9_keys')))
    then e := e || 'schema_needs_9'::text; end if;
    -- Phones of schema 9 and below refuse "code": a policy carrying an engine package is schema 10.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9) and p_body ? 'code' then e := e || 'schema_needs_10'::text; end if;
    -- Phones of schema 10 and below refuse the notification path's switch and wait: a policy using one is schema 11.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9, 10) and exists (
        select 1 from unnest(array['timing', 'switches']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema11_keys'))))
    then e := e || 'schema_needs_11'::text; end if;
    -- Phones of schema 11 and below refuse the needless-wait rule: a policy using it is schema 12.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11) and exists (
        select 1 from unnest(array['decision', 'timing']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema12_keys'))))
    then e := e || 'schema_needs_12'::text; end if;
    -- The engine package: exactly its six keys, an https .js link, a SHA-256, a base64 signature (EnginePolicy.parseCode).
    if p_body ? 'code' then
        v := p_body -> 'code';
        if jsonb_typeof(v) <> 'object' then e := e || 'code'::text;
        elsif (select array_agg(x order by x) from jsonb_object_keys(v) x) <> array['api', 'mode', 'sha256', 'sig', 'url', 'version'] then e := e || 'code:keys'::text;
        else
            if jsonb_typeof(v -> 'version') <> 'number' or (v ->> 'version') !~ '^[0-9]+$'
               or (v ->> 'version')::numeric not between (s #>> '{code,version,0}')::numeric and (s #>> '{code,version,1}')::numeric then e := e || 'code:version'::text; end if;
            if jsonb_typeof(v -> 'api') <> 'number' or (v ->> 'api') !~ '^[0-9]+$'
               or (v ->> 'api')::numeric not between (s #>> '{code,api,0}')::numeric and (s #>> '{code,api,1}')::numeric then e := e || 'code:api'::text; end if;
            if jsonb_typeof(v -> 'url') <> 'string' or length(v ->> 'url') > (s #>> '{code,max_url}')::int or (v ->> 'url') !~ '^https://\S+\.js$' then e := e || 'code:url'::text; end if;
            if jsonb_typeof(v -> 'sha256') <> 'string' or (v ->> 'sha256') !~ '^[0-9a-f]{64}$' then e := e || 'code:sha256'::text; end if;
            if jsonb_typeof(v -> 'sig') <> 'string' or length(v ->> 'sig') > (s #>> '{code,max_sig}')::int or (v ->> 'sig') !~ '^[A-Za-z0-9+/]+={0,2}$' then e := e || 'code:sig'::text; end if;
            if jsonb_typeof(v -> 'mode') <> 'string' or not ((s -> 'code' -> 'modes') ? (v ->> 'mode')) then e := e || 'code:mode'::text; end if;
        end if;
    end if;
    -- A policy using a schema-2 part must say so, so that it is never served to older phones.
    if v_schema = 1 and (p_body ? 'reading' or (jsonb_typeof(p_body -> 'lists') = 'object' and exists (
            select 1 from jsonb_object_keys(p_body -> 'lists') x
            where x in (select jsonb_array_elements_text(s -> 'schema2_lists')))))
    then e := e || 'schema_needs_2'::text; end if;

    if p_body ? 'lists' then
        if jsonb_typeof(p_body -> 'lists') <> 'object' then e := e || 'lists'::text;
        else for k, v in select * from jsonb_each(p_body -> 'lists') loop
            kind := s -> 'lists' ->> k;
            if kind is null then e := e || ('unknown_list:' || k); continue; end if;
            if jsonb_typeof(v) <> 'object' or exists (select 1 from jsonb_object_keys(v) x where x not in ('add', 'remove')) then
                e := e || ('list:' || k); continue;
            end if;
            foreach part in array array['add', 'remove'] loop
                if not v ? part or v -> part = 'null'::jsonb then continue; end if;
                if jsonb_typeof(v -> part) <> 'array' or jsonb_array_length(v -> part) > (s ->> 'max_entries')::int then
                    e := e || ('list:' || k); continue;
                end if;
                for item in select * from jsonb_array_elements(v -> part) loop
                    if jsonb_typeof(item) <> 'string'
                       or (kind = 'id' and (item #>> '{}') !~ '^[A-Za-z0-9_]{1,64}$')
                       or (kind = 'package' and (char_length(item #>> '{}') not between 3 and 100
                            or (item #>> '{}') !~ '^[A-Za-z][A-Za-z0-9_]*([.][A-Za-z][A-Za-z0-9_]*)+$'
                            -- Only the ride app's own name: never another app (EnginePolicy.packageOk).
                            or lower(item #>> '{}') ~ '^(app[.]sabbaq|android|com[.]android|com[.]google|com[.]samsung|com[.]miui|com[.]huawei)([.]|$)'
                            or not exists (select 1 from jsonb_array_elements_text(s -> 'package_vendors' -> k) w
                                           where position(w in lower(item #>> '{}')) > 0)))
                       or (kind = 'word' and (char_length(btrim(item #>> '{}')) = 0
                            or char_length(btrim(item #>> '{}')) > (s ->> 'max_word')::int
                            or (item #>> '{}') ~ '[[:cntrl:]]')) then
                        e := e || ('entry:' || k); exit;
                    end if;
                end loop;
            end loop;
        end loop; end if;
    end if;

    if p_body ? 'timing' then
        if jsonb_typeof(p_body -> 'timing') <> 'object' then e := e || 'timing'::text;
        else for k, v in select * from jsonb_each(p_body -> 'timing') loop
            if k = 'reread_delays_ms' then
                if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'reread' ->> 2)::int
                   or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'number'
                              or (x #>> '{}')::numeric <> trunc((x #>> '{}')::numeric)
                              or (x #>> '{}')::numeric not between (s -> 'reread' ->> 0)::numeric and (s -> 'reread' ->> 1)::numeric) then
                    e := e || 'timing:reread_delays_ms'::text;
                end if;
            elsif s -> 'timing' ? k then
                if jsonb_typeof(v) <> 'number' then e := e || ('timing:' || k); continue; end if;
                n := (v #>> '{}')::numeric;
                if n <> trunc(n) or n not between (s -> 'timing' -> k ->> 0)::numeric and (s -> 'timing' -> k ->> 1)::numeric then
                    e := e || ('timing:' || k);
                end if;
            else e := e || ('unknown_timing:' || k);
            end if;
        end loop; end if;
    end if;

    if p_body ? 'switches' then
        if jsonb_typeof(p_body -> 'switches') <> 'object' then e := e || 'switches'::text;
        else for k, v in select * from jsonb_each(p_body -> 'switches') loop
            if not (s -> 'switches') ? k then e := e || ('unknown_switch:' || k);
            elsif jsonb_typeof(v) <> 'boolean' then e := e || ('switch:' || k);
            end if;
        end loop; end if;
    end if;

    if p_body ? 'reading' then
        if jsonb_typeof(p_body -> 'reading') <> 'object' then e := e || 'reading'::text;
        else
            for k in select jsonb_object_keys(p_body -> 'reading') loop
                if k not in ('jeeny_missing_minutes', 'unknown_time', 'jeeny_time_phrases') then e := e || ('unknown_reading:' || k); end if;
            end loop;
            v := p_body -> 'reading' -> 'jeeny_missing_minutes';
            if v is not null and not (
                 v in ('"skip"'::jsonb, '"unknown"'::jsonb)
                 or (jsonb_typeof(v) = 'number' and (v #>> '{}') ~ '^[0-9]+$' and (v #>> '{}')::numeric <= (s -> 'reading' ->> 'max_fixed_minutes')::numeric))
            then e := e || 'reading:jeeny_missing_minutes'::text; end if;
            v := p_body -> 'reading' -> 'unknown_time';
            if v is not null and v not in ('"pass"'::jsonb, '"fail"'::jsonb) then e := e || 'reading:unknown_time'::text; end if;
            v := p_body -> 'reading' -> 'jeeny_time_phrases';
            if v is not null and (jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'reading' ->> 'max_phrases')::int
                 or exists (select 1 from jsonb_array_elements(v) x where
                      jsonb_typeof(x) <> 'object'
                      or exists (select 1 from jsonb_object_keys(x) y where y not in ('text', 'minutes'))
                      or jsonb_typeof(x -> 'text') is distinct from 'string'
                      or char_length(btrim(x ->> 'text')) not between 1 and (s ->> 'max_word')::int
                      or (x ->> 'text') ~ '[[:cntrl:]]'
                      or jsonb_typeof(x -> 'minutes') is distinct from 'number'
                      or (x ->> 'minutes') !~ '^[0-9]+$'
                      or (x ->> 'minutes')::numeric > (s -> 'reading' ->> 'max_phrase_minutes')::numeric))
            then e := e || 'reading:jeeny_time_phrases'::text; end if;
        end if;
    end if;

    if p_body ? 'tap' then
        if jsonb_typeof(p_body -> 'tap') <> 'object' then e := e || 'tap'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'tap') loop
                if k = 'climb_hops' then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'tap' -> 'climb_hops' ->> 0)::numeric and (s -> 'tap' -> 'climb_hops' ->> 1)::numeric
                    then e := e || 'tap:climb_hops'::text; end if;
                elsif k = 'max_target_share' then
                    if jsonb_typeof(v) <> 'number'
                       or (v #>> '{}')::numeric not between (s -> 'tap' -> 'max_target_share' ->> 0)::numeric and (s -> 'tap' -> 'max_target_share' ->> 1)::numeric
                    then e := e || 'tap:max_target_share'::text; end if;
                elsif k = 'methods' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) = 0 or jsonb_array_length(v) > 3
                       or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'string'
                                  or not (s -> 'tap' -> 'methods') ? (x #>> '{}'))
                       or (select count(distinct x #>> '{}') from jsonb_array_elements(v) x) <> jsonb_array_length(v)
                    then e := e || 'tap:methods'::text; end if;
                else e := e || ('unknown_tap:' || k);
                end if;
            end loop;
        end if;
    end if;

    if p_body ? 'zones' then
        if jsonb_typeof(p_body -> 'zones') <> 'object' then e := e || 'zones'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'zones') loop
                if k = 'geocode_order' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) = 0
                       or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'string' or not (s -> 'zones' -> 'geocode_order') ? (x #>> '{}'))
                       or (select count(distinct x #>> '{}') from jsonb_array_elements(v) x) <> jsonb_array_length(v)
                    then e := e || 'zones:geocode_order'::text; end if;
                elsif (s -> 'zones') ? k then
                    if jsonb_typeof(v) <> 'number'
                       or (k in ('verdict_ttl_ms', 'corridor_every_ms') and (v #>> '{}') !~ '^[0-9]+$')
                       or (v #>> '{}')::numeric not between (s -> 'zones' -> k ->> 0)::numeric and (s -> 'zones' -> k ->> 1)::numeric
                    then e := e || ('zones:' || k); end if;
                else e := e || ('unknown_zones:' || k);
                end if;
            end loop;
        end if;
    end if;

    -- Profiles: the envelope here (count, keys, app, mode, kind, ids, sizes); every phone checks each selector
    -- and refuses the whole policy on any fault, keeping the one it had (docs/REMOTE_ENGINE_V5.md).
    if p_body ? 'profiles' then
        if jsonb_typeof(p_body -> 'profiles') <> 'array' or jsonb_array_length(p_body -> 'profiles') > (s -> 'profiles' ->> 'max')::int then
            e := e || 'profiles'::text;
        else
            for item in select * from jsonb_array_elements(p_body -> 'profiles') loop
                if jsonb_typeof(item) <> 'object'
                   or exists (select 1 from jsonb_object_keys(item) x where not (s -> 'profiles' -> 'keys') ? x)
                   or coalesce(item ->> 'id', '') !~ '^[a-z0-9_]{1,32}$'
                   or not (s -> 'profiles' -> 'apps') ? coalesce(item ->> 'app', '')
                   or (item ? 'mode' and not (s -> 'profiles' -> 'modes') ? coalesce(item ->> 'mode', ''))
                   or (item ? 'kind' and not (s -> 'profiles' -> 'kinds') ? coalesce(item ->> 'kind', ''))
                   or jsonb_typeof(item -> 'when') is distinct from 'array'
                   or jsonb_array_length(item -> 'when') not between 1 and (s -> 'profiles' ->> 'max_selectors')::int
                   or (coalesce(item ->> 'kind', 'offer') = 'offer' and coalesce(item ->> 'mode', 'shadow') <> 'block'
                       and jsonb_typeof(item -> 'accept') is distinct from 'object')
                then e := e || ('profile:' || coalesce(item ->> 'id', '?')); end if;
            end loop;
            if (select count(distinct x ->> 'id') from jsonb_array_elements(p_body -> 'profiles') x) <> jsonb_array_length(p_body -> 'profiles') then
                e := e || 'profiles:duplicate_id'::text;
            end if;
        end if;
    end if;
    if p_body ? 'decision' then
        if jsonb_typeof(p_body -> 'decision') <> 'object' then e := e || 'decision'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'decision') loop
                if k in ('destination_hold_ms', 'zone_hold_ms') then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'decision' -> k ->> 0)::numeric
                                                       and (s -> 'decision' -> k ->> 1)::numeric
                    then e := e || ('decision:' || k); end if;
                elsif k in ('max_holds', 'clock_tamper_hours', 'zone_holds') then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'decision' -> k ->> 0)::numeric and (s -> 'decision' -> k ->> 1)::numeric
                    then e := e || ('decision:' || k); end if;
                elsif (s -> 'decision' -> 'flags') ? k then
                    if jsonb_typeof(v) <> 'boolean' then e := e || ('decision:' || k); end if;
                elsif k = 'place_terms' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'decision' -> 'place_terms' ->> 'max_groups')::int
                       or exists (select 1 from jsonb_array_elements(v) g where
                            jsonb_typeof(g) <> 'array'
                            or jsonb_array_length(g) not between (s -> 'decision' -> 'place_terms' -> 'group' ->> 0)::int
                                                             and (s -> 'decision' -> 'place_terms' -> 'group' ->> 1)::int
                            or exists (select 1 from jsonb_array_elements(g) w where
                                 jsonb_typeof(w) <> 'string'
                                 or char_length(btrim(w #>> '{}')) not between (s -> 'decision' -> 'place_terms' -> 'word' ->> 0)::int
                                                                         and (s -> 'decision' -> 'place_terms' -> 'word' ->> 1)::int
                                 or (w #>> '{}') ~ '[[:cntrl:]]'))
                    then e := e || 'decision:place_terms'::text; end if;
                else e := e || ('unknown_decision:' || k);
                end if;
            end loop;
        end if;
    end if;
    -- Every key a schema added, wherever it is (a section, a list, a timing, a switch, a decision flag), asks for that
    -- schema at least: one rule over the spec's schemaN_keys lists, so a key added to its list is never served to older
    -- phones even if its schema's own check above forgets it (0112). Duplicates of the checks above are dropped.
    for kind in select jsonb_object_keys(s) loop
        if kind !~ '^schema[0-9]+_(keys|lists|switches)$' then continue; end if;
        n := substring(kind from '^schema([0-9]+)_')::int;
        if v_schema is not null and v_schema < n and exists (
            select 1 from jsonb_array_elements_text(s -> kind) want
            where p_body ? want
               or exists (select 1 from unnest(array['lists', 'timing', 'switches', 'decision', 'reading']) sect
                          where jsonb_typeof(p_body -> sect) = 'object' and (p_body -> sect) ? want))
           and not (('schema_needs_' || n) = any (e)) and not ('schema' = any (e)) then
            e := e || ('schema_needs_' || n);
        end if;
    end loop;
    return e;
end $$;

create or replace function public.geocode_resolve(p_key text, p_text text, p_lat double precision default null,
                                                  p_lng double precision default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_key text := private.geocode_fold(p_text);
    v_points jsonb;
    v_settings private.geocode_settings;
    v_month integer;
    v_today integer;
    v_bounds text;
    v_lat double precision;
    v_lng double precision;
    v_result jsonb;
    v_cell text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'not_eligible' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) then raise exception 'unregistered' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        raise exception 'not_eligible' using errcode = '42501';
    end if;
    if p_text is null or char_length(btrim(p_text)) not between 1 and 300 or char_length(v_key) not between 1 and 200 then
        raise exception 'invalid_address' using errcode = '22023';
    end if;

    select * into v_settings from private.geocode_settings where id;
    insert into private.geocode_usage (driver_id, day, lookups) values (v_uid, current_date, 1)
    on conflict (driver_id, day) do update set lookups = private.geocode_usage.lookups + 1
    returning lookups into v_today;
    if v_today > coalesce(v_settings.driver_daily_cap, 0) then
        return jsonb_build_object('status', 'unavailable', 'reason', 'driver_cap');
    end if;

    -- A place is cached per half-degree cell of the asker (0112): «King Fahd Rd» of Jeddah is not Riyadh's. The old
    -- text-only entry still serves where one of its points lies within a degree of the asker, as the phone keeps them.
    if p_lat is not null and p_lng is not null and p_lat between -90 and 90 and p_lng between -180 and 180 then
        v_lat := round(p_lat * 2) / 2.0;
        v_lng := round(p_lng * 2) / 2.0;
        v_cell := v_key || '@' || v_lat || ',' || v_lng;
    end if;
    update public.geocode_cache set hits = hits + 1, last_hit_at = now() where key = coalesce(v_cell, v_key) returning points into v_points;
    if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    if v_cell is not null then
        update public.geocode_cache set hits = hits + 1, last_hit_at = now()
        where key = v_key and exists (select 1 from jsonb_array_elements(points) pt
                                      where abs((pt ->> 'lat')::double precision - p_lat) <= 1 and abs((pt ->> 'lng')::double precision - p_lng) <= 1)
        returning points into v_points;
        if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    else
        -- No position: any region's answer for this text, the most used.
        update public.geocode_cache set hits = hits + 1, last_hit_at = now()
        where key = (select c.key from public.geocode_cache c where c.key like replace(replace(v_key, '%', '\%'), '_', '\_') || '@%'
                     order by c.hits desc limit 1)
        returning points into v_points;
        if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    end if;

    if v_settings.id is null or not v_settings.enabled or coalesce(v_settings.google_api_key, '') = '' then
        return jsonb_build_object('status', 'unavailable', 'reason', 'disabled');
    end if;
    select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    if v_month >= v_settings.monthly_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'monthly_cap');
    end if;
    update private.geocode_usage set calls = calls + 1 where driver_id = v_uid and day = current_date;

    if v_cell is not null then v_bounds := format('%s,%s|%s,%s', v_lat - 1, v_lng - 1, v_lat + 1, v_lng + 1); end if;
    -- Google is asked for exactly the folded text the key is, so one key always means one query.
    v_result := private.geocode_fetch(v_key, v_bounds, v_settings.google_api_key);
    if v_result is null then return jsonb_build_object('status', 'unavailable', 'reason', 'fetch_failed'); end if;

    insert into public.geocode_cache (key, points, source) values (coalesce(v_cell, v_key), v_result -> 'points', 'google')
    on conflict (key) do nothing;
    return jsonb_build_object('status', 'resolved', 'points', v_result -> 'points');
end;
$$;

create or replace function public.purge_geocode_cache() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_count integer;
begin
    delete from public.geocode_cache where (points = '[]'::jsonb and created_at < now() - interval '30 days')
        or (source = 'google' and coalesce(last_hit_at, created_at) < now() - interval '90 days');
    get diagnostics v_count = row_count;
    delete from private.geocode_usage where day < current_date - 90;
    delete from private.places_cells where created_at < now() - interval '30 days';
    return v_count;
end;
$$;

-- D. «Forget this address» forgets it in every region (0014's function otherwise).
create or replace function public.admin_geocode_forget(p_text text) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_key text := private.geocode_fold(p_text);
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    delete from public.geocode_cache
    where key = v_key or key like replace(replace(v_key, '%', '\%'), '_', '\_') || '@%';
    return found;
end;
$$;
revoke all on function public.admin_geocode_forget(text) from public, anon;
grant execute on function public.admin_geocode_forget(text) to authenticated;
