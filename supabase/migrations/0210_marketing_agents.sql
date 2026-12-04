-- Marketing agents on commission (owner 2026-12-03). A driver's account the administration makes an agent gets its own
-- link; a new driver who installs Sabbaq through it (the link's APK carries the agent, or Google Play's install referrer
-- does) is the agent's for good, with no code typed; the agent earns a share of what that driver pays, the
-- administration decides «paid / not paid» for any of them, and pays the agents out. The agent sees their numbers and
-- their drivers in short, never a driver's phone or account. A layer of its own: its tables, rules and money.
--
-- Money is in minor units with its currency, never two currencies added. A commission row is never edited in its amount:
-- a correction is a new row (void, or a negative adjustment once paid).

-- Settings: one row.
create table if not exists private.agent_settings (
    id            boolean primary key default true check (id),
    enabled       boolean not null default true,
    default_pct   numeric(5, 2) not null default 20 check (default_pct between 0 and 100),
    every_payment boolean not null default true,
    -- Sabbaq refunds nothing once the administration confirmed a payment (owner 2026-12-03): no wait by default.
    hold_days     integer not null default 0 check (hold_days between 0 and 90),
    window_days   integer not null default 30 check (window_days between 1 and 365),
    link_base     text not null default 'https://yahooyahoo99.github.io/download/?a=' check (link_base ~ '^https://[^\s]{4,200}$'),
    updated_at    timestamptz not null default now(),
    updated_by    uuid
);
insert into private.agent_settings (id) values (true) on conflict do nothing;
alter table private.agent_settings enable row level security;
revoke all on private.agent_settings from public, anon, authenticated;

-- The agents: one per driver account; the slug is the link's, never reused.
create or replace function private.new_agent_slug() returns text
language plpgsql volatile security definer set search_path = pg_catalog, public as $$
declare v_chars constant text := '23456789abcdefghjkmnpqrstuvwxyz'; v text;
begin
    loop
        v := '';
        for i in 1..8 loop v := v || substr(v_chars, 1 + floor(random() * length(v_chars))::int, 1); end loop;
        exit when not exists (select 1 from private.agents a where a.slug = v)
              and not exists (select 1 from private.agent_retired_slugs r where r.slug = v);
    end loop;
    return v;
end $$;

create table if not exists private.agent_retired_slugs (slug text primary key, retired_at timestamptz not null default now());
alter table private.agent_retired_slugs enable row level security;
revoke all on private.agent_retired_slugs from public, anon, authenticated;

create table if not exists private.agents (
    id                bigint generated always as identity primary key,
    driver_id         uuid not null unique references public.drivers (id) on delete restrict,
    slug              text not null unique check (slug ~ '^[2-9a-hjkmnp-z]{8}$'),
    status            text not null default 'active' check (status in ('active', 'suspended', 'revoked')),
    commission_pct    numeric(5, 2) check (commission_pct is null or commission_pct between 0 and 100),
    granted_by        uuid,
    granted_at        timestamptz not null default now(),
    status_changed_at timestamptz not null default now(),
    status_reason     text check (status_reason is null or char_length(status_reason) <= 200),
    note              text check (note is null or char_length(note) <= 500)
);
alter table private.agents enable row level security;
revoke all on private.agents from public, anon, authenticated;
alter table private.agents alter column slug set default private.new_agent_slug();

-- An install that opened with an agent (the APK's block or Play's referrer), before any account; one account each.
create table if not exists private.agent_installs (
    install_id  uuid primary key,
    agent_id    bigint not null references private.agents (id) on delete cascade,
    channel     text not null check (channel in ('apk', 'play')),
    seen_at     timestamptz not null default now(),
    driver_id   uuid references public.drivers (id) on delete set null,
    attached_at timestamptz,
    refusal     text check (refusal is null or refusal ~ '^[a-z_]{2,40}$'),
    source      text
);
create index if not exists agent_installs_agent on private.agent_installs (agent_id, seen_at);
alter table private.agent_installs add column if not exists source text;
create index if not exists agent_installs_source on private.agent_installs (source, seen_at);
alter table private.agent_installs enable row level security;
revoke all on private.agent_installs from public, anon, authenticated;

-- Downloads of an agent's APK: one a day per requester, by a hashed key that names no address.
create table if not exists private.agent_downloads (
    agent_id bigint not null references private.agents (id) on delete cascade,
    day      date not null default (now() at time zone 'utc')::date,
    key_hash text not null check (key_hash ~ '^[0-9a-f]{16,64}$'),
    primary key (agent_id, day, key_hash)
);
alter table private.agent_downloads enable row level security;
revoke all on private.agent_downloads from public, anon, authenticated;

-- The driver an agent brought, for good: one agent per driver.
create table if not exists private.agent_attributions (
    driver_id     uuid primary key references public.drivers (id) on delete cascade,
    agent_id      bigint not null references private.agents (id) on delete restrict,
    channel       text not null check (channel in ('apk', 'play', 'manual')),
    install_id    uuid,
    attributed_at timestamptz not null default now(),
    attributed_by uuid,
    reason        text check (reason is null or char_length(reason) <= 200),
    seq           integer not null
);
create index if not exists agent_attributions_agent on private.agent_attributions (agent_id, attributed_at desc);
create unique index if not exists agent_attributions_seq on private.agent_attributions (agent_id, seq);
alter table private.agent_attributions enable row level security;
revoke all on private.agent_attributions from public, anon, authenticated;

