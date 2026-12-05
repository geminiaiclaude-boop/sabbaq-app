"""Opens a built drivers' APK and fails if anything of the administration app is inside it (owner, 2026-11-23: the
drivers' app ships without the panel). Source checks (DriverWithoutAdminTest) prove the code; this proves the artefact.

Read with the standard library only (audit 25 H-02/H-03, §9.1), from the parsed structures rather than raw bytes:
- every classes*.dex: its class list (no app.sabbaq.admin / ui.admin class, no app class named for the administration),
  its method names (the administration's network and session calls), its strings (every server function the
  administration app names, its source-file names, which -keepattributes SourceFile keeps through R8);
- resources.arsc's string pools: every resource name of the administration app, and its English and Arabic texts
  (each placeholder-free span of 36 characters or more, escapes decoded);
- the binary AndroidManifest.xml: the drivers' package, and no administration component;
- assets/, res/ and META-INF/: no administration asset or file; the ART baseline profile: no administration class.
Usage: python scripts/check_driver_apk.py <app.apk> [...]. Exit 0 when clean, 1 with every hit printed, 2 on bad use.
"""
import glob
import os
import re
import struct
import sys
import xml.etree.ElementTree as ET  # the repository's own resource files, never input from outside
import zipfile
import zlib

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")

# The «admin_…» words the shared code may carry, each for a reason (audit 07 H-04: subtracting whatever the shared code
# held hid any function that moved there; audit 25 C-01). Fields and refusals the drivers' app reads, and the map tag.
SHARED_ADMIN_WORDS = {"admin_account", "admin_level", "admin_reaction", "admin_read_at", "admin_whatsapp"}

# The administration's calls and steps by name: none of them may be a method of the drivers' app (audit 23, 24, 25 H-03).
FORBIDDEN_METHODS = {
    "adminRpc", "adminRead", "adminAccess", "adminDeleteFile", "adminDeleteDriverFiles", "adminDeleteSupportOrphans",
    "adminDeleteReceiptOrphans", "restoreAdminSession", "persistAdminSession", "isAdminToken", "downloadReceipt",
    "receiptOrphanPaths", "checkAdmin", "completeAdminLogin", "getSupportCleanupAtMs", "setSupportCleanupAtMs",
}
# Exact strings that only the administration app has (its package, components and role check).
FORBIDDEN_STRINGS = {
    "is_admin", "not_admin", "app.sabbaq.admin", "app.sabbaq.admin.debug", "app.sabbaq.admin.AdminApp",
    "app.sabbaq.admin.AdminActivity", "app.sabbaq.admin.AdminInboxJob",
}
# The administration's sample replay and profile gate (core/src/replay, audit 23 A-09): never compiled into the
# drivers' app; a class or source-file name of theirs in its dex means the folder was wired into it.
REPLAY_CLASSES = {"Lapp/sabbaq/core/engine/SampleReplay;", "Lapp/sabbaq/core/engine/ProfileGate;"}
REPLAY_SOURCES = {"SampleReplay.kt", "ProfileGate.kt"}
ADMIN_COMPONENT = re.compile(r"app\.sabbaq\.(ui\.)?admin\b|\bAdmin(Activity|App|InboxJob)\b")
FMT = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXc]|%%")


def kt_sources(*dirs):
    out = []
    for d in dirs:
        for f in sorted(glob.glob(os.path.join(ROOT, d, "**", "*.kt"), recursive=True)):
            with open(f, encoding="utf-8") as fh:
                out.append((os.path.basename(f), fh.read()))
    return out


def unescape(s):
    s = s.strip()
    if len(s) >= 2 and s[0] == '"' and s[-1] == '"':
        s = s[1:-1]
    for old, new in (("\\'", "'"), ('\\"', '"'), ("\\n", "\n"), ("\\t", "\t"), ("\\\\", "\\")):
        s = s.replace(old, new)
    return s


