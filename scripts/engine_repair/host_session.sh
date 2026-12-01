#!/usr/bin/env bash
# Whole sessions of the package's accept cycle: the JVM writes them (SessionReplay.kt), the signed package must answer the
# same, step by step (session_check.js). Usage: scripts/engine_repair/host_session.sh <samples.json> <engine.js> [conditions]
set -euo pipefail
cd "$(dirname "$0")/../.."
C=~/.gradle/caches/modules-2/files-2.1
J=$(ls ~/Desktop/apk-analysis/tools/jre/*/bin/java.exe | head -1)
jar() { find $C/$1 -name "$2" | grep -v sources | head -1; }
CP_C="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-script-runtime/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-reflect/1.6.10 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-coroutines-core-jvm-1.10.2.jar'):$(jar org.jetbrains.intellij.deps 'trove4j*.jar'):$(jar org.jetbrains/annotations/13.0 '*.jar')"
PLUGIN="$(jar org.jetbrains.kotlin/kotlin-serialization-compiler-plugin-embeddable/2.1.21 '*.jar')"
LIBS="$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-serialization-core-jvm-1.8.1.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-serialization-json-jvm-1.8.1.jar')"
OUT=$(mktemp -d)
trap 'rm -rf "$OUT" "$OUT.log"' EXIT
mapfile -t SRC < <(find core/src/main/kotlin core/src/replay/kotlin core/src/jvm/kotlin -name '*.kt' | LC_ALL=C sort)
"$J" -Xmx900m -cp "$(cygpath -wp "$CP_C")" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 \
  -Xplugin="$(cygpath -w "$PLUGIN")" -cp "$(cygpath -wp "$LIBS")" -d "$(cygpath -w "$OUT")" "${SRC[@]}" scripts/engine_repair/SessionReplay.kt > "$OUT.log" 2>&1 || { grep -v "^warning" "$OUT.log"; echo "compile failed" >&2; exit 1; }
cp -r core/src/main/resources/. "$OUT/" 2>/dev/null || true
"$J" -Xmx400m -Dfile.encoding=UTF-8 -cp "$(cygpath -wp "$OUT:$LIBS")" SessionReplayKt "$(cygpath -w "$1")" "$(cygpath -w "$OUT/sessions.json")" "${3:-}"
RUN=$(command -v node || true)
if [[ -n "$RUN" ]]; then "$RUN" scripts/engine_repair/session_check.js "$2" "$OUT/sessions.json"
else /c/Tools/deno/deno.exe run --quiet --allow-read scripts/engine_repair/session_check.js "$2" "$OUT/sessions.json"; fi
