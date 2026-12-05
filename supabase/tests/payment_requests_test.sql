-- Paying by bank transfer (0029): per-country settings, server-side amounts, one pending request,
-- one use per reference, receipts in the driver's own folder, admin review.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_pay(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_pay(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fa400000-0000-0000-0000-000000000001', 'pay-admin@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fa400000-0000-0000-0000-000000000002', 'pay-driver@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb),
    ('fa400000-0000-0000-0000-000000000003', 'pay-jordan@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fa400000-0000-0000-0000-000000000001');
insert into public.drivers (id, status, pro_until, phone) values
    ('fa400000-0000-0000-0000-000000000002', 'active', now() + interval '10 days', '+966500000042'),
    ('fa400000-0000-0000-0000-000000000003', 'pending', null, '+962790000043')
on conflict (id) do update set status = excluded.status, pro_until = excluded.pro_until, phone = excluded.phone;

-- Both countries exist after the migration, switched off; Saudi Arabia in riyals, Jordan in dinars.
select pg_temp.expect_pay((select count(*) from public.payment_settings where not enabled) = 2
    and (select currency from public.payment_settings where country = 'JO') = 'JOD', 'two countries, both off');
update public.payment_settings set price_month = 10000 where country = 'SA';

-- Off: the driver sees it off and cannot send a request.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000002', false);
select pg_temp.expect_pay(not (public.payment_offer() ->> 'enabled')::boolean and public.payment_offer() ->> 'country' = 'SA', 'off, Saudi driver');
select pg_temp.expect_pay(public.submit_payment_request(1, 'REF123') ->> 'error' = 'transfer_off', 'no request while off');
do $$ begin
    perform public.admin_set_payment_settings('SA', '{"enabled":true}');
    raise exception 'EXPECTATION FAILED: a driver changed the payment settings';
exception when insufficient_privilege then null;
end $$;

-- The administration: a bad IBAN is refused, a Saudi one is cleaned and saved, plan prices and discounts.
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.admin_set_payment_settings('SA', '{"iban":"DE89370400440532013000"}');
    raise exception 'EXPECTATION FAILED: a non-Saudi IBAN was saved';
exception when check_violation then null;
end $$;
do $$ begin
    perform public.admin_set_payment_settings('XX', '{}');
    raise exception 'EXPECTATION FAILED: an unknown country was accepted';
