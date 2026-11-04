-- 0029: paying by bank transfer, as the reference app does (owner, 2026-11-03).
--
-- Each country (Saudi Arabia, Jordan) has its own settings: currency, a price for one month,
-- three months and a year, a discount per plan, a timed promo with its message, the IBAN, the
-- CliQ alias (Jordan), the beneficiary, the bank, a note and the WhatsApp number. A driver's
-- country comes from their phone number (Saudi Arabia when there is none). The driver picks a
-- plan (or 1-24 months), transfers, and sends the transfer reference with an optional photo of
-- the receipt; or asks on WhatsApp. The administration approves or rejects in the app: approval
-- adds the months to the subscription (from the later of now and the current end), and both
-- outcomes reach the driver as a notification. Every amount is the server's, never the phone's.
-- Receipts sit in the private bucket «receipts» under the driver's own folder, readable only by
-- that driver and the administration. Amounts are in hundredths of the currency.

create table if not exists public.payment_settings (
    country           text primary key check (country in ('SA', 'JO')),
    currency          text not null check (currency in ('SAR', 'JOD')),
    enabled           boolean not null default false,
    price_month       integer not null check (price_month between 1 and 10000000),
    price_quarter     integer check (price_quarter is null or price_quarter between 1 and 30000000),
    price_year        integer check (price_year is null or price_year between 1 and 120000000),
    discount_month    smallint not null default 0 check (discount_month between 0 and 90),
    discount_quarter  smallint not null default 0 check (discount_quarter between 0 and 90),
    discount_year     smallint not null default 0 check (discount_year between 0 and 90),
    promo_pct         smallint not null default 0 check (promo_pct between 0 and 90),
    promo_ends_at     timestamptz,
    promo_message     text check (promo_message is null or char_length(promo_message) <= 120),
    iban              text,
    cliq              text check (cliq is null or cliq ~ '^[A-Za-z0-9._-]{3,40}$'),
    account_name      text check (account_name is null or char_length(btrim(account_name)) between 2 and 80),
    bank_name         text check (bank_name is null or char_length(btrim(bank_name)) between 2 and 60),
    note              text check (note is null or char_length(note) <= 300),
    whatsapp          text check (whatsapp is null or whatsapp ~ '^[1-9][0-9]{7,14}$'),
    updated_at        timestamptz not null default now(),
    -- Saudi IBAN: SA + 22; Jordanian IBAN: JO + 28.
    check (iban is null or (country = 'SA' and iban ~ '^SA[0-9]{2}[0-9A-Z]{20}$') or (country = 'JO' and iban ~ '^JO[0-9]{2}[A-Z]{4}[0-9A-Z]{22}$')),
    check (currency = case country when 'SA' then 'SAR' else 'JOD' end)
);
alter table public.payment_settings enable row level security;
revoke all on public.payment_settings from public, anon, authenticated;

-- Saudi Arabia starts from today's offer (price and WhatsApp); Jordan starts off. Both stay off
-- until the administration enters the bank details and switches them on.
insert into public.payment_settings (country, currency, price_month, whatsapp)
select 'SA', 'SAR', p.price_minor, p.admin_whatsapp from public.commercial_policy p where p.singleton
on conflict (country) do nothing;
insert into public.payment_settings (country, currency, price_month) values ('JO', 'JOD', 1000)
on conflict (country) do nothing;

