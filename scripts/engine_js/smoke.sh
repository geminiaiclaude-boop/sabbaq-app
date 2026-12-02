#!/usr/bin/env bash
# The engine package's smoke test (Gemini 279 #54, audit 01 I-7): compiles core/src/main (with the replay sources) to
# JavaScript exactly as a published package is built, then loads it in node (or deno) and runs the phone's own load check
# (boundary and engineSelfTest), signing nothing. Run it with the other local checks before a push.
# Usage: bash scripts/engine_js/smoke.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
bash scripts/engine_js/compile_js.sh "$OUT"
python scripts/engine_js/publish_engine.py "$OUT/js/sabbaq_engine.js" --check
