-- 0098: a new engine policy upgrades the published one, it never silently replaces it (owner 2026-11-18: «أي سياسة
-- لا تستبدل الذي يعمل مسبقًا، بل تحسّنه وترقّيه»).
--
-- Each policy is one full document the phone applies over the built-in engine; the phone keeps only the one it is
-- served. The panel builds a draft either from the active policy («ابدأ من المعتمدة») or from nothing («ابدأ فارغة»),
-- so a draft started empty, or one where something live was cleared, would on rollout drop what the active policy
-- added: Jeeny's chat-screen words, a screen profile, a tuned timing, a switch turned off because it misfired.
--
-- The draft stays exactly what the administrator built and tested on the samples (no silent merge: what is tried is
-- what ships, and «newest wins» keeps every correction possible). Instead the server lists everything the draft would
-- drop from the active policy (private.engine_policy_dropped) and refuses to roll it out or promote it while that
-- list is not empty («drops_live», with the list), unless the administrator confirms it on purpose (p_allow_drop),
-- which is recorded once on the policy and in the audit log. A word the draft removes explicitly, or a value it
-- changes, is a deliberate upgrade, not a drop. The panel already published sends no confirmation, so from it a
-- draft that drops live content cannot reach a phone at all: start it from the active one. Saving is unchanged
-- (0066) and only adds the list to its answer.

alter table public.engine_policies add column if not exists drops_ack boolean not null default false;

-- What [p_body] would take away from the live policy [p_live]: list words it neither keeps nor removes on purpose,
-- removals it neither keeps nor reverses on purpose, keys of a section it no longer sets, screen profiles it no longer
-- has (by id), and the code package.
create or replace function private.engine_policy_dropped(p_live jsonb, p_body jsonb) returns text[]
language plpgsql immutable set search_path = pg_catalog as $$
declare
    live jsonb := coalesce(p_live, '{}'::jsonb);
    b jsonb := coalesce(p_body, '{}'::jsonb);
    d text[] := '{}'; l text; w text; k text; sec text; pid text;
    b_add jsonb; b_rem jsonb;
