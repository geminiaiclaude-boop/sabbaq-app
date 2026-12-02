"""Signs a remote engine package and prints the policy's "code" section (docs/REMOTE_ENGINE_CODE.md).

Usage:
    bash scripts/engine_js/compile_js.sh <out>
    python scripts/engine_js/publish_engine.py <out>/js/sabbaq_engine.js --version N --mode shadow|live [--key PEM] [--dest DIR]

The package is run first (node, else deno): it must load, answer for the app's boundary (EngineCode.API) and pass the
phone's self-test (engineSelfTest); a version already made for another package is refused.

The signature is ECDSA P-256 over EngineCodeSignature.message (version, boundary and SHA-256 together); the private key
stays outside the repository (default ~/.sabbaq/engine-signing/engine_ec_p256.pem). The script verifies its own signature
with the app's public key (config/public-backend.properties ENGINE_CODE_PUBLIC_KEY) before printing anything. Upload the
signed file to the public bucket "engine" (dashboard → Storage → engine), then publish a schema-10 policy with this
"code" section through the usual rollout. A version must be higher than every one published before it: phones refuse an
older package (EngineCodeSignature.rollback), so going back means republishing the earlier code under a new version.
"""
import argparse
import base64
import hashlib
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parents[2]


def source_api() -> int:
    # The boundary the app was built for (EngineCode.API), read from the source, never a number kept here by hand.
    text = (ROOT / "core/src/main/kotlin/app/sabbaq/core/engine/remote/EngineCode.kt").read_text(encoding="utf-8")
    m = re.search(r"const val API = (\d+)", text)
    if not m:
        sys.exit("EngineCode.API not found")
    return int(m.group(1))


API = source_api()

# The package run before it is signed (audit 10 UPG-11): it loads, answers for this app's boundary, names its policy
# schema and hook points, and reads each made-up offer as the phone's own load check does (engineSelfTest).
NODE_CHECK = r"""
import fs from "node:fs";
import vm from "node:vm";
import process from "node:process";
vm.runInThisContext(fs.readFileSync(process.argv[process.argv.length - 1], "utf8"));
const api = globalThis.sabbaq_engine && globalThis.sabbaq_engine.app.sabbaq.core.engine.remote;
if (!api) { console.log(JSON.stringify({error: "no sabbaq_engine"})); process.exit(0); }
const out = {api: api.engineApi(), schema: typeof api.engineSchema === "function" ? api.engineSchema() : 10,
  hooks: api.engineHookPoints(), selftest: typeof api.engineSelfTest === "function" ? api.engineSelfTest() : "missing"};
console.log(JSON.stringify(out));
"""
def base_url() -> str:
    # The project's own address, the one the phone pins packages to (RemoteEngineStore.originProblem).
    for line in (ROOT / "config/public-backend.properties").read_text(encoding="utf-8").splitlines():
        if line.startswith("SUPABASE_URL="):
            return line.split("=", 1)[1].strip().rstrip("/") + "/storage/v1/object/public/engine/"
    sys.exit("SUPABASE_URL is missing from config/public-backend.properties")


def js_runner() -> list:
    # node, else deno (C:/Tools/deno on the owner's host), each running the same module.
    node = shutil.which("node")
    if node:
        return [node]
    deno = shutil.which("deno") or next((str(c) for c in (pathlib.Path("C:/Tools/deno/deno.exe"),) if c.is_file()), None)
    if deno:
        return [deno, "run", "--quiet", "--allow-read"]
    sys.exit("neither node nor deno found: the package cannot be run before it is signed")


def message(version: int, api: int, mode: str, sha: str) -> bytes:
    # The mode is signed too: a package signed for shadow cannot be turned live by editing the policy (audit A2-02).
    return f"sabbaq-engine-code|v={version}|api={api}|mode={mode}|sha256={sha}".encode("ascii")


