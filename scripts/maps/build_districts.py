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
import heapq
import json
import math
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
    # The administrative districts, as CityIndex.districtsQuery asks on a phone without this file, and the mapped
    # neighbourhood areas (audit 29 M-06: many Saudi and Jordanian cities have no admin_level 9-11 at all, so their file
    # was empty). An administrative district wins over a neighbourhood of the same name (parse).
    bb = f"({s},{w},{n},{e})"
    return ('[out:json][timeout:90];('
            f'rel[boundary=administrative][admin_level~"^(9|10|11)$"]{bb};'
            f'rel[place~"^(suburb|neighbourhood|quarter)$"]{bb};'
            f'way[place~"^(suburb|neighbourhood|quarter)$"]{bb};'
            ');out geom;')


def gave_up(body):
    """A busy server's 200 with no elements and a «timed out» remark is no answer (CityIndex.overpassGaveUp; M-06)."""
    remark = str(body.get("remark", "")).lower()
    return not isinstance(body.get("elements"), list) or "error" in remark or "timed out" in remark


def overpass(q):
    for attempt in range(3):
        for url in SERVERS:
            try:
                req = urllib.request.Request(url, data=urllib.parse.urlencode({"data": q}).encode(),
                                             headers={"User-Agent": "sabbaq-districts-build"})
                with urllib.request.urlopen(req, timeout=180) as r:
                    body = json.load(r)
                if not gave_up(body):
                    return body
                print(f"  {url}: {body.get('remark', 'no elements')}", file=sys.stderr)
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
    # As CityIndex.assembleRing (audit 27 M-02, 29 M-06): the closed ring of the largest area; an open chain only when
    # none closed and its closing chord is no longer than the longest edge the map drew in it (a gap the map left closes,
    # a missing stretch that would cut through the neighbours does not).
    closed = [r for r in rings if len(r) > 2 and same(r[0], r[-1])]
    if closed:
        best = max(closed, key=ring_area)
    else:
        near = [r for r in rings if len(r) > 2 and km(r[-1], r[0]) <= max(km(r[i], r[i + 1]) for i in range(len(r) - 1))]
        if not near:
            return []
        best = max(near, key=ring_area)
    return best[:-1] if len(best) > 1 and same(best[0], best[-1]) else best


def ring_area(r):
    a = 0.0
    for i in range(len(r)):
        j = (i + 1) % len(r)
        a += r[i][1] * r[j][0] - r[j][1] * r[i][0]
    return abs(a) / 2


def km(a, b):
    la1, lo1, la2, lo2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    h = math.sin((la2 - la1) / 2) ** 2 + math.cos(la1) * math.cos(la2) * math.sin((lo2 - lo1) / 2) ** 2
    return 6371.0 * 2 * math.asin(min(1.0, math.sqrt(h)))


def simplify(points, mx):
    """CityIndex.simplify: the same drops as rescanning every point each round (least area first, the earliest point on
    a tie), with a heap and neighbour links, O(n log n) (M-06: a 5,000-point boundary took millions of steps)."""
    if len(points) <= mx or mx < 3:
        return points
    n = len(points)
    prev = [(i - 1) % n for i in range(n)]
    nxt = [(i + 1) % n for i in range(n)]
    alive = [True] * n
    stamp = [0] * n

    def area(i):
        a, b, c = points[prev[i]], points[i], points[nxt[i]]
        return abs((b[1] - a[1]) * (c[0] - a[0]) - (c[1] - a[1]) * (b[0] - a[0]))

    heap = [(area(i), i, 0) for i in range(n)]
    heapq.heapify(heap)
    left = n
    while left > mx and heap:
        ar, i, st = heapq.heappop(heap)
        if not alive[i] or st != stamp[i]:
            continue
        alive[i] = False
        left -= 1
        p, q = prev[i], nxt[i]
        nxt[p], prev[q] = q, p
        for k in (p, q):
            stamp[k] += 1
            heapq.heappush(heap, (area(k), k, stamp[k]))
    return [points[i] for i in range(n) if alive[i]]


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
        if rel.get("type") == "way":
            # A neighbourhood drawn as one closed way (query).
            ways = [[(g["lat"], g["lon"]) for g in rel.get("geometry", []) if "lat" in g and "lon" in g]]
        else:
            # Outer members only, as CityIndex.parseDistricts takes them (an «inner» or other role is not the outline).
            ways = [[(g["lat"], g["lon"]) for g in m.get("geometry", []) if "lat" in g and "lon" in g]
                    for m in rel.get("members", []) if m.get("type") == "way" and m.get("role", "") in ("outer", "")]
        ring = assemble_ring([w for w in ways if len(w) >= 2])
        # Every other name the district goes by («As Salamah» beside «السلامة»): offers write it in either script and
        # the phone places an address by its district's name (DistrictMatch).
        # One spelling once whatever its case (M-06: «Al Olaya» and «al olaya» took two of the six places).
        alt, seen = [], {name.casefold()}
        for k in ("name", "name:en", "name:ar", "alt_name", "alt_name:en", "alt_name:ar", "official_name", "official_name:en", "old_name"):
            for v in tags.get(k, "").split(";"):
                v = v.strip()
                if v and v.casefold() not in seen:
                    seen.add(v.casefold())
                    alt.append(v)
        if len(ring) >= 3:
            # A neighbourhood is level 12, under every administrative level, so the smaller wins where both exist.
            if not tags.get("boundary") == "administrative":
                level = 12
            d = {"n": name, "l": level, "p": [[round(p[0], 6), round(p[1], 6)] for p in simplify(ring, MAX_CORNERS)]}
            if alt:
                d["a"] = alt[:6]
            out.append(d)
    # An administrative district first; a neighbourhood of a name already there is the same place.
    out.sort(key=lambda d: d["l"] == 12)
    kept, names = [], set()
    for d in out:
        key = d["n"].casefold()
        if d["l"] == 12 and key in names:
            continue
        names.add(key)
        kept.append(d)
    return kept


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--upload", action="store_true")
    ap.add_argument("--only", help="comma-separated city ids")
    ap.add_argument("--country", default="sa", help="sa or jo")
    a = ap.parse_args()
    import build_city_packs
    build_city_packs.set_country(a.country)
    cities = json.load(open(build_city_packs.cities_file(), encoding="utf-8"))["cities"]
    if a.only:
        # Each name checked, spaces allowed (audit 07 M-06: «--only ryadh» or «riyadh, jeddah» built nothing and exited 0).
        wanted = [x.strip() for x in a.only.split(",") if x.strip()]
        unknown = [x for x in wanted if x not in {c["id"] for c in cities}]
        if unknown or not wanted:
            sys.exit(f"--only names no city of cities_{a.country}.json: {', '.join(unknown) or '(empty)'}; nothing built")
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
    # Files without the manifest that names them would be refused by every phone until the next manifest (audit 29
    # H-04): nothing goes up when it cannot be read.
    if a.upload and manifest is None:
        sys.exit("the published manifest could not be read (SUPABASE_URL); nothing uploaded")
    if a.upload:
        for city, path in done:
            upload(path, f"{a.country}/districts/{city}.json", "application/json", "max-age=86400")
        print(f"uploaded {len(done)} cities")
        if manifest is not None:
            # The manifest's one cache time, as the other two scripts write it (H-04: an hour here, five minutes there).
            upload(mpath, f"{a.country}/manifest.json", "application/json", "max-age=300")
    if failed:
        print("failed: " + ", ".join(failed))
        # A city that failed fails the run (audit A8-17); the others are already published.
        sys.exit(1)


if __name__ == "__main__":
    main()
