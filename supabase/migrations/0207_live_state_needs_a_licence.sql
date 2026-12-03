-- «Monitoring now» needs the licence too (owner 2026-12-03: «abdo hamid» and «فهد» showed monitoring while their
-- subscription page said ended). Their phones still send act=1 with a11y=1 and svc=1 after the period ended, and lic=0:
-- the switch is on and the service bound, but the gate refuses every tap (SnipingGate, no licence). A heartbeat saying
-- lic=0 is «connected, monitoring off», as the accessibility service off is (0117). A heartbeat without the flag (older
-- builds) keeps its old reading. Every board reads this one function, so the published administration panel shows it right.
create or replace function private.live_state(p_heartbeat timestamptz, p_detail text) returns text
language sql stable set search_path = pg_catalog as $$
    select case
        when p_heartbeat is null then 'never'
        when p_heartbeat < now() - interval '12 minutes' then 'offline'
        when coalesce(p_detail, '') ~ '(^|,)act=1(,|$)'
             and coalesce(p_detail, '') !~ '(^|,)(a11y|svc|lic)=0(,|$)' then 'monitoring'
        else 'online' end
$$;