begin
    for l in select jsonb_object_keys(case when jsonb_typeof(live -> 'lists') = 'object' then live -> 'lists' else '{}'::jsonb end) loop
        b_add := case when jsonb_typeof(b #> array['lists', l, 'add']) = 'array' then b #> array['lists', l, 'add'] else '[]'::jsonb end;
        b_rem := case when jsonb_typeof(b #> array['lists', l, 'remove']) = 'array' then b #> array['lists', l, 'remove'] else '[]'::jsonb end;
        for w in select jsonb_array_elements_text(case when jsonb_typeof(live #> array['lists', l, 'add']) = 'array'
                                                        then live #> array['lists', l, 'add'] else '[]'::jsonb end) loop
            if not (b_add ? w or b_rem ? w) then d := d || ('lists:' || l || ':+' || w); end if;
        end loop;
        for w in select jsonb_array_elements_text(case when jsonb_typeof(live #> array['lists', l, 'remove']) = 'array'
                                                        then live #> array['lists', l, 'remove'] else '[]'::jsonb end) loop
            if not (b_rem ? w or b_add ? w) then d := d || ('lists:' || l || ':-' || w); end if;
        end loop;
    end loop;
    foreach sec in array array['timing', 'switches', 'reading', 'tap', 'zones', 'decision'] loop
        for k in select jsonb_object_keys(case when jsonb_typeof(live -> sec) = 'object' then live -> sec else '{}'::jsonb end) loop
            -- coalesce: a section the draft lacks gives jsonb_typeof null, and «not (null and …)» is null, never true.
            if not (coalesce(jsonb_typeof(b -> sec), '') = 'object' and (b -> sec) ? k) then d := d || (sec || ':' || k); end if;
        end loop;
    end loop;
    for pid in select coalesce(x ->> 'id', md5(x::text)) from jsonb_array_elements(
            case when jsonb_typeof(live -> 'profiles') = 'array' then live -> 'profiles' else '[]'::jsonb end) x loop
        if not exists (select 1 from jsonb_array_elements(case when jsonb_typeof(b -> 'profiles') = 'array' then b -> 'profiles' else '[]'::jsonb end) y
                       where coalesce(y ->> 'id', md5(y::text)) = pid) then
            d := d || ('profile:' || pid);
        end if;
    end loop;
    if live ? 'code' and not b ? 'code' then d := d || 'code'::text; end if;
    return d;
end $$;
revoke all on function private.engine_policy_dropped(jsonb, jsonb) from public, anon, authenticated;

-- Saving is 0066's, word for word, and tells the panel what the draft would drop if rolled out today.
create or replace function public.admin_save_engine_policy(p_body jsonb, p_note text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_errors text[]; v_version integer; v_live jsonb;
begin
    perform public.require_admin();
    v_errors := private.engine_policy_errors(p_body);
    if cardinality(v_errors) > 0 then return jsonb_build_object('ok', false, 'errors', to_jsonb(v_errors)); end if;
    if (select count(*) from public.engine_policies where status = 'draft') >= 20 then
        return jsonb_build_object('ok', false, 'errors', jsonb_build_array('too_many_drafts'));
    end if;
    insert into public.engine_policies (body, note, created_by)
    values ('{"schema": 1}'::jsonb || p_body, nullif(btrim(coalesce(p_note, '')), ''), auth.uid())
    returning version into v_version;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'engine_policy_draft', v_version::text, jsonb_build_object('note', p_note));
    select body into v_live from public.engine_policies where status = 'active';
    return jsonb_build_object('ok', true, 'version', v_version,
        'dropped', to_jsonb(private.engine_policy_dropped(v_live, '{"schema": 1}'::jsonb || p_body)));
end $$;

-- The old signatures go, so a call naming only the old arguments reaches the new ones (p_allow_drop defaults false).
drop function if exists public.admin_engine_policy_rollout(integer, uuid[], integer, integer);
drop function if exists public.admin_engine_policy_promote(integer);

create or replace function public.admin_engine_policy_rollout(p_version integer, p_pilot uuid[], p_pct integer,
    p_min_app_code integer default null, p_allow_drop boolean default false)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare p public.engine_policies; v_pilot uuid[] := coalesce(p_pilot, '{}'); v_dropped text[];
begin
    perform public.require_admin();
    if p_pct is null or p_pct not between 0 and 100 or cardinality(v_pilot) > 200
       or (p_min_app_code is not null and p_min_app_code <= 0) then
        return jsonb_build_object('ok', false, 'error', 'bad_rollout');
    end if;
    if p_pct = 0 and cardinality(v_pilot) = 0 then return jsonb_build_object('ok', false, 'error', 'nobody'); end if;
    if exists (select 1 from unnest(v_pilot) d where not exists (select 1 from public.drivers where id = d)) then
        return jsonb_build_object('ok', false, 'error', 'unknown_driver');
    end if;
    select * into p from public.engine_policies where version = p_version for update;
    if not found or p.status not in ('draft', 'pilot', 'rollout') then return jsonb_build_object('ok', false, 'error', 'not_rollable'); end if;
    if exists (select 1 from public.engine_policies where status in ('pilot', 'rollout') and version <> p_version) then
        return jsonb_build_object('ok', false, 'error', 'other_candidate');
    end if;
    v_dropped := private.engine_policy_dropped((select body from public.engine_policies where status = 'active'), p.body);
    if cardinality(v_dropped) > 0 and not (p.drops_ack or coalesce(p_allow_drop, false)) then
        return jsonb_build_object('ok', false, 'error', 'drops_live', 'dropped', to_jsonb(v_dropped));
    end if;
    update public.engine_policies
    set status = case when p_pct > 0 then 'rollout' else 'pilot' end, rollout_pct = p_pct, pilot_drivers = v_pilot,
        min_app_code = p_min_app_code, rollout_at = coalesce(rollout_at, now()),
        drops_ack = drops_ack or (cardinality(v_dropped) > 0 and coalesce(p_allow_drop, false))
    where version = p_version;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'engine_policy_rollout', p_version::text,
            jsonb_build_object('pct', p_pct, 'pilot', cardinality(v_pilot), 'min_app_code', p_min_app_code)
            || case when cardinality(v_dropped) > 0 then jsonb_build_object('dropped', to_jsonb(v_dropped)) else '{}'::jsonb end);
    perform private.engine_policy_announce();
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_engine_policy_rollout(integer, uuid[], integer, integer, boolean) from public, anon;
grant execute on function public.admin_engine_policy_rollout(integer, uuid[], integer, integer, boolean) to authenticated;

-- The candidate becomes the policy of every phone; the one before it is kept as retired. Checked again against the
-- policy live at that moment, which a rollback may have changed since the rollout.
create or replace function public.admin_engine_policy_promote(p_version integer, p_allow_drop boolean default false) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare p public.engine_policies; v_dropped text[];
begin
    perform public.require_admin();
    select * into p from public.engine_policies where version = p_version and status in ('pilot', 'rollout') for update;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_candidate'); end if;
    v_dropped := private.engine_policy_dropped((select body from public.engine_policies where status = 'active'), p.body);
    if cardinality(v_dropped) > 0 and not (p.drops_ack or coalesce(p_allow_drop, false)) then
        return jsonb_build_object('ok', false, 'error', 'drops_live', 'dropped', to_jsonb(v_dropped));
    end if;
    update public.engine_policies set status = 'retired', ended_at = now(), end_reason = 'replaced:' || p_version
    where status = 'active';
    update public.engine_policies set status = 'active', promoted_at = now(), rollout_pct = 100,
        drops_ack = drops_ack or cardinality(v_dropped) > 0
    where version = p_version;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'engine_policy_promote', p_version::text,
            case when cardinality(v_dropped) > 0 then jsonb_build_object('dropped', to_jsonb(v_dropped)) else '{}'::jsonb end);
    perform private.engine_policy_announce();
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_engine_policy_promote(integer, boolean) from public, anon;
grant execute on function public.admin_engine_policy_promote(integer, boolean) to authenticated;
