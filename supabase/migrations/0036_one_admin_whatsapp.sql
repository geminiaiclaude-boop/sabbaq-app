-- 0036: one administration WhatsApp number (owner, 2026-11-04). «تجديد الاشتراك عبر واتساب» and the
-- other subscription buttons read the bank-transfer settings' per-country number, which 0029 copied
-- once from the offer policy's number; the administration later changed the policy's number in the
-- panel and the buttons kept opening the old one. The per-country number is now an optional override:
-- empty means the administration's main number (offer policy), and the stale copies are cleared.

update public.payment_settings set whatsapp = null, updated_at = now() where whatsapp is not null;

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
        'whatsapp', coalesce(s.whatsapp, (select p.admin_whatsapp from public.commercial_policy p where p.singleton)),
        'requests', coalesce((select jsonb_agg(jsonb_build_object('id', r.id, 'months', r.months, 'amount_minor', r.amount_minor,
                    'currency', r.currency, 'reference', r.transfer_reference, 'status', r.status, 'note', r.admin_note,
                    'created_at', r.created_at, 'reviewed_at', r.reviewed_at) order by r.created_at desc)
                  from (select * from public.payment_requests where driver_id = v_uid order by created_at desc limit 5) r), '[]'::jsonb));
end $$;
revoke all on function public.payment_offer() from public, anon;
grant execute on function public.payment_offer() to authenticated;
