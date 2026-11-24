-- 0114: the verified server review of 2026-11-20 (review/verified_server_engine.md, verified_server_accounts.md), every
-- finding that still held after 0107-0113, closed at its root. Each part names its finding (E = engine, A = accounts).
--
-- E3  One heavy driver could PREVENT a withdrawal: a candidate's driver now weighs at most what all its other drivers
--     weigh together (at least 20), and a verdict the candidate's other drivers all show without its largest one is
--     acted on even when the whole window says nothing (with two or more of them left and 30 offers).
-- E4  The guard compares like with like: candidate and baseline only on the Sabbaq builds both sides ran, the baseline
--     reweighted to the candidate's mix of builds (its sample size cut to the effective one, Kish), no common build =
--     no baseline. A candidate without min_app_code no longer meets older builds' numbers.
-- E5  The self-repair counted other_app frames and NULL reasons as misses, per frame against offers per card: it now
--     uses the guard's one rule (private.telemetry_is_read_miss) and misses per offer (private.misses_per_offer).
-- E6  0104's backfill ran one UPDATE per pf:live row; it is one UPDATE per insert statement now.
-- E7  The guard's rows take a driver who had access when the row arrived, not today.
-- E8  admin_offer_telemetry_overview filters every window on the server's clock (received_at).
-- E9  Per driver and hour, the tap-outcome stages keep 300 events each and offers/turn-downs 3000 each: one modified
--     phone can no longer post 3000 rows x 100 confirmations an hour.
-- E11 Google's monthly cap: near the cap the check and the count are serialised, so concurrent misses cannot overshoot.
-- E12 A deleted account's screen samples go with it (the foreign key cascades; the ones already orphaned go now).
-- E19 The edge functions' address is app_config.functions_url (no call without it); learn_from_fleet never runs twice
--     at once.
-- A1  admin_renew_expired is no payment: the referral trigger ignores it, so no has_ever_paid and no referral reward.
-- A2  (part) One check of who holds a number (private.phone_taken: phone accounts, SMS-confirmed sign-ins, drivers'
--     numbers normalised to E.164) and one lock per number for every writer; a typed-in number is marked
--     (drivers.phone_self_added). A sign-up never takes a number from another account (no SMS proof): squatters are
--     the administration's to resolve.
-- A3  The per-sender ceiling counts failures (30 an hour) and keeps a wide bound on all attempts (300), both in app_config.
-- A4  Uploads to «support» and «receipts» need a driver row and stay under a daily count per folder (app_config).
-- A5  admin_receipt_orphans lists receipts no transfer request names, older than a day, for the daily cleanup.
-- A5b A driver no longer deletes the receipt of a transfer request under review or approved (the administration's evidence).
--     The storage delete only skips that object (RLS filters, no error), so a published app's self-deletion still goes
--     on: delete_my_account removes the requests with the account and the daily cleanup (A5) takes the photo then.
-- A6  admin_set_status never bans an administrator, oneself included ('admin_account').
-- A7  The drivers' push trigger honours sabbaq.bulk_notify; admin_renew_expired wakes push-send once; push-send claims
--     its rows (public.push_claim, FOR UPDATE SKIP LOCKED), so two runs never send one row twice.
-- A8  admin_add_admin finds a phone-password account by its number.
-- C1  (coordinator) the receipt orphan sweep is A5.
-- C2  (coordinator) license_status answers confirmed_accepts.
-- C3  (coordinator) screen samples up to 601 nodes / 160 000 bytes, with an optional «capped».

-- Shared: what a reading miss is (0108's rule, one definition for the guard, the statistics and the self-repair).
create or replace function private.telemetry_is_read_miss(p_stage text, p_reason text) returns boolean
language sql immutable set search_path = pg_catalog as $$
    select p_stage = 'OFFER_NOT_PARSED'
       and coalesce(p_reason, '') not in ('online_screen', 'not_offer_screen', 'trip_screen', 'cancel_screen', 'other_app')
$$;
revoke all on function private.telemetry_is_read_miss(text, text) from public, anon, authenticated;

-- E4, E7. The guard's rows per policy tag, driver and Sabbaq build. One weight per driver over everything they sent
-- (no stage above 200, 0081); a driver counts while they had access when the row arrived (E7).
create or replace function private.engine_policy_build_rows(p_since timestamptz, p_until timestamptz) returns table (
    tag text, driver uuid, build text, offers numeric, misses numeric, accepted numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    with raw as (
        select coalesce(nullif(e.config_version, ''), 'ep0') as tag, e.ingested_by as driver, coalesce(e.app_version, '') as build,
               coalesce(sum(e.event_count) filter (where e.stage = 'OFFER_DETECTED'), 0) as offers,
               coalesce(sum(e.event_count) filter (where private.telemetry_is_read_miss(e.stage, e.reason_code)), 0) as misses,
               coalesce(sum(e.event_count) filter (where e.stage = 'DECISION_ACCEPTED'), 0) as accepted,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_CONFIRMED'), 0) as confirmed,
               coalesce(sum(e.event_count) filter (where e.stage = 'CONFIRMATION_TIMEOUT'), 0) as unconfirmed
        from public.offer_telemetry_events e
        join public.drivers d on d.id = e.ingested_by and d.status = 'active'
        where e.received_at > p_since and e.received_at <= p_until
          and e.stage in ('OFFER_DETECTED', 'OFFER_NOT_PARSED', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT')
          and greatest(d.trial_until, d.pro_until) > e.received_at
          and private.app_build_ran(e.app_version, e.received_at)
        group by 1, 2, 3
    ), real as (
        select r.* from raw r
        left join public.engine_policies p on r.tag = 'ep' || p.version
        where r.tag = 'ep0'
           or (p.version is not null and (p.status not in ('pilot', 'rollout') or private.engine_policy_serves(p, r.driver)))
    ), weight as (
        select driver, least(1, 200 / nullif(greatest(sum(offers), sum(misses), sum(accepted), sum(confirmed), sum(unconfirmed)), 0)) w
        from real group by driver
    )
    select r.tag, r.driver, r.build, r.offers * coalesce(w.w, 0), r.misses * coalesce(w.w, 0), r.accepted * coalesce(w.w, 0),
           r.confirmed * coalesce(w.w, 0), r.unconfirmed * coalesce(w.w, 0)
    from real r join weight w using (driver)
$$;
revoke all on function private.engine_policy_build_rows(timestamptz, timestamptz) from public, anon, authenticated;

-- 0108's shape for every caller (the panel's numbers per policy, the windows): the build rows summed per tag and driver.
create or replace function private.engine_policy_rows_from(p_since timestamptz, p_until timestamptz, p_min_code integer) returns table (
    tag text, driver uuid, offers numeric, misses numeric, accepted numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    select b.tag, b.driver, sum(b.offers), sum(b.misses), sum(b.accepted), sum(b.confirmed), sum(b.unconfirmed)
    from private.engine_policy_build_rows(p_since, p_until) b
    where coalesce(private.app_code_of(nullif(b.build, '')), 2147483647) >= coalesce(p_min_code, 0)
    group by b.tag, b.driver
$$;
revoke all on function private.engine_policy_rows_from(timestamptz, timestamptz, integer) from public, anon, authenticated;

-- E3. A tag's numbers as 0108 gave them; on the candidate's side (not p_others) no driver weighs more than all the
-- others together (at least 20), so one heavy driver cannot drown what the others see.
create or replace function private.engine_policy_window(p_tag text, p_others boolean, p_since timestamptz, p_until timestamptz,
                                                        p_exclude uuid default null)
returns table (devices bigint, offers numeric, misses numeric, confirmed numeric, unconfirmed numeric, top_driver uuid)
language sql stable security definer set search_path = pg_catalog, public as $$
    with r0 as (
        select * from private.engine_policy_rows_from(p_since, p_until,
            case when p_others then coalesce((select p.min_app_code from public.engine_policies p where 'ep' || p.version = p_tag), 0) else 0 end)
        where ((not p_others and tag = p_tag) or (p_others and tag <> p_tag)) and driver is distinct from p_exclude),
    s as (select driver, greatest(sum(offers), sum(misses), sum(confirmed), sum(unconfirmed)) m from r0 group by driver),
    f as (select driver, case when p_others or count(*) over () < 2 or m <= 0 then 1
                              else least(1, greatest(20, sum(m) over () - m) / m) end f from s),
    r as (select r0.driver, r0.offers * f.f offers, r0.misses * f.f misses, r0.confirmed * f.f confirmed, r0.unconfirmed * f.f unconfirmed
          from r0 join f using (driver))
    select count(distinct driver), coalesce(sum(offers), 0), coalesce(sum(misses), 0), coalesce(sum(confirmed), 0), coalesce(sum(unconfirmed), 0),
           (select driver from r group by driver order by sum(offers) desc limit 1)
    from r
$$;
revoke all on function private.engine_policy_window(text, boolean, timestamptz, timestamptz, uuid) from public, anon, authenticated;

-- E4. A candidate tag against a baseline (every other tag, or one tag) on the builds both ran. The candidate's side is
-- capped as in the window (E3). The baseline is weighted build by build to the candidate's mix — reading by frames,
-- acceptance by tap outcomes — and given as counts of its effective size (Kish), so a small baseline build that the
-- candidate leans on never passes for a large sample. builds = the builds compared; none = no baseline.
create or replace function private.engine_policy_pair(p_tag text, p_since timestamptz, p_until timestamptz, p_exclude uuid,
                                                      p_base text, p_base_others boolean, p_base_since timestamptz, p_base_until timestamptz)
returns table (c_devices bigint, c_offers numeric, c_misses numeric, c_confirmed numeric, c_unconfirmed numeric,
               b_devices bigint, b_offers numeric, b_misses numeric, b_confirmed numeric, b_unconfirmed numeric, builds bigint)
language sql stable security definer set search_path = pg_catalog, public as $$
    with c0 as (
        select driver, build, offers, misses, confirmed, unconfirmed from private.engine_policy_build_rows(p_since, p_until)
        where tag = p_tag and driver is distinct from p_exclude),
    cs as (select driver, greatest(sum(offers), sum(misses), sum(confirmed), sum(unconfirmed)) m from c0 group by driver),
    cf as (select driver, case when count(*) over () < 2 or m <= 0 then 1 else least(1, greatest(20, sum(m) over () - m) / m) end f from cs),
    c as (select c0.driver, c0.build, c0.offers * cf.f offers, c0.misses * cf.f misses, c0.confirmed * cf.f confirmed,
                 c0.unconfirmed * cf.f unconfirmed
          from c0 join cf using (driver)),
    b as (
        select driver, build, offers, misses, confirmed, unconfirmed from private.engine_policy_build_rows(p_base_since, p_base_until)
        where (p_base_others and tag <> p_tag) or (not p_base_others and tag = p_base)),
    cb as (select build, sum(offers + misses) cfr, sum(offers) co, sum(misses) cm, sum(confirmed + unconfirmed) cn,
                  sum(confirmed) cc, sum(unconfirmed) cu from c group by build),
    bb as (select build, sum(offers + misses) bfr, sum(offers) bo, sum(misses) bm, sum(confirmed + unconfirmed) bn,
                  sum(confirmed) bc, sum(unconfirmed) bu from b group by build),
    j as (select cb.*, bb.bfr, bb.bo, bb.bm, bb.bn, bb.bc, bb.bu,
                 cb.cfr > 0 and bb.bfr > 0 as rd, cb.cn > 0 and bb.bn > 0 as ac
          from cb join bb using (build)),
    t as (select sum(cfr) filter (where rd) ctf, sum(bfr) filter (where rd) btf,
                 sum(cn) filter (where ac) ctn, sum(bn) filter (where ac) btn from j),
    k as (select j.*, case when j.rd then (j.cfr / t.ctf) / (j.bfr / t.btf) end fr,
                      case when j.ac then (j.cn / t.ctn) / (j.bn / t.btn) end fa
          from j cross join t),
    w as (select coalesce(sum(co) filter (where rd), 0) c_o, coalesce(sum(cm) filter (where rd), 0) c_m,
                 coalesce(sum(cc) filter (where ac), 0) c_c, coalesce(sum(cu) filter (where ac), 0) c_u,
                 sum(bo * fr) filter (where rd) wo, sum(bfr * fr) filter (where rd) wf, sum(bfr * fr * fr) filter (where rd) wf2,
                 sum(bc * fa) filter (where ac) wc, sum(bn * fa) filter (where ac) wn, sum(bn * fa * fa) filter (where ac) wn2,
                 count(*) filter (where rd or ac) nb
          from k)
    select (select count(distinct c.driver) from c where c.build in (select build from j where rd or ac)),
           w.c_o, w.c_m, w.c_c, w.c_u,
           (select count(distinct b.driver) from b where b.build in (select build from j where rd or ac)),
           coalesce(w.wo / nullif(w.wf, 0) * (w.wf * w.wf / nullif(w.wf2, 0)), 0),
           coalesce((1 - w.wo / nullif(w.wf, 0)) * (w.wf * w.wf / nullif(w.wf2, 0)), 0),
           coalesce(w.wc / nullif(w.wn, 0) * (w.wn * w.wn / nullif(w.wn2, 0)), 0),
           coalesce((1 - w.wc / nullif(w.wn, 0)) * (w.wn * w.wn / nullif(w.wn2, 0)), 0),
           w.nb
    from w
$$;
revoke all on function private.engine_policy_pair(text, timestamptz, timestamptz, uuid, text, boolean, timestamptz, timestamptz)
    from public, anon, authenticated;

-- E3. The withdrawal rule on a pair, decided by no single driver: a verdict must hold without the candidate's largest
-- driver (0108), and a verdict the others all show without it holds even when the whole window says nothing.
create or replace function private.engine_policy_verdict(p_tag text, p_since timestamptz, p_until timestamptz, p_top uuid,
                                                         p_base text, p_base_others boolean, p_base_since timestamptz, p_base_until timestamptz)
returns text language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare f record; lo record; v text;
begin
    select * into f from private.engine_policy_pair(p_tag, p_since, p_until, null, p_base, p_base_others, p_base_since, p_base_until);
    if f.b_offers < 30 or f.c_offers < 30 then return null; end if;
    v := private.engine_policy_worse(f.c_offers, f.c_misses, f.c_confirmed, f.c_unconfirmed, f.b_offers, f.b_misses, f.b_confirmed, f.b_unconfirmed);
    if p_top is null then return v; end if;
    select * into lo from private.engine_policy_pair(p_tag, p_since, p_until, p_top, p_base, p_base_others, p_base_since, p_base_until);
    if v is not null then
        -- With two drivers left the other one alone cannot confirm: the largest may then hold two thirds at most.
        if (lo.c_devices >= 2 and private.engine_policy_worse(lo.c_offers, lo.c_misses, lo.c_confirmed, lo.c_unconfirmed,
                lo.b_offers, lo.b_misses, lo.b_confirmed, lo.b_unconfirmed) is null)
           or (lo.c_devices < 2 and lo.c_offers * 3 < f.c_offers) then v := null; end if;
    elsif lo.c_devices >= 2 and lo.c_offers >= 30 and lo.b_offers >= 30 then
        v := private.engine_policy_worse(lo.c_offers, lo.c_misses, lo.c_confirmed, lo.c_unconfirmed, lo.b_offers, lo.b_misses, lo.b_confirmed, lo.b_unconfirmed);
    end if;
    return v;
end $$;
revoke all on function private.engine_policy_verdict(text, timestamptz, timestamptz, uuid, text, boolean, timestamptz, timestamptz)
    from public, anon, authenticated;

-- E3, E4. 0112's guard, word for word otherwise: every comparison goes through the pair (common builds) and the verdict.
create or replace function private.engine_policy_guard() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    c public.engine_policies;
    a public.engine_policies;
    prev public.engine_policies;
    cand record; pc record; cp record; v_watch text;
    v_reason text; v_base text := 'fleet'; v_span interval; v_dropped text[]; v_since timestamptz;
    v_btag text; v_bothers boolean; v_bs timestamptz; v_bu timestamptz;
    c_read numeric; b_read numeric; c_conf numeric; b_conf numeric; v_outcomes numeric := 0;
begin
    -- One writer of engine_policies at a time: the guard (every 10 min) and the self-repair (every 30) meet at :00 and :30.
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    select * into a from public.engine_policies where status = 'active';
    select * into c from public.engine_policies where status in ('pilot', 'rollout');

    -- Watch (0112): every tick, a promoted policy against the one it replaced, 48 hours to 7 days.
    if a.version is not null and a.promoted_at is not null and a.promoted_at > now() - interval '7 days' then
        select * into prev from public.engine_policies where status = 'retired' and end_reason = 'replaced:' || a.version
        order by ended_at desc limit 1;
        if prev.version is not null then
            v_since := coalesce(a.rollout_at, a.promoted_at);
            select * into pc from private.engine_policy_window('ep' || a.version, false, v_since, now());
            v_span := least(greatest(now() - v_since, interval '24 hours'), interval '7 days');
            select * into cp from private.engine_policy_pair('ep' || a.version, v_since, now(), null, 'ep' || prev.version, false, v_since - v_span, v_since);
            if pc.offers < 30 or pc.devices < 2 or cp.b_offers < 30 or cp.c_offers < 30 then
                v_watch := 'watching';
            else
                v_reason := private.engine_policy_verdict('ep' || a.version, v_since, now(), pc.top_driver,
                                                          'ep' || prev.version, false, v_since - v_span, v_since);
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
        v_btag := 'ep' || c.version; v_bothers := true; v_bs := now() - interval '6 hours'; v_bu := now();
        select * into cp from private.engine_policy_pair('ep' || c.version, v_bs, v_bu, null, v_btag, v_bothers, v_bs, v_bu);
        if cp.b_offers < 30 and a.version is not null and c.rollout_at is not null then
            v_btag := 'ep' || a.version; v_bothers := false; v_bs := c.rollout_at - interval '24 hours'; v_bu := c.rollout_at;
            select * into cp from private.engine_policy_pair('ep' || c.version, now() - interval '6 hours', now(), null, v_btag, v_bothers, v_bs, v_bu);
            v_base := 'before';
        end if;
        if cp.b_offers >= 30 and cp.c_offers >= 30 then
            v_reason := private.engine_policy_verdict('ep' || c.version, now() - interval '6 hours', now(), cand.top_driver,
                                                      v_btag, v_bothers, v_bs, v_bu);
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

    -- A self-repair candidate is the self-repair's (0107). The withdrawal above still guards it.
    if c.note like 'autoheal%' then return 'healthy:autoheal_owns'; end if;

    if cardinality(v_dropped) = 0 then
        v_base := 'upgrade';
    else
        if not c.drops_ack then return 'healthy:drops_live'; end if;
        if c.rollout_at > now() - interval '24 hours' then return 'healthy'; end if;
        select * into pc from private.engine_policy_window('ep' || c.version, false, c.rollout_at, now());
        if pc.offers < 30 or pc.devices < 2 or pc.confirmed + pc.unconfirmed < 30 then return 'healthy:waiting'; end if;
        select * into cp from private.engine_policy_pair('ep' || c.version, c.rollout_at, now(), null, 'ep' || c.version, true, c.rollout_at, now());
        if cp.b_offers < 30 or cp.b_confirmed + cp.b_unconfirmed < 10 or cp.c_offers < 30 or cp.c_confirmed + cp.c_unconfirmed < 10 then
            if a.version is null then return 'no_baseline'; end if;
            v_span := least(greatest(now() - c.rollout_at, interval '24 hours'), interval '7 days');
            select * into cp from private.engine_policy_pair('ep' || c.version, c.rollout_at, now(), null, 'ep' || a.version, false,
                                                             c.rollout_at - v_span, c.rollout_at);
            v_base := 'before';
            if cp.b_offers < 30 or cp.b_confirmed + cp.b_unconfirmed < 10 or cp.c_offers < 30 or cp.c_confirmed + cp.c_unconfirmed < 10 then
                return 'no_baseline';
            end if;
        end if;
        c_read := cp.c_offers / nullif(cp.c_offers + cp.c_misses, 0);
        b_read := cp.b_offers / nullif(cp.b_offers + cp.b_misses, 0);
        c_conf := cp.c_confirmed / nullif(cp.c_confirmed + cp.c_unconfirmed, 0);
        b_conf := cp.b_confirmed / nullif(cp.b_confirmed + cp.b_unconfirmed, 0);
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

-- E5. 0107's self-repair, word for word but its misses: the guard's rule, in offers (misses x offers / frames).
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
        select provider, version, sum(least(taps, s.per_driver_cap)) taps, sum(least(confirmed, s.per_driver_cap)) confirmed,
               sum(least(misses, s.per_driver_cap)) misses, sum(least(offers, s.per_driver_cap)) offers, count(*) drivers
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
                    group by 1, 2, 3) raw) per_source
        group by 1, 2
        order by 3 desc, 5 desc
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

-- E6. One UPDATE per insert statement: the phone's live profile reads of the whole upload, by (driver, policy).
create or replace function private.telemetry_profile_read_backfill_rows() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    update public.offer_telemetry_events e
    set stage = 'FRAME_INCOMPLETE', reason_code = 'no_minutes.profile_read'
    from (select distinct n.ingested_by, n.config_version from new_rows n
          where n.stage = 'ACCEPT_LEARNED' and n.reason_code like 'pf:live:%' and n.ingested_by is not null) k
    where e.stage = 'OFFER_NOT_PARSED' and e.reason_code = 'no_minutes'
      and e.received_at > now() - interval '2 days'
      and e.ingested_by = k.ingested_by and e.config_version = k.config_version
      and private.profile_read_miss(e.stage, e.reason_code, e.provider, e.detail, e.app_version);
    return null;
end $$;
revoke all on function private.telemetry_profile_read_backfill_rows() from public, anon, authenticated;
drop trigger if exists offer_telemetry_profile_read_backfill on public.offer_telemetry_events;
create trigger offer_telemetry_profile_read_backfill after insert on public.offer_telemetry_events
    referencing new table as new_rows for each statement execute function private.telemetry_profile_read_backfill_rows();

-- E9. Per driver and hour (the server's clock): a tap or its outcome is one event per offer, so 300 of each stage; offers
-- and turn-downs 3000. A row past the bound keeps what is left of it or is dropped (the phone does not resend).
create or replace function private.telemetry_hourly_cap() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_at timestamptz := coalesce(new.received_at, now()); v_cap integer; v_used bigint;
begin
    if new.ingested_by is null then return new; end if;
    v_cap := case when new.stage in ('CLICK_RESULT', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT', 'ACCEPT_DISPATCHED') then 300
                  when new.stage = 'REJECTED' or (new.stage = 'OFFER_DETECTED' and new.reason_code = 'new_offer') then 3000 end;
    if v_cap is null then return new; end if;
    select coalesce(sum(e.event_count), 0) into v_used from public.offer_telemetry_events e
    where e.ingested_by = new.ingested_by and e.stage = new.stage
      and e.received_at > v_at - interval '1 hour' and e.received_at <= v_at
      and (new.stage <> 'OFFER_DETECTED' or e.reason_code = 'new_offer');
    if v_used >= v_cap then return null; end if;
    new.event_count := least(new.event_count, v_cap - v_used);
    return new;
end $$;
revoke all on function private.telemetry_hourly_cap() from public, anon, authenticated;
drop trigger if exists offer_telemetry_hourly_cap on public.offer_telemetry_events;
-- After offer_telemetry_bounds (0111) by name, so the per-row bound applies first.
create trigger offer_telemetry_hourly_cap before insert on public.offer_telemetry_events
    for each row execute function private.telemetry_hourly_cap();

-- E8. 0108's overview with every window on received_at; occurred_at only orders a device's own heartbeats.
create or replace function public.admin_offer_telemetry_overview(p_since timestamptz default now() - interval '24 hours') returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return jsonb_build_object(
        'since', p_since,
        'response_ms', (select jsonb_build_object(
                'p50', percentile_cont(0.5) within group (order by latency_ms),
                'p90', percentile_cont(0.9) within group (order by latency_ms),
                'samples', count(*))
            from public.offer_telemetry_events
            where received_at >= p_since and stage = 'CLICK_RESULT' and latency_ms is not null and private.app_build_runs(app_version)),
        'by_version', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last) from (
                select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                       count(distinct correlation_id) devices,
                       percentile_cont(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p50,
                       percentile_cont(0.9) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p90,
                       count(*) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) samples
                from public.offer_telemetry_events
                where received_at >= p_since and app_version is not null
                group by app_version order by count(distinct correlation_id) desc limit 8) v), '[]'::jsonb),
        'funnel', coalesce((select jsonb_agg(jsonb_build_object('stage', stage, 'reason_code', reason_code, 'count', total, 'devices', devices) order by total desc)
            from (select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices
                  from public.offer_telemetry_events where received_at >= p_since
                  group by stage, reason_code order by sum(event_count) desc limit 100) f), '[]'::jsonb),
        'devices', coalesce((select jsonb_agg(d order by d.last_seen desc)
            from (select correlation_id, max(received_at) last_seen, max(app_version) app_version,
                         max(target_app_version) target_app_version, sum(event_count) events,
                         (array_agg(detail order by occurred_at desc) filter (where stage = 'HEARTBEAT'))[1] last_heartbeat
                  from public.offer_telemetry_events where received_at >= p_since
                  group by correlation_id order by max(received_at) desc limit 50) d), '[]'::jsonb),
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
        'pipeline', (select jsonb_build_object(
                'offers', coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0),
                'read_misses', private.misses_per_offer(coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0),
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
        'reasons', coalesce((select jsonb_agg(r order by r.stage, r.total desc) from (
                select stage, reason_code, total, devices from (
                    select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices,
                           row_number() over (partition by stage order by sum(event_count) desc) n
                    from public.offer_telemetry_events
                    where received_at >= p_since and private.app_build_runs(app_version)
                      and ((stage in ('REJECTED', 'GATE_BLOCKED') and coalesce(reason_code, '') not like 'notif\_%')
                           or private.telemetry_is_read_miss(stage, reason_code))
                    group by stage, reason_code) x
                where n <= 5) r), '[]'::jsonb)
    );
end $$;
revoke all on function public.admin_offer_telemetry_overview(timestamptz) from public, anon;
grant execute on function public.admin_offer_telemetry_overview(timestamptz) to authenticated;

-- E11. 0112's geocode_resolve; within 100 calls of the monthly cap the check and the count are one at a time (a lock
-- held until the call commits), and the month is read again after the lock, so concurrent misses cannot overshoot.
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
    if v_month >= v_settings.monthly_cap - 100 then
        perform pg_advisory_xact_lock(hashtext('geocode_cap'));
        select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    end if;
    if v_month >= v_settings.monthly_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'monthly_cap');
    end if;
    update private.geocode_usage set calls = calls + 1 where driver_id = v_uid and day = current_date;

    if v_cell is not null then v_bounds := format('%s,%s|%s,%s', v_lat - 1, v_lng - 1, v_lat + 1, v_lng + 1); end if;
    v_result := private.geocode_fetch(v_key, v_bounds, v_settings.google_api_key);
    if v_result is null then return jsonb_build_object('status', 'unavailable', 'reason', 'fetch_failed'); end if;

    insert into public.geocode_cache (key, points, source) values (coalesce(v_cell, v_key), v_result -> 'points', 'google')
    on conflict (key) do nothing;
    return jsonb_build_object('status', 'resolved', 'points', v_result -> 'points');
