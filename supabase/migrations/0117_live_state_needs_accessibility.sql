-- 0117: «يراقب الآن» only when Sabbaq can actually read offers (owner 2026-11-22: «المراقبة تظهر شغالة … واذن امكانية
-- الوصول يظهر غير ممنوح»).
--
-- private.live_state (0020) said «monitoring» whenever the heartbeat had act=1, the driver's own switch. Android or
-- the phone maker can switch the accessibility service off (a11y=0) or leave it enabled but unbound (svc=0) while the
-- switch stays on: production 2026-11-16..22, four drivers, one for about 44 hours, between kills of the app
-- (kill_nudge) — no offer was read in those spans, yet the panel showed them watching. Now act=1 with a11y=0 or svc=0
-- is «online» (connected, not watching), the state every panel already shows as «متصل، المتابعة متوقفة», so the
-- published panel reads it right too; the driver page names the cause from the heartbeat flags. A heartbeat without
-- the flags (builds before them) keeps the old reading.

create or replace function private.live_state(p_heartbeat timestamptz, p_detail text) returns text
language sql stable set search_path = pg_catalog as $$
    select case
        when p_heartbeat is null then 'never'
        when p_heartbeat < now() - interval '12 minutes' then 'offline'
        when coalesce(p_detail, '') ~ '(^|,)act=1(,|$)'
             and coalesce(p_detail, '') !~ '(^|,)(a11y|svc)=0(,|$)' then 'monitoring'
        else 'online' end
$$;
