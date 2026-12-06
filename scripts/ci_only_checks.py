"""The failures only CI found, checked locally without Gradle (owner 2026-12-05: «الأخطاء التي لم تكتشفها الاختبارات
المحلية وظهرت في CI … أضفها للاختبارات المحلية»). Each rule is one CI failure of 2026-12-05:

1. untracked: a file the code or CI reads but git ignores. Local tests read the disk and pass; CI checks out the
   repository and fails (config/admin-apk-recipient.pem was ignored by «*.pem»).
2. notify-permission (Android lint MissingPermission): NotificationManagerCompat.notify in a file that never checks
   POST_NOTIFICATIONS with checkSelfPermission.
3. produce-state (lint ProduceStateDoesNotAssignValue): a produceState producer with no «value = …» assignment
   («value++» is not seen as one).
4. state-flow-in-composition (lint StateFlowValueCalledInComposition): «Holder.flow.value» of a StateFlow read inside
   a @Composable function instead of collectAsState() (a Compose State's own «.value» is fine).
5. hidden-char (lint ByteOrderMark, BidiSpoofing): a byte-order mark after the file's start, or a direction control
   (U+202A–202E, U+2066–2069), written literally in Kotlin; written as an escape («\uFEFF») it is the same value.
6. release-config: the signed build's own configuration check, which CI runs on main only (see release_config).
7. nested-scroll: a vertical scroller with no height bound drawn inside another (the admin app closed on «الإعلانات»).
8. format-arg: a text or decimal given to a %d placeholder, or a text to %f (IllegalFormatConversionException).

Usage: python scripts/ci_only_checks.py   (exit 1 with every finding listed; 0 when clean)
"""
import os
import re
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
SOURCES = ("client/src", "admin/src", "app/src", "core/src")


def git(*args):
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, encoding="utf-8").stdout


def kotlin_files():
    for base in SOURCES:
        for d, _, files in os.walk(os.path.join(ROOT, base)):
            for f in files:
                if f.endswith(".kt"):
                    yield os.path.join(d, f)


def rel(p):
    return os.path.relpath(p, ROOT).replace("\\", "/")


def untracked_but_read():
    found = []
    ignored = [p for p in git("ls-files", "--others", "--ignored", "--exclude-standard").splitlines()
               if not re.search(r"(^|/)(build|\.gradle|node_modules|\.idea|__pycache__)/|\.(class|log|apk|aab|jar)$", p)
               # The machine's own SDK path: every checkout writes its own.
               and p != "local.properties"]
    if not ignored:
        return found
    tracked = [p for p in git("ls-files").splitlines()
               if p.endswith((".kt", ".kts", ".yml", ".yaml", ".py", ".sh", ".sql", ".mjs", ".ts", ".gradle"))]
    texts = {}
    for p in tracked:
        try:
            texts[p] = open(os.path.join(ROOT, p), encoding="utf-8", errors="ignore").read()
        except OSError:
            pass
    for path in ignored:
        users = [p for p, t in texts.items() if path in t]
        if users:
            found.append(f"untracked: {path} is ignored by git but read by {', '.join(users[:3])}")
    return found


def composable_bodies(text):
    """(start, end) of every @Composable function body, by brace matching."""
    out = []
    for m in re.finditer(r"@Composable[\s\S]{0,300}?\bfun\b[^{=]*\{", text):
        i, depth = m.end(), 1
        while i < len(text) and depth:
            depth += {"{": 1, "}": -1}.get(text[i], 0)
            i += 1
        out.append((m.end(), i))
    return out


SIDE_EFFECT = re.compile(r"(remember\w*|LaunchedEffect|DisposableEffect|SideEffect|derivedStateOf|produceState|launch|"
                         r"\bon[A-Z]\w*\s*=|\bon[A-Z]\w*|clickable|combinedClickable)\s*(\([^()]*\))?\s*$")


def in_side_effect(body, pos):
    """Whether pos lies in a lambda that is not composition (remember, an effect, a tap handler…), as lint judges."""
    stack = []
    for i, ch in enumerate(body[:pos]):
        if ch == "{":
            stack.append(i)
        elif ch == "}" and stack:
            stack.pop()
    return any(SIDE_EFFECT.search(body[max(0, i - 80):i]) for i in stack)