create table if not exists public.payment_requests (
    id                 bigserial primary key,
    driver_id          uuid not null references public.drivers (id) on delete cascade,
    country            text not null default 'SA' check (country in ('SA', 'JO')),
    months             smallint not null check (months between 1 and 24),
    amount_minor       integer not null check (amount_minor between 1 and 120000000),
    currency           text not null default 'SAR' check (currency in ('SAR', 'JOD')),
    discount_pct       smallint not null default 0,
    transfer_reference text not null check (transfer_reference ~ '^[A-Za-z0-9-]{3,40}$'),
    receipt_path       text check (receipt_path is null or receipt_path ~ '^[0-9a-f-]{36}/[0-9a-f-]{36}\.jpg$'),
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

-- The driver's country for payments: Jordan for a +962 number, Saudi Arabia otherwise.
create or replace function private.payment_country(p_driver uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(nullif(private.zone_country(d.phone), 'SA'), 'SA')
    from public.drivers d where d.id = p_driver
$$;
revoke all on function private.payment_country(uuid) from public, anon, authenticated;

-- A plan's discount now: the larger of its own and a running promo. A custom length takes the
-- discount of the largest plan it reaches (1, 3 or 12 months).
create or replace function private.plan_discount(s public.payment_settings, p_months integer) returns integer
language sql stable set search_path = pg_catalog, public as $$
    select greatest(
        case when p_months >= 12 then s.discount_year when p_months >= 3 then s.discount_quarter else s.discount_month end,
        case when s.promo_ends_at is not null and s.promo_ends_at > now() then s.promo_pct else 0 end)::int
$$;

-- A plan's price before discount: its own when set (3 and 12 months), else the month price x months.
create or replace function private.plan_base(s public.payment_settings, p_months integer) returns integer
language sql stable set search_path = pg_catalog, public as $$
    select case
        when p_months = 3 and s.price_quarter is not null then s.price_quarter
        when p_months = 12 and s.price_year is not null then s.price_year
        else s.price_month * p_months end
$$;

create or replace function private.plan_amount(s public.payment_settings, p_months integer) returns integer
language sql stable set search_path = pg_catalog, public as $$
    select greatest(1, round(private.plan_base(s, p_months)::numeric * (100 - private.plan_discount(s, p_months)) / 100))::int
$$;
revoke all on function private.plan_discount(public.payment_settings, integer) from public, anon, authenticated;
revoke all on function private.plan_base(public.payment_settings, integer) from public, anon, authenticated;
revoke all on function private.plan_amount(public.payment_settings, integer) from public, anon, authenticated;

-- What a signed-in driver sees on the subscription page: their country's plans, bank details,
-- WhatsApp, the promo and its end, and their last requests.
create or replace function public.payment_offer() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); s public.payment_settings; v_country text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    v_country := coalesce(private.payment_country(v_uid), 'SA');
    select * into s from public.payment_settings where country = v_country;
    return jsonb_build_object(
        'country', v_country,
        'enabled', coalesce(s.enabled and s.account_name is not null and (s.iban is not null or s.cliq is not null), false),
        'currency', s.currency,
        'month_minor', s.price_month,
        'plans', (select jsonb_agg(jsonb_build_object('months', m, 'amount_minor', private.plan_amount(s, m),
                    'full_minor', private.plan_base(s, m), 'discount_pct', private.plan_discount(s, m)) order by m)
                  from unnest(array[1, 3, 12]) m),
        'promo_pct', case when s.promo_ends_at > now() then s.promo_pct else 0 end,
        'promo_message', case when s.promo_ends_at > now() then s.promo_message end,
        'promo_ends_at', case when s.promo_ends_at > now() then s.promo_ends_at end,
        'iban', s.iban, 'cliq', s.cliq, 'account_name', s.account_name, 'bank_name', s.bank_name, 'note', s.note,
        'whatsapp', s.whatsapp,
        'requests', coalesce((select jsonb_agg(jsonb_build_object('id', r.id, 'months', r.months, 'amount_minor', r.amount_minor,
                    'currency', r.currency, 'reference', r.transfer_reference, 'status', r.status, 'note', r.admin_note,
                    'created_at', r.created_at, 'reviewed_at', r.reviewed_at) order by r.created_at desc)
                  from (select * from public.payment_requests where driver_id = v_uid order by created_at desc limit 5) r), '[]'::jsonb));
end $$;
revoke all on function public.payment_offer() from public, anon;
grant execute on function public.payment_offer() to authenticated;

-- The driver's request: the amount is the server's; one pending request at a time; a reference once.
create or replace function public.submit_payment_request(p_months integer, p_reference text, p_receipt_path text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); s public.payment_settings; v_ref text; v_id bigint; v_status text; v_country text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    select status::text into v_status from public.drivers where id = v_uid;
    if v_status is null then return jsonb_build_object('ok', false, 'error', 'no_driver'); end if;
    if v_status in ('rejected', 'banned') then return jsonb_build_object('ok', false, 'error', v_status); end if;
    v_country := coalesce(private.payment_country(v_uid), 'SA');
    select * into s from public.payment_settings where country = v_country;
    if not coalesce(s.enabled and s.account_name is not null and (s.iban is not null or s.cliq is not null), false) then
        return jsonb_build_object('ok', false, 'error', 'transfer_off');
    end if;
    if p_months is null or p_months not between 1 and 24 then return jsonb_build_object('ok', false, 'error', 'bad_months'); end if;
    v_ref := upper(regexp_replace(coalesce(p_reference, ''), '[[:space:]]', '', 'g'));
    if v_ref !~ '^[A-Z0-9-]{3,40}$' then return jsonb_build_object('ok', false, 'error', 'bad_reference'); end if;
    -- A receipt is the driver's own upload: their folder, one photo name, nothing else.
    if p_receipt_path is not null and p_receipt_path !~ ('^' || v_uid::text || '/[0-9a-f-]{36}\.jpg$') then
        return jsonb_build_object('ok', false, 'error', 'bad_receipt');
    end if;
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
        insert into public.payment_requests (driver_id, country, months, amount_minor, currency, discount_pct, transfer_reference, receipt_path)
        values (v_uid, v_country, p_months, private.plan_amount(s, p_months), s.currency, private.plan_discount(s, p_months), v_ref, p_receipt_path)
        returning id into v_id;
    exception when unique_violation then
        -- The checks above raced a concurrent request; the indexes decide.
        return jsonb_build_object('ok', false, 'error', case when exists (select 1 from public.payment_requests
            where transfer_reference = v_ref and status <> 'rejected') then 'reference_used' else 'pending_exists' end);
    end;
    insert into public.audit_log (actor, action, target, detail)
    values (v_uid, 'payment_requested', v_id::text, jsonb_build_object('months', p_months, 'country', v_country));
    return jsonb_build_object('ok', true, 'id', v_id);
end $$;
revoke all on function public.submit_payment_request(integer, text, text) from public, anon;
grant execute on function public.submit_payment_request(integer, text, text) to authenticated;

create or replace function public.admin_payment_requests(p_status text default 'pending') returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', r.id, 'driver_id', r.driver_id, 'name', d.full_name, 'phone', d.phone,
            'country', r.country, 'months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency, 'discount_pct', r.discount_pct,
            'reference', r.transfer_reference, 'receipt', r.receipt_path, 'status', r.status, 'note', r.admin_note,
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
declare r public.payment_requests; v_until timestamptz; v_note text := nullif(btrim(coalesce(p_note, '')), '');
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
        update public.drivers
        set pro_until = greatest(now(), coalesce(pro_until, now())) + make_interval(months => r.months),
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
revoke all on function public.admin_review_payment(bigint, boolean, text) from public, anon;
grant execute on function public.admin_review_payment(bigint, boolean, text) to authenticated;

create or replace function private.payment_settings() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'countries', coalesce((select jsonb_object_agg(s.country, to_jsonb(s) - 'updated_at') from public.payment_settings s), '{}'::jsonb),
        'pending', (select count(*) from public.payment_requests where status = 'pending'))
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

