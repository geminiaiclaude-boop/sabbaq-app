-- The administration panel inside the drivers' apps already published (before the administration app was split off,
-- owner 2026-11-23) is the one the owner works with today. 0137, 0138 and 0141 closed thirteen of the signatures it
-- calls for their new forms (a request id against a double send, a value the change expects, a reason): applied as
-- they are, its account actions, codes, notifications, announcements, zones and two cards would fail until the new
-- administration app is installed (owner 2026-11-27: «رحل كل الترحيلات اذا لاتوثر على النسخ المنشوره»).
--
-- Each old signature is open again to accounts exactly as it was: the closed ones kept their bodies (re-granted), and
-- the one 0137 dropped (admin_grant_days(uuid, integer)) calls its successor with no reason, as it took none. They are
-- still administrators' only (every body begins with require_admin or is_admin). The new administration app calls the
-- new forms; these go once it has replaced the published panel (a later migration, with the owner's word).
-- supabase/tests/published_panel_compat_test.sql calls every one as an administrator and refuses them to a driver.

grant execute on function public.admin_block_account(uuid, text) to authenticated;
grant execute on function public.admin_end_access(uuid, text) to authenticated;
grant execute on function public.admin_set_status(uuid, public.driver_status, text) to authenticated;
grant execute on function public.admin_generate_codes(integer, integer, text) to authenticated;
grant execute on function public.admin_notify_segment(text, text, text, text, text, timestamptz) to authenticated;
grant execute on function public.admin_send_notification(uuid, text, text, text, text, timestamptz) to authenticated;
grant execute on function public.admin_publish_announcement(text, text, text, jsonb, text, integer) to authenticated;
grant execute on function public.admin_publish_announcement(text, text, text, jsonb, text, integer, timestamptz) to authenticated;
grant execute on function public.admin_set_global_zones(text, boolean, jsonb) to authenticated;
grant execute on function public.admin_set_zone_limits(integer, numeric) to authenticated;
grant execute on function public.admin_onboarding_funnel(integer) to authenticated;
grant execute on function public.admin_stuck_drivers(integer) to authenticated;

-- Its successor's «p_reason default null» would make the published call (p_driver, p_days) match two functions
-- (PostgREST refuses such a call): the successor takes its reason explicitly, as its one caller passes it (0138).
drop function if exists public.admin_grant_days(uuid, integer, text);
create or replace function public.admin_grant_days(p_driver uuid, p_days integer, p_reason text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_reason text := nullif(left(btrim(coalesce(p_reason, '')), 200), '');
begin
    perform public.require_admin();
    if p_days is null or p_days not between -3660 and 3660 or p_days = 0 then
        raise exception 'bad_days' using errcode = '22023';
    end if;
    if abs(p_days) > 24 * 31 and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'limited_days' using errcode = '22023';
    end if;
    -- Days taken away end or shorten a subscription, which the payments role does not do (admin_end_access is not
    -- its); a full administrator's (audit 14 H-05).
    if p_days < 0 and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'full_admin_only' using errcode = '42501';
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
    values (auth.uid(), 'grant_days', p_driver::text, jsonb_build_object('days', p_days, 'reason', v_reason));
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
    values (p_driver,
            case when p_days > 0 then 'أُضيفت ' || p_days || ' يومًا إلى اشتراكك' else 'خُصمت ' || abs(p_days) || ' يومًا من اشتراكك' end,
            coalesce(v_reason || ' ', '') || case when p_days > 0 then p_days || ' days were added to your subscription.'
                                                   else abs(p_days) || ' days were taken from your subscription.' end,
            'account', 'open_account', auth.uid());
    -- More than 90 days at once is told to the full administrators (audit 17 §3.6): a mistake or a misuse is seen.
    if abs(p_days) > 90 then
        perform private.engine_policy_tell(format('منح كبير: %s يومًا', p_days),
            format('%s لحساب %s. السبب: %s', case when p_days > 0 then 'أُضيفت' else 'خُصمت' end,
                   coalesce((select full_name from public.drivers where id = p_driver), p_driver::text), coalesce(v_reason, '—')), 'warning');
    end if;
end $$;
revoke all on function public.admin_grant_days(uuid, integer, text) from public, anon, authenticated;

create or replace function public.admin_grant_days(p_driver uuid, p_days integer) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    -- The published panel's call: its successor checks the administrator, the days and the role, with no reason.
    perform public.admin_grant_days(p_driver, p_days, null::text);
end $$;
revoke all on function public.admin_grant_days(uuid, integer) from public, anon;
grant execute on function public.admin_grant_days(uuid, integer) to authenticated;
