-- 0027: pg_net, so the database calls push-send the moment a wake-up is queued (0026). Supabase ships
-- the extension but leaves it off; the local test database does not have it and is skipped.
do $$
begin
    if exists (select 1 from pg_available_extensions where name = 'pg_net') then
        create extension if not exists pg_net with schema extensions;
    end if;
end $$;
