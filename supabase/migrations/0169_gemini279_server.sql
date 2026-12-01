-- Gemini's unified review (279 items), 2026-12-01: the defects it found in the server, each checked on production first.

-- #3/#7: claim_referral_code locked the caller's row, then both rows in id order: two drivers claiming each other at once
-- deadlocked (40P01). The caller's attempts are serialized by an advisory lock instead; the rows are locked once, in order.
create or replace function public.claim_referral_code(p_code text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_uid uuid := auth.uid();
    v_code text := upper(btrim(coalesce(p_code, '')));
    v_me public.drivers;
    v_referrer public.drivers;
    v_referrer_id uuid;
    v_settings record;
    v_same text;
    v_hop uuid;
    v_depth int := 0;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('ok', false, 'code', 'invalid_code'); end if;
    -- The caller's own claims one at a time, without a row lock (Gemini 279 #3/#7: the caller's row locked here, then both
    -- rows in id order below, was A-then-B against B-then-A when two drivers claimed each other: a sure deadlock).
    perform pg_advisory_xact_lock(hashtext('ref_claim:' || v_uid::text));
    perform 1 from public.drivers where id = v_uid;
    if not found then raise exception 'unregistered' using errcode = '42501'; end if;
    -- Wrong codes count like wrong activation codes (redeem_failures_per_hour): guessing a code names its owner.
    if (select count(*) from private.referral_claim_failures where account_id = v_uid and at > now() - interval '1 hour') >= public.config_int('redeem_failures_per_hour') then
        return jsonb_build_object('ok', false, 'code', 'too_many_attempts');
    end if;
    if v_code !~ '^[A-Z0-9-]{4,20}$' then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    select * into v_settings from private.referral_settings();
    if not v_settings.enabled then return jsonb_build_object('ok', false, 'code', 'referrals_paused'); end if;

    select id into v_referrer_id from public.drivers where referral_code = v_code;
    if v_referrer_id is null then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    if v_referrer_id = v_uid then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
    -- Both rows, lowest id first: two drivers claiming each other at once wait for one another instead of both passing.
    perform 1 from public.drivers where id in (v_uid, v_referrer_id) order by id for update;
    select * into v_me from public.drivers where id = v_uid;
    select * into v_referrer from public.drivers where id = v_referrer_id;
    if v_me.referred_by is not null then return jsonb_build_object('ok', false, 'code', 'already_claimed'); end if;
    if v_me.has_ever_paid then return jsonb_build_object('ok', false, 'code', 'already_paid'); end if;
    if now() > v_me.created_at + make_interval(days => v_settings.claim_window_days) then
        return jsonb_build_object('ok', false, 'code', 'claim_window_expired');
    end if;
    if v_referrer.status in ('banned', 'rejected') or private.account_blocked(v_referrer.id) or v_referrer.referral_code is distinct from v_code then
        insert into private.referral_claim_failures (account_id) values (v_uid);
        return jsonb_build_object('ok', false, 'code', 'invalid_code');
    end if;
    -- The referrer's own chain upwards: reaching the caller is a loop (A → B → C → A is one reward circle).
    v_hop := v_referrer.referred_by;
    while v_hop is not null and v_depth < 1000 loop
        if v_hop = v_me.id then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
        select referred_by into v_hop from public.drivers where id = v_hop;
        v_depth := v_depth + 1;
    end loop;
    v_same := private.referral_same_person(v_me.id, v_referrer.id);
    if v_same = 'same_phone' then return jsonb_build_object('ok', false, 'code', 'self_referral'); end if;
    if v_same = 'same_device' then return jsonb_build_object('ok', false, 'code', 'same_device'); end if;

    update public.drivers set referred_by = v_referrer.id, referred_at = now() where id = v_me.id;
    insert into public.referral_claims (referred_id, referrer_id) values (v_me.id, v_referrer.id)
    on conflict (referred_id) do nothing;
    insert into public.audit_log (actor, action, target, detail)
    values (v_me.id, 'referral_claimed', v_referrer.id::text, jsonb_build_object('code', v_code));
    return jsonb_build_object('ok', true, 'status', 'awaiting_first_payment', 'referrer_name', v_referrer.full_name);
end;
$$;
revoke all on function public.claim_referral_code(text) from public, anon;
grant execute on function public.claim_referral_code(text) to authenticated;

