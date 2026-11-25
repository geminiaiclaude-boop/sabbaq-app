#!/usr/bin/env python3
"""Builds every Saudi city's district boundaries and, with --upload, publishes them next to the maps.

For each city in cities_sa.json: the administrative districts (OpenStreetMap admin_level 9-11) in the
city's box, each assembled into one outer ring and reduced to its 60 most telling corners exactly as
the app does (CityIndex.parseDistricts, assembleRing, simplify), written as districts/<city>.json in
the app's own format (CityIndex.encodeDistricts). The phone downloads its city's file from Sabbaq's
storage in seconds; the public map servers (22-40 s, often nothing) stay only as its fallback.

    python scripts/maps/build_districts.py --out D:/maps
    python scripts/maps/build_districts.py --out D:/maps --upload   # SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY

Run it with the monthly map build. A city whose query fails keeps its previous file on the server.
"""
import argparse
import json
import os
import sys
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from build_city_packs import upload  # noqa: E402

SERVERS = ["https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter",
           "https://maps.mail.ru/osm/tools/overpass/api/interpreter"]
MAX_CORNERS = 60


def query(box):
    w, s, e, n = box
    # Same text as CityIndex.districtsQuery.
    return f'[out:json][timeout:90];rel[boundary=administrative][admin_level~"^(9|10|11)$"]({s},{w},{n},{e});out geom;'


def overpass(q):
    for attempt in range(3):
        for url in SERVERS:
            try:
                req = urllib.request.Request(url, data=urllib.parse.urlencode({"data": q}).encode(),
                                             headers={"User-Agent": "sabbaq-districts-build"})
                with urllib.request.urlopen(req, timeout=180) as r:
                    body = json.load(r)
                if "elements" in body:
                    return body
            except Exception as ex:  # noqa: BLE001 - every server failure means: try the next one
                print(f"  {url}: {ex}", file=sys.stderr)
        if attempt < 2:
            time.sleep(20 * (attempt + 1))
    return None


def same(a, b):
    return abs(a[0] - b[0]) < 1e-7 and abs(a[1] - b[1]) < 1e-7


def assemble_ring(ways):
    left = [list(w) for w in ways]
    rings = []
    while left:
        ring = left.pop(0)
        while not (len(ring) > 2 and same(ring[0], ring[-1])):
            i = next((k for k, w in enumerate(left) if same(w[0], ring[-1]) or same(w[-1], ring[-1])), -1)
            if i >= 0:
                nxt = left.pop(i)
                ring += (nxt if same(nxt[0], ring[-1]) else list(reversed(nxt)))[1:]
                continue
            # Nothing joins the tail: a piece may join the head (CityIndex.assembleRing, audit A2-22).
            j = next((k for k, w in enumerate(left) if same(w[-1], ring[0]) or same(w[0], ring[0])), -1)
            if j < 0:
                break
            prv = left.pop(j)
            ring = (prv if same(prv[-1], ring[0]) else list(reversed(prv)))[:-1] + ring
        rings.append(ring)
    if not rings:
        return []
    closed = [r for r in rings if len(r) > 2 and same(r[0], r[-1])]
    best = max(closed or rings, key=len)
    return best[:-1] if len(best) > 1 and same(best[0], best[-1]) else best


def simplify(points, mx):
    if len(points) <= mx or mx < 3:
        return points
    pts = list(points)
    while len(pts) > mx:
        drop, least = 0, float("inf")
        for i in range(len(pts)):
            a, b, c = pts[i - 1], pts[i], pts[(i + 1) % len(pts)]
            area = abs((b[1] - a[1]) * (c[0] - a[0]) - (c[1] - a[1]) * (b[0] - a[0]))
            if area < least:
                least, drop = area, i
        pts.pop(drop)
    return pts


