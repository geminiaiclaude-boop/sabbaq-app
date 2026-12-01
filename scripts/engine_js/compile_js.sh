#!/usr/bin/env bash
# Compiles the engine (core) to JavaScript for the remote engine's interpreter, with no Gradle (owner's host rule).
# Usage: scripts/engine_js/compile_js.sh <out-dir> [extra .kt sources…]
# Needs the Kotlin/JS libraries in $KLIB_DIR (default C:/Tools/engine-js/klib; Maven Central, checked against klib.sha1).
set -euo pipefail
cd "$(dirname "$0")/../.."
C=~/.gradle/caches/modules-2/files-2.1
J=$(ls ~/Desktop/apk-analysis/tools/jre/*/bin/java.exe | head -1)
jar() { find $C/$1 -name "$2" | grep -v sources | head -1; }
CP_C="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-script-runtime/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-reflect/1.6.10 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-coroutines-core-jvm-1.10.2.jar'):$(jar org.jetbrains.intellij.deps 'trove4j*.jar'):$(jar org.jetbrains/annotations/13.0 '*.jar')"
PLUGIN="$(jar org.jetbrains.kotlin/kotlin-serialization-compiler-plugin-embeddable/2.1.21 '*.jar')"
K="${KLIB_DIR:-/c/Tools/engine-js/klib}"
OUT="$1"; shift
mkdir -p "$OUT"
# The libraries the package is built with are the ones Maven Central published (audit 10 UPG-11): their SHA-1s are
# pinned here, so a changed or swapped library never goes into a signed package.
(cd "$K" && tr -d '\r' < "$OLDPWD/scripts/engine_js/klib.sha1" | sha1sum -c --quiet -) || { echo "a Kotlin/JS library differs from scripts/engine_js/klib.sha1" >&2; exit 1; }
# In a fixed order, so the same tree compiles to the same package.
mapfile -t SRC < <(find core/src/main/kotlin core/src/replay/kotlin core/src/js/kotlin -name '*.kt' | LC_ALL=C sort)
LIBARG="$(cygpath -w "$K/kotlin-stdlib-js-2.1.21.klib");$(cygpath -w "$K/kotlinx-serialization-core-js-1.8.1.klib");$(cygpath -w "$K/kotlinx-serialization-json-js-1.8.1.klib")"
# The compiler's exit code is the step's (audit A2-17: «|| true» hid a failed build and the old library was published).
run() {
    local rc=0 out
    out=$("$J" -Xmx1200m -cp "$(cygpath -wp "$CP_C")" org.jetbrains.kotlin.cli.js.K2JSCompiler "$@" 2>&1) || rc=$?
    printf '%s\n' "$out" | grep -v "^warning" || true
    return $rc
}
# A library or script from an earlier build is never taken for this one's.
rm -f "$OUT/sabbaq_engine.klib"; rm -rf "$OUT/js"
# 1. The engine's sources to a library (K2 builds JS from a library, not from sources).
run -Xplugin="$(cygpath -w "$PLUGIN")" -libraries "$LIBARG" -ir-output-dir "$(cygpath -w "$OUT")" -ir-output-name sabbaq_engine   -Xir-produce-klib-file "${SRC[@]}" "$@"
# 2. The library to one plain script for the interpreter. Only what the exported calls reach is kept (-Xir-dce), and the
# members get short names (-Xir-minimized-member-names; audit 10 UPG-11/UPG-14): a smaller download and a faster first
# parse in V8. The exported names stay; publish_engine.py runs the result before it is signed.
run -libraries "$LIBARG" -Xinclude="$(cygpath -w "$OUT/sabbaq_engine.klib")"   -ir-output-dir "$(cygpath -w "$OUT/js")" -ir-output-name sabbaq_engine -Xir-produce-js -module-kind plain -target es2015 -Xir-dce -Xir-minimized-member-names
