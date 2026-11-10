-- «New words on unread screens» offers only words the engine does not know (0037).
-- Runs after fleet_learning_test.sql and reuses its admin and its three active drivers.
\set ON_ERROR_STOP on

create or replace function pg_temp.expect_lc(p_ok boolean, p_what text) returns void language plpgsql as $$
begin
    if not coalesce(p_ok, false) then raise exception 'EXPECTATION FAILED: %', p_what; end if;
end;
$$;

reset role;
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
select ('f1ee0000-0000-0000-0000-00000000001' || n)::uuid, 'jeeny', '2.0.4', 'miss_no_accept', lpad(to_hex(n * 16 + 9), 16, 'c'),
       '[{"c":"Button","k":true,"e":true,"t":"قبول"},{"c":"Button","k":true,"e":true,"t":"Reject"},{"c":"TextView","t":"صافي دقائق يبعُد العرض"},{"c":"Button","k":true,"e":true,"t":"انطلقنا"}]'::jsonb
from generate_series(1, 3) n;
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000001', false);
select pg_temp.expect_lc((public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') @> '[{"word":"انطلقنا"}]', 'a truly new word is still offered');
select pg_temp.expect_lc(not exists (
    select 1 from jsonb_array_elements(public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') c
    where lower(c ->> 'word') = any (private.reserved_words())), 'no built-in engine word is offered as new');
select pg_temp.expect_lc(not ((public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') @> '[{"word":"Reject"}]'), 'the reject button is never offered');

-- 0042: redaction masks must never be offered. The sampler masks an address to a run of one letter;
-- punctuation stuck to it («aaaaa,»), a single character, or a different mask letter must all be dropped.
reset role;
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
select ('f1ee0000-0000-0000-0000-00000000001' || n)::uuid, 'jeeny', '2.0.4', 'miss_no_minutes', lpad(to_hex(n * 16 + 13), 16, 'd'),
       '[{"c":"TextView","t":"aaaaa, aaaaaa م ششش"},{"c":"TextView","t":"برجوان"}]'::jsonb
from generate_series(1, 3) n;
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000001', false);
select pg_temp.expect_lc((public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') @> '[{"word":"برجوان"}]', 'a real new word beside masks is still offered');
with words as (select lower(c ->> 'word') w from jsonb_array_elements(public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') c)
select pg_temp.expect_lc(not exists (select 1 from words where w in ('aaaaa', 'aaaaa,', 'aaaaaa', 'aaaaaa,', 'ششش', 'م')), 'no redaction mask, punctuated mask, repeated-letter mask or single character is offered');
