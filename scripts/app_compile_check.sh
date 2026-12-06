#!/usr/bin/env bash
# Compiles the Android modules as Gradle does, each against the one before it, with the Compose and serialization
# plugins against the cached libraries, no Gradle: core, then the shared code (client/src/main/java and
# client/src/debug/java), then the administration app (admin/src/main/java), then any Kotlin of the drivers' app
# (app/src/main/java; today its manifest only). R and BuildConfig are generated from the names the code uses, one R per
# module as with android.nonTransitiveRClass, so a missing resource is NOT caught here (aapt does that in CI).
# Prints compiler errors, then the number of classes produced per module; exits 1 if any module failed to compile
# (audit 07 H-06: it always exited 0).
set +e
source "$(dirname "${BASH_SOURCE[0]}")/checks_lock.sh"
FAILED=0
C=~/.gradle/caches/modules-2/files-2.1
. "$(dirname "$0")/_env.sh"
J=$(sabbaq_java)
jar() { find $C/$1 -name "$2" | grep -v sources | head -1; }
cd "$(dirname "$0")/.."
SDK=$(grep sdk.dir local.properties | cut -d= -f2)
DECLARED=$(sabbaq_declared_versions "$PWD")
CP_C="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-script-runtime/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-reflect/1.6.10 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-coroutines-core-jvm-1.10.2.jar'):$(jar org.jetbrains.intellij.deps 'trove4j*.jar'):$(jar org.jetbrains/annotations/13.0 '*.jar')"
SER="$(jar org.jetbrains.kotlin/kotlin-serialization-compiler-plugin-embeddable/2.1.21 '*.jar')"
COMPOSE="$(jar org.jetbrains.kotlin/kotlin-compose-compiler-plugin-embeddable/2.1.21 '*.jar')"
T=$(mktemp -d)
LIBS=("$(cygpath -u "$SDK")/platforms/android-36/android.jar")
for dir in $(ls -d $C/androidx.* $C/org.maplibre.gl $C/org.jetbrains.kotlinx $C/org.jetbrains.kotlin $C/com.squareup.okhttp3 $C/com.squareup.okio $C/com.jakewharton.timber $C/com.google.android.libraries.identity.googleid $C/com.google.firebase $C/com.google.android.gms $C/com.google.android.play $C/com.google.guava 2>/dev/null); do
  for art in $(ls $dir 2>/dev/null); do
    [ -d "$dir/$art" ] || continue
    case "$art" in *compiler*|*gradle*|*daemon*|*scripting*|*build-tools*|*-test*|*junit*) continue ;; esac
    f=""
    # The version gradle/libs.versions.toml pins first, when cached; else the newest there (Gemini 279 #97).
    want=$(echo "$DECLARED" | awk -v k="$(basename $dir):$art" '$1==k{print $2}')
    for v in $want $(ls $dir/$art | sort -V -r); do
      [ -d "$dir/$art/$v" ] || continue
      f=$(find $dir/$art/$v \( -name "*.aar" -o -name "*.jar" \) | grep -v "sources\|javadoc" | head -1)
      [ -n "$f" ] && break
    done
    [ -n "$f" ] || continue
    case "$f" in
      *.aar) d="$T/lib/$(basename $dir)/$art"; mkdir -p "$d"; unzip -q -o -d "$d" "$f" classes.jar 2>/dev/null && [ -f "$d/classes.jar" ] && LIBS+=("$d/classes.jar") ;;
      *.jar) LIBS+=("$f") ;;
    esac
  done
