-- 0139: audit report 16 (administration, telemetry, zones and scheduled jobs).
\set ON_ERROR_STOP on
reset role;

do $$
declare v_admin uuid := '13900000-0000-0000-0000-000000000001'; v_drv uuid := '13900000-0000-0000-0000-000000000002';
        r jsonb; n bigint;
begin
    insert into auth.users (id, email, raw_app_meta_data, raw_user_meta_data) values
        (v_admin, 'r16a@test.invalid', '{"provider":"google"}', '{}'), (v_drv, 'r16d@test.invalid', '{"provider":"google"}', '{}');
    insert into public.drivers (id, full_name) values (v_admin, 'R16 admin'), (v_drv, 'R16 driver');
    insert into public.admins (user_id) values (v_admin);
    perform set_config('request.jwt.claim.sub', v_admin::text, true);

    -- 3.3: publishing the lexicon keeps the learned accept ids.
    insert into public.app_config (key, value) values ('shared_lexicon', jsonb_build_object('version', 1, 'accept_ids', jsonb_build_array('btn_ok')))
    on conflict (key) do update set value = public.app_config.value || jsonb_build_object('accept_ids', jsonb_build_array('btn_ok'));
    perform public.admin_set_shared_lexicon(array['قبول'], '{}', '{}', '{}');
    if not ((select value from public.app_config where key = 'shared_lexicon') -> 'accept_ids' ? 'btn_ok') then
        raise exception 'EXPECTATION FAILED: publishing the lexicon dropped the accept ids';
    end if;

    -- 3.9: a settings read writes no audit row.
    select count(*) into n from public.audit_log where action like 'geocode_settings_%';
    perform public.admin_geocode_settings();
    if (select count(*) from public.audit_log where action like 'geocode_settings_%') <> n then
        raise exception 'EXPECTATION FAILED: reading the settings was audited';
    end if;

    -- 4.5: a long notice fits the table instead of failing the job.
    perform private.autoheal_notify(repeat('t', 150), repeat('b', 900), 'info');

    -- 4.6: an address of punctuation alone forgets nothing.
    if public.admin_geocode_forget('!!!') then raise exception 'EXPECTATION FAILED: punctuation forgot addresses'; end if;

    -- 8.6: a heartbeat keeps the driver's live row; the list reads it.
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
        reason_code, event_count, detail, ingested_by, received_at)
    values (gen_random_uuid(), now(), 'f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1', 'sabbaq', '2.0.9-x', 34, 'sabbaq', 'HEARTBEAT', 'ok', 1,
            'a11y=1,svc=1,act=1,dis=1', v_drv, now());
    if not exists (select 1 from private.driver_live where driver_id = v_drv) then raise exception 'EXPECTATION FAILED: no live row'; end if;
    if (select live from private.admin_driver_rows(v_drv)) is distinct from 'monitoring' then
        raise exception 'EXPECTATION FAILED: the live row is not read';
    end if;

    -- 3.5: the page's step is the driver page's step.
    if private.journey_step(v_drv) is distinct from private.journey_step_of(private.plan_state(null, null), 'a11y=1,svc=1,act=1,dis=1', null, true, false, false) then
        raise exception 'EXPECTATION FAILED: the two step readings differ';
    end if;

    -- 3.6: a row of a million of an unbounded stage is cut.
    insert into public.offer_telemetry_events (event_id, occurred_at, correlation_id, app_id, app_version, android_api, provider, stage,
        reason_code, event_count, ingested_by, received_at)
    values (gen_random_uuid(), now(), 'f2f2f2f2f2f2f2f2f2f2f2f2f2f2f2f2', 'sabbaq', '2.0.9-x', 34, 'jeeny', 'OFFER_NOT_PARSED', 'x', 1000000, v_drv, now());
    if (select max(event_count) from public.offer_telemetry_events where ingested_by = v_drv and stage = 'OFFER_NOT_PARSED') > 10000 then
        raise exception 'EXPECTATION FAILED: a million counted';
    end if;

    -- 8.2: the export pages; 8.7: the rules and the region report; 8.3 and 8.4 run.
    r := public.admin_export_audit_page(7, null, null, null, 2);
    if r -> 'rows' is null then raise exception 'EXPECTATION FAILED: audit export page'; end if;
    r := public.admin_export_drivers_page(null, null, 2);
    if r -> 'rows' is null then raise exception 'EXPECTATION FAILED: drivers export page'; end if;
    if private.notification_validate('driver', gen_random_uuid(), null, 'title', 'body text', 'info', null, null) is distinct from 'unknown_driver' then
        raise exception 'EXPECTATION FAILED: an unknown driver';
    end if;
    perform public.admin_region_report(7);
    perform public.admin_geocode_audit(5);
    perform private.purge_housekeeping();
    perform private.health_watch();

    reset role;
    delete from public.offer_telemetry_events where ingested_by = v_drv;
    delete from public.driver_notifications where driver_id in (v_admin, v_drv);
    delete from public.admins where user_id = v_admin;
    delete from public.drivers where id in (v_admin, v_drv);
    delete from auth.users where id in (v_admin, v_drv);
end $$;
