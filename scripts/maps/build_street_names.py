#!/usr/bin/env python3
"""Builds every Saudi city's street and place names and, with --upload, publishes them next to the maps.

A saved zone gets its names from the phone's own copy of its city (CityIndexStore.localNames) in a moment
instead of asking the public map servers (22-40 s, often nothing) for every zone. For each city in
cities_sa.json: the same elements the app asks for a zone (ZoneCacheWarm.overpassQuery: named roads,
amenities, shops, tourism and offices), over the city's box in tiles, each way cut to at most 8 of its
points and every coordinate to 5 decimals, written as names/<city>.json in the Overpass answer's own shape
({"elements": [...]}) so the app reads it with ZoneCacheWarm.parseOverpass unchanged.

    python scripts/maps/build_street_names.py --out D:/maps
    python scripts/maps/build_street_names.py --out D:/maps --upload   # SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY

Run it with the monthly map build. A city whose tiles do not all answer keeps its previous file on the server.
"""
import argparse
import json
import math
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from build_city_packs import upload  # noqa: E402
from build_districts import overpass  # noqa: E402

NAME_TAGS = ("name", "name:en", "name:ar", "int_name")  # ZoneCacheWarm.NAME_TAGS
TILE_DEG = 0.15
MAX_WAY_POINTS = 8


def query(s, w, n, e):
    # The filters of ZoneCacheWarm.overpassQuery, over a box instead of a zone.
    b = f"({s},{w},{n},{e})"
    return ("[out:json][timeout:180];("
            f'way["highway"]["name"]{b};node["amenity"]["name"]{b};way["amenity"]["name"]{b};'
            f'node["shop"]["name"]{b};way["shop"]["name"]{b};node["tourism"]["name"]{b};'
            f'way["tourism"]["name"]{b};node["office"]["name"]{b};'
            ");out geom;")


def tiles(bbox):
    w, s, e, n = bbox
    rows = max(1, math.ceil((n - s) / TILE_DEG))
    cols = max(1, math.ceil((e - w) / TILE_DEG))
    for i in range(rows):
        for j in range(cols):
            yield (s + (n - s) * i / rows, w + (e - w) * j / cols, s + (n - s) * (i + 1) / rows, w + (e - w) * (j + 1) / cols)


def thin(points, keep):
    if len(points) <= keep:
        return points
    step = (len(points) - 1) / (keep - 1)
    return [points[round(i * step)] for i in range(keep)]


def compact(element):
    tags = {k: v for k, v in (element.get("tags") or {}).items() if k in NAME_TAGS and str(v).strip()}
    if not tags:
        return None
    if "lat" in element and "lon" in element:
        return {"tags": tags, "lat": round(element["lat"], 5), "lon": round(element["lon"], 5)}
    geometry = [g for g in element.get("geometry") or [] if "lat" in g and "lon" in g]
    if not geometry:
        return None
    return {"tags": tags, "geometry": [{"lat": round(g["lat"], 5), "lon": round(g["lon"], 5)} for g in thin(geometry, MAX_WAY_POINTS)]}


def city_elements(bbox):
    """Every element of the city's tiles once, or None when a tile did not answer (the city keeps its old file)."""
    seen, out = set(), []
    for s, w, n, e in tiles(bbox):
        body = overpass(query(s, w, n, e))
        if body is None:
            return None
        for el in body.get("elements", []):
            key = (el.get("type"), el.get("id"))
            if key in seen:
                continue
            seen.add(key)
            c = compact(el)
            if c:
                out.append(c)
        time.sleep(5)  # the public servers ask for pauses between heavy queries
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--upload", action="store_true")
    ap.add_argument("--only", help="comma-separated city ids")
    a = ap.parse_args()
    cities = json.load(open(os.path.join(HERE, "cities_sa.json"), encoding="utf-8"))["cities"]
    if a.only:
        cities = [c for c in cities if c["id"] in a.only.split(",")]
    folder = os.path.join(a.out, "names")
    os.makedirs(folder, exist_ok=True)
    done, failed = [], []
    for c in cities:
        elements = city_elements(c["bbox"])
        if not elements:
            failed.append(c["id"])
            print(f"{c['id']}: incomplete (kept the previous file)")
            continue
        path = os.path.join(folder, f"{c['id']}.json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump({"elements": elements}, f, ensure_ascii=False, separators=(",", ":"))
        print(f"{c['id']}: {len(elements)} names, {os.path.getsize(path) / 1024:.0f} KB")
        done.append((c["id"], path))
    if a.upload:
        for city, path in done:
            upload(path, f"sa/names/{city}.json", "application/json", "max-age=86400")
        print(f"uploaded {len(done)} cities")
    if failed:
        print("failed: " + ", ".join(failed))


if __name__ == "__main__":
    main()
