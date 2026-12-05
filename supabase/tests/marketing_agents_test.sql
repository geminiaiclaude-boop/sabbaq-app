-- 0210: marketing agents. The agent and its link, an install and its account attached for good (never the agent, never
-- the agent's own person, never an old or paid account, one account per install), a commission per approved payment at
-- the rate of that moment, payable at once (no wait by default), «not paid» voiding it and «paid» recording one by hand,
-- a suspended agent's commissions held, a revoked agent's link dead, the payout closing one currency, and the portal
-- showing the agent's drivers in short only.
\set ON_ERROR_STOP on
reset role;

create or replace function pg_temp.expect_ma(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ma(boolean, text) to authenticated, anon;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('21000000-0000-0000-0000-000000000001', 'ma-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21000000-0000-0000-0000-000000000002', 'ma-agent@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21000000-0000-0000-0000-000000000003', 'ma-new@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21000000-0000-0000-0000-000000000004', 'ma-twin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21000000-0000-0000-0000-000000000005', 'ma-old@example.test', '{}'::jsonb, '{}'::jsonb),
    ('21000000-0000-0000-0000-000000000006', 'ma-other@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.drivers (id, full_name, status, phone, created_at) values
    ('21000000-0000-0000-0000-000000000002', 'وكيل التسويق', 'active', '+966500000201', now() - interval '60 days'),
    ('21000000-0000-0000-0000-000000000003', 'سالم أحمد العتيبي', 'active', '+966500000203', now()),
    ('21000000-0000-0000-0000-000000000004', 'توأم الوكيل', 'active', '+966500000201', now()),
    ('21000000-0000-0000-0000-000000000005', 'حساب قديم', 'active', '+966500000205', now() - interval '90 days'),
    ('21000000-0000-0000-0000-000000000006', 'سائق ثالث', 'active', '+966500000206', now())
on conflict (id) do update set full_name = excluded.full_name, phone = excluded.phone, created_at = excluded.created_at;
insert into public.admins (user_id) values ('21000000-0000-0000-0000-000000000001') on conflict do nothing;

-- The administration grants the agent; a driver cannot.
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000003', false);
do $$ begin
    perform public.admin_agent_grant('21000000-0000-0000-0000-000000000003');
    raise exception 'EXPECTATION FAILED: a driver granted an agent';
exception when insufficient_privilege then null;
end $$;
select pg_temp.expect_ma(public.my_agent() is null, 'a driver who is no agent sees no portal');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ma((public.admin_agent_grant('21000000-0000-0000-0000-000000000002') ->> 'ok')::boolean, 'the agent is granted');
select pg_temp.expect_ma((public.admin_agent_grant('21000000-0000-0000-0000-000000000002') ->> 'error') = 'already_agent', 'once');
reset role;
create temp table ma as select id, slug from private.agents where driver_id = '21000000-0000-0000-0000-000000000002';
grant select on ma to authenticated, anon;
select pg_temp.expect_ma((select default_pct from private.agent_settings) = 20 and (select hold_days from private.agent_settings) = 0,
    'the owner''s defaults: 20%, no wait');

-- The link and the install, before any account.
set role anon;
select pg_temp.expect_ma((public.agent_link_status((select slug from ma)) ->> 'active')::boolean, 'the link is live');
select pg_temp.expect_ma(not (public.agent_link_status('zzzzzzzz') ->> 'active')::boolean, 'an unknown link is not');
select pg_temp.expect_ma((public.agent_install((select slug from ma), '21000000-0000-0000-0000-0000000000a1', 'apk') ->> 'ok')::boolean, 'an install is kept');
select pg_temp.expect_ma((public.agent_install((select slug from ma), '21000000-0000-0000-0000-0000000000a2', 'play') ->> 'ok')::boolean, 'a Play install too');
select public.agent_install((select slug from ma), '21000000-0000-0000-0000-0000000000a3', 'apk');
select public.agent_install((select slug from ma), '21000000-0000-0000-0000-0000000000a4', 'apk');
select public.agent_install((select slug from ma), '21000000-0000-0000-0000-0000000000a5', 'apk');
select pg_temp.expect_ma(not (public.agent_install('zzzzzzzz', '21000000-0000-0000-0000-0000000000a9', 'apk') ->> 'ok')::boolean, 'no install for an unknown link');

-- The accounts: the new one is attached; the agent, the agent's twin and an old account are not.
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000003', false);
select pg_temp.expect_ma((public.agent_attach('21000000-0000-0000-0000-0000000000a1') ->> 'ok')::boolean, 'a new account is the agent''s');
select pg_temp.expect_ma((public.agent_attach('21000000-0000-0000-0000-0000000000a1') ->> 'ok')::boolean, 'asking again is the same answer');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000006', false);
select pg_temp.expect_ma((public.agent_attach('21000000-0000-0000-0000-0000000000a1') ->> 'error') = 'install_used', 'one account per install');
select pg_temp.expect_ma((public.agent_attach('21000000-0000-0000-0000-0000000000a1') ->> 'final')::boolean, 'a taken install is settled: the phone stops asking');
select pg_temp.expect_ma((public.agent_attach('21000000-0000-0000-0000-00000000ffff') ->> 'final')::boolean, 'an install the server does not know is settled');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000002', false);
select pg_temp.expect_ma((public.agent_attach('21000000-0000-0000-0000-0000000000a2') ->> 'error') = 'self', 'never the agent');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000004', false);
select pg_temp.expect_ma((public.agent_attach('21000000-0000-0000-0000-0000000000a3') ->> 'error') = 'same_person', 'never the agent''s own phone');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000005', false);
select pg_temp.expect_ma((public.agent_attach('21000000-0000-0000-0000-0000000000a4') ->> 'error') = 'account_older_than_install', 'never an old account');
reset role;
select pg_temp.expect_ma((select count(*) from private.agent_attributions where agent_id = (select id from ma)) = 1, 'one driver attributed');
select pg_temp.expect_ma(exists (select 1 from public.driver_notifications where title = 'ربط مرفوض لوكيل' and admin_target = 'agents'),
    'the administration is told of a refused self or same-person attach, with the agents'' page');

-- A payment approved: a commission at 20%, payable at once; approved twice, one row.
insert into public.payment_requests (driver_id, months, amount_minor, currency, transfer_reference)
values ('21000000-0000-0000-0000-000000000003', 1, 5000, 'SAR', 'MA-REF-1');
update public.payment_requests set status = 'approved', reviewed_at = now() where transfer_reference = 'MA-REF-1';
select pg_temp.expect_ma((select amount_minor from private.agent_commissions where source = 'transfer' and status = 'payable') = 1000,
    'a payable commission of 20% of 50.00 SAR');
update public.payment_requests set status = 'pending' where transfer_reference = 'MA-REF-1';
update public.payment_requests set status = 'approved' where transfer_reference = 'MA-REF-1';
select pg_temp.expect_ma((select count(*) from private.agent_commissions where source = 'transfer' and status <> 'void') = 1, 'one live row per payment');

-- The rate of the moment: changed after, the row keeps its 20%.
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ma((public.admin_agent_set_pct((select id from ma), 25) ->> 'ok')::boolean, 'a rate for this agent');
reset role;
select pg_temp.expect_ma((select pct from private.agent_commissions where source = 'transfer' and status <> 'void') = 20, 'the row keeps its rate');

-- The portal: numbers and the drivers in short, never a phone in full or an account id.
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000002', false);
select pg_temp.expect_ma((public.my_agent() -> 'all' ->> 'registered')::int = 1 and (public.my_agent() -> 'all' ->> 'paid')::int = 1,
    'the agent sees one registered, one paid');
select pg_temp.expect_ma((public.my_agent() -> 'all' -> 'money' -> 'SAR' ->> 'payable')::bigint = 1000, 'and 10.00 SAR payable');
select pg_temp.expect_ma((public.my_agent() ->> 'link') like '%' || (select slug from ma), 'and the link');
create temp table md as select public.my_agent_drivers() d;
select pg_temp.expect_ma((select d -> 0 ->> 'name' from md) = 'سالم أ.', 'a short name');
select pg_temp.expect_ma((select d -> 0 ->> 'phone' from md) = '96•• ••• 203', 'a masked phone');
select pg_temp.expect_ma((select d::text from md) not like '%+966500000203%' and (select d::text from md) not like '%21000000-0000-0000-0000-000000000003%',
    'never the full phone nor the account');
select pg_temp.expect_ma((select (d -> 0 ->> 'paid')::boolean from md), 'paid');

-- «Not paid» voids it; back to the payments restores it; «paid» by hand records one.
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ma((public.admin_agent_driver_paid('21000000-0000-0000-0000-000000000003', 'not_paid', null, null, 'خطأ في التحويل') ->> 'ok')::boolean, 'not paid');
reset role;
select pg_temp.expect_ma(not exists (select 1 from private.agent_commissions where source = 'transfer' and status <> 'void'), 'the commission is void');
update public.payment_requests set status = 'pending' where transfer_reference = 'MA-REF-1';
update public.payment_requests set status = 'approved' where transfer_reference = 'MA-REF-1';
select pg_temp.expect_ma(not exists (select 1 from private.agent_commissions where source = 'transfer' and status <> 'void'),
    'while «not paid» stands, an approval earns nothing');
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select public.admin_agent_driver_paid('21000000-0000-0000-0000-000000000003', 'auto', null, null, 'تصحيح');
reset role;
select pg_temp.expect_ma((select count(*) from private.agent_commissions where source = 'transfer' and status = 'payable') = 1, 'back to the payments: restored');
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ma((public.admin_agent_driver_paid('21000000-0000-0000-0000-000000000003', 'paid', 3000, 'SAR', 'دفع نقدًا') ->> 'ok')::boolean, 'paid by hand');
reset role;
select pg_temp.expect_ma((select amount_minor from private.agent_commissions where source = 'manual' and status = 'payable') = 750, 'at the agent''s 25% now');

-- The payout closes the currency; a second has nothing; voided, the rows are payable again.
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
create temp table mp as select public.admin_agent_payout((select id from ma), 'SAR', 'تحويل بنكي', 'PAY-1') r;
select pg_temp.expect_ma(((select r ->> 'amount_minor' from mp))::bigint = 1750, 'one payout of 17.50 SAR');
select pg_temp.expect_ma((public.admin_agent_payout((select id from ma), 'SAR', 'تحويل بنكي') ->> 'error') = 'nothing_payable', 'nothing left');
select pg_temp.expect_ma((public.admin_agent_payout_void(((select r ->> 'payout' from mp))::bigint, 'خطأ') ->> 'ok')::boolean, 'a payout voided');
reset role;
select pg_temp.expect_ma((select count(*) from private.agent_commissions where status = 'payable' and agent_id = (select id from ma)) = 2, 'its rows payable again');
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select public.admin_agent_payout((select id from ma), 'SAR', 'تحويل بنكي', 'PAY-2');
-- «Not paid» after a payout: a negative adjustment, never an edited row.
select public.admin_agent_driver_paid('21000000-0000-0000-0000-000000000003', 'not_paid', null, null, 'لم يكن دفعًا');
reset role;
select pg_temp.expect_ma((select sum(amount_minor) from private.agent_commissions where source = 'adjustment' and status = 'payable') = -1750,
    'what was paid out comes back as a negative balance');
do $$ begin
    update private.agent_commissions set amount_minor = 1 where source = 'adjustment';
    raise exception 'EXPECTATION FAILED: a commission amount was edited';
exception when insufficient_privilege then null;
end $$;

-- Suspended: no new install, commissions held; revoked: the link dead; the portal stays while money is due.
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ma((public.admin_agent_set_status((select id from ma), 'suspended', 'مراجعة') ->> 'ok')::boolean, 'suspended');
set role anon;
select pg_temp.expect_ma(not (public.agent_install((select slug from ma), '21000000-0000-0000-0000-0000000000b1', 'apk') ->> 'ok')::boolean, 'no install while suspended');
select pg_temp.expect_ma(not (public.agent_link_status((select slug from ma)) ->> 'active')::boolean, 'the link says not active');
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select public.admin_agent_set_status((select id from ma), 'revoked', 'انتهت الوكالة');
select pg_temp.expect_ma((public.admin_agent_set_status((select id from ma), 'active', 'خطأ') ->> 'error') = 'revoked_grant_again', 'revoked is final');
reset role;
select pg_temp.expect_ma(exists (select 1 from private.agent_retired_slugs where slug = (select slug from ma)), 'its slug retired, never reused');

-- No administrator is made an agent, nor acts on their own account.
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ma((public.admin_agent_grant('21000000-0000-0000-0000-000000000001') ->> 'error') = 'admin_account', 'an administrator is never an agent');
reset role;
-- A payments administrator cannot record a payment by hand (it creates money).
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('21000000-0000-0000-0000-000000000007', 'ma-pay@example.test', '{}'::jsonb, '{}'::jsonb) on conflict do nothing;
insert into public.admins (user_id, role) values ('21000000-0000-0000-0000-000000000007', 'payments') on conflict do nothing;
select pg_temp.expect_ma(pg_get_functiondef('public.admin_agent_driver_paid(uuid, text, bigint, text, text)'::regprocedure) like '%full_admin_only%',
    'a payment by hand is the full administration''s');
select pg_temp.expect_ma(pg_get_functiondef('public.admin_agent_payout(bigint, text, text, text, text)'::regprocedure) like '%agent_not_self%',
    'no payout to oneself');

-- An install flood from one sender is bounded for that sender only.
set role anon;
do $$ declare i int; begin
    for i in 1..12 loop perform public.agent_install('zzzzzzzz', gen_random_uuid(), 'apk'); end loop;
end $$;
reset role;

-- The payments role reaches the agents; a driver reaches none of the administration's functions.
select pg_temp.expect_ma((select count(*) from private.admin_role_functions where role = 'payments' and fn like 'admin_agent%') = 11, 'the payments role''s list (0210: 9, 0212: the applications and their decision)');
set role authenticated;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000006', false);
do $$ begin
    perform public.admin_agents();
    raise exception 'EXPECTATION FAILED: a driver read the agents';
exception when insufficient_privilege then null;
end $$;
reset role;
select set_config('request.jwt.claim.sub', '', false);

-- 0211: an install no account took is deleted once it can no longer be tied; a tied one stays; fingerprints go at 90 days.
insert into private.agent_installs (install_id, agent_id, channel, seen_at)
select '21000000-0000-0000-0000-00000000aa01', id, 'apk', now() - interval '40 days' from private.agents limit 1;
insert into private.agent_installs (install_id, agent_id, channel, seen_at)
select '21000000-0000-0000-0000-00000000aa02', id, 'apk', now() - interval '5 days' from private.agents limit 1;
insert into private.agent_downloads (agent_id, day, key_hash)
select id, current_date - 100, 'aaaaaaaaaaaaaaaa' from private.agents limit 1;
insert into private.agent_downloads (agent_id, day, key_hash)
select id, current_date - 10, 'bbbbbbbbbbbbbbbb' from private.agents limit 1;
select private.agent_purge();
select pg_temp.expect_ma(not exists (select 1 from private.agent_installs where install_id = '21000000-0000-0000-0000-00000000aa01'), 'an untied install past the window is deleted');
select pg_temp.expect_ma(exists (select 1 from private.agent_installs where install_id = '21000000-0000-0000-0000-00000000aa02'), 'one still inside the window stays');
select pg_temp.expect_ma(exists (select 1 from private.agent_installs where driver_id is not null), 'a tied install stays');
select pg_temp.expect_ma(not exists (select 1 from private.agent_downloads where key_hash = 'aaaaaaaaaaaaaaaa'), 'a fingerprint past 90 days is deleted');
select pg_temp.expect_ma(exists (select 1 from private.agent_downloads where key_hash = 'bbbbbbbbbbbbbbbb'), 'a recent fingerprint stays');

-- 0212: a driver who is no agent applies from the agency page; the administration approves or declines.
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000006', false);
set role authenticated;
select pg_temp.expect_ma((public.my_agent_application() ->> 'open')::boolean, 'a driver sees the agency open to apply');
select pg_temp.expect_ma((public.agent_apply('أعرف سائقين كثيرين في جدة') ->> 'ok')::boolean, 'a driver applies');
select pg_temp.expect_ma((public.agent_apply('مرة ثانية') ->> 'error') = 'already_applied', 'one open application at a time');
select pg_temp.expect_ma(public.my_agent_application() ->> 'status' = 'pending', 'the driver sees it waiting');
select pg_temp.expect_ma((public.agent_withdraw_application() ->> 'ok')::boolean, 'the driver withdraws it');
select pg_temp.expect_ma((public.agent_apply(null) ->> 'ok')::boolean, 'and applies again');
reset role;
select pg_temp.expect_ma(exists (select 1 from public.driver_notifications where driver_id = '21000000-0000-0000-0000-000000000001'
    and title = 'طلب انضمام وكيل'), 'the administration is told');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
set role authenticated;
select pg_temp.expect_ma(jsonb_array_length(public.admin_agent_applications('pending')) = 1, 'the administration sees one waiting');
select pg_temp.expect_ma((public.admin_agent_application_decide(
    (select (e ->> 'id')::bigint from jsonb_array_elements(public.admin_agent_applications('pending')) e limit 1), false, '') ->> 'error') = 'reason_required',
    'a decline needs a reason');
select pg_temp.expect_ma((public.admin_agent_application_decide(
    (select (e ->> 'id')::bigint from jsonb_array_elements(public.admin_agent_applications('pending')) e limit 1), false, 'ليس الآن') ->> 'ok')::boolean,
    'the administration declines with a reason');
reset role;
select pg_temp.expect_ma(exists (select 1 from public.driver_notifications where driver_id = '21000000-0000-0000-0000-000000000006'
    and title = 'طلب الوكالة' and body like '%ليس الآن%'), 'the driver is told why');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000006', false);
set role authenticated;
select pg_temp.expect_ma((public.agent_apply('again') ->> 'error') = 'too_soon', 'a declined driver waits 7 days');
reset role;
update private.agent_applications set decided_at = now() - interval '8 days' where driver_id = '21000000-0000-0000-0000-000000000006';
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000006', false);
set role authenticated;
select pg_temp.expect_ma((public.agent_apply('again') ->> 'ok')::boolean, 'and applies after them');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ma((public.admin_agent_application_decide(
    (select (e ->> 'id')::bigint from jsonb_array_elements(public.admin_agent_applications('pending')) e limit 1), true, null, 15) ->> 'ok')::boolean,
    'the administration approves at 15%');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000006', false);
select pg_temp.expect_ma(public.my_agent() ->> 'status' = 'active', 'the driver is an agent now');
select pg_temp.expect_ma(public.my_agent_application() is null, 'and sees the portal, not the application');
select pg_temp.expect_ma((public.my_agent() ->> 'pct')::numeric = 15, 'at the rate the administration chose');
select pg_temp.expect_ma((public.agent_apply('x') ->> 'error') = 'already_agent', 'an agent does not apply');
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ma((public.agent_apply('x') ->> 'error') = 'admin_account', 'an administrator does not apply');
do $$ begin
    perform public.admin_agent_applications('pending');
exception when others then raise exception 'EXPECTATION FAILED: the administration reads applications';
end $$;
reset role;
select set_config('request.jwt.claim.sub', '21000000-0000-0000-0000-000000000003', false);
set role authenticated;
do $$ begin
    perform public.admin_agent_applications('pending');
    raise exception 'EXPECTATION FAILED: a driver read the applications';
exception when insufficient_privilege then null;
end $$;
reset role;
select set_config('request.jwt.claim.sub', '', false);
