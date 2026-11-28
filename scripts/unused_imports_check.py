"""Fails when a Kotlin source file imports a name it never uses; `--fix` removes those lines first."""
import pathlib, re, sys

ROOTS = ["client/src", "admin/src", "app/src", "core/src"]
OPERATORS = {"getValue", "setValue", "provideDelegate", "plus", "minus", "times", "div", "rem", "contains", "invoke",
             "get", "set", "iterator", "next", "hasNext", "compareTo", "rangeTo", "rangeUntil", "unaryMinus", "not",
             "plusAssign", "minusAssign", "component1", "component2", "component3", "component4"}
IMPORT = re.compile(r"^import ([\w.`]+)(?: as (\w+))?\s*$", re.M)


def unused(text):
    body = IMPORT.sub("", text)
    for m in IMPORT.finditer(text):
        name = m.group(2) or m.group(1).split(".")[-1].strip("`")
        if name == "*" or name in OPERATORS:
            continue
        if not re.search(r"(?<![\w])" + re.escape(name) + r"(?![\w])", body):
            yield m.group(1)


def files(root):
    for r in ROOTS:
        yield from sorted(pathlib.Path(root, r).rglob("*.kt"))


def fix(root="."):
    for p in files(root):
        raw = p.read_bytes()
        dead = set(unused(raw.decode("utf-8")))
        if not dead:
            continue
        keep = []
        for line in raw.split(b"\n"):
            m = IMPORT.match(line.decode("utf-8").rstrip("\r"))
            if not (m and m.group(1) in dead):
                keep.append(line)
        p.write_bytes(b"\n".join(keep))


def main(root="."):
    bad = [f"{p.relative_to(root)}: {i}" for p in files(root) for i in unused(p.read_text(encoding="utf-8"))]
    print("\n".join(bad) or "unused imports: 0")
    return 1 if bad else 0


if __name__ == "__main__":
    args = sys.argv[1:]
    if args[:1] == ["--fix"]:
        args = args[1:]
        fix(*args)
    sys.exit(main(*args))
