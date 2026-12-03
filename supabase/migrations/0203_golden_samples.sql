-- Gemini 279 #141: the golden samples. A fleet screen whose right reading an administrator confirmed is kept apart from the
-- daily samples (which are cleaned): its nodes, and what it must read as (an offer with its fare and minutes, a trip
-- screen, or no offer). The administration app reads every one with a draft before saving it (GoldenGate) and refuses a
-- draft that reads any of them otherwise. Full administrators only (not listed for a limited role, 0124).
create table if not exists private.golden_samples (
    id bigint generated always as identity primary key,
    sample_id bigint,
    provider text not null check (provider in ('jeeny', 'bolt', 'petra')),
    target_app_version text,
    nodes jsonb not null,
    expect_offer boolean not null,
    expect_price numeric check (expect_price is null or expect_price between 0 and 10000),
    expect_minutes integer check (expect_minutes is null or expect_minutes between 0 and 600),
    expect_trip boolean not null default false,
    added_by uuid,
    created_at timestamptz not null default now(),
    unique (sample_id)
);
alter table private.golden_samples enable row level security;
revoke all on private.golden_samples from public, anon, authenticated;

create or replace function public.admin_golden_add(p_sample_id bigint, p_offer boolean, p_price numeric, p_minutes integer, p_trip boolean)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_id bigint;
begin
    perform public.require_admin();
    if p_offer is null or p_trip is null or (p_offer and p_trip)
       or (p_price is not null and p_price not between 0 and 10000) or (p_minutes is not null and p_minutes not between 0 and 600) then
        return jsonb_build_object('ok', false, 'error', 'invalid');
    end if;
    insert into private.golden_samples (sample_id, provider, target_app_version, nodes, expect_offer, expect_price, expect_minutes, expect_trip, added_by)
    select s.id, s.provider, s.target_app_version, s.nodes, p_offer, case when p_offer then p_price end, case when p_offer then p_minutes end, p_trip, auth.uid()
    from public.screen_samples s where s.id = p_sample_id and s.provider in ('jeeny', 'bolt', 'petra')
    on conflict (sample_id) do update set expect_offer = excluded.expect_offer, expect_price = excluded.expect_price,
        expect_minutes = excluded.expect_minutes, expect_trip = excluded.expect_trip, added_by = excluded.added_by, created_at = now()
    returning id into v_id;
    if v_id is null then return jsonb_build_object('ok', false, 'error', 'no_sample'); end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'golden_add', v_id::text, jsonb_build_object('sample', p_sample_id, 'offer', p_offer, 'trip', p_trip));
    return jsonb_build_object('ok', true, 'id', v_id);
end $$;
revoke all on function public.admin_golden_add(bigint, boolean, numeric, integer, boolean) from public, anon;
grant execute on function public.admin_golden_add(bigint, boolean, numeric, integer, boolean) to authenticated;

create or replace function public.admin_golden_list() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return coalesce((select jsonb_agg(jsonb_build_object('id', g.id, 'provider', g.provider, 'target_app_version', g.target_app_version,
                'nodes', g.nodes, 'offer', g.expect_offer, 'price', g.expect_price, 'minutes', g.expect_minutes, 'trip', g.expect_trip)
                order by g.id)
            from (select * from private.golden_samples order by id desc limit 500) g), '[]'::jsonb);
end $$;
revoke all on function public.admin_golden_list() from public, anon;
grant execute on function public.admin_golden_list() to authenticated;

create or replace function public.admin_golden_remove(p_id bigint) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    delete from private.golden_samples where id = p_id;
    if not found then return jsonb_build_object('ok', false, 'error', 'not_found'); end if;
    insert into public.audit_log (actor, action, target, detail) values (auth.uid(), 'golden_remove', p_id::text, '{}'::jsonb);
    return jsonb_build_object('ok', true);
end $$;
revoke all on function public.admin_golden_remove(bigint) from public, anon;
grant execute on function public.admin_golden_remove(bigint) to authenticated;
