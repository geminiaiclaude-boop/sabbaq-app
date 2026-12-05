-- Gemini 279 #137 (audit 11 UPG-08): the wait tuning lengthens a wait by 30 ms when 10 % or more of its waits ended before
-- the field came (it only ever shortened or kept it: the cut waits are not among the arrivals it measures), and moves at
-- most 40 ms a day either way. 0131's function otherwise unchanged; the guard still adopts and watches the change 48 h.

create or replace function private.timing_autotune() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    a public.engine_policies;
    f jsonb := private.timing_in_force();
    body jsonb; changes text[] := '{}'; v_new integer; r record; cur integer; tuned integer; v_decision boolean := false; v_cut integer;
begin
    if coalesce((select value from public.app_config where key = 'timing_autotune'), 'true'::jsonb) = 'false'::jsonb then return 'off'; end if;
    perform pg_advisory_xact_lock(hashtext('engine_policies'));
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout')) then return 'candidate_out'; end if;
    if exists (select 1 from public.engine_policies where note like 'autotune:%' and rollout_at > now() - interval '24 hours') then return 'recent'; end if;
    select * into a from public.engine_policies where status = 'active';
    if a.version is null then return 'no_active'; end if;
    body := a.body;
    for r in
        select k.key, k.provider, k.path, k.max, k.field,
               array_agg(case when k.field = 'pa' then s.pa else s.da end) filter (where (case when k.field = 'pa' then s.pa else s.da end) is not null) arr,
               count(distinct s.driver) filter (where (case when k.field = 'pa' then s.pa else s.da end) is not null) drivers
        from (values ('price_hold_ms', 'jeeny', array['timing', 'price_hold_ms'], 400, 'pa'),
                     ('bolt_price_hold_ms', 'bolt', array['timing', 'bolt_price_hold_ms'], 400, 'pa'),
                     ('destination_hold_ms', 'jeeny', array['decision', 'destination_hold_ms'], 600, 'da')) k(key, provider, path, max, field)
        join private.timing_samples(7) s on s.provider = k.provider
        group by k.key, k.provider, k.path, k.max, k.field
    loop
        if cardinality(r.arr) < 50 or r.drivers < 3 then continue; end if;
        cur := (f ->> r.key)::int;
        tuned := private.timing_tuned(r.arr, r.max);
        select case when r.field = 'pa' then c.price_cut else c.destination_cut end into v_cut
        from private.timing_censored(7) c where c.provider = r.provider;
        -- Waits cut before their field came, 10 % or more of them (Gemini 279 #137): the wait is too short, and the
        -- arrivals it measured cannot say so (the cut ones never arrived), so it is lengthened by a step.
        if coalesce(v_cut, 0) * 100 >= 10 * (cardinality(r.arr) + coalesce(v_cut, 0)) and cur < r.max then
            tuned := least(cur + 30, r.max);
        end if;
        -- One step of 40 ms at most a day: a measure that moved a lot is followed, not jumped to.
        if tuned is not null then tuned := greatest(cur - 40, least(cur + 40, tuned)); end if;
        if tuned is null or abs(tuned - cur) < 20 or (tuned < cur and abs(tuned - cur) < cur * 0.15) then continue; end if;
        if tuned < cur and coalesce(v_cut, 0) * 100 >= 5 * (cardinality(r.arr) + coalesce(v_cut, 0)) then continue; end if;
        if exists (select 1 from public.engine_policies p
                   where p.status = 'rolled_back' and p.note like 'autotune:%'
                     and p.ended_at > coalesce(a.promoted_at, a.rollout_at, '-infinity'::timestamptz)
                     and (p.body #>> r.path) = tuned::text) then continue; end if;
        if body -> r.path[1] is null then body := jsonb_set(body, array[r.path[1]], '{}'::jsonb); end if;
        body := jsonb_set(body, r.path, to_jsonb(tuned));
        if r.path[1] = 'decision' then v_decision := true; end if;
        changes := changes || format('%s %s→%s ms', r.key, cur, tuned);
    end loop;
    if cardinality(changes) = 0 then return 'unchanged'; end if;
    body := jsonb_set(body, '{schema}', to_jsonb(greatest(coalesce((body ->> 'schema')::int, 1), case when v_decision then 6 else 4 end)));
    if cardinality(private.engine_policy_errors(body)) > 0 then return 'invalid:' || array_to_string(private.engine_policy_errors(body), ','); end if;
    insert into public.engine_policies (body, note, status, rollout_pct, rollout_at, min_app_code)
    values (body, left('autotune: ' || array_to_string(changes, ', '), 300), 'rollout', 100, now(), a.min_app_code)
    returning version into v_new;
    insert into public.audit_log (actor, action, target, detail)
    values (null, 'engine_policy_rollout', v_new::text, jsonb_build_object('auto', true, 'autotune', to_jsonb(changes)));
    perform private.engine_policy_announce();
    perform private.engine_policy_tell('ضبط تلقائي لمدد الانتظار',
        format('طُرحت السياسة %s بمدد انتظار من قياس الميدان (%s). يعتمدها الحارس ويراقبها 48 ساعة ويعيد السابقة وحده إن ساء القبول أو القراءة.',
               v_new, array_to_string(changes, '، ')), 'info');
    return 'rolled_out:' || v_new;
end $$;