-- The administration's word on a driver of an agent: paid / not paid (null: the payments as they are).
create table if not exists private.agent_payment_state (
    driver_id  uuid primary key references public.drivers (id) on delete cascade,
    state      text not null check (state in ('paid', 'not_paid')),
    reason     text check (reason is null or char_length(reason) <= 200),
    decided_by uuid,
    decided_at timestamptz not null default now()
);
alter table private.agent_payment_state enable row level security;
revoke all on private.agent_payment_state from public, anon, authenticated;

create table if not exists private.agent_payouts (
    id           bigint generated always as identity primary key,
    agent_id     bigint not null references private.agents (id) on delete restrict,
    currency     text not null check (currency in ('SAR', 'JOD')),
    amount_minor bigint not null,
    method       text not null check (char_length(btrim(method)) between 2 and 40),
    reference    text check (reference is null or char_length(reference) <= 80),
    note         text check (note is null or char_length(note) <= 200),
    paid_at      timestamptz not null default now(),
    created_by   uuid,
    voided_at    timestamptz,
    voided_by    uuid,
    void_reason  text check (void_reason is null or char_length(void_reason) <= 200)
);
alter table private.agent_payouts enable row level security;
revoke all on private.agent_payouts from public, anon, authenticated;

-- The commission ledger.
create table if not exists private.agent_commissions (
    id           bigint generated always as identity primary key,
    agent_id     bigint not null references private.agents (id) on delete restrict,
    driver_id    uuid references public.drivers (id) on delete set null,
    source       text not null check (source in ('transfer', 'manual', 'adjustment')),
    source_ref   text not null check (char_length(source_ref) between 1 and 80),
    base_minor   bigint not null,
    currency     text not null check (currency in ('SAR', 'JOD')),
    pct          numeric(5, 2) not null,
    amount_minor bigint not null,
    status       text not null check (status in ('held', 'pending', 'payable', 'paid', 'void')),
    available_at timestamptz not null,
    payout_id    bigint references private.agent_payouts (id),
    created_at   timestamptz not null default now(),
    voided_at    timestamptz,
    note         text check (note is null or char_length(note) <= 200)
);
-- One live row per payment, however often it is approved.
create unique index if not exists agent_commissions_once on private.agent_commissions (source, source_ref) where status <> 'void';
create index if not exists agent_commissions_agent on private.agent_commissions (agent_id, status, currency);
create index if not exists agent_commissions_driver on private.agent_commissions (driver_id);
alter table private.agent_commissions enable row level security;
revoke all on private.agent_commissions from public, anon, authenticated;

-- The amount itself is never changed.
create or replace function private.agent_commission_guard() returns trigger
language plpgsql as $$
begin
    if new.amount_minor <> old.amount_minor or new.base_minor <> old.base_minor or new.pct <> old.pct
       or new.currency <> old.currency or new.agent_id <> old.agent_id or new.source_ref <> old.source_ref then
        raise exception 'commission_immutable' using errcode = '42501';
    end if;
    return new;
end $$;
drop trigger if exists agent_commission_guard on private.agent_commissions;
create trigger agent_commission_guard before update on private.agent_commissions for each row execute function private.agent_commission_guard();

-- ---------------------------------------------------------------------------------------------------------------------
-- The money rules.

create or replace function private.agent_pct(p_agent bigint) returns numeric
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(a.commission_pct, (select default_pct from private.agent_settings)) from private.agents a where a.id = p_agent
$$;

