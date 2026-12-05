-- 0123 (owner, 2026-11-22: «نفذ الثلاثة»): two of the three gaps of the administration panel.
--
-- 1. A notification or an announcement sent later, at a time the administrator chooses (up to 90 days ahead).
--    A scheduled notification is checked when it is scheduled by sending it inside a rolled-back block (the same
--    rules refuse it then as they would at its time), kept in private.scheduled_notifications, and sent by a job
--    every minute as the administrator who scheduled it: one who is no longer a full administrator by then sends
--    nothing (the row says why). An announcement already waits for its starts_at on the phones (0068); it is now
--    published with a later start.
-- 2. The audit log exported as a file, filtered like the log on screen, up to 20 000 rows, itself audited.
-- Nothing on the phones changes.

-- ---------------------------------------------------------------- scheduled notifications
create table if not exists private.scheduled_notifications (
    id          bigint generated always as identity primary key,
    target      text not null check (target in ('all', 'driver', 'segment')),
    driver_id   uuid references auth.users (id) on delete cascade,
    segment     text,
    title       text not null,
    body        text not null,
    kind        text not null default 'info',
    action      text,
    days        integer check (days is null or days between 1 and 365),
    send_at     timestamptz not null,
    created_by  uuid references auth.users (id) on delete set null,
    created_at  timestamptz not null default now(),
    status      text not null default 'pending' check (status in ('pending', 'sent', 'cancelled', 'failed')),
    result      jsonb,
    done_at     timestamptz,
    check ((target = 'driver') = (driver_id is not null) and (target = 'segment') = (segment is not null))
);
alter table private.scheduled_notifications enable row level security;
revoke all on private.scheduled_notifications from public, anon, authenticated;
create index if not exists scheduled_notifications_due on private.scheduled_notifications (send_at) where status = 'pending';

-- Sends one notification now through the senders the panel uses (0010, 0030); the caller is the administrator.
create or replace function private.notification_send_now(p_target text, p_driver uuid, p_segment text, p_title text, p_body text,
                                                         p_kind text, p_action text, p_days integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_expires timestamptz := case when p_days is null then null else now() + make_interval(days => p_days) end;
begin
    if p_target = 'segment' then
        return public.admin_notify_segment(p_segment, p_title, p_body, coalesce(p_kind, 'info'), p_action, v_expires);
    end if;
    return public.admin_send_notification(case when p_target = 'driver' then p_driver end, p_title, p_body, coalesce(p_kind, 'info'),
                                          p_action, v_expires);
end $$;
revoke all on function private.notification_send_now(text, uuid, text, text, text, text, text, integer) from public, anon, authenticated;

create or replace function public.admin_schedule_notification(p_target text, p_driver uuid, p_segment text, p_title text, p_body text,
                                                             p_kind text, p_action text, p_days integer, p_send_at timestamptz) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_check jsonb; v_error text; v_id bigint;
begin
    perform public.require_admin();
    if p_target is null or p_target not in ('all', 'driver', 'segment')
       or (p_target = 'driver') <> (p_driver is not null) or (p_target = 'segment') <> (p_segment is not null) then
        raise exception 'bad_target' using errcode = '22023';
    end if;
    if p_days is not null and p_days not between 1 and 365 then raise exception 'bad_days' using errcode = '22023'; end if;
    if p_send_at is null or p_send_at < now() + interval '1 minute' or p_send_at > now() + interval '90 days' then
        raise exception 'bad_send_at' using errcode = '22023';
    end if;
    -- The same rules as sending now: send inside a block that is rolled back, and keep only the answer.
    begin
        v_check := private.notification_send_now(p_target, p_driver, p_segment, p_title, p_body, p_kind, p_action, p_days);
        raise exception 'sabbaq_dry_run';
    exception when others then
        if sqlerrm <> 'sabbaq_dry_run' then v_error := sqlerrm; end if;
    end;
    -- The refusal the sender gave (unknown_driver, invalid_notification…), as it would give it at the time.
    if v_error is not null then raise exception using message = v_error, errcode = '22023'; end if;
    if p_target = 'segment' and not coalesce((v_check ->> 'ok')::boolean, false) then
        raise exception 'invalid_notification' using errcode = '22023';
    end if;
    insert into private.scheduled_notifications (target, driver_id, segment, title, body, kind, action, days, send_at, created_by)
    values (p_target, p_driver, p_segment, btrim(p_title), btrim(p_body), coalesce(p_kind, 'info'), p_action, p_days, p_send_at, auth.uid())
    returning id into v_id;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'notification_schedule', coalesce(p_driver::text, p_segment, 'all'),
            jsonb_build_object('id', v_id, 'send_at', p_send_at, 'title', btrim(p_title)));
    return jsonb_build_object('ok', true, 'id', v_id, 'send_at', p_send_at);
