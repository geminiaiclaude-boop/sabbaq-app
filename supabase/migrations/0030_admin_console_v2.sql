-- 0030: the administration's full control (owner, 2026-11-03).
--
-- The home page's numbers and its «waiting for you» list, the revenue report, the audit log the
-- administration's changes already write, the administrators themselves, a notification to one
-- group of drivers, the drivers list as a file, and two new list filters: ending within three
-- days, and waiting for a transfer review. Every function checks require_admin() and every
-- change is audited.

-- The drivers list: «ending within three days» and «transfer waiting for review» join the filters.
create or replace function public.admin_driver_list(
    p_search text default null, p_filter text default 'all', p_offset integer default 0, p_limit integer default 50)
returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_search text := nullif(btrim(coalesce(p_search, '')), '');
    v_filter text := coalesce(p_filter, 'all');
    v_items jsonb;
    v_total integer;
    v_counts jsonb;
begin
    perform public.require_admin();
    if v_filter not in ('all', 'subscribed', 'trial', 'expired', 'none', 'monitoring', 'online', 'offline', 'pending', 'banned',
                        'expiring', 'awaiting_payment') then
        raise exception 'bad_filter' using errcode = '22023';
    end if;
    if p_offset is null or p_offset < 0 or p_limit is null or p_limit not between 1 and 100 then
        raise exception 'bad_page' using errcode = '22023';
    end if;
    if v_search is not null and char_length(v_search) > 40 then raise exception 'bad_search' using errcode = '22023'; end if;

    with rows as materialized (
        select r.*,
               (r.plan in ('subscribed', 'trial') and greatest(coalesce(r.pro_until, '-infinity'), coalesce(r.trial_until, '-infinity'))
                    <= now() + interval '3 days') as ending,
               exists (select 1 from public.payment_requests q where q.driver_id = r.id and q.status = 'pending') as awaiting
        from private.admin_driver_rows() r),
    picked as (
        select * from rows r
        where (v_search is null
               or r.full_name ilike '%' || replace(replace(v_search, '%', ''), '_', '') || '%'
               or (regexp_replace(v_search, '[^0-9]', '', 'g') <> ''
                   and r.phone like '%' || regexp_replace(v_search, '[^0-9]', '', 'g') || '%'))
          and case v_filter
                when 'all' then true
                when 'subscribed' then r.plan = 'subscribed'
                when 'trial' then r.plan = 'trial'
                when 'expired' then r.plan = 'expired'
                when 'none' then r.plan = 'none'
                when 'monitoring' then r.live = 'monitoring'
                when 'online' then r.live in ('monitoring', 'online')
                when 'offline' then r.live in ('offline', 'never')
                when 'pending' then r.status = 'pending'
                when 'banned' then r.status = 'banned'
                when 'expiring' then r.ending
                when 'awaiting_payment' then r.awaiting
              end
    )
    select
        (select jsonb_build_object(
            'all', count(*),
            'subscribed', count(*) filter (where plan = 'subscribed'),
            'trial', count(*) filter (where plan = 'trial'),
            'expired', count(*) filter (where plan = 'expired'),
            'none', count(*) filter (where plan = 'none'),
            'monitoring', count(*) filter (where live = 'monitoring'),
            'online', count(*) filter (where live in ('monitoring', 'online')),
            'offline', count(*) filter (where live in ('offline', 'never')),
            'pending', count(*) filter (where status = 'pending'),
            'banned', count(*) filter (where status = 'banned'),
            'expiring', count(*) filter (where ending),
            'awaiting_payment', count(*) filter (where awaiting)) from rows),
        (select count(*) from picked),
        coalesce((select jsonb_agg(to_jsonb(p) - 'ending' - 'awaiting' order by p.last_seen desc nulls last, p.created_at desc, p.id)
                  from (select * from picked order by last_seen desc nulls last, created_at desc, id
                        offset p_offset limit p_limit) p), '[]'::jsonb)
    into v_counts, v_total, v_items;

    return jsonb_build_object('items', v_items, 'total', v_total, 'counts', v_counts,
                              'has_more', p_offset + p_limit < v_total);
end $$;

