-- 0097: the guard withdraws a policy only when it is surely worse, never on a handful of taps (owner 2026-11-18:
-- «السياسة الجديدة لا تحذف الذي كان يعمل بل ترقّيه؛ إذا كانت نسبة القبول 80% فالجديدة 80% وفوق»).
--
-- The acceptance rate stays the one the administration reads everywhere: confirmed taps out of taps with an outcome
-- (confirmed / (confirmed + timeout)). What changes is when a lower rate counts. The guard used to compare two point
-- rates once the candidate had 5 tap outcomes, and policy v3 was withdrawn on 2026-11-17 14:30 for «guard:confirmed
-- 60% vs 86%» on 5–6 taps from two phones, one of them a tap that a code bug (negative coordinates, fixed in 563de96)
-- made fail before it was sent. Five taps cannot tell 60% from 86%.
--
-- Now the candidate is withdrawn for acceptance only when even the upper end of its 95% Wilson interval is below the
-- rest of the fleet's rate: the data must show it is worse, not merely allow it. A policy that keeps what works holds
-- its rate and is never withdrawn by chance; a real regression is withdrawn as soon as its taps prove it (40 taps at
-- 60% against 80%). The read check, and the minimum traffic before any verdict, are unchanged.
create or replace function private.wilson_upper(p_hits numeric, p_total numeric) returns numeric
language sql immutable set search_path = pg_catalog as $$
    select case when coalesce(p_total, 0) <= 0 then null else
        (p_hits / p_total + 1.9208 / p_total
         + 1.96 * sqrt(greatest(p_hits / p_total * (1 - p_hits / p_total), 0) / p_total + 0.9604 / (p_total * p_total)))
        / (1 + 3.8416 / p_total) end
$$;
revoke all on function private.wilson_upper(numeric, numeric) from public, anon, authenticated;

create or replace function private.engine_policy_guard() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    c public.engine_policies;
    cand record; base record;
    c_read numeric; b_read numeric; c_conf numeric; b_conf numeric; c_upper numeric; v_reason text;
begin
    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if not found then return 'no_candidate'; end if;
    select * into cand from private.engine_policy_numbers(6) where tag = 'ep' || c.version;
    if not found or cand.offers < 30 or cand.devices < 2 then return 'too_little'; end if;
    -- The rest of the fleet: every real tag but the candidate's, each driver counted once.
    select count(distinct driver) devices, coalesce(sum(offers), 0) offers, coalesce(sum(misses), 0) misses,
           coalesce(sum(confirmed), 0) confirmed, coalesce(sum(unconfirmed), 0) unconfirmed
    into base from private.engine_policy_rows(6) where tag <> 'ep' || c.version;
    if base.offers < 30 then return 'no_baseline'; end if;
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
    if v_reason is null then return 'healthy'; end if;
    perform private.engine_policy_end(c.version, v_reason, null);
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    select a.user_id, 'تراجع تلقائي عن سياسة المحرك',
           format('أُوقفت السياسة %s لأن أداءها أسوأ من بقية الأسطول (%s). عادت الهواتف إلى السياسة السابقة.', c.version, substr(v_reason, 7)),
           'warning', null
    from public.admins a where exists (select 1 from public.drivers d where d.id = a.user_id);
    return v_reason;
end $$;
revoke all on function private.engine_policy_guard() from public, anon, authenticated;
