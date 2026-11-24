-- 0118 (owner, 2026-11-22): the «رحلة السائق الجديد» card becomes a full page, merged with «السائقون العالقون».
-- The whole cycle in ten stages, each one proven by what the phone already sends, so every number names its drivers:
--   signed up → trial or plan → app reported → explanation accepted → accessibility on → a condition set →
--   monitoring started → first offer → first accept → still accepting (an accept in the last 3 days).
-- The card's six stages keep its exact rules (0071), so its numbers do not change. The three stages between «app
-- reported» and «monitoring» come from the app's own rules: «Start» needs the explanation, a condition and (since the
-- version that refuses to start with it off) accessibility, so a driver who ever monitored passed all three, and reading
-- needs accessibility, so a driver who ever saw an offer had it on; this keeps the card's counts identical. «Still
-- accepting» is the stuck drivers' rule (0086). Each driver also carries their current step by the driver page's rules
-- (0092), which says what is in their way now and picks the guidance. Every contact is kept. No new data leaves a phone.

-- The first step a driver has not done now, by 0092's rules (admin_driver_journey), or 'ok'.
create or replace function private.journey_step(p_driver uuid) returns text
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_plan text; v_hb text; v_cond text; k text; v_checks jsonb;
begin
    select private.plan_state(d.trial_until, d.pro_until) into v_plan from public.drivers d where d.id = p_driver;
    select e.detail into v_hb from public.offer_telemetry_events e
    where e.ingested_by = p_driver and e.stage = 'HEARTBEAT' and coalesce(e.detail, '') not like 'diag:%'
    order by e.received_at desc limit 1;
    select e.detail into v_cond from public.offer_telemetry_events e
    where e.ingested_by = p_driver and e.stage = 'DEVICE_INFO' and e.reason_code = 'conditions'
    order by e.received_at desc limit 1;
    v_checks := jsonb_build_object(
        'no_report', v_hb is not null,
        'no_disclosure', coalesce(v_hb ~ '(^|,)dis=1', false),
        'a11y_off', coalesce(v_hb ~ '(^|,)a11y=1', false),
        'no_access', v_plan in ('subscribed', 'trial'),
        'no_conditions', v_cond is null or v_cond ~ '(^|,)(pr|tm|inc|exc|zi|ze|sd|pay)=[1-9]',
        'not_started', exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver and x.stage = 'HEARTBEAT'
                               and x.detail ~ '(^|,)act=1' and x.received_at > now() - interval '30 days'),
        'stopped', coalesce(v_hb ~ '(^|,)act=1', false),
        'no_offers', exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver and x.stage = 'OFFER_DETECTED'
                             and x.received_at > now() - interval '3 days'),
        'no_accept', exists (select 1 from public.offer_telemetry_events x where x.ingested_by = p_driver
                             and x.stage = 'CONFIRMATION_CONFIRMED' and x.received_at > now() - interval '3 days'));
    foreach k in array array['no_report', 'no_disclosure', 'a11y_off', 'no_access', 'no_conditions', 'not_started', 'stopped', 'no_offers', 'no_accept'] loop
        if not (v_checks ->> k)::boolean then return k; end if;
    end loop;
    return 'ok';
end $$;
revoke all on function private.journey_step(uuid) from public, anon, authenticated;

-- Each time the administration reached a driver about a step: WhatsApp or a call (recorded when the administrator
-- opens it) or in-app guidance. The step is the driver's current step (0092) then.
create table if not exists public.driver_journey_contacts (
    id         bigint generated always as identity primary key,
    driver_id  uuid not null references auth.users (id) on delete cascade,
    step       text not null check (step in ('no_report', 'no_disclosure', 'a11y_off', 'no_access', 'no_conditions',
                                         'not_started', 'stopped', 'no_offers', 'no_accept')),
    channel    text not null check (channel in ('whatsapp', 'call', 'notification')),
    admin_id   uuid references auth.users (id) on delete set null,
    created_at timestamptz not null default now()
);
alter table public.driver_journey_contacts enable row level security;
revoke all on public.driver_journey_contacts from public, anon, authenticated;
create index if not exists driver_journey_contacts_driver on public.driver_journey_contacts (driver_id, created_at desc);

