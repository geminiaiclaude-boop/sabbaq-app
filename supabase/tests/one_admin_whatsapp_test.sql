-- One administration WhatsApp number (0036): the subscription buttons follow the offer policy's
-- number unless the bank-transfer settings set a per-country override.
-- Runs after payment_requests_test.sql and reuses its Saudi driver.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_wa(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_wa(boolean, text) to authenticated, anon;

reset role;
update public.commercial_policy set admin_whatsapp = '966500000499' where singleton;
update public.payment_settings set whatsapp = null where country = 'SA';
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa400000-0000-0000-0000-000000000002', false);
select pg_temp.expect_wa(public.payment_offer() ->> 'whatsapp' = '966500000499', 'no override: the main number');

reset role;
update public.payment_settings set whatsapp = '966500000911' where country = 'SA';
set role authenticated;
select pg_temp.expect_wa(public.payment_offer() ->> 'whatsapp' = '966500000911', 'a per-country override wins');

-- Changing the main number in the panel reaches the buttons at once.
reset role;
update public.payment_settings set whatsapp = null where country = 'SA';
update public.commercial_policy set admin_whatsapp = '966500000777' where singleton;
set role authenticated;
select pg_temp.expect_wa(public.payment_offer() ->> 'whatsapp' = '966500000777', 'the new main number');
reset role;
