-- 0115: the server parts of the administration review (review admin, 2026-11-20). Every function here is new or an
-- overload with new parameter names, so the published panel keeps calling the old ones unchanged; the one function
-- redefined in place (admin_set_payment_settings) keeps its signature and only adds keys. admin_offer_telemetry_overview
-- is 0114's text with one change (#30).
--
-- #9   admin_export_codes: every available activation code, audited, in keyset pages (the panel's 1000-row read pointed
--      to a «secure server-side export» that did not exist).
-- #30  admin_offer_telemetry_overview: each device's state from its newest device heartbeat by arrival (no diag:),
--      private.live_state, the same rule as the state counts.
-- #32  admin_set_global_zones / admin_set_zone_limits with p_expected: refused «stale_version» when another administrator
--      changed the country (or the limits) since the panel loaded it, instead of a silent overwrite.
-- #36  admin_send_notification / admin_notify_segment with p_client_id and p_days: one message per client id (a retry
--      after a lost answer returns the stored result), the end counted from the server's clock.
-- #37  private.iban_ok (ISO 13616 mod-97): admin_set_payment_settings refuses «bad_iban».
-- #39  admin_support_inbox (search, unread and paging over every conversation, with the unread total) and
--      admin_support_older (messages before the newest 200).
-- #41  admin_set_payment_settings accepts promo_days: the promotion ends now() + days on the server's clock.

-- #37
create or replace function private.iban_ok(p_iban text) returns boolean
language plpgsql immutable set search_path = pg_catalog as $$
declare s text; r integer := 0; c text;
begin
    if p_iban is null or p_iban !~ '^[A-Z]{2}[0-9]{2}[0-9A-Z]{10,30}$' then return false; end if;
    s := substr(p_iban, 5) || substr(p_iban, 1, 4);
    for i in 1 .. length(s) loop
        c := substr(s, i, 1);
        if c ~ '[0-9]' then r := (r * 10 + c::integer) % 97;
        else r := (r * 100 + ascii(c) - 55) % 97;
        end if;
    end loop;
    return r = 1;
end $$;
revoke all on function private.iban_ok(text) from public, anon, authenticated;

-- #37, #41. 0029's function with promo_days and the IBAN check digits.
create or replace function public.admin_set_payment_settings(p_country text, p jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_iban text;
begin
    perform public.require_admin();
    if p_country not in ('SA', 'JO') or p is null or jsonb_typeof(p) <> 'object' then
        raise exception 'bad_settings' using errcode = '22023';
    end if;
    if p ? 'promo_days' and jsonb_typeof(p -> 'promo_days') <> 'null'
       and (coalesce(p ->> 'promo_days', '') !~ '^[0-9]{1,3}$' or (p ->> 'promo_days')::integer not between 1 and 365) then
        raise exception 'bad_promo_days' using errcode = '22023';
    end if;
    v_iban := case when p ? 'iban' then nullif(upper(regexp_replace(p ->> 'iban', '[[:space:]]', '', 'g')), '') end;
    if v_iban is not null and not private.iban_ok(v_iban) then
        raise exception 'bad_iban' using errcode = '22023';
    end if;
    update public.payment_settings set
        enabled          = coalesce((p ->> 'enabled')::boolean, enabled),
        price_month      = coalesce((p ->> 'price_month')::integer, price_month),
        price_quarter    = case when p ? 'price_quarter' then (p ->> 'price_quarter')::integer else price_quarter end,
        price_year       = case when p ? 'price_year' then (p ->> 'price_year')::integer else price_year end,
        discount_month   = coalesce((p ->> 'discount_month')::smallint, discount_month),
        discount_quarter = coalesce((p ->> 'discount_quarter')::smallint, discount_quarter),
        discount_year    = coalesce((p ->> 'discount_year')::smallint, discount_year),
        promo_pct        = coalesce((p ->> 'promo_pct')::smallint, promo_pct),
        promo_ends_at    = case
                               when p ? 'promo_days' then case when jsonb_typeof(p -> 'promo_days') = 'null' then null
                                                               else now() + make_interval(days => (p ->> 'promo_days')::integer) end
                               when p ? 'promo_ends_at' then (p ->> 'promo_ends_at')::timestamptz
                               else promo_ends_at end,
        promo_message    = case when p ? 'promo_message' then nullif(btrim(p ->> 'promo_message'), '') else promo_message end,
        iban             = case when p ? 'iban' then v_iban else iban end,
        cliq             = case when p ? 'cliq' then nullif(btrim(p ->> 'cliq'), '') else cliq end,
        account_name     = case when p ? 'account_name' then nullif(btrim(p ->> 'account_name'), '') else account_name end,
        bank_name        = case when p ? 'bank_name' then nullif(btrim(p ->> 'bank_name'), '') else bank_name end,
        note             = case when p ? 'note' then nullif(btrim(p ->> 'note'), '') else note end,
        whatsapp         = case when p ? 'whatsapp' then nullif(regexp_replace(p ->> 'whatsapp', '[^0-9]', '', 'g'), '') else whatsapp end,
        updated_at       = now()
    where country = p_country;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'set_payment_settings', p_country, p - 'iban' - 'cliq');
    return private.payment_settings();