def signatures():
    admin = kt_sources("admin/src/main/java")
    text = "\n".join(src for _, src in admin)
    shared = "\n".join(src for _, src in kt_sources("client/src/main/java", "core/src"))
    words = set(re.findall(r'"(admin_[a-z0-9_]+)"', shared))
    unexpected = sorted(words - SHARED_ADMIN_WORDS)
    if unexpected:
        sys.exit("the shared code names administration words no one allowed: " + ", ".join(unexpected))
    functions = set(re.findall(r'"(admin_[a-z0-9_]+)"', text)) - SHARED_ADMIN_WORDS
    # A function the administration calls through adminRpc is the administration's only if the drivers' code does not
    # call it too (maintenance_notice is read by both: the drivers see the notice, the administration edits it).
    driver_calls = set(re.findall(r'rpc\w*\(\s*"([a-z0-9_]+)"', shared))
    functions |= set(re.findall(r'adminRpc\(\s*"([a-z0-9_]+)"', text)) - driver_calls
    # Source names the shared code does not also have (a same-named file there is its own, not a leak).
    shared_names = {n for n, _ in kt_sources("client/src/main/java", "core/src")}
    source_files = sorted({n for n, _ in admin} - shared_names)
    names, spans = set(), set()
    for lang in ("values", "values-ar"):
        path = os.path.join(ROOT, "admin", "src", "main", "res", lang, "strings.xml")
        for el in ET.parse(path).getroot():
            name = el.get("name")
            # Every resource of the administration app; resource_check.py keeps the two modules' names apart.
            if name and el.tag in ("string", "plurals", "string-array") and len(name) >= 4:
                names.add(name)
            values = ["".join(el.itertext())] if el.tag == "string" else ["".join(i.itertext()) for i in el]
            for v in values:
                for seg in (x.strip() for x in FMT.split(unescape(v))):
                    if len(seg) >= 36:
                        spans.add(seg)
    assets_root = os.path.join(ROOT, "admin", "src", "main", "assets")
    assets = sorted("assets/" + os.path.relpath(os.path.join(r, f), assets_root).replace("\\", "/")
                    for r, _, fs in os.walk(assets_root) for f in fs)
    return {"functions": sorted(functions | FORBIDDEN_STRINGS), "source_files": source_files,
            "names": sorted(names), "texts": sorted(spans), "assets": assets}


