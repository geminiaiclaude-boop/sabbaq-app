-- 0078: the paused-driver log (0077) keeps row level security like every private table (block_account_test's guard);
-- only the server's own functions read or write it.
alter table private.paused_watch_log enable row level security;
