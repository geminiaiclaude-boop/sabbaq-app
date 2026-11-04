-- 0026: instant notifications through Firebase Cloud Messaging (owner, 2026-11-03).
--
-- Each phone saves its FCM token (register_push_token). A new administration message, or a change to
-- a driver's account (trial, subscription, status, device), queues a wake-up in push_queue; the
-- queue calls the Edge Function push-send through pg_net, which sends a data-only push ("sync") to
-- the right phones with the Firebase service account (secret FCM_SERVICE_ACCOUNT, set by the owner).
-- The push carries no text: the phone syncs with Sabbaq's server and shows what is new, so a lost or
-- delayed push only delays the 30-minute sync that runs anyway.

create table if not exists public.push_tokens (
    token       text primary key check (char_length(token) between 20 and 4096),
    driver_id   uuid not null references public.drivers (id) on delete cascade,
    updated_at  timestamptz not null default now()
);
create index if not exists push_tokens_driver on public.push_tokens (driver_id);
alter table public.push_tokens enable row level security;
revoke all on public.push_tokens from public, anon, authenticated;

create table if not exists public.push_queue (
    id          bigserial primary key,
    driver_id   uuid references public.drivers (id) on delete cascade,  -- null = every driver
    reason      text not null check (reason ~ '^[a-z_]{1,32}$'),
    created_at  timestamptz not null default now(),
    sent_at     timestamptz,
    result      text
);
create index if not exists push_queue_pending on public.push_queue (created_at) where sent_at is null;
alter table public.push_queue enable row level security;
revoke all on public.push_queue from public, anon, authenticated;

-- The phone's token for the signed-in driver; a token moves with the account that signs in on it.
create or replace function public.register_push_token(p_token text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid();
begin
    if v_uid is null then raise exception 'not_authenticated' using errcode = '42501'; end if;
    if p_token is null or char_length(p_token) not between 20 and 4096 or p_token !~ '^[A-Za-z0-9_:.-]+$' then
        raise exception 'invalid_token' using errcode = '22023';
    end if;
    if not exists (select 1 from public.drivers where id = v_uid) then return; end if;
    insert into public.push_tokens (token, driver_id, updated_at) values (p_token, v_uid, now())
    on conflict (token) do update set driver_id = excluded.driver_id, updated_at = now();
    -- At most 5 phones per driver: the oldest tokens go.
    delete from public.push_tokens where driver_id = v_uid and token not in (
        select token from public.push_tokens where driver_id = v_uid order by updated_at desc limit 5);
end $$;
revoke all on function public.register_push_token(text) from public, anon;
grant execute on function public.register_push_token(text) to authenticated;

-- Wakes push-send when pg_net is there (Supabase); the local test database has no pg_net and only queues.
create or replace function private.push_kick() returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_net') then
        execute $q$select net.http_post(
            url := 'https://rxioktlmecdpuyokyatl.supabase.co/functions/v1/push-send',
            headers := '{"Content-Type":"application/json"}'::jsonb,
            body := '{}'::jsonb, timeout_milliseconds := 5000)$q$;
    end if;
exception when others then null;  -- a push is a bonus: never fail the write that queued it
end $$;
revoke all on function private.push_kick() from public, anon, authenticated;

create or replace function private.queue_push_for_notification() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    insert into public.push_queue (driver_id, reason) values (new.driver_id, 'admin_message');
    perform private.push_kick();
    return new;
end $$;
drop trigger if exists driver_notifications_push on public.driver_notifications;
create trigger driver_notifications_push after insert on public.driver_notifications
    for each row execute function private.queue_push_for_notification();

create or replace function private.queue_push_for_account() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if (new.status, new.trial_until, new.pro_until, new.device_id) is distinct from
       (old.status, old.trial_until, old.pro_until, old.device_id) then
        insert into public.push_queue (driver_id, reason) values (new.id, 'account_change');
        perform private.push_kick();
    end if;
    return new;
end $$;
drop trigger if exists drivers_push on public.drivers;
create trigger drivers_push after update on public.drivers
    for each row execute function private.queue_push_for_account();

-- Old queue rows go after a week.
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        perform cron.unschedule(jobid) from cron.job where jobname = 'purge_push_queue';
        perform cron.schedule('purge_push_queue', '41 3 * * *', $c$delete from public.push_queue where created_at < now() - interval '7 days'$c$);
    end if;
end $$;
