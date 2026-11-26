-- Audit reports 00–11 closed (2026-11-26): the parts first set aside, built.

-- 06 H-07: a limited administrator granted up to ten years in one press (3,660 days), past anything a driver can buy.
-- Their bound is the longest plan the server sells (payment_settings' months, 1–24, migration 0029): 24 × 31 days.
-- A full administrator keeps the wider bound for corrections.
create or replace function public.admin_grant_days(p_driver uuid, p_days integer) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_days is null or p_days not between -3660 and 3660 or p_days = 0 then
        raise exception 'bad_days' using errcode = '22023';
    end if;
    if abs(p_days) > 24 * 31 and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'limited_days' using errcode = '22023';
    end if;
    if p_days > 0 and p_driver = auth.uid() and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'self_grant' using errcode = '22023';
    end if;
    if p_days > 0 and (private.account_blocked(p_driver)
                       or exists (select 1 from public.drivers where id = p_driver and status in ('banned', 'rejected'))) then
        raise exception 'driver_blocked' using errcode = '22023';
    end if;
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), case when p_days > 0 then coalesce(trial_until, now()) else now() end) + make_interval(days => p_days),
        status = case when p_days > 0 and status = 'pending' then 'active'::public.driver_status else status end
    where id = p_driver;
    if not found then
        raise exception 'no_driver' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'grant_days', p_driver::text, jsonb_build_object('days', p_days));
end $$;
revoke all on function public.admin_grant_days(uuid, integer) from public, anon;
grant execute on function public.admin_grant_days(uuid, integer) to authenticated;
