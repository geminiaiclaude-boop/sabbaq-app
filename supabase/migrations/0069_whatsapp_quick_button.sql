-- 0069: the WhatsApp quick button (owner, 2026-11-09): a fixed button above the bottom bar that opens Sabbaq's
-- WhatsApp community. The administration sets it in «حسابات سبّاق» as a group or channel invite, or a number
-- (stored as https://wa.me/<digits>); empty or switched off hides the button.

alter table public.social_links drop constraint if exists social_links_kind_check;
alter table public.social_links add constraint social_links_kind_check check (kind in ('whatsapp_quick', 'whatsapp_group',
    'whatsapp_channel', 'facebook', 'tiktok', 'instagram', 'snapchat', 'x', 'youtube', 'telegram'));
insert into public.social_links (kind, sort) values ('whatsapp_quick', 0) on conflict (kind) do nothing;

-- The platform's own domains for each kind; anything else is refused (SocialLinks.kt checks the same).
create or replace function private.social_link_ok(p_kind text, p_url text) returns boolean
language sql immutable as $$
    select p_url is not null and char_length(p_url) <= 300 and p_url !~ '\s' and p_url ~ ('^https://' || case p_kind
        when 'whatsapp_quick' then '(chat\.whatsapp\.com/[A-Za-z0-9]+/?|(www\.)?whatsapp\.com/channel/[A-Za-z0-9]+/?|wa\.me/[0-9]{8,15}/?)$'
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