-- #6: the self-repair's notes «samples_failed», «replay_failed» and «submit_failed» were dropped in silence: the note
-- function took four stages and the log's check did not list them.
alter table private.autoheal_log drop constraint if exists autoheal_log_stage_check;
alter table private.autoheal_log add constraint autoheal_log_stage_check check (stage in
    ('requested', 'waiting', 'no_key', 'no_samples', 'model_failed', 'invalid', 'shadow', 'live', 'approved', 'dropped', 'notif_waiting',
     'samples_failed', 'replay_failed', 'submit_failed'));
create or replace function public.autoheal_note(p_secret text, p_provider text, p_version text, p_stage text, p_detail text default null)
returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.autoheal_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    if p_stage not in ('no_key', 'no_samples', 'model_failed', 'invalid', 'samples_failed', 'replay_failed', 'submit_failed') then return; end if;
    insert into private.autoheal_log (provider, version, stage, detail) values (left(p_provider, 20), left(p_version, 30), p_stage, left(p_detail, 500));
end $$;
revoke all on function public.autoheal_note(text, text, text, text, text) from public, anon, authenticated;

-- #8: a full administrator could delete no support file (0138 took «or is_admin()» from the drivers' policy; the role
-- policy named only «support»), so the orphan sweep and account deletion left them. And support_file_in_use answered any
-- signed-in caller about any path: it now answers only for the caller's own folder, or an administrator.
-- The sweeps (the panel's and the daily server one, which runs with no caller) ask the unchecked form, never granted.
create or replace function private.support_file_used(p_name text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.support_messages m where m.image_path = p_name)
        or exists (select 1 from public.support_messages m where m.audio_path = p_name)
$$;
revoke all on function private.support_file_used(text) from public, anon, authenticated;
create or replace function public.admin_support_orphans(p_limit integer default 200) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if to_regclass('storage.objects') is null then return '[]'::jsonb; end if;
    return coalesce((select jsonb_agg(f.name) from (
        select o.name from storage.objects o
        where o.bucket_id = 'support' and o.created_at < now() - interval '1 day'
          and not private.support_file_used(o.name)
        order by o.created_at
        limit least(greatest(coalesce(p_limit, 200), 1), 500)) f), '[]'::jsonb);
end $$;
revoke all on function public.admin_support_orphans(integer) from public, anon;
grant execute on function public.admin_support_orphans(integer) to authenticated;
create or replace function public.storage_orphans(p_secret text, p_bucket text, p_limit integer default 200) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if not public.push_send_authorized(p_secret) then raise exception 'unauthorized' using errcode = '42501'; end if;
    if to_regclass('storage.objects') is null or p_bucket not in ('support', 'receipts') then return '[]'::jsonb; end if;
    return coalesce((select jsonb_agg(f.name) from (
        select o.name from storage.objects o
        where o.bucket_id = p_bucket and o.created_at < now() - interval '1 day'
          and case p_bucket when 'support' then not private.support_file_used(o.name)
                            else not exists (select 1 from public.payment_requests r where r.receipt_path = o.name) end
        order by o.created_at limit least(greatest(coalesce(p_limit, 200), 1), 500)) f), '[]'::jsonb);
end $$;
revoke all on function public.storage_orphans(text, text, integer) from public, anon, authenticated;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'service_role') then
        execute 'grant execute on function public.storage_orphans(text, text, integer) to service_role';
    end if;
end $$;
create or replace function public.support_file_in_use(p_name text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select (split_part(p_name, '/', 1) = auth.uid()::text or public.is_admin())
       and (exists (select 1 from public.support_messages m where m.image_path = p_name)
            or exists (select 1 from public.support_messages m where m.audio_path = p_name))
$$;
revoke all on function public.support_file_in_use(text) from public, anon;
grant execute on function public.support_file_in_use(text) to authenticated;
do $$
begin
    if to_regclass('storage.objects') is not null then
        drop policy if exists support_files_role_delete on storage.objects;
        create policy support_files_role_delete on storage.objects for delete to authenticated
            using (bucket_id = 'support' and public.admin_role() in ('full', 'support')
                   and not exists (select 1 from public.support_messages m where m.image_path = objects.name or m.audio_path = objects.name));
    end if;
end $$;
