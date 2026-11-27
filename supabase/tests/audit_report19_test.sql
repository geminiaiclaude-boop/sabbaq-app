-- Audit 19 (0141): the journeys answer carries the scope's size; the actions that take access away need a reason; a
-- request sent twice is done once; the signatures without the id are closed to accounts.
reset role;
create or replace function pg_temp.expect19(ok boolean, what text) returns void language plpgsql as $$
begin
    if ok is not true then raise exception 'EXPECTATION FAILED: %', what; end if;
end $$;
grant execute on function pg_temp.expect19(boolean, text) to authenticated, anon;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('a1910000-0000-0000-0000-000000000001', 'a19-admin@test.invalid', '{"provider":"google"}', '{}'),
    ('a1910000-0000-0000-0000-000000000002', 'a19-driver@test.invalid', '{"provider":"google"}', '{}')
on conflict do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('a1910000-0000-0000-0000-000000000002', 'A19 Driver', 'active', now() + interval '3 days')
on conflict (id) do nothing;
insert into public.admins (user_id) values ('a1910000-0000-0000-0000-000000000001') on conflict do nothing;

set role authenticated;
select set_config('request.jwt.claim.sub', 'a1910000-0000-0000-0000-000000000001', false);

-- H-02: the scope's own size beside the capped list.
select pg_temp.expect19((public.admin_driver_journeys('active', 30) ->> 'cohort_total')::int
    >= jsonb_array_length(public.admin_driver_journeys('active', 30) -> 'drivers'), 'the scope size is at least the list');
select pg_temp.expect19((public.admin_driver_journeys('new', 30) ->> 'cohort_cap')::int = 1000, 'the cap is named');

-- H-04: no reason, no suspension, block or end.
select pg_temp.expect19(public.admin_set_status('a1910000-0000-0000-0000-000000000002', 'banned', '  ', gen_random_uuid()) ->> 'error' = 'reason_required',
    'a suspension without a reason is refused');
select pg_temp.expect19(public.admin_block_account('a1910000-0000-0000-0000-000000000002', null, gen_random_uuid()) ->> 'error' = 'reason_required',
    'a block without a reason is refused');
select pg_temp.expect19(public.admin_end_access('a1910000-0000-0000-0000-000000000002', 'ab', gen_random_uuid()) ->> 'error' = 'reason_required',
    'two characters are no reason');
reset role;
select pg_temp.expect19((select status = 'active' from public.drivers where id = 'a1910000-0000-0000-0000-000000000002'), 'nothing changed without a reason');
select pg_temp.expect19((select trial_until > now() from public.drivers where id = 'a1910000-0000-0000-0000-000000000002'), 'the trial is untouched');
set role authenticated;

-- A request sent twice: one announcement, one note.
create temp table r19 as select gen_random_uuid() a, gen_random_uuid() n;
select public.admin_announce_to_driver('a1910000-0000-0000-0000-000000000002', 'مرة واحدة', 'نص', 'info', 7, (select a from r19));
select pg_temp.expect19((public.admin_announce_to_driver('a1910000-0000-0000-0000-000000000002', 'مرة واحدة', 'نص', 'info', 7, (select a from r19))
    ->> 'duplicate')::boolean, 'the second send is the first one');
select public.admin_add_driver_note('a1910000-0000-0000-0000-000000000002', 'one note', (select n from r19));
select pg_temp.expect19(jsonb_array_length(public.admin_add_driver_note('a1910000-0000-0000-0000-000000000002', 'one note', (select n from r19))) = 1,
    'the note is written once');
reset role;
select pg_temp.expect19((select count(*) = 1 from public.announcements where driver_id = 'a1910000-0000-0000-0000-000000000002' and title = 'مرة واحدة'),
    'one announcement reached the driver');
set role authenticated;

-- With a reason, once: the suspension is done and kept in the audit.
select set_config('request.jwt.claim.sub', 'a1910000-0000-0000-0000-000000000001', false);
create temp table r19s as select gen_random_uuid() s;
select pg_temp.expect19((public.admin_set_status('a1910000-0000-0000-0000-000000000002', 'banned', 'misuse test', (select s from r19s)) ->> 'ok')::boolean, 'suspended with a reason');
select pg_temp.expect19((public.admin_set_status('a1910000-0000-0000-0000-000000000002', 'banned', 'misuse test', (select s from r19s)) ->> 'duplicate')::boolean, 'suspended once');