def lint_rules():
    found = []
    flows = set()
    files = list(kotlin_files())
    texts = {f: open(f, encoding="utf-8", errors="ignore").read() for f in files}
    for t in texts.values():
        for m in re.finditer(r"\b(?:val|var)\s+(\w+)\s*(?::\s*(?:Mutable)?StateFlow<|=\s*MutableStateFlow\(|=\s*\w+\.asStateFlow\(\))", t):
            flows.add(m.group(1))
    for f, t in texts.items():
        line = lambda pos: t.count("\n", 0, pos) + 1
        if "NotificationManagerCompat" in t and re.search(r"NotificationManagerCompat\.from\([^)]*\)\s*\.notify\(", t) \
                and "checkSelfPermission" not in t and "POST_NOTIFICATIONS" not in t:
            m = re.search(r"NotificationManagerCompat\.from\([^)]*\)\s*\.notify\(", t)
            found.append(f"notify-permission: {rel(f)}:{line(m.start())} notifies without checking POST_NOTIFICATIONS")
        for m in re.finditer(r"produceState(?:<[^>]*>)?\([^)]*\)\s*\{", t):
            i, depth = m.end(), 1
            while i < len(t) and depth:
                depth += {"{": 1, "}": -1}.get(t[i], 0)
                i += 1
            if not re.search(r"\bvalue\s*=[^=]", t[m.end():i]):
                found.append(f"produce-state: {rel(f)}:{line(m.start())} produceState never assigns «value = …»")
        for a, b in composable_bodies(t):
            body = t[a:b]
            for m in re.finditer(r"\b[A-Z]\w*\.(\w+)\.value\b", body):
                if m.group(1) in flows and not in_side_effect(body, m.start()):
                    found.append(f"state-flow-in-composition: {rel(f)}:{line(a + m.start())} reads {m.group(1)}.value in composition")
        body = t[1:] if t.startswith("﻿") else t
        for i, ch in enumerate(body):
            if ch == "﻿" or 0x202A <= ord(ch) <= 0x202E or 0x2066 <= ord(ch) <= 0x2069:
                found.append(f"hidden-char: {rel(f)}:{body.count(chr(10), 0, i) + 1} U+{ord(ch):04X} written literally (use an escape)")
    return found


def release_config():
    """6. release-config: the signed build's own check (gradle/sabbaq-release.gradle.kts), which only runs on main: every
    ENGINE_CODE_PUBLIC_KEY entry (comma-separated) is an EC public key in X.509 DER (2026-12-05: the second key broke the
    release build after every PR check had passed)."""
    import base64
    found = []
    props = os.path.join(ROOT, "config", "public-backend.properties")
    value = next((l.split("=", 1)[1].strip() for l in open(props, encoding="utf-8") if l.startswith("ENGINE_CODE_PUBLIC_KEY=")), "")
    keys = [k.strip() for k in value.split(",") if k.strip()]
    if not keys:
        found.append("release-config: ENGINE_CODE_PUBLIC_KEY is empty")
    ec_oid = bytes.fromhex("06072a8648ce3d0201")
    for i, k in enumerate(keys):
        try:
            der = base64.b64decode(k, validate=True)
        except Exception:
            found.append(f"release-config: ENGINE_CODE_PUBLIC_KEY entry {i + 1} is not base64")
            continue
        if not der.startswith(b"\x30") or ec_oid not in der[:32]:
            found.append(f"release-config: ENGINE_CODE_PUBLIC_KEY entry {i + 1} is no EC public key")
    gradle = open(os.path.join(ROOT, "gradle", "sabbaq-release.gradle.kts"), encoding="utf-8").read()
    if len(keys) > 1 and not re.search(r'setting\("ENGINE_CODE_PUBLIC_KEY"\)[^\n]*\n(?:[^\n]*\n){0,3}[^\n]*split\(\',\'\)', gradle):
        found.append("release-config: several ENGINE_CODE_PUBLIC_KEY entries but the release check reads one key")
    return found


