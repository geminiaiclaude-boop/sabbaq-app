-- 0065 (server review, 2026-11-09): a driver who signed up with a phone number and a password (0060) never got the free
-- trial. The trial and the licence's trial_eligible ask is_supported_customer_identity, which knew only Google and an
-- SMS-confirmed Saudi number; the phone sign-in's accounts are e-mail accounts with a synthetic address, so start_trial
-- answered unsupported_or_unverified_identity and the new driver was left with no access. A phone sign-in account is a
-- supported identity: one account per number, and the trial stays one per phone through the device and hardware ledgers.
create or replace function public.is_supported_customer_identity(p_user_id uuid) returns boolean
language sql
stable
security definer
set search_path = pg_catalog, public
as $$
    select exists (
        select 1
        from auth.users u
        where u.id = p_user_id
          and (
              coalesce(u.raw_app_meta_data ->> 'provider', '') = 'google'
              or coalesce(u.raw_app_meta_data -> 'providers', '[]'::jsonb) ? 'google'
              or (
                  u.phone_confirmed_at is not null
                  and u.phone ~ '^[+]?9665[0-9]{8}$'
              )
          )
    ) or exists (select 1 from private.phone_accounts pa where pa.user_id = p_user_id);
$$;
revoke all on function public.is_supported_customer_identity(uuid) from public, anon, authenticated;
