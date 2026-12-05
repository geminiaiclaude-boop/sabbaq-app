-- Audit report 31-14: three more buttons a notification from the administration can carry: the live accept test, the
-- decision log («النشاط والتشخيص») and the zones. The three functions that check a notification keep their bodies; only
-- the list of allowed buttons grows, rewritten in place from the definitions as they stand (each must change once, or
-- this migration stops). Published phones that do not know a new button show the notification without it.
do $$
declare
    fn text;
    o oid;
    def text;
    changed integer;
    old_list constant text := $q$('open_account', 'open_setup', 'open_filters', 'update_app', 'open_support')$q$;
    new_list constant text := $q$('open_account', 'open_setup', 'open_filters', 'update_app', 'open_support', 'open_live_test', 'open_history', 'open_zones')$q$;
begin
    -- Every overload of each function holding the list (the published panel's older signature too).
    foreach fn in array array['private.segment_notification_error', 'public.admin_notify_segment', 'private.notification_validate'] loop
        changed := 0;
        for o in select p.oid from pg_proc p join pg_namespace n on n.oid = p.pronamespace
                  where n.nspname = split_part(fn, '.', 1) and p.proname = split_part(fn, '.', 2) loop
            def := pg_get_functiondef(o);
            if position(old_list in def) > 0 then
                execute replace(def, old_list, new_list);
                changed := changed + 1;
            end if;
        end loop;
        if changed = 0 then raise exception '0150: no button list found in %', fn; end if;
    end loop;
end $$;