def parse(body):
    out = []
    for rel in body.get("elements", []):
        tags = rel.get("tags", {})
        name = next((tags[k].strip() for k in ("name:ar", "name", "name:en") if tags.get(k, "").strip()), None)
        if not name:
            continue
        try:
            level = int(tags.get("admin_level", "0"))
        except ValueError:
            level = 0
        ways = [[(g["lat"], g["lon"]) for g in m.get("geometry", []) if "lat" in g and "lon" in g]
                for m in rel.get("members", []) if m.get("type") == "way" and m.get("role") != "inner"]
        ring = assemble_ring([w for w in ways if len(w) >= 2])
        # Every other name the district goes by («As Salamah» beside «السلامة»): offers write it in either script and
        # the phone places an address by its district's name (DistrictMatch).
        alt = []
        for k in ("name", "name:en", "name:ar", "alt_name", "alt_name:en", "alt_name:ar", "official_name", "official_name:en", "old_name"):
            for v in tags.get(k, "").split(";"):
                v = v.strip()
                if v and v != name and v not in alt:
                    alt.append(v)
        if len(ring) >= 3:
            d = {"n": name, "l": level, "p": [[round(p[0], 6), round(p[1], 6)] for p in simplify(ring, MAX_CORNERS)]}
            if alt:
                d["a"] = alt[:6]
            out.append(d)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--upload", action="store_true")
    ap.add_argument("--only", help="comma-separated city ids")
    a = ap.parse_args()
    cities = json.load(open(os.path.join(HERE, "cities_sa.json"), encoding="utf-8"))["cities"]
    if a.only:
        # Each name checked, spaces allowed (audit 07 M-06: «--only ryadh» or «riyadh, jeddah» built nothing and exited 0).
        wanted = [x.strip() for x in a.only.split(",") if x.strip()]
        unknown = [x for x in wanted if x not in {c["id"] for c in cities}]
        if unknown or not wanted:
            sys.exit(f"--only names no city of cities_sa.json: {', '.join(unknown) or '(empty)'}; nothing built")
        cities = [c for c in cities if c["id"] in wanted]
    folder = os.path.join(a.out, "districts")
    os.makedirs(folder, exist_ok=True)
    now = int(time.time() * 1000)
    done, failed = [], []
    for c in cities:
        body = overpass(query(c["bbox"]))
        districts = parse(body) if body else []
        if not districts:
            failed.append(c["id"])
            print(f"{c['id']}: no districts (kept the previous file)")
            continue
        path = os.path.join(folder, f"{c['id']}.json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump({"city": c["id"], "savedAt": now, "d": districts}, f, ensure_ascii=False, separators=(",", ":"))
        print(f"{c['id']}: {len(districts)} districts, {os.path.getsize(path) / 1024:.0f} KB")
        done.append((c["id"], path))
        time.sleep(5)  # the public servers ask for pauses between heavy queries
    # The manifest names each city's districts file by its SHA-256: a phone fetches it again within the day it rereads
    # the manifest (owner, 2026-11-24), as the names files. Files first, the manifest last.
    from build_city_packs import published_manifest, sha256
    manifest = published_manifest()
    if manifest is not None:
        shas = {city: sha256(path) for city, path in done}
        for p in manifest.get("packs", []):
            if p.get("id") in shas:
                p["districts_sha256"] = shas[p["id"]]
        mpath = os.path.join(a.out, "manifest.json")
        with open(mpath, "w", encoding="utf-8") as f:
            json.dump(manifest, f, ensure_ascii=False, indent=1)
        print(f"manifest with the districts' SHA: {mpath}")
    if a.upload:
        for city, path in done:
            upload(path, f"sa/districts/{city}.json", "application/json", "max-age=86400")
        print(f"uploaded {len(done)} cities")
        if manifest is not None:
            upload(mpath, "sa/manifest.json", "application/json", "max-age=3600")
    if failed:
        print("failed: " + ", ".join(failed))
        # A city that failed fails the run (audit A8-17); the others are already published.
        sys.exit(1)


if __name__ == "__main__":
    main()
