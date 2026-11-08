-- 0053: a new Saudi number could never sign in. Supabase Auth signs a new phone number up with a temporary random
-- password before sending the code (auth internal/api/otp.go, "Sign them up with temporary password"), and the 0004
-- trigger refused every new password hash: POST /otp answered 500 password_signup_disabled (2026-11-08), and no
-- phone account exists in production. The provider is written into raw_app_meta_data before the INSERT
-- (SignupParams.ToUserModel), so the trigger now refuses a new password only for the e-mail path it was written
-- against. A phone account still needs its number confirmed by SMS before it is a customer identity.
create or replace function public.reject_new_password_signup() returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
begin
    if coalesce(nullif(new.encrypted_password, ''), '') <> ''
       and (tg_op = 'INSERT' or coalesce(nullif(old.encrypted_password, ''), '') = '')
       and coalesce(new.raw_app_meta_data ->> 'provider', '') <> 'phone' then
        raise exception 'password_signup_disabled' using errcode = '22023';
    end if;
    return new;
end;
$$;

revoke all on function public.reject_new_password_signup() from public, anon, authenticated;
