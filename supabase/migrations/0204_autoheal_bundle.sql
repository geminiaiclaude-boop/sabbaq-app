-- Gemini 279 #138: one call gives a repair everything it reads, so the repair skill needs no dashboard token, page script
-- or clipboard: the broken version's latest screen samples (no notification lines), the previous working version's for
-- the «does not apply» check, and the active policy's body the profile is tried on. Read by the database owner only (the
-- repair runs it through the project's SQL access, scripts/engine_repair/repair_tool.py writes the files).
create or replace function private.autoheal_bundle(p_provider text, p_version text, p_previous text default null) returns jsonb
language sql stable security definer set search_path = pg_catalog, public as $$
    select jsonb_build_object(
        'provider', p_provider, 'version', p_version,
        'samples', coalesce((select jsonb_agg(jsonb_build_object('id', s.id::text, 'received_at', s.received_at::text, 'provider', s.provider,
                'target_app_version', s.target_app_version, 'reason', s.reason, 'nodes', s.nodes) order by s.received_at desc)
            from (select * from public.screen_samples
                  where provider = p_provider and target_app_version = p_version and reason not like 'notif\_%'
                  order by received_at desc limit 40) s), '[]'::jsonb),
        'previous', coalesce((select jsonb_agg(jsonb_build_object('id', s.id::text, 'provider', s.provider,
                'target_app_version', s.target_app_version, 'reason', s.reason, 'nodes', s.nodes))
            from (select * from public.screen_samples
                  where provider = p_provider and p_previous is not null and target_app_version = p_previous and reason not like 'notif\_%'
                  order by received_at desc limit 10) s), '[]'::jsonb),
        'active', (select body from public.engine_policies where status = 'active' limit 1))
$$;
revoke all on function private.autoheal_bundle(text, text, text) from public, anon, authenticated;
