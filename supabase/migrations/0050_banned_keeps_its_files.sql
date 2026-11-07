-- 0050: a banned account cannot erase its receipts and support files with the token it still holds: deleting
-- them is the administration's decision (0044 refuses its account deletion, but the phone deleted files first).
-- A side account refused on the same device may still delete itself (0045), so only the banned status counts.

create or replace function public.account_may_delete_files() returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select public.is_admin() or not exists (select 1 from public.drivers d where d.id = auth.uid() and d.status = 'banned');
$$;
revoke all on function public.account_may_delete_files() from public, anon;
grant execute on function public.account_may_delete_files() to authenticated;

do $$
begin
    if to_regclass('storage.objects') is not null then
        drop policy if exists receipts_driver_delete on storage.objects;
        create policy receipts_driver_delete on storage.objects for delete to authenticated
            using (bucket_id = 'receipts' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin()) and public.account_may_delete_files());
        drop policy if exists support_files_delete on storage.objects;
        create policy support_files_delete on storage.objects for delete to authenticated
            using (bucket_id = 'support' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin()) and public.account_may_delete_files());
    end if;
end $$;
