-- 0115: the administration review's server parts, each on the case that failed before it.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect15(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

-- The error a call raises, or null when it succeeds.
create or replace function pg_temp.error15(p_sql text) returns text language plpgsql as $$
begin
    execute p_sql;
    return null;
exception when others then
    return sqlerrm;
end $$;
-- The checks run as the signed-in administrator too.
grant execute on function pg_temp.expect15(boolean, text) to authenticated;
-- The country as it is now, as the panel sends it with a save (0115 p_expected; 0137 closed the save without it).
create or replace function pg_temp.zones_now(p_country text) returns jsonb language sql security definer set search_path = pg_catalog, public as $zn$
    select jsonb_build_object('enabled', coalesce((c ->> 'enabled')::boolean, false), 'zones', coalesce(c -> 'zones', '[]'::jsonb))
    from (select coalesce(private.zone_policy_row() -> 'countries' -> p_country, '{}'::jsonb) c) x
$zn$;
grant execute on function pg_temp.zones_now(text) to authenticated, anon;
grant execute on function pg_temp.error15(text) to authenticated;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('b1150000-0000-0000-0000-0000000000a1', 'ar115-a1@example.test', '{}'::jsonb, '{}'::jsonb),
    ('b1150000-0000-0000-0000-000000000001', 'ar115-01@example.test', '{}'::jsonb, '{}'::jsonb)
on conflict (id) do nothing;
insert into public.drivers (id, full_name, phone, status, trial_until) values
    ('b1150000-0000-0000-0000-000000000001', 'سائق التدقيق 115', '0551150001', 'active', now() + interval '3 days')
on conflict (id) do update set full_name = excluded.full_name, phone = excluded.phone;
insert into public.admins (user_id) values ('b1150000-0000-0000-0000-0000000000a1') on conflict do nothing;

-- #37. ISO 13616 check digits.
select pg_temp.expect15(private.iban_ok('SA0380000000608010167519'), 'a valid Saudi IBAN passes');
select pg_temp.expect15(not private.iban_ok('SA0380000000608010167518'), 'the same IBAN with one digit changed fails');
select pg_temp.expect15(private.iban_ok('JO94CBJO0010000000000131000302'), 'a valid Jordanian IBAN passes');

-- #9. 1500 available codes come out whole across pages, with one audit row.
insert into public.activation_codes (code, days, batch)
select 'T115-' || lpad(n::text, 4, '0') || '-AAAA-BBBB', 30, 'ar115' from generate_series(1, 1500) n
on conflict (code) do nothing;

set role authenticated;
select set_config('request.jwt.claim.sub', 'b1150000-0000-0000-0000-0000000000a1', false);

do $$
declare v_page jsonb; v_after text; v_rows integer := 0; v_total bigint; v_audits_before bigint;
begin
    select count(*) into v_audits_before from public.audit_log where action = 'export_codes';
    v_page := public.admin_export_codes(null, 1000);
    v_total := (v_page ->> 'total')::bigint;
    loop
        v_rows := v_rows + (select count(*) from jsonb_array_elements(v_page -> 'codes') c where c ->> 'code' like 'T115-%');
        v_after := v_page ->> 'next';
        exit when v_after is null;
        v_page := public.admin_export_codes(v_after, 1000);
    end loop;
    perform pg_temp.expect15(v_rows = 1500, 'every one of the 1500 codes is exported, got ' || v_rows);
    perform pg_temp.expect15(v_total >= 1500, 'the first page counts them all');
    perform pg_temp.expect15((select count(*) from public.audit_log where action = 'export_codes') = v_audits_before + 1, 'one audit row per export');
end $$;

-- #41. promo_days is counted from the server's clock.
select public.admin_set_payment_settings('JO', '{"promo_days": 3}'::jsonb);
reset role;
select pg_temp.expect15((select promo_ends_at between now() + interval '3 days' - interval '1 minute' and now() + interval '3 days' + interval '1 minute'
                         from public.payment_settings where country = 'JO'), 'promo_days=3 ends now()+3 days');
set role authenticated;
select pg_temp.expect15(pg_temp.error15($q$select public.admin_set_payment_settings('JO', '{"promo_days": 0}'::jsonb)$q$) = 'bad_promo_days', 'a zero-day promotion is refused');
select pg_temp.expect15(pg_temp.error15($q$select public.admin_set_payment_settings('SA', '{"iban": "SA0380000000608010167518"}'::jsonb)$q$) = 'bad_iban', 'a one-digit IBAN typo is refused');
select public.admin_set_payment_settings('JO', '{"promo_days": null}'::jsonb);

