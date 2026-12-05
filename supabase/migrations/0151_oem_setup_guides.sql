-- Audit report 31-16: the phone makers' setup steps, worded remotely. Each maker family (as DeviceSetup names it) and
-- step (battery, autostart, cleanup) may carry the administration's title and how-to in both languages; a phone shows
-- them over its built-in words, which stay the base for every step the administration did not write. The steps' screens
-- and checks stay in the app (they need code); only their words change.
create table if not exists public.oem_setup_guides (
    family     text not null check (family in ('xiaomi', 'oppo', 'realme', 'oneplus', 'vivo', 'huawei', 'honor', 'transsion', 'samsung', 'other')),
    step       text not null check (step in ('battery', 'autostart', 'cleanup')),
    title_ar   text not null check (char_length(title_ar) between 1 and 80),
    title_en   text not null check (char_length(title_en) between 1 and 80),
    how_ar     text not null check (char_length(how_ar) between 1 and 400),
    how_en     text not null check (char_length(how_en) between 1 and 400),
    enabled    boolean not null default true,
    updated_at timestamptz not null default now(),
    primary key (family, step)
);
alter table public.oem_setup_guides enable row level security;
revoke all on public.oem_setup_guides from public, anon, authenticated;

-- Read by every signed-in phone (the words are not private), switched-on rows only.
create or replace function public.oem_setup_guides() returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select coalesce(jsonb_agg(jsonb_build_object('family', family, 'step', step, 'title_ar', title_ar, 'title_en', title_en,
        'how_ar', how_ar, 'how_en', how_en) order by family, step), '[]'::jsonb)
      from public.oem_setup_guides where enabled and auth.uid() is not null;
$$;

create or replace function public.admin_oem_setup_guides() returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    return coalesce((select jsonb_agg(to_jsonb(g) order by family, step) from public.oem_setup_guides g), '[]'::jsonb);
end $$;

-- Saves a family's step (p_enabled false hides it again; the phone falls back to its own words).
create or replace function public.admin_set_oem_setup_guide(p_family text, p_step text, p_title_ar text, p_title_en text,
                                                           p_how_ar text, p_how_en text, p_enabled boolean) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    insert into public.oem_setup_guides (family, step, title_ar, title_en, how_ar, how_en, enabled, updated_at)
    values (p_family, p_step, btrim(p_title_ar), btrim(p_title_en), btrim(p_how_ar), btrim(p_how_en), coalesce(p_enabled, true), now())
    on conflict (family, step) do update set title_ar = excluded.title_ar, title_en = excluded.title_en, how_ar = excluded.how_ar,
        how_en = excluded.how_en, enabled = excluded.enabled, updated_at = now();
    insert into public.audit_log (actor, action, target) values (auth.uid(), 'set_oem_setup_guide', p_family || ':' || p_step);
    return jsonb_build_object('ok', true);
exception when check_violation then
    raise exception 'invalid_guide' using errcode = '22023';
end $$;

revoke all on function public.oem_setup_guides() from public, anon;
grant execute on function public.oem_setup_guides() to authenticated;
revoke all on function public.admin_oem_setup_guides() from public, anon;
grant execute on function public.admin_oem_setup_guides() to authenticated;
revoke all on function public.admin_set_oem_setup_guide(text, text, text, text, text, text, boolean) from public, anon;
grant execute on function public.admin_set_oem_setup_guide(text, text, text, text, text, text, boolean) to authenticated;
