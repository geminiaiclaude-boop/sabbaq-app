---
name: engine-repair
description: Repair Sabbaq's accept engine remotely for a ride-app version that broke accepting or reading, by writing and publishing a screen profile in shadow. Use when the owner sends «إصلاح محرك سبّاق: <app> <version>» (copied from the admin panel's «إصلاح المحرك الذاتي» card), or asks to fix the engine for a new Jeeny/Bolt/Petra version without an app update.
---

# Engine repair (screen profile) — Claude Code is the writer

The server found a ride-app version where taps stopped confirming or offers stopped being read (`private.autoheal_job`,
migration 0058) and logged it as `waiting`. You write one screen profile for it, prove it on the field samples, and
publish it **in shadow**. The server then promotes it by itself: live when two independent phones agree ≥90% with the
built-in reader, approved when two phones' taps confirm ≥70%; the guard rolls back anything worse. Reply to the owner
in Arabic.

Reference for every key: `docs/REMOTE_ENGINE_V5.md`. Phone parser: `core/.../engine/ScreenProfiles.kt`.

## 1. Read the request and the evidence

Supabase project `rxioktlmecdpuyokyatl`. Open the dashboard in Chrome (claude-in-chrome) and run read-only SQL through
the Management API from the page (the dashboard token is in `localStorage['supabase.dashboard.auth.token']`; never
print it). Wait ~4 s after navigation before reading the token.

```sql
select at, provider, version, stage, detail from private.autoheal_log order by at desc limit 10;
select provider, target_app_version, stage, reason_code, sum(event_count) n, count(distinct ingested_by) drivers
from public.offer_telemetry_events where received_at > now() - interval '24 hours'
  and provider = '<app>' and target_app_version = '<version>'
  and stage in ('CLICK_RESULT','CONFIRMATION_CONFIRMED','CONFIRMATION_TIMEOUT','OFFER_NOT_PARSED','OFFER_DETECTED')
group by 1,2,3,4 order by 3,5 desc;
```

Decide whether the problem is the **tap** (taps not confirmed: target or method) or the **read** (offers not read).

## 2. Get the samples to this machine

```sql
select id, received_at::text received_at, provider, target_app_version, reason, nodes from public.screen_samples
where provider = '<app>' and target_app_version in ('<version>', '<previous working version>') order by received_at desc limit 40;
```

Results can be large: keep them in a page variable, then add a button that copies it to the clipboard and click it
(clipboard writes need a user gesture), read it with `Get-Clipboard -Raw` into
`<scratchpad>/samples/<app>_<version>.json`, and **restore the owner's clipboard** (save it first). Remove the button.

## 3. Write the profile

Read the samples (dump texts, view ids, bounds, clickable flags). Write `<scratchpad>/samples/profile.json`: one
object, no `id`/`app`/`mode`/`versions` (the server sets them). Must have `when` (markers present on every offer of
that version and on no other screen) and `accept`. For a tap problem set `accept.climb` / `accept.max_share` /
`accept.point` so the tap lands on the button, not on a tall clickable card; for a read problem add `price` /
`minutes` / `destination` finders. Selectors only (`id`, `text`, `starts`, `contains`, `cls`, `clickable`, `region`,
`in: "accept"`); no regular expressions exist. Never use masked text (runs of one letter).

## 4. Prove it on the samples

```bash
bash scripts/engine_repair/replay.sh <samples.json> <profile.json>
```

Required before publishing: the phones' parser accepts it (exit code 0); on every offer sample of the broken version
`profile: ...:live` appears with `offer=true` and the fare/minutes the screen shows; on non-offer screens (trip,
wallet, confirm dialogs) and on the older version the profile does not apply. Fix and re-run until it holds.

## 5. Publish in shadow

Check with the server's own rules, then submit (write SQL through the same Management API call, without
`read_only`):

```sql
select private.profile_errors('<profile json>'::jsonb);   -- must be {}
select public.autoheal_submit((select secret from private.autoheal_secret), '<app>', '<version>', '<profile json>'::jsonb, 'claude-code');
```

`{"ok": true, "policy": N, "profile": "ah_<app>_<version>"}` means every phone now reads it in shadow. `candidate_busy`
means a policy is already out: tell the owner and stop (do not end someone else's candidate). Record nothing in the
repository: the profile lives in `public.engine_policies`.

## 6. Tell the owner (Arabic)

What broke, what the profile does, the replay numbers, and that promotion to live and approval are automatic, with
the notifications they will receive. Close the Chrome tab you opened.
