-- Audit report 32-02: «swipe» and «swipe_reverse» may stand in the policy's tap order, for a ride app whose accept
-- control becomes a slider; the server's spec gets the same two words the phone (TapRules.METHODS) knows. A phone
-- before this build refuses a policy that uses them and keeps the one it has (EnginePolicyRepository), so a policy
-- with a slide is published to this build and later (min version).
do $$
declare
    def text;
    old_list constant text := $q$"methods": ["semantic", "parent", "gesture"]$q$;
    new_list constant text := $q$"methods": ["semantic", "parent", "gesture", "swipe", "swipe_reverse"]$q$;
begin
    def := pg_get_functiondef('private.engine_policy_spec()'::regprocedure);
    if position(old_list in def) = 0 then raise exception '0155: the tap methods in the spec are not the expected ones'; end if;
    execute replace(def, old_list, new_list);
end $$;
