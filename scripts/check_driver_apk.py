"""Opens a built drivers' APK and fails if anything of the administration app is inside it (owner, 2026-11-23: the
drivers' app ships without the panel). Source checks (DriverWithoutAdminTest) prove the code; this proves the artefact.

Looked for in every classes*.dex and in resources.arsc:
- the administration's classes (Lapp/sabbaq/admin/, Lapp/sabbaq/ui/admin/; a debug build keeps class names),
- the server functions only the administration app calls (admin_* names written in admin/src/main and nowhere in the
  shared code), which stay as string constants even after R8 renames every class,
- the administration's own string resources (ad_*/adm_* names and their English text).
Usage: python scripts/check_driver_apk.py <app.apk> [...]. Exit 0 when clean, 1 with every hit printed.
"""
import glob
import os
import re
import sys
import zipfile

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")


def sources(*dirs):
    text = ""
    for d in dirs:
        for f in glob.glob(os.path.join(ROOT, d, "**", "*.kt"), recursive=True):
            text += open(f, encoding="utf-8").read() + "\n"
    return text


def admin_only_functions():
    admin = set(re.findall(r'"(admin_[a-z0-9_]+)"', sources("admin/src/main/java")))
    shared = set(re.findall(r'"(admin_[a-z0-9_]+)"', sources("client/src/main/java", "core/src")))
    return sorted(admin - shared)


def admin_strings():
    xml = open(os.path.join(ROOT, "admin", "src", "main", "res", "values", "strings.xml"), encoding="utf-8").read()
    names = re.findall(r'<(?:string|plurals) name="((?:ad|adm)_[a-z0-9_]+)"', xml)
    # Long English texts only: short ones («Save», «Drivers») are words the drivers' app has too.
    texts = [t for t in re.findall(r'<string name="(?:ad|adm)_[a-z0-9_]+">([^<]{40,})</string>', xml) if "%" not in t and "\\" not in t]
    return names, texts


def check(apk, functions, names, texts):
    hits = []
    with zipfile.ZipFile(apk) as z:
        dex = b"".join(z.read(n) for n in z.namelist() if re.match(r"classes\d*\.dex$", n))
        arsc = z.read("resources.arsc") if "resources.arsc" in z.namelist() else b""
    if not dex:
        return ["no classes.dex in the APK"]
    for marker in (b"Lapp/sabbaq/admin/", b"Lapp/sabbaq/ui/admin/"):
        if marker in dex:
            hits.append("class package %s" % marker.decode())
    for f in functions:
        if f.encode() in dex:
            hits.append("admin server function %s" % f)
    for n in names:
        if n.encode() in arsc:
            hits.append("admin string resource %s" % n)
    for t in texts:
        if t.encode("utf-8") in arsc or t.encode("utf-16-le") in arsc:
            hits.append("admin string text %r" % t[:60])
    return hits


def main(paths):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    if not paths:
        print("usage: check_driver_apk.py <app.apk> [...]")
        return 2
    functions = admin_only_functions()
    names, texts = admin_strings()
    # The check means nothing without what it looks for.
    if len(functions) < 50 or len(names) < 500 or len(texts) < 50:
        print("too little to look for: %d functions, %d names, %d texts" % (len(functions), len(names), len(texts)))
        return 1
    status = 0
    for apk in paths:
        hits = check(apk, functions, names, texts)
        for h in hits:
            print("%s: %s" % (apk, h))
        print("%s: %s (%d functions, %d names, %d texts looked for)" % (
            apk, "CLEAN" if not hits else "%d hit(s)" % len(hits), len(functions), len(names), len(texts)))
        status |= 1 if hits else 0
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
