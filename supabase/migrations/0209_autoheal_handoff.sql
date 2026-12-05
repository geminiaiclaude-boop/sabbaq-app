-- The self-repair with no model key (owner 2026-12-03): with the writer set to «edge», engine-autoheal first writes the
-- profile by the engine's own rules (ProfileDraft, no model) and submits it when the publishing gate passes it; a model is
-- asked only when it does not, and without ANTHROPIC_API_KEY it notes «no_key» and stops. Then the version waited with no
-- request in the administration's hands: nothing told them. Now every way the function ends without a profile (no key,
-- the model failing, a draft refused, no samples, the database not answering, a submit refused) and a request the
-- function never answered (not deployed, timed out: 20 minutes with no word) become the same request the «claude_code»
-- writer makes: «waiting», shown on the self-repair card with its text to copy, and a notice that opens that card (0208).
-- One request a version a day; nothing changes for the «claude_code» writer.

create or replace function private.autoheal_hand_over(p_provider text, p_version text, p_why text) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if p_provider is null or p_provider <> all (private.ride_apps()) or coalesce(p_version, '') = '' then return false; end if;
    if exists (select 1 from private.autoheal_log l where l.provider = p_provider and l.version = p_version
               and l.stage = 'waiting' and l.at > now() - interval '24 hours') then return false; end if;
    -- A profile already out for it (shadow, live, approved) is the repair: nothing to hand over.
    if exists (select 1 from private.autoheal_log l where l.provider = p_provider and l.version = p_version
               and l.stage in ('shadow', 'live', 'approved') and l.at > now() - interval '24 hours') then return false; end if;
    insert into private.autoheal_log (provider, version, stage, detail)
    values (p_provider, left(p_version, 30), 'waiting', left('handed over: ' || coalesce(p_why, ''), 500));
    perform private.autoheal_notify_at('نسخة تطبيق رحلات تحتاج إصلاحًا',
        format('%s %s: لم يكتب الإصلاح الآلي ملف شاشة (%s). افتح «الإحصائيات» ← «إصلاح المحرك الذاتي» وانسخ الطلب إلى Claude Code.',
               p_provider, p_version, coalesce(p_why, '')),
        'warning', 'autoheal:' || p_provider || ':' || left(p_version, 30));
    return true;
end $$;
revoke all on function private.autoheal_hand_over(text, text, text) from public, anon, authenticated;

-- 0180's note, and the hand-over when the stage is an end without a profile.
create or replace function public.autoheal_note(p_secret text, p_provider text, p_version text, p_stage text, p_detail text default null)
returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    if p_stage not in ('no_key', 'no_samples', 'model_failed', 'invalid', 'samples_failed', 'replay_failed', 'submit_failed') then return; end if;
    if p_provider is null or p_provider <> all (private.ride_apps()) then return; end if;
    insert into private.autoheal_log (provider, version, stage, detail) values (left(p_provider, 20), left(p_version, 30), p_stage, left(p_detail, 500));
    -- «submit_failed» is followed by the model's try in the same run: the run's last word decides (no_key, model_failed …).
    if p_stage <> 'submit_failed' then
        perform private.autoheal_hand_over(p_provider, p_version, p_stage || coalesce(': ' || p_detail, ''));
    end if;
end $$;
revoke all on function public.autoheal_note(text, text, text, text, text) from public, anon, authenticated;

-- A request the function never answered: 20 minutes after «requested» with no word of it since.
create or replace function private.autoheal_unanswered() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_count int := 0;
begin
    for r in
        select distinct on (l.provider, l.version) l.provider, l.version, l.at
        from private.autoheal_log l
        where l.stage = 'requested' and l.at between now() - interval '6 hours' and now() - interval '20 minutes'
        order by l.provider, l.version, l.at desc
    loop
        continue when exists (select 1 from private.autoheal_log x where x.provider = r.provider and x.version = r.version
                              and x.at > r.at and x.stage <> 'requested');
        if private.autoheal_hand_over(r.provider, r.version, 'no answer from engine-autoheal') then v_count := v_count + 1; end if;
    end loop;
    return v_count;
end $$;
revoke all on function private.autoheal_unanswered() from public, anon, authenticated;

do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'autoheal_unanswered';
        perform cron.schedule('autoheal_unanswered', '*/10 * * * *', 'select private.autoheal_unanswered()');
    end if;
end $$;
