-- 0085: support photos and voice notes go with their messages (owner, 2026-11-13: «تحذف لتوفير مساحة التخزين»).
-- purge_support_threads removes closed threads after 180 days, but their files stayed in the "support" bucket: storage
-- is deleted through the Storage API, not SQL. The administration's app asks for the files no message names any more
-- (older than a day, so a file uploaded just before its message is sent is never taken) and deletes them, once a day.

create or replace function public.admin_support_orphans(p_limit integer default 200) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if to_regclass('storage.objects') is null then return '[]'::jsonb; end if;
    return coalesce((select jsonb_agg(f.name) from (
        select o.name from storage.objects o
        where o.bucket_id = 'support' and o.created_at < now() - interval '1 day'
          and not exists (select 1 from public.support_messages m where m.image_path = o.name or m.audio_path = o.name)
        order by o.created_at
        limit least(greatest(coalesce(p_limit, 200), 1), 500)) f), '[]'::jsonb);
end $$;
revoke all on function public.admin_support_orphans(integer) from public, anon;
grant execute on function public.admin_support_orphans(integer) to authenticated;
