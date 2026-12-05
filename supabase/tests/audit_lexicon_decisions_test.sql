-- 0091: an administrator's decision on a learned word is in the audit log; the learning job's own changes are not.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_ld(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;
grant execute on function pg_temp.expect_ld(boolean, text) to authenticated;

reset role;
insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data)
values ('a0910000-0000-0000-0000-000000000001', 'audit-lexicon@example.test', '{"provider":"google","providers":["google"]}'::jsonb, '{}'::jsonb);
insert into public.admins (user_id) values ('a0910000-0000-0000-0000-000000000001');
-- Written by the learning job: no signed-in user (an earlier suite left one in this session), so not logged.
select set_config('request.jwt.claim.sub', '', false);
insert into public.lexicon_proposals (category, word, status) values ('accept', 'قبول الطلب الآن', 'shadow');
create temp table ld_proposal as select id from public.lexicon_proposals where word = 'قبول الطلب الآن';
select pg_temp.expect_ld(not exists (select 1 from public.audit_log where action like 'lexicon_proposals_%'
    and target = (select id::text from ld_proposal)), 'the learning job is not logged');
grant select on ld_proposal to authenticated;

set role authenticated;
select set_config('request.jwt.claim.sub', 'a0910000-0000-0000-0000-000000000001', false);
select pg_temp.expect_ld(public.admin_decide_proposal((select id from ld_proposal), 'reject') ->> 'status' = 'rejected', 'the word is rejected');
reset role;
select pg_temp.expect_ld(exists (
    select 1 from public.audit_log
    where action = 'lexicon_proposals_update' and actor = 'a0910000-0000-0000-0000-000000000001'
      and target = (select id::text from ld_proposal) and detail ->> 'status' = 'rejected'),
    'the decision is in the audit log with its administrator');
