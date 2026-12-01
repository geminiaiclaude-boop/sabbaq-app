#!/usr/bin/env python3
"""Builds Sabbaq's offline city maps and, with --upload, publishes them.

For each city in cities_sa.json: cut a PMTiles archive from the newest Protomaps OpenStreetMap
build (only the city's tiles are fetched, by HTTP range requests), check it, and write
manifest.json next to the archives with each file's size and SHA-256. The app reads the manifest
and verifies every download against it.

    python scripts/maps/build_city_packs.py --out D:/maps --pmtiles C:/Tools/pmtiles/pmtiles.exe
    python scripts/maps/build_city_packs.py --out D:/maps --upload     # needs the two variables below

Upload goes to the public Supabase Storage bucket `maps` (migration 0019) under `sa/`, archives
first and the manifest last, so a phone never reads a manifest naming a file not yet there. It
needs SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY in the environment; the key is never written
anywhere. Old archives are removed after the new manifest is up.
"""
import argparse
import datetime
import hashlib
import json
import os
import subprocess
import sys
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
BUILDS = "https://build-metadata.protomaps.dev/builds.json"
BUILD_URL = "https://build.protomaps.com/{key}"
SCHEMA = 1
MAX_BYTES = 50 * 1024 * 1024  # Supabase free plan per-file limit
ATTRIBUTION = "© OpenStreetMap contributors · Protomaps"


def newest_build():
    req = urllib.request.Request(BUILDS, headers={"User-Agent": "sabbaq-map-builder/1"})
    with urllib.request.urlopen(req, timeout=30) as r:
        builds = json.load(r)
    # Version 4 builds match the bundled @protomaps/basemaps style (v5).
    v4 = [b for b in builds if str(b.get("version", "")).startswith("4.")]
    return sorted(v4, key=lambda b: b["key"])[-1]["key"]


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def extract(pmtiles, build_key, city, out_dir):
    stamp = build_key.split(".")[0]
    name = f"{city['id']}-{stamp}.pmtiles"
    path = os.path.join(out_dir, name)
    if not os.path.exists(path):
        w, s, e, n = city["bbox"]
        tmp = path + ".part"
        subprocess.run([pmtiles, "extract", BUILD_URL.format(key=build_key), tmp, f"--bbox={w},{s},{e},{n}"],
                       check=True, capture_output=True)
        subprocess.run([pmtiles, "verify", tmp], check=True, capture_output=True)
        os.replace(tmp, path)
    size = os.path.getsize(path)
    if size > MAX_BYTES:
        sys.exit(f"{name} is {size} bytes, above the {MAX_BYTES} storage limit; split the city box")
    return {"id": city["id"], "name_ar": city["name_ar"], "name_en": city["name_en"], "bbox": city["bbox"],
            "file": name, "bytes": size, "sha256": sha256(path)}


def auth_headers(key):
    """A new secret key (sb_secret_…, the project's only server key since 2026-10-11) goes as apikey alone; it is not
    a JWT and a Bearer header with it is refused (401). A legacy service_role JWT goes in both headers."""
    if key.startswith("sb_secret_"):
        return {"apikey": key}
    return {"Authorization": f"Bearer {key}", "apikey": key}


def upload(path, object_name, content_type, cache):
    base = os.environ["SUPABASE_URL"].rstrip("/")
    with open(path, "rb") as f:
        data = f.read()
    # The maps-upload function with its own token (0166), when set: no service key on this machine.
    token = os.environ.get("SABBAQ_MAPS_UPLOAD_TOKEN")
    if token:
        req = urllib.request.Request(f"{base}/functions/v1/maps-upload", data=data, method="POST",
                                     headers={"x-upload-token": token, "x-path": object_name})
        with urllib.request.urlopen(req, timeout=600) as r:
            answer = json.loads(r.read().decode("utf-8"))
        if answer.get("sha256") != hashlib.sha256(data).hexdigest():
            sys.exit(f"upload {object_name}: the server stored other bytes")
        return
    key = os.environ["SUPABASE_SERVICE_ROLE_KEY"]
    req = urllib.request.Request(f"{base}/storage/v1/object/maps/{object_name}", data=data, method="POST", headers={
        **auth_headers(key), "Content-Type": content_type, "x-upsert": "true", "Cache-Control": cache})
    with urllib.request.urlopen(req, timeout=600) as r:
        if r.status not in (200, 201):
            sys.exit(f"upload {object_name}: HTTP {r.status}")


# The country this run builds: its cities file (cities_<country>.json) and its folder in the bucket (<country>/), as the
# phones read them (MapPackStore). Set by --country; the other scripts set it with set_country.
COUNTRY = "sa"


def set_country(country):
    global COUNTRY
    if country not in ("sa", "jo"):
        sys.exit(f"--country is sa or jo, not {country}")
    COUNTRY = country


def cities_file():
    return os.path.join(HERE, f"cities_{COUNTRY}.json")


