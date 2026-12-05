-- 0127: Gemini audit report 03 (network, security, fleet, payments): its server parts.

-- H-05: signing out unlinks this phone's push token from the account. Kept, the server went on waking a phone whose
-- driver had signed out (a phone sold or shared). Only the caller's own token goes; any other token is untouched.
create or replace function public.unregister_push_token(p_token text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid();
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if p_token is null or char_length(p_token) not between 20 and 4096 then return; end if;
    delete from public.push_tokens where token = p_token and driver_id = v_uid;
end $$;
revoke all on function public.unregister_push_token(text) from public, anon;
grant execute on function public.unregister_push_token(text) to authenticated;
