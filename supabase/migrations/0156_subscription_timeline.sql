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

do $$
declare
    def text;
    old_tail constant text := $q$'confirmed_accepts', greatest(v_confirmed, 0)
    );$q$;
    new_tail constant text := $q$'confirmed_accepts', greatest(v_confirmed, 0),
        'period_start', v_d.access_period_start,
        'plan_kind', case when v_d.pro_until > now() then 'paid' when v_d.trial_until > now() then 'trial' else 'none' end,
        'plan_months', (select p.months from public.payment_requests p
                         where p.driver_id = v_d.id and p.status = 'approved' order by p.id desc limit 1)
    );$q$;
begin
    def := pg_get_functiondef('public.license_status(text, integer)'::regprocedure);
    if position(old_tail in def) = 0 then raise exception '0156: license_status does not end as expected'; end if;
    execute replace(def, old_tail, new_tail);
end $$;
