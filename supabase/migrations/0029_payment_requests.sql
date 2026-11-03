-- 0029: paying by bank transfer, as the reference app does (owner, 2026-11-03).
--
-- The driver picks a plan (1, 3 or 12 months, or any number of months up to 24), transfers the
-- amount to the IBAN the administration set, and sends the transfer reference from the app; or
-- asks on WhatsApp. The administration approves or rejects the request in the app: approval adds
-- the months to the subscription exactly as an activation code does (from the later of now and
-- the current end), and both outcomes reach the driver as a notification. Prices are computed on
-- the server: monthly price x months, less the larger of the plan's discount and a running promo.

alter table public.commercial_policy
    add column if not exists discount_month   smallint not null default 0 check (discount_month between 0 and 90),
    add column if not exists discount_quarter smallint not null default 0 check (discount_quarter between 0 and 90),
    add column if not exists discount_year    smallint not null default 0 check (discount_year between 0 and 90),
    add column if not exists promo_pct        smallint not null default 0 check (promo_pct between 0 and 90),
    add column if not exists promo_ends_at    timestamptz,
    add column if not exists promo_message    text check (promo_message is null or char_length(promo_message) <= 120),
    add column if not exists bank_iban        text check (bank_iban is null or bank_iban ~ '^SA[0-9]{2}[0-9A-Z]{20}$'),
    add column if not exists bank_account_name text check (bank_account_name is null or char_length(btrim(bank_account_name)) between 2 and 80),
    add column if not exists bank_name        text check (bank_name is null or char_length(btrim(bank_name)) between 2 and 60),
    add column if not exists bank_note        text check (bank_note is null or char_length(bank_note) <= 300),
    add column if not exists transfer_enabled boolean not null default false;

create table if not exists public.payment_requests (
    id                 bigserial primary key,
    driver_id          uuid not null references public.drivers (id) on delete cascade,
    months             smallint not null check (months between 1 and 24),
    amount_minor       integer not null check (amount_minor between 1 and 100000000),
    currency           text not null default 'SAR',
    discount_pct       smallint not null default 0,
    transfer_reference text not null check (transfer_reference ~ '^[A-Za-z0-9-]{3,40}$'),
    status             text not null default 'pending' check (status in ('pending', 'approved', 'rejected')),
    admin_note         text check (admin_note is null or char_length(admin_note) <= 200),
    created_at         timestamptz not null default now(),
    reviewed_at        timestamptz,
    reviewed_by        uuid references auth.users (id) on delete set null
);
create unique index if not exists payment_requests_one_pending on public.payment_requests (driver_id) where status = 'pending';
-- A transfer reference pays once: two requests sent at the same moment cannot both hold it.
create unique index if not exists payment_requests_reference_once on public.payment_requests (transfer_reference) where status <> 'rejected';
create index if not exists payment_requests_status_time on public.payment_requests (status, created_at desc);
alter table public.payment_requests enable row level security;
revoke all on public.payment_requests from public, anon, authenticated;

-- The discount a plan of [p_months] gets now: the larger of its own and a running promo.
create or replace function private.plan_discount(p public.commercial_policy, p_months integer) returns integer
language sql stable set search_path = pg_catalog, public as $$
    select greatest(
        case when p_months >= 12 then p.discount_year when p_months >= 3 then p.discount_quarter else p.discount_month end,
        case when p.promo_ends_at is not null and p.promo_ends_at > now() then p.promo_pct else 0 end)::int
$$;

create or replace function private.plan_amount(p public.commercial_policy, p_months integer) returns integer
language sql stable set search_path = pg_catalog, public as $$
    select greatest(1, round(p.price_minor::numeric * p_months * (100 - private.plan_discount(p, p_months)) / 100))::int
$$;
revoke all on function private.plan_discount(public.commercial_policy, integer) from public, anon, authenticated;
revoke all on function private.plan_amount(public.commercial_policy, integer) from public, anon, authenticated;