-- A paid driver's commission from one payment; null when none is due (no agent, the layer off, first-payment-only and
-- an earlier one exists, the agent revoked, the administration said «not paid»).
create or replace function private.agent_accrue(p_driver uuid, p_source text, p_ref text, p_base bigint, p_currency text)
returns bigint
language plpgsql security definer set search_path = pg_catalog, public as $$
declare s private.agent_settings; a private.agents; v_pct numeric; v_id bigint;
begin
    select * into s from private.agent_settings;
    if not coalesce(s.enabled, false) or p_base is null or p_base <= 0 then return null; end if;
    select ag.* into a from private.agent_attributions t join private.agents ag on ag.id = t.agent_id where t.driver_id = p_driver;
    if a.id is null or a.status = 'revoked' then return null; end if;
    if exists (select 1 from private.agent_payment_state ps where ps.driver_id = p_driver and ps.state = 'not_paid') then return null; end if;
    if not s.every_payment and exists (select 1 from private.agent_commissions c where c.driver_id = p_driver
                                       and c.source in ('transfer', 'manual') and c.status <> 'void') then
        return null;
    end if;
    -- A payment that comes back (the administration's «not paid» undone) keeps the rate it had when it was paid.
    v_pct := coalesce((select c.pct from private.agent_commissions c where c.source = p_source and c.source_ref = p_ref
                       order by c.id desc limit 1), private.agent_pct(a.id));
    insert into private.agent_commissions (agent_id, driver_id, source, source_ref, base_minor, currency, pct, amount_minor, status, available_at)
    values (a.id, p_driver, p_source, p_ref, p_base, p_currency, v_pct, floor(p_base * v_pct / 100)::bigint,
            case when a.status = 'suspended' then 'held' when s.hold_days = 0 then 'payable' else 'pending' end,
            now() + make_interval(days => s.hold_days))
    on conflict do nothing
    returning id into v_id;
    if v_id is not null then
        perform private.tell_admins(array['full', 'payments'], 'عمولة وكيل جديدة',
            format('دفع سائق تابع للوكيل %s، فقُيّدت له عمولة %s.', (select full_name from public.drivers where id = a.driver_id),
                   case when s.hold_days = 0 then 'مستحقة الآن' else format('تستحق بعد %s أيام', s.hold_days) end), 'info');
    end if;
    return v_id;
end $$;

-- A payment that no longer stands: its live row is voided, or, once paid out, answered by a negative adjustment.
create or replace function private.agent_reverse(p_source text, p_ref text, p_why text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare c private.agent_commissions;
begin
    for c in select * from private.agent_commissions where source = p_source and source_ref = p_ref and status <> 'void' for update loop
        if c.status = 'paid' then
            insert into private.agent_commissions (agent_id, driver_id, source, source_ref, base_minor, currency, pct, amount_minor, status, available_at, note)
            values (c.agent_id, c.driver_id, 'adjustment', 'reverse:' || c.id, -c.base_minor, c.currency, c.pct, -c.amount_minor,
                    'payable', now(), left(p_why, 200))
            on conflict do nothing;
        else
            update private.agent_commissions set status = 'void', voided_at = now(), note = left(p_why, 200) where id = c.id;
        end if;
    end loop;
end $$;

-- A transfer approved, or taken back (refunded, cancelled): the agent's row follows it in the same transaction.
create or replace function private.agent_on_payment() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.status = 'approved' and old.status is distinct from 'approved' then
        perform private.agent_accrue(new.driver_id, 'transfer', new.id::text, new.amount_minor, new.currency);
    elsif old.status = 'approved' and new.status <> 'approved' then
        perform private.agent_reverse('transfer', new.id::text, 'payment ' || new.status);
    end if;
    return new;
end $$;
drop trigger if exists agent_on_payment on public.payment_requests;
create trigger agent_on_payment after update of status on public.payment_requests for each row execute function private.agent_on_payment();

-- Hourly: pending rows past their hold become payable while the agent is active; a suspended agent's are held, and
-- come back pending when the agent does.
create or replace function private.agent_mature() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v int;
begin
    update private.agent_commissions c set status = 'held'
    from private.agents a where a.id = c.agent_id and a.status = 'suspended' and c.status = 'pending';
    update private.agent_commissions c set status = 'pending'
    from private.agents a where a.id = c.agent_id and a.status <> 'suspended' and c.status = 'held';
    update private.agent_commissions c set status = 'payable'
    from private.agents a where a.id = c.agent_id and a.status <> 'suspended' and c.status = 'pending' and c.available_at <= now();
    get diagnostics v = row_count;
    return v;
end $$;
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'agent_mature';
        perform cron.schedule('agent_mature', '7 * * * *', 'select private.agent_mature()');
    end if;
end $$;

-- ---------------------------------------------------------------------------------------------------------------------
-- The way in: the link, the install, the account.

create or replace function private.agent_by_slug(p_slug text) returns private.agents
language sql stable security definer set search_path = pg_catalog, public as $$
    select * from private.agents where slug = lower(btrim(coalesce(p_slug, ''))) limit 1
$$;

-- The download page asks whether a link is live; it learns nothing of who the agent is.
create or replace function public.agent_link_status(p_slug text) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object('active', coalesce((select a.status = 'active' and s.enabled
                                                  from private.agent_by_slug(p_slug) a, private.agent_settings s), false))
$$;
revoke all on function public.agent_link_status(text) from public;
grant execute on function public.agent_link_status(text) to anon, authenticated;

-- The agent-apk function counts a download (service role only).
create or replace function public.agent_count_download(p_slug text, p_key_hash text) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.agents;
begin
    a := private.agent_by_slug(p_slug);
    if a.id is null or a.status <> 'active' or coalesce(p_key_hash, '') !~ '^[0-9a-f]{16,64}$' then return false; end if;
    insert into private.agent_downloads (agent_id, key_hash) values (a.id, p_key_hash) on conflict do nothing;
    return true;
end $$;
revoke all on function public.agent_count_download(text, text) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.agent_count_download(text, text) to service_role';
    end if;
end $$;

-- First launch: the app tells which agent's link it came from (before any account). Anonymous, so bounded: an install
-- is kept once, and an agent's installs of one hour are capped.
create or replace function public.agent_install(p_slug text, p_install_id uuid, p_channel text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.agents; v_headers json; v_ip text; v_source text;
begin
    a := private.agent_by_slug(p_slug);
    if a.id is null or a.status <> 'active' or p_install_id is null or p_channel not in ('apk', 'play')
       or not (select enabled from private.agent_settings) then
        return jsonb_build_object('ok', false);
    end if;
    -- Bounded per sender (a daily hash of the address, never the address): one source cannot fill an agent's numbers, and
    -- no cap per agent lets anyone block an agent's real installs.
    begin
        v_headers := nullif(current_setting('request.headers', true), '')::json;
    exception when others then v_headers := null;
    end;
    v_ip := coalesce(nullif(trim(v_headers ->> 'cf-connecting-ip'), ''),
        (regexp_split_to_array(coalesce(v_headers ->> 'x-forwarded-for', ''), '\s*,\s*'))[
            array_length(regexp_split_to_array(coalesce(v_headers ->> 'x-forwarded-for', ''), '\s*,\s*'), 1)], '');
    v_source := left(md5('agent-install|' || trim(v_ip) || '|' || current_date::text), 16);
    if (select count(*) from private.agent_installs i where i.source = v_source and i.seen_at > now() - interval '1 day') >= 10 then
        return jsonb_build_object('ok', false, 'error', 'limited');
    end if;
    insert into private.agent_installs (install_id, agent_id, channel, source) values (p_install_id, a.id, p_channel, v_source) on conflict do nothing;
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.agent_install(text, uuid, text) from public;
grant execute on function public.agent_install(text, uuid, text) to anon, authenticated;

-- The account after the install: attached for good when it is new, unpaid, not the agent and not the agent's own person.
create or replace function private.agent_attach_check(p_driver uuid, a private.agents, p_since timestamptz) returns text
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare d public.drivers;
begin
    select * into d from public.drivers where id = p_driver;
    if d.id is null then return 'no_account'; end if;
    if a.id is null then return 'no_agent'; end if;
    if a.status <> 'active' then return 'agent_not_active'; end if;
    if a.driver_id = p_driver then return 'self'; end if;
    if private.referral_same_person(p_driver, a.driver_id) is not null then return 'same_person'; end if;
    if private.account_blocked(p_driver) then return 'blocked'; end if;
    if exists (select 1 from private.agent_attributions t where t.driver_id = p_driver) then return 'already_attributed'; end if;
    if d.has_ever_paid then return 'already_paid'; end if;
    if p_since is not null and d.created_at < p_since - interval '10 minutes' then return 'account_older_than_install'; end if;
    return null;
end $$;

create or replace function private.agent_attribute(p_driver uuid, a private.agents, p_channel text, p_install uuid, p_by uuid, p_reason text)
returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    -- One at a time per agent, so the agent's own numbering of its drivers never repeats.
    perform pg_advisory_xact_lock(hashtext('agent_attribution:' || a.id));
    insert into private.agent_attributions (driver_id, agent_id, channel, install_id, attributed_by, reason, seq)
    values (p_driver, a.id, p_channel, p_install, p_by, p_reason,
            coalesce((select max(seq) from private.agent_attributions where agent_id = a.id), 0) + 1);
end $$;

create or replace function public.agent_attach(p_install_id uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); i private.agent_installs; a private.agents; v_why text; s private.agent_settings;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'error', 'blocked', 'final', true); end if;
    select * into s from private.agent_settings;
    select * into i from private.agent_installs where install_id = p_install_id for update;
    if i.install_id is null then return jsonb_build_object('ok', false, 'error', 'unknown_install', 'final', true); end if;
    if i.driver_id is not null then
        return jsonb_build_object('ok', i.driver_id = v_uid, 'error', case when i.driver_id <> v_uid then 'install_used' end, 'final', true);
    end if;
    if not s.enabled then return jsonb_build_object('ok', false, 'error', 'disabled'); end if;
    if i.seen_at < now() - make_interval(days => s.window_days) then v_why := 'window_passed'; end if;
    select * into a from private.agents where id = i.agent_id;
    v_why := coalesce(v_why, private.agent_attach_check(v_uid, a, i.seen_at));
    if v_why is not null then
        update private.agent_installs set refusal = v_why where install_id = i.install_id;
        if v_why in ('self', 'same_person') then
            perform private.tell_admins(array['full', 'payments'], 'ربط مرفوض لوكيل',
                format('رُفض ربط حساب بالوكيل %s: %s.', (select full_name from public.drivers where id = a.driver_id),
                       case v_why when 'self' then 'الحساب هو الوكيل نفسه' else 'الحساب والوكيل يشتركان في جوال أو جهاز' end), 'warning');
        end if;
        -- Final for this install: the app stops asking.
        return jsonb_build_object('ok', false, 'error', v_why, 'final', true);
    end if;
    perform private.agent_attribute(v_uid, a, i.channel, i.install_id, null, null);
    update private.agent_installs set driver_id = v_uid, attached_at = now(), refusal = null where install_id = i.install_id;
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.agent_attach(uuid) from public, anon;
grant execute on function public.agent_attach(uuid) to authenticated;

-- ---------------------------------------------------------------------------------------------------------------------
-- The agent's portal: their own numbers, and their drivers in short.

create or replace function private.agent_mask_phone(p_phone text) returns text
language sql immutable as $$
    select case when p_phone is null or length(regexp_replace(p_phone, '\D', '', 'g')) < 6 then null
                else left(regexp_replace(p_phone, '\D', '', 'g'), 2) || '•• ••• ' || right(regexp_replace(p_phone, '\D', '', 'g'), 3) end
$$;

create or replace function private.agent_short_name(p_name text) returns text
language sql immutable as $$
    select case when btrim(coalesce(p_name, '')) = '' then null
                else split_part(btrim(p_name), ' ', 1)
                     || coalesce(' ' || nullif(left(split_part(btrim(p_name), ' ', 2), 1), '') || '.', '') end
$$;

-- The numbers of one agent (portal and administration alike).
create or replace function private.agent_numbers(p_agent bigint, p_since timestamptz default null) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'downloads', (select count(*) from private.agent_downloads d where d.agent_id = p_agent
                      and (p_since is null or d.day >= (p_since at time zone 'utc')::date)),
        'installs', (select count(*) from private.agent_installs i where i.agent_id = p_agent and (p_since is null or i.seen_at >= p_since)),
        'registered', (select count(*) from private.agent_attributions t where t.agent_id = p_agent and (p_since is null or t.attributed_at >= p_since)),
        'paid', (select count(distinct c.driver_id) from private.agent_commissions c where c.agent_id = p_agent
                 and c.source in ('transfer', 'manual') and c.status <> 'void' and (p_since is null or c.created_at >= p_since)),
        'money', coalesce((select jsonb_object_agg(currency, m) from (
                    select currency, jsonb_build_object(
                        'pending', coalesce(sum(amount_minor) filter (where status in ('pending', 'held')), 0),
                        'payable', coalesce(sum(amount_minor) filter (where status = 'payable'), 0),
                        'paid', coalesce(sum(amount_minor) filter (where status = 'paid'), 0)) m
                    from private.agent_commissions where agent_id = p_agent and status <> 'void'
                      and (p_since is null or created_at >= p_since)
                    group by currency) x), '{}'::jsonb))
$$;

create or replace function private.my_agent_row() returns private.agents
language sql stable security definer set search_path = pg_catalog, public as $$
    select a.* from private.agents a where a.driver_id = auth.uid()
      and not private.account_blocked(auth.uid())
      and (a.status <> 'revoked' or exists (select 1 from private.agent_commissions c where c.agent_id = a.id and c.status in ('pending', 'held', 'payable')))
$$;

-- Null when the account is no agent (the portal stays hidden).
create or replace function public.my_agent() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare a private.agents; s private.agent_settings;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return null; end if;
    a := private.my_agent_row();
    if a.id is null then return null; end if;
    select * into s from private.agent_settings;
    return jsonb_build_object(
        'status', a.status, 'link', case when a.status = 'active' then s.link_base || a.slug end,
        'pct', private.agent_pct(a.id), 'hold_days', s.hold_days, 'since', a.granted_at,
        'all', private.agent_numbers(a.id), 'month', private.agent_numbers(a.id, date_trunc('month', now())),
        'today', private.agent_numbers(a.id, date_trunc('day', now())));
end $$;
revoke all on function public.my_agent() from public, anon;
grant execute on function public.my_agent() to authenticated;

-- The agent's drivers, newest first: their number with the agent, a short name, a masked phone, the month, paid or not,
-- and the commission from each. Nothing else of the driver leaves the server.
create or replace function public.my_agent_drivers(p_before integer default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare a private.agents;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return '[]'::jsonb; end if;
    a := private.my_agent_row();
    if a.id is null then return '[]'::jsonb; end if;
    return coalesce((select jsonb_agg(jsonb_build_object(
            'n', t.seq, 'name', private.agent_short_name(d.full_name), 'phone', private.agent_mask_phone(d.phone),
            'month', to_char(t.attributed_at, 'YYYY-MM'),
            'paid', exists (select 1 from private.agent_commissions c where c.driver_id = t.driver_id and c.agent_id = a.id
                            and c.source in ('transfer', 'manual') and c.status <> 'void'),
            'commission', coalesce((select jsonb_object_agg(currency, total) from (select currency, sum(amount_minor) total
                                    from private.agent_commissions c where c.driver_id = t.driver_id and c.agent_id = a.id and c.status <> 'void'
                                    group by currency) m), '{}'::jsonb)) order by t.seq desc)
        from (select * from private.agent_attributions where agent_id = a.id and (p_before is null or seq < p_before)
              order by seq desc limit 50) t
        join public.drivers d on d.id = t.driver_id), '[]'::jsonb);
end $$;
revoke all on function public.my_agent_drivers(integer) from public, anon;
grant execute on function public.my_agent_drivers(integer) to authenticated;

create or replace function public.my_agent_payouts() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare a private.agents;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return '[]'::jsonb; end if;
    a := private.my_agent_row();
    if a.id is null then return '[]'::jsonb; end if;
    return coalesce((select jsonb_agg(jsonb_build_object('currency', currency, 'amount_minor', amount_minor, 'method', method,
                                                         'paid_at', paid_at, 'voided', voided_at is not null) order by paid_at desc)
                     from private.agent_payouts where agent_id = a.id), '[]'::jsonb);
end $$;
revoke all on function public.my_agent_payouts() from public, anon;
grant execute on function public.my_agent_payouts() to authenticated;

-- ---------------------------------------------------------------------------------------------------------------------
-- The administration («الوكلاء»): full administrators and the payments role.

create or replace function private.agent_admin() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if coalesce(public.admin_role(), 'full') not in ('full', 'payments') then raise exception 'not_admin' using errcode = '42501'; end if;
end $$;

-- An administrator never acts on an agency or a driver that is their own account (a payments administrator could
-- otherwise pay themselves); an administrator's account is never an agent.
create or replace function private.agent_not_self(p_agent_driver uuid, p_driver uuid default null) returns void
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if p_agent_driver = auth.uid() or p_driver = auth.uid() then raise exception 'own_account' using errcode = '42501'; end if;
    if p_driver is not null and exists (select 1 from private.agent_attributions t join private.agents a on a.id = t.agent_id
                                        where t.driver_id = p_driver and a.driver_id = auth.uid()) then
        raise exception 'own_account' using errcode = '42501';
    end if;
end $$;

create or replace function public.admin_agents() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare s private.agent_settings;
begin
    perform private.agent_admin();
    select * into s from private.agent_settings;
    return jsonb_build_object(
        'settings', jsonb_build_object('enabled', s.enabled, 'default_pct', s.default_pct, 'every_payment', s.every_payment,
                                       'hold_days', s.hold_days, 'window_days', s.window_days, 'link_base', s.link_base),
        'agents', coalesce((select jsonb_agg(jsonb_build_object(
                'id', a.id, 'driver_id', a.driver_id, 'name', d.full_name, 'phone', d.phone, 'status', a.status,
                'pct', a.commission_pct, 'effective_pct', private.agent_pct(a.id), 'link', s.link_base || a.slug,
                'granted_at', a.granted_at, 'status_reason', a.status_reason, 'numbers', private.agent_numbers(a.id))
                order by a.status = 'active' desc, a.granted_at desc)
            from private.agents a join public.drivers d on d.id = a.driver_id), '[]'::jsonb));
end $$;

create or replace function public.admin_agent_grant(p_driver uuid, p_pct numeric default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.agents;
begin
    perform private.agent_admin();
    if p_pct is not null and (p_pct < 0 or p_pct > 100) then return jsonb_build_object('ok', false, 'error', 'bad_pct'); end if;
    if exists (select 1 from public.admins where user_id = p_driver) then return jsonb_build_object('ok', false, 'error', 'admin_account'); end if;
    if not exists (select 1 from public.drivers where id = p_driver) then return jsonb_build_object('ok', false, 'error', 'no_driver'); end if;
    if private.account_blocked(p_driver) then return jsonb_build_object('ok', false, 'error', 'blocked'); end if;
    perform private.agent_not_self(p_driver);
    select * into a from private.agents where driver_id = p_driver for update;
    if a.id is not null and a.status <> 'revoked' then return jsonb_build_object('ok', false, 'error', 'already_agent'); end if;
    if a.id is not null then
        -- Granted again after a revocation: a new link; the old one stays dead.
        insert into private.agent_retired_slugs (slug) values (a.slug) on conflict do nothing;
        update private.agents set status = 'active', slug = private.new_agent_slug(), commission_pct = p_pct, granted_by = auth.uid(),
                                  granted_at = now(), status_changed_at = now(), status_reason = null where id = a.id;
    else
        insert into private.agents (driver_id, commission_pct, granted_by) values (p_driver, p_pct, auth.uid()) returning * into a;
    end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'agent_grant', p_driver::text, jsonb_build_object('pct', p_pct));
    return jsonb_build_object('ok', true);
end $$;

create or replace function public.admin_agent_set_status(p_agent bigint, p_status text, p_reason text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.agents;
begin
    perform private.agent_admin();
    if p_status not in ('active', 'suspended', 'revoked') then return jsonb_build_object('ok', false, 'error', 'bad_status'); end if;
    if char_length(btrim(coalesce(p_reason, ''))) < 2 then return jsonb_build_object('ok', false, 'error', 'reason_required'); end if;
    select * into a from private.agents where id = p_agent for update;
    if a.id is null then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    perform private.agent_not_self(a.driver_id);
    if a.status = 'revoked' then return jsonb_build_object('ok', false, 'error', 'revoked_grant_again'); end if;
    update private.agents set status = p_status, status_changed_at = now(), status_reason = left(btrim(p_reason), 200) where id = a.id;
    if p_status = 'revoked' then insert into private.agent_retired_slugs (slug) values (a.slug) on conflict do nothing; end if;
    perform private.agent_mature();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'agent_status', a.driver_id::text, jsonb_build_object('from', a.status, 'to', p_status, 'reason', left(p_reason, 200)));
    return jsonb_build_object('ok', true);
end $$;

create or replace function public.admin_agent_set_pct(p_agent bigint, p_pct numeric) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.agents;
begin
    perform private.agent_admin();
    if p_pct is not null and (p_pct < 0 or p_pct > 100) then return jsonb_build_object('ok', false, 'error', 'bad_pct'); end if;
    perform private.agent_not_self((select driver_id from private.agents where id = p_agent));
    update private.agents set commission_pct = p_pct where id = p_agent returning * into a;
    if a.id is null then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'agent_pct', a.driver_id::text, jsonb_build_object('pct', p_pct));
    return jsonb_build_object('ok', true);
end $$;

create or replace function public.admin_agent_settings(p jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform private.agent_admin();
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    update private.agent_settings set
        enabled = coalesce((p ->> 'enabled')::boolean, enabled),
        default_pct = coalesce((p ->> 'default_pct')::numeric, default_pct),
        every_payment = coalesce((p ->> 'every_payment')::boolean, every_payment),
        hold_days = coalesce((p ->> 'hold_days')::int, hold_days),
        window_days = coalesce((p ->> 'window_days')::int, window_days),
        link_base = coalesce(p ->> 'link_base', link_base),
        updated_at = now(), updated_by = auth.uid();
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'agent_settings', null, p);
    return jsonb_build_object('ok', true);
exception when check_violation or invalid_text_representation or numeric_value_out_of_range then
    return jsonb_build_object('ok', false, 'error', 'invalid');
end $$;

-- One agent in full (the administration sees the drivers whole).
create or replace function public.admin_agent_detail(p_agent bigint) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare a private.agents; s private.agent_settings;
begin
    perform private.agent_admin();
    select * into a from private.agents where id = p_agent;
    if a.id is null then return null; end if;
    select * into s from private.agent_settings;
    return jsonb_build_object(
        'id', a.id, 'driver_id', a.driver_id, 'name', (select full_name from public.drivers where id = a.driver_id),
        'status', a.status, 'pct', a.commission_pct, 'effective_pct', private.agent_pct(a.id), 'link', s.link_base || a.slug,
        'numbers', private.agent_numbers(a.id), 'month', private.agent_numbers(a.id, date_trunc('month', now())),
        'drivers', coalesce((select jsonb_agg(jsonb_build_object('driver_id', t.driver_id, 'n', t.seq, 'name', d.full_name, 'phone', d.phone,
                'channel', t.channel, 'attributed_at', t.attributed_at, 'state', ps.state,
                'paid', exists (select 1 from private.agent_commissions c where c.driver_id = t.driver_id and c.source in ('transfer', 'manual') and c.status <> 'void'))
                order by t.seq desc)
            from private.agent_attributions t join public.drivers d on d.id = t.driver_id
            left join private.agent_payment_state ps on ps.driver_id = t.driver_id where t.agent_id = a.id), '[]'::jsonb),
        'commissions', coalesce((select jsonb_agg(jsonb_build_object('id', c.id, 'driver_id', c.driver_id, 'source', c.source,
                'base_minor', c.base_minor, 'currency', c.currency, 'pct', c.pct, 'amount_minor', c.amount_minor, 'status', c.status,
                'available_at', c.available_at, 'created_at', c.created_at, 'note', c.note) order by c.created_at desc)
            from (select * from private.agent_commissions where agent_id = a.id order by created_at desc limit 300) c), '[]'::jsonb),
        'payouts', coalesce((select jsonb_agg(jsonb_build_object('id', p.id, 'currency', p.currency, 'amount_minor', p.amount_minor,
                'method', p.method, 'reference', p.reference, 'note', p.note, 'paid_at', p.paid_at, 'voided', p.voided_at is not null)
                order by p.paid_at desc) from private.agent_payouts p where p.agent_id = a.id), '[]'::jsonb));
end $$;

-- «Paid / not paid» for a driver of an agent. «paid» with an amount records a payment made outside the transfers.
create or replace function public.admin_agent_driver_paid(p_driver uuid, p_state text, p_amount_minor bigint default null,
                                                          p_currency text default null, p_reason text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record;
begin
    perform private.agent_admin();
    if not exists (select 1 from private.agent_attributions where driver_id = p_driver) then return jsonb_build_object('ok', false, 'error', 'not_attributed'); end if;
    if p_state not in ('paid', 'not_paid', 'auto') then return jsonb_build_object('ok', false, 'error', 'bad_state'); end if;
    perform private.agent_not_self(null, p_driver);
    -- A payment recorded by hand creates money: the full administration's alone.
    if p_state = 'paid' and coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    if char_length(btrim(coalesce(p_reason, ''))) < 2 then return jsonb_build_object('ok', false, 'error', 'reason_required'); end if;
    if p_state = 'not_paid' then
        insert into private.agent_payment_state (driver_id, state, reason, decided_by) values (p_driver, 'not_paid', left(p_reason, 200), auth.uid())
        on conflict (driver_id) do update set state = 'not_paid', reason = excluded.reason, decided_by = excluded.decided_by, decided_at = now();
        for r in select distinct source, source_ref from private.agent_commissions where driver_id = p_driver and source in ('transfer', 'manual') and status <> 'void' loop
            perform private.agent_reverse(r.source, r.source_ref, 'not paid: ' || p_reason);
        end loop;
    elsif p_state = 'paid' then
        if p_amount_minor is null or p_amount_minor <= 0 or p_currency not in ('SAR', 'JOD') then
            return jsonb_build_object('ok', false, 'error', 'amount_required');
        end if;
        delete from private.agent_payment_state where driver_id = p_driver;
        insert into private.agent_payment_state (driver_id, state, reason, decided_by) values (p_driver, 'paid', left(p_reason, 200), auth.uid());
        perform private.agent_accrue(p_driver, 'manual', 'manual:' || gen_random_uuid(), p_amount_minor, p_currency);
    else
        -- Back to the payments as they are: every approved transfer that has no live row gets one again.
        delete from private.agent_payment_state where driver_id = p_driver;
        for r in select id, amount_minor, currency from public.payment_requests where driver_id = p_driver and status = 'approved' order by reviewed_at loop
            perform private.agent_accrue(p_driver, 'transfer', r.id::text, r.amount_minor, r.currency);
        end loop;
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'agent_driver_paid', p_driver::text, jsonb_build_object('state', p_state, 'amount_minor', p_amount_minor, 'currency', p_currency, 'reason', left(p_reason, 200)));
    return jsonb_build_object('ok', true);
end $$;

-- A driver tied to an agent by hand (the rare install the link did not name), with the same rules and a reason.
create or replace function public.admin_agent_attach(p_driver uuid, p_agent bigint, p_reason text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.agents; v_why text;
begin
    perform private.agent_admin();
    if char_length(btrim(coalesce(p_reason, ''))) < 2 then return jsonb_build_object('ok', false, 'error', 'reason_required'); end if;
    select * into a from private.agents where id = p_agent;
    perform private.agent_not_self(a.driver_id, p_driver);
    v_why := private.agent_attach_check(p_driver, a, null);
    if v_why is not null then return jsonb_build_object('ok', false, 'error', v_why); end if;
    perform private.agent_attribute(p_driver, a, 'manual', null, auth.uid(), left(btrim(p_reason), 200));
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'agent_attach', p_driver::text, jsonb_build_object('agent', a.driver_id, 'reason', left(p_reason, 200)));
    return jsonb_build_object('ok', true);
end $$;

-- A payout: every payable row of one currency, closed with it in one transaction; nothing else moves meanwhile.
create or replace function public.admin_agent_payout(p_agent bigint, p_currency text, p_method text, p_reference text default null, p_note text default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.agents; v_total bigint; v_id bigint;
begin
    perform private.agent_admin();
    select * into a from private.agents where id = p_agent for update;
    if a.id is null then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    perform private.agent_not_self(a.driver_id);
    if p_currency not in ('SAR', 'JOD') or char_length(btrim(coalesce(p_method, ''))) < 2 then return jsonb_build_object('ok', false, 'error', 'invalid'); end if;
    perform private.agent_mature();
    select coalesce(sum(amount_minor), 0) into v_total from private.agent_commissions
    where agent_id = a.id and currency = p_currency and status = 'payable';
    if v_total <= 0 then return jsonb_build_object('ok', false, 'error', 'nothing_payable'); end if;
    insert into private.agent_payouts (agent_id, currency, amount_minor, method, reference, note, created_by)
    values (a.id, p_currency, v_total, btrim(p_method), nullif(btrim(coalesce(p_reference, '')), ''), nullif(btrim(coalesce(p_note, '')), ''), auth.uid())
    returning id into v_id;
    update private.agent_commissions set status = 'paid', payout_id = v_id where agent_id = a.id and currency = p_currency and status = 'payable';
    insert into public.driver_notifications (driver_id, title, body, kind)
    values (a.driver_id, 'صُرفت مستحقاتك', format('صُرف لك %s %s من عمولات الوكالة. التفاصيل في «بوابة الوكيل».',
            case p_currency when 'JOD' then to_char(v_total / 1000.0, 'FM999999990.000') else to_char(v_total / 100.0, 'FM999999990.00') end,
            p_currency), 'success');
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'agent_payout', a.driver_id::text, jsonb_build_object('payout', v_id, 'amount_minor', v_total, 'currency', p_currency));
    return jsonb_build_object('ok', true, 'payout', v_id, 'amount_minor', v_total);
end $$;

-- A payout recorded by mistake: its rows payable again.
create or replace function public.admin_agent_payout_void(p_payout bigint, p_reason text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare p private.agent_payouts;
begin
    perform private.agent_admin();
    if char_length(btrim(coalesce(p_reason, ''))) < 2 then return jsonb_build_object('ok', false, 'error', 'reason_required'); end if;
    select * into p from private.agent_payouts where id = p_payout for update;
    if p.id is null or p.voided_at is not null then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    perform private.agent_not_self((select driver_id from private.agents where id = p.agent_id));
    update private.agent_payouts set voided_at = now(), voided_by = auth.uid(), void_reason = left(btrim(p_reason), 200) where id = p.id;
    update private.agent_commissions set status = 'payable', payout_id = null where payout_id = p.id;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'agent_payout_void', p.id::text, jsonb_build_object('reason', left(p_reason, 200)));
    return jsonb_build_object('ok', true);
end $$;

do $$
declare f text;
begin
    foreach f in array array['admin_agents()', 'admin_agent_grant(uuid, numeric)', 'admin_agent_set_status(bigint, text, text)',
        'admin_agent_set_pct(bigint, numeric)', 'admin_agent_settings(jsonb)', 'admin_agent_detail(bigint)',
        'admin_agent_driver_paid(uuid, text, bigint, text, text)', 'admin_agent_attach(uuid, bigint, text)',
        'admin_agent_payout(bigint, text, text, text, text)', 'admin_agent_payout_void(bigint, text)'] loop
        execute format('revoke all on function public.%s from public, anon', f);
        execute format('grant execute on function public.%s to authenticated', f);
    end loop;
end $$;

-- The payments role reaches the agents (0124's list); a full administrator reaches everything already.
insert into private.admin_role_functions (role, fn) values
    ('payments', 'admin_agents'), ('payments', 'admin_agent_grant'), ('payments', 'admin_agent_set_status'),
    ('payments', 'admin_agent_set_pct'), ('payments', 'admin_agent_detail'), ('payments', 'admin_agent_driver_paid'),
    ('payments', 'admin_agent_attach'), ('payments', 'admin_agent_payout'), ('payments', 'admin_agent_payout_void')
on conflict do nothing;

-- The administration's notices of agents open the agents' page (0208).
create or replace function private.admin_notice_categories() returns text[]
language sql immutable as $$
    select array['autoheal', 'engine', 'payments', 'support', 'drivers', 'system', 'agents']
$$;
create or replace function private.admin_notice_target(p_title text) returns text
language sql immutable as $$
    select case
        when p_title like '%وكيل%' then 'agents'
        when p_title like '%تحويل%' then 'payments'
        when p_title like '%رسالة دعم%' then 'support'
        when p_title like '%سائق سبّاق عنده متوقف%' then 'drivers'
        when p_title like '%مهمة مجدولة%' or p_title like '%قاعدة البيانات%' or p_title like '%دوال الخادم%'
             or p_title like '%إشعارات فورية%' then 'system'
        when p_title like '%إصلاح%' or p_title like '%ملف الشاشة%' or p_title like '%ملف شاشة%' or p_title like '%يعالج نسخة%'
             or p_title like '%إشعارات عروض%' or p_title like '%القبول من إشعار%' then 'autoheal'
        when p_title like '%سياسة%' or p_title like '%ضبط تلقائي%' or p_title like '%المحرك%' then 'engine'
        else null end
$$;
