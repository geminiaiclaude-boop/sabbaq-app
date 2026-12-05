"""
The repair's one step on this machine (Gemini 279 #138): the bundle the server gives (private.autoheal_bundle, 0204)
saved as a file is split into the samples and the active policy's body, and the profile is replayed through every gate
(replay.sh: the phones' parser, harms, the fixed negative screens, and the share of broken screens repaired).

Usage:
  python -I scripts/engine_repair/repair_tool.py <bundle.json> <profile.json>     replay a written profile
  python -I scripts/engine_repair/repair_tool.py <bundle.json> --draft            a first draft from the samples
Exit code is replay.sh's: 0 publishable, 2 refused by the parser, 3 harms a sample, 4 applies to none, 5 no draft.
"""
import json
import os
import subprocess
import sys


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 64
    bundle_path, profile = sys.argv[1], sys.argv[2]
    with open(bundle_path, encoding="utf-8") as f:
        bundle = json.load(f)
    # The bundle may be the SQL row as the access tool returns it: the one value inside.
    if isinstance(bundle, list) and bundle and isinstance(bundle[0], dict) and len(bundle[0]) == 1:
        bundle = next(iter(bundle[0].values()))
    if isinstance(bundle, str):
        bundle = json.loads(bundle)
    out = os.path.dirname(os.path.abspath(bundle_path))
    samples = os.path.join(out, "samples.json")
    active = os.path.join(out, "active.json")
    with open(samples, "w", encoding="utf-8") as f:
        # The previous working version's screens ride along: the profile must not apply to them.
        json.dump(bundle.get("samples", []) + bundle.get("previous", []), f, ensure_ascii=False)
    with open(active, "w", encoding="utf-8") as f:
        json.dump(bundle.get("active") or {"schema": 5}, f, ensure_ascii=False)
    print(f"{len(bundle.get('samples', []))} samples of {bundle.get('provider')} {bundle.get('version')}, "
          f"{len(bundle.get('previous', []))} of the previous version")
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    replay = os.path.join(root, "scripts", "engine_repair", "replay.sh")
    args = ["bash", replay, samples, "--draft", active] if profile == "--draft" else ["bash", replay, samples, profile, active]
    return subprocess.run(args, cwd=root).returncode


if __name__ == "__main__":
    sys.exit(main())
