-- 0106: the driver's funnel adds up, and the live accept test is no tap. Reuses policy_autopromote_test.sql's driver 1.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_df(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

create or replace function pg_temp.ev(p_stage text, p_reason text, p_n int) returns void language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
        reason_code, event_count, config_version, ingested_by, received_at)
    values (gen_random_uuid(), now(), 'c9c9c9c9c9c9c9c9', 'sabbaq', '2.0.3-20261111.1324', 33, 'jeeny', p_stage, p_reason, p_n, 'ep5',
        '7a000000-0000-0000-0000-000000000001', now())
$$;

reset role;
delete from public.offer_telemetry_events where ingested_by = '7a000000-0000-0000-0000-000000000001';

-- 20 offers seen; 3 matched and tapped (2 confirmed, 1 vanished); 12 turned down; the live test once.
select pg_temp.ev('OFFER_DETECTED', 'new_offer', 20);
select pg_temp.ev('DECISION_ACCEPTED', 'rules_passed', 3);
select pg_temp.ev('REJECTED', 'failed_price.p-lo-50-cur', 12);
select pg_temp.ev('CLICK_RESULT', 'semantic', 3);
select pg_temp.ev('CONFIRMATION_CONFIRMED', 'post_click_confirmed', 2);
select pg_temp.ev('CONFIRMATION_TIMEOUT', 'offer_disappeared_after_click', 1);
select pg_temp.ev('CLICK_RESULT', 'selftest_ok', 1);

select pg_temp.expect_df((select count(*) = 0 from public.offer_telemetry_events where correlation_id = 'c9c9c9c9c9c9c9c9'
    and stage = 'CLICK_RESULT' and reason_code like 'selftest%'), 'the live accept test is no tap');

select pg_temp.expect_df(
    (select a ->> 'offers' = '20' and a ->> 'matched' = '3' and a ->> 'rejected' = '12' and a ->> 'undecided' = '5'
        and a ->> 'taps' = '3' and a ->> 'confirmed' = '2' and a ->> 'unconfirmed' = '1'
     from (select private.driver_activity('7a000000-0000-0000-0000-000000000001', interval '1 day') a) x),
    'seen = matched + turned down + undecided, taps = confirmed + unconfirmed');

-- A published build counts a turn-down per redraw: seen is never below matched + turned down.
select pg_temp.ev('REJECTED', 'failed_price.p-lo-50-cur', 10);
select pg_temp.expect_df(
    (select a ->> 'offers' = '25' and a ->> 'undecided' = '0' from (select private.driver_activity('7a000000-0000-0000-0000-000000000001', interval '1 day') a) x),
    'seen covers every decision');

-- An outcome whose tap was just before the window: never more outcomes than taps.
select pg_temp.ev('CONFIRMATION_TIMEOUT', 'offer_disappeared_after_click', 4);
select pg_temp.expect_df(
    (select a ->> 'unconfirmed' = '1' from (select private.driver_activity('7a000000-0000-0000-0000-000000000001', interval '1 day') a) x),
    'unconfirmed stays within the taps');

delete from public.offer_telemetry_events where correlation_id = 'c9c9c9c9c9c9c9c9';
