"""Checks the Android modules' resources without Gradle.

The shared code (:client) holds the resources both apps use; the administration app (:admin) holds its own; the
drivers' app (:app) has a manifest only. Each module has its own R (android.nonTransitiveRClass).
1. Every R.<type>.<name> in a module's Kotlin exists in that module's res, every app.sabbaq.R.<type>.<name> in the
   shared res, and every @<type>/<name> in a module's XML or manifest in what its APK merges (its own res and the
   shared res).
2. No name is defined in both the shared and the administration res: the merged APK would silently keep one of them.
3. Each module's values/strings.xml and values-ar/strings.xml have the same keys and the same format placeholders
   (%1$d, %s ...) per key, and the same plural names.
4. aapt2 compiles every resource file (syntax, escaping, unknown tags).
Exit code 0 when all pass; problems are printed one per line.
"""
import glob
import os
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
CLIENT_RES = os.path.join(ROOT, "client", "src", "main", "res")
ADMIN_RES = os.path.join(ROOT, "admin", "src", "main", "res")
problems = []


def defined(res):
    names = {}
    for d in os.listdir(res):
        kind = d.split("-")[0]
        path = os.path.join(res, d)
        if kind == "values":
            for f in glob.glob(os.path.join(path, "*.xml")):
                for el in ET.parse(f).getroot():
                    n = el.get("name")
                    if not n:
                        continue
                    t = el.tag
                    if t == "item":
                        t = el.get("type") or "item"
                    if t == "string-array":
                        t = "array"
                    names.setdefault(t, set()).add(n.replace(".", "_"))
        else:
            for f in os.listdir(path):
                names.setdefault(kind, set()).add(f.split(".")[0])
    return names


def merged(*sets):
    out = {}
    for s in sets:
        for k, v in s.items():
            out.setdefault(k, set()).update(v)
    return out


def strings(path):
    out, plurals = {}, set()
    for el in ET.parse(path).getroot():
        if el.tag == "string":
            out[el.get("name")] = "".join(el.itertext())
        elif el.tag == "plurals":
            plurals.add(el.get("name"))
            for item in el:
                out[el.get("name") + ":" + item.get("quantity")] = "".join(item.itertext())
    return out, plurals


def kotlin(*dirs):
    return [f for d in dirs for f in glob.glob(os.path.join(ROOT, *d.split("/"), "**", "*.kt"), recursive=True)]


def check_code(files, own, shared):
    for f in files:
        text = open(f, encoding="utf-8").read()
        rel = os.path.relpath(f, ROOT)
        # Unqualified R is the module's own; app.sabbaq.R.* reaches the shared resources from the administration app.
        for kind, name in re.findall(r"(?<![A-Za-z0-9_.])R\.([a-z]+)\.([A-Za-z0-9_]+)", text):
            if name not in own.get(kind, set()):
                problems.append(f"missing R.{kind}.{name} used in {rel}")
        if own is not shared:
            for kind, name in re.findall(r"\bapp\.sabbaq\.R\.([a-z]+)\.([A-Za-z0-9_]+)", text):
                if name not in shared.get(kind, set()):
                    problems.append(f"missing app.sabbaq.R.{kind}.{name} used in {rel}")


def check_xml(files, available):
    for f in files:
        if not os.path.exists(f):
            continue
        text = open(f, encoding="utf-8").read()
        for kind, name in re.findall(r"@(string|drawable|mipmap|font|xml|color|style|raw|plurals|dimen)/([A-Za-z0-9_.]+)", text):
            # «@android:string/…» never matches the pattern (the colon); a name of ours with «android» in it is checked
            # like any other (audit 07 M-01: it was skipped).
            if kind == "style":
                continue
            if name.replace(".", "_") not in available.get(kind, set()):
                problems.append(f"missing @{kind}/{name} referenced in {os.path.relpath(f, ROOT)}")


