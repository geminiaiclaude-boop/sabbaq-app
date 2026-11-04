-- 0032: Sabbaq's social accounts in the app (owner, 2026-11-03): the WhatsApp group, Facebook,
-- TikTok and the other platforms, each link set by the administration and shown to drivers only
-- when filled and switched on. A link must be https on the platform's own domain.

create table if not exists public.social_links (
    kind        text primary key check (kind in ('whatsapp_group', 'whatsapp_channel', 'facebook', 'tiktok', 'instagram',
                                                 'snapchat', 'x', 'youtube', 'telegram')),
    url         text check (url is null or (char_length(url) <= 300 and url ~ '^https://')),
    enabled     boolean not null default false,
    sort        smallint not null default 0,
    updated_at  timestamptz not null default now(),
    updated_by  uuid references auth.users (id) on delete set null
);
alter table public.social_links enable row level security;
revoke all on public.social_links from public, anon, authenticated;

insert into public.social_links (kind, sort) values
    ('whatsapp_group', 1), ('facebook', 2), ('tiktok', 3), ('whatsapp_channel', 4), ('instagram', 5),
    ('snapchat', 6), ('x', 7), ('youtube', 8), ('telegram', 9)
on conflict (kind) do nothing;

-- The platform's own domains for each kind; anything else is refused (SocialLinks.kt checks the same).
create or replace function private.social_link_ok(p_kind text, p_url text) returns boolean
language sql immutable as $$
    select p_url is not null and char_length(p_url) <= 300 and p_url !~ '\s' and p_url ~ ('^https://' || case p_kind
        when 'whatsapp_group' then 'chat\.whatsapp\.com/[A-Za-z0-9]+/?$'
        when 'whatsapp_channel' then '(www\.)?whatsapp\.com/channel/[A-Za-z0-9]+/?$'
        when 'facebook' then '(www\.|m\.|web\.)?(facebook\.com|fb\.com)/.+'
        when 'tiktok' then '(www\.|vm\.|vt\.)?tiktok\.com/.+'
        when 'instagram' then '(www\.)?instagram\.com/.+'
        when 'snapchat' then '(www\.)?snapchat\.com/.+'
        when 'x' then '(www\.)?(x\.com|twitter\.com)/.+'
        when 'youtube' then '(www\.|m\.)?(youtube\.com/.+|youtu\.be/.+)'
        when 'telegram' then 't\.me/.+'
        else '$^' end)
$$;

-- For every phone, signed in or not: the links switched on, in order.
create or replace function public.social_links() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(jsonb_agg(jsonb_build_object('kind', kind, 'url', url) order by sort), '[]'::jsonb)
    from public.social_links where enabled and url is not null
$$;
revoke all on function public.social_links() from public;
grant execute on function public.social_links() to anon, authenticated;

create or replace function public.admin_social_links() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('kind', kind, 'url', url, 'enabled', enabled, 'updated_at', updated_at) order by sort)
        from public.social_links), '[]'::jsonb);
end $$;
revoke all on function public.admin_social_links() from public, anon;
grant execute on function public.admin_social_links() to authenticated;

-- One link: an empty url clears it (and switches it off); switching on needs a valid url.
create or replace function public.admin_set_social_link(p_kind text, p_url text, p_enabled boolean) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_url text := nullif(btrim(coalesce(p_url, '')), '');
begin
    perform public.require_admin();
    if not exists (select 1 from public.social_links where kind = p_kind) then return jsonb_build_object('ok', false, 'error', 'bad_kind'); end if;
    if v_url is not null and not private.social_link_ok(p_kind, v_url) then return jsonb_build_object('ok', false, 'error', 'bad_url'); end if;
    if coalesce(p_enabled, false) and v_url is null then return jsonb_build_object('ok', false, 'error', 'no_url'); end if;
    update public.social_links set url = v_url, enabled = coalesce(p_enabled, false) and v_url is not null,
        updated_at = now(), updated_by = auth.uid() where kind = p_kind;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'set_social_link', p_kind, jsonb_build_object('url', v_url, 'enabled', coalesce(p_enabled, false) and v_url is not null));
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_set_social_link(text, text, boolean) from public, anon;
grant execute on function public.admin_set_social_link(text, text, boolean) to authenticated;
