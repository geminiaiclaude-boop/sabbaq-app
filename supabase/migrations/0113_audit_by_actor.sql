-- 0113: the audit log is filtered by who did it (owner 2026-11-19: «اضيف في سجل التدقيق فرز بالمدير الذي نفذ»).
--
-- admin_audit_log takes p_actor: an administrator's id, or 'server' for what the server did by itself (no actor: the
-- guard, the self-repair, the tuning). It also answers «actors»: the administrators who acted in the last 90 days
-- (drivers write the log too, for their own account; they are not offered as chips), named, with the server last
-- when it did; and each entry's actor_id. The list is computed for the first page only (p_before is null). 0030's function otherwise; the published panel, which sends no
-- p_actor, gets the same answer as before plus the new keys.

drop function if exists public.admin_audit_log(bigint, integer, text);
create or replace function public.admin_audit_log(p_before bigint default null, p_limit integer default 50, p_action text default null,
                                                  p_actor text default null) returns jsonb
language plpgsql stable security definer set search_path = pg_catalog, public as $$
declare v_actor uuid;
begin
    perform public.require_admin();
    if p_limit is null or p_limit not between 1 and 100 then raise exception 'bad_page' using errcode = '22023'; end if;
    if p_action is not null and p_action !~ '^[a-z_]{1,48}$' then raise exception 'bad_action' using errcode = '22023'; end if;
    if p_actor is not null and p_actor <> 'server' then
        begin v_actor := p_actor::uuid; exception when others then raise exception 'bad_actor' using errcode = '22023'; end;
    end if;
    return jsonb_build_object(
        'items', coalesce((select jsonb_agg(jsonb_build_object('id', a.id, 'at', a.at, 'action', a.action, 'target', a.target,
                    'detail', a.detail, 'actor', coalesce(u.email, u.phone, d.full_name), 'actor_id', a.actor, 'target_name', td.full_name) order by a.id desc)
                from (select * from public.audit_log
                      where (p_before is null or id < p_before) and (p_action is null or action = p_action)
                        and (p_actor is null or (p_actor = 'server' and actor is null) or actor = v_actor)
                      order by id desc limit p_limit) a
                left join auth.users u on u.id = a.actor
                left join public.drivers d on d.id = a.actor
                left join public.drivers td on td.id::text = a.target), '[]'::jsonb),
        'actions', coalesce((select jsonb_agg(action order by action)
                from (select distinct action from public.audit_log where at > now() - interval '90 days') x), '[]'::jsonb),
        'actors', case when p_before is not null then '[]'::jsonb else coalesce((select jsonb_agg(jsonb_build_object('id', coalesce(x.actor::text, 'server'),
                    'label', case when x.actor is null then null else coalesce(u.email, u.phone, d.full_name, left(x.actor::text, 8)) end)
                    order by x.actor is null, coalesce(u.email, u.phone, d.full_name))
                from (select distinct l.actor from public.audit_log l
                      where l.at > now() - interval '90 days'
                        and (l.actor is null or exists (select 1 from public.admins m where m.user_id = l.actor))) x
                left join auth.users u on u.id = x.actor
                left join public.drivers d on d.id = x.actor), '[]'::jsonb) end);
end $$;
revoke all on function public.admin_audit_log(bigint, integer, text, text) from public, anon;
grant execute on function public.admin_audit_log(bigint, integer, text, text) to authenticated;