def uleb128(data, pos):
    result = shift = 0
    while True:
        b = data[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not b & 0x80:
            return result, pos
        shift += 7


def parse_dex(data):
    """The strings, class descriptors and method names of one DEX file."""
    if len(data) < 112 or not data.startswith(b"dex\n"):
        raise ValueError("not a DEX file")
    (string_n, string_off, type_n, type_off, _p, _po, _f, _fo, method_n, method_off, class_n, class_off) = \
        struct.unpack_from("<12I", data, 56)
    strings = []
    for i in range(string_n):
        off = struct.unpack_from("<I", data, string_off + i * 4)[0]
        _, pos = uleb128(data, off)
        end = data.find(b"\x00", pos)
        strings.append(data[pos:end if end >= 0 else len(data)].decode("utf-8", errors="replace"))
    types = [strings[struct.unpack_from("<I", data, type_off + i * 4)[0]] for i in range(type_n)]
    classes = {types[struct.unpack_from("<I", data, class_off + i * 32)[0]] for i in range(class_n)}
    methods = {strings[struct.unpack_from("<I", data, method_off + i * 8 + 4)[0]] for i in range(method_n)}
    return set(strings), classes, methods


def string_pools(blob):
    """Every string of every RES_STRING_POOL chunk in resources.arsc or a binary XML."""
    out = set()

    def walk(start, end):
        pos = start
        while pos + 8 <= end:
            ctype, header, size = struct.unpack_from("<HHI", blob, pos)
            if size < 8 or pos + size > end:
                return
            if ctype == 0x0001 and header >= 28:
                count, _styles, flags, strings_start, _ = struct.unpack_from("<5I", blob, pos + 8)
                utf8 = bool(flags & 0x100)
                for i in range(count):
                    if pos + header + (i + 1) * 4 > pos + size:
                        break
                    p = pos + strings_start + struct.unpack_from("<I", blob, pos + header + i * 4)[0]
                    try:
                        if utf8:
                            p += 2 if blob[p] & 0x80 else 1
                            if blob[p] & 0x80:
                                n = ((blob[p] & 0x7F) << 8) | blob[p + 1]
                                p += 2
                            else:
                                n = blob[p]
                                p += 1
                            out.add(blob[p:p + n].decode("utf-8", errors="replace"))
                        else:
                            n = struct.unpack_from("<H", blob, p)[0]
                            p += 2
                            if n & 0x8000:
                                n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", blob, p)[0]
                                p += 2
                            out.add(blob[p:p + n * 2].decode("utf-16-le", errors="replace"))
                    except (IndexError, struct.error):
                        continue
            elif ctype in (0x0002, 0x0003, 0x0200):
                walk(pos + header, pos + size)
            pos += size

    walk(0, len(blob))
    return out


def profile_text(blob):
    """An ART profile with its compressed parts expanded, to look for class names in it."""
    parts = [blob]
    for i in range(len(blob) - 1):
        if blob[i] == 0x78 and blob[i + 1] in (0x01, 0x5E, 0x9C, 0xDA):
            try:
                parts.append(zlib.decompressobj().decompress(blob[i:]))
            except zlib.error:
                pass
    return b"\n".join(parts)


def check_dexes(blobs, sig):
    """The class lists, method names and strings of [blobs] (dex files): what R8 keeps of the administration."""
    strings, classes, methods = set(), set(), set()
    for blob in blobs:
        s, c, m = parse_dex(blob)
        strings |= s
        classes |= c
        methods |= m
    hits = ["admin class %s" % c for c in sorted(classes)
            if c.startswith(("Lapp/sabbaq/admin/", "Lapp/sabbaq/ui/admin/")) or
            # «admin» as a name part (AdminX, adminY, a package «admin»), never letters inside a word («loadMine»).
            (c.startswith("Lapp/sabbaq/") and re.search(r"(?:^|[/$_.])[Aa]dmin|Admin", c))]
    hits += ["admin method %s" % m for m in sorted(FORBIDDEN_METHODS & methods)]
    hits += ["replay class %s" % c for c in sorted(classes) if c in REPLAY_CLASSES or c.startswith(tuple(r[:-1] + "$" for r in REPLAY_CLASSES))]
    hits += ["replay source file %s" % f for f in sorted(REPLAY_SOURCES & strings)]
    hits += ["admin server function or marker %s" % f for f in sig["functions"] if f in strings]
    hits += ["admin source file %s" % f for f in sig["source_files"] if f in strings]
    return hits


def load_alignments(so):
    """The alignments of an ELF library's loadable segments (PT_LOAD), or None when [so] is no ELF file."""
    if so[:4] != b"\x7fELF":
        return None
    is64 = so[4] == 2
    if is64:
        phoff, = struct.unpack_from("<Q", so, 0x20)
        phentsize, phnum = struct.unpack_from("<HH", so, 0x36)
    else:
        phoff, = struct.unpack_from("<I", so, 0x1C)
        phentsize, phnum = struct.unpack_from("<HH", so, 0x2A)
    out = []
    for i in range(phnum):
        at = phoff + i * phentsize
        if struct.unpack_from("<I", so, at)[0] != 1:
            continue
        out.append(struct.unpack_from("<Q", so, at + 48)[0] if is64 else struct.unpack_from("<I", so, at + 28)[0])
    return out


def check_page_size(z, entries):
    """
    Every 64-bit ARM library loads on a phone with 16 KB memory pages (Android 15+; Gemini 279 #36): its loadable
    segments are aligned to 16 KB at least. The libraries are stored compressed (useLegacyPackaging, owner 2026-10-30)
    and extracted at install, so the ELF alignment is what such a phone needs. Phones with 16 KB pages are all 64-bit;
    the 32-bit library (libmaplibre, 4 KB in 2.0.4) never runs on one.
    """
    hits = []
    for name in entries:
        if not (name.startswith("lib/arm64-v8a/") and name.endswith(".so")):
            continue
        aligns = load_alignments(z.read(name))
        if aligns is None:
            hits.append("%s is no ELF library" % name)
        elif not aligns or min(aligns) < 16384:
            hits.append("%s loads with %s-byte alignment: not on 16 KB page phones" % (name, min(aligns) if aligns else 0))
    return hits


def check(apk, sig):
    hits = []
    with zipfile.ZipFile(apk) as z:
        entries = z.namelist()
        hits += ["admin asset %s" % a for a in sig["assets"] if a in entries]
        hits += ["admin file %s" % e for e in entries
                 if e.startswith(("assets/", "res/", "META-INF/")) and "admin" in e.lower()]
        if "AndroidManifest.xml" not in entries:
            hits.append("no AndroidManifest.xml")
        else:
            manifest = string_pools(z.read("AndroidManifest.xml"))
            if not manifest & {"app.sabbaq.driver", "app.sabbaq.driver.debug"}:
                hits.append("the manifest is not the drivers' app (app.sabbaq.driver)")
            hits += ["manifest names %r" % s for s in sorted(manifest) if ADMIN_COMPONENT.search(s)]
        hits += check_page_size(z, entries)
        dexes = [n for n in entries if re.match(r"classes\d*\.dex$", n)]
        if not dexes:
            return hits + ["no classes.dex in the APK"]
        hits += check_dexes([z.read(n) for n in dexes], sig)
        if "resources.arsc" not in entries:
            hits.append("no resources.arsc")
        else:
            pool = string_pools(z.read("resources.arsc"))
            hits += ["admin string resource %s" % n for n in sig["names"] if n in pool]
            long_pool = [s for s in pool if len(s) >= 36]
            hits += ["admin string text %r" % t[:60] for t in sig["texts"] if any(t in s for s in long_pool)]
        for prof in ("assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"):
            if prof in entries:
                text = profile_text(z.read(prof))
                hits += ["%s names %s" % (prof, m.decode()) for m in (b"app/sabbaq/admin", b"app/sabbaq/ui/admin", b"AdminActivity")
                         if m in text]
    return hits


def main(paths):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    if not paths:
        print("usage: check_driver_apk.py <app.apk> [...] | --dex <R8 output folder>")
        return 2
    # The R8 release dex of a pull request (audit 25 H-04): no signing key there, so no release APK; its code is checked.
    if paths[0] == "--dex":
        if len(paths) != 2 or not os.path.isdir(paths[1]):
            print("--dex needs one folder")
            return 2
        blobs = [open(f, "rb").read() for f in sorted(glob.glob(os.path.join(paths[1], "**", "classes*.dex"), recursive=True))]
        if not blobs:
            print("no classes*.dex under %s" % paths[1])
            return 1
        sig = signatures()
        hits = check_dexes(blobs, sig)
        for h in hits:
            print("%s: %s" % (paths[1], h))
        print("%s: %s (%d dex)" % (paths[1], "CLEAN" if not hits else "%d hit(s)" % len(hits), len(blobs)))
        return 1 if hits else 0
    # A pattern no file matched reaches here as written (audit 25 N-04): that is a missing build, said plainly.
    missing = [p for p in paths if not os.path.isfile(p)]
    if missing:
        print("no such APK: " + ", ".join(missing))
        return 1
    sig = signatures()
    # The check means nothing without what it looks for.
    floors = {"functions": 100, "names": 800, "texts": 300, "source_files": 60, "assets": 1}
    short = {k: len(sig[k]) for k, n in floors.items() if len(sig[k]) < n}
    if short:
        print("too little to look for: %s" % short)
        return 1
    status = 0
    for apk in paths:
        hits = check(apk, sig)
        for h in hits:
            print("%s: %s" % (apk, h))
        print("%s: %s (%s looked for)" % (apk, "CLEAN" if not hits else "%d hit(s)" % len(hits),
                                          ", ".join("%d %s" % (len(v), k) for k, v in sig.items())))
        status |= 1 if hits else 0
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