-- The page: every driver of the scope with the ten stages, their current step and their last contact.
--   'new':    the card's cohort (0071): accounts created in the last p_days days (1–60), never an administrator.
--   'active': the stuck drivers' second cohort (0086): active accounts with a running trial or subscription.
-- Stage flags read the driver's telemetry since the account was created (for 'new', since the period began, as 0071).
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
        ct as (
            select distinct on (k.driver_id) k.driver_id, k.created_at, k.channel, k.step,
                   count(*) over (partition by k.driver_id) cnt
            from public.driver_journey_contacts k
            where k.driver_id in (select id from cohort)
            order by k.driver_id, k.created_at desc)
        select jsonb_build_object(
            'ok', true, 'scope', v_scope, 'days', v_days,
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
                    'step', private.journey_step(c.id),
                    'contact_at', ct.created_at, 'contact_channel', ct.channel, 'contact_step', ct.step,
                    'contacts', coalesce(ct.cnt, 0))
                order by c.created_at desc), '[]'::jsonb))
        from cohort c left join ev on ev.ingested_by = c.id left join ct on ct.driver_id = c.id);
end $$;
revoke all on function public.admin_driver_journeys(text, int) from public, anon;
grant execute on function public.admin_driver_journeys(text, int) to authenticated;

-- A WhatsApp chat or a call the administrator opened from the page, recorded against the driver's step.
create or replace function public.admin_journey_contact(p_driver uuid, p_step text, p_channel text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_step is null or p_step not in ('no_report', 'no_disclosure', 'a11y_off', 'no_access', 'no_conditions', 'not_started',
                                        'stopped', 'no_offers', 'no_accept') or p_channel not in ('whatsapp', 'call') then
        return jsonb_build_object('ok', false, 'error', 'bad_step');
    end if;
    if not exists (select 1 from public.drivers d where d.id = p_driver) then
        return jsonb_build_object('ok', false, 'error', 'unknown_driver');
    end if;
    insert into public.driver_journey_contacts (driver_id, step, channel, admin_id) values (p_driver, p_step, p_channel, auth.uid());
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_journey_contact(uuid, text, text) from public, anon;
grant execute on function public.admin_journey_contact(uuid, text, text) to authenticated;

-- In-app guidance (a notification with a push) to the drivers the administrator sees at p_step: one driver, or every
-- driver of a stage with that step. Never a banned or rejected account. p_client_id makes a retry after a lost answer
-- return the first send instead of a second one (0115).
create or replace function public.admin_journey_guide(
    p_drivers uuid[], p_step text, p_title text, p_body text, p_action text, p_client_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_ids uuid[]; v_seen jsonb; v_result jsonb; v_count int;
begin
    perform public.require_admin();
    if p_step is null or p_step not in ('no_report', 'no_disclosure', 'a11y_off', 'no_access', 'no_conditions', 'not_started',
                                        'stopped', 'no_offers', 'no_accept') then
        return jsonb_build_object('ok', false, 'error', 'bad_step');
    end if;
    if coalesce(cardinality(p_drivers), 0) not between 1 and 1000 then return jsonb_build_object('ok', false, 'error', 'too_many'); end if;
    if char_length(btrim(coalesce(p_title, ''))) not between 2 and 80 or char_length(btrim(coalesce(p_body, ''))) not between 2 and 500
       or (p_action is not null and p_action <> '' and p_action not in ('open_account', 'open_setup', 'open_filters', 'update_app', 'open_support')) then
        return jsonb_build_object('ok', false, 'error', 'bad_text');
    end if;
    select coalesce(array_agg(d.id), '{}') into v_ids from public.drivers d
    where d.id = any (p_drivers) and d.status in ('active', 'pending');
    v_count := cardinality(v_ids);
    if v_count = 0 then return jsonb_build_object('ok', false, 'error', 'nobody'); end if;
    v_seen := private.notify_claim(p_client_id);
    if v_seen is not null then return v_seen; end if;
    perform set_config('sabbaq.bulk_notify', 'on', true);
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by, expires_at)
    select u, btrim(p_title), btrim(p_body), 'info', nullif(p_action, ''), auth.uid(), now() + interval '7 days'
    from unnest(v_ids) u;
    perform set_config('sabbaq.bulk_notify', 'off', true);
    perform private.push_kick();
    insert into public.driver_journey_contacts (driver_id, step, channel, admin_id)
    select u, p_step, 'notification', auth.uid() from unnest(v_ids) u;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'journey_guide', case when v_count = 1 then v_ids[1]::text end,
            jsonb_build_object('step', p_step, 'count', v_count, 'title', btrim(p_title)));
    v_result := jsonb_build_object('ok', true, 'count', v_count);
    update private.notify_sends set result = v_result where client_id = p_client_id;
    return v_result;
end $$;
revoke all on function public.admin_journey_guide(uuid[], text, text, text, text, uuid) from public, anon;
grant execute on function public.admin_journey_guide(uuid[], text, text, text, text, uuid) to authenticated;
