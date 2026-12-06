#!/usr/bin/env bash
# Before a check round goes to the background: is the host free for it? Answers at once, in the foreground, so a round
# that would be refused is never thought to be running (owner, 2026-12-06). Exit 0 «free»; exit 3 names the round that
# runs. Use: bash scripts/checks_free.sh && <start the round in the background>
lock="$(cd "$(dirname "$0")/.." && pwd)/build/checks/.lock"
holder=$(cat "$lock/pid" 2>/dev/null)
if [ -n "$holder" ] && kill -0 "$holder" 2>/dev/null; then
  echo "busy: a check round is running (process $holder, since $(date -r "$lock" '+%H:%M'))"
  exit 3
fi
echo "free: no check round is running"
