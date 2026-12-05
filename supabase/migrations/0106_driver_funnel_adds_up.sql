-- 0106: the driver's funnel adds up (owner 2026-11-19: «حلل واصلح وعالج اسباب الفروق بين الطلبات راها و طابقة شروطة و
-- رفضت ونقرات القبول وقبول موكد»).
--
-- 1. The live accept test (LiveAcceptTestActivity) reported its result as CLICK_RESULT «selftest_ok/fail», so every
--    statistic counted it as a tap of an offer (one driver: 9 taps for 8 matched offers). It is kept as ACCEPT_DISPATCHED,
--    which no statistic counts as a tap; the new build reports it so itself.
-- 2. The driver page showed seen, matched, turned down, taps and confirmed with nothing for the rest, so the five never
--    agreed. private.driver_activity now also returns «undecided» (seen, neither matched nor turned down: a cooldown after
--    a tap, a tap waiting for its confirmation, monitoring off) and «unconfirmed» (taps whose offer vanished, or that
--    another offer replaced), and keeps confirmed and unconfirmed within the taps of the same window (an outcome can land
--    inside a window whose tap was just before it). The published builds count a turned-down offer once per redraw; seen
--    is never shown below matched + turned down. The keys the published admin panel reads stay as they were.

create or replace function private.selftest_is_no_tap() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    new.stage := 'ACCEPT_DISPATCHED';
    return new;
end $$;
revoke all on function private.selftest_is_no_tap() from public, anon, authenticated;

drop trigger if exists offer_telemetry_selftest_is_no_tap on public.offer_telemetry_events;
create trigger offer_telemetry_selftest_is_no_tap before insert on public.offer_telemetry_events
    for each row when (new.stage = 'CLICK_RESULT' and new.reason_code like 'selftest\_%')
    execute function private.selftest_is_no_tap();

update public.offer_telemetry_events set stage = 'ACCEPT_DISPATCHED'
where stage = 'CLICK_RESULT' and reason_code like 'selftest\_%';

create or replace function private.driver_activity(p_driver uuid, p_window interval) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'offers', n.offers,
        'frames', n.frames,
        'matched', n.matched, 'rejected', n.rejected,
        'undecided', greatest(n.offers - greatest(n.matched, n.confirmed) - n.rejected, 0),
        'taps', n.taps,
        'confirmed', n.confirmed_in,
        'unconfirmed', case when n.taps = 0 then n.unconfirmed else least(n.unconfirmed, greatest(n.taps - n.confirmed_in, 0)) end)
    from (
        -- Builds before 0024 sent no «matched»: a confirmed accept stands for it.
        select m.*, greatest(m.new_offers, greatest(m.matched, m.confirmed) + m.rejected) offers, case when m.taps = 0 then m.confirmed else least(m.confirmed, m.taps + m.confirmed_only) end confirmed_in
        from (
            select coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) new_offers,
                   coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0) frames,
                   coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0) matched,
                   coalesce(sum(event_count) filter (where stage = 'REJECTED'), 0) rejected,
                   coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed,
                   -- Builds that send no tap (before CLICK_RESULT) keep their outcomes as sent. An accept confirmed with no tap in the window (the notification path, a tap just before it) still counts.
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED' and reason_code not in ('post_click_confirmed', 'late_trip_confirmed')), 0) confirmed_only,
                   coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0) unconfirmed
            from public.offer_telemetry_events
            where ingested_by = p_driver and received_at >= now() - p_window) m) n
$$;
revoke all on function private.driver_activity(uuid, interval) from public, anon, authenticated;
