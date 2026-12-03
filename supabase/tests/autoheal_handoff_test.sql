-- 0209: the self-repair's automatic writer that ends without a profile, or never answers, hands the version over as the
-- «claude_code» writer does: one «waiting» request a day, with a notice that opens the self-repair card (0208).
\set ON_ERROR_STOP on
reset role;

create or replace function pg_temp.expect_ah(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
    ('20900000-0000-0000-0000-000000000001', 'ah-admin@example.test', '{}'::jsonb, '{}'::jsonb) on conflict do nothing;
insert into public.admins (user_id) values ('20900000-0000-0000-0000-000000000001') on conflict do nothing;

select pg_temp.expect_ah(private.autoheal_hand_over('jeeny', '30.1.0', 'no_key'), 'a version ended without a profile is handed over');
select pg_temp.expect_ah((select count(*) from private.autoheal_log where provider = 'jeeny' and version = '30.1.0' and stage = 'waiting') = 1,
    'it waits for the administration');
select pg_temp.expect_ah((select admin_target from public.driver_notifications
                          where driver_id = '20900000-0000-0000-0000-000000000001' order by created_at desc limit 1) = 'autoheal:jeeny:30.1.0',
    'its notice opens the self-repair card for that version');
select pg_temp.expect_ah(not private.autoheal_hand_over('jeeny', '30.1.0', 'model_failed'), 'once a day per version');
select pg_temp.expect_ah(not private.autoheal_hand_over('uber', '1.0', 'no_key'), 'no ride app of ours, nothing');

-- A profile already out for the version is the repair: nothing handed over.
insert into private.autoheal_log (provider, version, stage) values ('bolt', '9.9', 'shadow');
select pg_temp.expect_ah(not private.autoheal_hand_over('bolt', '9.9', 'no_key'), 'a version in repair is not handed over');

-- A request never answered for 20 minutes is handed over; one answered, or too fresh, is not.
insert into private.autoheal_log (provider, version, stage, at) values
    ('petra', '7.0', 'requested', now() - interval '30 minutes'),
    ('petra', '7.1', 'requested', now() - interval '5 minutes'),
    ('petra', '7.2', 'requested', now() - interval '30 minutes'),
    ('petra', '7.2', 'no_samples', now() - interval '25 minutes');
select private.autoheal_unanswered();
select pg_temp.expect_ah(exists (select 1 from private.autoheal_log where provider = 'petra' and version = '7.0' and stage = 'waiting'),
    'an unanswered request is handed over');
select pg_temp.expect_ah(not exists (select 1 from private.autoheal_log where provider = 'petra' and version = '7.1' and stage = 'waiting'),
    'a fresh request is left to the function');
select pg_temp.expect_ah(not exists (select 1 from private.autoheal_log where provider = 'petra' and version = '7.2' and stage = 'waiting'
                                     and detail like '%no answer%'), 'an answered request is not taken for unanswered');
