#!/usr/bin/env bash
# The agent mark on a real signed APK (0210): marks it with apk_block.ts, then proves with Google's apksig that the
# marked file verifies with the same signer, and with the app's reader (ApkAgentMark) that the slug reads back.
# Usage: scripts/agents/check_marked_apk.sh <release.apk>
set -euo pipefail
APK=${1:?release apk}
C=~/.gradle/caches/modules-2/files-2.1
. "$(dirname "$0")/../_env.sh"
J=$(sabbaq_java)
jar() { find $C/$1 -name "$2" | grep -v sources | head -1; }
cd "$(dirname "$0")/../.."
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
SLUG=abcdefgh
DENO="${DENO:-$(command -v deno || echo C:/Tools/deno/deno.exe)}"
"$DENO" run --allow-read --allow-write supabase/functions/agent-apk/mark_cli.ts "$APK" "$OUT/marked.apk" "$SLUG" >/dev/null
CP_C="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-script-runtime/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-reflect/1.6.10 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-coroutines-core-jvm-1.10.2.jar'):$(jar org.jetbrains.intellij.deps 'trove4j*.jar'):$(jar org.jetbrains/annotations/13.0 '*.jar')"
APKSIG="$(jar com.android.tools.build/apksig '*.jar')"
STD="$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar')"
"$J" -Xmx700m -cp "$(cygpath -wp "$CP_C")" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 \
  -cp "$(cygpath -wp "$STD:$APKSIG")" -d "$(cygpath -w "$OUT/classes")" \
  client/src/main/java/app/sabbaq/agents/ApkAgentMark.kt scripts/agents/VerifyMarkedApk.kt 2>&1 | grep -v "^warning" || true
ls -la "$APK" "$OUT/marked.apk" | awk '{print $5, $9}'
"$J" -cp "$(cygpath -wp "$OUT/classes:$STD:$APKSIG")" VerifyMarkedApkKt "$(cygpath -w "$APK")" "$(cygpath -w "$OUT/marked.apk")" "$SLUG"
