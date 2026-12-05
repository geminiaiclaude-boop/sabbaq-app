-- 0068: the announcements board.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_an(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_an(boolean, text) to authenticated, anon;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('68000000-0000-0000-0000-000000000001', 'an-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('68000000-0000-0000-0000-000000000002', 'an-trial@example.test', '{}'::jsonb, '{}'::jsonb),
    ('68000000-0000-0000-0000-000000000003', 'an-pro@example.test', '{}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('68000000-0000-0000-0000-000000000001');
insert into public.drivers (id, full_name, trial_until) values ('68000000-0000-0000-0000-000000000002', 'Trial', now() + interval '2 days');
insert into public.drivers (id, full_name, pro_until) values ('68000000-0000-0000-0000-000000000003', 'Pro', now() + interval '20 days');

set role authenticated;
-- A driver publishes nothing.
select set_config('request.jwt.claim.sub', '68000000-0000-0000-0000-000000000002', false);
do $$ begin
    perform public.admin_publish_announcement('x', '', 'campaign', '[]'::jsonb, 'all', null, null, gen_random_uuid());
    raise exception 'EXPECTATION FAILED: a driver published an announcement';
exception when insufficient_privilege then null;
end $$;

select set_config('request.jwt.claim.sub', '68000000-0000-0000-0000-000000000001', false);
select pg_temp.expect_an(public.admin_publish_announcement('', 'b', 'campaign', '[]'::jsonb, 'all', null, null, gen_random_uuid()) ->> 'error' = 'bad_title', 'an empty title');
select pg_temp.expect_an(public.admin_publish_announcement('t', 'b', 'skull', '[]'::jsonb, 'all', null, null, gen_random_uuid()) ->> 'error' = 'bad_icon', 'an icon the app cannot draw');
select pg_temp.expect_an(public.admin_publish_announcement('t', 'b', 'gift', '[{"label":"x","url":"http://a.com"}]'::jsonb, 'all', null, null, gen_random_uuid()) ->> 'error' = 'bad_button_url', 'plain http');
select pg_temp.expect_an(public.admin_publish_announcement('t', 'b', 'gift', '[{"label":"x","url":"javascript:alert(1)"}]'::jsonb, 'all', null, null, gen_random_uuid()) ->> 'error' = 'bad_button_url', 'a script link');
select pg_temp.expect_an(public.admin_publish_announcement('t', 'b', 'gift', '[{"label":"x","url":"app:wallet"}]'::jsonb, 'all', null, null, gen_random_uuid()) ->> 'error' = 'bad_button_url', 'an unknown page');
select pg_temp.expect_an(public.admin_publish_announcement('t', 'b', 'gift',
    '[{"label":"a","url":"app:account"},{"label":"b","url":"app:support"},{"label":"c","url":"app:zones"},{"label":"d","url":"app:settings"}]'::jsonb, 'all', null, null, gen_random_uuid()) ->> 'error' = 'bad_buttons', 'four buttons');
select pg_temp.expect_an(public.admin_publish_announcement('t', 'b', 'gift', '[{"label":"","url":"app:account"}]'::jsonb, 'all', null, null, gen_random_uuid()) ->> 'error' = 'bad_button_label', 'a button without words');
select pg_temp.expect_an(public.admin_publish_announcement('t', 'b', 'gift', '[]'::jsonb, 'all', 0, null, gen_random_uuid()) ->> 'error' = 'bad_days', 'zero days');

create temp table an_ids (k text, id bigint);
grant all on an_ids to authenticated;
insert into an_ids select 'all', (public.admin_publish_announcement(' عرض الأسبوع ', 'خصم 20٪', 'discount',
    '[{"label":" اشترك ","url":"app:account"},{"label":"واتساب","url":"https://wa.me/966500000000"}]'::jsonb, 'all', 7, null, gen_random_uuid()) ->> 'id')::bigint;
insert into an_ids select 'trial', (public.admin_publish_announcement('للتجربة', '', 'gift', '[]'::jsonb, 'trial', null, null, gen_random_uuid()) ->> 'id')::bigint;
insert into an_ids select 'stopped', (public.admin_publish_announcement('أُوقف', '', 'info', '[]'::jsonb, 'all', null, null, gen_random_uuid()) ->> 'id')::bigint;
select pg_temp.expect_an((public.admin_stop_announcement((select id from an_ids where k = 'stopped')) ->> 'ok')::boolean, 'stopping');
select pg_temp.expect_an(public.admin_stop_announcement((select id from an_ids where k = 'stopped')) ->> 'error' = 'not_found', 'stopping twice');

-- The trial driver sees both live ones meant for it; the subscriber only the one for all.
select set_config('request.jwt.claim.sub', '68000000-0000-0000-0000-000000000002', false);
create temp table an_trial as select public.announcements() a;
select pg_temp.expect_an((select jsonb_array_length(a) = 2 from an_trial), 'the trial driver sees two');
select pg_temp.expect_an((select a -> 1 ->> 'title' = 'عرض الأسبوع' and a -> 1 -> 'buttons' -> 0 ->> 'label' = 'اشترك' from an_trial), 'trimmed title and button');
select public.announcement_seen((select id from an_ids where k = 'all'));
select public.announcement_seen((select id from an_ids where k = 'all'), true);
select public.announcement_seen((select id from an_ids where k = 'all'));
select set_config('request.jwt.claim.sub', '68000000-0000-0000-0000-000000000003', false);
select pg_temp.expect_an((select jsonb_array_length(public.announcements()) = 1), 'the subscriber sees one');
select public.announcement_seen((select id from an_ids where k = 'all'));

select set_config('request.jwt.claim.sub', '68000000-0000-0000-0000-000000000001', false);
create temp table an_admin as select public.admin_announcements() a;
select pg_temp.expect_an((select e ->> 'shown' = '2' and e ->> 'clicked' = '1' and (e ->> 'live')::boolean
    from an_admin, jsonb_array_elements(a) e where (e ->> 'id')::bigint = (select id from an_ids where k = 'all')), 'once per account, the tap kept');
select pg_temp.expect_an((select not (e ->> 'live')::boolean from an_admin, jsonb_array_elements(a) e
    where (e ->> 'id')::bigint = (select id from an_ids where k = 'stopped')), 'the stopped one is not live');
reset role;
select pg_temp.expect_an((select count(*) = 2 from public.audit_log where action = 'announcement_publish'
    and target in (select id::text from an_ids where k in ('all', 'trial'))), 'publishing is audited');

delete from public.announcements where id in (select id from an_ids);
delete from public.audit_log where action in ('announcement_publish', 'announcement_stop') and target in (select id::text from an_ids);
delete from public.drivers where id in ('68000000-0000-0000-0000-000000000002', '68000000-0000-0000-0000-000000000003');
delete from public.admins where user_id = '68000000-0000-0000-0000-000000000001';
delete from auth.users where id in ('68000000-0000-0000-0000-000000000001', '68000000-0000-0000-0000-000000000002', '68000000-0000-0000-0000-000000000003');
