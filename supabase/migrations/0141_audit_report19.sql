-- Audit 19 (the administration: drivers, support and communications).
-- H-02: the journeys page showed the newest 1000 drivers of a scope without saying so, and its percentages read as the
-- whole scope's; the answer now carries the scope's own size and the cap (the page says when the list is the newest 1000).

create or replace function public.admin_driver_journeys(p_scope text default 'new', p_days int default 30) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_scope text := coalesce(p_scope, 'new');
    v_days int := least(greatest(coalesce(p_days, 30), 1), 60);
    v_since timestamptz := now() - make_interval(days => v_days);
begin
    perform public.require_admin();
    if v_scope not in ('new', 'active') then return jsonb_build_object('ok', false, 'error', 'bad_scope'); end if;
    return (
        with cohort as materialized (
            select d.id, d.full_name, d.phone, d.created_at, d.status::text status,
                   private.plan_state(d.trial_until, d.pro_until) plan,
                   (d.trial_until is not null or d.pro_until is not null) as access,
                   case when v_scope = 'new' then v_since else d.created_at end since
            from public.drivers d
            where not exists (select 1 from public.admins a where a.user_id = d.id)
              and case when v_scope = 'new' then d.created_at >= v_since
                       else d.status = 'active' and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial') end
            order by d.created_at desc
            limit 1000),
        ev as materialized (
            select e.ingested_by,
                   bool_or(e.stage = 'HEARTBEAT') as app_on,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)dis=1') as disclosure,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)a11y=1') as a11y,
                   bool_or(e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
                           and e.detail ~ '(^|,)(pr|tm|inc|exc|zi|ze|sd|pay)=[1-9]') as conditions,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=1(,|$)') as monitoring,
                   bool_or(e.stage = 'OFFER_DETECTED' and e.reason_code = 'new_offer') as saw_offer,
                   min(e.received_at) filter (where e.stage = 'CONFIRMATION_CONFIRMED') as first_accept,
                   bool_or(e.stage = 'CONFIRMATION_CONFIRMED' and e.received_at > now() - interval '3 days') as continuing,
                   max(e.received_at) filter (where e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%') as last_seen
            from public.offer_telemetry_events e
            join cohort c on c.id = e.ingested_by and e.received_at >= c.since
            group by e.ingested_by),
        last_hb as materialized (
            select distinct on (e.ingested_by) e.ingested_by, e.detail
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%'
            order by e.ingested_by, e.received_at desc),
        last_cond as materialized (
            select distinct on (e.ingested_by) e.ingested_by, e.detail
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
            order by e.ingested_by, e.received_at desc),
        recent as materialized (
            select e.ingested_by,
                   bool_or(e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=1') act30,
                   bool_or(e.stage = 'OFFER_DETECTED' and e.received_at > now() - interval '3 days') offers3,
                   bool_or(e.stage = 'CONFIRMATION_CONFIRMED' and e.received_at > now() - interval '3 days') confirmed3
            from public.offer_telemetry_events e join cohort c on c.id = e.ingested_by
            where e.received_at > now() - interval '30 days' and e.stage in ('HEARTBEAT', 'OFFER_DETECTED', 'CONFIRMATION_CONFIRMED')
            group by e.ingested_by),
        ct as (
            select distinct on (k.driver_id) k.driver_id, k.created_at, k.channel, k.step,
                   count(*) over (partition by k.driver_id) cnt
            from public.driver_journey_contacts k
            where k.driver_id in (select id from cohort)
            order by k.driver_id, k.created_at desc)
        select jsonb_build_object(
            'ok', true, 'scope', v_scope, 'days', v_days,
            'cohort_total', (select count(*) from public.drivers d
            where not exists (select 1 from public.admins a where a.user_id = d.id)
              and case when v_scope = 'new' then d.created_at >= v_since
                       else d.status = 'active' and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial') end),
            'cohort_cap', 1000,
            'median_hours_to_accept', round((percentile_cont(0.5) within group (
                order by extract(epoch from ev.first_accept - c.created_at) / 3600.0)
                filter (where ev.first_accept >= c.created_at))::numeric, 1),
            'drivers', coalesce(jsonb_agg(jsonb_build_object(
                    'id', c.id, 'full_name', c.full_name, 'phone', c.phone, 'created_at', c.created_at,
                    'status', c.status, 'plan', c.plan,
                    'access', c.access,
                    'app_on', coalesce(ev.app_on, false),
                    -- «Start» needs the explanation, a condition and accessibility; reading an offer needs accessibility.
                    'disclosure', coalesce(ev.disclosure or ev.monitoring, false),
                    'a11y', coalesce(ev.a11y or ev.monitoring or ev.saw_offer, false),
                    'conditions', coalesce(ev.conditions or ev.monitoring, false),
                    'monitoring', coalesce(ev.monitoring, false),
                    'saw_offer', coalesce(ev.saw_offer, false),
                    'first_accept', ev.first_accept,
                    'continuing', coalesce(ev.continuing, false),
                    'last_seen', ev.last_seen,
                    'step', private.journey_step_of(c.plan, lh.detail, lc.detail, rc.act30, rc.offers3, rc.confirmed3),
                    'contact_at', ct.created_at, 'contact_channel', ct.channel, 'contact_step', ct.step,
                    'contacts', coalesce(ct.cnt, 0))
                order by c.created_at desc), '[]'::jsonb))
        from cohort c left join ev on ev.ingested_by = c.id left join ct on ct.driver_id = c.id
             left join last_hb lh on lh.ingested_by = c.id left join last_cond lc on lc.ingested_by = c.id
             left join recent rc on rc.ingested_by = c.id);
end $$;
revoke all on function public.admin_driver_journeys(text, int) from public, anon;
grant execute on function public.admin_driver_journeys(text, int) to authenticated;

-- H-04: a tap sent again after a lost answer announced to a driver twice or wrote a note twice, and an account could be
-- ended, suspended or blocked with no reason on record. Each now has a signature with a request id (0138's
-- admin_requests: the second send answers the first's result) and, for the three that take access away, a reason of
-- 3 to 200 characters the audit keeps; the signatures without the id are closed to accounts.
create or replace function private.admin_reason_ok(p_reason text) returns text
language sql immutable set search_path = pg_catalog as $$
    select case when length(btrim(coalesce(p_reason, ''))) between 3 and 200 then btrim(p_reason) end
$$;
revoke all on function private.admin_reason_ok(text) from public, anon, authenticated;

create or replace function public.admin_announce_to_driver(p_driver uuid, p_title text, p_body text, p_icon text,
                                                           p_days integer, p_client_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_seen jsonb; v_result jsonb;
begin
    perform public.require_admin();
    v_seen := private.admin_request_seen(p_client_id, 'admin_announce_to_driver');
    if v_seen is not null then return v_seen || jsonb_build_object('duplicate', true); end if;
    v_result := public.admin_announce_to_driver(p_driver, p_title, p_body, p_icon, p_days);
    -- A refusal is not kept: the corrected one is sent with the same id.
    if coalesce((v_result ->> 'ok')::boolean, false) then perform private.admin_request_done(p_client_id, v_result);
    else delete from private.admin_requests where client_id = p_client_id; end if;
    return v_result;
end $$;
revoke all on function public.admin_announce_to_driver(uuid, text, text, text, integer, uuid) from public, anon;
grant execute on function public.admin_announce_to_driver(uuid, text, text, text, integer, uuid) to authenticated;

create or replace function public.admin_add_driver_note(p_driver uuid, p_body text, p_client_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_seen jsonb; v_result jsonb;
begin
    perform public.require_admin();
    v_seen := private.admin_request_seen(p_client_id, 'admin_add_driver_note');
    -- A note sent again answers the notes as they are now, without writing it a second time.
    if v_seen is not null then return public.admin_driver_notes(p_driver); end if;
    -- A refused note raises, and the raise takes the request row with it.
    v_result := public.admin_add_driver_note(p_driver, p_body);
    perform private.admin_request_done(p_client_id, jsonb_build_object('ok', true));
    return v_result;
end $$;
revoke all on function public.admin_add_driver_note(uuid, text, uuid) from public, anon;
grant execute on function public.admin_add_driver_note(uuid, text, uuid) to authenticated;

create or replace function public.admin_end_access(p_driver uuid, p_note text, p_client_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_seen jsonb; v_reason text := private.admin_reason_ok(p_note);
begin
    perform public.require_admin();
    if v_reason is null then return jsonb_build_object('ok', false, 'error', 'reason_required'); end if;
    v_seen := private.admin_request_seen(p_client_id, 'admin_end_access');
    if v_seen is not null then return v_seen || jsonb_build_object('duplicate', true); end if;
    perform public.admin_end_access(p_driver, v_reason);
    perform private.admin_request_done(p_client_id, jsonb_build_object('ok', true));
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_end_access(uuid, text, uuid) from public, anon;
grant execute on function public.admin_end_access(uuid, text, uuid) to authenticated;

create or replace function public.admin_block_account(p_driver uuid, p_reason text, p_client_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_seen jsonb; v_result jsonb; v_reason text := private.admin_reason_ok(p_reason);
begin
    perform public.require_admin();
    if v_reason is null then return jsonb_build_object('ok', false, 'error', 'reason_required'); end if;
    v_seen := private.admin_request_seen(p_client_id, 'admin_block_account');
    if v_seen is not null then return v_seen || jsonb_build_object('duplicate', true); end if;
    v_result := public.admin_block_account(p_driver, v_reason);
    if coalesce((v_result ->> 'ok')::boolean, false) then perform private.admin_request_done(p_client_id, v_result);
    else delete from private.admin_requests where client_id = p_client_id; end if;
    return v_result;
end $$;
revoke all on function public.admin_block_account(uuid, text, uuid) from public, anon;
grant execute on function public.admin_block_account(uuid, text, uuid) to authenticated;

-- Suspending needs a reason; reactivating keeps its note optional (nothing is taken away).
create or replace function public.admin_set_status(p_driver uuid, p_status public.driver_status, p_note text, p_client_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_seen jsonb; v_note text := nullif(btrim(coalesce(p_note, '')), '');
begin
    perform public.require_admin();
    if p_status = 'banned' then
        v_note := private.admin_reason_ok(p_note);
        if v_note is null then return jsonb_build_object('ok', false, 'error', 'reason_required'); end if;
    end if;
    v_seen := private.admin_request_seen(p_client_id, 'admin_set_status');
    if v_seen is not null then return v_seen || jsonb_build_object('duplicate', true); end if;
    perform public.admin_set_status(p_driver, p_status, v_note);
    perform private.admin_request_done(p_client_id, jsonb_build_object('ok', true));
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_set_status(uuid, public.driver_status, text, uuid) from public, anon;
grant execute on function public.admin_set_status(uuid, public.driver_status, text, uuid) to authenticated;

-- The signatures without an id run inside the ones with it; an account calls the ones with the id.
revoke all on function public.admin_announce_to_driver(uuid, text, text, text, integer) from public, anon, authenticated;
revoke all on function public.admin_add_driver_note(uuid, text) from public, anon, authenticated;
revoke all on function public.admin_end_access(uuid, text) from public, anon, authenticated;
revoke all on function public.admin_block_account(uuid, text) from public, anon, authenticated;
revoke all on function public.admin_set_status(uuid, public.driver_status, text) from public, anon, authenticated;

-- M-08: how many accounts an announcement's audience reaches now, by the rule announcements() itself applies (plan state,
-- no blocked account, no administrator), before it is broadcast.
create or replace function public.admin_announcement_audience_count(p_audience text) returns integer
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_audience not in ('all', 'trial', 'subscribed', 'expired', 'none') then raise exception 'bad_audience' using errcode = '22023'; end if;
    return (select count(*) from public.drivers d
            where not exists (select 1 from public.admins a where a.user_id = d.id)
              and not private.account_blocked(d.id)
              and (p_audience = 'all' or private.plan_state(d.trial_until, d.pro_until) = p_audience));
end $$;
revoke all on function public.admin_announcement_audience_count(text) from public, anon;
grant execute on function public.admin_announcement_audience_count(text) to authenticated;
-- The roles that publish announcements (the full role only; 0124 gives the support role one driver's announcement).

-- §7.3: «waiting for our reply»: the open conversations whose last message (not an automatic one) is the driver's,
-- the longest waiting first, so no driver is forgotten behind newer ones; and the count of conversations with
-- unread messages (M-02: the badge counted messages). The five-argument signature stays for the published panel.
create or replace function public.admin_support_inbox(p_status text, p_search text, p_unread boolean, p_limit integer, p_offset integer,
                                                     p_waiting boolean) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_q text := nullif(btrim(coalesce(p_search, '')), '');
    v_like text;
    v_digits text;
    v_limit integer := least(greatest(coalesce(p_limit, 50), 1), 200);
    v_offset integer := greatest(coalesce(p_offset, 0), 0);
    v_waiting boolean := coalesce(p_waiting, false);
    v_rows jsonb; v_total bigint; v_unread bigint; v_unread_threads bigint; v_waiting_count bigint;
begin
    perform public.require_admin();
    if p_status is not null and p_status not in ('open', 'closed') then raise exception 'invalid_status' using errcode = '22023'; end if;
    if v_q is not null and char_length(v_q) > 40 then raise exception 'bad_search' using errcode = '22023'; end if;
    v_like := case when v_q is null then null else '%' || replace(replace(replace(v_q, '\', '\\'), '%', '\%'), '_', '\_') || '%' end;
    v_digits := nullif(regexp_replace(coalesce(v_q, ''), '[^0-9]', '', 'g'), '');
    with m as (
        select t.driver_id, t.status, t.admin_unread, t.last_message_at, t.last_app_version, t.last_correlation_id, d.full_name, d.phone,
               (select x.sender from public.support_messages x where x.driver_id = t.driver_id and not x.auto
                order by x.created_at desc, x.id desc limit 1) as last_sender
        from public.support_threads t join public.drivers d on d.id = t.driver_id
        where (p_status is null or t.status = p_status)
          and (not coalesce(p_unread, false) or t.admin_unread > 0)
          and (v_q is null or coalesce(d.full_name, '') ilike v_like
               or (char_length(coalesce(v_digits, '')) >= 3 and regexp_replace(coalesce(d.phone, ''), '[^0-9]', '', 'g') like '%' || v_digits || '%'))
    ), f as (
        select * from m where not v_waiting or (status = 'open' and last_sender::text = 'driver')
    )
    select (select count(*) from f),
           coalesce((select jsonb_agg(jsonb_build_object(
                   'driver_id', p.driver_id, 'driver_name', p.full_name, 'driver_phone', p.phone, 'status', p.status,
                   'admin_unread', p.admin_unread, 'last_message_at', p.last_message_at,
                   'last_app_version', p.last_app_version, 'last_correlation_id', p.last_correlation_id,
                   'last_message', (select jsonb_build_object('sender', x.sender, 'body', private.support_preview(x.body, x.image_path, x.audio_path))
                                    from public.support_messages x where x.driver_id = p.driver_id and not x.auto
                                    order by x.created_at desc, x.id desc limit 1))
                   order by p.ord)
               from (select f.*, row_number() over (order by
                         case when v_waiting then null else f.admin_unread > 0 end desc nulls last,
                         case when v_waiting then f.last_message_at end asc nulls last,
                         case when v_waiting then null else f.last_message_at end desc nulls last, f.driver_id) ord
                     from f order by ord limit v_limit offset v_offset) p), '[]'::jsonb)
    into v_total, v_rows;
    select coalesce(sum(admin_unread), 0), count(*) filter (where admin_unread > 0) into v_unread, v_unread_threads
    from public.support_threads where status = 'open';
    select count(*) into v_waiting_count from public.support_threads t
    where t.status = 'open' and (select x.sender::text from public.support_messages x where x.driver_id = t.driver_id and not x.auto
                                 order by x.created_at desc, x.id desc limit 1) = 'driver';
    return jsonb_build_object('threads', v_rows, 'total', v_total, 'unread_total', v_unread, 'unread_threads', v_unread_threads,
                              'waiting', v_waiting_count);
end $$;
revoke all on function public.admin_support_inbox(text, text, boolean, integer, integer, boolean) from public, anon;
grant execute on function public.admin_support_inbox(text, text, boolean, integer, integer, boolean) to authenticated;

-- §8.3: who has a conversation in hand, and who is reading it now. One call opens and refreshes it: it records that
-- this administrator is reading (for a minute) and answers who holds it and who else is reading.
alter table public.support_threads add column if not exists assigned_to uuid references auth.users (id) on delete set null;
alter table public.support_threads add column if not exists viewing_by uuid references auth.users (id) on delete set null;
alter table public.support_threads add column if not exists viewing_at timestamptz;

create or replace function private.admin_name(p_uid uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(nullif(btrim(d.full_name), ''), u.email, 'مدير') from auth.users u left join public.drivers d on d.id = u.id where u.id = p_uid
$$;
revoke all on function private.admin_name(uuid) from public, anon, authenticated;

create or replace function public.admin_support_presence(p_driver uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare t public.support_threads;
begin
    perform public.require_admin();
    select * into t from public.support_threads where driver_id = p_driver;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    -- Another reader within the minute is said before this one takes the mark.
    update public.support_threads set viewing_by = auth.uid(), viewing_at = now() where driver_id = p_driver;
    return jsonb_build_object('ok', true,
        'assigned_to', t.assigned_to, 'assigned_name', case when t.assigned_to is not null then private.admin_name(t.assigned_to) end,
        'mine', t.assigned_to = auth.uid(),
        'viewing_name', case when t.viewing_by is not null and t.viewing_by <> auth.uid() and t.viewing_at > now() - interval '1 minute'
                             then private.admin_name(t.viewing_by) end);
end $$;
revoke all on function public.admin_support_presence(uuid) from public, anon;
grant execute on function public.admin_support_presence(uuid) to authenticated;

create or replace function public.admin_support_claim(p_driver uuid, p_take boolean) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    update public.support_threads set assigned_to = case when coalesce(p_take, true) then auth.uid() end where driver_id = p_driver;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), case when coalesce(p_take, true) then 'support_claim' else 'support_release' end, p_driver::text, '{}'::jsonb);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_support_claim(uuid, boolean) from public, anon;
grant execute on function public.admin_support_claim(uuid, boolean) to authenticated;

-- §8.5: the administration's own quick replies, kept on the server, edited in the panel; the panel's built-in ones stay
-- when none is written.
create table if not exists private.admin_canned_replies (
    id         bigint generated always as identity primary key,
    title      text not null check (char_length(btrim(title)) between 1 and 40),
    body       text not null check (char_length(btrim(body)) between 1 and 1000),
    created_by uuid references auth.users (id) on delete set null,
    created_at timestamptz not null default now()
);
alter table private.admin_canned_replies enable row level security;
revoke all on private.admin_canned_replies from public, anon, authenticated;

create or replace function public.admin_canned_replies() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', id, 'title', title, 'body', body) order by created_at, id)
                     from (select * from private.admin_canned_replies order by created_at, id limit 50) r), '[]'::jsonb);
end $$;
revoke all on function public.admin_canned_replies() from public, anon;
grant execute on function public.admin_canned_replies() to authenticated;

create or replace function public.admin_save_canned_reply(p_id bigint, p_title text, p_body text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if char_length(btrim(coalesce(p_title, ''))) not between 1 and 40 or char_length(btrim(coalesce(p_body, ''))) not between 1 and 1000 then
        return jsonb_build_object('ok', false, 'error', 'bad_reply');
    end if;
    if p_id is null then
        if (select count(*) from private.admin_canned_replies) >= 50 then return jsonb_build_object('ok', false, 'error', 'too_many'); end if;
        insert into private.admin_canned_replies (title, body, created_by) values (btrim(p_title), btrim(p_body), auth.uid());
    else
        update private.admin_canned_replies set title = btrim(p_title), body = btrim(p_body) where id = p_id;
        if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'canned_reply_save', coalesce(p_id::text, 'new'), '{}'::jsonb);
    return public.admin_canned_replies();
end $$;
revoke all on function public.admin_save_canned_reply(bigint, text, text) from public, anon;
grant execute on function public.admin_save_canned_reply(bigint, text, text) to authenticated;

create or replace function public.admin_delete_canned_reply(p_id bigint) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    delete from private.admin_canned_replies where id = p_id;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'canned_reply_delete', p_id::text, '{}'::jsonb);
    return public.admin_canned_replies();
end $$;
revoke all on function public.admin_delete_canned_reply(bigint) from public, anon;
grant execute on function public.admin_delete_canned_reply(bigint) to authenticated;

-- §8.6: one driver's story in time order: sign-up, the administration's actions on them (the audit), transfer requests,
-- codes redeemed and contacts from the journeys page; a page of 100 before [p_before].
create or replace function public.admin_driver_timeline(p_driver uuid, p_before timestamptz default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_before timestamptz := coalesce(p_before, now() + interval '1 minute');
        v_payments boolean := public.admin_role() in ('full', 'payments');
begin
    perform public.require_admin();
    if exists (select 1 from public.admins a where a.user_id = p_driver) then return '[]'::jsonb; end if;
    return coalesce((select jsonb_agg(jsonb_build_object('at', e.at, 'kind', e.kind, 'what', e.what, 'by', e.by) order by e.at desc)
        from (select * from (
            select d.created_at at, 'signup'::text kind, null::text what, null::text by from public.drivers d where d.id = p_driver
            union all
            select a.at, 'audit', a.action, case when a.actor is not null then private.admin_name(a.actor) end
            from public.audit_log a where a.target = p_driver::text
            union all
            select r.created_at, 'payment', r.status || ':' || r.months || ':' || r.amount_minor || ':' || r.currency, null
            from public.payment_requests r where r.driver_id = p_driver and v_payments
            union all
            select c.redeemed_at, 'code', c.days::text, null from public.activation_codes c where c.redeemed_by = p_driver and c.redeemed_at is not null
            union all
            select k.created_at, 'contact', k.channel || ':' || k.step, private.admin_name(k.admin_id)
            from public.driver_journey_contacts k where k.driver_id = p_driver
        ) x where x.at < v_before order by x.at desc limit 100) e), '[]'::jsonb);
end $$;
revoke all on function public.admin_driver_timeline(uuid, timestamptz) from public, anon;
grant execute on function public.admin_driver_timeline(uuid, timestamptz) to authenticated;

-- §8.7: a note can be pinned (shown first, at the top of the driver's page) and given a category.
alter table private.driver_admin_notes add column if not exists pinned boolean not null default false;
alter table private.driver_admin_notes add column if not exists category text
    check (category is null or category in ('billing', 'technical', 'warning', 'vip'));
create or replace function private.driver_notes_of(p_driver uuid) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(jsonb_agg(jsonb_build_object(
        'id', n.id, 'body', n.body, 'at', n.created_at, 'author_id', n.author, 'pinned', n.pinned, 'category', n.category,
        'author', coalesce(nullif(btrim(d.full_name), ''), u.email)) order by n.pinned desc, n.created_at desc, n.id desc), '[]'::jsonb)
    from (select * from private.driver_admin_notes where driver_id = p_driver order by pinned desc, created_at desc, id desc limit 200) n
    left join public.drivers d on d.id = n.author
    left join auth.users u on u.id = n.author
$$;
revoke all on function private.driver_notes_of(uuid) from public, anon, authenticated;

create or replace function public.admin_set_note_pin(p_id bigint, p_pinned boolean, p_category text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_driver uuid;
begin
    perform public.require_admin();
    if p_category is not null and p_category not in ('billing', 'technical', 'warning', 'vip') then raise exception 'bad_category' using errcode = '22023'; end if;
    update private.driver_admin_notes set pinned = coalesce(p_pinned, false), category = p_category where id = p_id returning driver_id into v_driver;
    if v_driver is null then raise exception 'no_note' using errcode = 'P0002'; end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'driver_note_pin', v_driver::text, jsonb_build_object('pinned', coalesce(p_pinned, false), 'category', p_category));
    return private.driver_notes_of(v_driver);
end $$;
revoke all on function public.admin_set_note_pin(bigint, boolean, text) from public, anon;
grant execute on function public.admin_set_note_pin(bigint, boolean, text) to authenticated;

-- §8.8: a driver waiting more than 15 minutes for a reply is told to the support once per wait (the inbox job shows it).
alter table public.support_threads add column if not exists waiting_told_at timestamptz;
create or replace function private.support_wait_watch() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record;
begin
    if not pg_try_advisory_xact_lock(hashtext('support_wait_watch')) then return; end if;
    for r in
        select t.driver_id, coalesce(nullif(btrim(d.full_name), ''), 'سائق') name
        from public.support_threads t join public.drivers d on d.id = t.driver_id
        where t.status = 'open' and t.last_message_at < now() - interval '15 minutes' and t.last_message_at > now() - interval '1 day'
          and (t.waiting_told_at is null or t.waiting_told_at < t.last_message_at)
          and (select x.sender from public.support_messages x where x.driver_id = t.driver_id and not x.auto
               order by x.created_at desc, x.id desc limit 1) = 'driver'
        limit 20
    loop
        perform private.tell_admins(array['full', 'support'], 'رسالة دعم بانتظار الرد',
            r.name || ' ينتظر ردًا منذ أكثر من 15 دقيقة.', 'warning');
        update public.support_threads set waiting_told_at = now() where driver_id = r.driver_id;
    end loop;
end $$;
revoke all on function private.support_wait_watch() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'support_wait_watch';
        perform cron.schedule('support_wait_watch', '*/5 * * * *', 'select private.support_wait_watch()');
    end if;
end $$;

-- The new functions for the roles that use them (0124's rule: a limited role is refused what is not listed).
insert into private.admin_role_functions (role, fn) values
    ('support', 'admin_support_presence'), ('support', 'admin_support_claim'), ('support', 'admin_canned_replies'),
    ('support', 'admin_driver_timeline'), ('support', 'admin_set_note_pin'),
    ('payments', 'admin_driver_timeline'), ('payments', 'admin_set_note_pin')
on conflict do nothing;
