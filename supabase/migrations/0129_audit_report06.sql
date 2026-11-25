-- 0129: Gemini audit report 06 (the server's SQL and Edge functions).

-- H-02: a blocked account's access token lives up to an hour after its sessions are deleted (0043). Its telemetry is
-- not stored (it skewed the fleet's numbers) and it gets no inbox; an account with no driver row stores nothing either.
-- The answer is a normal one with nothing accepted, so the phone drops the batch instead of retrying it.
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
    select count(*) into v_recent from public.offer_telemetry_events
        where ingested_by = v_uid and received_at > now() - interval '1 hour';
    v_room := greatest(c_hourly_limit - v_recent, 0);
    if v_room = 0 then
        return jsonb_build_object('accepted', 0, 'received', jsonb_array_length(p_events), 'rate_limited', true);
    end if;
    insert into public.offer_telemetry_events(event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage, reason_code, decision_score, latency_ms, latency_bucket, config_version, profile_version, install_cohort, event_count, detail, target_app_version, ingested_by)
    select (x->>'eventId')::uuid, to_timestamp((x->>'occurredAtEpochMs')::bigint / 1000.0), x->>'correlationId', x->>'appId', x->>'appVersion', (x->>'androidApi')::integer, x->>'provider', x->>'stage', nullif(x->>'reasonCode',''), (x->>'decisionScore')::integer, (x->>'latencyMs')::bigint, x->>'latencyBucket', x->>'configVersion', x->>'profileVersion', x->>'installCohort',
        coalesce((x->>'eventCount')::integer, 1), nullif(x->>'detail',''), nullif(x->>'targetAppVersion',''), v_uid
    from (select x from jsonb_array_elements(p_events) x limit v_room) batch
    on conflict (event_id) do nothing;
    get diagnostics v_count = row_count;
    return jsonb_build_object('accepted', v_count, 'received', jsonb_array_length(p_events), 'rate_limited', v_room < jsonb_array_length(p_events));
exception when invalid_text_representation or numeric_value_out_of_range or check_violation or not_null_violation then
    raise exception 'invalid_telemetry_event' using errcode = '22023';
end $$;
revoke all on function public.ingest_offer_telemetry(jsonb) from public, anon;
grant execute on function public.ingest_offer_telemetry(jsonb) to authenticated;

create or replace function public.my_notifications(p_limit integer default 50) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_since timestamptz; result jsonb;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return '[]'::jsonb; end if;
    select created_at into v_since from public.drivers where id = v_uid;
    if v_since is null then return '[]'::jsonb; end if;
    select coalesce(jsonb_agg(jsonb_build_object(
            'id', n.id, 'title', n.title, 'body', n.body, 'kind', n.kind, 'action', n.action,
            'created_at', n.created_at, 'read', r.notification_id is not null) order by n.created_at desc), '[]'::jsonb)
    into result
    from (select * from public.driver_notifications
          where (driver_id = v_uid or (driver_id is null and created_at >= v_since - interval '1 day'))
            and (expires_at is null or expires_at > now())
            and created_at > now() - interval '90 days'
          order by created_at desc
          limit least(greatest(coalesce(p_limit, 50), 1), 100)) n
    left join public.driver_notification_reads r on r.notification_id = n.id and r.driver_id = v_uid;
    return result;
end $$;
revoke all on function public.my_notifications(integer) from public, anon;
grant execute on function public.my_notifications(integer) to authenticated;

create or replace function public.mark_notifications_read(p_ids uuid[]) returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_count integer;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if p_ids is null or cardinality(p_ids) = 0 then return 0; end if;
    if cardinality(p_ids) > 200 then raise exception 'too_many_ids' using errcode = '22023'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) or private.account_blocked(v_uid) then return 0; end if;
    insert into public.driver_notification_reads (driver_id, notification_id)
    select v_uid, n.id from public.driver_notifications n
    where n.id = any (p_ids) and (n.driver_id = v_uid or n.driver_id is null)
    on conflict do nothing;
    get diagnostics v_count = row_count;
    return v_count;
end $$;
revoke all on function public.mark_notifications_read(uuid[]) from public, anon;
grant execute on function public.mark_notifications_read(uuid[]) to authenticated;

-- H-03: a new password ends the account's other sessions on every path. The reset by the administration's code
-- (phone_access_decide, run by the Edge function with no session of the account) changed the password and left a
-- session someone else held alive; with no session of its own in the request, every session goes, and the sign-in
-- that follows makes the new one. change_my_password keeps the caller's session as before (0126).
create or replace function private.phone_password_changed() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform private.end_other_sessions(new.user_id);
    -- No session of the caller's (the Edge function's service key): its refresh tokens go too, whatever their session.
    if (nullif(current_setting('request.jwt.claims', true), '')::jsonb ->> 'session_id') is null and to_regclass('auth.refresh_tokens') is not null then
        execute 'delete from auth.refresh_tokens where user_id::text = $1' using new.user_id::text;
    end if;
    return new;
end $$;
revoke all on function private.phone_password_changed() from public, anon, authenticated;
drop trigger if exists phone_password_changed on private.phone_accounts;
create trigger phone_password_changed after update of password_hash on private.phone_accounts
    for each row when (old.password_hash is distinct from new.password_hash)
    execute function private.phone_password_changed();

-- H-04: the caller's row is locked before its wrong-code count is read (parallel guesses all read the same count),
-- both rows are locked in one order before they are compared, and a chain of referrals that comes back to the caller
-- is refused, at any length (only a pair was before).
create or replace function public.claim_referral_code(p_code text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_code text := upper(btrim(coalesce(p_code, '')));
    v_me public.drivers;
    v_referrer public.drivers;
    v_referrer_id uuid;
    v_settings record;
    v_same text;
    v_hop uuid;
    v_depth int := 0;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'code', 'invalid_code'); end if;
    perform 1 from public.drivers where id = v_uid for update;
    if not found then raise exception 'unregistered' using errcode = '42501'; end if;
    -- Wrong codes count like wrong activation codes (redeem_failures_per_hour): guessing a code names its owner.
    delete from private.referral_claim_failures where at < now() - interval '1 hour';
    if (select count(*) from private.referral_claim_failures where account_id = v_uid) >= public.config_int('redeem_failures_per_hour') then
        return jsonb_build_object('ok', false, 'code', 'too_many_attempts');
    end if;
    if v_code !~ '^[A-Z0-9-]{4,20}$' then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    select * into v_settings from private.referral_settings();
    if not v_settings.enabled then return jsonb_build_object('ok', false, 'code', 'referrals_paused'); end if;

    select id into v_referrer_id from public.drivers where referral_code = v_code;
    if v_referrer_id is null then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    if v_referrer_id = v_uid then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
    -- Both rows, lowest id first: two drivers claiming each other at once wait for one another instead of both passing.
    perform 1 from public.drivers where id in (v_uid, v_referrer_id) order by id for update;
    select * into v_me from public.drivers where id = v_uid;
    select * into v_referrer from public.drivers where id = v_referrer_id;
    if v_me.referred_by is not null then return jsonb_build_object('ok', false, 'code', 'already_claimed'); end if;
    if v_me.has_ever_paid then return jsonb_build_object('ok', false, 'code', 'already_paid'); end if;
    if now() > v_me.created_at + make_interval(days => v_settings.claim_window_days) then
        return jsonb_build_object('ok', false, 'code', 'claim_window_expired');
    end if;
    if v_referrer.status in ('banned', 'rejected') or private.account_blocked(v_referrer.id) or v_referrer.referral_code is distinct from v_code then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    -- The referrer's own chain upwards: reaching the caller is a loop (A → B → C → A is one reward circle).
    v_hop := v_referrer.referred_by;
    while v_hop is not null and v_depth < 1000 loop
        if v_hop = v_me.id then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
        select referred_by into v_hop from public.drivers where id = v_hop;
        v_depth := v_depth + 1;
    end loop;
    v_same := private.referral_same_person(v_me.id, v_referrer.id);
    if v_same = 'same_phone' then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
    if v_same = 'same_device' then return jsonb_build_object('ok', false, 'code', 'same_device'); end if;

    update public.drivers set referred_by = v_referrer.id, referred_at = now() where id = v_me.id;
    insert into public.referral_claims (referred_id, referrer_id) values (v_me.id, v_referrer.id)
    on conflict (referred_id) do nothing;
    insert into public.audit_log (actor, action, target, detail)
    values (v_me.id, 'referral_claimed', v_referrer.id::text, jsonb_build_object('code', v_code));
    return jsonb_build_object('ok', true, 'status', 'awaiting_first_payment', 'referrer_name', v_referrer.full_name);
end;
$$;
revoke all on function public.claim_referral_code(text) from public, anon;
grant execute on function public.claim_referral_code(text) to authenticated;

-- H-05: a shared point needs a second person, not a second account on the same phone (the referral rule of who is
-- the same person: phone, device, hardware fingerprint), and a point the phones shared is not kept against the
-- phones: when a larger group of independent votes agrees on another place, the shared point moves there. Paid or
-- hand-written answers are never touched.
create or replace function public.geocode_contribute(p_text text, p_lat double precision, p_lng double precision,
                                                     p_near_lat double precision, p_near_lng double precision) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_key text := private.geocode_fold(p_text);
    v_lat double precision;
    v_lng double precision;
    v_cell text;
    v_agree double precision := private.geocode_share_setting('geocode_share_agree_m', 250);
    v_other record;
    v_mid_lat double precision;
    v_mid_lng double precision;
    v_existing public.geocode_cache;
    v_new_votes int;
    v_old_votes int;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'not_eligible'); end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        return jsonb_build_object('ok', false, 'error', 'not_eligible');
    end if;
    if private.geocode_share_setting('geocode_share', 1) = 0 then return jsonb_build_object('ok', false, 'error', 'disabled'); end if;
    if p_text is null or char_length(btrim(p_text)) not between 1 and 300 or char_length(coalesce(v_key, '')) not between 1 and 200
       or p_lat is null or p_lng is null or p_near_lat is null or p_near_lng is null
       or p_lat not between -90 and 90 or p_lng not between -180 and 180
       or p_near_lat not between -90 and 90 or p_near_lng not between -180 and 180
       or abs(p_lat - p_near_lat) > 1 or abs(p_lng - p_near_lng) > 1 then
        return jsonb_build_object('ok', false, 'error', 'invalid');
    end if;
    if (select count(*) from private.geocode_contributions c where c.driver_id = v_uid and c.created_at >= current_date)
       >= private.geocode_share_setting('geocode_share_daily_cap', 300) then
        return jsonb_build_object('ok', false, 'error', 'cap');
    end if;
    v_lat := round(p_near_lat * 2) / 2.0;
    v_lng := round(p_near_lng * 2) / 2.0;
    v_cell := v_key || '@' || v_lat || ',' || v_lng;
    insert into private.geocode_contributions (key, driver_id, lat, lng)
    values (v_cell, v_uid, p_lat, p_lng)
    on conflict (key, driver_id) do update set lat = excluded.lat, lng = excluded.lng, created_at = now();
    -- Another person's phone that placed the same address within the agreement distance.
    select c.lat, c.lng into v_other from private.geocode_contributions c
    where c.key = v_cell and c.driver_id <> v_uid
      and private.referral_same_person(v_uid, c.driver_id) is null
      and sqrt(power((c.lat - p_lat) * 110540.0, 2) + power((c.lng - p_lng) * 111320.0 * cos(radians(p_lat)), 2)) <= v_agree
    order by c.created_at desc limit 1;
    if not found then return jsonb_build_object('ok', true, 'shared', false); end if;
    v_mid_lat := (p_lat + v_other.lat) / 2;
    v_mid_lng := (p_lng + v_other.lng) / 2;
    select * into v_existing from public.geocode_cache where key = v_cell for update;
    if not found then
        insert into public.geocode_cache (key, points, source)
        values (v_cell, jsonb_build_array(jsonb_build_object('lat', v_mid_lat, 'lng', v_mid_lng)), 'phones')
        on conflict (key) do nothing;
        return jsonb_build_object('ok', true, 'shared', true);
    end if;
    if v_existing.source <> 'phones' or jsonb_array_length(v_existing.points) <> 1 then
        return jsonb_build_object('ok', true, 'shared', false);
    end if;
    -- The votes near each place; the place more people agree on is the shared one.
    -- People, not accounts: a vote counts only if no earlier voter of the same group is the same person.
    with near as (
        select c.driver_id, c.created_at from private.geocode_contributions c where c.key = v_cell
          and sqrt(power((c.lat - v_mid_lat) * 110540.0, 2) + power((c.lng - v_mid_lng) * 111320.0 * cos(radians(v_mid_lat)), 2)) <= v_agree)
    select count(*) into v_new_votes from near n
    where not exists (select 1 from near m where (m.created_at, m.driver_id) < (n.created_at, n.driver_id)
                      and private.referral_same_person(m.driver_id, n.driver_id) is not null);
    with near as (
        select c.driver_id, c.created_at from private.geocode_contributions c where c.key = v_cell
          and sqrt(power((c.lat - (v_existing.points -> 0 ->> 'lat')::double precision) * 110540.0, 2)
                 + power((c.lng - (v_existing.points -> 0 ->> 'lng')::double precision) * 111320.0
                         * cos(radians((v_existing.points -> 0 ->> 'lat')::double precision)), 2)) <= v_agree)
    select count(*) into v_old_votes from near n
    where not exists (select 1 from near m where (m.created_at, m.driver_id) < (n.created_at, n.driver_id)
                      and private.referral_same_person(m.driver_id, n.driver_id) is not null);
    if v_new_votes > v_old_votes then
        update public.geocode_cache set points = jsonb_build_array(jsonb_build_object('lat', v_mid_lat, 'lng', v_mid_lng)),
                                        created_at = now()
        where key = v_cell;
    end if;
    return jsonb_build_object('ok', true, 'shared', true);
