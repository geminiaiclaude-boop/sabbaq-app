#!/usr/bin/env bash
# Replays field screen samples with the built-in reader and with one screen profile (.claude/skills/engine-repair).
# Usage: scripts/engine_repair/replay.sh <samples.json> <profile.json> [active-policy-body.json]
# Compiles core + ProfileReplay.kt once per state of the sources (cached by their digest, audit 11 UPG-09), no Gradle.
# Exit 2: refused by the phones' parser; 3: harms a sample; 4: applies to no sample.
set -e
cd "$(dirname "$0")/../.."
C=~/.gradle/caches/modules-2/files-2.1
J=$(ls ~/Desktop/apk-analysis/tools/jre/*/bin/java.exe | head -1)
jar() { find $C/$1 -name "$2" | grep -v sources | head -1; }
CP_C="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-script-runtime/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-reflect/1.6.10 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-coroutines-core-jvm-1.10.2.jar'):$(jar org.jetbrains.intellij.deps 'trove4j*.jar'):$(jar org.jetbrains/annotations/13.0 '*.jar')"
PLUGIN="$(jar org.jetbrains.kotlin/kotlin-serialization-compiler-plugin-embeddable/2.1.21 '*.jar')"
LIBS="$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-serialization-core-jvm-1.8.1.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-serialization-json-jvm-1.8.1.jar')"
SRC=$(find core/src/main/kotlin core/src/replay/kotlin core/src/jvm/kotlin -name '*.kt' | LC_ALL=C sort)
KEY=$( { cat $SRC scripts/engine_repair/ProfileReplay.kt; find core/src/main/resources -type f | LC_ALL=C sort | xargs cat 2>/dev/null; } | sha1sum | cut -c1-16)
CACHE="${HOME}/.cache/sabbaq-replay"
OUT="$CACHE/$KEY"
if [ ! -f "$OUT/.done" ]; then
  rm -rf "$OUT"; mkdir -p "$OUT"
  "$J" -Xmx900m -cp "$(cygpath -wp "$CP_C")" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 \
    -Xplugin="$(cygpath -w "$PLUGIN")" -cp "$(cygpath -wp "$LIBS")" -d "$(cygpath -w "$OUT")" $SRC scripts/engine_repair/ProfileReplay.kt > "$OUT.log" 2>&1 \
    || { grep -v "^warning" "$OUT.log"; rm -rf "$OUT" "$OUT.log"; echo "compile failed" >&2; exit 1; }
  rm -f "$OUT.log"
  cp -r core/src/main/resources/. "$OUT/" 2>/dev/null || true
  touch "$OUT/.done"
  # Only the current state of the sources is kept.
  find "$CACHE" -mindepth 1 -maxdepth 1 ! -name "$KEY" -exec rm -rf {} + 2>/dev/null || true
fi
PROFILE="$2"; [ "$PROFILE" = "--draft" ] || PROFILE="$(cygpath -w "$2")"
ARGS=("$(cygpath -w "$1")" "$PROFILE")
if [ -n "${3:-}" ]; then ARGS+=("$(cygpath -w "$3")"); fi
"$J" -Xmx400m -Dfile.encoding=UTF-8 -cp "$(cygpath -wp "$OUT:$LIBS")" ProfileReplayKt "${ARGS[@]}"
