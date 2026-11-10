-- Sabbaq's social links (0032): the administration sets them, only valid platform links are kept,
-- and every phone sees only the ones switched on.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_sl(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_sl(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('fa700000-0000-0000-0000-000000000001', 'sl-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('fa700000-0000-0000-0000-000000000002', 'sl-driver@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('fa700000-0000-0000-0000-000000000001');

-- Nothing is shown before the administration fills a link.
set role anon;
select pg_temp.expect_sl(public.social_links() = '[]'::jsonb, 'none at first');

-- A driver cannot change them.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa700000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_set_social_link('tiktok', 'https://www.tiktok.com/@sabbaq', true);
    raise exception 'EXPECTATION FAILED: a driver set a link';
exception when insufficient_privilege then null;
end $$;

select set_config('request.jwt.claim.sub', 'fa700000-0000-0000-0000-000000000001', false);
select pg_temp.expect_sl(public.admin_set_social_link('tiktok', 'https://evil.example.com/@sabbaq', true) ->> 'error' = 'bad_url', 'another domain');
select pg_temp.expect_sl(public.admin_set_social_link('tiktok', 'http://www.tiktok.com/@sabbaq', true) ->> 'error' = 'bad_url', 'not https');
select pg_temp.expect_sl(public.admin_set_social_link('whatsapp_group', 'https://chat.whatsapp.com.evil.com/AbC', true) ->> 'error' = 'bad_url', 'look-alike host');
select pg_temp.expect_sl(public.admin_set_social_link('facebook', '', true) ->> 'error' = 'no_url', 'on without a link');
select pg_temp.expect_sl(public.admin_set_social_link('myspace', 'https://myspace.com/x', true) ->> 'error' = 'bad_kind', 'unknown platform');
select pg_temp.expect_sl((public.admin_set_social_link('whatsapp_group', 'https://chat.whatsapp.com/AbCdEf123', true) ->> 'ok')::boolean, 'group');
select pg_temp.expect_sl((public.admin_set_social_link('tiktok', ' https://www.tiktok.com/@sabbaq ', true) ->> 'ok')::boolean, 'tiktok, trimmed');
select pg_temp.expect_sl((public.admin_set_social_link('facebook', 'https://www.facebook.com/sabbaq', false) ->> 'ok')::boolean, 'facebook saved, off');
select pg_temp.expect_sl(jsonb_array_length(public.admin_social_links()) = 10, 'the administration sees every platform');
-- 0069: the quick button takes a group, a channel or a number, and nothing else.
select pg_temp.expect_sl(public.admin_set_social_link('whatsapp_quick', 'https://wa.me.evil.com/966500000000', false) ->> 'error' = 'bad_url', 'quick: look-alike host');
select pg_temp.expect_sl(public.admin_set_social_link('whatsapp_quick', 'https://wa.me/12', false) ->> 'error' = 'bad_url', 'quick: too short a number');
select pg_temp.expect_sl(public.admin_set_social_link('whatsapp_quick', 'https://wa.me/966500000000?text=hi', false) ->> 'error' = 'bad_url', 'quick: no prefilled text');
select pg_temp.expect_sl((public.admin_set_social_link('whatsapp_quick', 'https://chat.whatsapp.com/AbCdEf123', false) ->> 'ok')::boolean, 'quick: a group');
select pg_temp.expect_sl((public.admin_set_social_link('whatsapp_quick', 'https://wa.me/966500000000', false) ->> 'ok')::boolean, 'quick: a number, off');

-- Phones see only what is on, in order.
set role anon;
select pg_temp.expect_sl(public.social_links() = '[{"kind":"whatsapp_group","url":"https://chat.whatsapp.com/AbCdEf123"},
    {"kind":"tiktok","url":"https://www.tiktok.com/@sabbaq"}]'::jsonb, 'only the links switched on');

-- Clearing a link switches it off; every change is audited.
set role authenticated;
select set_config('request.jwt.claim.sub', 'fa700000-0000-0000-0000-000000000001', false);
select pg_temp.expect_sl((public.admin_set_social_link('tiktok', '', true) ->> 'error') = 'no_url', 'cannot keep on while empty');
select pg_temp.expect_sl((public.admin_set_social_link('tiktok', null, false) ->> 'ok')::boolean, 'cleared');
reset role;
select pg_temp.expect_sl((select not enabled and url is null from public.social_links where kind = 'tiktok'), 'cleared and off');
select pg_temp.expect_sl((select count(*) from public.audit_log where action = 'set_social_link') = 6, 'audited');