exception when invalid_parameter_value then null;
end $$;
select pg_temp.expect_pay(public.admin_set_payment_settings('SA', '{"enabled":true,"iban":"sa03 8000 0000 6080 1016 7519",
    "account_name":"إدارة سبّاق","bank_name":"الراجحي","price_quarter":27000,"discount_year":20,"whatsapp":"+966 50 000 0000"}')
    #>> '{countries,SA,iban}' = 'SA0380000000608010167519', 'IBAN saved without spaces, upper case');
select pg_temp.expect_pay(public.admin_payment_settings() #>> '{countries,SA,whatsapp}' = '966500000000'
    and (public.admin_payment_settings() ->> 'pending')::int = 0, 'the administration reads its settings');

-- Prices: the quarter has its own price, the year is the month x 12 less 20%.
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000002', false);
select pg_temp.expect_pay((public.payment_offer() ->> 'enabled')::boolean
    and public.payment_offer() #>> '{plans,0,amount_minor}' = '10000'
    and public.payment_offer() #>> '{plans,1,amount_minor}' = '27000'
    and public.payment_offer() #>> '{plans,2,amount_minor}' = '96000'
    and public.payment_offer() #>> '{plans,2,full_minor}' = '120000'
    and public.payment_offer() ->> 'iban' = 'SA0380000000608010167519', 'plans priced on the server');
reset role;
update public.payment_settings set promo_pct = 30, promo_ends_at = now() + interval '1 day', promo_message = 'عرض' where country = 'SA';
set role authenticated;
select pg_temp.expect_pay(public.payment_offer() #>> '{plans,0,amount_minor}' = '7000'
    and public.payment_offer() #>> '{plans,1,amount_minor}' = '18900'
    and public.payment_offer() #>> '{plans,2,amount_minor}' = '84000'
    and public.payment_offer() ->> 'promo_message' = 'عرض' and public.payment_offer() ->> 'promo_ends_at' is not null,
    'a running 30% promo beats the plan discounts, with its end for the countdown');
reset role;
update public.payment_settings set promo_ends_at = now() - interval '1 minute' where country = 'SA';
set role authenticated;
select pg_temp.expect_pay(public.payment_offer() #>> '{plans,0,amount_minor}' = '10000' and public.payment_offer() ->> 'promo_message' is null,
    'an ended promo is gone');

-- Requests: bad input refused; receipts only in the driver's folder; one pending; the server's amount.
select pg_temp.expect_pay(public.submit_payment_request(30, 'REF123') ->> 'error' = 'bad_months', '30 months refused');
select pg_temp.expect_pay(public.submit_payment_request(3, 'x') ->> 'error' = 'bad_reference', 'short reference refused');
select pg_temp.expect_pay(public.submit_payment_request(3, 'REF77', 'fa400000-0000-0000-0000-000000000001/0b6f5a2e-0000-4000-8000-000000000001.jpg') ->> 'error' = 'bad_receipt',
    'a receipt in another driver''s folder is refused');
select pg_temp.expect_pay(public.submit_payment_request(3, 'REF77', 'fa400000-0000-0000-0000-000000000002/../x.jpg') ->> 'error' = 'bad_receipt',
    'a receipt path that is not one photo name is refused');
select pg_temp.expect_pay((public.submit_payment_request(3, ' ref-2026 11 ',
    'fa400000-0000-0000-0000-000000000002/0b6f5a2e-0000-4000-8000-000000000001.jpg') ->> 'ok')::boolean, 'request sent with its receipt');
select pg_temp.expect_pay(public.submit_payment_request(1, 'REF999') ->> 'error' = 'pending_exists', 'one pending request');
select pg_temp.expect_pay(public.payment_offer() #>> '{requests,0,status}' = 'pending'
    and public.payment_offer() #>> '{requests,0,reference}' = 'REF-202611'
    and public.payment_offer() #>> '{requests,0,amount_minor}' = '27000', 'the driver sees the pending request');
do $$ begin
    perform count(*) from public.payment_requests;
    raise exception 'EXPECTATION FAILED: a driver read the requests table';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    perform count(*) from public.payment_settings;
    raise exception 'EXPECTATION FAILED: a driver read the settings table';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    perform public.admin_review_payment(1, true);
    raise exception 'EXPECTATION FAILED: a driver approved a payment';
exception when insufficient_privilege then null;
end $$;

-- Approval adds 3 months after the current end, activates, notifies; a second review is refused.
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000001', false);
create temp table pay_req as select (public.admin_payment_requests('pending') -> 0 ->> 'id')::bigint as id;
grant select on pay_req to authenticated;
select pg_temp.expect_pay(public.admin_payment_requests('pending') -> 0 ->> 'receipt' = 'fa400000-0000-0000-0000-000000000002/0b6f5a2e-0000-4000-8000-000000000001.jpg'
    and public.admin_payment_requests('pending') -> 0 ->> 'reference' = 'REF-202611'
    and public.admin_payment_requests('pending') -> 0 ->> 'amount_minor' = '27000'
    and public.admin_payment_requests('pending') -> 0 ->> 'currency' = 'SAR', 'the administration lists it with the receipt');
select pg_temp.expect_pay((public.admin_review_payment((select id from pay_req), true) ->> 'ok')::boolean, 'approved');
select pg_temp.expect_pay(public.admin_review_payment((select id from pay_req), false) ->> 'error' = 'already_approved', 'reviewed once');
reset role;
select pg_temp.expect_pay((select pro_until between now() + interval '10 days' + interval '3 months' - interval '1 hour'
        and now() + interval '10 days' + interval '3 months' + interval '1 hour'
    from public.drivers where id = 'fa400000-0000-0000-0000-000000000002'), '10 days left + 3 months');
select pg_temp.expect_pay((select count(*) from public.driver_notifications
    where driver_id = 'fa400000-0000-0000-0000-000000000002' and kind = 'success') = 1, 'approval notified');
select pg_temp.expect_pay((select count(*) from public.audit_log where action in ('payment_requested', 'payment_approved')) >= 2, 'audited');

-- A reused reference is refused, also by the database itself; a rejection notifies with the note.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000002', false);
select pg_temp.expect_pay(public.submit_payment_request(1, 'REF-202611') ->> 'error' = 'reference_used', 'reference used once');
reset role;
do $$ begin
    insert into public.payment_requests (driver_id, months, amount_minor, transfer_reference)
    values ('fa400000-0000-0000-0000-000000000002', 1, 100, 'REF-202611');
    raise exception 'EXPECTATION FAILED: the same reference was stored twice';
exception when unique_violation then null;
end $$;
set role authenticated;
select pg_temp.expect_pay((public.submit_payment_request(1, 'NEWREF1') ->> 'ok')::boolean, 'second request');
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000001', false);
select pg_temp.expect_pay((public.admin_review_payment((public.admin_payment_requests('pending') -> 0 ->> 'id')::bigint, false, 'لم تصل الحوالة') ->> 'ok')::boolean, 'rejected');
reset role;
select pg_temp.expect_pay((select body like 'لم تصل الحوالة%' from public.driver_notifications
    where driver_id = 'fa400000-0000-0000-0000-000000000002' and kind = 'warning' order by created_at desc limit 1), 'rejection notified with the note');

-- Jordan: a +962 driver gets Jordan's dinar settings, with CliQ and a Jordanian IBAN; a pending
-- account that pays is activated on approval.
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000001', false);
set role authenticated;
do $$ begin
    perform public.admin_set_payment_settings('JO', '{"iban":"SA0380000000608010167519"}');
    raise exception 'EXPECTATION FAILED: a Saudi IBAN was saved for Jordan';
exception when check_violation then null;
end $$;
select public.admin_set_payment_settings('JO', '{"enabled":true,"cliq":"SABBAQ.JO","account_name":"Sabbaq","price_month":1000,
    "iban":"JO94CBJO0010000000000131000302"}');
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000003', false);
select pg_temp.expect_pay(public.payment_offer() ->> 'country' = 'JO' and public.payment_offer() ->> 'currency' = 'JOD'
    and public.payment_offer() ->> 'cliq' = 'SABBAQ.JO' and public.payment_offer() #>> '{plans,0,amount_minor}' = '1000', 'Jordan settings for a Jordan driver');
select pg_temp.expect_pay((public.submit_payment_request(1, 'CLIQ-555') ->> 'ok')::boolean, 'Jordan request');
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000001', false);
select pg_temp.expect_pay((public.admin_review_payment((public.admin_payment_requests('pending') -> 0 ->> 'id')::bigint, true) ->> 'ok')::boolean, 'Jordan approved');
reset role;
select pg_temp.expect_pay((select status::text = 'active' and pro_until > now() + interval '27 days'
    from public.drivers where id = 'fa400000-0000-0000-0000-000000000003'), 'a pending account that paid is active');
select pg_temp.expect_pay((select currency = 'JOD' and country = 'JO' from public.payment_requests where transfer_reference = 'CLIQ-555'), 'request kept in dinars');

update public.payment_settings set enabled = false, iban = null, cliq = null, account_name = null, bank_name = null,
    price_quarter = null, discount_year = 0, promo_pct = 0, promo_ends_at = null, promo_message = null;

-- The administration ends access now; a driver cannot.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_end_access('fa400000-0000-0000-0000-000000000002', 'test reason', gen_random_uuid());
    raise exception 'EXPECTATION FAILED: a driver ended access';
exception when insufficient_privilege then null;
end $$;
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000001', false);
select public.admin_end_access('fa400000-0000-0000-0000-000000000002', 'حوالة مستردة', gen_random_uuid());
reset role;
select pg_temp.expect_pay((select pro_until <= now() from public.drivers where id = 'fa400000-0000-0000-0000-000000000002'), 'access ended now');
select pg_temp.expect_pay((select body like 'حوالة مستردة%' from public.driver_notifications
    where driver_id = 'fa400000-0000-0000-0000-000000000002' and kind = 'account' order by created_at desc limit 1), 'the driver is told why');
select pg_temp.expect_pay((select count(*) from public.audit_log where action = 'end_access') = 1, 'ending access is audited');
