-- Gemini 279 #88 (audit 06 M-03): a limited administrator (support, payments) whose account is blocked, by its own ban
-- or by a blocklist match on its device, email or phone (private.account_blocked, 0044), no longer passes is_admin() nor
-- gets a role for the storage policies. The administration app asks no licence, so its session was never refused.
-- A full administrator is not refused here: a blocklist match on the owner's own phone would otherwise lock the only
-- one who can lift it, and no full administrator can be banned (admin_block_account refuses an administrator).

create or replace function public.admin_role() returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select a.role from public.admins a
    where a.user_id = auth.uid() and (a.role = 'full' or not private.account_blocked(auth.uid()))
$$;
revoke all on function public.admin_role() from public, anon;
grant execute on function public.admin_role() to authenticated;

create or replace function public.is_admin() returns boolean
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_role text; v_fn text;
begin
    select a.role into v_role from public.admins a where a.user_id = auth.uid();
    if v_role is null then return false; end if;
    if v_role = 'full' then return true; end if;
    if private.account_blocked(auth.uid()) then return false; end if;
    v_fn := substring(coalesce(current_setting('request.path', true), '') from '^/rpc/([a-z0-9_]+)$');
    return v_fn is not null and exists (select 1 from private.admin_role_functions f where f.role = v_role and f.fn = v_fn);
end $$;
