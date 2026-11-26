#!/usr/bin/env bash
# Tests the three Edge functions with their imports replaced by local fakes (no network, no database): audit 06 M-10.
set -euo pipefail
cd "$(dirname "$0")/.."
DENO="${DENO:-$(command -v deno || echo C:/Tools/deno/deno.exe)}"
"$DENO" test --allow-env --allow-read --allow-write=supabase/functions/engine-autoheal --no-check=remote --import-map=supabase/functions/tests/import_map.json supabase/functions/tests/