end $$;
revoke all on function public.admin_schedule_notification(text, uuid, text, text, text, text, text, integer, timestamptz) from public, anon;
grant execute on function public.admin_schedule_notification(text, uuid, text, text, text, text, text, integer, timestamptz) to authenticated;

create or replace function public.admin_scheduled_notifications() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', s.id, 'target', s.target, 'driver_id', s.driver_id,
            'driver_name', d.full_name, 'segment', s.segment, 'title', s.title, 'body', s.body, 'send_at', s.send_at,
            'status', s.status, 'error', s.result ->> 'error', 'done_at', s.done_at,
            'by', coalesce(nullif(btrim(a.full_name), ''), u.email)) order by s.status <> 'pending', s.send_at desc, s.id desc)
        from (select * from private.scheduled_notifications
              where status = 'pending' or done_at > now() - interval '30 days'
              order by status <> 'pending', send_at desc limit 100) s
        left join public.drivers d on d.id = s.driver_id
        left join public.drivers a on a.id = s.created_by
        left join auth.users u on u.id = s.created_by), '[]'::jsonb);
end $$;
revoke all on function public.admin_scheduled_notifications() from public, anon;
grant execute on function public.admin_scheduled_notifications() to authenticated;

create or replace function public.admin_cancel_scheduled_notification(p_id bigint) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    update private.scheduled_notifications set status = 'cancelled', done_at = now() where id = p_id and status = 'pending';
    if not found then raise exception 'not_found' using errcode = 'P0002'; end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'notification_schedule_cancel', p_id::text, null);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_cancel_scheduled_notification(bigint) from public, anon;
grant execute on function public.admin_cancel_scheduled_notification(bigint) to authenticated;

-- Every minute: what is due is sent as the administrator who scheduled it. A row is sent once (locked, then marked).
create or replace function private.send_scheduled_notifications() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_result jsonb; v_sent integer := 0;
begin
    for r in select * from private.scheduled_notifications where status = 'pending' and send_at <= now()
             order by send_at, id limit 20 for update skip locked loop
        begin
            if r.created_by is null then raise exception 'not_admin'; end if;
            perform set_config('request.jwt.claim.sub', r.created_by::text, true);
            v_result := private.notification_send_now(r.target, r.driver_id, r.segment, r.title, r.body, r.kind, r.action, r.days);
            update private.scheduled_notifications
            set status = case when r.target = 'segment' and not coalesce((v_result ->> 'ok')::boolean, false) then 'failed' else 'sent' end,
                result = v_result, done_at = now()
            where id = r.id;
            v_sent := v_sent + 1;
        exception when others then
            update private.scheduled_notifications set status = 'failed', result = jsonb_build_object('error', sqlerrm), done_at = now()
            where id = r.id;
        end;
    end loop;
    perform set_config('request.jwt.claim.sub', '', true);
    return v_sent;
end $$;
revoke all on function private.send_scheduled_notifications() from public, anon, authenticated;

do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'scheduled_notifications';
        perform cron.schedule('scheduled_notifications', '* * * * *', 'select private.send_scheduled_notifications()');
    end if;
end $$;

