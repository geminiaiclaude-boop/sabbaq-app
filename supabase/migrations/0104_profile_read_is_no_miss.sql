-- 0104: a card the live screen profile read is no reading miss (owner 2026-11-19: «حلل وعالج الاسباب», the statistics
-- showed reading 72-79% and the guard was watching v5 on the same numbers).
--
-- On the published builds (up to 2.0.4-20261114.2044) a live offer profile runs the built-in reader first, and that
-- reader reports its miss before the profile's offer replaces it (RideApps, fixed in the code since). So every frame of
-- Jeeny 24.1.0's «يبعُد دقائق» card that the v5 profile read also arrived as OFFER_NOT_PARSED no_minutes: one phone sent
-- 49 in 50 minutes while all its 11 offers were decided and none was accepted by hand. Each reading statistic, the
-- policy guard (v5 read 89% against 97% for v2 on these rows) and the self-repair counted them as unread offers.
--
-- Such a row is kept as FRAME_INCOMPLETE «no_minutes.profile_read» (an incomplete frame of the built-in reader, which no
-- reading statistic counts) when all of these hold: Jeeny, a published build up to 2044, the reader's own flags of that
-- card (fare, strong accept, no minutes number, not a trip), and the same phone reported a live profile read under the
-- same policy within two days. The flags are written by the phone's reader, so a genuine miss of another screen never
-- matches; a phone whose profile never applied (v3, v4) has no live profile reads and keeps its misses.

create or replace function private.profile_read_miss(p_stage text, p_reason text, p_provider text, p_detail text, p_app_version text)
returns boolean language sql immutable set search_path = pg_catalog, public as $$
    select p_stage = 'OFFER_NOT_PARSED' and p_reason = 'no_minutes' and p_provider = 'jeeny'
       and coalesce(p_detail, '') ~ '(^|,)p=1(,|$)' and p_detail ~ '(^|,)m=0(,|$)' and p_detail ~ '(^|,)a=1(,|$)'
       and p_detail ~ '(^|,)as=1(,|$)' and p_detail ~ '(^|,)t=0(,|$)'
       and coalesce(private.app_code_of(p_app_version) <= private.app_code_of('2.0.4-20261114.2044'), false)
$$;
revoke all on function private.profile_read_miss(text, text, text, text, text) from public, anon, authenticated;

-- A miss arriving after the phone's live profile reads.
create or replace function private.telemetry_profile_read_miss() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.ingested_by is not null and new.config_version like 'ep%'
       and private.profile_read_miss(new.stage, new.reason_code, new.provider, new.detail, new.app_version)
       and exists (select 1 from public.offer_telemetry_events e
                   where e.stage = 'ACCEPT_LEARNED' and e.occurred_at > now() - interval '2 days'
                     and e.ingested_by = new.ingested_by and e.config_version = new.config_version
                     and e.reason_code like 'pf:live:%') then
        new.stage := 'FRAME_INCOMPLETE';
        new.reason_code := 'no_minutes.profile_read';
    end if;
    return new;
end $$;
revoke all on function private.telemetry_profile_read_miss() from public, anon, authenticated;

-- The phone's live profile reads arriving after (or in the same upload as) its misses.
create or replace function private.telemetry_profile_read_backfill() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    update public.offer_telemetry_events e
    set stage = 'FRAME_INCOMPLETE', reason_code = 'no_minutes.profile_read'
    where e.stage = 'OFFER_NOT_PARSED' and e.reason_code = 'no_minutes'
      and e.occurred_at > now() - interval '2 days'
      and e.ingested_by = new.ingested_by and e.config_version = new.config_version
      and private.profile_read_miss(e.stage, e.reason_code, e.provider, e.detail, e.app_version);
    return null;
end $$;
revoke all on function private.telemetry_profile_read_backfill() from public, anon, authenticated;

drop trigger if exists offer_telemetry_profile_read_miss on public.offer_telemetry_events;
create trigger offer_telemetry_profile_read_miss before insert on public.offer_telemetry_events
    for each row when (new.stage = 'OFFER_NOT_PARSED' and new.reason_code = 'no_minutes')
    execute function private.telemetry_profile_read_miss();

drop trigger if exists offer_telemetry_profile_read_backfill on public.offer_telemetry_events;
create trigger offer_telemetry_profile_read_backfill after insert on public.offer_telemetry_events
    for each row when (new.stage = 'ACCEPT_LEARNED' and new.reason_code like 'pf:live:%' and new.ingested_by is not null)
    execute function private.telemetry_profile_read_backfill();

-- The rows already received under a policy whose live profile the same phone reported reading with.
update public.offer_telemetry_events e
set stage = 'FRAME_INCOMPLETE', reason_code = 'no_minutes.profile_read'
where e.stage = 'OFFER_NOT_PARSED' and e.reason_code = 'no_minutes' and e.occurred_at > now() - interval '2 days'
  and e.config_version like 'ep%'
  and private.profile_read_miss(e.stage, e.reason_code, e.provider, e.detail, e.app_version)
  and exists (select 1 from public.offer_telemetry_events p
              where p.stage = 'ACCEPT_LEARNED' and p.occurred_at > now() - interval '2 days'
                and p.ingested_by = e.ingested_by and p.config_version = e.config_version and p.reason_code like 'pf:live:%');
