#!/usr/bin/env bash
# Every local check once, each to the end, never stopping at the first failure (owner 2026-12-05: «شغّل الاختبارات كلها
# مرة واحدة ووثّق كل فشل دون توقف، ثم عالج كل الفشل مرة واحدة»). Each check writes its own log; the end prints every
# failure found, and the exit code is 1 when any check failed.
#
# Usage: bash scripts/run_all_checks.sh [logs-dir]
#   SKIP="deno enginejs db"  leaves those checks out (names as in the summary).
#   PGBIN=/c/PostgreSQL/16/bin PGPORT=55434  the isolated PostgreSQL for the database chain (skipped when absent).
cd "$(dirname "$0")/.."
source "$(dirname "${BASH_SOURCE[0]}")/checks_lock.sh"
LOGS=${1:-build/checks}
mkdir -p "$LOGS"
: > "$LOGS/summary.txt"
FAILED=0

skipped() { [[ " ${SKIP:-} " == *" $1 "* ]]; }

run() {
  local name=$1; shift
  if skipped "$name"; then echo "$name: skipped" >> "$LOGS/summary.txt"; return; fi
  echo ">>> $name"
  "$@" > "$LOGS/$name.log" 2>&1
  local rc=$?
  if [ $rc -eq 0 ]; then echo "$name: ok" >> "$LOGS/summary.txt"; else echo "$name: FAILED (exit $rc)" >> "$LOGS/summary.txt"; fi
}
# The tree these results are for, when nothing is uncommitted: scripts/push_pr.sh then does not run the database chain
# a second time for the same code.
[ -z "$(git status --porcelain)" ] && git rev-parse 'HEAD^{tree}' > "$LOGS/tree.txt" || rm -f "$LOGS/tree.txt"

# The database chain on a fresh, isolated database: every migration, then each suite file on its own, so a failing
# suite does not hide the next one.
db_chain() {
  local bin=${PGBIN:-/c/PostgreSQL/16/bin} port=${PGPORT:-55434} db="checks_$$" rc=0
  [ -x "$bin/psql.exe" ] || [ -x "$bin/psql" ] || { echo "no local PostgreSQL at $bin"; return 2; }
  local psql="$bin/psql"; [ -x "$bin/psql.exe" ] && psql="$bin/psql.exe"
  # UTF-8 both ways: on Windows psql otherwise reads the migrations' Arabic as WIN1252 and the chain stops at 0013.
  export PGCLIENTENCODING=UTF8
  "$psql" -p "$port" -U postgres -d postgres -q -c "create database $db encoding 'UTF8' template template0" || return 2
  local q=("$psql" -p "$port" -U postgres -d "$db" -q -v ON_ERROR_STOP=1)
  "${q[@]}" -f supabase/tests/bootstrap.sql || rc=1
  # Every migration is applied after one fails too, and every suite still runs (2026-12-05: a failed migration stopped
  # the chain and hid every test after it). A suite failing after a failed migration names it.
  local failed_migrations=""
  for m in supabase/migrations/*.sql; do
    "${q[@]}" -f "$m" > /dev/null || { echo "MIGRATION FAILED: $m"; failed_migrations="$failed_migrations $(basename "$m")"; rc=1; }
  done
  for t in license_test registration_admin_test saudi_commercial_trial_test account_deletion_test admin_whatsapp_test device_transfer_test; do
    (cd supabase/tests && "${q[@]}" -f "$t.sql" > /dev/null) || { echo "SUITE FAILED: $t${failed_migrations:+ (after failed migrations:$failed_migrations)}"; rc=1; }
  done
  "$psql" -p "$port" -U postgres -d postgres -q -c "drop database $db" > /dev/null 2>&1
  return $rc
}

# Two lines side by side (owner 2026-12-06: one after the other took 25 minutes): the Kotlin line (compile, then the
# tests and the engine bundle that need it, the heavy ones, one at a time for the shared host's memory) and the light
# line that needs nothing from it (resources, imports, the static checks, the Edge functions).
light_line() {
  run resources python -I scripts/resource_check.py
  run unused python -I scripts/unused_imports_check.py
  # What only CI caught before (an ignored file the code reads, lint's permission, Compose and hidden-character errors).
  run cionly python -I scripts/ci_only_checks.py
  run deno bash scripts/edge_function_test.sh
}
light_line > "$LOGS/light-line.out" 2>&1 &
LIGHT=$!
run compile bash scripts/app_compile_check.sh
run core bash scripts/core_engine_test.sh
run unit bash scripts/app_unit_test.sh
run enginejs bash scripts/engine_js/smoke.sh
wait $LIGHT
# The database chain after the Kotlin line, not beside it: PostgreSQL beside the compiler ran the shared 8 GB host out of
# memory and the whole round was stopped (2026-12-06).
run db db_chain
grep -q ": FAILED" "$LOGS/summary.txt" && FAILED=1

echo
echo "=== Summary ==="
cat "$LOGS/summary.txt"
echo
echo "=== Every failure found ==="
for f in "$LOGS"/*.log; do
  name=$(basename "$f" .log)
  grep -q "^$name: FAILED" "$LOGS/summary.txt" || continue
  echo "--- $name ($f)"
  grep -E ": error:|^[0-9]+\) |FAILED|EXPECTATION FAILED|untracked:|notify-permission:|produce-state:|state-flow-in-composition:|hidden-char:|ERROR:|problem\(s\)|Tests run:.*Failures|unused import|MIGRATION FAILED|SUITE FAILED" "$f" | head -60
done
exit $FAILED
