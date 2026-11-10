-- 0066 (server review, owner 2026-11-09: «every function, what it does and how; fix everything»). Every function was read.
-- 1. ensure_driver_profile refused the phone-password accounts (0060): the app calls it after every sign-in, so signing in
--    with a number and a password failed inside the app although the session opened (the live test stopped at the session).
-- 2. admin_save_engine_policy appended {"schema":1} after the body, so it overwrote the schema the administration wrote:
--    every policy of schema 2–5 was stored as schema 1 with keys schema 1 does not know, and every phone refused it.
-- 3. driver_activity counted taps the gate never sent (CLICK_RESULT not_dispatched:*), unlike the statistics: the driver
--    page and the complaint assistant saw taps that never happened and warned «taps not confirmed».
-- 4. (kept) admin_grant_days counts as a first payment on purpose: the administration records payments made outside
--    the app with it, and the referrer is rewarded for those (referrals_test).
-- 5. The drivers list searched the number as typed: 05XXXXXXXX never matched a stored +9665XXXXXXXX.
-- 6. my_referrals gave the referrer the full phone number of each driver they invited; now only its last two digits.
-- 7. A Google driver has no phone number, so payment and the shared zones treated every one as Saudi: a Jordanian saw
--    Saudi prices, the Saudi bank account and Saudi zones. The country now comes from the phone number, else the mobile
--    network the phone reports (DEVICE_INFO region cc=, 0059), else Saudi Arabia.

create or replace function private.driver_country(p_driver uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    -- A number decides alone (another country's number gets no country, as zone_country says); with none, the network.
    select case
        when regexp_replace(coalesce(d.phone, ''), '[^0-9]', '', 'g') <> '' then private.zone_country(d.phone)
        else coalesce(
            (select case substring(e.detail from '(?:^|,)cc=([a-z]{2})(?:,|$)') when 'sa' then 'SA' when 'jo' then 'JO' end
             from public.offer_telemetry_events e
             where e.ingested_by = p_driver and e.stage = 'DEVICE_INFO' and e.reason_code = 'region'
             order by e.received_at desc limit 1),
            'SA') end
    from public.drivers d where d.id = p_driver
$$;
revoke all on function private.driver_country(uuid) from public, anon, authenticated;

create or replace function public.ensure_driver_profile(p_display_name text default null) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_uid          uuid := auth.uid();
    v_phone        text;
    v_phone_at     timestamptz;
    v_app_metadata jsonb;
    v_user_metadata jsonb;
    v_google       boolean;
    v_saudi_phone  boolean;
    v_name         text;
    v_profile_phone text;
    v_inserted     uuid;
    v_phone_account boolean;
begin
    if v_uid is null then
        raise exception 'not_authenticated' using errcode = '42501';
    end if;

    select u.phone, u.phone_confirmed_at, u.raw_app_meta_data, u.raw_user_meta_data
    into v_phone, v_phone_at, v_app_metadata, v_user_metadata
    from auth.users u
    where u.id = v_uid;
    if not found then
        raise exception 'auth_user_missing' using errcode = '42501';
    end if;

    v_google := coalesce(v_app_metadata ->> 'provider', '') = 'google'
                or coalesce(v_app_metadata -> 'providers', '[]'::jsonb) ? 'google';
    v_saudi_phone := coalesce(v_phone_at is not null and v_phone ~ '^[+]?9665[0-9]{8}$', false);
    v_phone_account := exists (select 1 from private.phone_accounts pa where pa.user_id = v_uid);
    if not (v_google or v_saudi_phone or v_phone_account) then
        raise exception 'unsupported_or_unverified_identity' using errcode = '42501';
    end if;

    -- User metadata may supply a personal display name only. It never influences
    -- provider, role, status, price, or trial authorization.
    v_name := coalesce(
        p_display_name,
        v_user_metadata ->> 'full_name',
        v_user_metadata ->> 'name',
        v_user_metadata ->> 'given_name'
    );
    if v_name is not null then
        if octet_length(v_name) > 320 then
            raise exception 'bad_display_name' using errcode = '22023';
        end if;
        v_name := nullif(btrim(v_name), '');
        if v_name is not null and char_length(v_name) not between 2 and 80 then
            raise exception 'bad_display_name' using errcode = '22023';
        end if;
    end if;

    -- Never accept a client p_phone. Google-only profiles stay NULL; a phone is
    -- copied only from a confirmed Saudi auth.users.phone value.
    v_profile_phone := case when v_saudi_phone then '+' || ltrim(v_phone, '+') else null end;

    insert into public.drivers (id, full_name, phone)
    values (v_uid, v_name, v_profile_phone)
    on conflict (id) do nothing
    returning id into v_inserted;

    if v_inserted is null then
        -- Existing legacy data is retained. Only an omitted name/phone can be
        -- filled from the verified identity; no client-provided phone is written.
        update public.drivers
        set full_name = coalesce(full_name, v_name),
            phone = coalesce(phone, v_profile_phone)
        where id = v_uid;
    else
        insert into public.audit_log (actor, action, target, detail)
        values (v_uid, 'ensure_driver_profile', v_uid::text,
                jsonb_build_object('identity', case when v_google then 'google' when v_saudi_phone then 'saudi_phone' else 'phone_password' end));
    end if;

    return jsonb_build_object('ok', true, 'created', v_inserted is not null);
end;
$$;

create or replace function public.admin_save_engine_policy(p_body jsonb, p_note text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_errors text[]; v_version integer;
begin
    perform public.require_admin();
    v_errors := private.engine_policy_errors(p_body);
    if cardinality(v_errors) > 0 then return jsonb_build_object('ok', false, 'errors', to_jsonb(v_errors)); end if;
    if (select count(*) from public.engine_policies where status = 'draft') >= 20 then
        return jsonb_build_object('ok', false, 'errors', jsonb_build_array('too_many_drafts'));
    end if;
    insert into public.engine_policies (body, note, created_by)
    values ('{"schema": 1}'::jsonb || p_body, nullif(btrim(coalesce(p_note, '')), ''), auth.uid())
    returning version into v_version;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'engine_policy_draft', v_version::text, jsonb_build_object('note', p_note));
    return jsonb_build_object('ok', true, 'version', v_version);
end $$;

create or replace function private.driver_activity(p_driver uuid, p_window interval) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'offers', greatest(n.new_offers, n.rejected + greatest(n.matched, n.confirmed)),
        'frames', n.frames,
        'matched', n.matched, 'rejected', n.rejected, 'taps', n.taps, 'confirmed', n.confirmed)
    from (
        select coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code = 'new_offer'), 0) new_offers,
               coalesce(sum(event_count) filter (where stage = 'OFFER_DETECTED' and reason_code is distinct from 'new_offer'), 0) frames,
               coalesce(sum(event_count) filter (where stage = 'DECISION_ACCEPTED'), 0) matched,
               coalesce(sum(event_count) filter (where stage = 'REJECTED'), 0) rejected,
               coalesce(sum(event_count) filter (where stage = 'CLICK_RESULT' and reason_code not like 'not\_dispatched%'), 0) taps,
               coalesce(sum(event_count) filter (where stage = 'CONFIRMATION_CONFIRMED'), 0) confirmed
        from public.offer_telemetry_events
        where ingested_by = p_driver and received_at >= now() - p_window) n