SCROLLER = re.compile(r"\.verticalScroll\(|\bLazyColumn\(|\bLazyVerticalGrid\(|\bLazyVerticalStaggeredGrid\(")
HEIGHT_BOUND = re.compile(r"heightIn\(\s*max|\.height\(|fillMaxHeight|\.weight\(|requiredHeight|sizeIn\(|\.size\(")


def _block(t, k):
    """End of the brace block opening at k."""
    d, e = 1, k + 1
    while e < len(t) and d:
        d += {"{": 1, "}": -1}.get(t[e], 0)
        e += 1
    return e


def _statement(t, pos):
    """The call holding pos, from its line back to the line that opens it (a modifier chain may span lines)."""
    start = t.rfind("\n", 0, pos) + 1
    for _ in range(3):
        prev = t.rfind("\n", 0, start - 1) + 1
        line = t[start:t.find("\n", start)].lstrip()
        if not line.startswith("."):
            break
        start = prev
    return t[start:t.find("\n", pos)]


def nested_scroll():
    """7. nested-scroll (2026-12-05, the admin app closed on «الإعلانات»): a vertical scroller measured with an unbounded
    height throws IllegalStateException. A composable that scrolls vertically with no height bound in its own chain
    (directly, or by calling one that does) must not be called inside a LazyColumn or a verticalScroll column unless
    the call bounds its height."""
    texts = {f: open(f, encoding="utf-8", errors="ignore").read() for f in kotlin_files() if "/test/" not in f.replace("\\", "/")}
    defs = {}
    for f, t in texts.items():
        for m in re.finditer(r"@Composable\s+(?:(?:internal|private|public)\s+)?fun\s+(?:[\w.<>]+\.)?(\w+)\s*\(", t):
            depth, j = 0, m.end() - 1
            while j < len(t):
                depth += {"(": 1, ")": -1}.get(t[j], 0)
                if depth == 0:
                    break
                j += 1
            k = j
            while k < len(t) and t[k] not in "{=":
                k += 1
            if k < len(t) and t[k] == "{":
                defs.setdefault(m.group(1), []).append((f, k, _block(t, k)))
    scrollers = {}
    for n, places in defs.items():
        for f, a, b in places:
            t = texts[f]
            for m in SCROLLER.finditer(t, a, b):
                if not HEIGHT_BOUND.search(_statement(t, m.start())):
                    scrollers[n] = f"{rel(f)}:{t.count(chr(10), 0, m.start()) + 1}"
                    break
            if n in scrollers:
                break
    changed = True
    while changed:
        changed = False
        for n, places in defs.items():
            if n in scrollers:
                continue
            for f, a, b in places:
                t = texts[f]
                if SCROLLER.search(t, a, b) and SCROLLER.search(t[a:b]) or re.search(r"\b(Dialog|ModalBottomSheet|Popup)\(", t[a:b]):
                    continue
                for c in re.finditer(r"\b([A-Z]\w+)\s*\(", t[a:b]):
                    if c.group(1) in scrollers and c.group(1) != n and not HEIGHT_BOUND.search(_statement(t, a + c.start())):
                        scrollers[n] = scrollers[c.group(1)]
                        changed = True
                        break
                if n in scrollers:
                    break
    found = set()
    for f, t in texts.items():
        for m in SCROLLER.finditer(t):
            k = t.find("{", m.end())
            if k < 0:
                continue
            e = _block(t, k)
            region = t[k + 1:e]
            if re.search(r"\b(Dialog|ModalBottomSheet|Popup)\(", region):
                continue
            for c in re.finditer(r"\b([A-Z]\w+)\s*\(", region):
                n, pos = c.group(1), k + 1 + c.start()
                inner = SCROLLER.match(t, pos - 1) or SCROLLER.match(t, pos)
                if (n in scrollers or inner) and not HEIGHT_BOUND.search(_statement(t, pos)):
                    why = f"scrolls at {scrollers[n]}" if n in scrollers else "scrolls itself"
                    found.add(f"nested-scroll: {rel(f)}:{t.count(chr(10), 0, pos) + 1} {n} ({why}) inside a vertical scroller without a height bound")
    return sorted(found)