done
mkdir -p "$T/stub" "$T/admin-stub"
# One R object from "kind name" lines on stdin.
r_object() {
  echo 'object R {'
  sort -u | awk '{ kinds[$1] = kinds[$1] "const val " $2 " = 0\n" } END { for (k in kinds) printf "object %s {\n%s}\n", k, kinds[k] }'
  echo '}'
}
# The shared code's R (app.sabbaq.R): what it uses itself and what the administration app takes from it by full name.
{
  echo 'package app.sabbaq'
  { grep -hoE "R\.[a-z]+\.[A-Za-z_0-9]+" -r client/src/main/java client/src/debug/java | grep -v "^R\.attr\." | sed 's/^R\.//; s/\./ /'
    grep -hoE "app\.sabbaq\.R\.[a-z]+\.[A-Za-z_0-9]+" -r admin/src/main/java app/src/main/java 2>/dev/null | sed 's/^app\.sabbaq\.R\.//; s/\./ /'
  } | r_object
  echo 'object BuildConfig { const val SIGNING_CERT_SHA256 = ""; const val ENGINE_CODE_PUBLIC_KEY = ""; const val GOOGLE_WEB_CLIENT_ID = ""'
  echo '  const val SUPABASE_ANON_KEY = ""; const val SUPABASE_URL = ""; const val FIREBASE_APP_ID = ""; const val FIREBASE_API_KEY = ""; const val FIREBASE_PROJECT_ID = ""; const val FIREBASE_SENDER_ID = ""; const val VERSION_CODE = 1; const val VERSION_NAME = "check"; const val DEBUG = true }'
} > "$T/stub/Generated.kt"
# The administration app's own R (app.sabbaq.admin.R): every name its code reaches without the shared prefix.
{
  echo 'package app.sabbaq.admin'
  grep -hoE "(^|[^.a-zA-Z_])R\.[a-z]+\.[A-Za-z_0-9]+" -r admin/src/main/java | sed 's/^[^R]*R\.//; s/\./ /' | r_object
} > "$T/admin-stub/Generated.kt"
echo "libs: ${#LIBS[@]}" >&2; CPW=""
for l in "${LIBS[@]}"; do CPW="$CPW;$(cygpath -m "$l")"; done
CORE_OUT=$(mktemp -d); CLIENT_OUT=$(mktemp -d); ADMIN_OUT=$(mktemp -d); APP_OUT=$(mktemp -d)
# Temp dirs go away on exit, except when app_unit_test.sh reuses the classes and libraries (EMIT_PATHS).
[ -n "${EMIT_PATHS:-}" ] || trap 'rm -rf "$T" "$CORE_OUT" "$CLIENT_OUT" "$ADMIN_OUT" "$APP_OUT"' EXIT
# compile <module> <out> <classpath> <compose:0|1> <sources...>
compile() {
  local module=$1 out=$2 cp=$3 compose=$4; shift 4
  local args="$T/$module-args.txt"
  {
    echo "-no-stdlib"; echo "-no-reflect"; echo "-jvm-target"; echo "17"; echo "-module-name"; echo "$module"
    echo "-Xplugin=$(cygpath -m "$SER")"
    [ "$compose" = 1 ] && echo "-Xplugin=$(cygpath -m "$COMPOSE")"
    echo "-cp"; echo "$cp"
    echo "-d"; echo "$(cygpath -m "$out")"
    for f in "$@"; do cygpath -m "$f"; done
  } > "$args"
  if "$J" -Xmx1200m -cp "$(cygpath -wp "$CP_C")" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler "@$(cygpath -m "$args")" > "$T/$module.log" 2>&1; then
    # The last version of this module that compiled, for the modules after it the next time it fails.
    rm -rf "$GOOD/$module"; mkdir -p "$GOOD/$module"; cp -r "$out/." "$GOOD/$module/"
  else
    FAILED=1; BROKEN="$BROKEN $module"
  fi
  grep -v "^warning" "$T/$module.log"
  echo "$module: $(find "$out" -name '*.class' | wc -l) classes"
}
# A module that failed leaves the ones after it nothing to compile against: they would report hundreds of errors of its
# making and hide their own (2026-12-05: the owner asked that one run show every failure). They compile instead against
# the last version of it that compiled, and say so; their errors are then their own.
GOOD=build/checks/last-good; BROKEN=""
classes_of() {
  local module=$1 out=$2
  if [[ " $BROKEN " != *" $module "* ]]; then cygpath -m "$out"; return; fi
  if [ -n "$(find "$GOOD/$module" -name '*.class' 2>/dev/null | head -1)" ]; then
    echo "NOTE: $module did not compile; the modules after it compile against its last version that did ($(date -r "$GOOD/$module" '+%Y-%m-%d %H:%M')), so their errors below are their own." >&2
    cygpath -m "$GOOD/$module"
  else
    echo "NOTE: $module did not compile and no earlier version is kept: the errors of the modules after it may be its own." >&2
    cygpath -m "$out"
  fi
}
mapfile -t CORE_SRC < <(find core/src/main/kotlin core/src/jvm/kotlin -name '*.kt')
compile core "$CORE_OUT" "${CPW:1}" 0 "${CORE_SRC[@]}"
mapfile -t CLIENT_SRC < <(find client/src/main/java client/src/debug/java -name '*.kt'; echo "$T/stub/Generated.kt")
CORE_CP=$(classes_of core "$CORE_OUT")
compile client "$CLIENT_OUT" "$CORE_CP${CPW}" 1 "${CLIENT_SRC[@]}"
CLIENT_CP=$(classes_of client "$CLIENT_OUT")
mapfile -t ADMIN_SRC < <(find admin/src/main/java core/src/replay/kotlin -name '*.kt'; echo "$T/admin-stub/Generated.kt")
compile admin "$ADMIN_OUT" "$CLIENT_CP;$CORE_CP${CPW}" 1 "${ADMIN_SRC[@]}"
mapfile -t APP_SRC < <(find app/src/main/java -name '*.kt' 2>/dev/null)
[ ${#APP_SRC[@]} -gt 0 ] && compile app "$APP_OUT" "$CLIENT_CP;$CORE_CP${CPW}" 1 "${APP_SRC[@]}"
# For scripts/app_unit_test.sh: where the classes went and the library classpath.
# Lines 5 and 6 are the work folders it leaves for the caller to delete.
# Line 7: the modules whose own code did not compile (their tests cannot run; the others' still do).
[ -n "${EMIT_PATHS:-}" ] && printf "%s\n%s\n%s\n%s\n%s\n%s\n%s\n" "$CORE_CP" "$CLIENT_CP" "${CPW:1}" "$(cygpath -m "$ADMIN_OUT")" "$T" "$APP_OUT" "${BROKEN# }" > "$EMIT_PATHS"
exit $FAILED
