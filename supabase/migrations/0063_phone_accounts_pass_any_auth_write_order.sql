-- 0063 (2026-11-09): 0061 and 0062 tried to tell the Edge function's admin createUser from a public sign-up inside the
-- signup guard, by the confirmation and then by app metadata; production still failed (unexpected_failure), because
-- Supabase Auth writes those in later statements than the INSERT. The guard no longer guesses: an account of the phone
-- sign-in (phone-<digits>@users.sabbaq.invalid) is always let in and never keeps a password (its password lives as a
-- bcrypt hash in private.phone_accounts). Taking a driver's number first through a public sign-up is closed where the
-- truth is: the Edge function treats an existing address with no row in private.phone_accounts as a squatter, deletes
-- it and creates the real account; such an address can never sign in meanwhile (unconfirmed, no password).
create or replace function public.reject_new_password_signup() returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
begin
    if coalesce(new.raw_app_meta_data ->> 'provider', '') = 'phone'
       or lower(coalesce(new.email, '')) ~ '^phone-[0-9]{11,15}@users\.sabbaq\.invalid$' then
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

/* An auth user with the phone sign-in's address but no number behind it: a squatter the Edge function removes. */
create or replace function public.phone_access_squatter(p_email text) returns uuid
language sql stable security definer set search_path = pg_catalog, public as $$
    select u.id from auth.users u
    where lower(u.email) = lower(p_email)
      and lower(p_email) ~ '^phone-[0-9]{11,15}@users\.sabbaq\.invalid$'
      and not exists (select 1 from private.phone_accounts pa where pa.user_id = u.id)
    limit 1
$$;
revoke all on function public.phone_access_squatter(text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_squatter(text) to service_role';
    end if;
end $$;
