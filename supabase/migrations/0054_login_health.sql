-- 0054: the administration sees why drivers cannot sign in, without a developer. A failed sign-in has no session,
-- so the phone reports it anonymously: the step, the support code the driver saw, the HTTP status, Supabase Auth's
-- error_code and its message (no phone number, e-mail, code or token: runs of 6+ digits are blanked on both sides,
-- which keeps Twilio's five-digit error codes such as 21608).
-- On 2026-11-08 every new phone number failed for a week (0053, then a Twilio trial account) and nobody knew.

create table if not exists private.login_failures (
    id bigserial primary key,
    at timestamptz not null default now(),
    stage text not null,
    code text not null,
    http int not null,
    provider_code text,
    detail text,
    support_id text,
    app_version text,
    maker text,
    sdk int,
    source text not null default ''
);
alter table private.login_failures enable row level security;
revoke all on private.login_failures from public, anon, authenticated;
create index if not exists login_failures_at on private.login_failures (at);
create index if not exists login_failures_source on private.login_failures (source, at);

-- The caller's network address is never stored: only a keyed hash that changes every day, enough to cap one sender.
create table if not exists private.login_report_salt (id int primary key default 1 check (id = 1), salt text not null);
alter table private.login_report_salt enable row level security;
revoke all on private.login_report_salt from public, anon, authenticated;
insert into private.login_report_salt (salt) values (md5(gen_random_uuid()::text || clock_timestamp()::text)) on conflict (id) do nothing;

-- Anonymous on purpose: the driver is not signed in, so everything here is what a phone claims. Every field is
-- checked; digit runs and links are removed from the text; the caps count the sender's address, which the caller
-- cannot pick (20 a day per sender, 300 per cause, 1000 per step, 3000 in all); rows older than 30 days are dropped.
create or replace function public.report_login_failure(
    p_stage text, p_code text, p_http int, p_provider_code text default null, p_detail text default null,
    p_support_id text default null, p_app_version text default null, p_maker text default null, p_sdk int default null
) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_detail text;
    v_headers json;
    v_ip text;
    v_source text;
begin
    if p_stage is null or p_stage not in ('google', 'otp_request', 'otp_verify') then return; end if;
    if p_code is null or p_code !~ '^[A-Za-z0-9_-]{2,48}$' then return; end if;
    if p_http is null or p_http < 0 or p_http > 599 then return; end if;
    if p_provider_code is not null and p_provider_code !~ '^[a-z0-9_]{1,48}$' then p_provider_code := null; end if;
    if p_support_id is not null and p_support_id !~ '^[a-f0-9]{16,64}$' then p_support_id := null; end if;
    if p_app_version is not null and p_app_version !~ '^[A-Za-z0-9._-]{1,32}$' then p_app_version := null; end if;
    if p_maker is not null and p_maker !~ '^[a-z0-9 ._-]{1,24}$' then p_maker := null; end if;
    if p_sdk is not null and (p_sdk < 1 or p_sdk > 99) then p_sdk := null; end if;
    v_detail := coalesce(p_detail, '');
    v_detail := regexp_replace(v_detail, '[[:cntrl:]]', ' ', 'g');
    v_detail := regexp_replace(v_detail, '[0-9+]{6,}', '#', 'g');
    v_detail := regexp_replace(v_detail, '(https?://|www\.)[^[:space:]]*', '[link]', 'gi');
    v_detail := regexp_replace(v_detail, '[^[:space:]]+\.(com|net|org|io|me|sa|co|app|dev|info)(/[^[:space:]]*)?', '[link]', 'gi');
    v_detail := nullif(left(v_detail, 200), '');

    begin
        v_headers := nullif(current_setting('request.headers', true), '')::json;
    exception when others then v_headers := null;
    end;
    -- cf-connecting-ip is overwritten by Cloudflare in front of Supabase; without it, the last X-Forwarded-For hop
    -- (appended by the proxy), never the first one, which the caller writes.
    v_ip := coalesce(nullif(trim(v_headers ->> 'cf-connecting-ip'), ''),
        (regexp_split_to_array(coalesce(v_headers ->> 'x-forwarded-for', ''), '\s*,\s*'))[
            array_length(regexp_split_to_array(coalesce(v_headers ->> 'x-forwarded-for', ''), '\s*,\s*'), 1)], '');
    v_source := left(md5(trim(v_ip) || '|' || current_date::text || '|' || (select salt from private.login_report_salt)), 16);

    if (select count(*) from private.login_failures where at > now() - interval '1 day') >= 3000 then return; end if;
    if (select count(*) from private.login_failures where stage = p_stage and at > now() - interval '1 day') >= 1000 then return; end if;
    if (select count(*) from private.login_failures where stage = p_stage and code = p_code and at > now() - interval '1 day') >= 300 then return; end if;
    if (select count(*) from private.login_failures where source = v_source and at > now() - interval '1 day') >= 20 then return; end if;

    delete from private.login_failures where at < now() - interval '30 days';
    insert into private.login_failures (stage, code, http, provider_code, detail, support_id, app_version, maker, sdk, source)
    values (p_stage, p_code, p_http, p_provider_code, v_detail, p_support_id, p_app_version, p_maker, p_sdk, v_source);
end;
$$;
revoke all on function public.report_login_failure(text, text, int, text, text, text, text, text, int) from public;
grant execute on function public.report_login_failure(text, text, int, text, text, text, text, text, int) to anon, authenticated;

-- What the «مشاكل الدخول» card shows: failures grouped by cause, the latest ones, and the sign-ins that worked.
create or replace function public.admin_login_health(p_days int default 7) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_since timestamptz := now() - make_interval(days => least(greatest(coalesce(p_days, 7), 1), 30));
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return jsonb_build_object(
        'since', v_since,
        'groups', coalesce((select jsonb_agg(g order by g.last_at desc) from (
            select stage, code, http, provider_code, count(*) n, count(distinct source) devices, max(at) last_at,
                   (array_agg(detail order by at desc) filter (where detail is not null))[1] detail,
                   (array_agg(app_version order by at desc) filter (where app_version is not null))[1] app_version
            from private.login_failures where at >= v_since
            group by stage, code, http, provider_code
            order by max(at) desc limit 40) g), '[]'::jsonb),
        'recent', coalesce((select jsonb_agg(r order by r.at desc) from (
            select at, stage, code, http, provider_code, detail, support_id, app_version, maker, sdk
            from private.login_failures order by at desc limit 30) r), '[]'::jsonb),
        'signins', (select jsonb_build_object(
            'google_users', count(*) filter (where u.raw_app_meta_data -> 'providers' ? 'google'),
            'phone_users', count(*) filter (where u.raw_app_meta_data -> 'providers' ? 'phone' and u.phone_confirmed_at is not null),
            'last_google', max(u.last_sign_in_at) filter (where u.raw_app_meta_data -> 'providers' ? 'google'),
            'last_phone', max(u.last_sign_in_at) filter (where u.raw_app_meta_data -> 'providers' ? 'phone'),
            'new_24h', count(*) filter (where u.created_at > now() - interval '24 hours'),
            'signins_24h', count(*) filter (where u.last_sign_in_at > now() - interval '24 hours'))
            from auth.users u)
    );
end;
$$;
revoke all on function public.admin_login_health(int) from public, anon;
grant execute on function public.admin_login_health(int) to authenticated;
