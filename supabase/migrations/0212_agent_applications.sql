-- Applying to be a marketing agent (owner 2026-12-04): the agency page is every driver's, not only the granted agents'.
-- A driver who is no agent reads how the agency works and applies with a short message; the administration approves
-- (the agency is granted as admin_agent_grant grants it, with the same rules) or declines with a reason, and the
-- driver is told either way. One open application per driver; a declined driver applies again after 7 days.

create table if not exists private.agent_applications (
    id            bigint generated always as identity primary key,
    driver_id     uuid not null references public.drivers (id) on delete cascade,
    message       text check (message is null or char_length(message) <= 500),
    status        text not null default 'pending' check (status in ('pending', 'approved', 'declined', 'withdrawn')),
    created_at    timestamptz not null default now(),
    decided_at    timestamptz,
    decided_by    uuid references auth.users (id) on delete set null,
    reason        text check (reason is null or char_length(reason) <= 200)
);
create unique index if not exists agent_applications_one_open on private.agent_applications (driver_id) where status = 'pending';
create index if not exists agent_applications_status on private.agent_applications (status, created_at desc);
alter table private.agent_applications enable row level security;
revoke all on private.agent_applications from public, anon, authenticated;

-- What the page shows a driver who is no agent: whether applying is open, the rate an agent earns, and their own latest
-- application. Null for an agent (the portal shows then) and for a blocked account.
create or replace function public.my_agent_application() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare s private.agent_settings; ap private.agent_applications;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return null; end if;
    if exists (select 1 from private.agents where driver_id = auth.uid() and status <> 'revoked') then return null; end if;
    select * into s from private.agent_settings;
    select * into ap from private.agent_applications where driver_id = auth.uid() order by created_at desc limit 1;
    return jsonb_build_object(
        'open', s.enabled and not exists (select 1 from public.admins where user_id = auth.uid()),
        'pct', s.default_pct, 'every_payment', s.every_payment,
        'status', ap.status, 'created_at', ap.created_at, 'decided_at', ap.decided_at, 'reason', ap.reason,
        'again_at', case when ap.status = 'declined' then ap.decided_at + interval '7 days' end);
end $$;
revoke all on function public.my_agent_application() from public, anon;
grant execute on function public.my_agent_application() to authenticated;

create or replace function public.agent_apply(p_message text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_last private.agent_applications; v_msg text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'blocked'); end if;
    if not exists (select 1 from public.drivers where id = v_uid) then return jsonb_build_object('ok', false, 'error', 'no_driver'); end if;
    if exists (select 1 from public.admins where user_id = v_uid) then return jsonb_build_object('ok', false, 'error', 'admin_account'); end if;
    if not (select enabled from private.agent_settings) then return jsonb_build_object('ok', false, 'error', 'closed'); end if;
    if exists (select 1 from private.agents where driver_id = v_uid and status <> 'revoked') then
        return jsonb_build_object('ok', false, 'error', 'already_agent');
    end if;
    -- One at a time, taken in order: two taps never make two applications.
    perform pg_advisory_xact_lock(hashtextextended('agent_apply:' || v_uid::text, 0));
    if exists (select 1 from private.agent_applications where driver_id = v_uid and status = 'pending') then
        return jsonb_build_object('ok', false, 'error', 'already_applied');
    end if;
    select * into v_last from private.agent_applications where driver_id = v_uid order by created_at desc limit 1;
    if v_last.status = 'declined' and v_last.decided_at > now() - interval '7 days' then
        return jsonb_build_object('ok', false, 'error', 'too_soon', 'again_at', v_last.decided_at + interval '7 days');
    end if;
    v_msg := nullif(left(btrim(regexp_replace(coalesce(p_message, ''), '[[:cntrl:]]', ' ', 'g')), 500), '');
    insert into private.agent_applications (driver_id, message) values (v_uid, v_msg);
    perform private.tell_admins(array['full', 'payments'], 'طلب انضمام وكيل',
        format('طلب %s أن يكون وكيلًا لسبّاق. راجعه في «المدفوعات ← الوكلاء».', (select full_name from public.drivers where id = v_uid)), 'info');
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.agent_apply(text) from public, anon;
grant execute on function public.agent_apply(text) to authenticated;

