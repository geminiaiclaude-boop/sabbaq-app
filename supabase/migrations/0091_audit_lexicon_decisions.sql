-- 0091: an administrator's decision on a learned word (approve, reject, revert: admin_decide_proposal) reaches every
-- phone, yet it was the one administration write the audit log never showed: it kept only decided_by on the proposal.
-- The same trigger as the other administration tables (0021): it records changes made by an administrator only, so the
-- hourly learning job (no signed-in user) does not fill the log.
do $$
begin
    drop trigger if exists audit_admin_change on public.lexicon_proposals;
    create trigger audit_admin_change after insert or update or delete on public.lexicon_proposals
        for each row execute function private.audit_admin_change();
end $$;
