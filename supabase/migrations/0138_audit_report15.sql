-- Audit report 15 (payments, support and communications), 2026-11-27.


-- H-04: a driver deleted the files of messages already sent, the administration's reply attachments in their folder
-- among them: the conversation lost its evidence. A file a message names stays; an unsent draft's is the driver's.
create index if not exists support_messages_image_path_idx on public.support_messages (image_path) where image_path is not null;
create index if not exists support_messages_audio_path_idx on public.support_messages (audio_path) where audio_path is not null;
create or replace function public.support_file_in_use(p_name text) returns boolean
language sql stable security definer set search_path = pg_catalog, public as $$
    select exists (select 1 from public.support_messages m where m.image_path = p_name)
        or exists (select 1 from public.support_messages m where m.audio_path = p_name)
$$;
revoke all on function public.support_file_in_use(text) from public, anon;
grant execute on function public.support_file_in_use(text) to authenticated;
do $$
begin
    if to_regclass('storage.objects') is not null then
        drop policy if exists support_files_delete on storage.objects;
        create policy support_files_delete on storage.objects for delete to authenticated
            using (bucket_id = 'support' and (storage.foldername(name))[1] = auth.uid()::text
                   and public.account_may_delete_files() and not public.support_file_in_use(name));
    end if;
end $$;

-- M-06: the orphan sweep reads the two path indexes (an OR of both scanned every message).
create or replace function public.admin_support_orphans(p_limit integer default 200) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    if to_regclass('storage.objects') is null then return '[]'::jsonb; end if;
    return coalesce((select jsonb_agg(f.name) from (
        select o.name from storage.objects o
        where o.bucket_id = 'support' and o.created_at < now() - interval '1 day'
          and not public.support_file_in_use(o.name)
        order by o.created_at
        limit least(greatest(coalesce(p_limit, 200), 1), 500)) f), '[]'::jsonb);
end $$;
revoke all on function public.admin_support_orphans(integer) from public, anon;
grant execute on function public.admin_support_orphans(integer) to authenticated;

-- H-05: a group notification skipped only «banned»; a refused or block-matched account got it too.
create or replace function private.segment_drivers(p_segment text) returns setof uuid
language sql stable security definer set search_path = pg_catalog, public as $$
    select r.id from private.admin_driver_rows() r
    where case p_segment
        when 'trial' then r.plan = 'trial'
        when 'subscribed' then r.plan = 'subscribed'
        when 'expired' then r.plan = 'expired'
        when 'none' then r.plan = 'none'
        when 'expiring' then r.plan in ('subscribed', 'trial')
            and greatest(coalesce(r.pro_until, '-infinity'), coalesce(r.trial_until, '-infinity')) <= now() + interval '3 days'
        when 'monitoring' then r.live = 'monitoring'
        when 'offline' then r.live in ('offline', 'never')
        else false end
      and r.status not in ('banned', 'rejected') and not private.account_blocked(r.id)
$$;
revoke all on function private.segment_drivers(text) from public, anon, authenticated;

-- H-05: an account refused through a shared digest kept its push tokens (only a ban dropped them, 0136).
create or replace function private.block_collateral_drops_push() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    delete from public.push_tokens where driver_id = new.account_id;
    return new;
end $$;
revoke all on function private.block_collateral_drops_push() from public, anon, authenticated;
drop trigger if exists block_collateral_drops_push on private.block_collateral;
create trigger block_collateral_drops_push after insert on private.block_collateral
    for each row execute function private.block_collateral_drops_push();