-- #32. Two saves from the same loaded country: the second is refused instead of overwriting the first.
do $$
declare v_base jsonb; v_err text;
begin
    v_base := coalesce(public.admin_zone_policy() -> 'countries' -> 'JO', '{}'::jsonb);
    v_base := jsonb_build_object('enabled', coalesce((v_base ->> 'enabled')::boolean, false), 'zones', coalesce(v_base -> 'zones', '[]'::jsonb));
    perform public.admin_set_global_zones('JO', not (v_base ->> 'enabled')::boolean, v_base -> 'zones', v_base);
    v_err := pg_temp.error15(format('select public.admin_set_global_zones(%L, %L::boolean, %L::jsonb, %L::jsonb)', 'JO', (v_base ->> 'enabled'), (v_base -> 'zones')::text, v_base::text));
    perform pg_temp.expect15(v_err = 'stale_version', 'the second save from the same base is refused, got ' || coalesce(v_err, 'success'));
    perform public.admin_set_global_zones('JO', (v_base ->> 'enabled')::boolean, v_base -> 'zones', pg_temp.zones_now('JO'));
end $$;

-- #36. Two calls with one client id make one notification.
select public.admin_send_notification(null::uuid, 'تدقيق 115', 'نص التدقيق 115', 'info', null, 3, 'b1150000-0000-0000-0000-0000000000f1'::uuid);
select pg_temp.expect15((public.admin_send_notification(null::uuid, 'تدقيق 115', 'نص التدقيق 115', 'info', null, 3,
    'b1150000-0000-0000-0000-0000000000f1'::uuid) ->> 'duplicate')::boolean, 'the retry is told it is the same message');
reset role;
select pg_temp.expect15((select count(*) from public.driver_notifications where title = 'تدقيق 115') = 1, 'one row for one client id');
select pg_temp.expect15((select expires_at between now() + interval '3 days' - interval '1 minute' and now() + interval '3 days' + interval '1 minute'
                         from public.driver_notifications where title = 'تدقيق 115'), 'the end is the server''s now()+3 days');
delete from public.driver_notifications where title = 'تدقيق 115';

-- #30. A newer diag: heartbeat does not decide the device's state: its device heartbeat does.
insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
    reason_code, detail, event_count, ingested_by, received_at)
values (gen_random_uuid(), now() - interval '3 minutes', 'b115b115b115b115', 'sabbaq', '2.1', 33, 'jeeny', 'HEARTBEAT', 'healthy',
        'a11y=1,svc=1,act=1', 1, 'b1150000-0000-0000-0000-000000000001', now() - interval '3 minutes'),
       (gen_random_uuid(), now() - interval '1 minute', 'b115b115b115b115', 'sabbaq', '2.1', 33, 'jeeny', 'HEARTBEAT', 'healthy',
        'diag:ok', 1, 'b1150000-0000-0000-0000-000000000001', now() - interval '1 minute');
set role authenticated;
select pg_temp.expect15((select d ->> 'live_state' from jsonb_array_elements(public.admin_offer_telemetry_overview() -> 'devices') d
                         where d ->> 'correlation_id' = 'b115b115b115b115') = 'monitoring', 'a newer diag: row keeps the device monitoring');

-- #39. The inbox finds a conversation by name over every thread and says how many match.
reset role;
insert into public.support_threads (driver_id, admin_unread, last_message_at) values ('b1150000-0000-0000-0000-000000000001', 2, now())
on conflict (driver_id) do update set admin_unread = 2;
insert into public.support_messages (driver_id, client_id, sender, body, created_at)
select 'b1150000-0000-0000-0000-000000000001', gen_random_uuid(), 'driver', 'رسالة ' || n, now() - make_interval(secs => 1000 - n)
from generate_series(1, 250) n;
set role authenticated;
select pg_temp.expect15((public.admin_support_inbox(null, 'التدقيق 115', false, 50, 0) ->> 'total')::int = 1, 'the search finds the one thread by name');
select pg_temp.expect15((public.admin_support_inbox(null, '1150001', true, 50, 0) ->> 'total')::int = 1, 'and by phone digits, unread only');
select pg_temp.expect15((public.admin_support_inbox(null, null, false, 50, 0) ->> 'unread_total')::int >= 2, 'the badge counts every unread reply');
reset role;
select set_config('test.b115_51', (select created_at from public.support_messages where driver_id = 'b1150000-0000-0000-0000-000000000001' and body = 'رسالة 51')::text, false);
set role authenticated;
do $$
declare v jsonb; v_b timestamptz;
begin
    -- Message 51 is the oldest of the newest 200 the conversation shows (250 - 200 + 1): it and every older one come back.
    v_b := current_setting('test.b115_51')::timestamptz;
    v := public.admin_support_older('b1150000-0000-0000-0000-000000000001', v_b, 200);
    perform pg_temp.expect15(jsonb_array_length(v -> 'messages') = 51, 'messages 1..51 arrive, got ' || jsonb_array_length(v -> 'messages'));
    perform pg_temp.expect15(not (v ->> 'more')::boolean, 'and none older remain');
    v := public.admin_support_older('b1150000-0000-0000-0000-000000000001', v_b, 50);
    perform pg_temp.expect15(jsonb_array_length(v -> 'messages') = 50 and (v ->> 'more')::boolean, 'a short page says more remain');
end $$;
reset role;
delete from public.support_messages where driver_id = 'b1150000-0000-0000-0000-000000000001';
delete from public.support_threads where driver_id = 'b1150000-0000-0000-0000-000000000001';
delete from public.offer_telemetry_events where correlation_id = 'b115b115b115b115';
delete from public.activation_codes where batch = 'ar115';
