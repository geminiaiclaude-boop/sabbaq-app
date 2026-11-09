-- 0062 (2026-11-09): 0061 let a phone-password account in only when it arrived confirmed, but Supabase Auth's admin
-- createUser inserts the user first and confirms it in a second write, so the Edge function still failed
-- (unexpected_failure). The mark is now app metadata: {"sabbaq_phone": true} is set by the Edge function's admin call,
-- and a public sign-up can never write app metadata, so the same address from a public sign-up (taking a driver's number
-- first) is still refused. The account never keeps a password.
create or replace function public.reject_new_password_signup() returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
begin
    if coalesce(new.raw_app_meta_data ->> 'provider', '') = 'phone' then
        new.encrypted_password := '';
        return new;
    end if;
    if lower(coalesce(new.email, '')) ~ '^phone-[0-9]{11,15}@users\.sabbaq\.invalid$' then
        if tg_op = 'INSERT' and coalesce(new.raw_app_meta_data ->> 'sabbaq_phone', '') <> 'true' then
            raise exception 'phone_account_reserved' using errcode = '22023';
        end if;
        new.encrypted_password := '';
        return new;
    end if;
    if coalesce(nullif(new.encrypted_password, ''), '') <> ''
       and (tg_op = 'INSERT' or coalesce(nullif(old.encrypted_password, ''), '') = '') then
        raise exception 'password_signup_disabled' using errcode = '22023';
    end if;
    return new;
end;
$$;

revoke all on function public.reject_new_password_signup() from public, anon, authenticated;