-- H-07: an approval and a block at the same moment: the approval read the block before holding the driver.
create or replace function public.admin_review_payment(p_id bigint, p_approve boolean, p_note text default null) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r public.payment_requests; v_until timestamptz; v_note text := nullif(btrim(coalesce(p_note, '')), '');
begin
    perform public.require_admin();
    if p_approve is null or (v_note is not null and char_length(v_note) > 200) then
        raise exception 'bad_review' using errcode = '22023';
    end if;
    select * into r from public.payment_requests where id = p_id for update;
    if not found then raise exception 'no_request' using errcode = '22023'; end if;
    if r.status <> 'pending' then return jsonb_build_object('ok', false, 'error', 'already_' || r.status); end if;
    -- A limited administrator does not approve their own transfer (the same rule as admin_grant_days).
    if p_approve and r.driver_id = auth.uid() and coalesce(public.admin_role(), 'full') <> 'full' then
        raise exception 'self_grant' using errcode = '22023';
    end if;
    -- The driver's row is held before the block is read: a block written at the same moment waits or is seen.
    perform 1 from public.drivers where id = r.driver_id for update;
    if p_approve and (private.account_blocked(r.driver_id)
                      or exists (select 1 from public.drivers d where d.id = r.driver_id and d.status = 'rejected')) then
        return jsonb_build_object('ok', false, 'error', 'driver_blocked');
    end if;
    update public.payment_requests set status = case when p_approve then 'approved' else 'rejected' end,
        admin_note = v_note, reviewed_at = now(), reviewed_by = auth.uid() where id = p_id;
    if p_approve then
        update public.drivers
        set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(months => r.months),
            status = case when status in ('rejected', 'banned') then status else 'active' end
        where id = r.driver_id
        returning pro_until into v_until;
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تمت الموافقة على طلبك ✅',
            'تم تفعيل اشتراكك لمدة ' || r.months || ' شهر حتى ' || to_char(v_until at time zone 'Asia/Riyadh', 'YYYY-MM-DD')
                || '. Your subscription is active.',
            'success', 'open_account', auth.uid());
    else
        insert into public.driver_notifications (driver_id, title, body, kind, action, created_by)
        values (r.driver_id, 'تم رفض طلبك',
            coalesce(v_note, 'تم رفض طلبك من قبل الإدارة. يمكنك التواصل مع الدعم للمساعدة.') || ' Your request was not accepted.',
            'warning', 'open_account', auth.uid());
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), case when p_approve then 'payment_approved' else 'payment_rejected' end, r.driver_id::text,
        jsonb_build_object('request', r.id, 'months', r.months, 'amount_minor', r.amount_minor, 'currency', r.currency));
    return jsonb_build_object('ok', true, 'pro_until', v_until);
end $$;
revoke all on function public.admin_review_payment(bigint, boolean, text) from public, anon;
grant execute on function public.admin_review_payment(bigint, boolean, text) to authenticated;

-- H-08: an approved transfer's number was free again once its account was deleted (the request goes with it), so a
-- deleted-and-recreated account paid twice with one transfer. Its digest stays.
create table if not exists private.used_transfer_references (
    ref_hash    text primary key check (ref_hash ~ '^[0-9a-f]{64}$'),
    recorded_at timestamptz not null default now()
);
alter table private.used_transfer_references enable row level security;
revoke all on private.used_transfer_references from public, anon, authenticated;
create or replace function private.transfer_ref_hash(p_ref text) returns text
language sql immutable set search_path = pg_catalog as $$
    select encode(sha256(convert_to('transfer:' || upper(p_ref), 'UTF8')), 'hex')
$$;
revoke all on function private.transfer_ref_hash(text) from public, anon, authenticated;
create or replace function private.payment_approved_keeps_reference() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
begin
    if new.status = 'approved' and old.status is distinct from 'approved' then
        insert into private.used_transfer_references (ref_hash) values (private.transfer_ref_hash(new.transfer_reference))
        on conflict do nothing;
    end if;
    return new;
end $$;
revoke all on function private.payment_approved_keeps_reference() from public, anon, authenticated;
drop trigger if exists payment_approved_keeps_reference on public.payment_requests;
create trigger payment_approved_keeps_reference after update of status on public.payment_requests
    for each row execute function private.payment_approved_keeps_reference();
insert into private.used_transfer_references (ref_hash)
select private.transfer_ref_hash(transfer_reference) from public.payment_requests where status = 'approved'
on conflict do nothing;

-- M-03: the same number written two ways (05… and +9665…) was two people at a referral claim.
create or replace function private.referral_same_person(p_a uuid, p_b uuid) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select case
        when exists (select 1 from public.drivers a, public.drivers b
                     where a.id = p_a and b.id = p_b and a.phone is not null
                       and coalesce(private.phone_e164(a.phone), a.phone) = coalesce(private.phone_e164(b.phone), b.phone)) then 'same_phone'
        when exists (select 1 from public.drivers a, public.drivers b
                     where a.id = p_a and b.id = p_b and a.device_id is not null and a.device_id = b.device_id) then 'same_device'
        when exists (select 1 from public.trial_device_claims ca join public.trial_device_claims cb
                         on ca.reported_device_id = cb.reported_device_id
                     where ca.account_id = p_a and cb.account_id = p_b) then 'same_device'
        when exists (select 1 from public.trial_device_claims c join public.drivers d on d.id = p_b
                     where c.account_id = p_a and c.reported_device_id = d.device_id) then 'same_device'
        when exists (select 1 from public.trial_device_claims c join public.drivers d on d.id = p_a
                     where c.account_id = p_b and c.reported_device_id = d.device_id) then 'same_device'
        when exists (select 1 from private.account_fingerprint_history a join private.account_fingerprint_history b on a.fingerprint = b.fingerprint
                     where a.account_id = p_a and b.account_id = p_b) then 'same_device'
        else null end