-- What a signed-in driver sees on the subscription page: plans, bank details, WhatsApp, their requests.
create or replace function public.payment_offer() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); p public.commercial_policy;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    select * into p from public.commercial_policy where singleton;
    return jsonb_build_object(
        'enabled', p.transfer_enabled and p.bank_iban is not null and p.bank_account_name is not null,
        'currency', p.currency,
        'month_minor', p.price_minor,
        'plans', (select jsonb_agg(jsonb_build_object('months', m, 'amount_minor', private.plan_amount(p, m),
                    'full_minor', p.price_minor * m, 'discount_pct', private.plan_discount(p, m)) order by m)
                  from unnest(array[1, 3, 12]) m),
        'promo_message', case when p.promo_ends_at > now() then p.promo_message end,
        'promo_ends_at', case when p.promo_ends_at > now() then p.promo_ends_at end,
        'iban', p.bank_iban, 'account_name', p.bank_account_name, 'bank_name', p.bank_name, 'note', p.bank_note,
        'whatsapp', p.admin_whatsapp,
        'requests', coalesce((select jsonb_agg(jsonb_build_object('id', r.id, 'months', r.months, 'amount_minor', r.amount_minor,
                    'reference', r.transfer_reference, 'status', r.status, 'note', r.admin_note, 'created_at', r.created_at)
                    order by r.created_at desc)
                  from (select * from public.payment_requests where driver_id = v_uid order by created_at desc limit 5) r), '[]'::jsonb));
end $$;
revoke all on function public.payment_offer() from public, anon;
grant execute on function public.payment_offer() to authenticated;

-- The driver's request: the amount is the server's, never the phone's; one pending request at a time.
create or replace function public.submit_payment_request(p_months integer, p_reference text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); p public.commercial_policy; v_ref text; v_id bigint; v_status text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    select status::text into v_status from public.drivers where id = v_uid;
    if v_status is null then return jsonb_build_object('ok', false, 'error', 'no_driver'); end if;
    if v_status in ('rejected', 'banned') then return jsonb_build_object('ok', false, 'error', v_status); end if;
    select * into p from public.commercial_policy where singleton;
    if not (p.transfer_enabled and p.bank_iban is not null) then return jsonb_build_object('ok', false, 'error', 'transfer_off'); end if;
    if p_months is null or p_months not between 1 and 24 then return jsonb_build_object('ok', false, 'error', 'bad_months'); end if;
    v_ref := upper(regexp_replace(coalesce(p_reference, ''), '[[:space:]]', '', 'g'));
    if v_ref !~ '^[A-Z0-9-]{3,40}$' then return jsonb_build_object('ok', false, 'error', 'bad_reference'); end if;
    if exists (select 1 from public.payment_requests where driver_id = v_uid and status = 'pending') then
        return jsonb_build_object('ok', false, 'error', 'pending_exists');
    end if;
    if (select count(*) from public.payment_requests where driver_id = v_uid and created_at > now() - interval '1 day') >= 5 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    if exists (select 1 from public.payment_requests where transfer_reference = v_ref and status <> 'rejected') then
        return jsonb_build_object('ok', false, 'error', 'reference_used');
    end if;
    begin
        insert into public.payment_requests (driver_id, months, amount_minor, currency, discount_pct, transfer_reference)
        values (v_uid, p_months, private.plan_amount(p, p_months), p.currency, private.plan_discount(p, p_months), v_ref)
        returning id into v_id;
    exception when unique_violation then
        -- The checks above raced a concurrent request; the indexes decide.
        return jsonb_build_object('ok', false, 'error', case when exists (select 1 from public.payment_requests
            where transfer_reference = v_ref and status <> 'rejected') then 'reference_used' else 'pending_exists' end);
    end;
    insert into public.audit_log (actor, action, target, detail)
    values (v_uid, 'payment_requested', v_id::text, jsonb_build_object('months', p_months));
    return jsonb_build_object('ok', true, 'id', v_id);
end $$;
revoke all on function public.submit_payment_request(integer, text) from public, anon;
grant execute on function public.submit_payment_request(integer, text) to authenticated;

create or replace function public.admin_payment_requests(p_status text default 'pending') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', r.id, 'driver_id', r.driver_id, 'name', d.full_name, 'phone', d.phone,
            'months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency, 'discount_pct', r.discount_pct,
            'reference', r.transfer_reference, 'status', r.status, 'note', r.admin_note,
            'created_at', r.created_at, 'reviewed_at', r.reviewed_at, 'pro_until', d.pro_until) order by r.created_at desc)
        from (select * from public.payment_requests
              where p_status is null or status = p_status order by created_at desc limit 200) r
        join public.drivers d on d.id = r.driver_id), '[]'::jsonb);
end $$;
revoke all on function public.admin_payment_requests(text) from public, anon;
grant execute on function public.admin_payment_requests(text) to authenticated;

