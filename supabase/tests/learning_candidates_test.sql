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
       '[{"c":"TextView","t":"aaaaa, aaaaaa م ششش"},{"c":"TextView","t":"5 برجوان"}]'::jsonb
from generate_series(1, 3) n;
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000001', false);
select pg_temp.expect_lc((public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') @> '[{"word":"برجوان","category":"time"}]', 'a real new word beside masks is still offered, with its kind');
with words as (select lower(c ->> 'word') w from jsonb_array_elements(public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') c)
select pg_temp.expect_lc(not exists (select 1 from words where w in ('aaaaa', 'aaaaa,', 'aaaaaa', 'aaaaaa,', 'ششش', 'م')), 'no redaction mask, punctuated mask, repeated-letter mask or single character is offered');

-- 0087 (owner, 2026-11-14): the field's list was five junk words — masks with a digit («aaaaaaaaaaaaaaa0», «aaaa####»), a
-- map button's element name from a screen that was no offer — and not one real word. Verbatim samples now carry
-- addresses: an address part is never a word to learn, and a sample that is no missed offer teaches nothing.
reset role;
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
select ('f1ee0000-0000-0000-0000-00000000001' || n)::uuid, 'jeeny', '2.0.4', r.reason, lpad(to_hex(n * 16 + r.k), 16, 'e'), r.nodes
from generate_series(1, 3) n, (values
    (1, 'miss_no_accept', '[{"c":"TextView","b":[0,300,1080,360],"t":"شارع ابن عوف"},{"c":"TextView","b":[0,500,1080,560],"t":"Bin Owf"},{"c":"View","k":true,"b":[0,2136,1080,2280]},{"c":"TextView","b":[401,2167,680,2249],"t":"انطلق بنا"},{"c":"Button","k":true,"e":true,"t":"aaaa####"},{"c":"Button","k":true,"e":true,"t":"home_btn_map_recenter"},{"c":"TextView","b":[0,2300,1080,2380],"t":"aaaaaaaaaaaaaaa0"}]'::jsonb),
    (2, 'miss_no_minutes', '[{"c":"TextView","t":"شارع 15"},{"c":"TextView","t":"Exit 15"},{"c":"TextView","t":"12 منتات"}]'::jsonb),
    (3, 'offer_disappeared', '[{"c":"Button","k":true,"e":true,"t":"انطلقوا"}]'::jsonb)
) r(k, reason, nodes);
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000001', false);
create temp table lc87 as select c ->> 'word' w, c ->> 'category' k from jsonb_array_elements(public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') c;
select pg_temp.expect_lc(exists (select 1 from lc87 where w = 'انطلق بنا' and k = 'accept'), 'Jeeny''s label in the accept area is an accept word');
select pg_temp.expect_lc(exists (select 1 from lc87 where w = 'منتات' and k = 'time'), 'the unit after a minutes number is a time word');
select pg_temp.expect_lc(not exists (select 1 from lc87 where w in ('شارع ابن عوف', 'Bin Owf', 'شارع', 'Exit', 'aaaa####', 'home_btn_map_recenter',
    'aaaaaaaaaaaaaaa0', 'انطلقوا')), 'no address, mask with digits, element name or word off a missed offer is a candidate');
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000012', false);
select pg_temp.expect_lc(public.ingest_screen_sample(jsonb_build_object('provider', 'jeeny', 'app_version', '2.0.5', 'reason', 'miss_no_accept',
    'signature', '00000000000087aa', 'nodes', jsonb_build_array(jsonb_build_object('c', 'TextView', 't', 'شارع الأمير محمد بن عبدالعزيز، حي العليا، الرياض 12611')))) ->> 'stored' = 'true',
    'a verbatim address line is stored');
do $$ begin
    perform public.ingest_screen_sample(jsonb_build_object('provider', 'jeeny', 'app_version', '2.0.5', 'reason', 'no_directions',
        'signature', '00000000000087bb', 'nodes', jsonb_build_array(jsonb_build_object('c', 'TextView', 't', repeat('a', 41)))));
    raise exception 'EXPECTATION FAILED: a trip screen with a long verbatim text was stored';
exception when invalid_parameter_value then null;
end $$;

-- 0088: a destination line at the bottom of the screen is no accept label; a month is no minutes unit.
reset role;
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
select ('f1ee0000-0000-0000-0000-00000000001' || n)::uuid, 'jeeny', '2.0.4', r.reason, lpad(to_hex(n * 16 + r.k), 16, 'f'), r.nodes
from generate_series(1, 3) n, (values
    (1, 'miss_no_accept', '[{"c":"View","k":true,"b":[0,0,1080,2400]},{"c":"TextView","b":[0,2015,936,2088],"t":"الزهراء"},{"c":"View","k":true,"b":[60,2136,1020,2280]},{"c":"TextView","b":[401,2167,680,2249],"t":"هيا بنا"}]'::jsonb),
    (2, 'miss_no_minutes', '[{"c":"TextView","t":"09 Nov"},{"c":"TextView","t":"14 نوفمبر"}]'::jsonb)
) r(k, reason, nodes);
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000001', false);
create temp table lc88 as select c ->> 'word' w, c ->> 'category' k from jsonb_array_elements(public.admin_learning_report(now() - interval '1 hour') -> 'candidate_words') c;
select pg_temp.expect_lc(exists (select 1 from lc88 where w = 'هيا بنا' and k = 'accept'), 'the label inside the accept control is an accept word');
select pg_temp.expect_lc(not exists (select 1 from lc88 where w in ('الزهراء', 'Nov', 'نوفمبر')), 'a destination at the bottom or a month is no candidate');

-- 0089: a bound that is no integer is refused at the door, and one already stored never stops the learning.
select set_config('request.jwt.claim.sub', 'f1ee0000-0000-0000-0000-000000000013', false);
do $$ begin
    perform public.ingest_screen_sample(jsonb_build_object('provider', 'jeeny', 'app_version', '2.0.5', 'reason', 'miss_no_accept',
        'signature', '00000000000089aa', 'nodes', jsonb_build_array(jsonb_build_object('c', 'TextView', 'b', jsonb_build_array(0, 1.5, 1e12, 10), 't', 'x'))));
    raise exception 'EXPECTATION FAILED: a sample with bounds that are no integers was stored';
exception when invalid_parameter_value then null;
end $$;
reset role;
insert into public.screen_samples (ingested_by, provider, app_version, reason, signature, nodes)
values ('f1ee0000-0000-0000-0000-000000000011', 'jeeny', '2.0.4', 'miss_no_accept', '00000000000089bb',
        '[{"c":"View","k":true,"b":[0,1e12,1.5,10]},{"c":"TextView","b":[0,99999999999,1080,2400],"t":"هيا"}]'::jsonb);
select pg_temp.expect_lc((select count(*) >= 0 from private.learning_candidates(now() - interval '1 hour')), 'a stored bad bound does not stop the learning');
select pg_temp.expect_lc((private.learn_from_fleet() ? 'proposed'), 'the hourly learning runs over a stored bad bound');