FORMAT_TEXTY = re.compile(r'^"|\.toString\(\)$|formatDateTime\(|formatFull\(|ArabicCount\.|Money\.format|\.joinToString\(|String\.format|\.format\(|stringResource\(')
FORMAT_DECIMAL = re.compile(r"\.toDouble\(\)|\.toFloat\(\)|\b\d+\.\d+\b")


def format_args():
    """8. format-arg (2026-12-05, with the nested-scroll sweep): a text or decimal given to a %d placeholder, or a text to
    %f, throws IllegalFormatConversionException when the screen draws; compile and lint do not see it."""
    spec = {}
    for mod in ("client", "admin"):
        for d in ("values", "values-ar"):
            t = open(os.path.join(ROOT, mod, "src", "main", "res", d, "strings.xml"), encoding="utf-8").read()
            for m in re.finditer(r'<(string|plurals) name="([a-z0-9_]+)"[^>]*>(.*?)</\1>', t, re.S):
                auto = 0
                for c in re.finditer(r"%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?([a-zA-Z%])", m.group(3)):
                    if c.group(2) == "%":
                        continue
                    auto += 0 if c.group(1) else 1
                    spec.setdefault(m.group(2), {}).setdefault(int(c.group(1) or auto), set()).add(c.group(2).lower())
    found = set()
    for f in kotlin_files():
        if "/test/" in f.replace("\\", "/"):
            continue
        t = open(f, encoding="utf-8", errors="ignore").read()
        for m in re.finditer(r"\b(stringResource|getString|pluralStringResource|getQuantityString)\(\s*[\w.]*R\.(?:string|plurals)\.(\w+)\s*,", t):
            i, depth, cur, args = m.end(), 1, m.end(), []
            while i < len(t) and depth:
                c = t[i]
                if c in "([{":
                    depth += 1
                elif c in ")]}":
                    depth -= 1
                elif c == '"':
                    j = i + 1
                    while j < len(t) and t[j] != '"':
                        j += 2 if t[j] == "\\" else 1
                    i = j
                elif c == "," and depth == 1:
                    args.append(t[cur:i].strip())
                    cur = i + 1
                i += 1
            args.append(t[cur:i - 1].strip())
            if m.group(1) in ("pluralStringResource", "getQuantityString"):
                args = args[1:]
            for n, a in enumerate(args, 1):
                convs = spec.get(m.group(2), {}).get(n, set())
                bad = (convs & {"d", "x", "o"} and (FORMAT_TEXTY.search(a) or FORMAT_DECIMAL.search(a))) or \
                      (convs & {"f", "e", "g"} and FORMAT_TEXTY.search(a))
                if bad:
                    found.add(f"format-arg: {rel(f)}:{t.count(chr(10), 0, m.start()) + 1} {m.group(2)} argument {n} "
                              f"(%{''.join(sorted(convs))}) gets {a[:60]}")
    for key, convs in spec.items():
        for n, c in convs.items():
            if len(c) > 1:
                found.add(f"format-arg: {key} placeholder {n} differs between languages {sorted(c)}")
    return sorted(found)


SPLIT_PARTS = {
    "SettingsScreen.kt": ["DashboardPage.kt", "SettingsPages.kt"],
    "LoginScreen.kt": ["LoginCards.kt"],
    "SubscriptionScreen.kt": ["AccountCards.kt", "SignedInPhones.kt"],
    "SupabaseClient.kt": ["SupabaseWire.kt", "AuthSessionStore.kt", "NetworkInputs.kt", "SupabaseModels.kt", "SupabaseStorage.kt"],
    "EngineHost.kt": ["EngineHostRemote.kt", "HostOrder.kt", "EngineHostAim.kt"],
    "KeeperService.kt": ["KeeperNotifications.kt", "KeeperHealthMonitor.kt"],
}


def _kotlin_literal(s):
    r"""A Kotlin string literal's text: its escapes (\n, \t, \", \$, \\) as the test sees them."""
    out, i = [], 0
    while i < len(s):
        if s[i] == "\\" and i + 1 < len(s):
            out.append({"n": "\n", "t": "\t", "r": "\r"}.get(s[i + 1], s[i + 1]))
            i += 2
        else:
            out.append(s[i])
            i += 1
    return "".join(out)