-- The home page: the fleet at a glance and what waits for the administration.
create or replace function public.admin_home() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_month timestamptz := date_trunc('month', now() at time zone 'Asia/Riyadh') at time zone 'Asia/Riyadh';
begin
    perform public.require_admin();
    return (
        with rows as materialized (select * from private.admin_driver_rows())
        select jsonb_build_object(
            'drivers', (select count(*) from rows),
            'new_7d', (select count(*) from rows where created_at > now() - interval '7 days'),
            'monitoring', (select count(*) from rows where live = 'monitoring'),
            'online', (select count(*) from rows where live in ('monitoring', 'online')),
            'trial', (select count(*) from rows where plan = 'trial'),
            'subscribed', (select count(*) from rows where plan = 'subscribed'),
            'expired', (select count(*) from rows where plan = 'expired'),
            'banned', (select count(*) from rows where status = 'banned'),
            'expiring_3d', (select count(*) from rows where plan in ('subscribed', 'trial')
                and greatest(coalesce(pro_until, '-infinity'), coalesce(trial_until, '-infinity')) <= now() + interval '3 days'),
            'pending_payments', (select count(*) from public.payment_requests where status = 'pending'),
            'support_unread', (select coalesce(sum(admin_unread), 0) from public.support_threads),
            'support_open', (select count(*) from public.support_threads where admin_unread > 0),
            'learning_waiting', (select count(*) from public.lexicon_proposals where status = 'awaiting_approval'),
            'month_approved', (select count(*) from public.payment_requests where status = 'approved' and reviewed_at >= v_month),
            'month_revenue', coalesce((select jsonb_object_agg(currency, total) from (
                select currency, sum(amount_minor) as total from public.payment_requests
                where status = 'approved' and reviewed_at >= v_month group by currency) s), '{}'::jsonb),
            'month_codes', (select count(*) from public.activation_codes where redeemed_at >= v_month))
    );
end $$;
revoke all on function public.admin_home() from public, anon;
grant execute on function public.admin_home() to authenticated;

-- Revenue by month: approved transfers (count and amount per currency, by plan length) and
-- activation codes redeemed, for the last [p_months] months.
create or replace function public.admin_revenue_report(p_months integer default 6) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_from timestamptz;
begin
    perform public.require_admin();
    if p_months is null or p_months not between 1 and 24 then raise exception 'bad_months' using errcode = '22023'; end if;
    v_from := (date_trunc('month', now() at time zone 'Asia/Riyadh') - make_interval(months => p_months - 1)) at time zone 'Asia/Riyadh';
    return coalesce((
        select jsonb_agg(jsonb_build_object('month', m.month, 'transfers', coalesce(t.rows, '[]'::jsonb), 'codes', coalesce(c.n, 0))
                         order by m.month desc)
        from (select to_char(g, 'YYYY-MM') as month
              from generate_series(date_trunc('month', v_from at time zone 'Asia/Riyadh'),
                                   date_trunc('month', now() at time zone 'Asia/Riyadh'), interval '1 month') g) m
        left join (
            select month, jsonb_agg(jsonb_build_object('currency', currency, 'count', n, 'amount_minor', total,
                       'month_1', p1, 'month_3', p3, 'month_12', p12, 'other', other)) as rows
            from (
                select to_char(reviewed_at at time zone 'Asia/Riyadh', 'YYYY-MM') as month, currency,
                       count(*) as n, sum(amount_minor) as total,
                       count(*) filter (where months = 1) as p1, count(*) filter (where months = 3) as p3,
                       count(*) filter (where months = 12) as p12, count(*) filter (where months not in (1, 3, 12)) as other
                from public.payment_requests
                where status = 'approved' and reviewed_at >= v_from
                group by 1, 2) s
            group by month) t on t.month = m.month
        left join (
            select to_char(redeemed_at at time zone 'Asia/Riyadh', 'YYYY-MM') as month, count(*) as n
            from public.activation_codes where redeemed_at >= v_from group by 1) c on c.month = m.month), '[]'::jsonb);
end $$;
revoke all on function public.admin_revenue_report(integer) from public, anon;
grant execute on function public.admin_revenue_report(integer) to authenticated;

-- The audit log the administration's actions write, newest first, with who did it; [p_action]
-- narrows to one action, [p_before] pages back. The list of actions feeds the filter.
create or replace function public.admin_audit_log(p_before bigint default null, p_limit integer default 50, p_action text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_limit is null or p_limit not between 1 and 100 then raise exception 'bad_page' using errcode = '22023'; end if;
    if p_action is not null and p_action !~ '^[a-z_]{1,48}$' then raise exception 'bad_action' using errcode = '22023'; end if;
    return jsonb_build_object(
        'items', coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'at', a.at, 'action', a.action, 'target', a.target,
                    'detail', a.detail, 'actor', coalesce(u.email, u.phone, d.full_name), 'target_name', td.full_name) order by a.id desc)
                from (select * from public.audit_log
                      where (p_before is null or id < p_before) and (p_action is null or action = p_action)
                      order by id desc limit p_limit) a
                left join auth.users u on u.id = a.actor
                left join public.drivers d on d.id = a.actor
                left join public.drivers td on td.id::text = a.target), '[]'::jsonb),
        'actions', coalesce((select jsonb_agg(action order by action)
                from (select distinct action from public.audit_log where at > now() - interval '90 days') x), '[]'::jsonb));