$$;
revoke all on function private.referral_same_person(uuid, uuid) from public, anon, authenticated;

-- M-02: a button link with a user part (https://sabbaq.app@evil.com) or a hidden control or direction mark passed;
-- the host is letters, digits, dots and dashes only, as the phone requires (A4-20).
create or replace function private.announcement_errors(p_title text, p_body text, p_icon text, p_buttons jsonb, p_audience text) returns text
language plpgsql immutable set search_path = pg_catalog as $$
declare b jsonb; v_label text; v_url text;
begin
    if char_length(btrim(coalesce(p_title, ''))) not between 1 and 80 then return 'bad_title'; end if;
    if char_length(coalesce(p_body, '')) > 800 then return 'bad_body'; end if;
    if coalesce(p_icon, '') not in ('campaign', 'celebration', 'gift', 'star', 'info', 'warning', 'update', 'discount') then return 'bad_icon'; end if;
    if coalesce(p_audience, '') not in ('all', 'trial', 'subscribed', 'expired', 'none') then return 'bad_audience'; end if;
    if jsonb_typeof(coalesce(p_buttons, '[]'::jsonb)) <> 'array' or jsonb_array_length(coalesce(p_buttons, '[]'::jsonb)) > 3 then return 'bad_buttons'; end if;
    for b in select * from jsonb_array_elements(coalesce(p_buttons, '[]'::jsonb)) loop
        if jsonb_typeof(b) <> 'object' then return 'bad_buttons'; end if;
        v_label := btrim(coalesce(b ->> 'label', ''));
        v_url := btrim(coalesce(b ->> 'url', ''));
        if char_length(v_label) not between 1 and 30 then return 'bad_button_label'; end if;
        if not (v_url in ('app:account', 'app:support', 'app:referrals', 'app:zones', 'app:settings')
                or (char_length(v_url) <= 300 and v_url ~ '^https://[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+(:[0-9]{1,5})?(/[^\s]*)?$'
                    and v_url !~ '[[:cntrl:]\u200B-\u200F\u202A-\u202E\u2066-\u2069]')) then return 'bad_button_url'; end if;
    end loop;
    return null;
end $$;
revoke all on function private.announcement_errors(text, text, text, jsonb, text) from public, anon, authenticated;

-- M-05: the old publishing signature stayed callable (no start time), and a scheduled one wrote two audit rows.
revoke all on function public.admin_publish_announcement(text, text, text, jsonb, text, integer) from public, anon, authenticated;

create or replace function public.admin_publish_announcement(p_title text, p_body text, p_icon text, p_buttons jsonb,
    p_audience text, p_days integer, p_starts_at timestamptz) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_result jsonb; v_id bigint;
begin
    perform public.require_admin();
    if p_starts_at is not null and (p_starts_at < now() + interval '1 minute' or p_starts_at > now() + interval '90 days') then
        return jsonb_build_object('ok', false, 'error', 'bad_send_at');
    end if;
    v_result := public.admin_publish_announcement(p_title, p_body, p_icon, p_buttons, p_audience, p_days);
    if p_starts_at is null or not coalesce((v_result ->> 'ok')::boolean, false) then return v_result; end if;
    v_id := (v_result ->> 'id')::bigint;
    update public.announcements
    set starts_at = p_starts_at, ends_at = case when p_days is null then null else p_starts_at + make_interval(days => p_days) end
    where id = v_id;
    -- One row: the start time joins the publishing row the call just wrote.
    update public.audit_log set detail = coalesce(detail, '{}'::jsonb) || jsonb_build_object('starts_at', p_starts_at)
    where id = (select max(id) from public.audit_log where action = 'announcement_publish' and target = v_id::text);
    return v_result || jsonb_build_object('starts_at', p_starts_at);
end $$;
revoke all on function public.admin_publish_announcement(text, text, text, jsonb, text, integer, timestamptz) from public, anon;
grant execute on function public.admin_publish_announcement(text, text, text, jsonb, text, integer, timestamptz) to authenticated;

-- M-08: scheduling a group notification checked it by writing one row per driver and rolling back; the checks are
-- read now, with no write. A single driver's or everyone's is one row, still checked by the send itself.
create or replace function private.segment_notification_error(p_segment text, p_title text, p_body text, p_kind text, p_action text,
                                                              p_days integer) returns text
language sql stable security definer set search_path = pg_catalog, public as $$
    select case
        when p_segment not in ('trial', 'subscribed', 'expired', 'none', 'expiring', 'monitoring', 'offline') then 'bad_segment'
        when char_length(btrim(coalesce(p_title, ''))) not between 2 and 80 or char_length(btrim(coalesce(p_body, ''))) not between 2 and 500 then 'invalid_notification'
        when coalesce(p_kind, 'info') not in ('info', 'warning', 'success', 'account', 'update')
             or (p_action is not null and p_action not in ('open_account', 'open_setup', 'open_filters', 'update_app', 'open_support')) then 'bad_kind'
        when (select count(*) from private.segment_drivers(p_segment)) > 10000 then 'invalid_notification'
    end
$$;
revoke all on function private.segment_notification_error(text, text, text, text, text, integer) from public, anon, authenticated;

create or replace function public.admin_schedule_notification(p_target text, p_driver uuid, p_segment text, p_title text, p_body text,
                                                             p_kind text, p_action text, p_days integer, p_send_at timestamptz) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_check jsonb; v_error text; v_id bigint;
begin
    perform public.require_admin();
    if p_target is null or p_target not in ('all', 'driver', 'segment')
       or (p_target = 'driver') <> (p_driver is not null) or (p_target = 'segment') <> (p_segment is not null) then
        raise exception 'bad_target' using errcode = '22023';
    end if;
    if p_days is not null and p_days not between 1 and 365 then raise exception 'bad_days' using errcode = '22023'; end if;
    if p_send_at is null or p_send_at < now() + interval '1 minute' or p_send_at > now() + interval '90 days' then
        raise exception 'bad_send_at' using errcode = '22023';
    end if;
    -- A group: its rules read with no write (audit 15 M-08). A driver or everyone: one row sent inside a block that is
    -- rolled back, the answer kept.
    if p_target = 'segment' then
        v_error := private.segment_notification_error(p_segment, p_title, p_body, p_kind, p_action, p_days);
        if v_error is not null then raise exception using message = v_error, errcode = '22023'; end if;
    else
    begin
        v_check := private.notification_send_now(p_target, p_driver, p_segment, p_title, p_body, p_kind, p_action, p_days);
        raise exception 'sabbaq_dry_run';
    exception when others then
        if sqlerrm <> 'sabbaq_dry_run' then v_error := sqlerrm; end if;
    end;
    end if;
    -- The refusal the sender gave (unknown_driver, invalid_notification…), as it would give it at the time.
    if v_error is not null then raise exception using message = v_error, errcode = '22023'; end if;
    insert into private.scheduled_notifications (target, driver_id, segment, title, body, kind, action, days, send_at, created_by)
    values (p_target, p_driver, p_segment, btrim(p_title), btrim(p_body), coalesce(p_kind, 'info'), p_action, p_days, p_send_at, auth.uid())
    returning id into v_id;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'notification_schedule', coalesce(p_driver::text, p_segment, 'all'),
            jsonb_build_object('id', v_id, 'send_at', p_send_at, 'title', btrim(p_title)));
    return jsonb_build_object('ok', true, 'id', v_id, 'send_at', p_send_at);
