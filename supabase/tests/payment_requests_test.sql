-- Paying by bank transfer (0029): server-side amounts, one pending request, admin review.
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
    ('fa400000-0000-0000-0000-000000000002', 'pay-driver@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fa400000-0000-0000-0000-000000000001');
insert into public.drivers (id, status, pro_until) values ('fa400000-0000-0000-0000-000000000002', 'active', now() + interval '10 days')
on conflict (id) do update set status = 'active', pro_until = now() + interval '10 days';
update public.commercial_policy set price_minor = 10000, subscription_days = 30, transfer_enabled = false where singleton;

-- Transfers off: the driver sees it off and cannot send a request.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000002', false);
select pg_temp.expect_pay(not (public.payment_offer() ->> 'enabled')::boolean, 'transfers off by default');
select pg_temp.expect_pay(public.submit_payment_request(1, 'REF123') ->> 'error' = 'transfer_off', 'no request while off');

-- A driver cannot change the settings or review.
do $$ begin
    perform public.admin_set_payment_settings('{"transfer_enabled":true}');
    raise exception 'EXPECTATION FAILED: a driver changed the payment settings';
exception when insufficient_privilege then null;
end $$;

-- The administration turns transfers on with a Saudi IBAN and discounts; a bad IBAN is refused.
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000001', false);
do $$ begin
    perform public.admin_set_payment_settings('{"iban":"DE89370400440532013000"}');
    raise exception 'EXPECTATION FAILED: a non-Saudi IBAN was saved';
exception when check_violation then null;
end $$;
select pg_temp.expect_pay(public.admin_set_payment_settings('{"transfer_enabled":true,"iban":"sa03 8000 0000 6080 1016 7519",
    "account_name":"إدارة سبّاق","bank_name":"الراجحي","discount_quarter":10,"discount_year":20}') ->> 'iban' = 'SA0380000000608010167519',
    'IBAN saved without spaces, upper case');
select pg_temp.expect_pay((public.admin_payment_settings() ->> 'discount_year')::int = 20
    and (public.admin_payment_settings() ->> 'pending')::int = 0, 'the administration reads its settings');

-- Prices: monthly x months less the plan discount; a running promo wins when larger.
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000002', false);
select pg_temp.expect_pay((public.payment_offer() ->> 'enabled')::boolean
    and public.payment_offer() #>> '{plans,0,amount_minor}' = '10000'
    and public.payment_offer() #>> '{plans,1,amount_minor}' = '27000'
    and public.payment_offer() #>> '{plans,2,amount_minor}' = '96000'
    and public.payment_offer() ->> 'iban' = 'SA0380000000608010167519', 'plans priced on the server');
reset role;
update public.commercial_policy set promo_pct = 30, promo_ends_at = now() + interval '1 day', promo_message = 'عرض' where singleton;
set role authenticated;
select pg_temp.expect_pay(public.payment_offer() #>> '{plans,0,amount_minor}' = '7000'
    and public.payment_offer() #>> '{plans,1,amount_minor}' = '21000'
    and public.payment_offer() #>> '{plans,2,amount_minor}' = '84000'
    and public.payment_offer() ->> 'promo_message' = 'عرض', 'a 30% promo beats the 10% and 20% plan discounts');
reset role;
update public.commercial_policy set promo_pct = 0, promo_ends_at = null where singleton;
set role authenticated;

-- Requests: bad input refused; one pending at a time; the amount is the server's.
select pg_temp.expect_pay(public.submit_payment_request(30, 'REF123') ->> 'error' = 'bad_months', '30 months refused');
select pg_temp.expect_pay(public.submit_payment_request(3, 'x') ->> 'error' = 'bad_reference', 'short reference refused');
select pg_temp.expect_pay((public.submit_payment_request(3, ' ref-2026 11 ') ->> 'ok')::boolean, 'request sent');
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
    perform public.admin_review_payment(1, true);
    raise exception 'EXPECTATION FAILED: a driver approved a payment';
exception when insufficient_privilege then null;
end $$;

-- Approval adds 3 x 30 days after the current end, activates, notifies; a second review is refused.
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000001', false);
create temp table pay_req as select (public.admin_payment_requests('pending') -> 0 ->> 'id')::bigint as id;
grant select on pay_req to authenticated;
select pg_temp.expect_pay(public.admin_payment_requests('pending') -> 0 ->> 'reference' = 'REF-202611'
    and public.admin_payment_requests('pending') -> 0 ->> 'amount_minor' = '27000', 'the administration lists it');
select pg_temp.expect_pay((public.admin_review_payment((select id from pay_req), true) ->> 'ok')::boolean, 'approved');
select pg_temp.expect_pay(public.admin_review_payment((select id from pay_req), false) ->> 'error' = 'already_approved', 'reviewed once');
reset role;
select pg_temp.expect_pay((select pro_until between now() + interval '99 days' and now() + interval '101 days'
    from public.drivers where id = 'fa400000-0000-0000-0000-000000000002'), '10 days left + 90 days');
select pg_temp.expect_pay((select count(*) from public.driver_notifications
    where driver_id = 'fa400000-0000-0000-0000-000000000002' and kind = 'success') = 1, 'approval notified');
select pg_temp.expect_pay((select count(*) from public.audit_log where action in ('payment_requested', 'payment_approved')) >= 2, 'audited');

-- A reused reference is refused; a rejection notifies with the note and frees the driver to send again.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000002', false);
select pg_temp.expect_pay(public.submit_payment_request(1, 'REF-202611') ->> 'error' = 'reference_used', 'reference used once');
reset role;
-- The database itself refuses a second live request with the same reference (concurrent sends).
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
select pg_temp.expect_pay((select pro_until < now() + interval '101 days' from public.drivers where id = 'fa400000-0000-0000-0000-000000000002'), 'rejection adds nothing');
update public.commercial_policy set transfer_enabled = false, bank_iban = null, bank_account_name = null, bank_name = null,
    discount_quarter = 0, discount_year = 0 where singleton;