end $$;
revoke all on function public.admin_audit_log(bigint, integer, text) from public, anon;
grant execute on function public.admin_audit_log(bigint, integer, text) to authenticated;

-- The administrators.
create or replace function public.admin_list_admins() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('user_id', a.user_id, 'email', u.email, 'phone', u.phone,
                'last_sign_in', u.last_sign_in_at, 'me', a.user_id = auth.uid()) order by u.email nulls last)
            from public.admins a left join auth.users u on u.id = a.user_id), '[]'::jsonb);
end $$;
revoke all on function public.admin_list_admins() from public, anon;
grant execute on function public.admin_list_admins() to authenticated;

-- A new administrator by the e-mail or phone of an account that has signed in at least once.
create or replace function public.admin_add_admin(p_identity text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_id text := btrim(coalesce(p_identity, '')); v_phone text; v_ids uuid[]; v_user uuid; v_email text; v_found_phone text;
begin
    perform public.require_admin();
    if char_length(v_id) not between 5 and 120 then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    -- Exactly one account, matched exactly: the e-mail in any case, or the phone in full
    -- international form (a Saudi 05XXXXXXXX is the only local form taken). The account must
    -- have signed in, so the address or number is one its owner proved.
    if position('@' in v_id) = 0 then
        v_phone := regexp_replace(v_id, '[^0-9]', '', 'g');
        if v_phone like '00%' then v_phone := substr(v_phone, 3); end if;
        if v_phone ~ '^05[0-9]{8}$' then v_phone := '966' || substr(v_phone, 2); end if;
        if v_phone !~ '^(966|962)[0-9]{8,9}$' then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    end if;
    select array_agg(id) into v_ids from auth.users
    where last_sign_in_at is not null
      and case when v_phone is null then lower(email) = lower(v_id)
               else regexp_replace(coalesce(phone, ''), '[^0-9]', '', 'g') = v_phone end;
    if v_ids is null then return jsonb_build_object('ok', false, 'error', 'no_account'); end if;
    if cardinality(v_ids) > 1 then return jsonb_build_object('ok', false, 'error', 'ambiguous'); end if;
    v_user := v_ids[1];
    if exists (select 1 from public.admins where user_id = v_user) then return jsonb_build_object('ok', false, 'error', 'already_admin'); end if;
    select email, phone into v_email, v_found_phone from auth.users where id = v_user;
    insert into public.admins (user_id) values (v_user);
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'add_admin', v_user::text, jsonb_build_object('identity', coalesce(v_email, v_found_phone)));
    return jsonb_build_object('ok', true, 'user_id', v_user, 'email', v_email, 'phone', v_found_phone);
end $$;
revoke all on function public.admin_add_admin(text) from public, anon;
grant execute on function public.admin_add_admin(text) to authenticated;

