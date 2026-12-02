-- Gemini 279 #202 (audit 20 M-05): each top referrer carries its account id, so the panel opens the driver's page from
-- the list (the rows were plain text). Nothing else changes.

create or replace function public.admin_referral_settings(p_enabled boolean default null, p_reward_days integer default null,
                                                         p_claim_window_days integer default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_current jsonb; v_settings record;
begin
    if not public.is_admin() then raise exception 'not_admin' using errcode = '42501'; end if;
    if p_reward_days is not null and p_reward_days not between 1 and 90
        or p_claim_window_days is not null and p_claim_window_days not between 1 and 30 then
        raise exception 'invalid_setting' using errcode = '22023';
    end if;
    -- A read (every argument empty) reads: it wrote the row and stamped it changed on every opening (audit 20 H-01).
    if p_enabled is not null or p_reward_days is not null or p_claim_window_days is not null then
        v_current := coalesce((select value from public.app_config where key = 'referrals'), '{}'::jsonb);
        insert into public.app_config (key, value, updated_at)
        values ('referrals', v_current
            || jsonb_strip_nulls(jsonb_build_object('enabled', p_enabled, 'reward_days', p_reward_days, 'claim_window_days', p_claim_window_days)), now())
        on conflict (key) do update set value = excluded.value, updated_at = now();
    end if;
    select * into v_settings from private.referral_settings();
    return jsonb_build_object(
        'enabled', v_settings.enabled, 'reward_days', v_settings.reward_days, 'claim_window_days', v_settings.claim_window_days,
        'claims', (select count(*) from public.referral_claims),
        'rewarded', (select count(*) from public.referral_claims where status = 'rewarded'),
        'rejected', (select count(*) from public.referral_claims where status = 'rejected_fraud'),
        'top', coalesce((select jsonb_agg(t order by t.rewarded desc, t.invited desc) from (
            select d.id as id, d.full_name as name, d.referral_code as code,
                   count(*) as invited, count(*) filter (where c.status = 'rewarded') as rewarded
            from public.referral_claims c join public.drivers d on d.id = c.referrer_id
            group by d.id order by 4 desc, 3 desc limit 20) t), '[]'::jsonb));
end;
$$;