end;
$$;

-- E12. A deleted account's samples go with it, whatever deletes it (app, administration, dashboard, SQL).
do $$
declare v_name text;
begin
    select c.conname into v_name from pg_constraint c
    where c.conrelid = 'public.screen_samples'::regclass and c.contype = 'f'
      and c.confrelid = 'auth.users'::regclass
      and (select array_agg(a.attname::text) from pg_attribute a where a.attrelid = c.conrelid and a.attnum = any(c.conkey)) = array['ingested_by'];
    if v_name is not null then execute format('alter table public.screen_samples drop constraint %I', v_name); end if;
end $$;
alter table public.screen_samples add constraint screen_samples_ingested_by_fkey
    foreign key (ingested_by) references auth.users (id) on delete cascade;
-- Every sample is written with its account (ingest_screen_sample takes auth.uid()), so a null one outlived its account.
delete from public.screen_samples where ingested_by is null;

-- E19. The project's edge functions, from configuration: a cloned or staging database changes or deletes this row and
-- never reaches production's functions. Seeded with the production project so it keeps working unchanged.
insert into public.app_config (key, value)
values ('functions_url', to_jsonb('https://rxioktlmecdpuyokyatl.supabase.co/functions/v1'::text))
on conflict (key) do nothing;

create or replace function private.functions_url() returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select rtrim(v, '/') from (select value #>> '{}' v from public.app_config where key = 'functions_url') c
    where v ~ '^https://[A-Za-z0-9.-]+(:[0-9]+)?(/[A-Za-z0-9._/-]*)?$'
$$;
revoke all on function private.functions_url() from public, anon, authenticated;

create or replace function private.push_kick() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_secret text; v_url text := private.functions_url();
begin
    if v_url is not null and exists (select 1 from pg_extension where extname = 'pg_net') then
        select secret into v_secret from private.push_secret where id = 1;
        execute $q$select net.http_post(
            url := $2 || '/push-send',
            headers := jsonb_build_object('Content-Type', 'application/json', 'x-sabbaq-push', $1),
            body := '{}'::jsonb, timeout_milliseconds := 5000)$q$ using v_secret, v_url;
    end if;
exception when others then null;  -- a push is a bonus: never fail the write that queued it
end $$;
revoke all on function private.push_kick() from public, anon, authenticated;

create or replace function private.autoheal_kick(p_provider text, p_version text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_secret text; v_url text := private.functions_url();
begin
    if v_url is not null and exists (select 1 from pg_extension where extname = 'pg_net') then
        select secret into v_secret from private.autoheal_secret where id = 1;
        execute $q$select net.http_post(
            url := $4 || '/engine-autoheal',
            headers := jsonb_build_object('Content-Type', 'application/json', 'x-sabbaq-autoheal', $1),
            body := jsonb_build_object('provider', $2, 'version', $3), timeout_milliseconds := 5000)$q$
            using v_secret, p_provider, p_version, v_url;
    end if;
exception when others then null;
end $$;
revoke all on function private.autoheal_kick(text, text) from public, anon, authenticated;

-- One learning run at a time: a run that outlasts the hour makes the next one skip, not run beside it.
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'learn_from_fleet';
        perform cron.schedule('learn_from_fleet', '41 * * * *',
            $c$select private.learn_from_fleet() where pg_try_advisory_xact_lock(hashtext('learn_from_fleet'))$c$);
    end if;
end $$;

-- A1. 0084's referral trigger: a bulk courtesy renewal (sabbaq.pro_source = 'renew') is no payment.
create or replace function private.referral_first_payment() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_settings record;
    v_claim public.referral_claims;
    v_referrer public.drivers;
    v_same text;
begin
    if coalesce(current_setting('sabbaq.referral_reward', true), '') = 'on' then return new; end if;
    if coalesce(current_setting('sabbaq.pro_source', true), '') = 'renew' then return new; end if;
    if new.pro_until is null or new.pro_until <= greatest(now(), coalesce(old.pro_until, '-infinity'::timestamptz)) then return new; end if;
    if old.has_ever_paid then return new; end if;
    new.has_ever_paid := true;
    if new.referred_by is null then return new; end if;

    select * into v_claim from public.referral_claims where referred_id = new.id for update;
    if not found or v_claim.status <> 'awaiting_first_payment' then return new; end if;
    select * into v_settings from private.referral_settings();
    if not v_settings.enabled then return new; end if;
    select * into v_referrer from public.drivers where id = new.referred_by for update;
    if not found or v_referrer.status = 'banned' then return new; end if;
    v_same := case
        when new.phone is not null and new.phone = v_referrer.phone then 'same_phone'
        when new.device_id is not null and new.device_id = v_referrer.device_id then 'same_device'
        else private.referral_same_person(new.id, v_referrer.id) end;
    if v_same is not null then
        update public.referral_claims set status = 'rejected_fraud', rejection_reason = v_same || '_at_payment'
        where referred_id = new.id;
        insert into public.audit_log (actor, action, target, detail)
        values (new.id, 'referral_rejected', v_referrer.id::text, jsonb_build_object('reason', v_same));
        return new;
    end if;

    perform set_config('sabbaq.referral_reward', 'on', true);
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(days => v_settings.reward_days),
        referral_days_earned = referral_days_earned + v_settings.reward_days,
        status = case when status = 'pending' then 'active'::public.driver_status else status end
    where id = v_referrer.id;
    perform set_config('sabbaq.referral_reward', 'off', true);

    update public.referral_claims set status = 'rewarded', reward_days = v_settings.reward_days, rewarded_at = now()
    where referred_id = new.id;
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    values (v_referrer.id, 'حصلت على أيام مجانية 🎁',
            format('اشترك زميلك %s لأول مرة، فأُضيفت %s أيام مجانية إلى اشتراكك.', new.full_name, v_settings.reward_days),
            'success', 'open_account');
    insert into public.audit_log (actor, action, target, detail)
    values (new.id, 'referral_rewarded', v_referrer.id::text, jsonb_build_object('days', v_settings.reward_days));
    return new;
end;
$$;

-- A7. The drivers' push trigger leaves the wake-up to a bulk writer that says so (sabbaq.bulk_notify, 0030).
create or replace function private.queue_push_for_account() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if (new.status, new.trial_until, new.pro_until, new.device_id) is distinct from
       (old.status, old.trial_until, old.pro_until, old.device_id) then
        insert into public.push_queue (driver_id, reason) values (new.id, 'account_change');
        if coalesce(current_setting('sabbaq.bulk_notify', true), '') <> 'on' then perform private.push_kick(); end if;
    end if;
    return new;
end $$;

-- A1, A7. 0092's renewal: no payment, one wake-up for all.
create or replace function public.admin_renew_expired(p_days integer, p_apply boolean default false) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_ids uuid[];
begin
    perform public.require_admin();
    if p_days is null or p_days not between 1 and 365 then return jsonb_build_object('ok', false, 'error', 'bad_days'); end if;
    select coalesce(array_agg(d.id), '{}') into v_ids from public.drivers d
    where d.status in ('active', 'pending')
      and private.plan_state(d.trial_until, d.pro_until) = 'expired'
      and not exists (select 1 from public.admins a where a.user_id = d.id)
      and not private.account_blocked(d.id);
    if not coalesce(p_apply, false) then
        return jsonb_build_object('ok', true, 'count', cardinality(v_ids), 'applied', false);
    end if;
    perform set_config('sabbaq.pro_source', 'renew', true);
    perform set_config('sabbaq.bulk_notify', 'on', true);
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(days => p_days),
        status = case when status = 'pending' then 'active'::public.driver_status else status end
    where id = any(v_ids);
    perform set_config('sabbaq.bulk_notify', 'off', true);
    perform set_config('sabbaq.pro_source', '', true);
    if cardinality(v_ids) > 0 then perform private.push_kick(); end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'renew_expired', null, jsonb_build_object('days', p_days, 'count', cardinality(v_ids)));
    return jsonb_build_object('ok', true, 'count', cardinality(v_ids), 'applied', true);
end $$;
revoke all on function public.admin_renew_expired(integer, boolean) from public, anon;
grant execute on function public.admin_renew_expired(integer, boolean) to authenticated;

-- A7. push-send claims what it sends: two runs (the database's wake-up and the minute job) never take one row; a claim
-- whose run died is taken again after two minutes.
alter table public.push_queue add column if not exists claimed_at timestamptz;
create or replace function public.push_claim(p_limit integer default 50) returns table (id bigint, driver_id uuid, reason text)
language sql security definer set search_path = pg_catalog, public as $$
    update public.push_queue q set claimed_at = now()
    where q.id in (select p.id from public.push_queue p
                   where p.sent_at is null and p.created_at >= now() - interval '1 hour'
                     and (p.claimed_at is null or p.claimed_at < now() - interval '2 minutes')
                   order by p.id limit least(greatest(coalesce(p_limit, 50), 1), 200)
                   for update skip locked)
    returning q.id, q.driver_id, q.reason
$$;
revoke all on function public.push_claim(integer) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.push_claim(integer) to service_role';
    end if;
end $$;

create or replace function private.push_retry() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if exists (select 1 from public.push_queue where sent_at is null and created_at > now() - interval '1 hour'
               and created_at < now() - interval '30 seconds'
               and (claimed_at is null or claimed_at < now() - interval '2 minutes')) then
        perform private.push_kick();
    end if;
end $$;
revoke all on function private.push_retry() from public, anon, authenticated;

-- A2. Who holds a number: a phone-password account, an SMS-confirmed sign-in, or a driver's number (normalised).
-- A number a driver added themselves (set_my_phone) blocks another self-added one, never its owner's sign-up.
alter table public.drivers add column if not exists phone_self_added boolean not null default false;
create index if not exists drivers_phone_e164 on public.drivers (private.phone_e164(phone)) where phone is not null;

create or replace function private.phone_taken(p_phone text, p_user uuid, p_count_self_added boolean) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from private.phone_accounts pa where pa.phone = p_phone and pa.user_id is distinct from p_user)
        or exists (select 1 from auth.users u where regexp_replace(coalesce(u.phone, ''), '[^0-9]', '', 'g') = substr(p_phone, 2)
                   and u.id is distinct from p_user)
        or exists (select 1 from public.drivers d where private.phone_e164(d.phone) = p_phone and d.id is distinct from p_user
                   and (p_count_self_added or not d.phone_self_added))
$$;
revoke all on function private.phone_taken(text, uuid, boolean) from public, anon, authenticated;

create or replace function public.set_my_phone(p_phone text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_user uuid := auth.uid();
    v_phone text := private.phone_e164(p_phone);
begin
    if v_user is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_user) then return jsonb_build_object('ok', false, 'error', 'account_blocked'); end if;
    if v_phone is null then return jsonb_build_object('ok', false, 'error', 'bad_phone'); end if;
    -- One writer per number: two accounts adding it at once cannot both pass the check.
    perform pg_advisory_xact_lock(hashtext('phone:' || v_phone));
    if private.phone_taken(v_phone, v_user, true) then return jsonb_build_object('ok', false, 'error', 'taken'); end if;
    update public.drivers set phone = v_phone, phone_self_added = true where id = v_user and phone is null;
    if not found then
        if exists (select 1 from public.drivers where id = v_user and private.phone_e164(phone) = v_phone) then return jsonb_build_object('ok', true); end if;
        return jsonb_build_object('ok', false, 'error', case when exists (select 1 from public.drivers where id = v_user) then 'has_phone' else 'no_driver' end);
    end if;
    insert into public.audit_log (actor, action, target) values (v_user, 'phone_added', v_user::text);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.set_my_phone(text) from public, anon;
grant execute on function public.set_my_phone(text) to authenticated;

-- A3. 0060's decision with the sender's two bounds: failures (a wrong password, code or number, a taken number) and every
-- attempt (a wide bound that still stops enumerating numbers); a carrier's shared exit address signs in its drivers.
insert into public.app_config (key, value) values ('phone_access_sender_failures', to_jsonb(30)), ('phone_access_sender_attempts', to_jsonb(300))
on conflict (key) do nothing;

create or replace function public.phone_access_decide(p_phone text, p_device text, p_fingerprint text, p_password text, p_reset text, p_action text, p_sender text)
returns jsonb language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text := private.phone_e164(p_phone);
    v_device text := case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end;
    v_fp text := case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end;
    v_sender text := left(coalesce(nullif(p_sender, ''), 'unknown'), 64);
    a private.phone_accounts%rowtype;
    v_found boolean;
    v_ok boolean := false;
    v_email text;
begin
    if p_action not in ('check', 'login', 'register') then return jsonb_build_object('decision', 'bad_request'); end if;
    if v_phone is null then return jsonb_build_object('decision', 'bad_phone'); end if;
    delete from private.phone_access_attempts where at < now() - interval '2 days';
    if (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour'
        and outcome in ('wrong_password', 'wrong_reset', 'not_registered', 'taken')) >= coalesce(public.config_int('phone_access_sender_failures'), 30)
       or (select count(*) from private.phone_access_attempts where sender = v_sender and at > now() - interval '1 hour')
          >= coalesce(public.config_int('phone_access_sender_attempts'), 300)
       or (p_reset is null and p_action = 'login' and (
           (select count(*) from private.phone_access_attempts where phone = v_phone and outcome = 'wrong_password'
            and at > now() - interval '1 hour') >= 10
           or (select count(*) from private.phone_access_attempts where phone = v_phone and outcome = 'wrong_password'
               and at > now() - interval '1 day') >= 20)) then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'limited');
        return jsonb_build_object('decision', 'limited');
    end if;
    select * into a from private.phone_accounts where phone = v_phone for update;
    v_found := found;

    if p_action = 'check' then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'check');
        return jsonb_build_object('decision', 'check', 'registered', v_found, 'phone', v_phone);
    end if;

    if p_action = 'register' then
        if not private.phone_password_ok(p_password) then return jsonb_build_object('decision', 'weak_password'); end if;
        -- Never a number another account carries, a typed-in one included: a sign-up proves no possession (no SMS), so
        -- a number held by a squatter is the administration's to resolve (admin_verify_phone, account deletion).
        if v_found or private.phone_taken(v_phone, null, true) then
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'taken');
            return jsonb_build_object('decision', 'taken');
        end if;
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'register');
        return jsonb_build_object('decision', 'register', 'phone', v_phone);
    end if;

    if not v_found then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'not_registered');
        return jsonb_build_object('decision', 'not_registered');
    end if;
    if p_reset is not null then
        if not private.phone_password_ok(p_password) then return jsonb_build_object('decision', 'weak_password'); end if;
        if a.reset_hash is not null and a.reset_until > now() and a.reset_tries < 5
           and a.reset_hash = encode(sha256(convert_to('reset:' || substr(v_phone, 2) || ':' || p_reset, 'UTF8')), 'hex') then
            update private.phone_accounts set password_hash = extensions.crypt(p_password, extensions.gen_salt('bf', 10)),
                                              reset_hash = null, reset_until = null, reset_tries = 0
            where phone = v_phone;
            v_ok := true;
        else
            update private.phone_accounts set reset_tries = reset_tries + 1 where phone = v_phone;
            insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'wrong_reset');
            return jsonb_build_object('decision', 'wrong_reset');
        end if;
    elsif p_password is not null and extensions.crypt(p_password, a.password_hash) = a.password_hash then
        v_ok := true;
    end if;
    if not v_ok then
        insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'wrong_password');
        return jsonb_build_object('decision', 'wrong_password');
    end if;
    update private.phone_accounts set device_digest = coalesce(v_device, device_digest), fingerprint = coalesce(v_fp, fingerprint),
                                      last_login_at = now()
    where phone = v_phone;
    select email into v_email from auth.users where id = a.user_id;
    insert into private.phone_access_attempts (sender, phone, outcome) values (v_sender, v_phone, 'login');
    return jsonb_build_object('decision', 'login', 'user_id', a.user_id, 'email', v_email);
