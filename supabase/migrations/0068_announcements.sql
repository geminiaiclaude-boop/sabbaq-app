-- 0068: the announcements board (owner, 2026-11-09). The administration broadcasts an announcement
-- (title, text, an icon, up to three buttons with links); each phone shows it once, as a popup in the
-- middle of the app, the next time Sabbaq is opened from closed. Each account's showing and tap is
-- counted once, so the administration sees how far an announcement reached.

create table if not exists public.announcements (
    id          bigint generated always as identity primary key,
    title       text not null check (char_length(btrim(title)) between 1 and 80),
    body        text not null default '' check (char_length(body) <= 800),
    icon        text not null default 'campaign',
    buttons     jsonb not null default '[]'::jsonb,
    audience    text not null default 'all' check (audience in ('all', 'trial', 'subscribed', 'expired', 'none')),
    starts_at   timestamptz not null default now(),
    ends_at     timestamptz,
    active      boolean not null default true,
    created_at  timestamptz not null default now(),
    created_by  uuid references auth.users (id) on delete set null,
    updated_at  timestamptz not null default now()
);
alter table public.announcements enable row level security;
revoke all on public.announcements from public, anon, authenticated;
create index if not exists announcements_live on public.announcements (starts_at desc) where active;

create table if not exists public.announcement_views (
    announcement_id bigint not null references public.announcements (id) on delete cascade,
    user_id         uuid not null references auth.users (id) on delete cascade,
    shown_at        timestamptz not null default now(),
    clicked_at      timestamptz,
    primary key (announcement_id, user_id)
);
alter table public.announcement_views enable row level security;
revoke all on public.announcement_views from public, anon, authenticated;

-- Icons the app can draw (Announcements.ICONS); a button opens an https link or one of Sabbaq's pages.
create or replace function private.announcement_errors(p_title text, p_body text, p_icon text, p_buttons jsonb, p_audience text) returns text
language plpgsql immutable set search_path = pg_catalog as $$
declare b jsonb; v_label text; v_url text;
begin
    if char_length(btrim(coalesce(p_title, ''))) not between 1 and 80 then return 'bad_title'; end if;
    if char_length(coalesce(p_body, '')) > 800 then return 'bad_body'; end if;
    if coalesce(p_icon, '') not in ('campaign', 'celebration', 'gift', 'star', 'info', 'warning', 'update', 'discount') then return 'bad_icon'; end if;
    if coalesce(p_audience, '') not in ('all', 'trial', 'subscribed', 'expired', 'none') then return 'bad_audience'; end if;
    if jsonb_typeof(coalesce(p_buttons, '[]'::jsonb)) <> 'array' or jsonb_array_length(coalesce(p_buttons, '[]'::jsonb)) > 3 then return 'bad_buttons'; end if;
    for b in select * from jsonb_array_elements(coalesce(p_buttons, '[]'::jsonb)) loop
        if jsonb_typeof(b) <> 'object' then return 'bad_buttons'; end if;
        v_label := btrim(coalesce(b ->> 'label', ''));
        v_url := btrim(coalesce(b ->> 'url', ''));
        if char_length(v_label) not between 1 and 30 then return 'bad_button_label'; end if;
        if not (v_url in ('app:account', 'app:support', 'app:referrals', 'app:zones', 'app:settings')
                or (char_length(v_url) <= 300 and v_url ~ '^https://[^\s/]+\.[^\s]+$')) then return 'bad_button_url'; end if;
    end loop;
    return null;
end $$;

-- For the signed-in phone: the live announcements meant for its account, newest first (five at most).
create or replace function public.announcements() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid(); v_plan text;
begin
    if v_uid is null or private.account_blocked(v_uid) then return '[]'::jsonb; end if;
    select private.plan_state(d.trial_until, d.pro_until) into v_plan from public.drivers d where d.id = v_uid;
    return coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'title', a.title, 'body', a.body, 'icon', a.icon,
            'buttons', a.buttons, 'starts_at', a.starts_at) order by a.starts_at desc, a.id desc)
        from (select * from public.announcements a
              where a.active and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now())
                and (a.audience = 'all' or a.audience = coalesce(v_plan, 'none'))
              order by a.starts_at desc, a.id desc limit 5) a), '[]'::jsonb);