def check_languages(res, label):
    en, en_pl = strings(os.path.join(res, "values", "strings.xml"))
    ar, ar_pl = strings(os.path.join(res, "values-ar", "strings.xml"))
    for k in sorted(set(en) - set(ar)):
        if ":" not in k:
            problems.append(f"{label}: string {k} has no Arabic")
    for k in sorted(set(ar) - set(en)):
        if ":" not in k:
            problems.append(f"{label}: string {k} exists only in Arabic")
    for p in sorted(en_pl ^ ar_pl):
        problems.append(f"{label}: plural {p} not in both languages")
    # «%%» is a literal percent sign, read first so «90%% faster» is no «% f» placeholder.
    fmt = re.compile(r"%%|%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[sdfxXc]")
    for k in set(en) & set(ar):
        if ":" in k:
            continue
        a = sorted(m.group(0) for m in fmt.finditer(en[k]) if m.group(0) != "%%")
        b = sorted(m.group(0) for m in fmt.finditer(ar[k]) if m.group(0) != "%%")
        if a != b:
            problems.append(f"{label}: string {k}: placeholders differ en={a} ar={b}")
    # A plural's placeholders, over all its quantities (audit 07 M-01: plurals were not compared; one Arabic quantity
    # may leave the number out, «يوم واحد», so the set of every quantity is what must match).
    for p in en_pl & ar_pl:
        a = sorted({m.group(0) for k, v in en.items() if k.startswith(p + ":") for m in fmt.finditer(v) if m.group(0) != "%%"})
        b = sorted({m.group(0) for k, v in ar.items() if k.startswith(p + ":") for m in fmt.finditer(v) if m.group(0) != "%%"})
        if a != b:
            problems.append(f"{label}: plural {p}: placeholders differ en={a} ar={b}")
    return len(en), len(ar)


client = defined(CLIENT_RES)
admin = defined(ADMIN_RES)
for kind in sorted(set(client) & set(admin)):
    for name in sorted(client[kind] & admin[kind]):
        problems.append(f"{kind} {name} is defined in both client and admin res")

check_code(kotlin("client/src/main/java", "client/src/debug/java"), client, client)
check_code(kotlin("admin/src/main/java"), admin, client)
check_xml(glob.glob(os.path.join(CLIENT_RES, "**", "*.xml"), recursive=True), client)
check_xml(glob.glob(os.path.join(ADMIN_RES, "**", "*.xml"), recursive=True) +
          [os.path.join(ROOT, "admin", "src", "main", "AndroidManifest.xml")], merged(client, admin))
check_xml([os.path.join(ROOT, "app", "src", "main", "AndroidManifest.xml"),
           os.path.join(ROOT, "app", "src", "debug", "AndroidManifest.xml")], client)
counts = {"client": check_languages(CLIENT_RES, "client"), "admin": check_languages(ADMIN_RES, "admin")}

sdk = None
lp = os.path.join(ROOT, "local.properties")
if os.path.exists(lp):
    for line in open(lp, encoding="utf-8"):
        if line.startswith("sdk.dir="):
            sdk = line.split("=", 1)[1].strip().replace("\\:", ":").replace("\\\\", "\\")
# The SDK from local.properties, else the environment, and aapt2 with or without .exe (audit 07 M-01: Windows only).
sdk = sdk or os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
aapt2 = sorted(glob.glob(os.path.join(sdk or "", "build-tools", "*", "aapt2.exe")) +
               glob.glob(os.path.join(sdk or "", "build-tools", "*", "aapt2")))
if not aapt2:
    problems.append("aapt2 not found; resource syntax not compiled")
else:
    for res in (CLIENT_RES, ADMIN_RES):
        with tempfile.TemporaryDirectory() as out:
            r = subprocess.run([aapt2[-1], "compile", "--dir", res, "-o", os.path.join(out, "res.zip")],
                               capture_output=True, text=True, encoding="utf-8", errors="replace")
            if r.returncode != 0:
                problems += ["aapt2: " + l for l in (r.stderr or r.stdout).splitlines() if l.strip()]

for p in problems:
    print(p)
print("resource check: %d problem(s); %s" % (len(problems),
      ", ".join("%s %d en / %d ar strings" % (m, en, ar) for m, (en, ar) in counts.items())))
sys.exit(1 if problems else 0)
