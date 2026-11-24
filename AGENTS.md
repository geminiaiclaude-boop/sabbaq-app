# AGENTS.md — Sabbaq (سبّاق)

Any AI agent or developer working in this repository must read
[`docs/MAINTAINERS_HANDBOOK.md`](docs/MAINTAINERS_HANDBOOK.md) first: rules, layout, how to edit,
check, merge, build and release. It is written in Arabic (the owner's language); answer the owner
in Arabic.

The non-negotiable rules, in short:

1. Never merge or build a release without the owner's literal go-ahead ("ادمج" / "ابنِ").
2. All current fixes go on the one open working branch and its pull request.
3. The product name is Sabbaq / سبّاق only. The reference app's name never appears in the
   repository, commits, branches or keys (`BrandNameTest`).
4. The accept engine and floating control match the reference app's behaviour; close every
   difference, read the decompiled reference (kept outside the repository) before claiming any.
5. Missing data never rejects an offer; an unreachable server never stops a paying subscriber.
6. Never edit `.github/workflows/` without the owner's explicit approval for that change (the owner
   approved the administration app's build on 2026-11-23; pushing it needs a token with the
   `workflow` scope); never commit secrets; never run Gradle on the owner's shared host. Check locally with `scripts/core_engine_test.sh`, `scripts/app_compile_check.sh` and
   `scripts/resource_check.py`; full builds happen in CI.
7. New server changes are new numbered migrations in `supabase/migrations/`, with tests.
8. Fix every defect you find in the same round, and state plainly what was not verified.
9. No web administration panel. The administration is its own Android app (owner, 2026-11-23):
   the Gradle module `:admin` in `admin/` (`app.sabbaq.admin`, its code in `admin/src/main/java/`);
   every admin feature goes there. The drivers' app (`:app`, `app.sabbaq.driver`) ships without it;
   both build on the shared code (`:client`, `client/`). Never create HTML/JS admin pages
   (`NoWebAdminTest`, `admin/tests/admin-static.test.mjs`, `DriverWithoutAdminTest`). The owner
   removed the old web panel on 2026-11-02.
10. One version only: the drivers' APK under development. No build flavours, no second (store) build
    and no code branches for one; every requested change goes into this APK. If the owner decides to
    publish on Google Play, the same APK is prepared then, not before (owner, 2026-11-03;
    `OneVersionTest`). The administration app is a separate app for the owner only (a CI artifact,
    never the public releases bucket), not a second version.

11. A ride-app version broke accepting or reading (the admin panel's «إصلاح المحرك الذاتي» card shows a waiting
    request, or the owner sends «إصلاح محرك سبّاق: <app> <version>»): follow `.claude/skills/engine-repair/SKILL.md`.
    Fix it with a screen profile published in shadow (docs/REMOTE_ENGINE_V5.md), never with an app update.