-- One country's settings; a key left out keeps its value, an empty text clears it. The table's
-- own checks refuse a bad IBAN, alias, number or discount.
create or replace function public.admin_set_payment_settings(p_country text, p jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_country not in ('SA', 'JO') or p is null or jsonb_typeof(p) <> 'object' then
        raise exception 'bad_settings' using errcode = '22023';
    end if;
    update public.payment_settings set
        enabled          = coalesce((p ->> 'enabled')::boolean, enabled),
        price_month      = coalesce((p ->> 'price_month')::integer, price_month),
        price_quarter    = case when p ? 'price_quarter' then (p ->> 'price_quarter')::integer else price_quarter end,
        price_year       = case when p ? 'price_year' then (p ->> 'price_year')::integer else price_year end,
        discount_month   = coalesce((p ->> 'discount_month')::smallint, discount_month),
        discount_quarter = coalesce((p ->> 'discount_quarter')::smallint, discount_quarter),
        discount_year    = coalesce((p ->> 'discount_year')::smallint, discount_year),
        promo_pct        = coalesce((p ->> 'promo_pct')::smallint, promo_pct),
        promo_ends_at    = case when p ? 'promo_ends_at' then (p ->> 'promo_ends_at')::timestamptz else promo_ends_at end,
        promo_message    = case when p ? 'promo_message' then nullif(btrim(p ->> 'promo_message'), '') else promo_message end,
        iban             = case when p ? 'iban' then nullif(upper(regexp_replace(p ->> 'iban', '[[:space:]]', '', 'g')), '') else iban end,
        cliq             = case when p ? 'cliq' then nullif(btrim(p ->> 'cliq'), '') else cliq end,
        account_name     = case when p ? 'account_name' then nullif(btrim(p ->> 'account_name'), '') else account_name end,
        bank_name        = case when p ? 'bank_name' then nullif(btrim(p ->> 'bank_name'), '') else bank_name end,
        note             = case when p ? 'note' then nullif(btrim(p ->> 'note'), '') else note end,
        whatsapp         = case when p ? 'whatsapp' then nullif(regexp_replace(p ->> 'whatsapp', '[^0-9]', '', 'g'), '') else whatsapp end,
        updated_at       = now()
    where country = p_country;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'set_payment_settings', p_country, p - 'iban' - 'cliq');
    return private.payment_settings();