end $$;
revoke all on function public.phone_access_decide(text, text, text, text, text, text, text) from public, anon, authenticated;

-- A2. 0060's bind under the number's lock (one writer per number with set_my_phone). It never takes a number from
-- another account: a sign-up proves no possession.
create or replace function public.phone_access_bind(p_phone text, p_user uuid, p_device text, p_fingerprint text, p_password text, p_full_name text)
returns jsonb language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_phone text := private.phone_e164(p_phone);
    v_name text := left(btrim(coalesce(p_full_name, '')), 80);
begin
    if v_phone is null or p_user is null or not private.phone_password_ok(p_password) then
        return jsonb_build_object('ok', false, 'error', 'bad_request');
    end if;
    perform pg_advisory_xact_lock(hashtext('phone:' || v_phone));
    insert into private.phone_accounts (phone, user_id, password_hash, device_digest, fingerprint, last_login_at)
    values (v_phone, p_user, extensions.crypt(p_password, extensions.gen_salt('bf', 10)),
            case when p_device ~ '^[A-Za-z0-9]{8,64}$' then public.identity_digest('device', p_device) end,
            case when p_fingerprint ~ '^[0-9a-f]{64}$' then p_fingerprint end, now());
    insert into public.drivers (id, full_name, phone) values (p_user, nullif(v_name, ''), v_phone)
    on conflict (id) do update set phone = coalesce(public.drivers.phone, excluded.phone),
                                   full_name = coalesce(public.drivers.full_name, excluded.full_name);
    insert into public.audit_log (actor, action, target) values (p_user, 'phone_register', p_user::text);
    return jsonb_build_object('ok', true);
