-- 06 P-06: every current function that lists the ride apps lists exactly private.ride_apps(), so adding one ride app
-- cannot leave a function that silently refuses it.
do $$
declare
    f record;
    m text[];
    found_lists int := 0;
    canon text[] := (select array_agg(a order by a) from unnest(private.ride_apps()) a);
    listed text[];
begin
    for f in select p.oid::regprocedure::text as name, p.prosrc from pg_proc p join pg_namespace n on n.oid = p.pronamespace
             where n.nspname in ('public', 'private') and p.prosrc ~ '''jeeny''' and p.proname <> 'ride_apps' loop
        for m in select regexp_matches(f.prosrc, '[(\[]\s*(''jeeny''[^)\]]*)[)\]]', 'g') loop
            listed := (select array_agg(trim(both '''' from trim(x)) order by trim(both '''' from trim(x)))
                       from unnest(string_to_array(m[1], ',')) x);
            -- A list of ride apps (two of them at least), not a comparison like p_provider = 'jeeny' or a pair like
            -- ('jeeny', 'j') that maps one app to its letter.
            if (select count(*) from unnest(listed) x where x = any(canon)) >= 2 then
                found_lists := found_lists + 1;
                if listed is distinct from canon then
                    raise exception 'ride app list % in % differs from private.ride_apps() %', listed, f.name, canon;
                end if;
            end if;
        end loop;
    end loop;
    -- Gemini 279 #44 (0180): no current function writes the list out any more; each reads private.ride_apps().
    if found_lists <> 0 then raise exception 'a current function still writes the ride-app list out (% found)', found_lists; end if;
end $$;

-- 0180: a self-repair note names a served ride app only.
do $$
begin
    perform public.autoheal_note((select secret from private.autoheal_secret), 'uber', '1.0', 'no_samples', 'x');
    perform public.autoheal_note((select secret from private.autoheal_secret), 'bolt', '9.9.8', 'no_samples', 'x');
    if exists (select 1 from private.autoheal_log where provider = 'uber') then raise exception 'a note for an unserved name was kept'; end if;
    if not exists (select 1 from private.autoheal_log where provider = 'bolt' and version = '9.9.8') then raise exception 'a served app''s note was dropped'; end if;
    delete from private.autoheal_log where version in ('1.0', '9.9.8') and provider in ('uber', 'bolt');
end $$;
