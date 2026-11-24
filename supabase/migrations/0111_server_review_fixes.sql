-- 0111: the server review of 2026-11-19 (owner: «استبدال اي حلول سطحية … بهندسة إنتاجية»), the findings that are closed here.
--
-- 1. Telemetry rows are bounded where they enter, for every statistic at once (findings 8 and 9). A phone's clock may be
--    years off: occurred_at is kept within [received_at - 7 days, received_at + 5 minutes] (the raw skew is lost, the
--    order within a device is kept). One row may claim up to 1 000 000 events: a tap or its outcome is one event per
--    offer and a phone flushes every few minutes, so CLICK_RESULT, DECISION_ACCEPTED and the confirmation stages are
--    kept at 100 per row and offers/turn-downs at 1000; the frame-level stages keep their counts.
-- 2. 0104's reclassification looked back on the phone's clock (occurred_at); it now uses the server's (received_at), so a
--    phone a day behind or ahead is judged like the others (finding 6).
-- 3. One index for the per-driver, per-stage lookups (driver page, stuck drivers, journey, 0104's trigger) (finding 18).
-- 4. Scheduled jobs: their run log is purged after 14 days, and once a day the administrators are told of a job whose
--    last run failed or that has not run for twice its interval (finding 19).
-- 5. Screen samples marked «learned» were kept forever and verbatim since 0087: kept 180 days now (finding 12).
-- 7. Learning never proposes a word the engine policy in force already ships in a list (finding 13).
-- 6. admin_publish_app_update checks the name's stamp against the code and refuses a code below the published one (finding 15).

-- 1.
create or replace function private.telemetry_bounds() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_at timestamptz := coalesce(new.received_at, now());
begin
    if new.occurred_at is null or new.occurred_at < v_at - interval '7 days' or new.occurred_at > v_at + interval '5 minutes' then
        new.occurred_at := least(greatest(coalesce(new.occurred_at, v_at), v_at - interval '7 days'), v_at + interval '5 minutes');
    end if;
    if new.stage in ('CLICK_RESULT', 'DECISION_ACCEPTED', 'CONFIRMATION_CONFIRMED', 'CONFIRMATION_TIMEOUT', 'ACCEPT_DISPATCHED') then
        new.event_count := least(new.event_count, 100);
    elsif new.stage = 'REJECTED' or (new.stage = 'OFFER_DETECTED' and new.reason_code = 'new_offer') then
        new.event_count := least(new.event_count, 1000);
    end if;
    return new;
end $$;
revoke all on function private.telemetry_bounds() from public, anon, authenticated;

drop trigger if exists offer_telemetry_bounds on public.offer_telemetry_events;
-- Named to run before 0104's and 0106's triggers (alphabetical order among BEFORE INSERT triggers).
create trigger offer_telemetry_bounds before insert on public.offer_telemetry_events
    for each row execute function private.telemetry_bounds();

-- 2.
create or replace function private.telemetry_profile_read_miss() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.ingested_by is not null and new.config_version like 'ep%'
       and private.profile_read_miss(new.stage, new.reason_code, new.provider, new.detail, new.app_version)
       and exists (select 1 from public.offer_telemetry_events e
                   where e.stage = 'ACCEPT_LEARNED' and e.received_at > now() - interval '2 days'
                     and e.ingested_by = new.ingested_by and e.config_version = new.config_version
                     and e.reason_code like 'pf:live:%') then
        new.stage := 'FRAME_INCOMPLETE';
        new.reason_code := 'no_minutes.profile_read';
    end if;
    return new;
end $$;

create or replace function private.telemetry_profile_read_backfill() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    update public.offer_telemetry_events e
    set stage = 'FRAME_INCOMPLETE', reason_code = 'no_minutes.profile_read'
    where e.stage = 'OFFER_NOT_PARSED' and e.reason_code = 'no_minutes'
      and e.received_at > now() - interval '2 days'
      and e.ingested_by = new.ingested_by and e.config_version = new.config_version
      and private.profile_read_miss(e.stage, e.reason_code, e.provider, e.detail, e.app_version);
    return null;
end $$;

-- 3.
create index if not exists offer_telemetry_driver_stage_recv on public.offer_telemetry_events (ingested_by, stage, received_at desc);

-- 4.
create or replace function private.cron_watch() returns text
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_told integer := 0;
begin
    if not exists (select 1 from pg_extension where extname = 'pg_cron') then return 'no_cron'; end if;
    delete from cron.job_run_details where end_time < now() - interval '14 days';
    for r in
        select j.jobname, j.schedule, l.status, l.end_time, left(coalesce(l.return_message, ''), 160) msg
        from cron.job j
        left join lateral (select d.status, d.end_time, d.return_message from cron.job_run_details d
                           where d.jobid = j.jobid order by d.start_time desc limit 1) l on true
        where j.active
          and (l.status = 'failed'
               or l.end_time is null
               or l.end_time < now() - case when j.schedule like '*/%' or j.schedule like '* %' then interval '1 hour'
                                            when j.schedule ~ '^[0-9,]+ \* ' then interval '3 hours' else interval '2 days' end)
          and not exists (select 1 from public.driver_notifications n
                          where n.title = 'مهمة مجدولة متوقفة: ' || j.jobname and n.created_at > now() - interval '1 day')
    loop
        perform private.engine_policy_tell('مهمة مجدولة متوقفة: ' || r.jobname,
            format('آخر تشغيل: %s · %s. %s', coalesce(r.end_time::timestamp(0)::text, 'لم تعمل'), coalesce(r.status, '—'), r.msg), 'warning');
        v_told := v_told + 1;
    end loop;
    return 'told:' || v_told;
end $$;
revoke all on function private.cron_watch() from public, anon, authenticated;

do $$ begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'cron_watch';
        perform cron.schedule('cron_watch', '40 */6 * * *', 'select private.cron_watch()');
    end if;
end $$;

-- 5.
create or replace function public.purge_screen_samples(p_keep interval default interval '30 days') returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_deleted integer;
begin
    delete from public.screen_samples
    where (status <> 'learned' and received_at < now() - p_keep) or (status = 'learned' and received_at < now() - interval '180 days');
    get diagnostics v_deleted = row_count;
    return v_deleted;
end $$;
revoke all on function public.purge_screen_samples(interval) from public, anon, authenticated;

-- 6. A release is published only with a name whose stamp is its code, never below the one out (finding 15).
create or replace function public.admin_publish_app_update(
    p_latest_code bigint, p_latest_name text, p_apk_url text, p_apk_sha256 text, p_apk_size bigint,
    p_notes_ar text default '', p_notes_en text default '', p_min_code bigint default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_name text := btrim(coalesce(p_latest_name, ''));
    v_url text := btrim(coalesce(p_apk_url, ''));
    v_sha text := lower(btrim(coalesce(p_apk_sha256, '')));
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_latest_code is null or p_latest_code not between 1 and 2100000000
        or v_name !~ '^[A-Za-z0-9._-]{1,32}$'
        or length(v_url) > 300 or v_url !~ '^https://[A-Za-z0-9.-]+(:[0-9]+)?/[A-Za-z0-9._~%/-]+\.apk$'
        or v_sha !~ '^[0-9a-f]{64}$'
        or p_apk_size is null or p_apk_size not between 1 and 200000000
        or length(coalesce(p_notes_ar, '')) > 1000 or length(coalesce(p_notes_en, '')) > 1000
        or (p_min_code is not null and p_min_code not between 1 and p_latest_code) then
        raise exception 'invalid_release' using errcode = '22023';
    end if;
    -- Every build statistic tells builds apart by the stamp in their name (app_code_of, 0076): a name whose stamp is
    -- not the code (a minute apart at most: both come from the build clock), or none, would count as another build or
    -- as running forever. A code below the published one would offer the phones a downgrade they refuse.
    if private.app_code_of(v_name) is null or abs(private.app_code_of(v_name) - p_latest_code) > 1
       or p_latest_code < coalesce((select (value ->> 'latest_code')::bigint from public.app_config where key = 'app_update'), 0) then
        raise exception 'invalid_release' using errcode = '22023',
            hint = 'name stamp must match the code, and the code must not go below the published one';
    end if;
    insert into public.app_config (key, value, updated_at)
    values ('app_update', jsonb_build_object(
        'latest_code', p_latest_code, 'latest_name', v_name, 'apk_url', v_url, 'apk_sha256', v_sha,
        'apk_size', p_apk_size, 'notes_ar', coalesce(p_notes_ar, ''), 'notes_en', coalesce(p_notes_en, ''),
        'published_at', now()), now())
    on conflict (key) do update set value = excluded.value, updated_at = now();
    if p_min_code is not null then
        insert into public.app_config (key, value, updated_at) values ('min_version_code', to_jsonb(p_min_code), now())
        on conflict (key) do update set value = excluded.value, updated_at = now();
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'publish_app_update', v_name, jsonb_build_object('code', p_latest_code, 'min_code', p_min_code, 'sha256', v_sha));
    return private.app_update_row();
end $$;
revoke all on function public.admin_publish_app_update(bigint, text, text, text, bigint, text, text, bigint) from public, anon;
grant execute on function public.admin_publish_app_update(bigint, text, text, text, bigint, text, text, bigint) to authenticated;

-- 7. 0100's learning_candidates otherwise, word for word.
create or replace function private.learning_candidates(p_since timestamptz)
returns table (category text, word text, samples int, drivers int, manual boolean)
language sql stable security definer set search_path = pg_catalog, public as $$
    with s as (
        select s.id, s.ingested_by, r.reason, s.reason like 'manual\_%' manual, s.nodes,
               -- The screen's height, from the largest bottom edge; null when the sample carries no bounds.
               (select max(private.bound_int(n, 3)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') h,
               (select max(private.bound_int(n, 2)) from jsonb_array_elements(s.nodes) n where jsonb_typeof(n -> 'b') = 'array') w
        from public.screen_samples s join public.drivers dr on dr.id = s.ingested_by
        -- An offer notification's lines (notif_*) teach the time and fare words as a missed screen's do; one whose fare
        -- and time were both unread (notif_no_data) is read for both.
        cross join lateral unnest(case when s.reason = 'notif_no_data' then array['miss_no_minutes', 'miss_no_price']
                                       else array[regexp_replace(s.reason, '^(manual|notif)_', 'miss_')] end) r(reason)
        where s.received_at > p_since and s.provider = 'jeeny'
          and (s.reason like 'miss\_%' or s.reason like 'manual\_%' or s.reason like 'notif\_%')
          and dr.status = 'active' and private.plan_state(dr.trial_until, dr.pro_until) in ('subscribed', 'trial')),
    toks as (
        select s.ingested_by, s.reason, s.manual, btrim(n ->> 't') t, coalesce(n ->> 'c', '') c,
               coalesce(n -> 'k' = 'true'::jsonb, false) k, coalesce(n -> 'e' = 'true'::jsonb, true) e,
               -- Inside a wide clickable control in the lower part of the screen (Jeeny's accept control around its
               -- label); a destination line at the bottom is no control's label. Null when the sample has no bounds.
               case when jsonb_typeof(n -> 'b') = 'array' and s.h > 0 then exists (
                   select 1 from jsonb_array_elements(s.nodes) p
                   where p -> 'k' = 'true'::jsonb and jsonb_typeof(p -> 'b') = 'array'
                     and private.bound_int(p, 1) >= s.h * 0.6 and private.bound_int(p, 2) - private.bound_int(p, 0) >= s.w * 0.5
                     and private.bound_int(p, 0) <= private.bound_int(n, 0) and private.bound_int(p, 1) <= private.bound_int(n, 1)
                     and private.bound_int(p, 2) >= private.bound_int(n, 2) and private.bound_int(p, 3) >= private.bound_int(n, 3)) end low
        from s, jsonb_array_elements(s.nodes) n
        where n ? 't'),
    cand as (
        -- A unit follows its number: «5 دقايق», «12mnt».
        select 'time' category, substring(t from '(?:^|\s)[0-9]{1,3}\s*([^\s0-9]{2,24})$') word, ingested_by, manual
        from toks where reason = 'miss_no_minutes'
        union all
        select 'currency',
               coalesce(substring(t from '^[0-9]+[.,][0-9]{1,2}\s*([^\s0-9.,]{1,12})$'), substring(t from '^([^\s0-9.,]{1,12})\s*[0-9]+[.,][0-9]{1,2}$')),
               ingested_by, manual
        from toks where reason = 'miss_no_price'
        union all
        -- The accept control's label: a button, or a text in the lower part where the control is (Jeeny's Compose label).
        select 'accept', t, ingested_by, manual
        from toks where reason = 'miss_no_accept' and e and (c ~ '(Button|Chip)$' or (c ~ 'TextView$' and coalesce(low, true)))
          and t !~ '[0-9٠-٩،,]' and length(t) <= 24 and array_length(regexp_split_to_array(t, '\s+'), 1) <= 3)
    select category, word, count(*)::int, count(distinct ingested_by)::int, bool_or(manual)
    from cand
    where word is not null and word ~ '[A-Za-zء-ي]' and word !~ '[0-9٠-٩,@]'
      and not private.learning_noise(word)
      and not exists (select 1 from unnest(regexp_split_to_array(lower(word), '\s+')) p where p = any (private.reserved_words()))
      and not (lower(word) = any (select lower(jsonb_array_elements_text(l -> k))
                                  from (select private.shared_lexicon_row() l) x, unnest(array['accept', 'time', 'currency', 'noise']) k))
      -- Nor a word the engine policy in force already adds or removes in any list (0111): a remote fix is no new word.
      and not (lower(word) = any (select lower(w)
                                  from public.engine_policies a, jsonb_each(coalesce(a.body -> 'lists', '{}'::jsonb)) l(k, v),
                                       jsonb_array_elements_text(coalesce(v -> 'add', '[]'::jsonb) || coalesce(v -> 'remove', '[]'::jsonb)) w
                                  where a.status in ('active', 'pilot', 'rollout')))
    group by 1, 2
$$;
revoke all on function private.learning_candidates(timestamptz) from public, anon, authenticated;
