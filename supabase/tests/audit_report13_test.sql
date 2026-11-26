-- 0136: audit report 13 (the Edge functions and the server behind them).
\set ON_ERROR_STOP on
reset role;

-- EF-05: a weak new password with a reset code says nothing about the number and counts as a try.
do $$
declare d jsonb; n bigint;
begin
    select count(*) into n from private.phone_access_attempts where phone = '+966500013601';
    d := public.phone_access_decide('0500013601', null, null, '1', '000000', 'login', 'ef05-sender');
    if d ->> 'decision' <> 'weak_password' then raise exception 'EXPECTATION FAILED: an unregistered number with a weak reset: %', d; end if;
    if (select count(*) from private.phone_access_attempts where phone = '+966500013601') <> n + 1 then
        raise exception 'EXPECTATION FAILED: the weak try was not counted';
    end if;
    delete from private.phone_access_attempts where phone = '+966500013601';
end $$;