exception when unique_violation then
    return jsonb_build_object('ok', false, 'error', 'taken');
end $$;
revoke all on function public.phone_access_bind(text, uuid, text, text, text, text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_decide(text, text, text, text, text, text, text) to service_role';
        execute 'grant execute on function public.phone_access_bind(text, uuid, text, text, text, text) to service_role';
    end if;
end $$;

-- A4. Uploads need a driver row and stay under a daily count per folder; «support» stays open to a blocked account on
-- purpose (0048), «receipts» does not. The administration is not counted.
insert into public.app_config (key, value) values ('storage_support_per_day', to_jsonb(60)), ('storage_receipts_per_day', to_jsonb(10))
on conflict (key) do nothing;

create or replace function private.storage_upload_allowed(p_uid uuid, p_bucket text, p_recent bigint) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select p_uid is not null and p_bucket in ('support', 'receipts')
       and exists (select 1 from public.drivers d where d.id = p_uid)
       and (p_bucket = 'support' or not private.account_blocked(p_uid))
       and coalesce(p_recent, 0) < case p_bucket when 'receipts' then coalesce(public.config_int('storage_receipts_per_day'), 10)
                                                 else coalesce(public.config_int('storage_support_per_day'), 60) end
$$;
revoke all on function private.storage_upload_allowed(uuid, text, bigint) from public, anon, authenticated;

create or replace function public.storage_upload_ok(p_bucket text) returns boolean
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_recent bigint := 0;
begin
    if public.is_admin() then return true; end if;
    if to_regclass('storage.objects') is not null then
        execute 'select count(*) from storage.objects o where o.bucket_id = $1 and (storage.foldername(o.name))[1] = $2
                 and o.created_at > now() - interval ''1 day'''
            into v_recent using p_bucket, v_uid::text;
    end if;
    return private.storage_upload_allowed(v_uid, p_bucket, v_recent);
end $$;
revoke all on function public.storage_upload_ok(text) from public, anon;
grant execute on function public.storage_upload_ok(text) to authenticated;

do $$
begin
    if to_regclass('storage.objects') is not null then
        drop policy if exists support_files_insert on storage.objects;
        create policy support_files_insert on storage.objects for insert to authenticated
            with check (bucket_id = 'support' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin())
                        and public.storage_upload_ok('support'));
        drop policy if exists receipts_driver_insert on storage.objects;
        create policy receipts_driver_insert on storage.objects for insert to authenticated
            with check (bucket_id = 'receipts' and (storage.foldername(name))[1] = auth.uid()::text and public.account_not_blocked()
                        and public.storage_upload_ok('receipts'));
    end if;
end $$;

-- A5. Receipts no transfer request names (re-uploads, a request deleted with its photo kept), older than a day so a
-- photo uploaded just before its request is never taken: the administration's daily cleanup deletes them.
create or replace function public.admin_receipt_orphans(p_limit integer default 200) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if to_regclass('storage.objects') is null then return '[]'::jsonb; end if;
    return coalesce((select jsonb_agg(f.name) from (
        select o.name from storage.objects o
        where o.bucket_id = 'receipts' and o.created_at < now() - interval '1 day'
          and not exists (select 1 from public.payment_requests p where p.receipt_path = o.name)
        order by o.created_at
        limit least(greatest(coalesce(p_limit, 200), 1), 500)) f), '[]'::jsonb);
end $$;
revoke all on function public.admin_receipt_orphans(integer) from public, anon;
grant execute on function public.admin_receipt_orphans(integer) to authenticated;

-- A6. 0004's admin_set_status: an administrator is never banned from here, oneself included.
create or replace function public.admin_set_status(p_driver uuid, p_status public.driver_status, p_note text default null)
returns void
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_note text;
begin
    perform public.require_admin();
    if p_status is null then
        raise exception 'bad_status' using errcode = '22023';
    end if;
    if p_status = 'banned' and (p_driver = auth.uid() or exists (select 1 from public.admins a where a.user_id = p_driver)) then
        raise exception 'admin_account' using errcode = '42501';
    end if;
    if p_note is not null and octet_length(p_note) > 2000 then
        raise exception 'bad_note' using errcode = '22023';
    end if;
    v_note := nullif(btrim(p_note), '');
    if char_length(v_note) > 500 then
        raise exception 'bad_note' using errcode = '22023';
    end if;
    update public.drivers
    set status = p_status,
        note = coalesce(v_note, note)
    where id = p_driver;
    if not found then
        raise exception 'no_driver' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'set_status', p_driver::text, jsonb_build_object('status', p_status, 'note', v_note));
end;
$$;
revoke all on function public.admin_set_status(uuid, public.driver_status, text) from public, anon;
grant execute on function public.admin_set_status(uuid, public.driver_status, text) to authenticated;

-- A8. 0030's admin_add_admin: the phone also finds a phone-password account (its number lives in phone_accounts).
create or replace function public.admin_add_admin(p_identity text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_id text := btrim(coalesce(p_identity, '')); v_phone text; v_ids uuid[]; v_user uuid; v_email text; v_found_phone text;
begin
    perform public.require_admin();
    if char_length(v_id) not between 5 and 120 then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    if position('@' in v_id) = 0 then
        v_phone := regexp_replace(v_id, '[^0-9]', '', 'g');
        if v_phone like '00%' then v_phone := substr(v_phone, 3); end if;
        if v_phone ~ '^05[0-9]{8}$' then v_phone := '966' || substr(v_phone, 2); end if;
        if v_phone !~ '^(966|962)[0-9]{8,9}$' then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    end if;
    select array_agg(distinct x.id) into v_ids from (
        select u.id from auth.users u
        where u.last_sign_in_at is not null
          and case when v_phone is null then lower(u.email) = lower(v_id)
                   else regexp_replace(coalesce(u.phone, ''), '[^0-9]', '', 'g') = v_phone end
        union
        select u.id from private.phone_accounts pa join auth.users u on u.id = pa.user_id
        where v_phone is not null and u.last_sign_in_at is not null and pa.phone = '+' || v_phone) x;
    if v_ids is null then return jsonb_build_object('ok', false, 'error', 'no_account'); end if;
    if cardinality(v_ids) > 1 then return jsonb_build_object('ok', false, 'error', 'ambiguous'); end if;
    v_user := v_ids[1];
    if exists (select 1 from public.admins where user_id = v_user) then return jsonb_build_object('ok', false, 'error', 'already_admin'); end if;
    select u.email, coalesce(u.phone, pa.phone) into v_email, v_found_phone
    from auth.users u left join private.phone_accounts pa on pa.user_id = u.id where u.id = v_user;
    insert into public.admins (user_id) values (v_user);
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'add_admin', v_user::text, jsonb_build_object('identity', coalesce(v_email, v_found_phone)));
    return jsonb_build_object('ok', true, 'user_id', v_user, 'email', v_email, 'phone', v_found_phone);
end $$;
revoke all on function public.admin_add_admin(text) from public, anon;
grant execute on function public.admin_add_admin(text) to authenticated;

-- C2 (coordinator, infra #19). 0041's license_status plus confirmed_accepts: the driver's own confirmed accepts the
-- server holds (a late trip confirmation included, the notification path's notif_* left out), so a reinstalled phone
-- shows the same count. Published builds ignore the new key.
create or replace function public.license_status(p_device_id text, p_version_code integer default null) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid            uuid := auth.uid();
    v_device         text;
    v_d              public.drivers%rowtype;
    v_policy         public.commercial_policy%rowtype;
    v_state          text;
    v_valid_until    timestamptz;
    v_paid_active    boolean := false;
    v_trial_active   boolean := false;
    v_trial_eligible boolean := false;
    v_confirmed      bigint := 0;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;
    if p_device_id is null or octet_length(p_device_id) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;
    v_device := btrim(p_device_id);
    if octet_length(v_device) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;
    if p_version_code is not null and p_version_code < 1 then
        raise exception 'bad_version_code' using errcode = '22023';
    end if;

    select * into v_policy from public.commercial_policy where singleton;
    if not found then
        raise exception 'commercial_policy_missing' using errcode = '55000';
    end if;
    select * into v_d from public.drivers where id = v_uid for update;

    if v_d.id is not null and v_d.status not in ('rejected', 'banned') and private.account_refused(v_uid, v_device) then
        v_d.status := 'banned';
    end if;

    if v_d.id is null then
        v_state := 'unregistered';
    elsif v_d.status in ('rejected', 'banned') then
        v_state := v_d.status::text;
    else
        if v_d.device_id is null then
            update public.drivers
            set device_id = v_device, device_bound_at = now()
            where id = v_uid;
            insert into public.audit_log (actor, action, target)
            values (v_uid, 'device_bound', v_uid::text);
            v_d.device_id := v_device;
        end if;

        if v_d.device_id <> v_device then
            v_state := 'device_mismatch';
        else
            v_paid_active := coalesce(v_d.pro_until, '-infinity'::timestamptz) > now();
            v_trial_active := v_policy.trial_enabled
                              and coalesce(v_d.trial_until, '-infinity'::timestamptz) > now();
            if v_d.status = 'pending' then
                v_state := 'pending';
            elsif v_paid_active then
                v_state := 'active';
                v_valid_until := v_d.pro_until;
            elsif v_trial_active then
                v_state := 'trial';
                v_valid_until := v_d.trial_until;
            else
                v_state := 'expired';
            end if;
        end if;

        v_trial_eligible := v_d.status not in ('rejected', 'banned')
                            and v_d.device_id = v_device
                            and not v_paid_active
                            and public.is_supported_customer_identity(v_uid)
                            and not exists (
                                select 1 from public.trial_claims c where c.account_id = v_uid
                            )
                            and not private.device_trial_taken(v_uid, v_device);
    end if;

    if v_d.id is not null then
        update public.drivers
        set last_seen_at = now(), app_version = coalesce(p_version_code, app_version)
        where id = v_uid;
        select coalesce(sum(e.event_count), 0) into v_confirmed from public.offer_telemetry_events e
        where e.ingested_by = v_uid and e.stage = 'CONFIRMATION_CONFIRMED' and coalesce(e.reason_code, '') not like 'notif\_%';
    end if;

    return jsonb_build_object(
        'state', v_state,
        'valid_until', v_valid_until,
        'server_time', now(),
        'grace_hours', public.config_int('offline_grace_hours'),
        'min_version_code', public.config_int('min_version_code'),
        'full_name', v_d.full_name,
        'announcement', (select value #>> '{}' from public.app_config where key = 'announcement'),
        'trial_until', v_d.trial_until,
        'pro_until', v_d.pro_until,
        'trial_eligible', v_trial_eligible,
        'trial_enabled', v_policy.trial_enabled,
        'trial_days', v_policy.trial_days,
        'confirmed_accepts', greatest(v_confirmed, 0)
    );
end;
$$;
revoke all on function public.license_status(text, integer) from public, anon;
grant execute on function public.license_status(text, integer) to authenticated;

-- C3 (coordinator, engine #32). A screen sample keeps up to 601 nodes (600 + the SabbaqRead node) in 160 000 bytes, the
-- whole sample 170 000, so a long card is kept whole; «capped» (optional) says the phone stopped at its own bound.
-- Published builds send at most 150 nodes and no «capped»: unchanged for them. 0099's function otherwise.
do $$
declare v_name text;
begin
    for v_name in select c.conname from pg_constraint c
                  where c.conrelid = 'public.screen_samples'::regclass and c.contype = 'c'
                    and pg_get_constraintdef(c.oid) like '%octet_length(%nodes%' loop
        execute format('alter table public.screen_samples drop constraint %I', v_name);
    end loop;
end $$;
alter table public.screen_samples add constraint screen_samples_nodes_check
    check (jsonb_typeof(nodes) = 'array' and jsonb_array_length(nodes) between 1 and 601 and octet_length(nodes::text) <= 160000);
alter table public.screen_samples add column if not exists capped boolean not null default false;

create or replace function public.ingest_screen_sample(p_sample jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_nodes jsonb := p_sample -> 'nodes';
    c_daily_cap constant integer := 20;
    v_ok boolean;
    v_id bigint;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('stored', false, 'reason', 'blocked'); end if;
    if jsonb_typeof(p_sample) <> 'object' or octet_length(p_sample::text) > 170000
       or coalesce(jsonb_typeof(p_sample -> 'capped'), 'boolean') <> 'boolean' then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    if jsonb_typeof(v_nodes) = 'array' and jsonb_array_length(v_nodes) > 0
       and not exists (select 1 from jsonb_array_elements(v_nodes) n
                       where jsonb_typeof(n) = 'object' and btrim(coalesce(n ->> 't', '')) <> '') then
        return jsonb_build_object('stored', false, 'reason', 'empty');
    end if;
    if (select count(*) from public.screen_samples where ingested_by = v_uid and day = (now() at time zone 'utc')::date) >= c_daily_cap then
        return jsonb_build_object('stored', false, 'reason', 'daily_cap');
    end if;
    select bool_and(
               jsonb_typeof(n) = 'object'
               and (n - array['c','v','b','k','e','t','d']) = '{}'::jsonb
               and coalesce(n ->> 'c', '') ~ '^[A-Za-z0-9.]{0,40}$'
               and coalesce(n ->> 'v', '') ~ '^[a-z0-9_]{0,64}$'
               and (n -> 'b' is null or (jsonb_typeof(n -> 'b') = 'array' and jsonb_array_length(n -> 'b') = 4
                    and not exists (select 1 from jsonb_array_elements(n -> 'b') e
                                    where jsonb_typeof(e) <> 'number' or e::text !~ '^-?[0-9]{1,6}$')))
               and coalesce(jsonb_typeof(n -> 'k'), 'boolean') = 'boolean'
               and coalesce(jsonb_typeof(n -> 'e'), 'boolean') = 'boolean'
               and (n -> 'd' is null or (jsonb_typeof(n -> 'd') = 'number' and (n ->> 'd')::numeric between 0 and 200))
               and coalesce(jsonb_typeof(n -> 't'), 'string') = 'string'
               and private.screen_text_ok(n ->> 't'))
      into v_ok
      from jsonb_array_elements(case when jsonb_typeof(v_nodes) = 'array' then v_nodes else '[]'::jsonb end) n;
    if not coalesce(v_ok, false) then raise exception 'invalid_sample' using errcode = '22023'; end if;
    if p_sample ->> 'reason' in ('no_directions', 'trip_mode_stuck')
       and exists (select 1 from jsonb_array_elements(v_nodes) n where length(n ->> 't') > 40) then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    insert into public.screen_samples (ingested_by, provider, target_app_version, app_version, reason, signature, nodes, capped)
    values (v_uid, p_sample ->> 'provider', nullif(p_sample ->> 'target_app_version', ''), p_sample ->> 'app_version',
            p_sample ->> 'reason', p_sample ->> 'signature', v_nodes, coalesce((p_sample ->> 'capped')::boolean, false))
    on conflict do nothing
    returning id into v_id;
    return jsonb_build_object('stored', v_id is not null, 'reason', case when v_id is null then 'duplicate' end);
exception when check_violation or not_null_violation or invalid_text_representation then
    raise exception 'invalid_sample' using errcode = '22023';
end $$;
revoke all on function public.ingest_screen_sample(jsonb) from public, anon;
grant execute on function public.ingest_screen_sample(jsonb) to authenticated;

-- A5b. A receipt a pending or approved request carries is the administration's evidence: not the driver's to delete.
create or replace function public.receipt_in_use(p_name text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.payment_requests r where r.receipt_path = p_name and r.status in ('pending', 'approved'))
$$;
revoke all on function public.receipt_in_use(text) from public, anon;
grant execute on function public.receipt_in_use(text) to authenticated;

do $$
begin
    if to_regclass('storage.objects') is not null then
        drop policy if exists receipts_driver_delete on storage.objects;
        create policy receipts_driver_delete on storage.objects for delete to authenticated
            using (bucket_id = 'receipts' and public.account_may_delete_files()
                   and (public.is_admin() or ((storage.foldername(name))[1] = auth.uid()::text and not public.receipt_in_use(name))));
    end if;
end $$;
