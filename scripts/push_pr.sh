#!/usr/bin/env bash
# The only way to push the working branch (owner, 2026-12-05: «عالج الأسباب وضع سياقًا تتبعه لو بعد سنة»). Before the
# push: the checks that take seconds, and the database chain whenever the branch touches supabase/ (a few minutes here,
# where CI spends 25 to say the same). After it: every earlier CI round of this branch is force-cancelled, so the new
# round never waits behind an old one (cancel-in-progress lets a running emulator job hold the queue for many minutes).
# Usage: bash scripts/push_pr.sh            (pushes the current branch to «gemini»)
set -u -o pipefail
cd "$(dirname "$0")/.."
REPO=geminiaiclaude-boop/sabbaq-app
BRANCH=$(git rev-parse --abbrev-ref HEAD)
[ "$BRANCH" = "main" ] && { echo "never push main from here"; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "commit first: the push sends commits, not the working tree"; exit 1; }

fail=0
python -I scripts/ci_only_checks.py | tail -20 || fail=1
python -I scripts/unused_imports_check.py | tail -5 || fail=1
python -I scripts/resource_check.py 2>&1 | tail -5 || fail=1
git fetch -q gemini main 2>/dev/null
# The chain already passed on this very tree (scripts/run_all_checks.sh writes the tree it checked): not run again.
checked_tree=$(cat build/checks/tree.txt 2>/dev/null)
if [ -n "$checked_tree" ] && [ "$checked_tree" = "$(git rev-parse 'HEAD^{tree}')" ] && grep -q "^db: ok" build/checks/summary.txt 2>/dev/null; then
  echo ">>> the database chain passed on this tree already (build/checks)"
elif [ -n "$(git diff --name-only gemini/main...HEAD -- supabase/)" ]; then
  echo ">>> supabase/ changed: the database chain before pushing"
  SKIP="compile core unit resources unused cionly deno enginejs" bash scripts/run_all_checks.sh | sed -n '/=== Summary ===/,$p' | grep -v ": skipped"
  grep -q "^db: ok" build/checks/summary.txt 2>/dev/null || fail=1
fi
[ $fail -eq 0 ] || { echo "NOT PUSHED: fix the failures above first (they would cost a CI round)"; exit 1; }

git push -q gemini "$BRANCH" || exit 1
head=$(git rev-parse HEAD)
# Every earlier round of this branch, stopped now rather than left to hold the queue.
gh run list -R "$REPO" --branch "$BRANCH" --limit 10 --json databaseId,status,headSha \
  -q ".[] | select(.status != \"completed\" and .headSha != \"$head\") | .databaseId" | while read -r id; do
  [ -n "$id" ] && gh api -X POST "repos/$REPO/actions/runs/$id/force-cancel" > /dev/null 2>&1 && echo "stopped the earlier round $id"
done
echo "pushed $(git rev-parse --short=8 HEAD)"
