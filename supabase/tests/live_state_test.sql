-- 0117: «monitoring» needs the accessibility service on and bound, not only the driver's switch.
\set ON_ERROR_STOP on
reset role;
do $$
begin
    if private.live_state(now(), 'a11y=1,svc=1,act=1,dis=1') <> 'monitoring' then
        raise exception 'EXPECTATION FAILED: a working device is monitoring'; end if;
    if private.live_state(now(), 'a11y=0,svc=0,act=1,dis=1') <> 'online' then
        raise exception 'EXPECTATION FAILED: accessibility off is not monitoring (the 2026-11-22 report)'; end if;
    if private.live_state(now(), 'a11y=1,svc=0,act=1') <> 'online' then
        raise exception 'EXPECTATION FAILED: an unbound service is not monitoring'; end if;
    -- 0207: the period ended (lic=0) with the switch on and the service bound: the gate refuses every tap.
    if private.live_state(now(), 'a11y=1,svc=1,act=1,dis=1,ses=1,lic=0') <> 'online' then
        raise exception 'EXPECTATION FAILED: an ended licence is not monitoring (abdo hamid, 2026-12-03)'; end if;
    if private.live_state(now(), 'a11y=1,svc=1,act=1,dis=1,ses=1,lic=1') <> 'monitoring' then
        raise exception 'EXPECTATION FAILED: a valid licence is monitoring'; end if;
    if private.live_state(now(), 'act=1') <> 'monitoring' then
        raise exception 'EXPECTATION FAILED: a heartbeat without the flags keeps the old reading'; end if;
    if private.live_state(now(), 'a11y=1,svc=1,act=0') <> 'online' then
        raise exception 'EXPECTATION FAILED: the switch off is online'; end if;
    if private.live_state(now() - interval '1 hour', 'a11y=1,svc=1,act=1') <> 'offline' then
        raise exception 'EXPECTATION FAILED: an old heartbeat is offline'; end if;
end $$;
