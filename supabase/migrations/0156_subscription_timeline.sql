-- Audit report 32-11: the start of the driver's current access period, so the phone shows how much of it is used.
-- A period starts when access (the later of pro_until and trial_until) goes from ended or none to the future; an
-- extension while it runs keeps its start. Rows from before this migration have no start: the phone shows the end date
-- only for them, as before. license_status adds period_start, plan_kind ('paid', 'trial', 'none') and plan_months (the
-- last approved transfer's months); the published phones ignore keys they do not know.
alter table public.drivers add column if not exists access_period_start timestamptz;

create or replace function private.drivers_access_period_start() returns trigger
language plpgsql set search_path = pg_catalog, public as $$
declare
    v_old timestamptz := case when tg_op = 'UPDATE' then greatest(old.pro_until, old.trial_until) end;
    v_new timestamptz := greatest(new.pro_until, new.trial_until);
begin
    if v_new is null or v_new <= now() then
        new.access_period_start := null;
    elsif v_old is null or v_old <= now() then
        new.access_period_start := now();
    end if;
    return new;
end $$;
revoke all on function private.drivers_access_period_start() from public, anon, authenticated;
drop trigger if exists drivers_access_period_start on public.drivers;
create trigger drivers_access_period_start before insert or update of pro_until, trial_until on public.drivers
    for each row execute function private.drivers_access_period_start();

-- license_status written out whole (0129's text with the three keys): an in-place text replace depends on how the
-- server prints the function and is not what the tests read.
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
        'confirmed_accepts', greatest(v_confirmed, 0),
        'period_start', v_d.access_period_start,
        'plan_kind', case when v_d.pro_until > now() then 'paid' when v_d.trial_until > now() then 'trial' else 'none' end,
        'plan_months', (select p.months from public.payment_requests p
                         where p.driver_id = v_d.id and p.status = 'approved' order by p.id desc limit 1)
    );
end;
$$;
