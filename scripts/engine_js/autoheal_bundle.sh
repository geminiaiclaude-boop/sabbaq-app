#!/usr/bin/env bash
# The engine compiled to JavaScript, put beside the self-repair's Edge function (Gemini 279 #131): engine-autoheal imports
# ./engine_bundle.js for its publishing gate (engineProfileGate) and its first draft (engineProfileDraft); without the file
# every gate answered «no_gate» and nothing the writer made could be submitted. Run before deploying engine-autoheal:
#   bash scripts/engine_js/autoheal_bundle.sh
# The file is built, not kept in the repository (it follows the engine's sources).
set -euo pipefail
cd "$(dirname "$0")/../.."
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
bash scripts/engine_js/compile_js.sh "$OUT"
JS="$OUT/js/sabbaq_engine.js"
[[ -s "$JS" ]] || { echo "no engine package was built" >&2; exit 1; }
cp "$JS" supabase/functions/engine-autoheal/engine_bundle.js
echo "engine_bundle.js: $(wc -c < supabase/functions/engine-autoheal/engine_bundle.js) bytes"