end $$;
revoke all on function public.geocode_contribute(text, double precision, double precision, double precision, double precision) from public, anon;
grant execute on function public.geocode_contribute(text, double precision, double precision, double precision, double precision) to authenticated;

-- H-07: positive days never go to a blocked or refused account (they extended it and paid its referrer, as the
-- transfer review already refuses, 0125), and a limited administrator does not extend their own account.
create or replace function public.admin_grant_days(p_driver uuid, p_days integer) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_days is null or p_days not between -3660 and 3660 or p_days = 0 then
        raise exception 'bad_days' using errcode = '22023';
    end if;
    if p_days > 0 and p_driver = auth.uid() and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'self_grant' using errcode = '22023';
    end if;
    if p_days > 0 and (private.account_blocked(p_driver)
                       or exists (select 1 from public.drivers where id = p_driver and status in ('banned', 'rejected'))) then
        raise exception 'driver_blocked' using errcode = '22023';
    end if;
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), case when p_days > 0 then coalesce(trial_until, now()) else now() end) + make_interval(days => p_days),
        status = case when p_days > 0 and status = 'pending' then 'active'::public.driver_status else status end
    where id = p_driver;
    if not found then
        raise exception 'no_driver' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'grant_days', p_driver::text, jsonb_build_object('days', p_days));
end $$;
revoke all on function public.admin_grant_days(uuid, integer) from public, anon;
grant execute on function public.admin_grant_days(uuid, integer) to authenticated;

-- 0128's receipts deletion for «payments»: only a file no request names at all (a rejected request's photo is still
-- its record), the same rule as the support files' policy beside it.
do $$
begin
    if exists (select 1 from information_schema.tables where table_schema = 'storage' and table_name = 'objects') then
        drop policy if exists receipts_role_delete on storage.objects;
        create policy receipts_role_delete on storage.objects for delete to authenticated
            using (bucket_id = 'receipts' and public.admin_role() = 'payments'
                   and not exists (select 1 from public.payment_requests r where r.receipt_path = name));
    end if;
end $$;

-- M-01: every writer of engine_policies takes the lock the guard, the autoheal job and the timing tuner hold (they
-- raced the administration's rollout, promotion and rollback, and autoheal_submit, into unique violations or a decision
-- read from a policy that had just changed); and a rollback brings back only a policy that was once approved: a shadow
-- profile the autoheal job retired never was (promoted_at null), and it became the fleet's active policy.
create or replace function private.engine_policy_end(p_version integer, p_reason text, p_actor uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare p public.engine_policies; v_prev integer;
begin
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    select * into p from public.engine_policies where version = p_version for update;
    if not found or p.status not in ('pilot', 'rollout', 'active') then return jsonb_build_object('ok', false, 'error', 'not_live'); end if;
    update public.engine_policies set status = 'rolled_back', ended_at = now(), end_reason = left(p_reason, 300) where version = p_version;
    if p.status = 'active' then
        select version into v_prev from public.engine_policies where status = 'retired' and promoted_at is not null order by promoted_at desc, version desc limit 1;
        if v_prev is not null then
            update public.engine_policies set status = 'active', ended_at = null, end_reason = null where version = v_prev;
        end if;
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (p_actor, 'engine_policy_rollback', p_version::text, jsonb_build_object('reason', left(p_reason, 300), 'restored', v_prev));
    perform private.engine_policy_announce();
    return jsonb_build_object('ok', true, 'restored', v_prev);
end $$;

create or replace function public.admin_engine_policy_rollout(p_version integer, p_pilot uuid[], p_pct integer,
    p_min_app_code integer default null, p_allow_drop boolean default false)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare p public.engine_policies; v_pilot uuid[] := coalesce(p_pilot, '{}'); v_dropped text[];
begin
    perform public.require_admin();
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    if p_pct is null or p_pct not between 0 and 100 or cardinality(v_pilot) > 200
       or (p_min_app_code is not null and p_min_app_code <= 0) then
        return jsonb_build_object('ok', false, 'error', 'bad_rollout');
    end if;
    if p_pct = 0 and cardinality(v_pilot) = 0 then return jsonb_build_object('ok', false, 'error', 'nobody'); end if;
    if exists (select 1 from unnest(v_pilot) d where not exists (select 1 from public.drivers where id = d)) then
        return jsonb_build_object('ok', false, 'error', 'unknown_driver');
    end if;
    select * into p from public.engine_policies where version = p_version for update;
    if not found or p.status not in ('draft', 'pilot', 'rollout') then return jsonb_build_object('ok', false, 'error', 'not_rollable'); end if;
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout') and version <> p_version) then
        return jsonb_build_object('ok', false, 'error', 'other_candidate');
    end if;
    v_dropped := private.engine_policy_dropped((select body from public.engine_policies where status = 'active'), p.body);
    if cardinality(v_dropped) > 0 and not (p.drops_ack or coalesce(p_allow_drop, false)) then
        return jsonb_build_object('ok', false, 'error', 'drops_live', 'dropped', to_jsonb(v_dropped));
    end if;
    update public.engine_policies
    set status = case when p_pct > 0 then 'rollout' else 'pilot' end, rollout_pct = p_pct, pilot_drivers = v_pilot,
        min_app_code = p_min_app_code, rollout_at = coalesce(rollout_at, now()),
        drops_ack = drops_ack or (cardinality(v_dropped) > 0 and coalesce(p_allow_drop, false))
    where version = p_version;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'engine_policy_rollout', p_version::text,
            jsonb_build_object('pct', p_pct, 'pilot', cardinality(v_pilot), 'min_app_code', p_min_app_code)
            || case when cardinality(v_dropped) > 0 then jsonb_build_object('dropped', to_jsonb(v_dropped)) else '{}'::jsonb end);
    perform private.engine_policy_announce();
    return jsonb_build_object('ok', true);
end $$;

create or replace function public.admin_engine_policy_promote(p_version integer, p_allow_drop boolean default false) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare p public.engine_policies; v_dropped text[];
begin
    perform public.require_admin();
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    select * into p from public.engine_policies where version = p_version and status in ('pilot', 'rollout') for update;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_candidate'); end if;
    v_dropped := private.engine_policy_dropped((select body from public.engine_policies where status = 'active'), p.body);
    if cardinality(v_dropped) > 0 and not (p.drops_ack or coalesce(p_allow_drop, false)) then
        return jsonb_build_object('ok', false, 'error', 'drops_live', 'dropped', to_jsonb(v_dropped));
    end if;
    update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || p_version
    where status = 'active';
    update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100,
        drops_ack = drops_ack or cardinality(v_dropped) > 0
    where version = p_version;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'engine_policy_promote', p_version::text,
            case when cardinality(v_dropped) > 0 then jsonb_build_object('dropped', to_jsonb(v_dropped)) else '{}'::jsonb end);
    perform private.engine_policy_announce();
    return jsonb_build_object('ok', true);
end $$;

create or replace function public.autoheal_submit(p_secret text, p_provider text, p_version text, p_profile jsonb, p_model text default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_id text := private.autoheal_id(p_provider, p_version);
    a public.engine_policies;
    v_base jsonb; v_profiles jsonb; v_body jsonb; v_errors text[]; v_version integer;
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    if p_provider not in ('jeeny', 'bolt', 'petra') or coalesce(p_version, '') !~ '^[0-9]{1,4}(\.[0-9]{1,5}){0,3}$' then
        return jsonb_build_object('ok', false, 'error', 'bad_target');
    end if;
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout')) then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', 'candidate_busy');
        return jsonb_build_object('ok', false, 'error', 'candidate_busy');
    end if;
    if jsonb_typeof(p_profile) <> 'object' then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', 'not_an_object');
        return jsonb_build_object('ok', false, 'error', 'not_an_object');
    end if;
    -- The engine's own id, app and version, and shadow: the model decides how the screen is read, never how it is published.
    p_profile := p_profile || jsonb_build_object('id', v_id, 'app', p_provider, 'mode', 'shadow',
        'versions', jsonb_build_object('from', p_version, 'to', p_version));
    select * into a from public.engine_policies where status = 'active';
    v_base := coalesce(a.body, '{}'::jsonb);
    v_profiles := coalesce((select jsonb_agg(x) from jsonb_array_elements(coalesce(v_base -> 'profiles', '[]'::jsonb)) x where x ->> 'id' <> v_id), '[]'::jsonb)
        || jsonb_build_array(p_profile);
    v_body := v_base || jsonb_build_object('schema', greatest(coalesce((v_base ->> 'schema')::int, 1), 5), 'profiles', v_profiles);
    v_errors := private.profile_errors(p_profile) || private.engine_policy_errors(v_body);
    if cardinality(v_errors) > 0 then
        insert into private.autoheal_log (provider, version, stage, detail) values (p_provider, p_version, 'invalid', left(array_to_string(v_errors, ', '), 500));
        return jsonb_build_object('ok', false, 'error', 'invalid', 'errors', to_jsonb(v_errors));
    end if;
    insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
    values (v_body, left('autoheal:' || p_provider || ':' || p_version || coalesce(' · ' || p_model, ''), 300), 'rollout', 100, now(), a.min_app_code)
    returning version into v_version;
    insert into private.autoheal_log (provider, version, stage, policy, detail) values (p_provider, p_version, 'shadow', v_version, p_model);
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_autoheal', v_version::text, jsonb_build_object('provider', p_provider, 'version', p_version, 'stage', 'shadow'));
    perform private.engine_policy_announce();
    perform private.autoheal_notify('المحرك يعالج نسخة تطبيق رحلات جديدة',
        format('ظهرت مشكلة قبول في %s %s، فكتب المحرك ملف شاشة لها (%s) ويجرّبه الآن في الظل على الجوالات دون أن ينقر به. لا يلزمك شيء.', p_provider, p_version, v_id));
    return jsonb_build_object('ok', true, 'policy', v_version, 'profile', v_id);