create or replace function public.agent_withdraw_application() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return jsonb_build_object('ok', false, 'error', 'blocked'); end if;
    update private.agent_applications set status = 'withdrawn', decided_at = now()
    where driver_id = auth.uid() and status = 'pending';
    return jsonb_build_object('ok', found);
end $$;
revoke all on function public.agent_withdraw_application() from public, anon;
grant execute on function public.agent_withdraw_application() to authenticated;

-- The administration: the applications, newest first, and the decision on one.
create or replace function public.admin_agent_applications(p_status text default 'pending') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform private.agent_admin();
    return coalesce((select jsonb_agg(jsonb_build_object(
            'id', a.id, 'driver_id', a.driver_id, 'name', d.full_name, 'phone', d.phone, 'message', a.message,
            'status', a.status, 'created_at', a.created_at, 'decided_at', a.decided_at, 'reason', a.reason,
            'paid', d.has_ever_paid, 'joined_at', d.created_at) order by a.created_at desc)
        from (select * from private.agent_applications
              where p_status = 'all' or status = coalesce(p_status, 'pending')
              order by created_at desc limit 200) a
        join public.drivers d on d.id = a.driver_id), '[]'::jsonb);
end $$;

create or replace function public.admin_agent_application_decide(p_id bigint, p_approve boolean, p_reason text default null,
                                                                 p_pct numeric default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare ap private.agent_applications; v_grant jsonb;
begin
    perform private.agent_admin();
    select * into ap from private.agent_applications where id = p_id for update;
    if ap.id is null then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    if ap.status <> 'pending' then return jsonb_build_object('ok', false, 'error', 'already_decided'); end if;
    perform private.agent_not_self(ap.driver_id);
    if p_approve then
        -- Granted exactly as the agents page grants: the same checks (admin, blocked, already an agent, the rate).
        v_grant := public.admin_agent_grant(ap.driver_id, p_pct);
        if not coalesce((v_grant ->> 'ok')::boolean, false) then return v_grant; end if;
        update private.agent_applications set status = 'approved', decided_at = now(), decided_by = auth.uid() where id = ap.id;
        insert into public.driver_notifications (driver_id, title, body, kind)
        values (ap.driver_id, 'صرت وكيلًا لسبّاق', 'قُبل طلبك. رابطك الخاص وأرقامك في «بوابة الوكيل».', 'success');
    else
        if char_length(btrim(coalesce(p_reason, ''))) < 2 then return jsonb_build_object('ok', false, 'error', 'reason_required'); end if;
        update private.agent_applications set status = 'declined', decided_at = now(), decided_by = auth.uid(),
            reason = left(btrim(p_reason), 200) where id = ap.id;
        insert into public.driver_notifications (driver_id, title, body, kind)
        values (ap.driver_id, 'طلب الوكالة', left('لم يُقبل طلبك الآن: ' || btrim(p_reason), 500), 'info');
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'agent_application', ap.driver_id::text,
            jsonb_build_object('approved', p_approve, 'reason', left(p_reason, 200), 'pct', p_pct));
    return jsonb_build_object('ok', true);
end $$;

do $$
declare f text;
begin
    foreach f in array array['admin_agent_applications(text)', 'admin_agent_application_decide(bigint, boolean, text, numeric)'] loop
        execute format('revoke all on function public.%s from public, anon', f);
        execute format('grant execute on function public.%s to authenticated', f);
    end loop;
end $$;

insert into private.admin_role_functions (role, fn) values
    ('payments', 'admin_agent_applications'), ('payments', 'admin_agent_application_decide')
on conflict do nothing;
