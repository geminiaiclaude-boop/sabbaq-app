-- Audit re-review (2026-11-25): what the second pass over the reports found still open.

-- 06 D-05: register_driver(text, text) only wrapped ensure_driver_profile for clients from before 2026-10-20. No
-- published build calls it (1.3.0 and every 2.0.3 build checked in their classes.dex), so it is no surface any more.
drop function if exists public.register_driver(text, text);