def published_manifest():
    """The manifest phones read now (public URL, no key), or None when it cannot be read."""
    base = os.environ.get("SUPABASE_URL", "").rstrip("/")
    if not base:
        return None
    try:
        req = urllib.request.Request(f"{base}/storage/v1/object/public/maps/{COUNTRY}/manifest.json?t={int(datetime.datetime.now().timestamp())}",
                                     headers={"User-Agent": "sabbaq-map-builder/1"})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.load(r)
    except Exception:
        return None


def remove_old(keep):
    base = os.environ["SUPABASE_URL"].rstrip("/")
    key = os.environ["SUPABASE_SERVICE_ROLE_KEY"]
    headers = {**auth_headers(key), "Content-Type": "application/json"}
    req = urllib.request.Request(f"{base}/storage/v1/object/list/maps", method="POST", headers=headers,
                                 data=json.dumps({"prefix": f"{COUNTRY}/", "limit": 1000}).encode())
    with urllib.request.urlopen(req, timeout=60) as r:
        names = [o["name"] for o in json.load(r)]
    old = [f"{COUNTRY}/{n}" for n in names if n.endswith(".pmtiles") and n not in keep]
    if old:
        req = urllib.request.Request(f"{base}/storage/v1/object/maps", method="DELETE", headers=headers,
                                     data=json.dumps({"prefixes": old}).encode())
        urllib.request.urlopen(req, timeout=60).close()
    return old


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--pmtiles", default="pmtiles")
    ap.add_argument("--build", help="Protomaps build key, e.g. 20261030.pmtiles (default: newest v4)")
    ap.add_argument("--only", help="comma-separated city ids")
    ap.add_argument("--upload", action="store_true")
    ap.add_argument("--country", default="sa", help="sa or jo")
    a = ap.parse_args()
    set_country(a.country)
    os.makedirs(a.out, exist_ok=True)
    cities = json.load(open(cities_file(), encoding="utf-8"))["cities"]
    # The manifest the phones read now: «--only» rebuilds some cities into it and keeps every other one (audit A8-03:
    # it replaced the manifest with those cities alone and deleted every other city's archive).
    published = published_manifest()
    if a.only:
        wanted = [x.strip() for x in a.only.split(",") if x.strip()]
        known = {c["id"] for c in cities}
        unknown = [x for x in wanted if x not in known]
        if unknown or not wanted:
            sys.exit(f"--only names no city of cities_{COUNTRY}.json: {', '.join(unknown) or '(empty)'}; nothing built")
        if a.upload and published is None:
            sys.exit("--only --upload needs the published manifest to keep the other cities, and it could not be read")
        cities = [c for c in cities if c["id"] in wanted]
    build = a.build or newest_build()
    packs = []
    for c in cities:
        p = extract(a.pmtiles, build, c, a.out)
        print(f"{p['id']:10} {p['bytes'] / 1e6:6.1f} MB  {p['file']}")
        packs.append(p)
    # The published manifest read again now (audit 29 H-04: it was read before the half hour of extraction, so a names
    # or districts run that published meanwhile was written over with the old SHAs, and the phones kept refusing files).
    if a.upload:
        latest = published_manifest()
        if latest is None and published is not None:
            sys.exit("the published manifest could not be read again before the upload; nothing uploaded")
        published = latest
    # Each city's names file SHA (build_street_names.py) stays with its pack: without it every phone would fetch its
    # names file again the day this manifest goes up.
    for key in ("names_sha256", "districts_sha256"):
        kept = {q["id"]: q[key] for q in ((published or {}).get("packs") or []) if q.get(key)}
        for p in packs:
            if p["id"] in kept:
                p[key] = kept[p["id"]]
    # What this run built: only these files are in a.out to upload (audit 07 H-01: with --only, the other cities came from
    # the published manifest and their files were read from a.out, where they are not).
    built = list(packs)
    if a.only:
        rebuilt = {p["id"] for p in packs}
        packs = [q for q in (published or {}).get("packs") or [] if q.get("id") not in rebuilt] + packs
    if not packs:
        sys.exit("no city pack was built; the manifest is not replaced")
    manifest = {"schema": SCHEMA, "build": build.split(".")[0],
                "generated_at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "attribution": ATTRIBUTION, "packs": packs}
    mpath = os.path.join(a.out, "manifest.json")
    with open(mpath, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    print(f"total {sum(p['bytes'] for p in packs) / 1e6:.1f} MB in {len(packs)} packs; manifest {mpath}")
    if a.upload:
        for p in built:
            upload(os.path.join(a.out, p["file"]), f"{COUNTRY}/{p['file']}", "application/octet-stream", "max-age=31536000")
        upload(mpath, f"{COUNTRY}/manifest.json", "application/json", "max-age=300")
        # The archives the previous manifest named stay one more run: a phone or a cache holding that manifest for its
        # five minutes still finds its file. Only what neither manifest names goes.
        previous = {q["file"] for q in ((published or {}).get("packs") or []) if q.get("file")}
        removed = remove_old({p["file"] for p in packs} | previous)
        print(f"uploaded {len(built)} packs and the manifest of {len(packs)}; removed {len(removed)} old archives")


if __name__ == "__main__":
    main()