def source_asserts():
    """9. source-assert (2026-12-05, the owner: one round must show every failure): the unit tests that assert a text is
    (or is not) in a source file, evaluated here on the files without compiling. They failed only after compile was
    fixed, a round later (a changed line the test still quoted). Same reading as the tests: CRLF folded, and the files
    split out of a source (SplitSources) joined to it when the test reads through SplitSources."""
    found = set()
    pat = re.compile(r'assert(True|False)\(\s*(?:"[^"\n]*",\s*)?"((?:[^"\\\n]|\\.)*)"\s+in\s+src\("([^"]+)"\)\s*\)')
    for module in ("client", "admin", "core"):
        for d, _, fs in os.walk(os.path.join(ROOT, module, "src", "test")):
            for f in fs:
                if not f.endswith(".kt"):
                    continue
                p = os.path.join(d, f)
                t = open(p, encoding="utf-8", errors="ignore").read()
                split = "SplitSources.read" in t
                for m in pat.finditer(t):
                    want, text, path = m.group(1) == "True", _kotlin_literal(m.group(2)), m.group(3)
                    tail = path.replace("\\", "/").lstrip("/")
                    hits = []
                    for base in (os.path.join(ROOT, module, "src", "main"), ROOT):
                        for dd, _, ff in os.walk(base):
                            if "/build" in dd.replace("\\", "/"):
                                continue
                            for x in ff:
                                full = os.path.join(dd, x).replace("\\", "/")
                                if full.endswith("/" + tail):
                                    hits.append(full)
                        if hits:
                            break
                    if len(set(hits)) != 1:
                        continue
                    target = hits[0]
                    body = open(target, encoding="utf-8", errors="ignore").read()
                    if split:
                        for part in SPLIT_PARTS.get(os.path.basename(target), []):
                            q = os.path.join(os.path.dirname(target), part)
                            if os.path.exists(q):
                                body += "\n" + open(q, encoding="utf-8", errors="ignore").read()
                    body = body.replace("\r\n", "\n")
                    if (text in body) != want:
                        found.add(f"source-assert: {rel(p)}:{t.count(chr(10), 0, m.start()) + 1} expects "
                                  f"{'' if want else 'no '}«{text[:70]}» in {tail}")
    return sorted(found)


def icon_imports():
    """10. icon-import (2026-12-05): an Icons.Outlined.X (or Filled, Rounded, AutoMirrored…) used in a file that neither
    imports that icon nor names it fully; compile stops there, and in the shared code it hides every later failure."""
    found = set()
    for f in kotlin_files():
        if "/test/" in f.replace("\\", "/"):
            continue
        t = open(f, encoding="utf-8", errors="ignore").read()
        for m in re.finditer(r"(?<![\w.])Icons\.((?:AutoMirrored\.)?(Outlined|Filled|Rounded|Sharp|TwoTone))\.([A-Z]\w*)", t):
            group, style, name = m.group(1), m.group(2), m.group(3)
            pkg = "androidx.compose.material.icons." + ("automirrored." if group.startswith("AutoMirrored") else "") + style.lower()
            # An import under another name («import ….Settings as SettingsIcon») counts as the icon itself.
            aliased = re.search(r"import\s+(?:androidx\.compose\.material\.icons\.[\w.]+)\s+as\s+%s\b" % re.escape(name), t)
            if f"import {pkg}.{name}" not in t and f"import {pkg}.*" not in t and not aliased:
                found.add(f"icon-import: {rel(f)}:{t.count(chr(10), 0, m.start()) + 1} Icons.{group}.{name} without import {pkg}.{name}")
            if "import androidx.compose.material.icons.Icons" not in t:
                found.add(f"icon-import: {rel(f)} uses Icons without import androidx.compose.material.icons.Icons")
    return sorted(found)


def main():
    findings = untracked_but_read() + lint_rules() + release_config() + nested_scroll() + format_args() + source_asserts() + icon_imports()
    for x in findings:
        print(x)
    print(f"ci-only checks: {len(findings)} finding(s)")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())