end $$;
revoke all on function public.admin_set_payment_settings(text, jsonb) from public, anon;
grant execute on function public.admin_set_payment_settings(text, jsonb) to authenticated;

-- The receipts bucket: private, JPEG only, 2 MB; a driver writes and reads only their own folder,
-- the administration reads every folder. Skipped where Supabase Storage is absent (local tests).
do $$
begin
    if exists (select 1 from information_schema.tables where table_schema = 'storage' and table_name = 'objects') then
        insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
        values ('receipts', 'receipts', false, 2097152, array['image/jpeg'])
        on conflict (id) do update set public = false, file_size_limit = excluded.file_size_limit,
            allowed_mime_types = excluded.allowed_mime_types;
        drop policy if exists receipts_driver_insert on storage.objects;
        create policy receipts_driver_insert on storage.objects for insert to authenticated
            with check (bucket_id = 'receipts' and (storage.foldername(name))[1] = auth.uid()::text);
        -- Deleting the account deletes the driver's receipts first (the app does it, then delete_my_account).
        drop policy if exists receipts_driver_delete on storage.objects;
        create policy receipts_driver_delete on storage.objects for delete to authenticated
            using (bucket_id = 'receipts' and (storage.foldername(name))[1] = auth.uid()::text);
        drop policy if exists receipts_read on storage.objects;
        create policy receipts_read on storage.objects for select to authenticated
            using (bucket_id = 'receipts' and ((storage.foldername(name))[1] = auth.uid()::text or public.is_admin()));
    end if;
end $$;

-- The administration ends a driver's access now (trial and subscription), e.g. a refunded or
-- disputed transfer; the driver is told, and the work page turns into «انتهى اشتراكك».
create or replace function public.admin_end_access(p_driver uuid, p_note text default null) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_note text := nullif(btrim(coalesce(p_note, '')), '');
begin
    perform public.require_admin();
    if v_note is not null and char_length(v_note) > 200 then raise exception 'bad_note' using errcode = '22023'; end if;
    update public.drivers set pro_until = least(coalesce(pro_until, now()), now()),
        trial_until = case when trial_until is null then null else least(trial_until, now()) end
    where id = p_driver;
    if not found then raise exception 'no_driver' using errcode = '22023'; end if;
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
    values (p_driver, 'انتهى اشتراكك', coalesce(v_note, 'أنهت الإدارة اشتراكك. للمتابعة جدّد الاشتراك من صفحة حسابي.') || ' Your access was ended.',
        'account', 'open_account', auth.uid());
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'end_access', p_driver::text, jsonb_build_object('note', v_note));
end $$;
revoke all on function public.admin_end_access(uuid, text) from public, anon;
grant execute on function public.admin_end_access(uuid, text) to authenticated;
