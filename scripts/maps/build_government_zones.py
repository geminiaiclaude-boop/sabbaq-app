#!/usr/bin/env python3
"""Adds Saudi airports, embassies and consulates, and named road checkpoints to the ready zones list.

The list the administration publishes (docs/default-zones-sa.json, copied to admin/src/main/assets/zones/ for the admin
panel's «إضافة القائمة الجاهزة»; AdminZoneTextTest keeps the two equal). Zones already in the list stay as they are;
new ones are added from OpenStreetMap:
  - airports with an IATA code: the airport area from the city's map pack as a convex hull (100 corners at most),
    or a ~1.6 km square for an airport outside every pack;
  - embassies and consulates (office=diplomatic, amenity=embassy) with a name, outside a zone already listed (the
    Riyadh diplomatic quarter holds most): a square of about 150 m around the building;
  - checkpoints named as such («تفتيش», «Checkpoint»), not company or hotel gates: a square of about 1 km around them.
Each zone gets the city whose box (cities_sa.json) holds it, or the nearest city: no zone is country-wide.

    python scripts/maps/build_government_zones.py            # from gov_raw.json and the city packs; no map server
    python scripts/maps/build_government_zones.py --fetch    # renews gov_raw.json from OpenStreetMap first

Publishing the list to every driver stays the administration's decision (MAINTAINERS_HANDBOOK, zones §2).
"""
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, HERE)
from build_districts import overpass  # noqa: E402

# The country (owner 2026-12-01: Jordan's ready places as Saudi Arabia's): SABBAQ_COUNTRY=jo builds Jordan's list.
COUNTRY = os.environ.get("SABBAQ_COUNTRY", "sa")
DOCS = os.path.join(ROOT, "docs", f"default-zones-{COUNTRY}.json")
ASSET = os.path.join(ROOT, "admin", "src", "main", "assets", "zones", f"default_zones_{COUNTRY}.json")
SA = f'area["ISO3166-1"="{COUNTRY.upper()}"][admin_level=2]->.sa;'
EMBASSY_HALF = 0.0007    # ~150 m square
CHECKPOINT_HALF = 0.0045  # ~1 km square
SKIP_EMBASSY = ("residence", "سكن", "passport", "visa", "الجوازات الهندية")
SKIP_AIRPORT = ("قاعدة", "air base", "العسكرية", "military")
SKIP_CHECKPOINT = ("aramco", "gate", "hotel", "sheraton", "royal commission", "أمن المنشآت", "sro:", "entrance")
SAME_PLACE = 0.003  # one place mapped twice (a building and its point) lies within ~300 m


RAW = os.path.join(os.environ.get("SABBAQ_MAPS", r"C:\Tools\sabbaq-maps"), "gov_raw.json" if COUNTRY == "sa" else f"gov_raw_{COUNTRY}.json")
PACKS = os.environ.get("SABBAQ_MAPS", r"C:\Tools\sabbaq-maps")
AIRPORT_HALF = 0.015  # ~1.6 km square for an airport outside every city pack
QUERIES = {
    "airports": '(way["aeroway"="aerodrome"]["iata"](area.sa);relation["aeroway"="aerodrome"]["iata"](area.sa););out tags center;',
    "embassies": '(nwr["office"="diplomatic"](area.sa);nwr["amenity"="embassy"](area.sa););out tags center;',
    "checkpoints": '(nwr["barrier"="checkpoint"](area.sa);nwr["police"="checkpoint"](area.sa);nwr["name"~"تفتيش|[Cc]heckpoint"](area.sa););out tags center;',
}


def load_raw(fetch):
    """The three lists from OpenStreetMap, kept in gov_raw.json so a rebuild needs no map server (--fetch renews them)."""
    if fetch or not os.path.exists(RAW):
        raw = {}
        for key, q in QUERIES.items():
            body = overpass("[out:json][timeout:180];" + SA + q)
            if body is None:
                sys.exit(f"{key}: no map server answered; the previous gov_raw.json stays")
            raw[key] = body["elements"]
        # Its folder made and the file closed before it is read back (audit 07 M-06).
        os.makedirs(os.path.dirname(RAW) or ".", exist_ok=True)
        with open(RAW, "w", encoding="utf-8") as f:
            json.dump(raw, f, ensure_ascii=False)
        return raw
    with open(RAW, encoding="utf-8") as f:
        return json.load(f)