def public_keys() -> list:
    """Every key the app accepts (a second one for when the first is lost or replaced, audit 10 UPG-09)."""
    for line in (ROOT / "config/public-backend.properties").read_text(encoding="utf-8").splitlines():
        if line.startswith("ENGINE_CODE_PUBLIC_KEY="):
            keys = [k.strip() for k in line.split("=", 1)[1].split(",") if k.strip()]
            if keys:
                return keys
    sys.exit("ENGINE_CODE_PUBLIC_KEY is missing from config/public-backend.properties")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("bundle")
    ap.add_argument("--version", type=int)
    ap.add_argument("--mode", choices=["shadow", "live"])
    # Only run the package's checks (load, boundary, self-test) and sign nothing: scripts/engine_js/smoke.sh (Gemini 279 #54).
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--key", default=str(pathlib.Path.home() / ".sabbaq/engine-signing/engine_ec_p256.pem"))
    ap.add_argument("--dest", default=str(ROOT.parent / "engine-packages"))
    a = ap.parse_args()
    if not a.check and (a.version is None or a.mode is None):
        sys.exit("--version and --mode are needed to sign")
    if not a.check and not 1 <= a.version <= 1_000_000:
        sys.exit("version must be 1..1000000")
    data = pathlib.Path(a.bundle).read_bytes()
    if len(data) > 12 * 1024 * 1024:
        sys.exit("the package is larger than the phone accepts (12 MB)")
    # An empty or foreign file is never signed (audit A8-13): the bundle exports the bridge the phone calls.
    missing = [f for f in ("engineApi", "engineConfigure", "engineRead", "engineVerify") if f.encode() not in data]
    if not data or missing:
        sys.exit("not an engine bundle (missing: %s)" % (", ".join(missing) or "everything"))
    # Run by node before anything is signed (audit 07 N-02, audit 10 UPG-11): a package that does not load, answers for
    # another boundary or fails the phone's self-test is never signed.
    runner = js_runner()
    with tempfile.TemporaryDirectory() as tmp:
        check = os.path.join(tmp, "check.mjs")
        pathlib.Path(check).write_text(NODE_CHECK, encoding="utf-8")
        r = subprocess.run(runner + [check, a.bundle], capture_output=True, text=True, timeout=120)
    if r.returncode != 0:
        sys.exit("the bundle does not run: " + (r.stderr or r.stdout).strip()[:400])
    try:
        ran = json.loads(r.stdout.strip().splitlines()[-1])
    except (ValueError, IndexError):
        sys.exit("the bundle's check gave no answer: " + (r.stdout + r.stderr).strip()[:400])
    if "error" in ran:
        sys.exit("not an engine bundle: " + ran["error"])
    if ran.get("api") != API:
        sys.exit(f"the bundle answers for boundary {ran.get('api')}, the app for {API}")
    if ran.get("selftest") != "ok":
        sys.exit("the bundle fails the phone's self-test: " + str(ran.get("selftest")))
    if a.check:
        print("the bundle loads, answers for boundary %d and passes the phone's self-test" % API)
        return
    sha = hashlib.sha256(data).hexdigest()
    dest = pathlib.Path(a.dest)
    # A version is published once (audit 10 UPG-11): another package under a version already made would be refused by
    # the phones that ran it, or replace it unseen.
    other = [f.name for f in dest.glob(f"engine_{a.version}_*.js") if not f.name.startswith(f"engine_{a.version}_{sha[:16]}")] if dest.is_dir() else []
    if other:
        sys.exit(f"version {a.version} was already made for another package ({', '.join(other)}): use a higher version")
    with tempfile.TemporaryDirectory() as tmp:
        msg, sig, pub = (os.path.join(tmp, n) for n in ("m.txt", "sig.der", "pub.der"))
        pathlib.Path(msg).write_bytes(message(a.version, API, a.mode, sha))
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", a.key, "-out", sig, msg], check=True)
        # The signature must verify with one of the keys the app ships, as the phone checks it.
        verified = False
        for key in public_keys():
            pathlib.Path(pub).write_bytes(base64.b64decode(key))
            ok = subprocess.run(["openssl", "dgst", "-sha256", "-verify", pub, "-keyform", "DER", "-signature", sig, msg],
                                capture_output=True, text=True)
            verified = verified or ok.returncode == 0
        if not verified:
            sys.exit("the key matches none of the app's public keys: nothing published")
        sig_b64 = base64.b64encode(pathlib.Path(sig).read_bytes()).decode("ascii")
    name = f"engine_{a.version}_{sha[:16]}.js"
    dest.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(a.bundle, dest / name)
    # The server's writer runs the publishing gate from the package deployed with it (audit 11 UPG-02); the signed
    # bundle is its copy, deployed with `supabase functions deploy engine-autoheal`, never fetched at run time.
    gate = pathlib.Path(__file__).resolve().parents[2] / "supabase" / "functions" / "engine-autoheal" / "engine_bundle.js"
    shutil.copyfile(a.bundle, gate)
    print(f"gate copy: {gate} (deploy engine-autoheal to use it)")
    code = {"version": a.version, "api": API, "url": base_url() + name, "sha256": sha, "sig": sig_b64, "mode": a.mode}
    print(f"file: {dest / name} ({len(data)} bytes)")
    print(f"boundary {API}, policy schema {ran.get('schema')}, hook points: {ran.get('hooks') or 'none'}")
    # The policy's schema is at least the one the package reads, never below 10 (the first with a "code" section).
    print(json.dumps({"schema": max(10, int(ran.get("schema") or 10)), "code": code}, ensure_ascii=False))


if __name__ == "__main__":
    main()
