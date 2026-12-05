-- Gemini 279 #132: (1) an upgrade is approved by the guard only after reading its own minimum under rollout (30 offers
-- on two devices), not at once on no data; (2) a new policy's rollout split uses md5, stable across Postgres versions,
-- while every policy already served keeps the hashtext split it started with, so no driver moves mid-rollout.
alter table public.engine_policies add column if not exists bucket_md5 boolean not null default true;
update public.engine_policies set bucket_md5 = false where bucket_md5;

create or replace function private.engine_policy_serves(c public.engine_policies, p_driver uuid) returns boolean
language sql immutable as $$
    select c.status in ('pilot', 'rollout') and (p_driver = any (c.pilot_drivers)
        or (c.status = 'rollout' and case when c.bucket_md5
                then mod(('x' || substr(md5(p_driver::text || ':' || c.version), 1, 8))::bit(32)::bigint, 100) < c.rollout_pct
                else mod(abs(hashtext(p_driver::text || ':' || c.version)::bigint), 100) < c.rollout_pct end))
$$;
revoke all on function private.engine_policy_serves(public.engine_policies, uuid) from public, anon, authenticated;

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
    -- One run at a time (audit 16 §7.2): a slow run and the next one never overlap, nor wait holding a connection.
    if not pg_try_advisory_xact_lock(hashtext('engine_policy_guard_run')) then return 'busy'; end if;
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
                                                          'ep' || prev.version, false, v_since - v_span, v_since, to_jsonb(cp));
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
                                                      v_btag, v_bothers, v_bs, v_bu, to_jsonb(cp));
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
        -- Gemini 279 #132: an upgrade is approved once it has read the guard's own minimum (30 offers on two devices)
        -- under its rollout, never on no data at all; until then it serves at 100% and the withdrawal above guards it.
        select * into pc from private.engine_policy_window('ep' || c.version, false, c.rollout_at, now());
        if pc.offers < 30 or pc.devices < 2 then return 'healthy:soaking'; end if;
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
            format('اعتُمدت السياسة %s بعد أن قرأت 30 عرضًا على جوالين: ترقية لا تُسقط شيئًا من السياسة السابقة. يراقبها الحارس 48 ساعة ويعيد السابقة وحده إن ساء القبول أو القراءة.', c.version), 'info');
    else
        perform private.engine_policy_tell('اعتماد تلقائي لسياسة المحرك',
            format('اعتُمدت السياسة %s: القبول %s%% مقابل %s%%، والقراءة %s%% مقابل %s%% (%s، %s نتيجة نقر منذ طرحها).', c.version,
                   round(c_conf * 100), round(b_conf * 100), round(c_read * 100), round(b_read * 100),
                   case v_base when 'fleet' then 'بقية الأسطول' else 'السياسة المعتمدة قبل طرحها' end, v_outcomes), 'info');
    end if;
    return 'promoted:' || c.version;
end $$;
