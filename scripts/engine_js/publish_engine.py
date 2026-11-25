"""Signs a remote engine package and prints the policy's "code" section (docs/REMOTE_ENGINE_CODE.md).

Usage:
    bash scripts/engine_js/compile_js.sh <out>
    python scripts/engine_js/publish_engine.py <out>/js/sabbaq_engine.js --version N --mode shadow|live [--key PEM] [--dest DIR]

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
import shutil
import subprocess
import sys
import tempfile

API = 1
ROOT = pathlib.Path(__file__).resolve().parents[2]
def base_url() -> str:
    # The project's own address, the one the phone pins packages to (RemoteEngineStore.originProblem).
    for line in (ROOT / "config/public-backend.properties").read_text(encoding="utf-8").splitlines():
        if line.startswith("SUPABASE_URL="):
            return line.split("=", 1)[1].strip().rstrip("/") + "/storage/v1/object/public/engine/"
    sys.exit("SUPABASE_URL is missing from config/public-backend.properties")


def message(version: int, api: int, mode: str, sha: str) -> bytes:
    # The mode is signed too: a package signed for shadow cannot be turned live by editing the policy (audit A2-02).
    return f"sabbaq-engine-code|v={version}|api={api}|mode={mode}|sha256={sha}".encode("ascii")


def public_key() -> str:
    for line in (ROOT / "config/public-backend.properties").read_text(encoding="utf-8").splitlines():
        if line.startswith("ENGINE_CODE_PUBLIC_KEY="):
            return line.split("=", 1)[1].strip()
    sys.exit("ENGINE_CODE_PUBLIC_KEY is missing from config/public-backend.properties")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("bundle")
    ap.add_argument("--version", type=int, required=True)
    ap.add_argument("--mode", choices=["shadow", "live"], required=True)
    ap.add_argument("--key", default=str(pathlib.Path.home() / ".sabbaq/engine-signing/engine_ec_p256.pem"))
    ap.add_argument("--dest", default=str(ROOT.parent / "engine-packages"))
    a = ap.parse_args()
    if not 1 <= a.version <= 1_000_000:
        sys.exit("version must be 1..1000000")
    data = pathlib.Path(a.bundle).read_bytes()
    if len(data) > 12 * 1024 * 1024:
        sys.exit("the package is larger than the phone accepts (12 MB)")
    # An empty or foreign file is never signed (audit A8-13): the bundle exports the bridge the phone calls.
    missing = [f for f in ("engineApi", "engineConfigure", "engineRead", "engineVerify") if f.encode() not in data]
    if not data or missing:
        sys.exit("not an engine bundle (missing: %s)" % (", ".join(missing) or "everything"))
    # Its syntax checked by node when node is here (audit 07 N-02: a cut file still held the four names).
    node = shutil.which("node")
    if node:
        r = subprocess.run([node, "--check", a.bundle], capture_output=True, text=True)
        if r.returncode != 0:
            sys.exit("the bundle is not valid JavaScript: " + (r.stderr or r.stdout).strip()[:400])
    else:
        print("node not found: the bundle's syntax was not checked", file=sys.stderr)
    sha = hashlib.sha256(data).hexdigest()
    with tempfile.TemporaryDirectory() as tmp:
        msg, sig, pub = (os.path.join(tmp, n) for n in ("m.txt", "sig.der", "pub.der"))
        pathlib.Path(msg).write_bytes(message(a.version, API, a.mode, sha))
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", a.key, "-out", sig, msg], check=True)
        pathlib.Path(pub).write_bytes(base64.b64decode(public_key()))
        ok = subprocess.run(["openssl", "dgst", "-sha256", "-verify", pub, "-keyform", "DER", "-signature", sig, msg],
                            capture_output=True, text=True)
        if ok.returncode != 0:
            sys.exit("the key does not match the app's public key: nothing published")
        sig_b64 = base64.b64encode(pathlib.Path(sig).read_bytes()).decode("ascii")
    name = f"engine_{a.version}_{sha[:16]}.js"
    dest = pathlib.Path(a.dest)
    dest.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(a.bundle, dest / name)
    code = {"version": a.version, "api": API, "url": base_url() + name, "sha256": sha, "sig": sig_b64, "mode": a.mode}
    print(f"file: {dest / name} ({len(data)} bytes)")
    print(json.dumps({"code": code}, ensure_ascii=False))


if __name__ == "__main__":
    main()
