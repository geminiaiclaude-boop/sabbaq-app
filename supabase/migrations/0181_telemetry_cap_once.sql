-- Gemini 279 #46 (audit 16 4.9): the hourly cap per driver and stage was a BEFORE INSERT FOR EACH ROW trigger that ran
-- its own SUM over offer_telemetry_events for every capped row, up to 50 per upload. Production, 2026-12-01: the
-- telemetry upload is the server's heaviest call (110,365 calls, 17 ms on average, 4.9 s at most). Now the upload counts
-- what each capped stage used in the hour once, in one grouped query under the batch's one lock, and trims the batch in
-- order before its one insert; the trigger steps aside for rows that come through it (sabbaq.telemetry_capped) and
-- still caps any other writer row by row. The caps are 0139's: 300 an hour for the tap stages, 3000 for decisions and
-- new offers (OFFER_DETECTED counts its new_offer rows only).

create or replace function private.telemetry_cap_of(p_stage text, p_reason text) returns integer
language sql immutable set search_path = '' as $$
    select case when p_stage in ('CLICK_RESULT', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT', 'ACCEPT_DISPATCHED') then 300
                when p_stage = 'REJECTED' or (p_stage = 'OFFER_DETECTED' and p_reason = 'new_offer') then 3000 end
$$;
revoke all on function private.telemetry_cap_of(text, text) from public, anon, authenticated;

create or replace function public.ingest_offer_telemetry(p_events jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_count integer;
    v_recent integer;
    v_room integer;
    c_hourly_limit constant integer := 3000;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if jsonb_typeof(p_events) <> 'array' or jsonb_array_length(p_events) < 1 or jsonb_array_length(p_events) > 50 then raise exception 'invalid_telemetry_batch' using errcode = '22023'; end if;
    if octet_length(p_events::text) > 200000 then raise exception 'telemetry_batch_too_large' using errcode = '22023'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) or private.account_blocked(v_uid) then
        return jsonb_build_object('accepted', 0, 'received', jsonb_array_length(p_events), 'rate_limited', false);
    end if;
    -- One account's batches one at a time (audit 06 M-08): parallel batches read the same count and all passed it.
    perform pg_advisory_xact_lock(hashtext('telemetry:' || v_uid::text));
    perform set_config('sabbaq.telemetry_locked', v_uid::text, true);
    -- The rows below are capped here, together: the per-row trigger steps aside for them.
    perform set_config('sabbaq.telemetry_capped', v_uid::text, true);
    select count(*) into v_recent from public.offer_telemetry_events
        where ingested_by = v_uid and received_at > now() - interval '1 hour';
    -- A count outside the table's own range refuses the whole batch before the cap is counted, as the table's check did
    -- (security review of 0181: a negative count left out of the insert still lowered the running sum before it).
    if exists (select 1 from jsonb_array_elements(p_events) x
               where coalesce((x->>'eventCount')::integer, 1) not between 1 and 1000000) then
        raise exception 'invalid_telemetry_event' using errcode = '22023';
    end if;
    v_room := greatest(c_hourly_limit - v_recent, 0);
    if v_room = 0 then
        return jsonb_build_object('accepted', 0, 'received', jsonb_array_length(p_events), 'rate_limited', true);
    end if;
    with batch as (
        select x, n from jsonb_array_elements(p_events) with ordinality b(x, n) order by n limit v_room
    ), parsed as (
        select n, (x->>'eventId')::uuid event_id, to_timestamp((x->>'occurredAtEpochMs')::bigint / 1000.0) occurred_at,
               x->>'correlationId' correlation_id, x->>'appId' app_id, x->>'appVersion' app_version,
               (x->>'androidApi')::integer android_api, x->>'provider' provider, x->>'stage' stage,
               nullif(x->>'reasonCode', '') reason_code, (x->>'decisionScore')::integer decision_score,
               (x->>'latencyMs')::bigint latency_ms, x->>'latencyBucket' latency_bucket, x->>'configVersion' config_version,
               x->>'profileVersion' profile_version, x->>'installCohort' install_cohort,
               coalesce((x->>'eventCount')::integer, 1) event_count, nullif(x->>'detail', '') detail,
               nullif(x->>'targetAppVersion', '') target_app_version
        from batch
    ), keyed as (
        select p.*, private.telemetry_cap_of(p.stage, p.reason_code) cap,
               case when p.stage = 'OFFER_DETECTED' then 'OFFER_DETECTED:new_offer' else p.stage end cap_key
        from parsed p
    ), used as (
        -- What each capped stage used in the last hour, one grouped read (it was one SUM per row).
        select case when e.stage = 'OFFER_DETECTED' then 'OFFER_DETECTED:new_offer' else e.stage::text end cap_key, sum(e.event_count) used
        from public.offer_telemetry_events e
        where e.ingested_by = v_uid and e.received_at > now() - interval '1 hour'
          and e.stage::text in (select distinct k.stage from keyed k where k.cap is not null)
          and (e.stage <> 'OFFER_DETECTED' or e.reason_code = 'new_offer')
        group by 1
    ), trimmed as (
        select k.*, case when k.cap is null then k.event_count
                         else least(k.event_count, greatest(k.cap - coalesce(u.used, 0)
                              - (sum(k.event_count) over (partition by k.cap_key order by k.n) - k.event_count), 0)) end allowed
        from keyed k left join used u on u.cap_key = k.cap_key
    )
    insert into public.offer_telemetry_events(event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, decision_score, latency_ms, latency_bucket, config_version, profile_version, install_cohort, event_count, detail, target_app_version, ingested_by)
    select event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, decision_score, latency_ms, latency_bucket,
           config_version, profile_version, install_cohort, allowed, detail, target_app_version, v_uid
    from trimmed where allowed > 0 order by n
    on conflict (event_id) do nothing;
    get diagnostics v_count = row_count;
    return jsonb_build_object('accepted', v_count, 'received', jsonb_array_length(p_events), 'rate_limited', v_room < jsonb_array_length(p_events));
exception when invalid_text_representation or numeric_value_out_of_range or check_violation or not_null_violation then
    raise exception 'invalid_telemetry_event' using errcode = '22023';
end $$;
revoke all on function public.ingest_offer_telemetry(jsonb) from public, anon;
grant execute on function public.ingest_offer_telemetry(jsonb) to authenticated;

create or replace function private.telemetry_hourly_cap() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_at timestamptz := coalesce(new.received_at, now()); v_cap integer; v_used bigint;
begin
    if new.ingested_by is null then return new; end if;
    -- Capped already, with the whole batch, by ingest_offer_telemetry (0181).
    if current_setting('sabbaq.telemetry_capped', true) = new.ingested_by::text then return new; end if;
    v_cap := private.telemetry_cap_of(new.stage::text, new.reason_code);
    if v_cap is null then return new; end if;
    if current_setting('sabbaq.telemetry_locked', true) is distinct from new.ingested_by::text then
        perform pg_advisory_xact_lock(hashtext('telemetry_cap:' || new.ingested_by::text));
    end if;
    select coalesce(sum(e.event_count), 0) into v_used from public.offer_telemetry_events e
    where e.ingested_by = new.ingested_by and e.stage = new.stage
      and e.received_at > v_at - interval '1 hour' and e.received_at <= v_at
      and (new.stage <> 'OFFER_DETECTED' or e.reason_code = 'new_offer');
    if v_used >= v_cap then return null; end if;
    new.event_count := least(new.event_count, v_cap - v_used);
    return new;
end $$;
revoke all on function private.telemetry_hourly_cap() from public, anon, authenticated;
