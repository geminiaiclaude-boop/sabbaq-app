-- 0104: a card the live screen profile read is no reading miss on the published builds. Runs after
-- policy_autopromote_test.sql and reuses its two active drivers.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_pr(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

-- One telemetry row of driver 1 (or 2) under a tag.
create or replace function pg_temp.row(p_driver int, p_tag text, p_build text, p_stage text, p_reason text, p_detail text, p_n int)
returns uuid language sql as $$
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
        reason_code, event_count, config_version, detail, ingested_by, received_at)
    values (gen_random_uuid(), now(), 'b8b8b8b8b8b8b8b8', 'sabbaq', p_build, 33, 'jeeny', p_stage, p_reason, p_n, p_tag, p_detail,
        ('7a000000-0000-0000-0000-00000000000' || p_driver)::uuid, now())
    returning event_id
$$;

reset role;
\set card '''p=1,m=0,a=1,aw=9,as=1,t=0,n=60'''

-- The profile read first, the built-in reader's miss after: kept as an incomplete frame.
select pg_temp.row(1, 'ep905', '2.0.4-20261114.2044', 'ACCEPT_LEARNED', 'pf:live:jeeny_24_1_no_minutes', null, 3);
select pg_temp.row(1, 'ep905', '2.0.4-20261114.2044', 'OFFER_NOT_PARSED', 'no_minutes', :card, 7) as after_id \gset
select pg_temp.expect_pr((select stage = 'FRAME_INCOMPLETE' and reason_code = 'no_minutes.profile_read'
    from public.offer_telemetry_events where event_id = :'after_id'), 'a miss of a card the profile read is no miss');

-- The miss first, the profile's read after (the same upload): the miss is reclassified then.
select pg_temp.row(2, 'ep905', '2.0.3-20261111.1324', 'OFFER_NOT_PARSED', 'no_minutes', :card, 5) as before_id \gset
select pg_temp.expect_pr((select stage = 'OFFER_NOT_PARSED' from public.offer_telemetry_events where event_id = :'before_id'),
    'no live profile read on that phone yet: still a miss');
select pg_temp.row(2, 'ep905', '2.0.3-20261111.1324', 'ACCEPT_LEARNED', 'pf:live:jeeny_24_1_no_minutes', null, 1);
select pg_temp.expect_pr((select stage = 'FRAME_INCOMPLETE' from public.offer_telemetry_events where event_id = :'before_id'),
    'the profile read that followed reclassifies it');

-- What stays a miss: another screen, another policy with no profile read, a build with the reader fixed.
select pg_temp.row(1, 'ep905', '2.0.4-20261114.2044', 'OFFER_NOT_PARSED', 'no_minutes', 'p=0,m=0,a=1,aw=9,as=1,t=0,n=63', 2) as no_fare \gset
select pg_temp.row(1, 'ep904', '2.0.4-20261114.2044', 'OFFER_NOT_PARSED', 'no_minutes', :card, 2) as other_tag \gset
select pg_temp.row(1, 'ep905', '2.0.5-20261125.1200', 'OFFER_NOT_PARSED', 'no_minutes', :card, 2) as fixed_build \gset
select pg_temp.row(1, 'ep905', '2.0.4-20261114.2044', 'OFFER_NOT_PARSED', 'no_price', :card, 2) as no_price \gset
select pg_temp.expect_pr((select count(*) = 4 from public.offer_telemetry_events
    where event_id in (:'no_fare', :'other_tag', :'fixed_build', :'no_price') and stage = 'OFFER_NOT_PARSED'),
    'a card without its fare, a policy whose profile never read, a fixed build and another miss stay misses');

-- What every reading statistic counts as misses (OFFER_NOT_PARSED): the eight real ones, not the twelve read frames.
select pg_temp.expect_pr((select sum(event_count) filter (where stage = 'OFFER_NOT_PARSED') = 8
                             and sum(event_count) filter (where stage = 'FRAME_INCOMPLETE') = 12
    from public.offer_telemetry_events where correlation_id = 'b8b8b8b8b8b8b8b8'), 'eight misses stay, twelve read frames do not count');

delete from public.offer_telemetry_events where correlation_id = 'b8b8b8b8b8b8b8b8';
