# Shared by the local check scripts (Gemini 279 #97): the Java to run and the library versions the build declares.
# Sourced, never run: `. "$(dirname "$0")/_env.sh"`.

# The Java: $JAVA, then $JAVA_HOME, then the one on PATH, then the JRE kept with the owner's tools.
sabbaq_java() {
  if [ -n "${JAVA:-}" ] && [ -x "$JAVA" ]; then echo "$JAVA"; return; fi
  for j in "${JAVA_HOME:-}/bin/java.exe" "${JAVA_HOME:-}/bin/java"; do
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$j" ]; then echo "$j"; return; fi
  done
  if command -v java >/dev/null 2>&1; then command -v java; return; fi
  ls ~/Desktop/apk-analysis/tools/jre/*/bin/java.exe 2>/dev/null | head -1
}

# «group:artifact version» for each library gradle/libs.versions.toml pins (a BOM's members have none).
sabbaq_declared_versions() {
  python3 - "$1/gradle/libs.versions.toml" <<'PY' 2>/dev/null || python - "$1/gradle/libs.versions.toml" <<'PY'
import re, sys
text = open(sys.argv[1], encoding="utf-8").read()
versions = dict(re.findall(r'^([A-Za-z0-9_-]+)\s*=\s*"([^"]+)"', text.split("[libraries]")[0], re.M))
for module, rest in re.findall(r'module\s*=\s*"([^"]+)"([^}]*)}', text):
    ref = re.search(r'version\.ref\s*=\s*"([^"]+)"', rest)
    fixed = re.search(r'version\s*=\s*"([^"]+)"', rest)
    v = versions.get(ref.group(1)) if ref else (fixed.group(1) if fixed else None)
    if v: print(module, v)
PY
import re, sys
text = open(sys.argv[1], encoding="utf-8").read()
versions = dict(re.findall(r'^([A-Za-z0-9_-]+)\s*=\s*"([^"]+)"', text.split("[libraries]")[0], re.M))
for module, rest in re.findall(r'module\s*=\s*"([^"]+)"([^}]*)}', text):
    ref = re.search(r'version\.ref\s*=\s*"([^"]+)"', rest)
    fixed = re.search(r'version\s*=\s*"([^"]+)"', rest)
    v = versions.get(ref.group(1)) if ref else (fixed.group(1) if fixed else None)
    if v: print(module, v)
PY
}