end $$;
revoke all on function public.admin_set_payment_settings(text, jsonb) from public, anon;
grant execute on function public.admin_set_payment_settings(text, jsonb) to authenticated;

-- #9
create or replace function public.admin_export_codes(p_after text, p_limit integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_limit integer := least(greatest(coalesce(p_limit, 1000), 1), 1000);
    v_rows jsonb; v_last text; v_count integer; v_total bigint;
begin
    perform public.require_admin();
    if p_after is not null and p_after !~ '^[0-9A-HJKMNP-TV-Z]{4}(-[0-9A-HJKMNP-TV-Z]{4}){3}$' then
        raise exception 'bad_code' using errcode = '22023';
    end if;
    select coalesce(jsonb_agg(jsonb_build_object('code', c.code, 'days', c.days, 'batch', c.batch) order by c.code), '[]'::jsonb),
           max(c.code), count(*)
    into v_rows, v_last, v_count
    from (select a.code, a.days, a.batch from public.activation_codes a
          where a.redeemed_by is null and a.redeemed_at is null and not a.revoked and (p_after is null or a.code > p_after)
          order by a.code limit v_limit) c;
    -- The first page counts every available code and is the one audited row of the export.
    if p_after is null then
        select count(*) into v_total from public.activation_codes a
        where a.redeemed_by is null and a.redeemed_at is null and not a.revoked;
        insert into public.audit_log (actor, action, target, detail)
        values (auth.uid(), 'export_codes', 'activation_codes', jsonb_build_object('count', v_total));
    end if;
    return jsonb_build_object('total', v_total, 'codes', v_rows, 'next', case when v_count = v_limit then v_last end);
end $$;
revoke all on function public.admin_export_codes(text, integer) from public, anon;
grant execute on function public.admin_export_codes(text, integer) to authenticated;

-- #32. The country as the panel loaded it must still be the country now; the save itself is 0017's.
create or replace function public.admin_set_global_zones(p_country text, p_enabled boolean, p_zones jsonb, p_expected jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_now jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_expected is null or jsonb_typeof(p_expected) <> 'object' then raise exception 'invalid_zones' using errcode = '22023'; end if;
    perform 1 from public.app_config where key = 'zone_policy' for update;
    v_now := coalesce(private.zone_policy_row() -> 'countries' -> p_country, '{}'::jsonb);
    if jsonb_build_object('enabled', coalesce((v_now ->> 'enabled')::boolean, false), 'zones', coalesce(v_now -> 'zones', '[]'::jsonb))
       is distinct from
       jsonb_build_object('enabled', coalesce((p_expected ->> 'enabled')::boolean, false), 'zones', coalesce(p_expected -> 'zones', '[]'::jsonb)) then
        raise exception 'stale_version' using errcode = '22023';
    end if;
    return public.admin_set_global_zones(p_country, p_enabled, p_zones);
end $$;
revoke all on function public.admin_set_global_zones(text, boolean, jsonb, jsonb) from public, anon;
grant execute on function public.admin_set_global_zones(text, boolean, jsonb, jsonb) to authenticated;

create or replace function public.admin_set_zone_limits(p_default_max integer, p_proximity_km numeric, p_expected jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_expected is null or jsonb_typeof(p_expected) <> 'object' then raise exception 'invalid_limits' using errcode = '22023'; end if;
    perform 1 from public.app_config where key = 'zone_policy' for update;
    v_row := private.zone_policy_row();
    if (v_row ->> 'default_max_zones')::numeric is distinct from (p_expected ->> 'default_max_zones')::numeric
       or (v_row ->> 'proximity_km')::numeric is distinct from (p_expected ->> 'proximity_km')::numeric then
        raise exception 'stale_version' using errcode = '22023';
    end if;
    return public.admin_set_zone_limits(p_default_max, p_proximity_km);
end $$;
revoke all on function public.admin_set_zone_limits(integer, numeric, jsonb) from public, anon;
grant execute on function public.admin_set_zone_limits(integer, numeric, jsonb) to authenticated;

-- #36. A client id claims the send once; the claim and the notifications commit or roll back together.
create table if not exists private.notify_sends (
    client_id  uuid primary key,
    admin      uuid,
    result     jsonb,
    created_at timestamptz not null default now()
);
alter table private.notify_sends enable row level security;
revoke all on private.notify_sends from public, anon, authenticated;

create or replace function private.notify_claim(p_client_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_result jsonb;
begin
    if p_client_id is null then raise exception 'bad_client_id' using errcode = '22023'; end if;
    delete from private.notify_sends where created_at < now() - interval '7 days';
    insert into private.notify_sends (client_id, admin) values (p_client_id, auth.uid()) on conflict (client_id) do nothing;
    if found then return null; end if;
    select result into v_result from private.notify_sends where client_id = p_client_id;
    return coalesce(v_result, '{}'::jsonb) || jsonb_build_object('duplicate', true);
end $$;
revoke all on function private.notify_claim(uuid) from public, anon, authenticated;

create or replace function public.admin_send_notification(
    p_driver uuid, p_title text, p_body text, p_kind text, p_action text, p_days integer, p_client_id uuid
) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_seen jsonb; v_result jsonb;
begin
    perform public.require_admin();
    if p_days is not null and p_days not between 1 and 365 then raise exception 'bad_days' using errcode = '22023'; end if;
    v_seen := private.notify_claim(p_client_id);
    if v_seen is not null then return v_seen; end if;
    v_result := public.admin_send_notification(p_driver, p_title, p_body, coalesce(p_kind, 'info'), p_action,
        case when p_days is null then null else now() + make_interval(days => p_days) end);
    update private.notify_sends set result = v_result where client_id = p_client_id;
    return v_result;
end $$;
revoke all on function public.admin_send_notification(uuid, text, text, text, text, integer, uuid) from public, anon;
grant execute on function public.admin_send_notification(uuid, text, text, text, text, integer, uuid) to authenticated;

create or replace function public.admin_notify_segment(
    p_segment text, p_title text, p_body text, p_kind text, p_action text, p_days integer, p_client_id uuid
) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_seen jsonb; v_result jsonb;
begin
    perform public.require_admin();
    if p_days is not null and p_days not between 1 and 365 then raise exception 'bad_days' using errcode = '22023'; end if;
    v_seen := private.notify_claim(p_client_id);
    if v_seen is not null then return v_seen; end if;
    v_result := public.admin_notify_segment(p_segment, p_title, p_body, coalesce(p_kind, 'info'), p_action,
        case when p_days is null then null else now() + make_interval(days => p_days) end);
    -- A refusal sent nothing: the same message may be sent again once it is fixed.
    if coalesce((v_result ->> 'ok')::boolean, false) then
        update private.notify_sends set result = v_result where client_id = p_client_id;
    else
        delete from private.notify_sends where client_id = p_client_id;
    end if;
    return v_result;
end $$;
revoke all on function public.admin_notify_segment(text, text, text, text, text, integer, uuid) from public, anon;
grant execute on function public.admin_notify_segment(text, text, text, text, text, integer, uuid) to authenticated;

-- #30. 0114's overview; «devices» names each device's state by private.live_state of its newest device heartbeat.
create or replace function public.admin_offer_telemetry_overview(p_since timestamptz default now() - interval '24 hours') returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return jsonb_build_object(
        'since', p_since,
        'response_ms', (select jsonb_build_object(
                'p50', percentile_cont(0.5) within group (order by latency_ms),
                'p90', percentile_cont(0.9) within group (order by latency_ms),
                'samples', count(*))
            from public.offer_telemetry_events
            where received_at >= p_since and stage = 'CLICK_RESULT' and latency_ms is not null and private.app_build_runs(app_version)),
        'by_version', coalesce((select jsonb_agg(v order by v.running desc, v.code desc nulls last) from (
                select app_version, private.app_code_of(app_version) code, private.app_build_runs(app_version) running,
                       count(distinct correlation_id) devices,
                       percentile_cont(0.5) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p50,
                       percentile_cont(0.9) within group (order by latency_ms) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) p90,
                       count(*) filter (where stage = 'CLICK_RESULT' and latency_ms is not null) samples
                from public.offer_telemetry_events
                where received_at >= p_since and app_version is not null
                group by app_version order by count(distinct correlation_id) desc limit 8) v), '[]'::jsonb),
        'funnel', coalesce((select jsonb_agg(jsonb_build_object('stage', stage, 'reason_code', reason_code, 'count', total, 'devices', devices) order by total desc)
            from (select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices
                  from public.offer_telemetry_events where received_at >= p_since
                  group by stage, reason_code order by sum(event_count) desc limit 100) f), '[]'::jsonb),
        'devices', coalesce((select jsonb_agg(d order by d.last_seen desc)
            from (select g.correlation_id, g.last_seen, g.app_version, g.target_app_version, g.events,
                         hb.detail last_heartbeat, private.live_state(hb.received_at, hb.detail) live_state
                  from (select correlation_id, max(received_at) last_seen, max(app_version) app_version,
                               max(target_app_version) target_app_version, sum(event_count) events
                        from public.offer_telemetry_events where received_at >= p_since
                        group by correlation_id order by max(received_at) desc limit 50) g
                  left join (select distinct on (correlation_id) correlation_id, received_at, detail
                             from public.offer_telemetry_events
                             where received_at >= p_since and stage = 'HEARTBEAT' and coalesce(detail, '') not like 'diag:%'
                             order by correlation_id, received_at desc) hb on hb.correlation_id = g.correlation_id) d), '[]'::jsonb),
        'states', (select jsonb_build_object(
                'devices', count(*),
                'monitoring', count(*) filter (where private.live_state(h.at, h.detail) = 'monitoring'),
                'online', count(*) filter (where private.live_state(h.at, h.detail) = 'online'),
                'offline', count(*) filter (where private.live_state(h.at, h.detail) in ('offline', 'never')),
                'a11y_off', count(*) filter (where h.detail ~ '(^|,)a11y=0(,|$)'))
            from (select distinct on (correlation_id) correlation_id, received_at at, detail
                  from public.offer_telemetry_events
                  where received_at >= p_since and stage = 'HEARTBEAT' and coalesce(detail, '') not like 'diag:%'
                  order by correlation_id, received_at desc) h),
        'pipeline', (select jsonb_build_object(
                'offers', coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0),
                'read_misses', private.misses_per_offer(coalesce(sum(event_count) filter (where private.telemetry_is_read_miss(stage, reason_code)), 0),
                       coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0), coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0)),
                'matched', coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0),
                'rejected', coalesce(sum(event_count) filter (where (stage = 'REJECTED' and coalesce(reason_code, '') not like 'notif\_%')), 0),
                'blocked', coalesce(sum(event_count) filter (where stage = 'GATE_BLOCKED'), 0),
                'taps', coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0),
                'confirmed', coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0),
                'unconfirmed', coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_TIMEOUT'), 0),
                'drivers', count(distinct ingested_by) filter (where stage = 'OFFER_DETECTED'))
            from public.offer_telemetry_events
            where received_at >= p_since and private.app_build_runs(app_version)),
        'reasons', coalesce((select jsonb_agg(r order by r.stage, r.total desc) from (
                select stage, reason_code, total, devices from (
                    select stage, reason_code, sum(event_count) total, count(distinct correlation_id) devices,
                           row_number() over (partition by stage order by sum(event_count) desc) n
                    from public.offer_telemetry_events
                    where received_at >= p_since and private.app_build_runs(app_version)
                      and ((stage in ('REJECTED', 'GATE_BLOCKED') and coalesce(reason_code, '') not like 'notif\_%')
                           or private.telemetry_is_read_miss(stage, reason_code))
                    group by stage, reason_code) x
                where n <= 5) r), '[]'::jsonb)
    );
