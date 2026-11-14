-- 0082: an extension by the administration activates an account that is still «pending» (the state every new sign-up
-- starts in). admin_grant_days (0002) only moved pro_until: a new driver who gets no trial (a used phone whose previous
-- owner took the trial, the case the handbook sends to «extend by days») was extended and stayed pending, so
-- license_status kept answering «pending», the app stayed on the subscription page and the engine never ran; the
-- administration has no control that turns pending into active (only banned → active). Every other paid path already
-- activates the account: redeem_code, admin_review_payment and the referral reward (0021). Days taken away change no
-- status, and a rejected or banned account stays what it is.

create or replace function public.admin_grant_days(p_driver uuid, p_days integer) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_days is null or p_days not between -3660 and 3660 or p_days = 0 then
        raise exception 'bad_days' using errcode = '22023';
    end if;
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now())) + make_interval(days => p_days),
        status = case when p_days > 0 and status = 'pending' then 'active'::public.driver_status else status end
    where id = p_driver;
    if not found then
        raise exception 'no_driver' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'grant_days', p_driver::text, jsonb_build_object('days', p_days));
end $$;
