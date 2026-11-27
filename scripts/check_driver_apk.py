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


# The «admin_…» words the shared code may carry, each for a reason (audit 07 H-04: subtracting whatever the shared code
# held hid any function that moved there). Settings and fields the drivers' app reads, and the three server functions of
# the administration's file cleanup that still live in SupabaseClient.
SHARED_ADMIN_WORDS = {
    "admin_account", "admin_level", "admin_reaction", "admin_read_at", "admin_whatsapp", "admin_support_cleanup_at", "admin_receipt_cleanup_at",
    "admin_clear_file", "admin_support_orphans", "admin_receipt_orphans",
}


def admin_only_functions():
    admin = set(re.findall(r'"(admin_[a-z0-9_]+)"', sources("admin/src/main/java")))
    shared = set(re.findall(r'"(admin_[a-z0-9_]+)"', sources("client/src/main/java", "core/src")))
    unexpected = sorted(shared - SHARED_ADMIN_WORDS)
    if unexpected:
        sys.exit("the shared code names administration words no one allowed: " + ", ".join(unexpected))
    return sorted(admin - SHARED_ADMIN_WORDS)


def admin_strings():
    xml = open(os.path.join(ROOT, "admin", "src", "main", "res", "values", "strings.xml"), encoding="utf-8").read()
    # Every resource of the administration app (audit 07 H-04: only ad_/adm_ were read, so admin_*, jr_* and pl_* passed);
    # resource_check.py keeps the two modules' names apart, so none of these is a drivers' resource.
    names = [n for n in re.findall(r'<(?:string|plurals) name="([a-z0-9_]+)"', xml) if len(n) >= 4]
    # Long English texts only: short ones («Save», «Drivers») are words the drivers' app has too.
    texts = [t for t in re.findall(r'<string name="[a-z0-9_]+">([^<]{40,})</string>', xml) if "%" not in t and "\\" not in t]
    return names, texts


def check(apk, functions, names, texts):
    hits = []
    with zipfile.ZipFile(apk) as z:
        dex = b"".join(z.read(n) for n in z.namelist() if re.match(r"classes\d*\.dex$", n))
        arsc = z.read("resources.arsc") if "resources.arsc" in z.namelist() else b""
        # The administration's ready-made zone list is its asset only.
        hits.extend("admin asset %s" % n for n in z.namelist() if n.startswith("assets/zones/"))
    if not dex:
        return ["no classes.dex in the APK"]
    for marker in (b"Lapp/sabbaq/admin/", b"Lapp/sabbaq/ui/admin/"):
        if marker in dex:
            hits.append("class package %s" % marker.decode())
    for f in functions:
        if f.encode() in dex:
            hits.append("admin server function %s" % f)
    for n in names:
        # A whole key of the resource table, not a piece of a longer one.
        if re.search(rb"(?<![a-z0-9_])" + re.escape(n.encode()) + rb"(?![a-z0-9_])", arsc):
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
