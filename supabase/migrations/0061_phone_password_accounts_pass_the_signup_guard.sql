-- 0061 (2026-11-09): the phone-password accounts of 0060 could not be created in production. Supabase Auth's admin
-- createUser writes a random password hash even when none is given, and the 0004/0053 guard refused every new password
-- hash (unexpected_failure, the same guard that once stopped phone sign-ups, 0053). An account of the phone sign-in
-- (phone-<digits>@users.sabbaq.invalid) is let in only when it arrives already confirmed, which only the Edge function's
-- admin call does, and never keeps a password: its password lives as a bcrypt hash in private.phone_accounts. The same
-- address arriving unconfirmed (a public sign-up trying to take a driver's number first) is refused.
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
        if tg_op = 'INSERT' and new.email_confirmed_at is null then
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