end $$;
revoke all on function public.admin_schedule_notification(text, uuid, text, text, text, text, text, integer, timestamptz) from public, anon;
grant execute on function public.admin_schedule_notification(text, uuid, text, text, text, text, text, integer, timestamptz) to authenticated;

-- M-08: a failed group send counted as sent.
create or replace function private.send_scheduled_notifications() returns integer
language plpgsql security definer set search_path = pg_catalog, public as $$
declare r record; v_result jsonb; v_sent integer := 0;
begin
    for r in select * from private.scheduled_notifications where status = 'pending' and send_at <= now()
             order by send_at, id limit 20 for update skip locked loop
        begin
            if r.created_by is null then raise exception 'not_admin'; end if;
            perform set_config('request.jwt.claim.sub', r.created_by::text, true);
            v_result := private.notification_send_now(r.target, r.driver_id, r.segment, r.title, r.body, r.kind, r.action, r.days);
            update private.scheduled_notifications
            set status = case when r.target = 'segment' and not coalesce((v_result ->> 'ok')::boolean, false) then 'failed' else 'sent' end,
                result = v_result, done_at = now()
            where id = r.id;
            if r.target <> 'segment' or coalesce((v_result ->> 'ok')::boolean, false) then v_sent := v_sent + 1; end if;
        exception when others then
            update private.scheduled_notifications set status = 'failed', result = jsonb_build_object('error', sqlerrm), done_at = now()
            where id = r.id;
        end;
    end loop;
    perform set_config('request.jwt.claim.sub', '', true);
    return v_sent;
end $$;
revoke all on function private.send_scheduled_notifications() from public, anon, authenticated;

