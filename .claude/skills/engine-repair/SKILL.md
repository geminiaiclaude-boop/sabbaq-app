---
name: engine-repair
description: Repair Sabbaq's accept engine remotely for a ride-app version that broke accepting or reading, by writing and publishing a screen profile in shadow, or by fixing the offer-notification path's words. Use when the owner sends «إصلاح محرك سبّاق: <app> <version>» or «إصلاح محرك سبّاق (إشعار): jeeny <version>» (copied from the admin panel's «إصلاح المحرك الذاتي» card), or asks to fix the engine for a new Jeeny/Bolt/Petra version without an app update.
---

# Engine repair (screen profile) — Claude Code is the writer

The server found a ride-app version where taps stopped confirming or offers stopped being read (`private.autoheal_job`,
migration 0058) and logged it as `waiting`. You write one screen profile for it, prove it on the field samples, and
publish it **in shadow**. The server then promotes it by itself: live when two independent phones agree ≥90% with the
built-in reader — an offer the built-in reader missed and the profile read with its fare or minutes counts as agreement
(`pf:recover`, 0131), an offer read on a trip or non-offer screen as disagreement (`pf:differ:fp`) — approved when two
phones' taps confirm ≥70%; the guard rolls back anything worse. A repair reaches every phone that reads screen profiles
(schema 5 on): an older phone gets its own policy line with the repair's profile added (0131). Reply to the owner
in Arabic.

Reference for every key: `docs/REMOTE_ENGINE_V5.md`. Phone parser: `core/.../engine/ScreenProfiles.kt`.

## 1. Read the request and the evidence

Supabase project `rxioktlmecdpuyokyatl`. Run SQL with the Supabase connector (`execute_sql`); no dashboard token,
page script or clipboard is needed any more (Gemini 279 #138). Only if the connector is unavailable, fall back to the
dashboard in Chrome as before (the token in `localStorage['supabase.dashboard.auth.token']`, never printed).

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

One call returns the broken version's 40 latest screen samples, the previous working version's 10 (the profile must
not apply to them) and the active policy's body (0204):

```sql
select private.autoheal_bundle('<app>', '<version>', '<previous working version>');
```

Save the returned value as `<scratchpad>/samples/bundle.json` (the Write tool; the value as it came back). Then:

```bash
python -I scripts/engine_repair/repair_tool.py <scratchpad>/samples/bundle.json --draft          # a first draft
python -I scripts/engine_repair/repair_tool.py <scratchpad>/samples/bundle.json <profile.json>   # replay a profile
```

`notif_*` samples are Jeeny's offer *notification* lines (no node tree, no bounds; handbook item 32): the bundle leaves
them out, and a screen profile never applies to them. A notification problem is fixed with words in the policy's lists
(`jeeny.time_words`, `jeeny.currency`, `jeeny.strong_accept`, `jeeny.reject`, which the notification reader shares), or
turned off with the schema-11 switch `notification_accept`; check them in the admin panel's «جرّب على عيّنات الشاشات».

## 3. Write the profile

Read the samples (dump texts, view ids, bounds, clickable flags). Write `<scratchpad>/samples/profile.json`: one
object, no `id`/`app`/`mode`/`versions` (the server sets them). Must have `when` (markers present on every offer of
that version and on no other screen) and `accept`. For a tap problem set `accept.climb` / `accept.max_share` /
`accept.point` so the tap lands on the button, not on a tall clickable card; for a read problem add `price` /
`minutes` / `destination` finders. Selectors only (`id`, `text`, `starts`, `contains`, `cls`, `clickable`, `region`,
`in: "accept"`); no regular expressions exist. Never use masked text (runs of one letter). Exact `text` markers are fragile on the published builds (before the
2026-11-19 matcher fix): samples arrive with whitespace folded, the live screen may keep two spaces where a value is
empty («يبعُد  دقائق»), so v3/v4's exact marker never matched a phone. Prefer `starts` + `contains`. After publishing,
check `ACCEPT_LEARNED` `pf:%` events appear within hours: none means the profile never applies.

## 4. Prove it on the samples

```bash
bash scripts/engine_repair/replay.sh <samples.json> <profile.json> <active-policy-body.json>
```

The third file is the active policy's `body` (`select body from engine_policies where status = 'active'`): the profile
is tried on top of it, as the phones run it. The first run compiles; later runs reuse it until the sources change.
Exit codes: 2 the phones' parser refuses it; 3 it harms a sample (`HARM:` names each: a trip or chat screen made an
offer, an offer lost or its fare changed, a tap target off the screen or taller than the tap rule); 4 it applies to no
sample, or it repairs fewer than 80% of the broken screens it applies to (`ProfileGate.MIN_RECOVERY_PCT`). Only exit 0
may be published. Every run also replays the fixed negative set
(`scripts/engine_repair/negatives/*.json`: chat, trip, cancel dialog, wallet, home, Bolt trip and earnings); a profile
that makes one of them an offer is `negative_made_offer`. A field screen that a profile once wrongly read as an offer
is added there (same format, `"negative": true`) so it is guarded for good.

A first draft: `replay.sh <samples.json> --draft <active-policy-body.json>` writes a shadow profile from the samples
(ProfileDraft: what every missed screen of the version shares and no other screen shows, the accept label, the fare's
currency, the time word), prints it after `DRAFT `, and replays it through the same gates (exit 5: no draft possible).
Read it, tighten it by hand where the screens need it, save it as profile.json, and replay again before publishing.

Required before publishing: exit code 0; on every offer sample of the broken version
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

## Notification request («إصلاح محرك سبّاق (إشعار)»)

`private.autoheal_notification_watch` (0101) logged `notif_waiting` for a Jeeny version: its offer notifications are not
read (`notif_read`) or the accepts sent from them are not confirmed (`notif_accept`). No screen profile applies (the
notification has no node tree). Steps:

1. Evidence: `select stage, reason_code, sum(event_count), count(distinct ingested_by) from public.offer_telemetry_events
   where received_at > now() - interval '24 hours' and provider = 'jeeny' and target_app_version = '<version>'
   and reason_code like 'notif%' group by 1, 2 order by 3 desc;` and the samples
   `select id, reason, nodes from public.screen_samples where reason like 'notif\_%' and target_app_version = '<version>'
   order by received_at desc limit 40;` (fetch them as in step 2).
2. `notif_read`: read the lines. A new time or currency wording goes into the policy's lists (`jeeny.time_words`,
   `jeeny.time_hints`, `jeeny.currency`); new action titles into `jeeny.strong_accept` / `jeeny.reject`. Prove it with
   `core` `JeenyNotificationReader` on the sample lines (a small JUnit run, or the admin panel's «جرّب على عيّنات
   الشاشات», which reads `notif_*` samples with that reader). Learning may already propose the word (0100): approving it
   in «التعلم» is the same fix.
3. `notif_accept`: sent accepts not confirmed. Check `notif_accept_failed` (Android refused the action) against
   `notif_unconfirmed` (sent, no trip seen). If Jeeny changed how its accept action works, the fix is the schema-11
   switch `notification_accept: false` (window path only) in a draft started from the active policy.
4. Publish as any policy (draft from the active one, rollout, the guard watches it); never `autoheal_submit`.
5. Tell the owner in Arabic what broke, the evidence, and the change.
