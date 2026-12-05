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


def main():
    findings = untracked_but_read() + lint_rules() + release_config()
    for x in findings:
        print(x)
    print(f"ci-only checks: {len(findings)} finding(s)")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())
