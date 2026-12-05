-- 0092 (owner, 2026-11-16): three things for the administration.
-- 1. A driver's journey on their own page: every step from opening the app to an accepted offer, done or missing, and
--    the first missing one, read from what the phone already sends, with the same rules as the stuck drivers page (0086).
-- 2. Renewing every expired subscription at once: a count first, then the extension, one audit row for all.
-- 3. An announcement to one driver, sent from their page: only that account receives it (audience 'driver').
-- Older phones are unaffected: announcements() keeps its answer's shape and adds only the driver's own announcements.

create or replace function public.admin_driver_journey(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_trial timestamptz; v_pro timestamptz; v_status text; v_plan text;
    v_hb text; v_hb_at timestamptz; v_cond text;
    v_checks jsonb; v_step text := 'ok'; k text;
begin
    perform public.require_admin();
    select d.trial_until, d.pro_until, d.status::text into v_trial, v_pro, v_status from public.drivers d where d.id = p_driver;
    if not found then return null; end if;
    v_plan := private.plan_state(v_trial, v_pro);
    select e.detail, e.received_at into v_hb, v_hb_at from public.offer_telemetry_events e
    where e.ingested_by = p_driver and e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%'
    order by e.received_at desc limit 1;
    select e.detail into v_cond from public.offer_telemetry_events e
    where e.ingested_by = p_driver and e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
    order by e.received_at desc limit 1;
    -- In the order a driver goes through them; the keys are the stuck drivers page's steps (StuckDrivers.STEPS).
    v_checks := jsonb_build_object(
        'no_report', v_hb is not null,
        'no_disclosure', coalesce(v_hb ~ '(^|,)dis=1', false),
        'a11y_off', coalesce(v_hb ~ '(^|,)a11y=1', false),
        'no_access', v_plan in ('subscribed', 'trial'),
        'no_conditions', v_cond is null or v_cond ~ '(^|,)(pr|tm|inc|exc|zi|ze|sd|pay)=[1-9]',
        'not_started', exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver and x.stage = 'HEARTBEAT'
                               and x.detail ~ '(^|,)act=1' and x.received_at > now() - interval '30 days'),
        'stopped', coalesce(v_hb ~ '(^|,)act=1', false),
        'no_offers', exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver and x.stage = 'OFFER_DETECTED'
                             and x.received_at > now() - interval '3 days'),
        'no_accept', exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver
                             and x.stage = 'CONFIRMATION_CONFIRMED' and x.received_at > now() - interval '3 days'));
    foreach k in array array['no_report', 'no_disclosure', 'a11y_off', 'no_access', 'no_conditions', 'not_started', 'stopped', 'no_offers', 'no_accept'] loop
        if not (v_checks ->> k)::boolean then v_step := k; exit; end if;
    end loop;
    return jsonb_build_object('step', v_step, 'checks', v_checks, 'last_seen', v_hb_at, 'plan', v_plan, 'status', v_status);
end $$;
revoke all on function public.admin_driver_journey(uuid) from public, anon;
grant execute on function public.admin_driver_journey(uuid) to authenticated;

-- Every expired subscription extended by p_days at once. Without p_apply it only counts, so the administrator sees how
-- many before saying yes. Active or pending accounts whose trial or subscription ended; never an administrator or a
-- blocked person. The extension is admin_grant_days' own (0084), and the drivers' push trigger (0026) tells each phone.
create or replace function public.admin_renew_expired(p_days integer, p_apply boolean default false) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_ids uuid[];
begin
    perform public.require_admin();
    if p_days is null or p_days not between 1 and 365 then return jsonb_build_object('ok', false, 'error', 'bad_days'); end if;
    select coalesce(array_agg(d.id), '{}') into v_ids from public.drivers d
    where d.status in ('active', 'pending')
      and private.plan_state(d.trial_until, d.pro_until) = 'expired'
      and not exists (select 1 from public.admins a where a.user_id = d.id)
      and not private.account_blocked(d.id);
    if not coalesce(p_apply, false) then
        return jsonb_build_object('ok', true, 'count', cardinality(v_ids), 'applied', false);
    end if;
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(days => p_days),
        status = case when status = 'pending' then 'active'::public.driver_status else status end
    where id = any(v_ids);
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'renew_expired', null, jsonb_build_object('days', p_days, 'count', cardinality(v_ids)));
    return jsonb_build_object('ok', true, 'count', cardinality(v_ids), 'applied', true);
