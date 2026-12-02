-- Gemini 279 #89 (audit 06 M-06): a view or a tap is recorded for an announcement that is live, or that stopped or ended
-- within the last day (a phone that showed it just before the stop sends its view a moment later), not for one stopped
-- or ended months ago. 0129's checks stay: the account is not blocked, the announcement has started, and it is for
-- everyone, the account's plan or this driver. A stop writes updated_at (0068's admin_stop_announcement).

create or replace function public.announcement_seen(p_id bigint, p_clicked boolean default false) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_plan text;
begin
    if v_uid is null or private.account_blocked(v_uid) then return; end if;
    select private.plan_state(d.trial_until, d.pro_until) into v_plan from public.drivers d where d.id = v_uid;
    -- An account with no driver row (an administrator) records no view (Gemini 279 #158).
    if not found then return; end if;
    if not exists (select 1 from public.announcements a where a.id = p_id and a.starts_at <= now()
                   and (a.active or a.updated_at > now() - interval '1 day')
                   and (a.ends_at is null or a.ends_at > now() - interval '1 day')
                   and (a.audience = 'all' or a.audience = coalesce(v_plan, 'none') or (a.audience = 'driver' and a.driver_id = v_uid))) then
        return;
    end if;
    insert into public.announcement_views (announcement_id, user_id, clicked_at)
    values (p_id, v_uid, case when coalesce(p_clicked, false) then now() end)
    on conflict (announcement_id, user_id) do update
        set clicked_at = coalesce(public.announcement_views.clicked_at, excluded.clicked_at);
end $$;
