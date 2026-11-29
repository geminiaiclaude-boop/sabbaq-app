-- Audit report 20 (the administration's payments, codes, zones and control), 2026-11-28.

-- H-01: opening the referrals card read its settings by writing them: a change in the audit log, and the row stamped
-- changed, every time. A read (every argument empty) now reads only.
create or replace function public.admin_referral_settings(p_enabled boolean default null, p_reward_days integer default null,
                                                         p_claim_window_days integer default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_current jsonb; v_settings record;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_reward_days is not null and p_reward_days not between 1 and 90
        or p_claim_window_days is not null and p_claim_window_days not between 1 and 30 then
        raise exception 'invalid_setting' using errcode = '22023';
    end if;
    -- A read (every argument empty) reads: it wrote the row and stamped it changed on every opening (audit 20 H-01).
    if p_enabled is not null or p_reward_days is not null or p_claim_window_days is not null then
        v_current := coalesce((select value from public.app_config where key = 'referrals'), '{}'::jsonb);
        insert into public.app_config (key, value, updated_at)
        values ('referrals', v_current
            || jsonb_strip_nulls(jsonb_build_object('enabled', p_enabled, 'reward_days', p_reward_days, 'claim_window_days', p_claim_window_days)), now())
        on conflict (key) do update set value = excluded.value, updated_at = now();
    end if;
    select * into v_settings from private.referral_settings();
    return jsonb_build_object(
        'enabled', v_settings.enabled, 'reward_days', v_settings.reward_days, 'claim_window_days', v_settings.claim_window_days,
        'claims', (select count(*) from public.referral_claims),
        'rewarded', (select count(*) from public.referral_claims where status = 'rewarded'),
        'rejected', (select count(*) from public.referral_claims where status = 'rejected_fraud'),
        'top', coalesce((select jsonb_agg(t order by t.rewarded desc, t.invited desc) from (
            select d.full_name as name, d.referral_code as code,
                   count(*) as invited, count(*) filter (where c.status = 'rewarded') as rewarded
            from public.referral_claims c join public.drivers d on d.id = c.referrer_id
            group by d.id order by 4 desc, 3 desc limit 20) t), '[]'::jsonb));
end;
$$;

-- H-05: the new administrator's role is given with the account (it was «full» until a second step changed it).
-- The one-argument form stays for the panel inside the published drivers' apps (0143).
create or replace function public.admin_add_admin(p_identity text, p_role text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_id text := btrim(coalesce(p_identity, '')); v_phone text; v_ids uuid[]; v_user uuid; v_email text; v_found_phone text;
begin
    perform public.require_admin();
    -- The role is chosen with the account, in the same step: none is ever an owner for a moment (audit 20 H-05).
    if coalesce(p_role, '') not in ('full', 'support', 'payments') then return jsonb_build_object('ok', false, 'error', 'bad_role'); end if;
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    if char_length(v_id) not between 5 and 120 then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
    if position('@' in v_id) = 0 then
        -- The sign-in's own reading of a number (Arabic-Indic digits, 05 and 07 local forms; audit 14 N-02).
        v_phone := ltrim(private.phone_e164(v_id), '+');
        if v_phone is null then return jsonb_build_object('ok', false, 'error', 'bad_identity'); end if;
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
    insert into public.admins (user_id, role) values (v_user, p_role);
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'add_admin', v_user::text, jsonb_build_object('identity', coalesce(v_email, v_found_phone), 'role', p_role));
    return jsonb_build_object('ok', true, 'user_id', v_user, 'email', v_email, 'phone', v_found_phone, 'role', p_role);
end $$;
revoke all on function public.admin_add_admin(text, text) from public, anon;
grant execute on function public.admin_add_admin(text, text) to authenticated;

-- H-04: the offer policy and the administration's WhatsApp number in one operation (two calls left one half saved), and
-- refused when another administrator saved the policy after this one loaded it (two wrote over each other unseen).
create or replace function public.admin_save_offer(p_trial_enabled boolean, p_trial_days integer, p_price_minor integer,
                                                   p_subscription_days integer, p_purchase_contact_url text, p_whatsapp text,
                                                   p_expected timestamptz) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_now timestamptz;
begin
    perform public.require_admin();
    select updated_at into v_now from public.commercial_policy where singleton for update;
    if p_expected is null or v_now is distinct from p_expected then
        return jsonb_build_object('ok', false, 'error', 'stale_version');
    end if;
    perform public.admin_set_commercial_policy(p_trial_enabled, p_trial_days, p_price_minor, p_subscription_days, p_purchase_contact_url);
    perform public.admin_set_whatsapp(p_whatsapp);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_save_offer(boolean, integer, integer, integer, text, text, timestamptz) from public, anon;
grant execute on function public.admin_save_offer(boolean, integer, integer, integer, text, text, timestamptz) to authenticated;

-- H-04: one country's transfer settings saved over the row its administrator loaded («stale_version» when another saved
-- it meanwhile). The two-argument form stays for the published panel (0143's reasoning).
create or replace function public.admin_set_payment_settings(p_country text, p jsonb, p_expected jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_now jsonb;
begin
    perform public.require_admin();
    select to_jsonb(s) - 'updated_at' into v_now from public.payment_settings s where s.country = p_country for update;
    if p_expected is null or v_now is distinct from p_expected then
        return jsonb_build_object('ok', false, 'error', 'stale_version');
    end if;
    return public.admin_set_payment_settings(p_country, p);
end $$;
revoke all on function public.admin_set_payment_settings(text, jsonb, jsonb) from public, anon;
grant execute on function public.admin_set_payment_settings(text, jsonb, jsonb) to authenticated;
insert into private.admin_role_functions (role, fn)
select role, 'admin_save_offer' from private.admin_role_functions where fn = 'admin_set_commercial_policy'
on conflict do nothing;

-- H-06 / C-01: the codes list searched and filtered on the server: by state (available, used, revoked), days, batch and
-- a part of a code or batch; with the name of the driver who used it. The two-argument form stays (0128).
create or replace function public.admin_list_codes(p_limit int, p_offset int, p_status text, p_days int, p_batch text, p_search text) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_q text := nullif(btrim(coalesce(p_search, '')), ''); v_like text;
begin
    perform public.require_admin();
    if p_limit is null or p_limit not between 1 and 201 or p_offset is null or p_offset not between 0 and 10000000 then
        raise exception 'invalid_page' using errcode = '22023';
    end if;
    if p_status is not null and p_status not in ('available', 'redeemed', 'revoked') then raise exception 'bad_status' using errcode = '22023'; end if;
    if v_q is not null and char_length(v_q) > 40 then raise exception 'bad_search' using errcode = '22023'; end if;
    v_like := '%' || replace(replace(replace(coalesce(v_q, ''), '\', '\\'), '%', '\%'), '_', '\_') || '%';
    return coalesce((
        select jsonb_agg(jsonb_build_object(
                   'code', c.code, 'days', c.days, 'batch', c.batch, 'redeemed_by', c.redeemed_by, 'redeemed_name', d.full_name,
                   'redeemed_at', c.redeemed_at, 'revoked', c.revoked, 'created_at', c.created_at)
               order by c.created_at desc, c.code)
        from (select * from public.activation_codes a
              where (p_status is null
                     or (p_status = 'available' and not a.revoked and a.redeemed_by is null and a.redeemed_at is null)
                     or (p_status = 'redeemed' and (a.redeemed_by is not null or a.redeemed_at is not null))
                     or (p_status = 'revoked' and a.revoked))
                and (p_days is null or a.days = p_days)
                and (p_batch is null or coalesce(a.batch, '') = p_batch)
                and (v_q is null or a.code ilike v_like or coalesce(a.batch, '') ilike v_like)
              order by a.created_at desc, a.code limit p_limit offset p_offset) c
        left join public.drivers d on d.id = c.redeemed_by
    ), '[]'::jsonb);
end $$;
revoke all on function public.admin_list_codes(int, int, text, int, text, text) from public, anon;
grant execute on function public.admin_list_codes(int, int, text, int, text, text) to authenticated;

-- N-02: the audit log searched by target, the target driver's name or a word of the details, between two dates. The
-- four-argument form stays for the published panel.
create or replace function public.admin_audit_log(p_before bigint, p_limit integer, p_action text, p_actor text,
                                                  p_query text, p_from timestamptz, p_to timestamptz) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_actor uuid; v_q text := nullif(btrim(coalesce(p_query, '')), ''); v_like text;
begin
    perform public.require_admin();
    if p_limit is null or p_limit not between 1 and 100 then raise exception 'bad_page' using errcode = '22023'; end if;
    if p_action is not null and p_action !~ '^[a-z_]{1,48}$' then raise exception 'bad_action' using errcode = '22023'; end if;
    if p_actor is not null and p_actor <> 'server' then
        begin v_actor := p_actor::uuid; exception when others then raise exception 'bad_actor' using errcode = '22023'; end;
    end if;
    if v_q is not null and char_length(v_q) > 60 then raise exception 'bad_search' using errcode = '22023'; end if;
    v_like := '%' || replace(replace(replace(coalesce(v_q, ''), '\', '\\'), '%', '\%'), '_', '\_') || '%';
    return jsonb_build_object(
        'items', coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'at', a.at, 'action', a.action, 'target', a.target,
                    'detail', a.detail, 'actor', coalesce(u.email, u.phone, d.full_name), 'actor_id', a.actor, 'target_name', td.full_name) order by a.id desc)
                from (select * from public.audit_log
                      where (p_before is null or id < p_before) and (p_action is null or action = p_action)
                        and (p_actor is null or (p_actor = 'server' and actor is null) or actor = v_actor)
                        and (p_from is null or at >= p_from) and (p_to is null or at < p_to)
                        -- The target (an account id or a key), its driver's name, or a word of the details (audit 20 N-02).
                        and (v_q is null or coalesce(target, '') ilike v_like or detail::text ilike v_like
                             or exists (select 1 from public.drivers x where x.full_name ilike v_like
                                        and target ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' and x.id = target::uuid))
                      order by id desc limit p_limit) a
                left join auth.users u on u.id = a.actor
                left join public.drivers d on d.id = a.actor
                left join public.drivers td on a.target ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' and td.id = case when a.target ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then a.target::uuid end), '[]'::jsonb),
        -- On the first page only, as the actors (§7.5): an older page read 90 days of actions again.
        'actions', case when p_before is not null then '[]'::jsonb else coalesce((select jsonb_agg(action order by action)
                from (select distinct action from public.audit_log where at > now() - interval '90 days') x), '[]'::jsonb) end,
        'actors', case when p_before is not null then '[]'::jsonb else coalesce((select jsonb_agg(jsonb_build_object('id', coalesce(x.actor::text, 'server'),
                    'label', case when x.actor is null then null else coalesce(u.email, u.phone, d.full_name, left(x.actor::text, 8)) end)
                    order by x.actor is null, coalesce(u.email, u.phone, d.full_name))
                from (select distinct l.actor from public.audit_log l
                      where l.at > now() - interval '90 days'
                        and (l.actor is null or exists (select 1 from public.admins m where m.user_id = l.actor))) x
                left join auth.users u on u.id = x.actor
                left join public.drivers d on d.id = x.actor), '[]'::jsonb) end);
end $$;
revoke all on function public.admin_audit_log(bigint, integer, text, text, text, timestamptz, timestamptz) from public, anon;
grant execute on function public.admin_audit_log(bigint, integer, text, text, text, timestamptz, timestamptz) to authenticated;
insert into private.admin_role_functions (role, fn)
select role, 'admin_save_offer' from private.admin_role_functions where fn = 'admin_set_commercial_policy' on conflict do nothing;

-- §8.3: a note for the accounts (the bank sent from, a statement line) apart from the one the driver reads.
alter table public.payment_requests add column if not exists internal_note text;
do $$ begin
    alter table public.payment_requests add constraint payment_requests_internal_note_len check (internal_note is null or char_length(internal_note) <= 500);
exception when duplicate_object then null; end $$;

create or replace function public.admin_review_payment(p_id bigint, p_approve boolean, p_note text, p_internal_note text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_res jsonb; v_internal text := nullif(btrim(coalesce(p_internal_note, '')), '');
begin
    perform public.require_admin();
    if v_internal is not null and char_length(v_internal) > 500 then return jsonb_build_object('ok', false, 'error', 'bad_note'); end if;
    v_res := public.admin_review_payment(p_id, p_approve, p_note);
    if (v_res ->> 'ok')::boolean is true and v_internal is not null then
        update public.payment_requests set internal_note = v_internal where id = p_id;
    end if;
    return v_res;
end $$;
revoke all on function public.admin_review_payment(bigint, boolean, text, text) from public, anon;
grant execute on function public.admin_review_payment(bigint, boolean, text, text) to authenticated;

-- §8.2: the same receipt photo sent again for another request, found by the storage object's own checksum (eTag), with
-- no change to the drivers' app. Read only where Storage is (the isolated test database has none).
create or replace function private.receipt_twins(p_paths text[]) returns table (path text, twins integer)
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if to_regclass('storage.objects') is null or p_paths is null then return; end if;
    return query execute 'select o.name::text, (select count(*)::int from storage.objects x
                              where x.bucket_id = ''receipts'' and x.name <> o.name and x.metadata ->> ''eTag'' = o.metadata ->> ''eTag'')
        from storage.objects o where o.bucket_id = ''receipts'' and o.name = any($1)' using p_paths;
end $$;
revoke all on function private.receipt_twins(text[]) from public, anon, authenticated;

-- §8.2 / §8.5: the payment requests with their warning signs, searched by country too. The signs: another request with
-- the same reference or its last six digits, the driver's refused requests in 30 days, a blocked account, and the same
-- receipt photo on another request. The four-argument form stays.
create or replace function public.admin_payment_requests_page(p_status text, p_search text, p_offset integer, p_limit integer, p_country text) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_q text := nullif(btrim(coalesce(p_search, '')), ''); v_like text; v_total integer; v_items jsonb;
begin
    perform public.require_admin();
    if p_status is not null and p_status not in ('pending', 'approved', 'rejected', 'refunded', 'cancelled') then
        raise exception 'bad_status' using errcode = '22023';
    end if;
    if p_country is not null and p_country not in ('SA', 'JO') then raise exception 'bad_country' using errcode = '22023'; end if;
    if p_offset is null or p_offset < 0 or p_limit is null or p_limit not between 1 and 100 then raise exception 'bad_page' using errcode = '22023'; end if;
    if v_q is not null and char_length(v_q) > 40 then raise exception 'bad_search' using errcode = '22023'; end if;
    v_like := '%' || replace(replace(replace(coalesce(v_q, ''), '\', '\\'), '%', '\%'), '_', '\_') || '%';
    with picked as (
        select r.*, d.full_name, d.phone, d.pro_until as driver_pro_until
        from public.payment_requests r join public.drivers d on d.id = r.driver_id
        where (p_status is null or r.status = p_status)
          and (p_country is null or r.country = p_country)
          and (v_q is null or r.transfer_reference ilike v_like or d.full_name ilike v_like
               or (char_length(regexp_replace(v_q, '[^0-9]', '', 'g')) >= 3
                   and regexp_replace(coalesce(d.phone, ''), '[^0-9]', '', 'g') like '%' || ltrim(regexp_replace(v_q, '[^0-9]', '', 'g'), '0') || '%'))
    ), page as (select * from picked order by created_at desc, id desc offset p_offset limit p_limit),
    twins as (select * from private.receipt_twins((select array_agg(receipt_path) from page where receipt_path is not null)))
    select (select count(*) from picked),
           coalesce((select jsonb_agg(jsonb_build_object('id', p.id, 'driver_id', p.driver_id, 'name', p.full_name, 'phone', p.phone,
                'country', p.country, 'months', p.months, 'amount_minor', p.amount_minor, 'currency', p.currency, 'discount_pct', p.discount_pct,
                'reference', p.transfer_reference, 'receipt', p.receipt_path, 'status', p.status, 'note', p.admin_note,
                'internal_note', p.internal_note,
                'created_at', p.created_at, 'reviewed_at', p.reviewed_at, 'pro_until', p.driver_pro_until,
                'similar_ref', (select count(*) from public.payment_requests o where o.id <> p.id and (
                        upper(regexp_replace(o.transfer_reference, '[^A-Za-z0-9]', '', 'g')) = upper(regexp_replace(p.transfer_reference, '[^A-Za-z0-9]', '', 'g'))
                        or (char_length(regexp_replace(p.transfer_reference, '[^0-9]', '', 'g')) >= 6
                            and right(regexp_replace(o.transfer_reference, '[^0-9]', '', 'g'), 6) = right(regexp_replace(p.transfer_reference, '[^0-9]', '', 'g'), 6)))),
                'driver_rejected_30d', (select count(*) from public.payment_requests o where o.driver_id = p.driver_id and o.status = 'rejected'
                                        and o.created_at > now() - interval '30 days'),
                'driver_blocked', private.account_blocked(p.driver_id) or exists (select 1 from public.drivers x where x.id = p.driver_id and x.status in ('banned', 'rejected')),
                'same_receipt', coalesce((select t.twins from twins t where t.path = p.receipt_path), 0))
                order by p.created_at desc, p.id desc)
            from page p), '[]'::jsonb)
    into v_total, v_items;
    return jsonb_build_object('items', v_items, 'total', v_total, 'has_more', p_offset + p_limit < v_total);
end $$;
revoke all on function public.admin_payment_requests_page(text, text, integer, integer, text) from public, anon;
grant execute on function public.admin_payment_requests_page(text, text, integer, integer, text) to authenticated;

-- §8.4: the approved transfers of today, yesterday and the last 7 days per currency (Saudi time), to match the bank
-- statement or CliQ each day.
create or replace function public.admin_payments_reconcile() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_today date := (now() at time zone 'Asia/Riyadh')::date;
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('currency', x.currency, 'today', x.today, 'yesterday', x.yesterday, 'week', x.week,
                'today_count', x.today_n, 'week_count', x.week_n) order by x.currency)
        from (select r.currency,
                     coalesce(sum(r.amount_minor) filter (where (r.reviewed_at at time zone 'Asia/Riyadh')::date = v_today), 0) today,
                     coalesce(sum(r.amount_minor) filter (where (r.reviewed_at at time zone 'Asia/Riyadh')::date = v_today - 1), 0) yesterday,
                     coalesce(sum(r.amount_minor), 0) week,
                     count(*) filter (where (r.reviewed_at at time zone 'Asia/Riyadh')::date = v_today) today_n,
                     count(*) week_n
              from public.payment_requests r
              where r.status = 'approved' and (r.reviewed_at at time zone 'Asia/Riyadh')::date > v_today - 7
              group by r.currency) x), '[]'::jsonb);
end $$;
revoke all on function public.admin_payments_reconcile() from public, anon;
grant execute on function public.admin_payments_reconcile() to authenticated;
insert into private.admin_role_functions (role, fn) values ('payments', 'admin_payments_reconcile') on conflict do nothing;

-- §8.7: a batch may end (a season's codes are not used years later). A job each minute revokes the codes past their end,
-- so redeem_code answers «invalid_code» as for any revoked code (the drivers' apps know that answer); in the minute
-- before it runs, the update that would redeem one is refused (the call fails, no day is given).
alter table public.activation_codes add column if not exists expires_at timestamptz;
create index if not exists activation_codes_ending on public.activation_codes (expires_at)
    where expires_at is not null and not revoked and redeemed_by is null and redeemed_at is null;

create or replace function private.activation_code_not_expired() returns trigger
language plpgsql set search_path = pg_catalog, public as $$
begin
    if old.redeemed_by is null and old.redeemed_at is null and (new.redeemed_by is not null or new.redeemed_at is not null)
       and old.expires_at is not null and old.expires_at <= now() then
        raise exception 'invalid_code' using errcode = '22023';
    end if;
    return new;
end $$;
drop trigger if exists activation_code_not_expired on public.activation_codes;
create trigger activation_code_not_expired before update on public.activation_codes
    for each row execute function private.activation_code_not_expired();

create or replace function private.revoke_expired_codes() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_n integer;
begin
    update public.activation_codes set revoked = true
    where expires_at is not null and expires_at <= now() and not revoked and redeemed_by is null and redeemed_at is null;
    get diagnostics v_n = row_count;
    return v_n;
end $$;
revoke all on function private.revoke_expired_codes() from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_namespace where nspname = 'cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'codes_expire';
        perform cron.schedule('codes_expire', '* * * * *', 'select private.revoke_expired_codes()');
    end if;
end $$;

-- The end in days, on the server's clock (never a time from the administrator's phone, review admin #41), one of the
-- lengths the panel offers.
create or replace function public.admin_generate_codes(p_days integer, p_count integer, p_batch text, p_client_id uuid, p_expires_days integer) returns setof text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_codes text[];
begin
    perform public.require_admin();
    if p_expires_days is not null and p_expires_days not in (30, 90, 180, 365) then
        raise exception 'bad_expiry' using errcode = '22023';
    end if;
    select array_agg(c) into v_codes from public.admin_generate_codes(p_days, p_count, p_batch, p_client_id) c;
    -- The same request sent twice gives the same codes back, and their end is the first call's.
    if p_expires_days is not null then
        update public.activation_codes set expires_at = now() + make_interval(days => p_expires_days)
        where code = any(v_codes) and expires_at is null;
    end if;
    return query select unnest(coalesce(v_codes, '{}'::text[]));
end $$;
revoke all on function public.admin_generate_codes(integer, integer, text, uuid, integer) from public, anon;
grant execute on function public.admin_generate_codes(integer, integer, text, uuid, integer) to authenticated;

-- §8.6 / §8.7: each batch as one row (made when and by whom, its days, used, available, revoked, its end), and the
-- available-codes level under which an administrator wants to be told per duration (app_config «codes_low_stock»,
-- set by the administrator; none by default).
create or replace function public.admin_code_batches() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return jsonb_build_object(
        'batches', coalesce((select jsonb_agg(x order by x.created desc) from (
            select coalesce(a.batch, '') batch, min(a.created_at) created, max(a.days) days,
                   count(*) total,
                   count(*) filter (where a.redeemed_by is not null or a.redeemed_at is not null) used,
                   count(*) filter (where not a.revoked and a.redeemed_by is null and a.redeemed_at is null) available,
                   count(*) filter (where a.revoked) revoked,
                   max(a.expires_at) expires_at
            from public.activation_codes a group by coalesce(a.batch, '') order by min(a.created_at) desc limit 100) x), '[]'::jsonb),
        'low_stock', coalesce((select value from public.app_config where key = 'codes_low_stock'), 'null'::jsonb),
        -- The durations whose available codes fell under the level, for the home page's «تنتظرك».
        'low', coalesce((select jsonb_agg(jsonb_build_object('days', x.days, 'available', x.available) order by x.days) from (
            select a.days, count(*) filter (where not a.revoked and a.redeemed_by is null and a.redeemed_at is null) available
            from public.activation_codes a group by a.days) x
            where x.available < (select (value #>> '{}')::int from public.app_config where key = 'codes_low_stock')), '[]'::jsonb));
end $$;
revoke all on function public.admin_code_batches() from public, anon;
grant execute on function public.admin_code_batches() to authenticated;

create or replace function public.admin_set_codes_low_stock(p_level integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if p_level is not null and p_level not between 1 and 100000 then raise exception 'bad_level' using errcode = '22023'; end if;
    if p_level is null then delete from public.app_config where key = 'codes_low_stock';
    else insert into public.app_config (key, value, updated_at) values ('codes_low_stock', to_jsonb(p_level), now())
         on conflict (key) do update set value = excluded.value, updated_at = now();
    end if;
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_set_codes_low_stock(integer) from public, anon;
grant execute on function public.admin_set_codes_low_stock(integer) to authenticated;

-- §8.6: one batch's available codes as a file, a page at a time (as admin_export_codes).
create or replace function public.admin_export_batch(p_batch text, p_after text default null, p_limit integer default 1000) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_rows jsonb; v_total bigint; v_limit integer := least(greatest(coalesce(p_limit, 1000), 1), 1000);
begin
    perform public.require_admin();
    if p_batch is null or char_length(p_batch) > 80 then raise exception 'bad_batch' using errcode = '22023'; end if;
    -- The batch's whole count, so the app writes the file only when every row arrived (as admin_export_codes).
    select count(*) into v_total from public.activation_codes a
    where coalesce(a.batch, '') = p_batch and not a.revoked and a.redeemed_by is null and a.redeemed_at is null;
    select coalesce(jsonb_agg(jsonb_build_object('code', c.code, 'days', c.days, 'batch', c.batch, 'created_at', c.created_at, 'expires_at', c.expires_at)
               order by c.code), '[]'::jsonb) into v_rows
    from (select * from public.activation_codes a
          where coalesce(a.batch, '') = p_batch and not a.revoked and a.redeemed_by is null and a.redeemed_at is null
            and (p_after is null or a.code > p_after)
          order by a.code limit v_limit) c;
    perform private.audit_export_page('export_codes', jsonb_build_object('batch', p_batch, 'after', p_after));
    return jsonb_build_object('codes', v_rows, 'total', v_total, 'next', case when jsonb_array_length(v_rows) = v_limit then v_rows -> -1 ->> 'code' end);
end $$;
revoke all on function public.admin_export_batch(text, text, integer) from public, anon;
grant execute on function public.admin_export_batch(text, text, integer) to authenticated;

insert into private.admin_role_functions (role, fn)
values ('payments', 'admin_code_batches'), ('payments', 'admin_export_batch')
on conflict do nothing;

-- §8.8: each referrer by month: invited, rewarded, refused as fraud, and the days granted to them for it; the refused
-- share is shown beside each so a referrer whose invitations are mostly refused stands out.
create or replace function public.admin_referral_report(p_months integer default 3) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_since timestamptz := date_trunc('month', now()) - make_interval(months => least(greatest(coalesce(p_months, 3), 1), 12) - 1);
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(x order by x.month desc, x.invited desc) from (
        select to_char(date_trunc('month', c.claimed_at), 'YYYY-MM') as month, c.referrer_id, d.full_name as name, d.referral_code as code,
               count(*) invited,
               count(*) filter (where c.status = 'rewarded') rewarded,
               count(*) filter (where c.status = 'rejected_fraud') refused,
               coalesce(sum(c.reward_days) filter (where c.status = 'rewarded'), 0) days
        from public.referral_claims c join public.drivers d on d.id = c.referrer_id
        where c.claimed_at >= v_since
        group by 1, c.referrer_id, d.full_name, d.referral_code
        order by 1 desc, count(*) desc limit 300) x), '[]'::jsonb);
end $$;
revoke all on function public.admin_referral_report(integer) from public, anon;
grant execute on function public.admin_referral_report(integer) to authenticated;

-- §8.10: the zone policy as it was before each of its last 10 changes, to compare and go back to one in a tap when a
-- change brings drivers' complaints. Kept by a trigger on the row itself, so every writer is covered.
create table if not exists private.zone_policy_history (
    id       bigserial primary key,
    saved_at timestamptz not null default now(),
    saved_by uuid,
    value    jsonb not null
);
revoke all on private.zone_policy_history from public, anon, authenticated;
-- Row level security with no policy, as every private table (block_account_test): only the definer functions read it.
alter table private.zone_policy_history enable row level security;

create or replace function private.zone_policy_keep() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.key = 'zone_policy' and old.value is distinct from new.value then
        insert into private.zone_policy_history (saved_by, value) values (auth.uid(), old.value);
        delete from private.zone_policy_history where id not in (select id from private.zone_policy_history order by id desc limit 10);
    end if;
    return new;
end $$;
drop trigger if exists zone_policy_keep on public.app_config;
create trigger zone_policy_keep after update on public.app_config for each row execute function private.zone_policy_keep();

create or replace function public.admin_zone_policy_history() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', h.id, 'saved_at', h.saved_at,
                'by', coalesce(u.email, u.phone), 'version', h.value -> 'version',
                'sa', coalesce(jsonb_array_length(h.value -> 'countries' -> 'SA' -> 'zones'), 0),
                'jo', coalesce(jsonb_array_length(h.value -> 'countries' -> 'JO' -> 'zones'), 0),
                'sa_on', coalesce((h.value -> 'countries' -> 'SA' ->> 'enabled')::boolean, false),
                'jo_on', coalesce((h.value -> 'countries' -> 'JO' ->> 'enabled')::boolean, false)) order by h.id desc)
        from private.zone_policy_history h left join auth.users u on u.id = h.saved_by), '[]'::jsonb);
end $$;
revoke all on function public.admin_zone_policy_history() from public, anon;
grant execute on function public.admin_zone_policy_history() to authenticated;

-- Back to one kept policy's countries (their zones and switches), as a new version so every phone fetches it; refused
-- when another administrator changed the policy after this one loaded it (p_expected_version).
create or replace function public.admin_zone_policy_rollback(p_id bigint, p_expected_version integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_row jsonb; v_old jsonb; v_version integer;
begin
    perform public.require_admin();
    if coalesce(public.admin_role(), 'full') <> 'full' then raise exception 'full_admin_only' using errcode = '42501'; end if;
    perform 1 from public.app_config where key = 'zone_policy' for update;
    v_row := private.zone_policy_row();
    v_version := coalesce((v_row ->> 'version')::int, 0);
    if p_expected_version is null or v_version <> p_expected_version then return jsonb_build_object('ok', false, 'error', 'stale_version'); end if;
    select value into v_old from private.zone_policy_history where id = p_id;
    if v_old is null then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    v_row := jsonb_set(jsonb_set(v_row, '{countries}', coalesce(v_old -> 'countries', '{}'::jsonb)), '{version}', to_jsonb(v_version + 1));
    perform private.save_zone_policy(v_row, 'zone_policy_rollback', p_id::text);
    return jsonb_build_object('ok', true, 'policy', private.zone_policy_row());
end $$;
revoke all on function public.admin_zone_policy_rollback(bigint, integer) from public, anon;
grant execute on function public.admin_zone_policy_rollback(bigint, integer) to authenticated;

-- §8.13 / U-02.3: the shared addresses browsed by their source (the phones, Google, by hand) and a part of the address,
-- each with its uses, its point, when it was made and how many phones voted for it; and three ways to contain a poisoned
-- cache in seconds: one address exactly, every vote of one driver (and the shared points it helped make), and the
-- phones' points made in the last hours. Full administrators only (none is in a role's list).
create or replace function public.admin_geocode_browse(p_source text, p_search text, p_limit integer) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_q text := nullif(btrim(coalesce(p_search, '')), ''); v_like text;
begin
    perform public.require_admin();
    if p_limit is null or p_limit not between 1 and 200 then raise exception 'bad_page' using errcode = '22023'; end if;
    if p_source is not null and p_source not in ('phones', 'google', 'manual') then raise exception 'bad_source' using errcode = '22023'; end if;
    if v_q is not null and char_length(v_q) > 80 then raise exception 'bad_search' using errcode = '22023'; end if;
    v_like := '%' || private.like_literal(coalesce(v_q, '')) || '%';
    return coalesce((select jsonb_agg(jsonb_build_object('key', g.key, 'address', split_part(g.key, '@', 1), 'source', g.source,
                'hits', g.hits, 'created_at', g.created_at, 'point', g.points -> 0,
                'voters', (select count(*) from private.geocode_contributions c where c.key = g.key)) order by g.created_at desc)
        from (select * from public.geocode_cache g
              where (p_source is null or g.source = p_source) and (v_q is null or g.key ilike v_like)
              order by g.created_at desc limit p_limit) g), '[]'::jsonb);
end $$;
revoke all on function public.admin_geocode_browse(text, text, integer) from public, anon;
grant execute on function public.admin_geocode_browse(text, text, integer) to authenticated;

create or replace function public.admin_geocode_forget_key(p_key text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_n integer;
begin
    perform public.require_admin();
    if p_key is null or char_length(p_key) not between 1 and 240 then raise exception 'bad_key' using errcode = '22023'; end if;
    delete from public.geocode_cache where key = p_key;
    get diagnostics v_n = row_count;
    -- The votes go too, or the same two phones would share the point again.
    delete from private.geocode_contributions where key = p_key;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'geocode_forget', split_part(p_key, '@', 1), jsonb_build_object('removed', v_n));
    return jsonb_build_object('ok', true, 'removed', v_n);
end $$;
revoke all on function public.admin_geocode_forget_key(text) from public, anon;
grant execute on function public.admin_geocode_forget_key(text) to authenticated;

create or replace function public.admin_geocode_forget_driver(p_driver uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_points integer; v_votes integer;
begin
    perform public.require_admin();
    if p_driver is null then raise exception 'bad_driver' using errcode = '22023'; end if;
    delete from public.geocode_cache g where g.source = 'phones'
      and exists (select 1 from private.geocode_contributions c where c.key = g.key and c.driver_id = p_driver);
    get diagnostics v_points = row_count;
    delete from private.geocode_contributions where driver_id = p_driver;
    get diagnostics v_votes = row_count;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'geocode_forget_driver', p_driver::text, jsonb_build_object('points', v_points, 'votes', v_votes));
    return jsonb_build_object('ok', true, 'points', v_points, 'votes', v_votes);
end $$;
revoke all on function public.admin_geocode_forget_driver(uuid) from public, anon;
grant execute on function public.admin_geocode_forget_driver(uuid) to authenticated;

create or replace function public.admin_geocode_purge_phones(p_hours integer) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_n integer;
begin
    perform public.require_admin();
    if p_hours is null or p_hours not between 1 and 720 then raise exception 'bad_hours' using errcode = '22023'; end if;
    -- The votes behind each removed point go with it (a data-modifying CTE always runs), so they never share it again.
    with gone as (delete from public.geocode_cache where source = 'phones' and created_at > now() - make_interval(hours => p_hours) returning key),
         votes as (delete from private.geocode_contributions c using gone where c.key = gone.key returning 1)
    select count(*) into v_n from gone;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'geocode_purge_phones', p_hours::text, jsonb_build_object('hours', p_hours, 'removed', v_n));
    return jsonb_build_object('ok', true, 'removed', v_n);
end $$;
revoke all on function public.admin_geocode_purge_phones(integer) from public, anon;
grant execute on function public.admin_geocode_purge_phones(integer) to authenticated;