$$;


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
                        'expiring', 'awaiting_payment', 'new') then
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
               or (char_length(ltrim(regexp_replace(v_search, '[^0-9]', '', 'g'), '0')) >= 3
                   and regexp_replace(coalesce(r.phone, ''), '[^0-9]', '', 'g')
                       like '%' || ltrim(regexp_replace(v_search, '[^0-9]', '', 'g'), '0') || '%'))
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
                when 'new' then r.created_at > now() - interval '24 hours'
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
            'awaiting_payment', count(*) filter (where awaiting),
            'new', count(*) filter (where created_at > now() - interval '24 hours')) from rows),
        (select count(*) from picked),
        coalesce((select jsonb_agg(to_jsonb(p) - 'ending' - 'awaiting' order by p.last_seen desc nulls last, p.created_at desc, p.id)
                  from (select * from picked order by last_seen desc nulls last, created_at desc, id
                        offset p_offset limit p_limit) p), '[]'::jsonb)
    into v_counts, v_total, v_items;

    return jsonb_build_object('items', v_items, 'total', v_total, 'counts', v_counts,
                              'has_more', p_offset + p_limit < v_total);
end $$;

create or replace function public.my_referrals() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_me public.drivers; v_settings record;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    select * into v_me from public.drivers where id = v_uid;
    if not found then raise exception 'unregistered' using errcode = '42501'; end if;
    select * into v_settings from private.referral_settings();
    return jsonb_build_object(
        'enabled', v_settings.enabled,
        'my_code', v_me.referral_code,
        'reward_days', v_settings.reward_days,
        'claim_window_days', v_settings.claim_window_days,
        'already_claimed', v_me.referred_by is not null,
        'can_claim', v_settings.enabled and v_me.referred_by is null and not v_me.has_ever_paid
                     and now() <= v_me.created_at + make_interval(days => v_settings.claim_window_days),
        'days_earned', v_me.referral_days_earned,
        'invited', (select count(*) from public.referral_claims where referrer_id = v_uid),
        'rewarded', (select count(*) from public.referral_claims where referrer_id = v_uid and status = 'rewarded'),
        'referrals', coalesce((
            select jsonb_agg(jsonb_build_object(
                'name', d.full_name,
                'phone', case when d.phone is null then null else '••' || right(d.phone, 2) end,
                'claimed_at', c.claimed_at,
                'status', c.status,
                'reward_days', c.reward_days,
                'subscription', case
                    when not d.has_ever_paid then 'awaiting_first_payment'
                    when d.pro_until > now() then 'active' else 'expired' end,
                'pro_until', d.pro_until) order by c.claimed_at desc)
            from public.referral_claims c join public.drivers d on d.id = c.referred_id
            where c.referrer_id = v_uid), '[]'::jsonb));
end;
$$;

create or replace function private.payment_country(p_driver uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(private.driver_country(d.id), 'SA') from public.drivers d where d.id = p_driver
$$;

create or replace function public.zone_policy() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_row jsonb := private.zone_policy_row(); v_country text; v_own int; v_c jsonb;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then raise exception 'account_blocked' using errcode = '42501'; end if;
    select private.driver_country(id), max_active_zones into v_country, v_own from public.drivers where id = auth.uid();
    v_c := case when v_country is null then null else v_row -> 'countries' -> v_country end;
    return jsonb_build_object(
        'version', v_row -> 'version',
        'country', v_country,
        'zones', case when coalesce((v_c ->> 'enabled')::boolean, false) then coalesce(v_c -> 'zones', '[]'::jsonb) else '[]'::jsonb end,
        'max_active_zones', coalesce(v_own, (v_row ->> 'default_max_zones')::int),
        'proximity_km', v_row -> 'proximity_km');
end $$;
