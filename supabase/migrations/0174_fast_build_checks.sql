-- Owner 2026-12-01: the statistics' 7-day and month tabs said «تعذر تحميل الإحصائيات» on a good connection. The cause:
-- every telemetry row (155 000 in 14 days) asked private.app_build_ran, a security-definer function (never inlined) that
-- called a PL/pgSQL app_code_of with an exception block (a subtransaction per row) and looked the forced minimum up in a
-- table per row: 4 seconds per use, several uses per tab, past the request's time limit. The same answer is now plain
-- expressions the planner inlines: the build number read from the name with no exception path, and the forced minimum
-- at a moment as a CASE over the few rows of private.min_version_history, rewritten whenever that history changes.

-- The build number from a name ending «-yyyyMMdd.HHmm» (minutes since 2020, as build.gradle.kts and 0076); null for any
-- other name. A day past a month's end rolls into the next month instead of failing, as no build is ever named so.
create or replace function private.app_code_of(p_name text) returns integer
language sql immutable as $$
    select case when p_name ~ '-20[0-9]{2}(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])[.]([01][0-9]|2[0-3])[0-5][0-9]$' then
        (((pg_catalog.make_date(substr(p_name, length(p_name) - 12, 4)::int, substr(p_name, length(p_name) - 8, 2)::int, 1)
           + (substr(p_name, length(p_name) - 6, 2)::int - 1)) - date '2020-01-01') * 1440
         + substr(p_name, length(p_name) - 3, 2)::int * 60 + substr(p_name, length(p_name) - 1, 2)::int)::integer end
$$;

-- private.min_code_at(at): the forced minimum in force at [at], written out from the history as literals.
create or replace function private.rebuild_min_code_at() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_cases text := '';
    v_else integer := coalesce(public.config_int('min_version_code'), 1);
    h record;
begin
    for h in select effective_at, min_code from private.min_version_history order by effective_at desc loop
        v_cases := v_cases || format(' when p_at >= %L::timestamptz then %s', h.effective_at, h.min_code);
    end loop;
    execute format('create or replace function private.min_code_at(p_at timestamptz) returns integer language sql stable as %L',
        case when v_cases = '' then format('select %s', v_else)
             else format('select case%s else %s end', v_cases, v_else) end);
    revoke all on function private.min_code_at(timestamptz) from public, anon, authenticated;
end $$;
revoke all on function private.rebuild_min_code_at() from public, anon, authenticated;

create or replace function private.min_version_history_changed() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform private.rebuild_min_code_at();
    return null;
end $$;
drop trigger if exists min_version_history_rebuild on private.min_version_history;
create trigger min_version_history_rebuild after insert or update or delete on private.min_version_history
    for each statement execute function private.min_version_history_changed();

select private.rebuild_min_code_at();

-- Plain SQL over plain SQL: inlined into each caller, so a row costs a comparison. Their callers are the server's own
-- functions; nothing here reads a table.
create or replace function private.app_build_ran(p_name text, p_at timestamptz) returns boolean
language sql stable as $$
    select coalesce(private.app_code_of(p_name), 2147483647) >= private.min_code_at(p_at)
$$;
create or replace function private.app_build_runs(p_name text) returns boolean
language sql stable as $$
    select coalesce(private.app_code_of(p_name), 2147483647) >= private.min_code_at('infinity'::timestamptz)
$$;
revoke all on function private.app_code_of(text) from public, anon, authenticated;
revoke all on function private.app_build_ran(text, timestamptz) from public, anon, authenticated;
revoke all on function private.app_build_runs(text) from public, anon, authenticated;

-- The two telemetry helpers every statistic calls per row carried a SET clause, which keeps a function from being
-- inlined: their bodies use only built-in operators, so the clause goes and they inline too.
do $$
declare f regprocedure;
begin
    for f in select p.oid::regprocedure from pg_proc p join pg_namespace n on n.oid = p.pronamespace
             where n.nspname = 'private' and p.proname in ('telemetry_is_read_miss', 'misses_per_offer') loop
        execute format('alter function %s reset search_path', f);
    end loop;
end $$;