-- Removing an administrator: never oneself, never the last one.
create or replace function public.admin_remove_admin(p_user uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_user is null then return jsonb_build_object('ok', false, 'error', 'bad_user'); end if;
    if p_user = auth.uid() then return jsonb_build_object('ok', false, 'error', 'self'); end if;
    -- Two administrators removing each other at once must not leave none.
    lock table public.admins in share row exclusive mode;
    if (select count(*) from public.admins) <= 1 then return jsonb_build_object('ok', false, 'error', 'last_admin'); end if;
    delete from public.admins where user_id = p_user;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_admin'); end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'remove_admin', p_user::text, '{}'::jsonb);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_remove_admin(uuid) from public, anon;
grant execute on function public.admin_remove_admin(uuid) to authenticated;

-- A message to one group of drivers. One push wake-up for the whole group, not one per driver.
create or replace function private.queue_push_for_notification() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    insert into public.push_queue (driver_id, reason) values (new.driver_id, 'admin_message');
    -- A group message inserts many rows; it wakes push-send once when it is done.
    if coalesce(current_setting('sabbaq.bulk_notify', true), '') <> 'on' then perform private.push_kick(); end if;
    return new;
end $$;

-- push-send takes 50 wake-ups per batch inside a time budget; whatever a large group leaves, or a
-- wake-up that never reached it, goes out on the next minute.
create or replace function private.push_retry() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if exists (select 1 from public.push_queue where sent_at is null and created_at > now() - interval '1 hour'
               and created_at < now() - interval '30 seconds') then
        perform private.push_kick();
    end if;
end $$;
revoke all on function private.push_retry() from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'push_retry';
        perform cron.schedule('push_retry', '* * * * *', 'select private.push_retry()');
    end if;
end $$;

create or replace function private.segment_drivers(p_segment text) returns setof uuid
language sql stable security definer set search_path = pg_catalog, public as $$
    select r.id from private.admin_driver_rows() r
    where case p_segment
        when 'trial' then r.plan = 'trial'
        when 'subscribed' then r.plan = 'subscribed'
        when 'expired' then r.plan = 'expired'
        when 'none' then r.plan = 'none'
        when 'expiring' then r.plan in ('subscribed', 'trial')
            and greatest(coalesce(r.pro_until, '-infinity'), coalesce(r.trial_until, '-infinity')) <= now() + interval '3 days'
        when 'monitoring' then r.live = 'monitoring'
        when 'offline' then r.live in ('offline', 'never')
        else false end
      and r.status <> 'banned'
$$;
revoke all on function private.segment_drivers(text) from public, anon, authenticated;

create or replace function public.admin_segment_count(p_segment text) returns integer
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_segment not in ('trial', 'subscribed', 'expired', 'none', 'expiring', 'monitoring', 'offline') then
        raise exception 'bad_segment' using errcode = '22023';
    end if;
    return (select count(*) from private.segment_drivers(p_segment));
end $$;
revoke all on function public.admin_segment_count(text) from public, anon;
grant execute on function public.admin_segment_count(text) to authenticated;

create or replace function public.admin_notify_segment(
    p_segment text, p_title text, p_body text, p_kind text default 'info', p_action text default null, p_expires_at timestamptz default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_count integer;
begin
    perform public.require_admin();
    if p_segment not in ('trial', 'subscribed', 'expired', 'none', 'expiring', 'monitoring', 'offline') then
        raise exception 'bad_segment' using errcode = '22023';
    end if;
    if char_length(btrim(coalesce(p_title, ''))) not between 2 and 80 or char_length(btrim(coalesce(p_body, ''))) not between 2 and 500 then
        return jsonb_build_object('ok', false, 'error', 'bad_text');
    end if;
    if coalesce(p_kind, 'info') not in ('info', 'warning', 'success', 'account', 'update')
       or (p_action is not null and p_action not in ('open_account', 'open_setup', 'open_filters', 'update_app', 'open_support'))
       or (p_expires_at is not null and p_expires_at <= now()) then
        raise exception 'bad_kind' using errcode = '22023';
    end if;
    if (select count(*) from private.segment_drivers(p_segment)) > 10000 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    perform set_config('sabbaq.bulk_notify', 'on', true);
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by, expires_at)
    select s.driver, btrim(p_title), btrim(p_body), coalesce(p_kind, 'info'), nullif(p_action, ''), auth.uid(), p_expires_at
    from private.segment_drivers(p_segment) as s(driver);
    get diagnostics v_count = row_count;
    perform set_config('sabbaq.bulk_notify', 'off', true);
    perform private.push_kick();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'notify_segment', p_segment, jsonb_build_object('count', v_count, 'title', btrim(p_title)));
    return jsonb_build_object('ok', true, 'count', v_count);
end $$;
revoke all on function public.admin_notify_segment(text, text, text, text, text, timestamptz) from public, anon;
grant execute on function public.admin_notify_segment(text, text, text, text, text, timestamptz) to authenticated;

-- The drivers list as rows for a file (at most 20 000), audited.
create or replace function public.admin_export_drivers() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_rows jsonb;
begin
    perform public.require_admin();
    select coalesce(jsonb_agg(jsonb_build_object('name', r.full_name, 'phone', r.phone, 'status', r.status, 'plan', r.plan,
            'trial_until', r.trial_until, 'pro_until', r.pro_until, 'created_at', r.created_at, 'last_seen', r.last_seen,
            'live', r.live, 'version', r.version_name) order by r.created_at), '[]'::jsonb)
    into v_rows from (select * from private.admin_driver_rows() order by created_at limit 20000) r;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'export_drivers', 'drivers', jsonb_build_object('rows', jsonb_array_length(v_rows)));
    return v_rows;
end $$;
revoke all on function public.admin_export_drivers() from public, anon;
grant execute on function public.admin_export_drivers() to authenticated;
