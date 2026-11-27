-- Paying during the trial keeps the trial's remaining days (0084): the paid days start where the trial ends; taking
-- days away never grants paid days during a trial.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_pt(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end $$;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('84000000-0000-0000-0000-000000000001', 'pt-admin@example.test', '{}'::jsonb, '{}'::jsonb),
    ('84000000-0000-0000-0000-000000000002', 'pt-trial@example.test', '{}'::jsonb, '{}'::jsonb) on conflict (id) do nothing;
insert into public.admins (user_id) values ('84000000-0000-0000-0000-000000000001') on conflict do nothing;
insert into public.drivers (id, full_name, status, trial_until) values
    ('84000000-0000-0000-0000-000000000002', 'في التجربة', 'active', now() + interval '5 days') on conflict (id) do nothing;

set role authenticated;
select set_config('request.jwt.claim.sub', '84000000-0000-0000-0000-000000000001', false);
select public.admin_grant_days('84000000-0000-0000-0000-000000000002', 30, null, gen_random_uuid());
reset role;
select pg_temp.expect_pt((select pro_until > now() + interval '34 days 23 hours' and pro_until < now() + interval '35 days 1 hour'
    from public.drivers where id = '84000000-0000-0000-0000-000000000002'), 'a month paid on trial day 2 of 7 ends 35 days from now');

-- Days taken away during a trial count from the subscription alone: no paid days are created by a removal.
update public.drivers set pro_until = null where id = '84000000-0000-0000-0000-000000000002';
set role authenticated;
select public.admin_grant_days('84000000-0000-0000-0000-000000000002', -3, null, gen_random_uuid());
reset role;
select pg_temp.expect_pt((select coalesce(pro_until, now()) <= now() + interval '1 minute'
    from public.drivers where id = '84000000-0000-0000-0000-000000000002'), 'taking days away grants nothing during a trial');

delete from public.drivers where id = '84000000-0000-0000-0000-000000000002';