-- ---------------------------------------------------------------- scheduled announcements
-- 0068's publication with a later start; the end is counted from the start.
create or replace function public.admin_publish_announcement(p_title text, p_body text, p_icon text, p_buttons jsonb,
    p_audience text, p_days integer, p_starts_at timestamptz) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_result jsonb; v_id bigint;
begin
    perform public.require_admin();
    if p_starts_at is not null and (p_starts_at < now() + interval '1 minute' or p_starts_at > now() + interval '90 days') then
        return jsonb_build_object('ok', false, 'error', 'bad_send_at');
    end if;
    v_result := public.admin_publish_announcement(p_title, p_body, p_icon, p_buttons, p_audience, p_days);
    if p_starts_at is null or not coalesce((v_result ->> 'ok')::boolean, false) then return v_result; end if;
    v_id := (v_result ->> 'id')::bigint;
    update public.announcements
    set starts_at = p_starts_at, ends_at = case when p_days is null then null else p_starts_at + make_interval(days => p_days) end
    where id = v_id;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'announcement_schedule', v_id::text, jsonb_build_object('starts_at', p_starts_at));
    return v_result || jsonb_build_object('starts_at', p_starts_at);
end $$;
revoke all on function public.admin_publish_announcement(text, text, text, jsonb, text, integer, timestamptz) from public, anon;
grant execute on function public.admin_publish_announcement(text, text, text, jsonb, text, integer, timestamptz) to authenticated;

-- 0092's list, saying which announcement still waits for its start.
create or replace function public.admin_announcements() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'title', a.title, 'body', a.body, 'icon', a.icon,
            'buttons', a.buttons, 'audience', a.audience, 'starts_at', a.starts_at, 'ends_at', a.ends_at,
            'live', a.active and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now()), 'active', a.active,
            'scheduled', a.active and a.starts_at > now(),
            'driver_id', a.driver_id, 'driver_name', (select d.full_name from public.drivers d where d.id = a.driver_id),
            'shown', (select count(*) from public.announcement_views v where v.announcement_id = a.id),
            'clicked', (select count(*) from public.announcement_views v where v.announcement_id = a.id and v.clicked_at is not null))
        order by a.created_at desc, a.id desc)
        from (select * from public.announcements order by created_at desc, id desc limit 50) a), '[]'::jsonb);
end $$;
revoke all on function public.admin_announcements() from public, anon;
grant execute on function public.admin_announcements() to authenticated;

-- ---------------------------------------------------------------- audit log export
create or replace function public.admin_export_audit(p_days integer, p_action text default null, p_actor text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_actor uuid; v_rows jsonb;
begin
    perform public.require_admin();
    if p_days is null or p_days not between 1 and 365 then raise exception 'bad_days' using errcode = '22023'; end if;
    if p_action is not null and p_action !~ '^[a-z_]{1,48}$' then raise exception 'bad_action' using errcode = '22023'; end if;
    if p_actor is not null and p_actor <> 'server' then
        begin v_actor := p_actor::uuid; exception when others then raise exception 'bad_actor' using errcode = '22023'; end;
    end if;
    select coalesce(jsonb_agg(jsonb_build_object('at', a.at, 'action', a.action, 'actor', coalesce(u.email, u.phone, d.full_name),
                'target', a.target, 'target_name', td.full_name, 'detail', a.detail) order by a.id desc), '[]'::jsonb)
    into v_rows
    from (select * from public.audit_log
          where at > now() - make_interval(days => p_days) and (p_action is null or action = p_action)
            and (p_actor is null or (p_actor = 'server' and actor is null) or actor = v_actor)
          order by id desc limit 20000) a
    left join auth.users u on u.id = a.actor
    left join public.drivers d on d.id = a.actor
    left join public.drivers td on td.id::text = a.target;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'export_audit', null, jsonb_build_object('days', p_days, 'count', jsonb_array_length(v_rows)));
    return v_rows;
end $$;
revoke all on function public.admin_export_audit(integer, text, text) from public, anon;
grant execute on function public.admin_export_audit(integer, text, text) to authenticated;