end $$;

-- M-02: the Places path gets the two fixes the geocoding path already has: an answer that is not JSON is a failed
-- call, not a database error, and the monthly cap is checked again under the cap's lock near its limit.
create or replace function private.places_fetch(p_lat double precision, p_lng double precision, p_radius integer,
                                                p_key text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_status integer; v_body text; v_lang text; v_any boolean := false; v_out jsonb := '[]'::jsonb; v_seen text[] := '{}';
        r jsonb; v_name text;
begin
    if not exists (select 1 from pg_extension where extname = 'http') then return null; end if;
    foreach v_lang in array array['ar', 'en'] loop
        begin
            execute 'select extensions.http_set_curlopt(''CURLOPT_TIMEOUT_MS'', ''6000'')';
            execute 'select status, content from extensions.http((''POST'', $1, array[extensions.http_header(''X-Goog-Api-Key'', $2), '
                 || 'extensions.http_header(''X-Goog-FieldMask'', ''places.displayName,places.location'')], ''application/json'', $3)::extensions.http_request)'
               into v_status, v_body
              using 'https://places.googleapis.com/v1/places:searchNearby', p_key,
                    jsonb_build_object('languageCode', v_lang, 'maxResultCount', 20, 'rankPreference', 'DISTANCE',
                        'locationRestriction', jsonb_build_object('circle', jsonb_build_object(
                            'center', jsonb_build_object('latitude', p_lat, 'longitude', p_lng), 'radius', p_radius)))::text;
        exception when others then
            continue;
        end;
        if v_status is distinct from 200 then continue; end if;
        -- A 200 that is not the JSON asked for (a portal's page, a cut answer), or a place without both coordinates, is
        -- skipped like a failed call (audit 06 M-02; geocode_fetch got the same in 0125).
        begin
            for r in select x from jsonb_array_elements(coalesce(v_body::jsonb -> 'places', '[]'::jsonb)) x limit 20 loop
                v_name := btrim(coalesce(r -> 'displayName' ->> 'text', ''));
                if v_name = '' or r -> 'location' -> 'latitude' is null or r -> 'location' -> 'longitude' is null
                   or lower(v_name) = any (v_seen) then continue; end if;
                v_seen := v_seen || lower(v_name);
                v_out := v_out || jsonb_build_array(jsonb_build_object('name', left(v_name, 120),
                    'lat', (r -> 'location' ->> 'latitude')::double precision,
                    'lng', (r -> 'location' ->> 'longitude')::double precision));
            end loop;
            v_any := true;
        exception when others then
            continue;
        end;
    end loop;
    if not v_any then return null; end if;
    return jsonb_build_object('places', v_out);
end;
$$;

create or replace function public.zone_places(p_lat double precision, p_lng double precision, p_radius integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_settings private.geocode_settings;
    v_today integer;
    v_month integer;
    v_cell text;
    v_places jsonb;
    v_result jsonb;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'not_eligible' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) then raise exception 'unregistered' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        raise exception 'not_eligible' using errcode = '42501';
    end if;
    if p_lat is null or p_lng is null or p_lat not between -90 and 90 or p_lng not between -180 and 180
       or p_radius is null or p_radius not between 250 and 1500 then
        raise exception 'invalid_point' using errcode = '22023';
    end if;

    select * into v_settings from private.geocode_settings where id;
    if v_settings.id is null or not v_settings.enabled or not v_settings.places_enabled
       or coalesce(v_settings.google_api_key, '') = '' then
        return jsonb_build_object('status', 'unavailable', 'reason', 'disabled');
    end if;
    insert into private.geocode_usage (driver_id, day, lookups) values (v_uid, current_date, 1)
    on conflict (driver_id, day) do update set lookups = private.geocode_usage.lookups + 1
    returning lookups into v_today;
    if v_today > v_settings.driver_daily_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'driver_cap');
    end if;

    -- About 110 m cells: neighbouring drivers warming the same zone share one answer.
    v_cell := format('%s,%s,%s', round(p_lat::numeric, 3), round(p_lng::numeric, 3), p_radius);
    select places into v_places from private.places_cells where cell = v_cell and created_at > now() - interval '30 days';
    if found then return jsonb_build_object('status', 'resolved', 'places', v_places); end if;

    select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    -- Near the cap the count is taken again under geocode_resolve's lock, so two calls at once cannot both pass it.
    if v_month >= v_settings.monthly_cap - 100 then
        perform pg_advisory_xact_lock(hashtext('geocode_cap'));
        select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    end if;
    if v_month + 2 > v_settings.monthly_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'monthly_cap');
    end if;
    update private.geocode_usage set calls = calls + 2 where driver_id = v_uid and day = current_date;

    v_result := private.places_fetch(p_lat, p_lng, p_radius, v_settings.google_api_key);
    if v_result is null then return jsonb_build_object('status', 'unavailable', 'reason', 'fetch_failed'); end if;
    insert into private.places_cells (cell, places) values (v_cell, v_result -> 'places')
    on conflict (cell) do update set places = excluded.places, created_at = now();
    return jsonb_build_object('status', 'resolved', 'places', v_result -> 'places');
end;
$$;

-- M-03: the home page's figures follow the role, and a blocked account is not promoted.
create or replace function public.admin_home() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_month timestamptz := date_trunc('month', now() at time zone 'Asia/Riyadh') at time zone 'Asia/Riyadh';
    v_today timestamptz := date_trunc('day', now() at time zone 'Asia/Riyadh') at time zone 'Asia/Riyadh';
    v_role text;
    v_money boolean;
    v_support boolean;
begin
    perform public.require_admin();
    -- Each role's home shows its own work: support sees no money, payments no support inbox or learning (0124).
    v_role := coalesce(public.admin_role(), 'full');
    v_money := v_role in ('full', 'payments');
    v_support := v_role in ('full', 'support');
    return (
        with rows as materialized (select * from private.admin_driver_rows())
        select jsonb_build_object(
            'drivers', (select count(*) from rows),
            'new_7d', (select count(*) from rows where created_at > now() - interval '7 days'),
            'new_today', (select count(*) from rows where created_at >= v_today),
            'new_24h', (select count(*) from rows where created_at > now() - interval '24 hours'),
            'monitoring', (select count(*) from rows where live = 'monitoring'),
            'online', (select count(*) from rows where live in ('monitoring', 'online')),
            'trial', (select count(*) from rows where plan = 'trial'),
            'subscribed', (select count(*) from rows where plan = 'subscribed'),
            'expired', (select count(*) from rows where plan = 'expired'),
            'banned', (select count(*) from rows where status = 'banned'),
            'expiring_3d', (select count(*) from rows where plan in ('subscribed', 'trial')
                and greatest(coalesce(pro_until, '-infinity'), coalesce(trial_until, '-infinity')) <= now() + interval '3 days'),
            'pending_payments', case when v_money then (select count(*) from public.payment_requests where status = 'pending') else 0 end,
            'support_unread', case when v_support then (select coalesce(sum(admin_unread), 0) from public.support_threads) else 0 end,
            'support_open', case when v_support then (select count(*) from public.support_threads where admin_unread > 0) else 0 end,
            'learning_waiting', case when v_role = 'full' then (select count(*) from public.lexicon_proposals where status = 'awaiting_approval') else 0 end,
            'month_approved', case when v_money then (select count(*) from public.payment_requests where status = 'approved' and reviewed_at >= v_month) else 0 end,
            'month_revenue', case when v_money then coalesce((select jsonb_object_agg(currency, total) from (
                select currency, sum(amount_minor) as total from public.payment_requests
                where status = 'approved' and reviewed_at >= v_month group by currency) s), '{}'::jsonb) else '{}'::jsonb end,
            'month_codes', case when v_money then (select count(*) from public.activation_codes where redeemed_at >= v_month) else 0 end)
    );
end $$;

create or replace function public.admin_add_admin(p_identity text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_id text := btrim(coalesce(p_identity, '')); v_phone text; v_ids uuid[]; v_user uuid; v_email text; v_found_phone text;
begin
    perform public.require_admin();
    if char_length(v_id) not between 5 and 120 then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    if position('@' in v_id) = 0 then
        v_phone := regexp_replace(v_id, '[^0-9]', '', 'g');
        if v_phone like '00%' then v_phone := substr(v_phone, 3); end if;
        if v_phone ~ '^05[0-9]{8}$' then v_phone := '966' || substr(v_phone, 2); end if;
        if v_phone !~ '^(966|962)[0-9]{8,9}$' then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    end if;
    select array_agg(distinct x.id) into v_ids from (
        select u.id from auth.users u
        where u.last_sign_in_at is not null
          and case when v_phone is null then lower(u.email) = lower(v_id)
                   else regexp_replace(coalesce(u.phone, ''), '[^0-9]', '', 'g') = v_phone end
        union
        select u.id from private.phone_accounts pa join auth.users u on u.id = pa.user_id
        where v_phone is not null and u.last_sign_in_at is not null and pa.phone = '+' || v_phone) x;
    if v_ids is null then return jsonb_build_object('ok', false, 'error', 'no_account'); end if;
    if cardinality(v_ids) > 1 then return jsonb_build_object('ok', false, 'error', 'ambiguous'); end if;
    v_user := v_ids[1];
    if exists (select 1 from public.admins where user_id = v_user) then return jsonb_build_object('ok', false, 'error', 'already_admin'); end if;
    -- A blocked or refused account is never made an administrator (it was, with the full role by default).
    if private.account_blocked(v_user) or exists (select 1 from public.drivers where id = v_user and status in ('banned', 'rejected')) then
        return jsonb_build_object('ok', false, 'error', 'blocked_account');
    end if;
    select u.email, coalesce(u.phone, pa.phone) into v_email, v_found_phone
    from auth.users u left join private.phone_accounts pa on pa.user_id = u.id where u.id = v_user;
    insert into public.admins (user_id) values (v_user);
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'add_admin', v_user::text, jsonb_build_object('identity', coalesce(v_email, v_found_phone)));
    return jsonb_build_object('ok', true, 'user_id', v_user, 'email', v_email, 'phone', v_found_phone);
end $$;

-- M-05: the policy's screen profiles are checked by the same rules as an autoheal profile.
create or replace function private.engine_policy_errors(p_body jsonb) returns text[]
language plpgsql immutable set search_path = pg_catalog, public as $$
declare
    s jsonb := private.engine_policy_spec();
    e text[] := '{}';
    k text; v jsonb; kind text; part text; item jsonb; n numeric; v_schema int := 1;