def airport_outline(lat, lon):
    """The airport's area from its city's map pack (landuse «aerodrome» at zoom 13 within ~6 km), or None outside every pack."""
    import glob
    from build_street_names import fields, packed, pmtiles_tiles, value_of, zigzag
    for c in cities():
        w, s, e, n = c["bbox"]
        if not (w <= lon <= e and s <= lat <= n):
            continue
        packs = sorted(glob.glob(os.path.join(PACKS, f"{c['id']}-*.pmtiles")))
        if not packs:
            return None
        pts, z = [], 13
        for x, y, tile in pmtiles_tiles(packs[-1], z):
            for num, _, layer in fields(tile):
                if num != 3:
                    continue
                name, feats, keys, vals, extent = None, [], [], [], 4096
                for ln, _, lv in fields(layer):
                    if ln == 1: name = lv.decode()
                    elif ln == 2: feats.append(lv)
                    elif ln == 3: keys.append(lv.decode())
                    elif ln == 4: vals.append(value_of(lv))
                    elif ln == 5: extent = lv
                if name != "landuse":
                    continue
                for f in feats:
                    tags, geom = [], []
                    for fn, _, fv in fields(f):
                        if fn == 2: tags = packed(fv)
                        elif fn == 4: geom = packed(fv)
                    if {keys[tags[k]]: vals[tags[k + 1]] for k in range(0, len(tags) - 1, 2)}.get("kind") != "aerodrome":
                        continue
                    cx = cy = i = 0
                    found = []
                    while i < len(geom):
                        cmd, count = geom[i] & 7, geom[i] >> 3
                        i += 1
                        if cmd == 7:
                            continue
                        for _ in range(count):
                            cx += zigzag(geom[i]); cy += zigzag(geom[i + 1]); i += 2
                            n2 = 1 << z
                            plon = (x + cx / extent) / n2 * 360.0 - 180.0
                            plat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (y + cy / extent) / n2))))
                            found.append((plat, plon))
                    if any(abs(a - lat) < 0.06 and abs(b - lon) < 0.06 for a, b in found):
                        pts += found
        return pts if len(pts) >= 3 else None
    return None


_CITIES = None


def cities():
    # The country's own cities (audit 29 H-06): SABBAQ_COUNTRY=jo for Jordan's. Read once (M-07: read again for every place).
    global _CITIES
    if _CITIES is None:
        country = os.environ.get("SABBAQ_COUNTRY", "sa")
        with open(os.path.join(HERE, f"cities_{country}.json"), encoding="utf-8") as f:
            _CITIES = json.load(f)["cities"]
    return _CITIES


# A place farther than this from every city's box belongs to none (M-07): the nearest city was up to 325 km away, so its
# drivers saw an airport they never reach and the place's own drivers (Al-Ula, NEOM, Qurayyat) saw nothing. Such a place
# is country-wide, which every phone in the country applies.
NEAR_KM = 40


def city_of(lat, lon):
    """The city whose box holds the place, else the nearest one within NEAR_KM, else "" (the whole country): each driver
    sees his own city's places (owner, 2026-11-11), and a place outside every city is everyone's."""
    def gap_km(c):
        w, s, e, n = c["bbox"]
        dy = max(s - lat, 0, lat - n) * 110.54
        dx = max(w - lon, 0, lon - e) * 111.32 * math.cos(math.radians(lat))
        return math.hypot(dx, dy)
    best = min(cities(), key=gap_km)
    return best["id"] if gap_km(best) <= NEAR_KM else ""


def placed(zone):
    """A country-wide place is written without a city (the server refuses an empty one; 0022)."""
    if not zone.get("city"):
        zone.pop("city", None)
    return zone


def hull(points):
    pts = sorted(set(points))
    if len(pts) < 3:
        return pts

    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    lower, upper = [], []
    for p in pts:
        while len(lower) >= 2 and cross(lower[-2], lower[-1], p) <= 0:
            lower.pop()
        lower.append(p)
    for p in reversed(pts):
        while len(upper) >= 2 and cross(upper[-2], upper[-1], p) <= 0:
            upper.pop()
        upper.append(p)
    ring = lower[:-1] + upper[:-1]
    # The corners that carry the shape, smallest triangle first (M-07: every other corner was dropped at once).
    from build_districts import simplify
    return simplify(ring, 100)


def square(lat, lon, half):
    # A square on the ground: a degree of longitude is shorter than one of latitude by cos(lat) (M-07: 10-15% narrower).
    hl = half / math.cos(math.radians(lat))
    return [[round(lat + half, 6), round(lon - hl, 6)], [round(lat + half, 6), round(lon + hl, 6)],
            [round(lat - half, 6), round(lon + hl, 6)], [round(lat - half, 6), round(lon - hl, 6)]]


def inside(lat, lon, ring):
    hit, j = False, len(ring) - 1
    for i in range(len(ring)):
        yi, xi = ring[i]; yj, xj = ring[j]
        if (yi > lat) != (yj > lat) and lon < (xj - xi) * (lat - yi) / (yj - yi) + xi:
            hit = not hit
        j = i
    return hit