-- Approve: the months join the subscription like an activation code; reject: the driver is told.
create or replace function public.admin_review_payment(p_id bigint, p_approve boolean, p_note text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r public.payment_requests; v_days integer; v_until timestamptz; v_note text := nullif(btrim(coalesce(p_note, '')), '');
begin
    perform public.require_admin();
    if p_approve is null or (v_note is not null and char_length(v_note) > 200) then
        raise exception 'bad_review' using errcode = '22023';
    end if;
    select * into r from public.payment_requests where id = p_id for update;
    if not found then raise exception 'no_request' using errcode = '22023'; end if;
    if r.status <> 'pending' then return jsonb_build_object('ok', false, 'error', 'already_' || r.status); end if;
    update public.payment_requests set status = case when p_approve then 'approved' else 'rejected' end,
        admin_note = v_note, reviewed_at = now(), reviewed_by = auth.uid() where id = p_id;
    if p_approve then
        select subscription_days * r.months into v_days from public.commercial_policy where singleton;
        update public.drivers
        set pro_until = greatest(now(), coalesce(pro_until, now())) + make_interval(days => v_days),
            status = case when status in ('rejected', 'banned') then status else 'active' end
        where id = r.driver_id
        returning pro_until into v_until;
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تمت الموافقة على اشتراكك',
            'فُعّل اشتراكك ' || r.months || ' شهر حتى ' || to_char(v_until at time zone 'Asia/Riyadh', 'YYYY-MM-DD') || '. Your subscription is active.',
            'success', 'open_account', auth.uid());
    else
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'لم تُقبل حوالتك',
            coalesce(v_note, 'تعذّر التحقق من الحوالة. تواصل مع الدعم.') || ' Your transfer was not accepted.',
            'warning', 'open_account', auth.uid());
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), case when p_approve then 'payment_approved' else 'payment_rejected' end, r.driver_id::text,
        jsonb_build_object('request', r.id, 'months', r.months, 'amount_minor', r.amount_minor));
    return jsonb_build_object('ok', true, 'pro_until', v_until);
end $$;
revoke all on function public.admin_review_payment(bigint, boolean, text) from public, anon;
grant execute on function public.admin_review_payment(bigint, boolean, text) to authenticated;

create or replace function private.payment_settings() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object('transfer_enabled', transfer_enabled, 'iban', bank_iban, 'account_name', bank_account_name,
        'bank_name', bank_name, 'note', bank_note, 'discount_month', discount_month, 'discount_quarter', discount_quarter,
        'discount_year', discount_year, 'promo_pct', promo_pct, 'promo_ends_at', promo_ends_at, 'promo_message', promo_message,
        'pending', (select count(*) from public.payment_requests where status = 'pending'))
    from public.commercial_policy where singleton
$$;
revoke all on function private.payment_settings() from public, anon, authenticated;

create or replace function public.admin_payment_settings() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return private.payment_settings();
end $$;
revoke all on function public.admin_payment_settings() from public, anon;
grant execute on function public.admin_payment_settings() to authenticated;

-- The administration's payment settings (bank, plans, promo), validated by the table's own checks.
create or replace function public.admin_set_payment_settings(p jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p is null or jsonb_typeof(p) <> 'object' then raise exception 'bad_settings' using errcode = '22023'; end if;
    update public.commercial_policy set
        transfer_enabled  = coalesce((p ->> 'transfer_enabled')::boolean, transfer_enabled),
        bank_iban         = case when p ? 'iban' then nullif(upper(regexp_replace(p ->> 'iban', '[[:space:]]', '', 'g')), '') else bank_iban end,
        bank_account_name = case when p ? 'account_name' then nullif(btrim(p ->> 'account_name'), '') else bank_account_name end,
        bank_name         = case when p ? 'bank_name' then nullif(btrim(p ->> 'bank_name'), '') else bank_name end,
        bank_note         = case when p ? 'note' then nullif(btrim(p ->> 'note'), '') else bank_note end,
        discount_month    = coalesce((p ->> 'discount_month')::smallint, discount_month),
        discount_quarter  = coalesce((p ->> 'discount_quarter')::smallint, discount_quarter),
        discount_year     = coalesce((p ->> 'discount_year')::smallint, discount_year),
        promo_pct         = coalesce((p ->> 'promo_pct')::smallint, promo_pct),
        promo_ends_at     = case when p ? 'promo_ends_at' then (p ->> 'promo_ends_at')::timestamptz else promo_ends_at end,
        promo_message     = case when p ? 'promo_message' then nullif(btrim(p ->> 'promo_message'), '') else promo_message end,
        updated_at        = now()
    where singleton;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'set_payment_settings', 'commercial_policy', p - 'iban');
    return private.payment_settings();
end $$;
revoke all on function public.admin_set_payment_settings(jsonb) from public, anon;
grant execute on function public.admin_set_payment_settings(jsonb) to authenticated;
