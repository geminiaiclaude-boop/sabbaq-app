#!/usr/bin/env bash
# Runs the Android modules' JVM unit tests without Gradle, as CI's testDebugUnitTest does: the shared code's
# (client/src/test) and the administration app's (admin/src/test), each from its module folder and against the real
# android.jar stubs, so a test that reaches an Android API fails here exactly as it fails in CI. Prints JUnit's summary
# per module; exit code 1 if any fails. MODULES="client" or "admin" runs one of them.
set -u
cd "$(dirname "$0")/.."
C=~/.gradle/caches/modules-2/files-2.1
. scripts/_env.sh
J=$(sabbaq_java)
jar() { find $C/$1 -name "$2" | grep -v sources | head -1; }
P=$(mktemp)
# Every folder the compile check leaves goes on exit, whatever happens (audit 07 H-06: the classes, the libraries'
# jars and the stubs stayed in /tmp after each run).
cleanup() { [ -s "$P" ] && sed -n '1p;2p;4p;5p;6p' "$P" | while read -r d; do [ -n "$d" ] && rm -rf "$d"; done; rm -rf "${WORK:-}" "$P" "$P.log"; }
trap cleanup EXIT
# The compiler's own result decides; a crashed JVM prints no «: error:» line.
if ! EMIT_PATHS="$P" bash scripts/app_compile_check.sh > "$P.log" 2>&1 || [ ! -s "$P" ]; then
  grep ": error:" "$P.log" || tail -20 "$P.log"; echo "the modules do not compile"; exit 1
fi
CORE_OUT=$(sed -n 1p "$P"); CLIENT_OUT=$(sed -n 2p "$P"); LIBS=$(sed -n 3p "$P"); ADMIN_OUT=$(sed -n 4p "$P")
JUNIT="$(cygpath -m "$(jar junit/junit/4.13.2 'junit-4.13.2.jar')");$(cygpath -m "$(jar org.hamcrest/hamcrest-core '*.jar')")"
CP_C="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-stdlib/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-script-runtime/2.1.21 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-reflect/1.6.10 '*.jar'):$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/2.1.21 '*.jar'):$(jar org.jetbrains.kotlinx 'kotlinx-coroutines-core-jvm-1.10.2.jar'):$(jar org.jetbrains.intellij.deps 'trove4j*.jar'):$(jar org.jetbrains/annotations/13.0 '*.jar')"
SER="$(jar org.jetbrains.kotlin/kotlin-serialization-compiler-plugin-embeddable/2.1.21 '*.jar')"
COMPOSE="$(jar org.jetbrains.kotlin/kotlin-compose-compiler-plugin-embeddable/2.1.21 '*.jar')"
WORK=$(mktemp -d)
RES="$(cygpath -m "$PWD/core/src/main/resources")"
STATUS=0
# run_module <module> <its classes> <classpath before them>
run_module() {
  local module=$1 own=$2 deps=$3
  local out="$WORK/$module" args="$WORK/$module.args"
  mkdir -p "$out"
  {
    echo "-no-stdlib"; echo "-no-reflect"; echo "-jvm-target"; echo "17"; echo "-module-name"; echo "$module"
    echo "-Xfriend-paths=$own"
    echo "-Xplugin=$(cygpath -m "$SER")"; echo "-Xplugin=$(cygpath -m "$COMPOSE")"
    echo "-cp"; echo "$own;$deps;$LIBS;$JUNIT"
    echo "-d"; echo "$(cygpath -m "$out")"
    find $module/src/test -name '*.kt' | while read -r f; do cygpath -m "$f"; done
  } > "$args"
  # The compiler's exit code, not a word in its output (a path with «exception» in it failed the run).
  if ! "$J" -Xmx1200m -cp "$(cygpath -wp "$CP_C")" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler "@$(cygpath -m "$args")" > "$WORK/$module.compile" 2>&1; then
    grep -v "^warning" "$WORK/$module.compile"; echo "$module: tests do not compile"; STATUS=1; return
  fi
  local classes
  classes=$(cd "$out" && find . -name '*Test.class' | grep -v '\$' | sed 's|^\./||; s|\.class$||; s|/|.|g' | sort)
  # No test class built is a failure, never «OK (0 tests)» (Gemini 279 #222).
  if [ -z "$classes" ]; then echo "$module: no test class was built"; STATUS=1; return; fi
  cp -r $module/src/test/resources/. "$out"/ 2>/dev/null
  # As Gradle runs them: from the module folder, with the JVM pinned to Arabic (the module's build.gradle.kts).
  (cd $module && "$J" -Xmx700m -Duser.language=ar -Duser.country=SA -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 \
    -cp "$(cygpath -m "$out");$own;$deps;$RES;$LIBS;$JUNIT" org.junit.runner.JUnitCore $classes) > "$WORK/$module.run" 2>&1 || STATUS=1
  cp "$WORK/$module.run" "/tmp/$module-unit.run" 2>/dev/null
  echo "== $module"
  # The assertion's own message too (it was cut, so each failure needed another run to be read).
  grep -E "^[0-9]+\) |^Tests run|^OK|^\s+at app\.sabbaq|^(java|org\.junit|kotlin|junit)\.[A-Za-z.]*(Error|Exception|Failure)" "$WORK/$module.run" | cut -c1-400 | head -120
}
for m in ${MODULES:-client admin}; do
  case $m in
    client) run_module client "$CLIENT_OUT" "$CORE_OUT" ;;
    admin) run_module admin "$ADMIN_OUT" "$CLIENT_OUT;$CORE_OUT" ;;
  esac
done
exit $STATUS
