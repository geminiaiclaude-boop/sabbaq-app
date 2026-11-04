-- 0034: a receipt photo or a support photo / voice note is recorded only when the file was really
-- uploaded (code review 2026-11-04, PAY-01). The paths were already confined to the driver's own
-- folder; a path to a file that was never uploaded left the administration a broken photo.
-- Checked on the rows themselves, so every RPC that writes them (submit_payment_request, support_send,
-- admin_support_reply) is covered. Where the storage schema is absent (local database tests) there is
-- nothing to check against and the row is accepted.

create or replace function private.storage_object_exists(p_bucket text, p_path text) returns boolean
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_found boolean;
begin
    if p_path is null then return true; end if;
    if to_regclass('storage.objects') is null then return true; end if;
    execute 'select exists (select 1 from storage.objects where bucket_id = $1 and name = $2)' into v_found using p_bucket, p_path;
    return v_found;
end $$;
revoke all on function private.storage_object_exists(text, text) from public, anon, authenticated;

create or replace function private.payment_receipt_uploaded() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.receipt_path is distinct from old.receipt_path or tg_op = 'INSERT' then
        if not private.storage_object_exists('receipts', new.receipt_path) then
            raise exception 'receipt_not_uploaded' using errcode = '22023';
        end if;
    end if;
    return new;
end $$;
drop trigger if exists payment_receipt_uploaded on public.payment_requests;
create trigger payment_receipt_uploaded before insert or update of receipt_path on public.payment_requests
    for each row execute function private.payment_receipt_uploaded();

create or replace function private.support_files_uploaded() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not private.storage_object_exists('support', new.image_path) or not private.storage_object_exists('support', new.audio_path) then
        raise exception 'file_not_uploaded' using errcode = '22023';
    end if;
    return new;
end $$;
drop trigger if exists support_files_uploaded on public.support_messages;
create trigger support_files_uploaded before insert on public.support_messages
    for each row execute function private.support_files_uploaded();