def name_of(tags, limit=60):
    """Arabic first; a long name is cut at a word, never inside one (the list allows 60 characters)."""
    name = " ".join((tags.get("name:ar") or tags.get("name") or tags.get("name:en") or "").split())
    if len(name) > limit:
        name = name[:limit].rsplit(" ", 1)[0].rstrip(" ،,-")
    return name


def center(e):
    c = e.get("center") or e
    return c.get("lat"), c.get("lon")


def zone_id(z):
    """The place's fixed id: sha1 of country, city and name, 16 hex characters (SharedZones.ZONE_ID)."""
    import hashlib
    return hashlib.sha1(f"{COUNTRY}|{z.get('city') or ''}|{z['name']}".encode("utf-8")).hexdigest()[:16]


def main():
    with open(DOCS, encoding="utf-8") as f:
        zones = json.load(f)
    known_names = {z["name"] for z in zones}
    rings = [z["points"] for z in zones]
    added = []

    def covered(lat, lon):
        return any(inside(lat, lon, r) for r in rings)

    def mid(points):
        return sum(p[0] for p in points) / len(points), sum(p[1] for p in points) / len(points)

    def add(zone):
        zone = placed(zone)
        if zone["name"] in known_names or len(zone["points"]) < 3:
            return
        la, lo = mid(zone["points"])
        if any(z["category"] == zone["category"] and abs(mid(z["points"])[0] - la) < SAME_PLACE
               and abs(mid(z["points"])[1] - lo) < SAME_PLACE for z in zones):
            return  # the same place under a second name
        known_names.add(zone["name"]); rings.append(zone["points"]); zones.append(zone); added.append(zone)

    raw = load_raw(fetch="--fetch" in sys.argv)
    for e in raw["airports"]:
        tags = e.get("tags", {})
        text = " ".join(tags.get(k, "") for k in ("name", "name:en", "name:ar")).lower()
        lat, lon = center(e)
        if lat is None or covered(lat, lon) or any(w in text for w in SKIP_AIRPORT):  # air bases are not a destination
            continue
        outline = airport_outline(lat, lon) or [tuple(p) for p in square(lat, lon, AIRPORT_HALF)]
        name = name_of(tags)
        if "مطار" not in name and "airport" not in name.lower():
            name = name_of({"name": "مطار " + name})
        add({"name": name, "city": city_of(lat, lon), "category": "airport", "active": True,
             "points": [[round(a, 6), round(b, 6)] for a, b in hull(outline)]})

    for e in raw["embassies"]:
        tags = e.get("tags", {})
        name = name_of(tags)
        text = " ".join(tags.get(k, "") for k in ("name", "name:en", "name:ar")).lower()
        if not name or tags.get("diplomatic") == "non_diplomatic" or any(w in text for w in SKIP_EMBASSY):
            continue
        lat, lon = center(e)
        if lat is None or covered(lat, lon):
            continue
        add({"name": name, "city": city_of(lat, lon), "category": "embassy", "active": True, "points": square(lat, lon, EMBASSY_HALF)})

    for e in raw["checkpoints"]:
        tags = e.get("tags", {})
        name = name_of(tags)
        text = " ".join(tags.get(k, "") for k in ("name", "name:en", "name:ar")).lower()
        if not name or not any(w in text for w in ("تفتيش", "checkpoint")) or name.lower() in ("checkpoint", "مركز تفتيش")                 or any(w in text for w in SKIP_CHECKPOINT):
            continue
        lat, lon = center(e)
        if lat is None or covered(lat, lon):
            continue
        add({"name": name, "city": city_of(lat, lon), "category": "government", "active": True, "points": square(lat, lon, CHECKPOINT_HALF)})

    if not added:
        print("nothing new (or the map servers did not answer)"); return
    # A fixed id per place (Gemini 279 #240): the country, city and name hashed, so the driver's per-place switch
    # (SharedZones.keyFor «#id») follows the place across rebuilds of the list.
    zones = [z if z.get("id") else {"id": zone_id(z), **z} for z in zones]
    # The files' own layout (1-space indent, LF as stored in git, no final newline): a run shows only the added zones.
    text = json.dumps(zones, ensure_ascii=False, indent=1)
    for path in (DOCS, ASSET):
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
    for z in added:
        print(f"+ {z['category']:<10} {z['city'] or '(country)':<9} {len(z['points']):>3} pts  {z['name']}")
    print(f"{len(added)} added, {len(zones)} in the list")


if __name__ == "__main__":
    main()
