-- 0136: audit report 13 (the Edge functions and the server behind them).
\set ON_ERROR_STOP on
reset role;

-- EF-05: a weak new password with a reset code says nothing about the number and counts as a try.
do $$
declare d jsonb; n bigint;
begin
    select count(*) into n from private.phone_access_attempts where phone = '+966500013601';
    d := public.phone_access_decide('0500013601', null, null, '1', '000000', 'login', 'ef05-sender');
    if d ->> 'decision' <> 'weak_password' then raise exception 'EXPECTATION FAILED: an unregistered number with a weak reset: %', d; end if;
    if (select count(*) from private.phone_access_attempts where phone = '+966500013601') <> n + 1 then
        raise exception 'EXPECTATION FAILED: the weak try was not counted';
    end if;
    delete from private.phone_access_attempts where phone = '+966500013601';
end $$;

-- EF-09: a selector's id or class that is not a string is refused here as the phones refuse it.
do $$
declare base text := '{"id":"p1","app":"jeeny","when":[{"starts":"قبول العرض"}],"accept":{"find":[%s]}}';
begin
    if cardinality(private.profile_errors(format(base, '{"id":2131230912}')::jsonb)) = 0 then raise exception 'EXPECTATION FAILED: a numeric id passed'; end if;
    if cardinality(private.profile_errors(format(base, '{"cls":123}')::jsonb)) = 0 then raise exception 'EXPECTATION FAILED: a numeric class passed'; end if;
    if cardinality(private.profile_errors(format(base, '{"id":"btn_accept"}')::jsonb)) <> 0 then raise exception 'EXPECTATION FAILED: a string id refused'; end if;
end $$;

-- EF-17: Persian digits make the same number.
do $$ begin
    if private.phone_e164('۰۵۰۰۰۱۳۶۰۲') is distinct from '+966500013602' then raise exception 'EXPECTATION FAILED: Persian digits'; end if;
    if private.phone_e164('٠٥٠٠٠١٣٦٠٢') is distinct from '+966500013602' then raise exception 'EXPECTATION FAILED: Arabic-Indic digits'; end if;
end $$;

-- EF-20: an administrator's note never takes the self-repair's prefix; the server's own write does.
do $$ begin
    perform set_config('request.jwt.claim.sub', '13600000-0000-0000-0000-000000000001', true);
    begin
        insert into public.engine_policies (body, note, status) values ('{"schema":1}'::jsonb, 'autoheal:jeeny:24.1.0', 'draft');
        raise exception 'EXPECTATION FAILED: a signed-in note took the autoheal prefix';
    exception when sqlstate '22023' then
        if sqlerrm <> 'reserved_note' then raise; end if;
    end;
    perform set_config('request.jwt.claim.sub', '', true);
end $$;

-- EF-22: a row an hour old that reached no phone is closed with its attempts.
do $$
declare v_id bigint;
begin
    insert into public.push_queue (driver_id, reason, created_at, attempts) values (null, 'ef_stale', now() - interval '2 hours', 7) returning id into v_id;
    perform private.push_retry();
    if (select result from public.push_queue where id = v_id) is distinct from 'expired after 7 attempts' then
        raise exception 'EXPECTATION FAILED: the stale row was not closed: %', (select result from public.push_queue where id = v_id);
    end if;
    delete from public.push_queue where id = v_id;
end $$;

-- EF-23: one leading zero is no international prefix; a sign-in without a password says nothing about the number.
do $$ begin
    if private.phone_e164('09665' || '00013603') is distinct from '+966500013603' then raise exception 'EXPECTATION FAILED: a stored single 0 form keeps its meaning'; end if;
    if private.phone_e164('009665' || '00013603') is distinct from '+966500013603' then raise exception 'EXPECTATION FAILED: 00 prefix'; end if;
    if public.phone_access_decide('0500013603', null, null, null, null, 'login', 'ef23') ->> 'decision' <> 'wrong_password' then
        raise exception 'EXPECTATION FAILED: no password';
    end if;
    delete from private.phone_access_attempts where phone = '+966500013603';
end $$;

-- §8.2: each claim pushes the next attempt further (1, 2, 4… minutes) and a row is not claimed before it.
do $$
declare v_id bigint; v_next timestamptz;
begin
    insert into public.push_queue (driver_id, reason, created_at, attempts) values (null, 'ef_fresh', now() - interval '1 minute', 2) returning id into v_id;
    perform 1 from public.push_claim(200) c where c.id = v_id;
    select next_attempt_at into v_next from public.push_queue where id = v_id;
    if v_next < now() + interval '3 minutes' or v_next > now() + interval '5 minutes' then raise exception 'EXPECTATION FAILED: backoff after 2 attempts: %', v_next; end if;
    update public.push_queue set claimed_at = now() - interval '3 minutes' where id = v_id;
    if exists (select 1 from public.push_claim(200) c where c.id = v_id) then raise exception 'EXPECTATION FAILED: claimed before its next attempt'; end if;
    delete from public.push_queue where id = v_id;
end $$;

-- §8.3: sign-ups from one sender are bounded by the setting.
do $$
declare i int; d jsonb;
begin
    insert into public.app_config (key, value) values ('phone_access_sender_registers', '2')
        on conflict (key) do update set value = excluded.value;
    for i in 1..2 loop
        insert into private.phone_access_attempts (sender, phone, outcome)
        values (left(encode(sha256(convert_to('device:none|' || coalesce((select salt from private.login_report_salt), ''), 'UTF8')), 'hex'), 32), '+96650001360' || i, 'register');
    end loop;
    d := public.phone_access_decide('0500013609', null, null, 'secret12', null, 'register', '');
    if d ->> 'decision' <> 'limited' then raise exception 'EXPECTATION FAILED: a third sign-up in the hour: %', d; end if;
    delete from public.app_config where key = 'phone_access_sender_registers';
    delete from private.phone_access_attempts where phone like '+96650001360%';
end $$;

-- §8.4: after a rotation the new secret passes, the previous one passes for its 10 minutes only.
do $$
declare v_old text; v_new text;
begin
    select secret into v_old from private.push_secret where id = 1;
    update private.push_secret set previous_secret = secret, previous_until = now() + interval '10 minutes',
        secret = replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', '') where id = 1;
    select secret into v_new from private.push_secret where id = 1;
    if not public.push_send_authorized(v_new) or not public.push_send_authorized(v_old) then raise exception 'EXPECTATION FAILED: rotation window'; end if;
    update private.push_secret set previous_until = now() - interval '1 second' where id = 1;
    if public.push_send_authorized(v_old) then raise exception 'EXPECTATION FAILED: the previous secret after its window'; end if;
end $$;