end $$;
revoke all on function public.announcements() from public, anon;
grant execute on function public.announcements() to authenticated;

-- The phone showed the announcement (p_clicked false) or a button was tapped (true); once per account.
create or replace function public.announcement_seen(p_id bigint, p_clicked boolean default false) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_uid uuid := auth.uid();
begin
    if v_uid is null or private.account_blocked(v_uid) then return; end if;
    if not exists (select 1 from public.announcements where id = p_id) then return; end if;
    insert into public.announcement_views (announcement_id, user_id, clicked_at)
    values (p_id, v_uid, case when coalesce(p_clicked, false) then now() end)
    on conflict (announcement_id, user_id) do update
        set clicked_at = coalesce(public.announcement_views.clicked_at, excluded.clicked_at);
end $$;
revoke all on function public.announcement_seen(bigint, boolean) from public, anon;
grant execute on function public.announcement_seen(bigint, boolean) to authenticated;

create or replace function public.admin_announcements() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'title', a.title, 'body', a.body, 'icon', a.icon,
            'buttons', a.buttons, 'audience', a.audience, 'starts_at', a.starts_at, 'ends_at', a.ends_at,
            'live', a.active and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now()), 'active', a.active,
            'shown', (select count(*) from public.announcement_views v where v.announcement_id = a.id),
            'clicked', (select count(*) from public.announcement_views v where v.announcement_id = a.id and v.clicked_at is not null))
        order by a.created_at desc, a.id desc)
        from (select * from public.announcements order by created_at desc, id desc limit 50) a), '[]'::jsonb);
end $$;
revoke all on function public.admin_announcements() from public, anon;
grant execute on function public.admin_announcements() to authenticated;

-- Publishes a new announcement, live now, until p_days days pass (null: until it is stopped).
create or replace function public.admin_publish_announcement(p_title text, p_body text, p_icon text, p_buttons jsonb,
    p_audience text default 'all', p_days integer default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_error text; v_id bigint; v_buttons jsonb;
begin
    perform public.require_admin();
    v_error := private.announcement_errors(p_title, p_body, p_icon, p_buttons, p_audience);
    if v_error is not null then return jsonb_build_object('ok', false, 'error', v_error); end if;
    if p_days is not null and p_days not between 1 and 365 then return jsonb_build_object('ok', false, 'error', 'bad_days'); end if;
    select coalesce(jsonb_agg(jsonb_build_object('label', btrim(b ->> 'label'), 'url', btrim(b ->> 'url'))), '[]'::jsonb)
        into v_buttons from jsonb_array_elements(coalesce(p_buttons, '[]'::jsonb)) b;
    insert into public.announcements (title, body, icon, buttons, audience, ends_at, created_by)
    values (btrim(p_title), coalesce(p_body, ''), p_icon, v_buttons, p_audience,
            case when p_days is not null then now() + make_interval(days => p_days) end, auth.uid())
    returning id into v_id;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'announcement_publish', v_id::text, jsonb_build_object('title', btrim(p_title), 'audience', p_audience, 'days', p_days));
    return jsonb_build_object('ok', true, 'id', v_id);
end $$;
revoke all on function public.admin_publish_announcement(text, text, text, jsonb, text, integer) from public, anon;
grant execute on function public.admin_publish_announcement(text, text, text, jsonb, text, integer) to authenticated;

-- Stops an announcement: phones that have not shown it yet never will.
create or replace function public.admin_stop_announcement(p_id bigint) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    update public.announcements set active = false, updated_at = now() where id = p_id and active;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'announcement_stop', p_id::text, '{}'::jsonb);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_stop_announcement(bigint) from public, anon;
grant execute on function public.admin_stop_announcement(bigint) to authenticated;