end $$;
revoke all on function public.admin_renew_expired(integer, boolean) from public, anon;
grant execute on function public.admin_renew_expired(integer, boolean) to authenticated;

-- An announcement for one driver: audience 'driver' always names its driver, and no other audience does.
alter table public.announcements add column if not exists driver_id uuid references auth.users (id) on delete cascade;
alter table public.announcements drop constraint if exists announcements_audience_check;
alter table public.announcements add constraint announcements_audience_check
    check (audience in ('all', 'trial', 'subscribed', 'expired', 'none', 'driver') and ((audience = 'driver') = (driver_id is not null)));
create index if not exists announcements_driver on public.announcements (driver_id) where driver_id is not null;

create or replace function public.announcements() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_plan text;
begin
    if v_uid is null or private.account_blocked(v_uid) then return '[]'::jsonb; end if;
    select private.plan_state(d.trial_until, d.pro_until) into v_plan from public.drivers d where d.id = v_uid;
    return coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'title', a.title, 'body', a.body, 'icon', a.icon,
            'buttons', a.buttons, 'starts_at', a.starts_at) order by a.starts_at desc, a.id desc)
        from (select * from public.announcements a
              where a.active and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now())
                and (a.audience = 'all' or a.audience = coalesce(v_plan, 'none') or (a.audience = 'driver' and a.driver_id = v_uid))
              order by a.starts_at desc, a.id desc limit 5) a), '[]'::jsonb);
end $$;
revoke all on function public.announcements() from public, anon;
grant execute on function public.announcements() to authenticated;

create or replace function public.admin_announcements() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'title', a.title, 'body', a.body, 'icon', a.icon,
            'buttons', a.buttons, 'audience', a.audience, 'starts_at', a.starts_at, 'ends_at', a.ends_at,
            'live', a.active and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now()), 'active', a.active,
            'driver_id', a.driver_id, 'driver_name', (select d.full_name from public.drivers d where d.id = a.driver_id),
            'shown', (select count(*) from public.announcement_views v where v.announcement_id = a.id),
            'clicked', (select count(*) from public.announcement_views v where v.announcement_id = a.id and v.clicked_at is not null))
        order by a.created_at desc, a.id desc)
        from (select * from public.announcements order by created_at desc, id desc limit 50) a), '[]'::jsonb);
end $$;
revoke all on function public.admin_announcements() from public, anon;
grant execute on function public.admin_announcements() to authenticated;

-- Publishes an announcement for p_driver only, live now, until p_days days pass (null: until it is stopped).
create or replace function public.admin_announce_to_driver(p_driver uuid, p_title text, p_body text, p_icon text,
    p_days integer default 7) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_error text; v_id bigint;
begin
    perform public.require_admin();
    v_error := private.announcement_errors(p_title, p_body, p_icon, '[]'::jsonb, 'all');
    if v_error is not null then return jsonb_build_object('ok', false, 'error', v_error); end if;
    if p_days is not null and p_days not between 1 and 365 then return jsonb_build_object('ok', false, 'error', 'bad_days'); end if;
    if not exists (select 1 from public.drivers d where d.id = p_driver) then return jsonb_build_object('ok', false, 'error', 'no_driver'); end if;
    insert into public.announcements (title, body, icon, buttons, audience, driver_id, ends_at, created_by)
    values (btrim(p_title), coalesce(p_body, ''), p_icon, '[]'::jsonb, 'driver', p_driver,
            case when p_days is not null then now() + make_interval(days => p_days) end, auth.uid())
    returning id into v_id;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'announcement_driver', p_driver::text, jsonb_build_object('id', v_id, 'title', btrim(p_title), 'days', p_days));
    return jsonb_build_object('ok', true, 'id', v_id);
end $$;
revoke all on function public.admin_announce_to_driver(uuid, text, text, text, integer) from public, anon;
grant execute on function public.admin_announce_to_driver(uuid, text, text, text, integer) to authenticated;