-- F-02: two messages at the same instant across the page edge hid the older ones («no more»).
create or replace function public.admin_support_older(p_driver uuid, p_before timestamptz, p_limit integer) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_limit integer := least(greatest(coalesce(p_limit, 200), 1), 200); v_rows jsonb; v_oldest timestamptz; v_oldest_id uuid;
begin
    perform public.require_admin();
    if p_driver is null or p_before is null then raise exception 'invalid_id' using errcode = '22023'; end if;
    select coalesce(jsonb_agg(jsonb_build_object('id', m.id, 'client_id', m.client_id, 'sender', m.sender,
                                                 'body', m.body, 'created_at', m.created_at, 'image_path', m.image_path,
                                                 'audio_path', m.audio_path, 'audio_ms', m.audio_ms,
                                                 'driver_reaction', m.driver_reaction, 'admin_reaction', m.admin_reaction,
                                                 'auto', m.auto) order by m.created_at, m.id), '[]'::jsonb),
           min(m.created_at), (array_agg(m.id order by m.created_at, m.id))[1]
    into v_rows, v_oldest, v_oldest_id
    from (select * from public.support_messages
          where driver_id = p_driver and created_at < p_before + interval '1 millisecond'
          order by created_at desc, id desc limit v_limit) m;
    return jsonb_build_object('messages', v_rows,
        'more', v_oldest is not null and exists (select 1 from public.support_messages
                                                  where driver_id = p_driver and (created_at, id) < (v_oldest, v_oldest_id)));
end $$;
revoke all on function public.admin_support_older(uuid, timestamptz, integer) from public, anon;
grant execute on function public.admin_support_older(uuid, timestamptz, integer) to authenticated;

-- F-03: the activation-code failures and the scheduled notifications grew without end.
create or replace function private.tries_trim() returns void
language sql security definer set search_path = pg_catalog, public as $$
    delete from private.password_change_tries where at < now() - interval '1 hour';
    delete from private.referral_claim_failures where at < now() - interval '1 hour';
    delete from private.payment_reference_misses where at < now() - interval '1 day';
    delete from public.redeem_failures where at < now() - interval '1 day';
    delete from private.scheduled_notifications where status <> 'pending' and coalesce(done_at, send_at) < now() - interval '90 days';
$$;
revoke all on function private.tries_trim() from public, anon, authenticated;

