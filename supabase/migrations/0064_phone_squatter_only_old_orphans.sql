-- 0064 (2026-11-09, security review of 0063): two sign-ups racing for one number could make the second delete the first's
-- fresh account before its number was bound. A "squatter" is now only an address with no number behind it that is older
-- than 10 minutes: what is left of a sign-up that failed, never one in progress. Supabase Auth's public sign-up refuses the
-- phone sign-in's .invalid addresses itself (email_address_invalid, checked live on production), so such an address can
-- only come from the Edge function; the signup guard (0063) cannot tell its writes apart because Supabase Auth makes both
-- as the same database role.
create or replace function public.phone_access_squatter(p_email text) returns uuid
language sql stable security definer set search_path = pg_catalog, public as $$
    select u.id from auth.users u
    where lower(u.email) = lower(p_email)
      and lower(p_email) ~ '^phone-[0-9]{11,15}@users\.sabbaq\.invalid$'
      and u.created_at < now() - interval '10 minutes'
      and not exists (select 1 from private.phone_accounts pa where pa.user_id = u.id)
    limit 1
$$;
revoke all on function public.phone_access_squatter(text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.phone_access_squatter(text) to service_role';
    end if;
end $$;