begin
    if p_body is null or jsonb_typeof(p_body) <> 'object' then return array['body']; end if;
    if octet_length(p_body::text) > 60000 then return array['too_large']; end if;
    for k in select jsonb_object_keys(p_body) loop
        if k not in ('schema', 'lists', 'timing', 'switches', 'reading', 'tap', 'profiles', 'zones', 'decision', 'code') then e := e || ('unknown:' || k); end if;
    end loop;
    if p_body ? 'schema' then
        if p_body -> 'schema' not in ('1'::jsonb, '2'::jsonb, '3'::jsonb, '4'::jsonb, '5'::jsonb, '6'::jsonb, '7'::jsonb, '8'::jsonb, '9'::jsonb, '10'::jsonb, '11'::jsonb, '12'::jsonb) then e := e || 'schema'::text; v_schema := null;
        else v_schema := (p_body ->> 'schema')::int; end if;
    end if;
    if v_schema in (1, 2) and jsonb_typeof(p_body -> 'switches') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'switches') x
        where x in (select jsonb_array_elements_text(s -> 'schema3_switches'))) then
        e := e || 'schema'::text;
    end if;
    if v_schema in (1, 2, 3) and exists (
        select 1 from unnest(array['lists', 'timing', 'switches']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema4_keys')))) then
        e := e || 'schema'::text;
    end if;
    -- Phones of schema 4 and below refuse "tap" and "profiles": a policy using them is schema 5.
    if v_schema in (1, 2, 3, 4) and (p_body ? 'tap' or p_body ? 'profiles' or p_body ? 'zones') then e := e || 'schema_needs_5'::text; end if;
    -- Phones of schema 5 and below refuse "decision": a policy using it is schema 6.
    if v_schema in (1, 2, 3, 4, 5) and (p_body ? 'decision' or exists (
        select 1 from unnest(array['lists', 'timing']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema6_keys')))))
    then e := e || 'schema_needs_6'::text; end if;
    -- Phones of schema 6 and below refuse the semantic tap cap: a policy using it is schema 7.
    if v_schema in (1, 2, 3, 4, 5, 6) and jsonb_typeof(p_body -> 'timing') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'timing') x where x in (select jsonb_array_elements_text(s -> 'schema7_keys')))
    then e := e || 'schema_needs_7'::text; end if;
    -- Phones of schema 7 and below refuse the place wait, the two rules and the street lists: a policy using one is schema 8.
    if v_schema in (1, 2, 3, 4, 5, 6, 7) and exists (
        select 1 from unnest(array['decision', 'lists']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema8_keys'))))
    then e := e || 'schema_needs_8'::text; end if;
    -- Phones of schema 8 and below refuse turbo's condition rule: a policy using it is schema 9.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8) and jsonb_typeof(p_body -> 'decision') = 'object' and exists (
        select 1 from jsonb_object_keys(p_body -> 'decision') x where x in (select jsonb_array_elements_text(s -> 'schema9_keys')))
    then e := e || 'schema_needs_9'::text; end if;
    -- Phones of schema 9 and below refuse "code": a policy carrying an engine package is schema 10.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9) and p_body ? 'code' then e := e || 'schema_needs_10'::text; end if;
    -- Phones of schema 10 and below refuse the notification path's switch and wait: a policy using one is schema 11.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9, 10) and exists (
        select 1 from unnest(array['timing', 'switches']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema11_keys'))))
    then e := e || 'schema_needs_11'::text; end if;
    -- Phones of schema 11 and below refuse the needless-wait rule: a policy using it is schema 12.
    if v_schema in (1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11) and exists (
        select 1 from unnest(array['decision', 'timing']) sect
        where jsonb_typeof(p_body -> sect) = 'object'
          and exists (select 1 from jsonb_object_keys(p_body -> sect) x where x in (select jsonb_array_elements_text(s -> 'schema12_keys'))))
    then e := e || 'schema_needs_12'::text; end if;
    -- The engine package: exactly its six keys, an https .js link, a SHA-256, a base64 signature (EnginePolicy.parseCode).
    if p_body ? 'code' then
        v := p_body -> 'code';
        if jsonb_typeof(v) <> 'object' then e := e || 'code'::text;
        elsif (select array_agg(x order by x) from jsonb_object_keys(v) x) <> array['api', 'mode', 'sha256', 'sig', 'url', 'version'] then e := e || 'code:keys'::text;
        else
            if jsonb_typeof(v -> 'version') <> 'number' or (v ->> 'version') !~ '^[0-9]+$'
               or (v ->> 'version')::numeric not between (s #>> '{code,version,0}')::numeric and (s #>> '{code,version,1}')::numeric then e := e || 'code:version'::text; end if;
            if jsonb_typeof(v -> 'api') <> 'number' or (v ->> 'api') !~ '^[0-9]+$'
               or (v ->> 'api')::numeric not between (s #>> '{code,api,0}')::numeric and (s #>> '{code,api,1}')::numeric then e := e || 'code:api'::text; end if;
            if jsonb_typeof(v -> 'url') <> 'string' or length(v ->> 'url') > (s #>> '{code,max_url}')::int or (v ->> 'url') !~ '^https://\S+\.js$' then e := e || 'code:url'::text; end if;
            if jsonb_typeof(v -> 'sha256') <> 'string' or (v ->> 'sha256') !~ '^[0-9a-f]{64}$' then e := e || 'code:sha256'::text; end if;
            if jsonb_typeof(v -> 'sig') <> 'string' or length(v ->> 'sig') > (s #>> '{code,max_sig}')::int or (v ->> 'sig') !~ '^[A-Za-z0-9+/]+={0,2}$' then e := e || 'code:sig'::text; end if;
            if jsonb_typeof(v -> 'mode') <> 'string' or not ((s -> 'code' -> 'modes') ? (v ->> 'mode')) then e := e || 'code:mode'::text; end if;
        end if;
    end if;
    -- A policy using a schema-2 part must say so, so that it is never served to older phones.
    if v_schema = 1 and (p_body ? 'reading' or (jsonb_typeof(p_body -> 'lists') = 'object' and exists (
            select 1 from jsonb_object_keys(p_body -> 'lists') x
            where x in (select jsonb_array_elements_text(s -> 'schema2_lists')))))
    then e := e || 'schema_needs_2'::text; end if;

    if p_body ? 'lists' then
        if jsonb_typeof(p_body -> 'lists') <> 'object' then e := e || 'lists'::text;
        else for k, v in select * from jsonb_each(p_body -> 'lists') loop
            kind := s -> 'lists' ->> k;
            if kind is null then e := e || ('unknown_list:' || k); continue; end if;
            if jsonb_typeof(v) <> 'object' or exists (select 1 from jsonb_object_keys(v) x where x not in ('add', 'remove')) then
                e := e || ('list:' || k); continue;
            end if;
            foreach part in array array['add', 'remove'] loop
                if not v ? part or v -> part = 'null'::jsonb then continue; end if;
                if jsonb_typeof(v -> part) <> 'array' or jsonb_array_length(v -> part) > (s ->> 'max_entries')::int then
                    e := e || ('list:' || k); continue;
                end if;
                for item in select * from jsonb_array_elements(v -> part) loop
                    if jsonb_typeof(item) <> 'string'
                       or (kind = 'id' and (item #>> '{}') !~ '^[A-Za-z0-9_]{1,64}$')
                       or (kind = 'package' and (char_length(item #>> '{}') not between 3 and 100
                            or (item #>> '{}') !~ '^[A-Za-z][A-Za-z0-9_]*([.][A-Za-z][A-Za-z0-9_]*)+$'
                            -- Only the ride app's own name: never another app (EnginePolicy.packageOk).
                            or lower(item #>> '{}') ~ '^(app[.]sabbaq|android|com[.]android|com[.]google|com[.]samsung|com[.]miui|com[.]huawei)([.]|$)'
                            or not exists (select 1 from jsonb_array_elements_text(s -> 'package_vendors' -> k) w
                                           where lower(item #>> '{}') ~ ('(^|[.])' || w))))
                       or (kind = 'word' and (char_length(btrim(item #>> '{}')) = 0
                            or char_length(btrim(item #>> '{}')) > (s ->> 'max_word')::int
                            or (item #>> '{}') ~ '[[:cntrl:]]')) then
                        e := e || ('entry:' || k); exit;
                    end if;
                end loop;
            end loop;
        end loop; end if;
    end if;

    if p_body ? 'timing' then
        if jsonb_typeof(p_body -> 'timing') <> 'object' then e := e || 'timing'::text;
        else for k, v in select * from jsonb_each(p_body -> 'timing') loop
            if k = 'reread_delays_ms' then
                if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'reread' ->> 2)::int
                   or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'number'
                              or (x #>> '{}')::numeric <> trunc((x #>> '{}')::numeric)
                              or (x #>> '{}')::numeric not between (s -> 'reread' ->> 0)::numeric and (s -> 'reread' ->> 1)::numeric) then
                    e := e || 'timing:reread_delays_ms'::text;
                end if;
            elsif s -> 'timing' ? k then
                if jsonb_typeof(v) <> 'number' then e := e || ('timing:' || k); continue; end if;
                n := (v #>> '{}')::numeric;
                if n <> trunc(n) or n not between (s -> 'timing' -> k ->> 0)::numeric and (s -> 'timing' -> k ->> 1)::numeric then
                    e := e || ('timing:' || k);
                end if;
            else e := e || ('unknown_timing:' || k);
            end if;
        end loop; end if;
    end if;

    if p_body ? 'switches' then
        if jsonb_typeof(p_body -> 'switches') <> 'object' then e := e || 'switches'::text;
        else for k, v in select * from jsonb_each(p_body -> 'switches') loop
            if not (s -> 'switches') ? k then e := e || ('unknown_switch:' || k);
            elsif jsonb_typeof(v) <> 'boolean' then e := e || ('switch:' || k);
            end if;
        end loop; end if;
    end if;

    if p_body ? 'reading' then
        if jsonb_typeof(p_body -> 'reading') <> 'object' then e := e || 'reading'::text;
        else
            for k in select jsonb_object_keys(p_body -> 'reading') loop
                if k not in ('jeeny_missing_minutes', 'unknown_time', 'jeeny_time_phrases') then e := e || ('unknown_reading:' || k); end if;
            end loop;
            v := p_body -> 'reading' -> 'jeeny_missing_minutes';
            if v is not null and not (
                 v in ('"skip"'::jsonb, '"unknown"'::jsonb)
                 or (jsonb_typeof(v) = 'number' and (v #>> '{}') ~ '^[0-9]+$' and (v #>> '{}')::numeric <= (s -> 'reading' ->> 'max_fixed_minutes')::numeric))
            then e := e || 'reading:jeeny_missing_minutes'::text; end if;
            v := p_body -> 'reading' -> 'unknown_time';
            if v is not null and v not in ('"pass"'::jsonb, '"fail"'::jsonb) then e := e || 'reading:unknown_time'::text; end if;
            v := p_body -> 'reading' -> 'jeeny_time_phrases';
            if v is not null and (jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'reading' ->> 'max_phrases')::int
                 or exists (select 1 from jsonb_array_elements(v) x where
                      jsonb_typeof(x) <> 'object'
                      or exists (select 1 from jsonb_object_keys(x) y where y not in ('text', 'minutes'))
                      or jsonb_typeof(x -> 'text') is distinct from 'string'
                      or char_length(btrim(x ->> 'text')) not between 1 and (s ->> 'max_word')::int
                      or (x ->> 'text') ~ '[[:cntrl:]]'
                      or jsonb_typeof(x -> 'minutes') is distinct from 'number'
                      or (x ->> 'minutes') !~ '^[0-9]+$'
                      or (x ->> 'minutes')::numeric > (s -> 'reading' ->> 'max_phrase_minutes')::numeric))
            then e := e || 'reading:jeeny_time_phrases'::text; end if;
        end if;
    end if;

    if p_body ? 'tap' then
        if jsonb_typeof(p_body -> 'tap') <> 'object' then e := e || 'tap'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'tap') loop
                if k = 'climb_hops' then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'tap' -> 'climb_hops' ->> 0)::numeric and (s -> 'tap' -> 'climb_hops' ->> 1)::numeric
                    then e := e || 'tap:climb_hops'::text; end if;
                elsif k = 'max_target_share' then
                    if jsonb_typeof(v) <> 'number'
                       or (v #>> '{}')::numeric not between (s -> 'tap' -> 'max_target_share' ->> 0)::numeric and (s -> 'tap' -> 'max_target_share' ->> 1)::numeric
                    then e := e || 'tap:max_target_share'::text; end if;
                elsif k = 'methods' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) = 0 or jsonb_array_length(v) > 3
                       or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'string'
                                  or not (s -> 'tap' -> 'methods') ? (x #>> '{}'))
                       or (select count(distinct x #>> '{}') from jsonb_array_elements(v) x) <> jsonb_array_length(v)
                    then e := e || 'tap:methods'::text; end if;
                else e := e || ('unknown_tap:' || k);
                end if;
            end loop;
        end if;
    end if;

    if p_body ? 'zones' then
        if jsonb_typeof(p_body -> 'zones') <> 'object' then e := e || 'zones'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'zones') loop
                if k = 'geocode_order' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) = 0
                       or exists (select 1 from jsonb_array_elements(v) x where jsonb_typeof(x) <> 'string' or not (s -> 'zones' -> 'geocode_order') ? (x #>> '{}'))
                       or (select count(distinct x #>> '{}') from jsonb_array_elements(v) x) <> jsonb_array_length(v)
                    then e := e || 'zones:geocode_order'::text; end if;
                elsif (s -> 'zones') ? k then
                    if jsonb_typeof(v) <> 'number'
                       or (k in ('verdict_ttl_ms', 'corridor_every_ms') and (v #>> '{}') !~ '^[0-9]+$')
                       or (v #>> '{}')::numeric not between (s -> 'zones' -> k ->> 0)::numeric and (s -> 'zones' -> k ->> 1)::numeric
                    then e := e || ('zones:' || k); end if;
                else e := e || ('unknown_zones:' || k);
                end if;
            end loop;
        end if;
    end if;

    -- Profiles: the envelope here (count, keys, app, mode, kind, ids, sizes); every phone checks each selector
    -- and refuses the whole policy on any fault, keeping the one it had (docs/REMOTE_ENGINE_V5.md).
    if p_body ? 'profiles' then
        if jsonb_typeof(p_body -> 'profiles') <> 'array' or jsonb_array_length(p_body -> 'profiles') > (s -> 'profiles' ->> 'max')::int then
            e := e || 'profiles'::text;
        else
            for item in select * from jsonb_array_elements(p_body -> 'profiles') loop
                if jsonb_typeof(item) <> 'object'
                   or exists (select 1 from jsonb_object_keys(item) x where not (s -> 'profiles' -> 'keys') ? x)
                   or coalesce(item ->> 'id', '') !~ '^[a-z0-9_]{1,32}$'
                   or not (s -> 'profiles' -> 'apps') ? coalesce(item ->> 'app', '')
                   or (item ? 'mode' and not (s -> 'profiles' -> 'modes') ? coalesce(item ->> 'mode', ''))
                   or (item ? 'kind' and not (s -> 'profiles' -> 'kinds') ? coalesce(item ->> 'kind', ''))
                   or jsonb_typeof(item -> 'when') is distinct from 'array'
                   or jsonb_array_length(item -> 'when') not between 1 and (s -> 'profiles' ->> 'max_selectors')::int
                   or (coalesce(item ->> 'kind', 'offer') = 'offer' and coalesce(item ->> 'mode', 'shadow') <> 'block'
                       and jsonb_typeof(item -> 'accept') is distinct from 'object')
                then e := e || ('profile:' || coalesce(item ->> 'id', '?'));
                -- Its selectors, regions, ranges and steps by the phone's own rules (0125 A8-02 made profile_errors match
                -- ScreenProfiles.parse; only autoheal_submit used it, so a profile every phone refuses was saved here).
                elsif cardinality(private.profile_errors(item)) > 0 then e := e || ('profile:' || coalesce(item ->> 'id', '?'));
                end if;
            end loop;
            if (select count(distinct x ->> 'id') from jsonb_array_elements(p_body -> 'profiles') x) <> jsonb_array_length(p_body -> 'profiles') then
                e := e || 'profiles:duplicate_id'::text;
            end if;
        end if;
    end if;
    if p_body ? 'decision' then
        if jsonb_typeof(p_body -> 'decision') <> 'object' then e := e || 'decision'::text;
        else
            for k, v in select * from jsonb_each(p_body -> 'decision') loop
                if k in ('destination_hold_ms', 'zone_hold_ms') then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'decision' -> k ->> 0)::numeric
                                                       and (s -> 'decision' -> k ->> 1)::numeric
                    then e := e || ('decision:' || k); end if;
                elsif k in ('max_holds', 'clock_tamper_hours', 'zone_holds') then
                    if jsonb_typeof(v) <> 'number' or (v #>> '{}') !~ '^[0-9]+$'
                       or (v #>> '{}')::numeric not between (s -> 'decision' -> k ->> 0)::numeric and (s -> 'decision' -> k ->> 1)::numeric
                    then e := e || ('decision:' || k); end if;
                elsif (s -> 'decision' -> 'flags') ? k then
                    if jsonb_typeof(v) <> 'boolean' then e := e || ('decision:' || k); end if;
                elsif k = 'place_terms' then
                    if jsonb_typeof(v) <> 'array' or jsonb_array_length(v) > (s -> 'decision' -> 'place_terms' ->> 'max_groups')::int
                       or exists (select 1 from jsonb_array_elements(v) g where
                            jsonb_typeof(g) <> 'array'
                            or jsonb_array_length(g) not between (s -> 'decision' -> 'place_terms' -> 'group' ->> 0)::int
                                                             and (s -> 'decision' -> 'place_terms' -> 'group' ->> 1)::int
                            or exists (select 1 from jsonb_array_elements(g) w where
                                 jsonb_typeof(w) <> 'string'
                                 or char_length(btrim(w #>> '{}')) not between (s -> 'decision' -> 'place_terms' -> 'word' ->> 0)::int
                                                                         and (s -> 'decision' -> 'place_terms' -> 'word' ->> 1)::int
                                 or (w #>> '{}') ~ '[[:cntrl:]]'))
                    then e := e || 'decision:place_terms'::text; end if;
                else e := e || ('unknown_decision:' || k);
                end if;
            end loop;
        end if;
    end if;
    -- Every key a schema added, wherever it is (a section, a list, a timing, a switch, a decision flag), asks for that
    -- schema at least: one rule over the spec's schemaN_keys lists, so a key added to its list is never served to older
    -- phones even if its schema's own check above forgets it (0112). Duplicates of the checks above are dropped.
    for kind in select jsonb_object_keys(s) loop
        if kind !~ '^schema[0-9]+_(keys|lists|switches)$' then continue; end if;
        n := substring(kind from '^schema([0-9]+)_')::int;
        if v_schema is not null and v_schema < n and exists (
            select 1 from jsonb_array_elements_text(s -> kind) want
            where p_body ? want
               or exists (select 1 from unnest(array['lists', 'timing', 'switches', 'decision', 'reading']) sect
                          where jsonb_typeof(p_body -> sect) = 'object' and (p_body -> sect) ? want))
           and not (('schema_needs_' || n) = any (e)) and not ('schema' = any (e)) then
            e := e || ('schema_needs_' || n);
        end if;
    end loop;
    return e;
end $$;

-- M-06: a view or a tap is recorded only for an announcement shown to this account.
create or replace function public.announcement_seen(p_id bigint, p_clicked boolean default false) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_plan text;
begin
    if v_uid is null or private.account_blocked(v_uid) then return; end if;
    -- Only an announcement this account could be shown: started, and for everyone, its plan or this driver. A view
    -- that arrives just after the end or a stop still counts (the phone records it as it shows it).
    select private.plan_state(d.trial_until, d.pro_until) into v_plan from public.drivers d where d.id = v_uid;
    if not exists (select 1 from public.announcements a where a.id = p_id and a.starts_at <= now()
                   and (a.audience = 'all' or a.audience = coalesce(v_plan, 'none') or (a.audience = 'driver' and a.driver_id = v_uid))) then
        return;
    end if;
    insert into public.announcement_views (announcement_id, user_id, clicked_at)
    values (p_id, v_uid, case when coalesce(p_clicked, false) then now() end)
    on conflict (announcement_id, user_id) do update
        set clicked_at = coalesce(public.announcement_views.clicked_at, excluded.clicked_at);
end $$;

-- M-07: the administration names a driver's country by the app's own rule (private.driver_country).
create or replace function public.admin_driver_detail(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    d public.drivers%rowtype;
    v_row record;
    v_email text;
begin
    perform public.require_admin();
    select * into d from public.drivers where id = p_driver;
    if not found then raise exception 'driver_not_found' using errcode = 'P0002'; end if;
    select * into v_row from private.admin_driver_rows() r where r.id = p_driver;
    select u.email into v_email from auth.users u where u.id = p_driver;

    return jsonb_build_object(
        'account', jsonb_build_object(
            'id', d.id, 'full_name', d.full_name, 'phone', d.phone, 'email', v_email,
            'status', d.status, 'note', d.note, 'created_at', d.created_at,
            'device_id', d.device_id, 'device_bound_at', d.device_bound_at,
            'referral_code', d.referral_code, 'max_active_zones', d.max_active_zones,
            -- The country the app itself uses (0066): the phone number, else the network the phone reported, else SA. A
            -- driver signed in with Google in Jordan showed as Saudi here (audit 06 M-07).
            'country', private.driver_country(d.id),
            'country_source', case when regexp_replace(coalesce(d.phone, ''), '[^0-9]', '', 'g') <> '' then 'phone'
                when exists (select 1 from public.offer_telemetry_events e where e.ingested_by = d.id and e.stage = 'DEVICE_INFO'
                             and e.reason_code = 'region' and e.detail ~ '(^|,)cc=(sa|jo)(,|$)') then 'network'
                else 'default' end,
            -- A number registered without a code (0060): unverified until the administration confirms it.
            'phone_account', (select jsonb_build_object('phone', pa.phone, 'verified_at', pa.verified_at, 'created_at', pa.created_at,
                                                       'last_login_at', pa.last_login_at, 'reset_until', case when pa.reset_until > now() then pa.reset_until end)
                              from private.phone_accounts pa where pa.user_id = d.id)),
        'plan', jsonb_build_object(
            'state', v_row.plan, 'trial_until', d.trial_until, 'pro_until', d.pro_until,
            'codes', coalesce((select jsonb_agg(jsonb_build_object('code', c.code, 'days', c.days, 'batch', c.batch, 'redeemed_at', c.redeemed_at)
                                                order by c.redeemed_at desc)
                               from public.activation_codes c where c.redeemed_by = d.id), '[]'::jsonb)),
        'live', jsonb_build_object(
            'state', v_row.live, 'heartbeat_at', v_row.heartbeat_at, 'issue', v_row.issue,
            'last_seen', v_row.last_seen, 'licence_check_at', d.last_seen_at,
            'version_code', d.app_version, 'version_name', v_row.version_name,
            'flags', (select e.detail from public.offer_telemetry_events e
                      where e.ingested_by = d.id and e.stage = 'HEARTBEAT' and e.detail ~ '(^|,)act=[01](,|$)' order by e.received_at desc limit 1),
            -- Only the device report itself (periodic, it carries mf=): conditions, setup, ride apps and region are other DEVICE_INFO reasons.
            'device', (select e.detail from public.offer_telemetry_events e
                       where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and (e.reason_code = 'periodic' or e.detail like '%mf=%')
                       order by e.received_at desc limit 1),
            -- Where the driver works and how their zones stand (RegionReport), and which ride apps the phone has (RideAppsReport).
            'region', (select jsonb_build_object('detail', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                       where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'region'
                       order by e.received_at desc limit 1),
            'ride_apps', (select jsonb_build_object('detail', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                          where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'ride_apps'
                          order by e.received_at desc limit 1),
            -- Which of the driver's conditions are on, flags only (ConditionFlags), so a rejection is explained without asking.
            'conditions', (select jsonb_build_object('flags', e.detail, 'at', e.received_at) from public.offer_telemetry_events e
                           where e.ingested_by = d.id and e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
                           order by e.received_at desc limit 1),
            'android_api', (select e.android_api from public.offer_telemetry_events e
                            where e.ingested_by = d.id order by e.received_at desc limit 1),
            'ride_app_version', (select e.target_app_version from public.offer_telemetry_events e
                                 where e.ingested_by = d.id and e.target_app_version is not null order by e.received_at desc limit 1)),
        'activity', jsonb_build_object(
            'day', private.driver_activity(d.id, interval '24 hours'),
            'week', private.driver_activity(d.id, interval '7 days'),
            -- A current app appends the side, distance and fare source to the reason ("failed_price.p-lo-25-cur"):
            -- the reasons list groups by the plain reason, the insight keeps the detail for the verdict.
            'reject_reasons', coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'count', total) order by total desc)
                                        from (select split_part(reason_code, '.', 1) reason, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '7 days'
                                                and reason_code is not null
                                              group by 1 order by sum(event_count) desc limit 5) r), '[]'::jsonb),
            -- The same reasons over the last 24 hours, beside the week (owner, 2026-11-08).
            'reject_reasons_day', coalesce((select jsonb_agg(jsonb_build_object('reason', reason, 'count', total) order by total desc)
                                        from (select split_part(reason_code, '.', 1) reason, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '24 hours'
                                                and reason_code is not null
                                              group by 1 order by sum(event_count) desc limit 5) r), '[]'::jsonb),
            'reject_insight', coalesce((select jsonb_agg(jsonb_build_object('reason', reason_code, 'count', total) order by total desc)
                                        from (select reason_code, sum(event_count) total from public.offer_telemetry_events
                                              where ingested_by = d.id and stage = 'REJECTED' and received_at >= now() - interval '7 days'
                                                and reason_code like 'failed\_%.%'
                                              group by 1 order by 2 desc limit 40) r), '[]'::jsonb)),
        'referrals', jsonb_build_object(
            'referred_by', (select jsonb_build_object('id', r.id, 'full_name', r.full_name) from public.drivers r where r.id = d.referred_by),
            'invited', (select count(*) from public.referral_claims where referrer_id = d.id),
            'rewarded', (select count(*) from public.referral_claims where referrer_id = d.id and status = 'rewarded')),
        'support', (select jsonb_build_object('status', t.status, 'admin_unread', t.admin_unread, 'last_message_at', t.last_message_at,
                                              'messages', (select count(*) from public.support_messages m where m.driver_id = t.driver_id))
                    from public.support_threads t where t.driver_id = d.id),
        'notifications_30d', (select count(*) from public.driver_notifications n
                              where n.driver_id = d.id and n.created_at >= now() - interval '30 days'));
end $$;

create or replace function public.admin_driver_zone_limit(p_driver uuid) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_own int; v_country text;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    select max_active_zones, private.driver_country(id) into v_own, v_country from public.drivers where id = p_driver;
    if not found then raise exception 'driver_not_found' using errcode = 'P0002'; end if;
    return jsonb_build_object('own', v_own, 'default', (private.zone_policy_row() ->> 'default_max_zones')::int, 'country', v_country);
end $$;

-- M-08: four counts and reads taken under their lock.
create or replace function public.report_login_failure(
    p_stage text, p_code text, p_http int, p_provider_code text default null, p_detail text default null,
    p_support_id text default null, p_app_version text default null, p_maker text default null, p_sdk int default null
) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_detail text;
    v_headers json;
    v_ip text;
    v_source text;
begin
    if p_stage is null or p_stage not in ('google', 'otp_request', 'otp_verify', 'phone_access') then return; end if;
    if p_code is null or p_code !~ '^[A-Za-z0-9_-]{2,48}$' then return; end if;
    if p_http is null or p_http < 0 or p_http > 599 then return; end if;
    if p_provider_code is not null and p_provider_code !~ '^[a-z0-9_]{1,48}$' then p_provider_code := null; end if;
    if p_support_id is not null and p_support_id !~ '^[a-f0-9]{16,64}$' then p_support_id := null; end if;
    if p_app_version is not null and p_app_version !~ '^[A-Za-z0-9._-]{1,32}$' then p_app_version := null; end if;
    if p_maker is not null and p_maker !~ '^[a-z0-9 ._-]{1,24}$' then p_maker := null; end if;
    if p_sdk is not null and (p_sdk < 1 or p_sdk > 99) then p_sdk := null; end if;
    -- Cut first (audit A7-02): an anonymous caller's megabytes never reach the four patterns below.
    v_detail := left(coalesce(p_detail, ''), 400);
    v_detail := regexp_replace(v_detail, '[[:cntrl:]]', ' ', 'g');
    v_detail := regexp_replace(v_detail, '[0-9+]{6,}', '#', 'g');
    v_detail := regexp_replace(v_detail, '(https?://|www\.)[^[:space:]]*', '[link]', 'gi');
    v_detail := regexp_replace(v_detail, '[^[:space:]]+\.(com|net|org|io|me|sa|co|app|dev|info)(/[^[:space:]]*)?', '[link]', 'gi');
    v_detail := nullif(left(v_detail, 200), '');

    begin
        v_headers := nullif(current_setting('request.headers', true), '')::json;
    exception when others then v_headers := null;
    end;
    -- cf-connecting-ip is overwritten by Cloudflare in front of Supabase; without it, the last X-Forwarded-For hop
    -- (appended by the proxy), never the first one, which the caller writes.
    v_ip := coalesce(nullif(trim(v_headers ->> 'cf-connecting-ip'), ''),
        (regexp_split_to_array(coalesce(v_headers ->> 'x-forwarded-for', ''), '\s*,\s*'))[
            array_length(regexp_split_to_array(coalesce(v_headers ->> 'x-forwarded-for', ''), '\s*,\s*'), 1)], '');
    v_source := left(encode(sha256(convert_to(trim(v_ip) || '|' || current_date::text || '|' || (select salt from private.login_report_salt), 'UTF8')), 'hex'), 16);

    -- One sender stays at 20 a day. The shared bounds no longer refuse the newest report (audit A7-02: fifteen addresses
    -- filled a cause's 300 and hid every real failure for a day): the report goes in and the oldest beyond each bound
    -- goes out, so what the panel shows is always the newest; the bounds still hold the table's size.
    -- Counted under the lock: parallel reports read the same count and all passed the 20 (audit 06 M-08).
    perform pg_advisory_xact_lock(hashtext('login_failures'));
    if (select count(*) from private.login_failures where source = v_source and at > now() - interval '1 day') >= 20 then return; end if;
    insert into private.login_failures (stage, code, http, provider_code, detail, support_id, app_version, maker, sdk, source)
    values (p_stage, p_code, p_http, p_provider_code, v_detail, p_support_id, p_app_version, p_maker, p_sdk, v_source);
    -- The bounds are kept by private.login_failures_trim every 15 minutes, not by each anonymous call under the lock
    -- (audit 06 F-03: four sorted deletes per report).
end;
$$;

-- 0125's bounds, run by the clock: older than 30 days goes, and of the last day the newest 300 per cause, 1000 per step
-- and 3000 in all stay (newest by time, then by id).
create or replace function private.login_failures_trim() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform pg_advisory_xact_lock(hashtext('login_failures'));
    delete from private.login_failures where at < now() - interval '30 days';
    delete from private.login_failures where ctid in (select ctid from (select ctid, row_number() over (
        partition by stage, code order by at desc, id desc) n from private.login_failures where at > now() - interval '1 day') x where n > 300);
    delete from private.login_failures where ctid in (select ctid from (select ctid, row_number() over (
        partition by stage order by at desc, id desc) n from private.login_failures where at > now() - interval '1 day') x where n > 1000);
    delete from private.login_failures where ctid in (select ctid from private.login_failures
        where at > now() - interval '1 day' order by at desc, id desc offset 3000);
end $$;
revoke all on function private.login_failures_trim() from public, anon, authenticated;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'login_failures_trim';
        perform cron.schedule('login_failures_trim', '*/15 * * * *', 'select private.login_failures_trim()');
    end if;
end $$;

create or replace function public.ingest_screen_sample(p_sample jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_nodes jsonb := p_sample -> 'nodes';
    c_daily_cap constant integer := 20;
    v_ok boolean;
    v_id bigint;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('stored', false, 'reason', 'blocked'); end if;
    if jsonb_typeof(p_sample) <> 'object' or octet_length(p_sample::text) > 170000
       or coalesce(jsonb_typeof(p_sample -> 'capped'), 'boolean') <> 'boolean' then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    if jsonb_typeof(v_nodes) = 'array' and jsonb_array_length(v_nodes) > 0
       and not exists (select 1 from jsonb_array_elements(v_nodes) n
                       where jsonb_typeof(n) = 'object' and btrim(coalesce(n ->> 't', '')) <> '') then
        return jsonb_build_object('stored', false, 'reason', 'empty');
    end if;
    -- One account's samples one at a time: parallel uploads read the same count and passed the daily cap.
    perform pg_advisory_xact_lock(hashtext('screen_samples:' || v_uid::text));
    if (select count(*) from public.screen_samples where ingested_by = v_uid and day = (now() at time zone 'utc')::date) >= c_daily_cap then
        return jsonb_build_object('stored', false, 'reason', 'daily_cap');
    end if;
    select bool_and(
               jsonb_typeof(n) = 'object'
               and (n - array['c','v','b','k','e','t','d','p']) = '{}'::jsonb
               -- The parent's index (audit A1-22): a whole number, -1 for the root.
               and (n -> 'p' is null or (jsonb_typeof(n -> 'p') = 'number' and (n ->> 'p') ~ '^-?[0-9]{1,4}$' and (n ->> 'p')::int between -1 and 4000))
               and coalesce(n ->> 'c', '') ~ '^[A-Za-z0-9.]{0,40}$'
               and coalesce(n ->> 'v', '') ~ '^[a-z0-9_]{0,64}$'
               and (n -> 'b' is null or (jsonb_typeof(n -> 'b') = 'array' and jsonb_array_length(n -> 'b') = 4
                    and not exists (select 1 from jsonb_array_elements(n -> 'b') e
                                    where jsonb_typeof(e) <> 'number' or e::text !~ '^-?[0-9]{1,6}$')))
               and coalesce(jsonb_typeof(n -> 'k'), 'boolean') = 'boolean'
               and coalesce(jsonb_typeof(n -> 'e'), 'boolean') = 'boolean'
               and (n -> 'd' is null or (jsonb_typeof(n -> 'd') = 'number' and (n ->> 'd')::numeric between 0 and 200))
               and coalesce(jsonb_typeof(n -> 't'), 'string') = 'string'
               and private.screen_text_ok(n ->> 't'))
      into v_ok
      from jsonb_array_elements(case when jsonb_typeof(v_nodes) = 'array' then v_nodes else '[]'::jsonb end) n;
    if not coalesce(v_ok, false) then raise exception 'invalid_sample' using errcode = '22023'; end if;
    if p_sample ->> 'reason' in ('no_directions', 'trip_mode_stuck')
       and exists (select 1 from jsonb_array_elements(v_nodes) n where length(n ->> 't') > 40) then
        raise exception 'invalid_sample' using errcode = '22023';
    end if;
    insert into public.screen_samples (ingested_by, provider, target_app_version, app_version, reason, signature, nodes, capped)
    values (v_uid, p_sample ->> 'provider', nullif(p_sample ->> 'target_app_version', ''), p_sample ->> 'app_version',
            p_sample ->> 'reason', p_sample ->> 'signature', v_nodes, coalesce((p_sample ->> 'capped')::boolean, false))
    on conflict do nothing
    returning id into v_id;
    return jsonb_build_object('stored', v_id is not null, 'reason', case when v_id is null then 'duplicate' end);
exception when check_violation or not_null_violation or invalid_text_representation then
    raise exception 'invalid_sample' using errcode = '22023';
end $$;

create or replace function public.support_send(p_client_id uuid, p_body text default null, p_app_version text default null,
    p_correlation_id text default null, p_image_path text default null, p_audio_path text default null, p_audio_ms integer default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_body text := btrim(coalesce(p_body, '')); v_id uuid; v_status text; v_existed boolean; v_new uuid;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) then raise exception 'unregistered' using errcode = '42501'; end if;
    if p_client_id is null or char_length(v_body) > 1000
       or (char_length(v_body) = 0 and p_image_path is null and p_audio_path is null)
       or not private.support_file_ok(v_uid, p_image_path, 'jpg') or not private.support_file_ok(v_uid, p_audio_path, 'm4a')
       or (p_audio_path is not null and (p_audio_ms is null or p_audio_ms not between 500 and 120000)) then
        raise exception 'invalid_message' using errcode = '22023';
    end if;
    if p_app_version is not null and p_app_version !~ '^[A-Za-z0-9._-]{1,32}$' then raise exception 'invalid_message' using errcode = '22023'; end if;
    if p_correlation_id is not null and p_correlation_id !~ '^[a-f0-9]{16,64}$' then raise exception 'invalid_message' using errcode = '22023'; end if;

    -- New only for the one call that created the thread: two first messages at once both read «none» and both got the
    -- welcome reply (audit 06 M-08).
    insert into public.support_threads (driver_id) values (v_uid) on conflict (driver_id) do nothing returning driver_id into v_new;
    v_existed := v_new is null;
    select status into v_status from public.support_threads where driver_id = v_uid for update;
    select id into v_id from public.support_messages where driver_id = v_uid and client_id = p_client_id;
    if v_id is not null then return jsonb_build_object('id', v_id, 'duplicate', true); end if;
    if (select count(*) from public.support_messages
        where driver_id = v_uid and sender = 'driver' and created_at > now() - interval '1 hour') >= 20 then
        raise exception 'rate_limited' using errcode = 'PT429';
    end if;

    insert into public.support_messages (driver_id, client_id, sender, body, image_path, audio_path, audio_ms)
    values (v_uid, p_client_id, 'driver', v_body, p_image_path, p_audio_path, case when p_audio_path is null then null else p_audio_ms end)
    on conflict (driver_id, client_id) do nothing
    returning id into v_id;
    if v_id is null then
        select id into v_id from public.support_messages where driver_id = v_uid and client_id = p_client_id;
        return jsonb_build_object('id', v_id, 'duplicate', true);
    end if;
    if not v_existed or v_status = 'closed' then
        insert into public.support_messages (driver_id, client_id, sender, body, auto, created_at)
        values (v_uid, gen_random_uuid(), 'admin',
                'استلمنا رسالتك ✅ سيرد عليك فريق سبّاق هنا في أقرب وقت خلال ساعات العمل، وسيصلك إشعار عند الرد.',
                true, now() + interval '1 millisecond');
    end if;
    update public.support_threads
    set status = 'open', admin_unread = admin_unread + 1, last_message_at = now(),
        last_app_version = coalesce(p_app_version, last_app_version),
        last_correlation_id = coalesce(p_correlation_id, last_correlation_id)
    where driver_id = v_uid;
    return jsonb_build_object('id', v_id, 'duplicate', false, 'reopened', v_status = 'closed');
end $$;

create or replace function public.admin_set_global_zones(p_country text, p_enabled boolean, p_zones jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_country is null or p_country not in ('SA', 'JO') or p_enabled is null or not private.zones_ok(p_zones) then
        raise exception 'invalid_zones' using errcode = '22023';
    end if;
    -- The row locked before it is read, as the categories' save does: a tab removed meanwhile is not saved back.
    perform 1 from public.app_config where key = 'zone_policy' for update;
    v_row := private.zone_policy_row();
    if not private.zone_categories_known(p_zones, v_row -> 'categories') then
        raise exception 'unknown_zone_category' using errcode = '22023';
    end if;
    v_row := jsonb_set(v_row, '{countries}', (v_row -> 'countries') || jsonb_build_object(p_country,
        jsonb_build_object('enabled', p_enabled, 'zones', p_zones)));
    v_row := jsonb_set(v_row, '{version}', to_jsonb((v_row ->> 'version')::int + 1));
    return private.save_zone_policy(v_row, 'set_global_zones',
        p_country || ':' || jsonb_array_length(p_zones) || ':' || case when p_enabled then 'on' else 'off' end);
end $$;

-- M-09: a backslash in an address is escaped before % and _ in the LIKE patterns (a «\%» became a live wildcard).
create or replace function public.geocode_resolve(p_key text, p_text text, p_lat double precision default null,
                                                  p_lng double precision default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_key text := private.geocode_fold(p_text);
    v_points jsonb;
    v_settings private.geocode_settings;
    v_month integer;
    v_today integer;
    v_bounds text;
    v_lat double precision;
    v_lng double precision;
    v_result jsonb;
    v_cell text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'not_eligible' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers where id = v_uid) then raise exception 'unregistered' using errcode = '42501'; end if;
    if not exists (select 1 from public.drivers d where d.id = v_uid and d.status = 'active'
                   and private.plan_state(d.trial_until, d.pro_until) in ('subscribed', 'trial')) then
        raise exception 'not_eligible' using errcode = '42501';
    end if;
    if p_text is null or char_length(btrim(p_text)) not between 1 and 300 or char_length(v_key) not between 1 and 200 then
        raise exception 'invalid_address' using errcode = '22023';
    end if;

    select * into v_settings from private.geocode_settings where id;
    insert into private.geocode_usage (driver_id, day, lookups) values (v_uid, current_date, 1)
    on conflict (driver_id, day) do update set lookups = private.geocode_usage.lookups + 1
    returning lookups into v_today;
    if v_today > coalesce(v_settings.driver_daily_cap, 0) then
        return jsonb_build_object('status', 'unavailable', 'reason', 'driver_cap');
    end if;

    if p_lat is not null and p_lng is not null and p_lat between -90 and 90 and p_lng between -180 and 180 then
        v_lat := round(p_lat * 2) / 2.0;
        v_lng := round(p_lng * 2) / 2.0;
        v_cell := v_key || '@' || v_lat || ',' || v_lng;
    end if;
    update public.geocode_cache set hits = hits + 1, last_hit_at = now() where key = coalesce(v_cell, v_key) returning points into v_points;
    if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    if v_cell is not null then
        update public.geocode_cache set hits = hits + 1, last_hit_at = now()
        where key = v_key and exists (select 1 from jsonb_array_elements(points) pt
                                      where abs((pt ->> 'lat')::double precision - p_lat) <= 1 and abs((pt ->> 'lng')::double precision - p_lng) <= 1)
        returning points into v_points;
        if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    else
        update public.geocode_cache set hits = hits + 1, last_hit_at = now()
        where key = (select c.key from public.geocode_cache c where c.key like replace(replace(replace(v_key, '\', '\\'), '%', '\%'), '_', '\_') || '@%'
                     order by c.hits desc limit 1)
        returning points into v_points;
        if found then return jsonb_build_object('status', 'resolved', 'points', v_points); end if;
    end if;

    if v_settings.id is null or not v_settings.enabled or coalesce(v_settings.google_api_key, '') = '' then
        return jsonb_build_object('status', 'unavailable', 'reason', 'disabled');
    end if;
    select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    if v_month >= v_settings.monthly_cap - 100 then
        perform pg_advisory_xact_lock(hashtext('geocode_cap'));
        select coalesce(sum(calls), 0) into v_month from private.geocode_usage where day >= date_trunc('month', current_date)::date;
    end if;
    if v_month >= v_settings.monthly_cap then
        return jsonb_build_object('status', 'unavailable', 'reason', 'monthly_cap');
    end if;
    update private.geocode_usage set calls = calls + 1 where driver_id = v_uid and day = current_date;

    if v_cell is not null then v_bounds := format('%s,%s|%s,%s', v_lat - 1, v_lng - 1, v_lat + 1, v_lng + 1); end if;
    v_result := private.geocode_fetch(v_key, v_bounds, v_settings.google_api_key);
    if v_result is null then return jsonb_build_object('status', 'unavailable', 'reason', 'fetch_failed'); end if;

    insert into public.geocode_cache (key, points, source) values (coalesce(v_cell, v_key), v_result -> 'points', 'google')
    on conflict (key) do nothing;
    return jsonb_build_object('status', 'resolved', 'points', v_result -> 'points');
end;
$$;

create or replace function public.admin_geocode_forget(p_text text) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_key text := private.geocode_fold(p_text); v_like text; v_found boolean;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    v_like := replace(replace(replace(v_key, '\', '\\'), '%', '\%'), '_', '\_') || '@%';
    delete from public.geocode_cache where key = v_key or key like v_like;
    v_found := found;
    delete from private.geocode_contributions where key like v_like;
    return v_found;
end;
$$;

-- F-01: the per-row audit of notifications stays out of a bulk send, which audits itself once.
create or replace function private.audit_admin_change() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb := to_jsonb(coalesce(new, old));
begin
    if current_setting('sabbaq.erasing_account', true) = 'on' then return coalesce(new, old); end if;
    -- A bulk send writes its own one summary row (notify_segment, journey_guide, renew_expired): one audit row per
    -- driver's notification beside it filled the log and its export limit (audit 06 F-01).
    if tg_table_name = 'driver_notifications' and coalesce(current_setting('sabbaq.bulk_notify', true), '') = 'on' then
        return coalesce(new, old);
    end if;
    if auth.uid() is null or not public.is_admin() then return coalesce(new, old); end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), lower(tg_table_name) || '_' || lower(tg_op),
            coalesce(v_row ->> 'id', v_row ->> 'driver_id', v_row ->> 'key', v_row ->> 'text_key'),
            v_row - 'body' - 'value' - 'google_api_key' - 'places_api_key' - 'nodes');
    return coalesce(new, old);
end $$;

-- F-02: the Edge functions' secrets compared as equal-length digests, not by the text's first differing character.
-- F-04: a note is deleted by its author or a full administrator.
create or replace function public.push_send_authorized(p_secret text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_secret, '') <> '' and exists (select 1 from private.push_secret where id = 1
        and sha256(convert_to(secret, 'UTF8')) = sha256(convert_to(p_secret, 'UTF8')))
$$;

create or replace function public.autoheal_authorized(p_secret text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(p_secret, '') <> '' and exists (select 1 from private.autoheal_secret where id = 1
        and sha256(convert_to(secret, 'UTF8')) = sha256(convert_to(p_secret, 'UTF8')))
$$;

create or replace function public.admin_delete_driver_note(p_id bigint) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_driver uuid;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    -- A limited administrator deletes their own notes; a full one any (audit 06 F-04: support erased the owner's notes).
    if coalesce(public.admin_role(), 'full') <> 'full'
       and exists (select 1 from private.driver_admin_notes where id = p_id and author is distinct from auth.uid()) then
        raise exception 'not_your_note' using errcode = '22023';
    end if;
    delete from private.driver_admin_notes where id = p_id returning driver_id into v_driver;
    if v_driver is null then raise exception 'not_found' using errcode = 'P0002'; end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'driver_note_delete', v_driver::text, null);
    return private.driver_notes_of(v_driver);
end $$;

-- D-02: the calibration table nothing writes since 0021 keeps its rows but no longer takes any (its insert policy and
-- grants, and the function only that policy used, go). D-03: 0104's row trigger function, replaced by 0114's statement
-- trigger, goes when no trigger uses it.
drop policy if exists captures_insert_own on public.calibration_captures;
drop policy if exists captures_insert_paid_or_enabled_trial on public.calibration_captures;
revoke insert on public.calibration_captures from authenticated;
revoke usage on sequence public.calibration_captures_id_seq from authenticated;
drop function if exists public.current_trial_enabled();
do $$
begin
    if not exists (select 1 from pg_trigger t join pg_proc p on p.oid = t.tgfoid
                   where p.proname = 'telemetry_profile_read_backfill' and p.pronamespace = 'private'::regnamespace) then
        drop function if exists private.telemetry_profile_read_backfill();
    end if;
end $$;

-- P-03: indexes for the reads that scanned whole tables: the sign-in's attempt counts per sender and per number, the
-- orphan sweep's lookup of a stored file, a driver's own requests, the daily sample count, the audit log's export by
-- time and by action, the limit tables' cleanup by time, and the address prefix lookups whatever the database's locale.
create index if not exists phone_access_attempts_sender_at on private.phone_access_attempts (sender, at);
create index if not exists phone_access_attempts_phone_at on private.phone_access_attempts (phone, outcome, at) where phone is not null;
create index if not exists support_messages_image_path on public.support_messages (image_path) where image_path is not null;
create index if not exists support_messages_audio_path on public.support_messages (audio_path) where audio_path is not null;
create index if not exists payment_requests_driver_time on public.payment_requests (driver_id, created_at desc);
create index if not exists screen_samples_driver_day on public.screen_samples (ingested_by, day);
create index if not exists audit_log_at on public.audit_log (at desc);
create index if not exists audit_log_action_at on public.audit_log (action, at desc);
create index if not exists referral_claim_failures_at on private.referral_claim_failures (at);
create index if not exists payment_reference_misses_at on private.payment_reference_misses (at);
create index if not exists password_change_tries_at on private.password_change_tries (at);
create index if not exists geocode_cache_key_pattern on public.geocode_cache (key text_pattern_ops);

-- P-04: the licence answer's count of confirmed accepts is read before the driver's row is locked.
create or replace function public.license_status(p_device_id text, p_version_code integer default null) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid            uuid := auth.uid();
    v_device         text;
    v_d              public.drivers%rowtype;
    v_policy         public.commercial_policy%rowtype;
    v_state          text;
    v_valid_until    timestamptz;
    v_paid_active    boolean := false;
    v_trial_active   boolean := false;
    v_trial_eligible boolean := false;
    v_confirmed      bigint := 0;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;
    if p_device_id is null or octet_length(p_device_id) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;
    v_device := btrim(p_device_id);
    if octet_length(v_device) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;
    if p_version_code is not null and p_version_code < 1 then
        raise exception 'bad_version_code' using errcode = '22023';
    end if;

    select * into v_policy from public.commercial_policy where singleton;
    if not found then
        raise exception 'commercial_policy_missing' using errcode = '55000';
    end if;
    -- Counted before the row is locked (audit 06 P-04): the sum over the driver's history held the drivers row while it ran.
    select coalesce(sum(e.event_count), 0) into v_confirmed from public.offer_telemetry_events e
    where e.ingested_by = v_uid and e.stage = 'CONFIRMATION_CONFIRMED' and coalesce(e.reason_code, '') not like 'notif\_%';
    select * into v_d from public.drivers where id = v_uid for update;

    if v_d.id is not null and v_d.status not in ('rejected', 'banned') and private.account_refused(v_uid, v_device) then
        v_d.status := 'banned';
    end if;

    if v_d.id is null then
        v_state := 'unregistered';
    elsif v_d.status in ('rejected', 'banned') then
        v_state := v_d.status::text;
    else
        if v_d.device_id is null then
            update public.drivers
            set device_id = v_device, device_bound_at = now()
            where id = v_uid;
            insert into public.audit_log (actor, action, target)
            values (v_uid, 'device_bound', v_uid::text);
            v_d.device_id := v_device;
        end if;

        if v_d.device_id <> v_device then
            v_state := 'device_mismatch';
        else
            v_paid_active := coalesce(v_d.pro_until, '-infinity'::timestamptz) > now();
            v_trial_active := v_policy.trial_enabled
                              and coalesce(v_d.trial_until, '-infinity'::timestamptz) > now();
            if v_d.status = 'pending' then
                v_state := 'pending';
            elsif v_paid_active then
                v_state := 'active';
                v_valid_until := v_d.pro_until;
            elsif v_trial_active then
                v_state := 'trial';
                v_valid_until := v_d.trial_until;
            else
                v_state := 'expired';
            end if;
        end if;

        v_trial_eligible := v_d.status not in ('rejected', 'banned')
                            and v_d.device_id = v_device
                            and not v_paid_active
                            and public.is_supported_customer_identity(v_uid)
                            and not exists (
                                select 1 from public.trial_claims c where c.account_id = v_uid
                            )
                            and not private.device_trial_taken(v_uid, v_device);
    end if;

    if v_d.id is not null then
        update public.drivers
        set last_seen_at = now(), app_version = coalesce(p_version_code, app_version)
        where id = v_uid;
    end if;

    return jsonb_build_object(
        'state', v_state,
        'valid_until', v_valid_until,
        'server_time', now(),
        'grace_hours', public.config_int('offline_grace_hours'),
        'min_version_code', public.config_int('min_version_code'),
        'full_name', v_d.full_name,
        'announcement', (select value #>> '{}' from public.app_config where key = 'announcement'),
        'trial_until', v_d.trial_until,
        'pro_until', v_d.pro_until,
        'trial_eligible', v_trial_eligible,
        'trial_enabled', v_policy.trial_enabled,
        'trial_days', v_policy.trial_days,
        'confirmed_accepts', greatest(v_confirmed, 0)
    );
end;
$$;

-- H-07, on the two other paths that add days (security review of this migration): approving a transfer and
-- redeeming a code.
create or replace function public.admin_review_payment(p_id bigint, p_approve boolean, p_note text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r public.payment_requests; v_until timestamptz; v_note text := nullif(btrim(coalesce(p_note, '')), '');
begin
    perform public.require_admin();
    if p_approve is null or (v_note is not null and char_length(v_note) > 200) then
        raise exception 'bad_review' using errcode = '22023';
    end if;
    select * into r from public.payment_requests where id = p_id for update;
    if not found then raise exception 'no_request' using errcode = '22023'; end if;
    if r.status <> 'pending' then return jsonb_build_object('ok', false, 'error', 'already_' || r.status); end if;
    -- A limited administrator does not approve their own transfer (the same rule as admin_grant_days).
    if p_approve and r.driver_id = auth.uid() and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'self_grant' using errcode = '22023';
    end if;
    if p_approve and (private.account_blocked(r.driver_id)
                      or exists (select 1 from public.drivers d where d.id = r.driver_id and d.status = 'rejected')) then
        return jsonb_build_object('ok', false, 'error', 'driver_blocked');
    end if;
    update public.payment_requests set status = case when p_approve then 'approved' else 'rejected' end,
        admin_note = v_note, reviewed_at = now(), reviewed_by = auth.uid() where id = p_id;
    if p_approve then
        update public.drivers
        set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(months => r.months),
            status = case when status in ('rejected', 'banned') then status else 'active' end
        where id = r.driver_id
        returning pro_until into v_until;
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تمت الموافقة على طلبك ✅',
            'تم تفعيل اشتراكك لمدة ' || r.months || ' شهر حتى ' || to_char(v_until at time zone 'Asia/Riyadh', 'YYYY-MM-DD')
                || '. Your subscription is active.',
            'success', 'open_account', auth.uid());
    else
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تم رفض طلبك',
            coalesce(v_note, 'تم رفض طلبك من قبل الإدارة. يمكنك التواصل مع الدعم للمساعدة.') || ' Your request was not accepted.',
            'warning', 'open_account', auth.uid());
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), case when p_approve then 'payment_approved' else 'payment_rejected' end, r.driver_id::text,
        jsonb_build_object('request', r.id, 'months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency));
    return jsonb_build_object('ok', true, 'pro_until', v_until);
end $$;

create or replace function public.redeem_code(p_code text, p_device_id text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid    uuid := auth.uid();
    v_device text;
    v_d      public.drivers%rowtype;
    v_c      public.activation_codes%rowtype;
    v_code   text;
    v_base   timestamptz;
    v_fails  integer;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;
    if p_device_id is null or octet_length(p_device_id) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;
    v_device := btrim(p_device_id);
    if octet_length(v_device) not between 16 and 256 then
        raise exception 'bad_device' using errcode = '22023';
    end if;

    select * into v_d from public.drivers where id = v_uid for update;
    if not found then
        return jsonb_build_object('ok', false, 'error', 'unregistered');
    end if;
    if private.account_refused(v_uid, v_device) then return jsonb_build_object('ok', false, 'error', 'banned'); end if;
    if v_d.status in ('rejected', 'banned') then
        return jsonb_build_object('ok', false, 'error', v_d.status::text);
    end if;

    if v_d.device_id is not null and v_d.device_id <> v_device then
        return jsonb_build_object('ok', false, 'error', 'device_mismatch');
    end if;

    select count(*) into v_fails
    from public.redeem_failures
    where driver_id = v_uid and at > now() - interval '1 hour';
    if v_fails >= public.config_int('redeem_failures_per_hour') then
        return jsonb_build_object('ok', false, 'error', 'rate_limited');
    end if;

    -- Avoid regex work on oversized untrusted input while preserving the normal
    -- invalid-code response and rate-limit accounting.
    if p_code is null or octet_length(p_code) > 128 then
        insert into public.redeem_failures (driver_id) values (v_uid);
        return jsonb_build_object('ok', false, 'error', 'invalid_code');
    end if;
    v_code := upper(regexp_replace(p_code, '[[:space:]-]', '', 'g'));
    if v_code !~ '^[0-9A-HJKMNP-TV-Z]{16}$' then
        insert into public.redeem_failures (driver_id) values (v_uid);
        return jsonb_build_object('ok', false, 'error', 'invalid_code');
    end if;
    v_code := substr(v_code, 1, 4) || '-' || substr(v_code, 5, 4) || '-'
           || substr(v_code, 9, 4) || '-' || substr(v_code, 13, 4);

    select * into v_c from public.activation_codes where code = v_code for update;
    if not found or v_c.revoked or v_c.redeemed_by is not null or v_c.redeemed_at is not null then
        insert into public.redeem_failures (driver_id) values (v_uid);
        return jsonb_build_object('ok', false, 'error', 'invalid_code');
    end if;
    -- A limited administrator redeems no code: the payments role sees and exports every code, so «not one they made»
    -- stopped nothing (security review of 0129). The same rule as admin_grant_days; a full administrator gives them days.
    if public.admin_role() is not null and public.admin_role() <> 'full' then
        return jsonb_build_object('ok', false, 'error', 'invalid_code');
    end if;

    v_base := greatest(now(), coalesce(v_d.pro_until, now()), coalesce(v_d.trial_until, now()));
    update public.activation_codes set redeemed_by = v_uid, redeemed_at = now() where code = v_code;
    update public.drivers
    set pro_until = v_base + make_interval(days => v_c.days),
        status = 'active',
        device_id = coalesce(device_id, v_device),
        device_bound_at = coalesce(device_bound_at, now())
    where id = v_uid;
    insert into public.audit_log (actor, action, target, detail)
    values (v_uid, 'redeem', v_code, jsonb_build_object('days', v_c.days));
    return jsonb_build_object('ok', true, 'pro_until', v_base + make_interval(days => v_c.days));
end $$;