-- F-04: a word in a number field answered a raw error; a month price whose 24 months passed the request limit
-- failed every long plan.
create or replace function public.admin_set_payment_settings(p_country text, p jsonb) returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_iban text;
begin
    perform public.require_admin();
    if p_country not in ('SA', 'JO') or p is null or jsonb_typeof(p) <> 'object' then
        raise exception 'bad_settings' using errcode = '22023';
    end if;
    if p ? 'promo_days' and jsonb_typeof(p -> 'promo_days') <> 'null'
       and (coalesce(p ->> 'promo_days', '') !~ '^[0-9]{1,3}$' or (p ->> 'promo_days')::integer not between 1 and 365) then
        raise exception 'bad_promo_days' using errcode = '22023';
    end if;
    -- Every number field is a whole number before it is read (a word answered a raw cast error), and the longest plan
    -- fits the request's amount limit (24 months of the month price, 120 000 000).
    if exists (select 1 from jsonb_each(p) e
               where e.key in ('price_month', 'price_quarter', 'price_year', 'discount_month', 'discount_quarter', 'discount_year', 'promo_pct')
                 and jsonb_typeof(e.value) <> 'null' and coalesce(e.value #>> '{}', '') !~ '^[0-9]{1,9}$')
       or (p ? 'enabled' and jsonb_typeof(p -> 'enabled') not in ('boolean', 'null'))
       or (p ? 'promo_ends_at' and jsonb_typeof(p -> 'promo_ends_at') = 'string'
           and (p ->> 'promo_ends_at') !~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}') then
        raise exception 'bad_settings' using errcode = '22023';
    end if;
    if coalesce((p ->> 'price_month')::bigint, (select price_month from public.payment_settings where country = p_country), 0) * 24 > 120000000 then
        raise exception 'bad_settings' using errcode = '22023';
    end if;
    v_iban := case when p ? 'iban' then nullif(upper(regexp_replace(p ->> 'iban', '[[:space:]]', '', 'g')), '') end;
    if v_iban is not null and not private.iban_ok(v_iban) then
        raise exception 'bad_iban' using errcode = '22023';
    end if;
    update public.payment_settings set
        enabled          = coalesce((p ->> 'enabled')::boolean, enabled),
        price_month      = coalesce((p ->> 'price_month')::integer, price_month),
        price_quarter    = case when p ? 'price_quarter' then (p ->> 'price_quarter')::integer else price_quarter end,
        price_year       = case when p ? 'price_year' then (p ->> 'price_year')::integer else price_year end,
        discount_month   = coalesce((p ->> 'discount_month')::smallint, discount_month),
        discount_quarter = coalesce((p ->> 'discount_quarter')::smallint, discount_quarter),
        discount_year    = coalesce((p ->> 'discount_year')::smallint, discount_year),
        promo_pct        = coalesce((p ->> 'promo_pct')::smallint, promo_pct),
        promo_ends_at    = case
                               when p ? 'promo_days' then case when jsonb_typeof(p -> 'promo_days') = 'null' then null
                                                               else now() + make_interval(days => (p ->> 'promo_days')::integer) end
                               when p ? 'promo_ends_at' then (p ->> 'promo_ends_at')::timestamptz
                               else promo_ends_at end,
        promo_message    = case when p ? 'promo_message' then nullif(btrim(p ->> 'promo_message'), '') else promo_message end,
        iban             = case when p ? 'iban' then v_iban else iban end,
        cliq             = case when p ? 'cliq' then nullif(btrim(p ->> 'cliq'), '') else cliq end,
        account_name     = case when p ? 'account_name' then nullif(btrim(p ->> 'account_name'), '') else account_name end,
        bank_name        = case when p ? 'bank_name' then nullif(btrim(p ->> 'bank_name'), '') else bank_name end,
        note             = case when p ? 'note' then nullif(btrim(p ->> 'note'), '') else note end,
        whatsapp         = case when p ? 'whatsapp' then nullif(regexp_replace(p ->> 'whatsapp', '[^0-9]', '', 'g'), '') else whatsapp end,
        updated_at       = now()
    where country = p_country;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'set_payment_settings', p_country, p - 'iban' - 'cliq');
    return private.payment_settings();
end $$;
revoke all on function public.admin_set_payment_settings(text, jsonb) from public, anon;
grant execute on function public.admin_set_payment_settings(text, jsonb) to authenticated;

-- F-04 and F-05: a community link held hidden control or direction marks; the helper has a fixed search path.
create or replace function private.social_link_ok(p_kind text, p_url text) returns boolean
language sql immutable set search_path = pg_catalog as $$
    select p_url is not null and char_length(p_url) <= 300 and p_url !~ '\s'
        and p_url !~ '[[:cntrl:]\u200B-\u200F\u202A-\u202E\u2066-\u2069]' and p_url ~ ('^https://' || case p_kind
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
revoke all on function private.social_link_ok(text, text) from public, anon, authenticated;

-- F-04: a Jordanian local number (07…) is the administration's WhatsApp too.
create or replace function public.admin_set_whatsapp(p_number text) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
    v_number text;
begin
    perform public.require_admin();
    if p_number is not null and octet_length(p_number) > 64 then
        raise exception 'bad_whatsapp_number' using errcode = '22023';
    end if;
    -- Accept what an admin naturally types (+966 5x xxx xxxx, 05xxxxxxxx) and store wa.me digits.
    v_number := regexp_replace(coalesce(p_number, ''), '[[:space:]()+-]', '', 'g');
    if v_number ~ '^05[0-9]{8}$' then
        v_number := '966' || substr(v_number, 2);
    elsif v_number ~ '^07[789][0-9]{7}$' then
        v_number := '962' || substr(v_number, 2);
    elsif v_number ~ '^00[1-9]' then
        v_number := substr(v_number, 3);
    end if;
    v_number := nullif(v_number, '');
    if v_number is not null and v_number !~ '^[1-9][0-9]{7,14}$' then
        raise exception 'bad_whatsapp_number' using errcode = '22023';
    end if;

    update public.commercial_policy set admin_whatsapp = v_number, updated_at = now() where singleton;
    if not found then
        raise exception 'commercial_policy_missing' using errcode = '55000';
    end if;
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'set_admin_whatsapp', 'singleton', jsonb_build_object('set', v_number is not null));
    return jsonb_build_object('ok', true, 'admin_whatsapp', v_number);
end;
$$;
revoke all on function public.admin_set_whatsapp(text) from public, anon;
grant execute on function public.admin_set_whatsapp(text) to authenticated;

-- F-04: a claim met at the first payment with referrals paused or the inviter refused stayed waiting for ever.
create or replace function private.referral_first_payment() returns trigger
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_settings record;
    v_claim public.referral_claims;
    v_referrer public.drivers;
    v_same text;
begin
    if coalesce(current_setting('sabbaq.referral_reward', true), '') = 'on' then return new; end if;
    if coalesce(current_setting('sabbaq.pro_source', true), '') = 'renew' then return new; end if;
    if new.pro_until is null or new.pro_until <= greatest(now(), coalesce(old.pro_until, '-infinity'::timestamptz)) then return new; end if;
    if old.has_ever_paid then return new; end if;
    new.has_ever_paid := true;
    if new.referred_by is null then return new; end if;

    select * into v_claim from public.referral_claims where referred_id = new.id for update;
    if not found or v_claim.status <> 'awaiting_first_payment' then return new; end if;
    select * into v_settings from private.referral_settings();
    -- Paused referrals or a refused inviter close the claim (it waited for a first payment that has now come).
    if not v_settings.enabled then
        update public.referral_claims set status = 'rejected_fraud', rejection_reason = 'paused_at_payment' where referred_id = new.id;
        return new;
    end if;
    select * into v_referrer from public.drivers where id = new.referred_by for update;
    if not found or v_referrer.status in ('banned', 'rejected') or private.account_blocked(v_referrer.id) then
        update public.referral_claims set status = 'rejected_fraud', rejection_reason = 'referrer_refused' where referred_id = new.id;
        return new;
    end if;
    v_same := case
        when new.phone is not null and coalesce(private.phone_e164(new.phone), new.phone) = coalesce(private.phone_e164(v_referrer.phone), v_referrer.phone) then 'same_phone'
        when new.device_id is not null and new.device_id = v_referrer.device_id then 'same_device'
        else private.referral_same_person(new.id, v_referrer.id) end;
    if v_same is not null then
        update public.referral_claims set status = 'rejected_fraud', rejection_reason = v_same || '_at_payment'
        where referred_id = new.id;
        insert into public.audit_log (actor, action, target, detail)
        values (new.id, 'referral_rejected', v_referrer.id::text, jsonb_build_object('reason', v_same));
        return new;
    end if;

    perform set_config('sabbaq.referral_reward', 'on', true);
    update public.drivers
    set pro_until = greatest(now(), coalesce(pro_until, now()), coalesce(trial_until, now())) + make_interval(days => v_settings.reward_days),
        referral_days_earned = referral_days_earned + v_settings.reward_days,
        status = case when status = 'pending' then 'active'::public.driver_status else status end
    where id = v_referrer.id;
    perform set_config('sabbaq.referral_reward', 'off', true);

    update public.referral_claims set status = 'rewarded', reward_days = v_settings.reward_days, rewarded_at = now()
    where referred_id = new.id;
    insert into public.driver_notifications (driver_id, title, body, kind, action)
    values (v_referrer.id, 'حصلت على أيام مجانية 🎁',
            format('اشترك زميلك %s لأول مرة، فأُضيفت %s أيام مجانية إلى اشتراكك.', new.full_name, v_settings.reward_days),
            'success', 'open_account');
    insert into public.audit_log (actor, action, target, detail)
    values (new.id, 'referral_rewarded', v_referrer.id::text, jsonb_build_object('days', v_settings.reward_days));
    return new;
end;
$$;
revoke all on function private.referral_first_payment() from public, anon, authenticated;

-- F-04: revoking a revoked code succeeded again and was audited twice.
create or replace function public.admin_revoke_code(p_code text) returns void
language plpgsql security definer set search_path = pg_catalog, public as $$
declare
    v_code text;
begin
    perform public.require_admin();
    if p_code is null or octet_length(p_code) > 128 then
        raise exception 'bad_code' using errcode = '22023';
    end if;
    v_code := upper(regexp_replace(p_code, '[[:space:]-]', '', 'g'));
    if v_code !~ '^[0-9A-HJKMNP-TV-Z]{16}$' then
        raise exception 'bad_code' using errcode = '22023';
    end if;
    v_code := substr(v_code, 1, 4) || '-' || substr(v_code, 5, 4) || '-'
           || substr(v_code, 9, 4) || '-' || substr(v_code, 13, 4);
    update public.activation_codes set revoked = true where code = v_code and redeemed_by is null and redeemed_at is null and not revoked;
    if not found then
        raise exception 'code_not_revocable' using errcode = '22023';
    end if;
    insert into public.audit_log (actor, action, target) values (auth.uid(), 'revoke_code', v_code);
end $$;
revoke all on function public.admin_revoke_code(text) from public, anon;
grant execute on function public.admin_revoke_code(text) to authenticated;

-- F-04: «available» means the same in every line of the code statistics.
create or replace function public.admin_code_stats() returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
begin
    perform public.require_admin();
    return jsonb_build_object(
        'total', (select count(*) from public.activation_codes),
        'available', (select count(*) from public.activation_codes where redeemed_by is null and redeemed_at is null and not revoked),
        'redeemed', (select count(*) from public.activation_codes where redeemed_at is not null),
        'revoked', (select count(*) from public.activation_codes where revoked),
        'redeemed_7d', (select count(*) from public.activation_codes where redeemed_at >= now() - interval '7 days'),
        'redeemed_30d', (select count(*) from public.activation_codes where redeemed_at >= now() - interval '30 days'),
        'by_days', coalesce((select jsonb_agg(jsonb_build_object('days', days, 'total', total, 'available', available) order by days)
                             from (select days, count(*) total,
                                          count(*) filter (where redeemed_by is null and redeemed_at is null and not revoked) available
                                   from public.activation_codes group by days) x), '[]'::jsonb),
        'by_batch', coalesce((select jsonb_agg(jsonb_build_object('batch', batch, 'total', total, 'redeemed', redeemed, 'available', available, 'created_at', created)
                                               order by created desc)
                              from (select coalesce(batch, '') batch, count(*) total,
                                           count(*) filter (where redeemed_at is not null) redeemed,
                                           count(*) filter (where redeemed_by is null and redeemed_at is null and not revoked) available,
                                           max(created_at) created
                                    from public.activation_codes group by coalesce(batch, '')
                                    order by max(created_at) desc limit 20) b), '[]'::jsonb));
end $$;
revoke all on function public.admin_code_stats() from public, anon;
grant execute on function public.admin_code_stats() to authenticated;

-- F-05: a referral code came from a predictable generator.
create or replace function private.new_referral_code() returns text
language plpgsql volatile security definer set search_path = pg_catalog, public as $$
declare v_chars constant text := '23456789ABCDEFGHJKMNPQRSTUVWXYZ'; v_code text;
begin
    loop
        v_code := 'SB-';
        for i in 1..8 loop
            v_code := v_code || substr(v_chars, 1 + (get_byte(extensions.gen_random_bytes(1), 0) % length(v_chars)), 1);
        end loop;
        exit when not exists (select 1 from public.drivers where referral_code = v_code);
    end loop;
    return v_code;
end;
$$;
revoke all on function private.new_referral_code() from public, anon, authenticated;

create or replace function private.support_file_ok(p_driver uuid, p_path text, p_ext text) returns boolean
language sql immutable set search_path = pg_catalog as $$
    select p_path is null or p_path ~ ('^' || p_driver::text || '/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.' || p_ext || '$')
$$;

create or replace function private.support_preview(p_body text, p_image text, p_audio text) returns text
language sql immutable set search_path = pg_catalog as $$
    select case when char_length(btrim(coalesce(p_body, ''))) > 0 then left(btrim(p_body), 140)
                when p_image is not null then '📷 صورة'
                when p_audio is not null then '🎤 رسالة صوتية'
                else '' end
$$;

revoke all on function private.support_file_ok(uuid, text, text) from public, anon, authenticated;
revoke all on function private.support_preview(text, text, text) from public, anon, authenticated;

-- D-01: an empty action is refused above, so it was never emptied here.
create or replace function public.admin_notify_segment(
    p_segment text, p_title text, p_body text, p_kind text default 'info', p_action text default null, p_expires_at timestamptz default null)
returns jsonb
language plpgsql security definer set search_path = pg_catalog, public as $$
declare v_count integer;
begin
    perform public.require_admin();
    if p_segment not in ('trial', 'subscribed', 'expired', 'none', 'expiring', 'monitoring', 'offline') then
        raise exception 'bad_segment' using errcode = '22023';
    end if;
    if char_length(btrim(coalesce(p_title, ''))) not between 2 and 80 or char_length(btrim(coalesce(p_body, ''))) not between 2 and 500 then
        return jsonb_build_object('ok', false, 'error', 'bad_text');
    end if;
    if coalesce(p_kind, 'info') not in ('info', 'warning', 'success', 'account', 'update')
       or (p_action is not null and p_action not in ('open_account', 'open_setup', 'open_filters', 'update_app', 'open_support'))
       or (p_expires_at is not null and p_expires_at <= now()) then
        raise exception 'bad_kind' using errcode = '22023';
    end if;
    if (select count(*) from private.segment_drivers(p_segment)) > 10000 then
        return jsonb_build_object('ok', false, 'error', 'too_many');
    end if;
    perform set_config('sabbaq.bulk_notify', 'on', true);
    insert into public.driver_notifications (driver_id, title, body, kind, action, created_by, expires_at)
    select s.driver, btrim(p_title), btrim(p_body), coalesce(p_kind, 'info'), p_action, auth.uid(), p_expires_at
    from private.segment_drivers(p_segment) as s(driver);
    get diagnostics v_count = row_count;
    perform set_config('sabbaq.bulk_notify', 'off', true);
    perform private.push_kick();
    insert into public.audit_log (actor, action, target, detail)
    values (auth.uid(), 'notify_segment', p_segment, jsonb_build_object('count', v_count, 'title', btrim(p_title)));
    return jsonb_build_object('ok', true, 'count', v_count);
end $$;
revoke all on function public.admin_notify_segment(text, text, text, text, text, timestamptz) from public, anon, authenticated;
