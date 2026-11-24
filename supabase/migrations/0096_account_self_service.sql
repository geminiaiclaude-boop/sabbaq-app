-- 0096: «حسابي» serves itself (owner 2026-11-16/18): a Google account adds a phone number; a driver changes their name;
-- a phone sign-in changes its password with the current one; the driver reads their own subscription history (transfer
-- requests and activation codes). The phone number is added once, to an account that has none, never one another
-- account holds, and is not a verified identity. No deployed build calls these functions; nothing they read changes.

create or replace function public.my_phone() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_phone text;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    select phone into v_phone from public.drivers where id = auth.uid();
    return jsonb_build_object('has_phone', v_phone is not null,
        -- Masked like the account label: the last four digits only.
        'masked', case when v_phone is not null then '•••• ' || right(v_phone, 4) end);
end $$;
revoke all on function public.my_phone() from public, anon;
grant execute on function public.my_phone() to authenticated;

create or replace function public.set_my_phone(p_phone text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_user uuid := auth.uid();
    v_phone text := private.phone_e164(p_phone);
begin
    if v_user is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(v_user) then return jsonb_build_object('ok', false, 'error', 'account_blocked'); end if;
    if v_phone is null then return jsonb_build_object('ok', false, 'error', 'bad_phone'); end if;
    -- One number per person: never one another account holds.
    if exists (select 1 from public.drivers where phone = v_phone and id <> v_user)
       or exists (select 1 from private.phone_accounts where phone = v_phone and user_id <> v_user) then
        return jsonb_build_object('ok', false, 'error', 'taken');
    end if;
    -- Added once, to an account without one: changing a number goes through the administration.
    update public.drivers set phone = v_phone where id = v_user and phone is null;
    if not found then
        if exists (select 1 from public.drivers where id = v_user and phone = v_phone) then return jsonb_build_object('ok', true); end if;
        return jsonb_build_object('ok', false, 'error', case when exists (select 1 from public.drivers where id = v_user) then 'has_phone' else 'no_driver' end);
    end if;
    insert into public.audit_log (actor, action, target) values (v_user, 'phone_added', v_user::text);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.set_my_phone(text) from public, anon;
grant execute on function public.set_my_phone(text) to authenticated;

create or replace function public.set_my_name(p_name text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_name text := regexp_replace(btrim(coalesce(p_name, '')), '\s+', ' ', 'g');
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return jsonb_build_object('ok', false, 'error', 'account_blocked'); end if;
    if char_length(v_name) not between 2 and 60 or v_name ~ '[[:cntrl:]]' then return jsonb_build_object('ok', false, 'error', 'bad_name'); end if;
    update public.drivers set full_name = v_name where id = auth.uid();
    if not found then return jsonb_build_object('ok', false, 'error', 'no_driver'); end if;
    insert into public.audit_log (actor, action, target) values (auth.uid(), 'name_changed', auth.uid()::text);
    return jsonb_build_object('ok', true, 'name', v_name);
end $$;
revoke all on function public.set_my_name(text) from public, anon;
grant execute on function public.set_my_name(text) to authenticated;

-- A stolen session must not guess the current password: five wrong ones in an hour stop the change for that hour.
create table if not exists private.password_change_tries (user_id uuid not null, at timestamptz not null default now());
create index if not exists password_change_tries_user on private.password_change_tries (user_id, at);
alter table private.password_change_tries enable row level security;
revoke all on private.password_change_tries from public, anon, authenticated;

create or replace function public.change_my_password(p_current text, p_new text) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare a private.phone_accounts;
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if private.account_blocked(auth.uid()) then return jsonb_build_object('ok', false, 'error', 'account_blocked'); end if;
    select * into a from private.phone_accounts where user_id = auth.uid();
    if not found then return jsonb_build_object('ok', false, 'error', 'not_phone_account'); end if;
    delete from private.password_change_tries where at < now() - interval '1 hour';
    if (select count(*) from private.password_change_tries where user_id = auth.uid()) >= 5 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    if p_current is null or extensions.crypt(p_current, a.password_hash) <> a.password_hash then
        insert into private.password_change_tries (user_id) values (auth.uid());
        return jsonb_build_object('ok', false, 'error', 'wrong_password');
    end if;
    if not private.phone_password_ok(p_new) then return jsonb_build_object('ok', false, 'error', 'weak_password'); end if;
    update private.phone_accounts set password_hash = extensions.crypt(p_new, extensions.gen_salt('bf', 10)),
                                      reset_hash = null, reset_until = null, reset_tries = 0
    where user_id = auth.uid();
    delete from private.password_change_tries where user_id = auth.uid();
    insert into public.audit_log (actor, action, target) values (auth.uid(), 'password_changed', auth.uid()::text);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.change_my_password(text, text) from public, anon;
grant execute on function public.change_my_password(text, text) to authenticated;

-- The driver's own subscription history: transfer requests (newest first) and the activation codes they used, never a code's value.
create or replace function public.my_subscription_history() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    if auth.uid() is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    return jsonb_build_object(
        'transfers', coalesce((select jsonb_agg(jsonb_build_object('months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency,
                'status', r.status, 'note', case when r.status = 'rejected' then r.admin_note end,
                'created_at', r.created_at, 'reviewed_at', r.reviewed_at) order by r.created_at desc)
            from (select * from public.payment_requests where driver_id = auth.uid() order by created_at desc limit 20) r), '[]'::jsonb),
        'codes', coalesce((select jsonb_agg(jsonb_build_object('days', c.days, 'redeemed_at', c.redeemed_at) order by c.redeemed_at desc)
            from (select * from public.activation_codes where redeemed_by = auth.uid() order by redeemed_at desc limit 20) c), '[]'::jsonb));
end $$;
revoke all on function public.my_subscription_history() from public, anon;
grant execute on function public.my_subscription_history() to authenticated;
