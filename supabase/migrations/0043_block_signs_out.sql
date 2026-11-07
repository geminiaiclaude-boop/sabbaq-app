-- 0043: a blocked account is signed out, not only refused (owner, 2026-11-07). A ban left the session
-- alive and the refresh token working, and signing in again stayed possible. Whatever writes
-- drivers.status = 'banned' now ends every session and closes sign-in at the auth layer; leaving the
-- banned state opens sign-in again. An account refused for sharing a blocked device or identity
-- (block_collateral) loses its sessions but may sign in, because lifting the block frees it.

-- Refresh tokens hold the account id as text in Supabase's schema.
create or replace function private.sign_out_account(p_uid uuid) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    delete from auth.refresh_tokens where user_id::text = p_uid::text;
    delete from auth.sessions where user_id = p_uid;
end $$;
revoke all on function private.sign_out_account(uuid) from public, anon, authenticated;

create or replace function private.drivers_ban_changes_sign_in() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.status = 'banned' then
        update auth.users set banned_until = now() + interval '100 years' where id = new.id;
        perform private.sign_out_account(new.id);
    else
        update auth.users set banned_until = null where id = new.id;
    end if;
    return new;
end $$;
revoke all on function private.drivers_ban_changes_sign_in() from public, anon, authenticated;
drop trigger if exists drivers_ban_changes_sign_in on public.drivers;
create trigger drivers_ban_changes_sign_in after update of status on public.drivers
    for each row when ((new.status = 'banned') is distinct from (old.status = 'banned'))
    execute function private.drivers_ban_changes_sign_in();

-- 0041's check, with the sessions ended on every refusal: a refused account's refresh token dies with
-- this call, and its next sign-in meets the same refusal.
create or replace function private.account_refused(p_uid uuid, p_device text) returns boolean
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if exists (select 1 from private.block_collateral bc where bc.account_id = p_uid) then
        perform private.sign_out_account(p_uid);
        return true;
    end if;
    if exists (select 1 from private.matched_block_digests(p_uid, p_device)) then
        insert into private.block_collateral (account_id, digest)
        select p_uid, digest from private.matched_block_digests(p_uid, p_device)
        on conflict do nothing;
        perform private.sign_out_account(p_uid);
        return true;
    end if;
    return false;
end $$;
revoke all on function private.account_refused(uuid, text) from public, anon, authenticated;

-- An access token outlives its session by up to an hour, so what the engine reads is closed too.
create or replace function private.account_blocked(p_uid uuid) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.drivers d where d.id = p_uid and d.status = 'banned')
        or exists (select 1 from private.block_collateral bc where bc.account_id = p_uid);
$$;
revoke all on function private.account_blocked(uuid) from public, anon, authenticated;

create or replace function public.engine_policy(p_app_code integer default null, p_schema integer default 1) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); c public.engine_policies; a public.engine_policies;
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_uid) then return jsonb_build_object('version', 0); end if;
    select * into c from public.engine_policies where status in ('pilot', 'rollout');
    if found and (c.min_app_code is null or coalesce(p_app_code, 0) >= c.min_app_code)
       and coalesce((c.body ->> 'schema')::int, 1) <= coalesce(p_schema, 1)
       and private.engine_policy_serves(c, v_uid) then
        return jsonb_build_object('version', c.version, 'body', c.body, 'role', 'candidate');
    end if;
    select * into a from public.engine_policies where status = 'active';
    if found and (a.min_app_code is null or coalesce(p_app_code, 0) >= a.min_app_code)
       and coalesce((a.body ->> 'schema')::int, 1) <= coalesce(p_schema, 1) then
        return jsonb_build_object('version', a.version, 'body', a.body, 'role', 'active');
    end if;
    return jsonb_build_object('version', 0);
end $$;
revoke all on function public.engine_policy(integer, integer) from public, anon;
grant execute on function public.engine_policy(integer, integer) to authenticated;

create or replace function public.shared_lexicon() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then raise exception 'account_blocked' using errcode = '42501'; end if;
    return private.shared_lexicon_row() || jsonb_build_object('shadow', private.shadow_lexicon_row());
end $$;
revoke all on function public.shared_lexicon() from public, anon;
grant execute on function public.shared_lexicon() to authenticated;

-- Accounts banned before this migration.
update auth.users u set banned_until = now() + interval '100 years'
where exists (select 1 from public.drivers d where d.id = u.id and d.status = 'banned');
select private.sign_out_account(d.id) from public.drivers d where d.status = 'banned';
