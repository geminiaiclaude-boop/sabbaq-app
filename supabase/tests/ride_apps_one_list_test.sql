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
    if found_lists < 5 then raise exception 'expected the ride-app lists of the current functions, found %', found_lists; end if;
end $$;