-- The signatures without the id are closed to accounts.
do $$ begin
    perform public.admin_block_account('a1910000-0000-0000-0000-000000000002', 'x reason');
    raise exception 'EXPECTATION FAILED: the old block signature is open';
exception when insufficient_privilege then null;
end $$;
do $$ begin
    perform public.admin_add_driver_note('a1910000-0000-0000-0000-000000000002', 'x');
    raise exception 'EXPECTATION FAILED: the old note signature is open';
exception when insufficient_privilege then null;
end $$;
reset role;
select pg_temp.expect19((select status = 'banned' from public.drivers where id = 'a1910000-0000-0000-0000-000000000002'), 'the account is suspended');

-- M-08: the audience count follows announcements()'s own rule.
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1910000-0000-0000-0000-000000000001', false);
select pg_temp.expect19(public.admin_announcement_audience_count('all') >= public.admin_announcement_audience_count('trial'), 'all counts at least the trials');
do $$ begin
    perform public.admin_announcement_audience_count('driver');
    raise exception 'EXPECTATION FAILED: an unknown audience is counted';
exception when sqlstate '22023' then null;
end $$;
reset role;

-- §7.3: «waiting for our reply» lists the open conversations whose last word is the driver's.
reset role;
insert into public.support_threads (driver_id, status, admin_unread, last_message_at)
    values ('a1910000-0000-0000-0000-000000000002', 'open', 1, now() - interval '2 hours') on conflict (driver_id) do nothing;
insert into public.support_messages (driver_id, sender, body, client_id, created_at)
    values ('a1910000-0000-0000-0000-000000000002', 'driver', 'help', gen_random_uuid(), now() - interval '2 hours');
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1910000-0000-0000-0000-000000000001', false);
select pg_temp.expect19(exists (select 1 from jsonb_array_elements(public.admin_support_inbox('open', null, false, 50, 0, true) -> 'threads') t
    where t ->> 'driver_id' = 'a1910000-0000-0000-0000-000000000002'), 'a driver waiting is in the queue');
select pg_temp.expect19((public.admin_support_inbox(null, null, false, 50, 0, false) ->> 'waiting')::int >= 1, 'the waiting count');
reset role;

-- §8: presence, claim, quick replies, the timeline, pinned notes, the wait watch.
set role authenticated;
select set_config('request.jwt.claim.sub', 'a1910000-0000-0000-0000-000000000001', false);
select pg_temp.expect19((public.admin_support_presence('a1910000-0000-0000-0000-000000000002') ->> 'ok')::boolean, 'presence answers');
select pg_temp.expect19((public.admin_support_claim('a1910000-0000-0000-0000-000000000002', true) ->> 'ok')::boolean, 'a conversation is taken');
select pg_temp.expect19((public.admin_support_presence('a1910000-0000-0000-0000-000000000002') ->> 'mine')::boolean, 'it is mine');
select pg_temp.expect19(jsonb_array_length(public.admin_save_canned_reply(null, 'ترحيب', 'مرحبًا بك')) = 1, 'a quick reply is saved');
select pg_temp.expect19(public.admin_save_canned_reply(null, '', 'x') ->> 'error' = 'bad_reply', 'an empty title is refused');
select pg_temp.expect19(exists (select 1 from jsonb_array_elements(public.admin_driver_timeline('a1910000-0000-0000-0000-000000000002')) e
    where e ->> 'kind' = 'signup'), 'the timeline starts at sign-up');
select pg_temp.expect19(exists (select 1 from jsonb_array_elements(public.admin_driver_timeline('a1910000-0000-0000-0000-000000000002')) e
    where e ->> 'what' = 'support_claim'), 'the timeline holds the administration''s actions');
select pg_temp.expect19((public.admin_set_note_pin((select (jsonb_array_elements(public.admin_driver_notes('a1910000-0000-0000-0000-000000000002')) ->> 'id')::bigint limit 1),
    true, 'warning') -> 0 ->> 'pinned')::boolean, 'a pinned note comes first');
reset role;
select private.support_wait_watch();
select pg_temp.expect19((select waiting_told_at is not null from public.support_threads where driver_id = 'a1910000-0000-0000-0000-000000000002'),
    'a driver waiting over 15 minutes is told once');
