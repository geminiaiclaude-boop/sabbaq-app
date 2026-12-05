-- Gemini 279 #44 (audit 06 P-06), what 0180 missed: the fleet statistics (admin_app_stats_0112, 0131) and the two copies
-- the statistics job runs (0175) still wrote the ride apps out, «provider in ('jeeny', 'bolt', 'petra')». Each now reads
-- private.ride_apps() (immutable, folded by the planner as the literal was). Restated from their live definitions,
-- the list the only change; ride_apps_one_list_test keeps no current function writing the list.
do $$
declare
    d text;
    f text;
    n int := 0;
    v_list text := 'provider in (''jeeny'', ''bolt'', ''petra'')';
begin
    foreach f in array array['public.admin_app_stats_0112(integer,text)', 'private.app_stats_0112_body(integer,text)', 'private.app_stats_body(integer,text)'] loop
        d := pg_get_functiondef(f::regprocedure);
        if position(v_list in d) > 0 then execute replace(d, v_list, 'provider = any (private.ride_apps())'); n := n + 1; end if;
    end loop;
    if n = 0 then raise exception 'no statistics function wrote the ride app list: nothing to restate'; end if;
end $$;