end $$;
revoke all on function public.admin_offer_telemetry_overview(timestamptz) from public, anon;
grant execute on function public.admin_offer_telemetry_overview(timestamptz) to authenticated;

-- #39. The inbox over every conversation: a name or 3+ digits of the phone, unread only, a page at a time; the
-- unread total of the open conversations is the badge.
create or replace function public.admin_support_inbox(p_status text, p_search text, p_unread boolean, p_limit integer, p_offset integer) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_q text := nullif(btrim(coalesce(p_search, '')), '');
    v_like text;
    v_digits text;
    v_limit integer := least(greatest(coalesce(p_limit, 50), 1), 200);
    v_offset integer := greatest(coalesce(p_offset, 0), 0);
    v_rows jsonb; v_total bigint; v_unread bigint;
begin
    perform public.require_admin();
    if p_status is not null and p_status not in ('open', 'closed') then raise exception 'invalid_status' using errcode = '22023'; end if;
    if v_q is not null and char_length(v_q) > 40 then raise exception 'bad_search' using errcode = '22023'; end if;
    v_like := case when v_q is null then null else '%' || replace(replace(replace(v_q, '\', '\\'), '%', '\%'), '_', '\_') || '%' end;
    v_digits := nullif(regexp_replace(coalesce(v_q, ''), '[^0-9]', '', 'g'), '');
    with m as (
        select t.driver_id, t.status, t.admin_unread, t.last_message_at, t.last_app_version, t.last_correlation_id, d.full_name, d.phone
        from public.support_threads t join public.drivers d on d.id = t.driver_id
        where (p_status is null or t.status = p_status)
          and (not coalesce(p_unread, false) or t.admin_unread > 0)
          and (v_q is null or coalesce(d.full_name, '') ilike v_like
               or (char_length(coalesce(v_digits, '')) >= 3 and regexp_replace(coalesce(d.phone, ''), '[^0-9]', '', 'g') like '%' || v_digits || '%'))
    )
    select (select count(*) from m),
           coalesce((select jsonb_agg(jsonb_build_object(
                   'driver_id', p.driver_id, 'driver_name', p.full_name, 'driver_phone', p.phone, 'status', p.status,
                   'admin_unread', p.admin_unread, 'last_message_at', p.last_message_at,
                   'last_app_version', p.last_app_version, 'last_correlation_id', p.last_correlation_id,
                   'last_message', (select jsonb_build_object('sender', x.sender, 'body', private.support_preview(x.body, x.image_path, x.audio_path))
                                    from public.support_messages x where x.driver_id = p.driver_id and not x.auto
                                    order by x.created_at desc, x.id desc limit 1))
                   order by p.admin_unread > 0 desc, p.last_message_at desc)
               from (select * from m order by admin_unread > 0 desc, last_message_at desc, driver_id limit v_limit offset v_offset) p), '[]'::jsonb)
    into v_total, v_rows;
    select coalesce(sum(admin_unread), 0) into v_unread from public.support_threads where status = 'open';
    return jsonb_build_object('threads', v_rows, 'total', v_total, 'unread_total', v_unread);
end $$;
revoke all on function public.admin_support_inbox(text, text, boolean, integer, integer) from public, anon;
grant execute on function public.admin_support_inbox(text, text, boolean, integer, integer) to authenticated;

-- Messages before [p_before] (inclusive of its millisecond: the panel removes the one it already shows), oldest first,
-- in support_thread_json's shape, and whether older ones remain.
create or replace function public.admin_support_older(p_driver uuid, p_before timestamptz, p_limit integer) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_limit integer := least(greatest(coalesce(p_limit, 200), 1), 200); v_rows jsonb; v_oldest timestamptz;
begin
    perform public.require_admin();
    if p_driver is null or p_before is null then raise exception 'invalid_id' using errcode = '22023'; end if;
    select coalesce(jsonb_agg(jsonb_build_object('id', m.id, 'client_id', m.client_id, 'sender', m.sender,
                                                 'body', m.body, 'created_at', m.created_at, 'image_path', m.image_path,
                                                 'audio_path', m.audio_path, 'audio_ms', m.audio_ms,
                                                 'driver_reaction', m.driver_reaction, 'admin_reaction', m.admin_reaction,
                                                 'auto', m.auto) order by m.created_at, m.id), '[]'::jsonb),
           min(m.created_at)
    into v_rows, v_oldest
    from (select * from public.support_messages
          where driver_id = p_driver and created_at < p_before + interval '1 millisecond'
          order by created_at desc, id desc limit v_limit) m;
    return jsonb_build_object('messages', v_rows,
        'more', v_oldest is not null and exists (select 1 from public.support_messages where driver_id = p_driver and created_at < v_oldest));
end $$;
revoke all on function public.admin_support_older(uuid, timestamptz, integer) from public, anon;
grant execute on function public.admin_support_older(uuid, timestamptz, integer) to authenticated;
