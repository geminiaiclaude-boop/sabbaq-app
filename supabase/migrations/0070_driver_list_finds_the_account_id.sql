-- 0070: the driver's ID in «حسابي» (owner, 2026-11-09): the first eight characters of the account id, shown with a
-- copy button so a driver who writes to the administration can be found at once. The drivers list finds an account
-- by that ID (six to thirty-two hex characters, the start of the id).

create or replace function public.admin_driver_list(
    p_search text default null, p_filter text default 'all', p_offset integer default 0, p_limit integer default 50)
returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare
    v_search text := nullif(btrim(coalesce(p_search, '')), '');
    v_filter text := coalesce(p_filter, 'all');
    v_items jsonb;
    v_total integer;
    v_counts jsonb;
begin
    perform public.require_admin();
    if v_filter not in ('all', 'subscribed', 'trial', 'expired', 'none', 'monitoring', 'online', 'offline', 'pending', 'banned',
                        'expiring', 'awaiting_payment', 'new') then
        raise exception 'bad_filter' using errcode = '22023';
    end if;
    if p_offset is null or p_offset < 0 or p_limit is null or p_limit not between 1 and 100 then
        raise exception 'bad_page' using errcode = '22023';
    end if;
    if v_search is not null and char_length(v_search) > 40 then raise exception 'bad_search' using errcode = '22023'; end if;

    with rows as materialized (
        select r.*,
               (r.plan in ('subscribed', 'trial') and greatest(coalesce(r.pro_until, '-infinity'), coalesce(r.trial_until, '-infinity'))
                    <= now() + interval '3 days') as ending,
               exists (select 1 from public.payment_requests q where q.driver_id = r.id and q.status = 'pending') as awaiting
        from private.admin_driver_rows() r),
    picked as (
        select * from rows r
        where (v_search is null
               or r.full_name ilike '%' || replace(replace(v_search, '%', ''), '_', '') || '%'
               or (v_search ~* '^[0-9a-f]{6,32}$' and replace(r.id::text, '-', '') like lower(v_search) || '%')
               or (char_length(ltrim(regexp_replace(v_search, '[^0-9]', '', 'g'), '0')) >= 3
                   and regexp_replace(coalesce(r.phone, ''), '[^0-9]', '', 'g')
                       like '%' || ltrim(regexp_replace(v_search, '[^0-9]', '', 'g'), '0') || '%'))
          and case v_filter
                when 'all' then true
                when 'subscribed' then r.plan = 'subscribed'
                when 'trial' then r.plan = 'trial'
                when 'expired' then r.plan = 'expired'
                when 'none' then r.plan = 'none'
                when 'monitoring' then r.live = 'monitoring'
                when 'online' then r.live in ('monitoring', 'online')
                when 'offline' then r.live in ('offline', 'never')
                when 'pending' then r.status = 'pending'
                when 'banned' then r.status = 'banned'
                when 'expiring' then r.ending
                when 'awaiting_payment' then r.awaiting
                when 'new' then r.created_at > now() - interval '24 hours'
              end
    )
    select
        (select jsonb_build_object(
            'all', count(*),
            'subscribed', count(*) filter (where plan = 'subscribed'),
            'trial', count(*) filter (where plan = 'trial'),
            'expired', count(*) filter (where plan = 'expired'),
            'none', count(*) filter (where plan = 'none'),
            'monitoring', count(*) filter (where live = 'monitoring'),
            'online', count(*) filter (where live in ('monitoring', 'online')),
            'offline', count(*) filter (where live in ('offline', 'never')),
            'pending', count(*) filter (where status = 'pending'),
            'banned', count(*) filter (where status = 'banned'),
            'expiring', count(*) filter (where ending),
            'awaiting_payment', count(*) filter (where awaiting),
            'new', count(*) filter (where created_at > now() - interval '24 hours')) from rows),
        (select count(*) from picked),
        coalesce((select jsonb_agg(to_jsonb(p) - 'ending' - 'awaiting' order by p.last_seen desc nulls last, p.created_at desc, p.id)
                  from (select * from picked order by last_seen desc nulls last, created_at desc, id
                        offset p_offset limit p_limit) p), '[]'::jsonb)
    into v_counts, v_total, v_items;

    return jsonb_build_object('items', v_items, 'total', v_total, 'counts', v_counts,
                              'has_more', p_offset + p_limit < v_total);
end $$;
