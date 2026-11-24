-- 0103: an upgrade is promoted at once and watched for 48 hours; any other full rollout is judged on everything since
-- its rollout (owner 2026-11-19: «لماذا لا تعتمد مباشر وهي مفترض ترقية ولا تؤثر على القبول السابق»).
--
-- 0102 promoted a full rollout after a day with 30 tap outcomes in the guard's last 6 hours, but the fleet makes 27 to
-- 60 a day (2026-11-15..19): a healthy policy would have stayed a candidate. And a policy that keeps everything the
-- active one has (0098: nothing dropped) only adds to it; out to every phone, «candidate» and «active» serve the same
-- phones the same body. Now:
--   withdraw   a candidate whose last 6 hours (when they hold 30 offers from 2 phones) read 15 points worse or confirm
--              provably worse (Wilson 95%) than the rest of the fleet, or than the active policy before the rollout.
--   upgrade    a candidate rolled out to 100% that drops nothing from the active policy is promoted at once.
--   watch      for 48 hours after a promotion, the guard compares the new active policy since its rollout with the one
--              it replaced, over the same length of time before (24 hours to 7 days), by the withdrawal rules; worse,
--              the previous policy is active again and the administrators are told.
--   judge      a full rollout that drops something (acknowledged, 0098) is promoted after a day on all its traffic since
--              the rollout: 30 offers from 2 phones and 30 tap outcomes, acceptance at least the baseline's (owner
--              2026-11-18: «80% فالجديدة 80% وفوق»), reading at most 2 points lower.
-- A pilot or a partial rollout is never promoted by itself.

-- Numbers of one tag, or of every tag but one, in a window; each driver weighted as engine_policy_rows does.
create or replace function private.engine_policy_window(p_tag text, p_others boolean, p_since timestamptz, p_until timestamptz)
returns table (devices bigint, offers numeric, misses numeric, confirmed numeric, unconfirmed numeric)
language sql stable security definer set search_path = pg_catalog, public as $$
    select count(distinct driver), coalesce(sum(offers), 0), coalesce(sum(misses), 0), coalesce(sum(confirmed), 0), coalesce(sum(unconfirmed), 0)
    from private.engine_policy_rows_between(p_since, p_until)
    where (not p_others and tag = p_tag) or (p_others and tag <> p_tag)
$$;
revoke all on function private.engine_policy_window(text, boolean, timestamptz, timestamptz) from public, anon, authenticated;

-- The withdrawal rule (0097) on two sets of numbers: a reason when the first is worse, else null.
create or replace function private.engine_policy_worse(c_offers numeric, c_misses numeric, c_conf numeric, c_unconf numeric,
                                                       b_offers numeric, b_misses numeric, b_conf numeric, b_unconf numeric) returns text
language plpgsql immutable as $$
declare cr numeric; br numeric; cc numeric; bc numeric; cu numeric;
begin
    cr := c_offers / nullif(c_offers + c_misses, 0);
    br := b_offers / nullif(b_offers + b_misses, 0);
    cc := c_conf / nullif(c_conf + c_unconf, 0);
    bc := b_conf / nullif(b_conf + b_unconf, 0);
    cu := private.wilson_upper(round(c_conf)::int, round(c_conf + c_unconf)::int);
    if cr is not null and br is not null and cr < br - 0.15 then return format('guard:read %s%% vs %s%%', round(cr * 100), round(br * 100)); end if;
    if cu is not null and bc is not null and c_conf + c_unconf >= 5 and cu < bc then return format('guard:confirmed %s%% vs %s%%', round(cc * 100), round(bc * 100)); end if;
    return null;
end $$;
revoke all on function private.engine_policy_worse(numeric, numeric, numeric, numeric, numeric, numeric, numeric, numeric) from public, anon, authenticated;

create or replace function private.engine_policy_tell(p_title text, p_body text, p_kind text) returns void
language sql security definer set search_path = pg_catalog, public as $$
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, p_title, p_body, p_kind, null from public.admins a where exists (select 1 from public.drivers d where d.id = a.user_id)
$$;
revoke all on function private.engine_policy_tell(text, text, text) from public, anon, authenticated;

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
    update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100 where version = c.version;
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
