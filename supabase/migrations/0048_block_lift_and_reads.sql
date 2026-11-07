-- 0048: the review of the block (owner, 2026-11-07). Leaving a ban through any path lifts the block, so
-- «reactivate» can no longer show an account active that every gate refuses. Lifting works from a second
-- account refused on the same device, including after the banned account was deleted. A blocked account
-- reports no fingerprint, so it cannot swap the digest a block would take, and reads no bank details.
-- A phone change must still update the current fingerprint, so a swap before the block is answered by
-- remembering every digest an account reported, up to five: the block takes them all and matches them all.
-- A blocked account cannot upload a receipt. Support stays open to it, as support_send does.

create table if not exists private.account_fingerprint_history (
    account_id uuid not null references auth.users(id) on delete cascade,
    fingerprint text not null,
    reported_at timestamptz not null default now(),
    primary key (account_id, fingerprint)
);
alter table private.account_fingerprint_history enable row level security;
revoke all on private.account_fingerprint_history from public, anon, authenticated;
insert into private.account_fingerprint_history (account_id, fingerprint)
select account_id, fingerprint from private.account_fingerprints
on conflict (account_id, fingerprint) do nothing;

create or replace function private.person_digests(p_uid uuid)
returns table (digest text, kind text)
language sql stable security definer set search_path = pg_catalog, public as $$
    select v.identity_hash, v.kind from public.verified_identity_digests(p_uid) v where v.identity_hash is not null
    union
    select public.identity_digest('device', d), 'device' from (
        select device_id d from public.drivers where id = p_uid and device_id is not null
        union select reported_device_id from public.trial_device_claims where account_id = p_uid
        union select reported_device_id from public.trial_claims where account_id = p_uid and reported_device_id is not null
    ) s where public.identity_digest('device', d) is not null
    union
    select f.fingerprint, 'fingerprint' from private.account_fingerprint_history f where f.account_id = p_uid;
$$;

create or replace function private.matched_block_digests(p_uid uuid, p_device text)
returns table (digest text)
language sql stable security definer set search_path = pg_catalog, public as $$
    select b.digest from private.blocklist b
    where b.digest in (
        select digest from private.person_digests(p_uid)
        union select public.identity_digest('device', p_device)
        union select f.fingerprint from private.account_fingerprint_history f where f.account_id = p_uid
    );
$$;

create or replace function private.lift_block(p_uid uuid) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    delete from private.blocklist b
    where (b.digest in (select digest from private.person_digests(p_uid))
           or b.digest in (select bc.digest from private.block_collateral bc where bc.account_id = p_uid))
      and not exists (
          select 1 from public.drivers other
          join private.person_digests(other.id) pd on pd.digest = b.digest
          where other.status = 'banned' and other.id <> p_uid
      );
    delete from private.block_collateral where account_id = p_uid;
end $$;
revoke all on function private.lift_block(uuid) from public, anon, authenticated;

create or replace function private.drivers_ban_changes_sign_in() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.status = 'banned' then
        update auth.users set banned_until = now() + interval '100 years' where id = new.id;
        perform private.sign_out_account(new.id);
    else
        update auth.users set banned_until = null where id = new.id;
        perform private.lift_block(new.id);
    end if;
    return new;
end $$;
revoke all on function private.drivers_ban_changes_sign_in() from public, anon, authenticated;

create or replace function public.admin_unblock_account(p_driver uuid) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if not exists (select 1 from public.drivers d where d.id = p_driver) then
        return jsonb_build_object('ok', false, 'error', 'not_found');
    end if;
    perform private.lift_block(p_driver);
    update public.drivers set status = 'active' where id = p_driver and status = 'banned';
    insert into public.audit_log (actor, action, target)
    values (auth.uid(), 'unblock_account', p_driver::text);
    perform private.push_kick();
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_unblock_account(uuid) from public, anon;
grant execute on function public.admin_unblock_account(uuid) to authenticated;

create or replace function public.report_device_fingerprint(p_fingerprint text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid();
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'account_blocked' using errcode = '42501'; end if;
    if p_fingerprint is null or p_fingerprint !~ '^[0-9a-f]{64}$' then
        raise exception 'bad_fingerprint' using errcode = '22023';
    end if;
    if not exists (select 1 from private.account_fingerprint_history h where h.account_id = v_uid and h.fingerprint = p_fingerprint)
       and (select count(*) from private.account_fingerprint_history h where h.account_id = v_uid) >= 5 then
        return jsonb_build_object('ok', true);
    end if;
    insert into private.account_fingerprint_history (account_id, fingerprint) values (v_uid, p_fingerprint)
    on conflict (account_id, fingerprint) do nothing;
    insert into private.account_fingerprints (account_id, fingerprint) values (v_uid, p_fingerprint)
    on conflict (account_id) do update set fingerprint = excluded.fingerprint, reported_at = now();
    if exists (select 1 from public.trial_claims c where c.account_id = v_uid and c.source <> 'deleted_identity') then
        insert into private.trial_fingerprint_claims (fingerprint) values (p_fingerprint) on conflict (fingerprint) do nothing;
    end if;
    return jsonb_build_object('ok', true);
end $$;

create or replace function public.payment_offer() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); s public.payment_settings; v_country text;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then raise exception 'account_blocked' using errcode = '42501'; end if;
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
        'whatsapp', coalesce(s.whatsapp, (select p.admin_whatsapp from public.commercial_policy p where p.singleton)),
        'requests', coalesce((select jsonb_agg(jsonb_build_object('id', r.id, 'months', r.months, 'amount_minor', r.amount_minor,
                    'currency', r.currency, 'reference', r.transfer_reference, 'status', r.status, 'note', r.admin_note,
                    'created_at', r.created_at, 'reviewed_at', r.reviewed_at) order by r.created_at desc)
                  from (select * from public.payment_requests where driver_id = v_uid order by created_at desc limit 5) r), '[]'::jsonb));
end $$;

create or replace function public.account_not_blocked() returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select not private.account_blocked(auth.uid());
$$;
revoke all on function public.account_not_blocked() from public, anon;
grant execute on function public.account_not_blocked() to authenticated;

do $$
begin
    if to_regclass('storage.objects') is not null then
        drop policy if exists receipts_driver_insert on storage.objects;
        create policy receipts_driver_insert on storage.objects for insert to authenticated
            with check (bucket_id = 'receipts' and (storage.foldername(name))[1] = auth.uid()::text and public.account_not_blocked());
    end if;
end $$;
