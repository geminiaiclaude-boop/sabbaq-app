#!/usr/bin/env python3
"""Builds every Saudi city's street and place names from its own map pack and, with --upload, publishes them.

A saved zone gets its names from the phone's copy of its city (CityIndexStore.localNames) at once instead of asking
the public map servers (22-40 s per zone, often nothing; 190 s for one dense square when building). The names come
from the same Protomaps packs the app already shows (build_city_packs.py): every named road, point of interest and
place at zoom 15, so no map server is asked at all. Each name keeps one point per ~110 m of its course.

Output, names/<city>.json:  {"v":1,"n":[[["name","name:ar","name:en"...],[lat*1e5,lon*1e5,...]], ...]}
(read by ZoneCacheWarm.parseCityNames).

    python scripts/maps/build_street_names.py --packs C:/Tools/sabbaq-maps --out C:/Tools/sabbaq-maps
    python scripts/maps/build_street_names.py ... --upload   # SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY

Run it after the monthly map build, on the packs it produced.
"""
import argparse
import glob
import gzip
import json
import math
import mmap
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

LAYERS = {"roads", "pois", "places"}
NAME_KEYS = ("name", "name:ar", "name:en", "name2", "name3")
ZOOM = 15
GRID = 1000  # one point per 0.001° (about 110 m) of a name's course


# ---------------------------------------------------------------- protobuf

def varint(buf, i):
    shift = result = 0
    while True:
        b = buf[i]
        i += 1
        result |= (b & 0x7F) << shift
        if b < 0x80:
            return result, i
        shift += 7


def fields(buf):
    """(field number, wire type, value) of every field; length-delimited values as bytes."""
    i, n = 0, len(buf)
    while i < n:
        key, i = varint(buf, i)
        num, wt = key >> 3, key & 7
        if wt == 0:
            v, i = varint(buf, i)
        elif wt == 1:
            v = buf[i:i + 8]; i += 8
        elif wt == 2:
            ln, i = varint(buf, i)
            v = buf[i:i + ln]; i += ln
        elif wt == 5:
            v = buf[i:i + 4]; i += 4
        else:
            raise ValueError(f"wire type {wt}")
        yield num, wt, v


def packed(buf):
    out, i = [], 0
    while i < len(buf):
        v, i = varint(buf, i)
        out.append(v)
    return out


def zigzag(v):
    return (v >> 1) ^ -(v & 1)


# ---------------------------------------------------------------- PMTiles v3

def tile_id_to_zxy(tid):
    acc, z = 0, 0
    while True:
        num = 1 << (2 * z)
        if acc + num > tid:
            break
        acc += num
        z += 1
    d, n = tid - acc, 1 << z
    x = y = 0
    s, t = 1, d
    while s < n:
        rx = 1 & (t // 2)
        ry = 1 & (t ^ rx)
        if ry == 0:
            if rx == 1:
                x, y = s - 1 - x, s - 1 - y
            x, y = y, x
        x += s * rx
        y += s * ry
        t //= 4
        s *= 2
    return z, x, y


def directory(raw):
    buf = gzip.decompress(raw)
    n, i = varint(buf, 0)
    ids, last = [], 0
    for _ in range(n):
        v, i = varint(buf, i); last += v; ids.append(last)
    runs = []
    for _ in range(n):
        v, i = varint(buf, i); runs.append(v)
    lens = []
    for _ in range(n):
        v, i = varint(buf, i); lens.append(v)
    offs = []
    for k in range(n):
        v, i = varint(buf, i)
        offs.append(offs[k - 1] + lens[k - 1] if v == 0 and k > 0 else v - 1)
    return list(zip(ids, runs, lens, offs))


def pmtiles_tiles(path, zoom):
    """(x, y, gunzipped tile) of every tile at [zoom]."""
    # Mapped, not read whole (M-07: up to 50 MB in memory per city).
    with open(path, "rb") as f, mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ) as data:
        yield from _tiles(data, path, zoom)


def _tiles(data, path, zoom):
    if data[:7] != b"PMTiles" or data[7] != 3:
        raise ValueError(f"{path}: not PMTiles v3")
    root_off, root_len, _, _, leaf_off, _, tile_off = struct.unpack_from("<7Q", data, 8)
    if data[97] != 2 or data[98] != 2:  # internal and tile compression: gzip
        raise ValueError(f"{path}: compression is not gzip")
    stack = [(root_off, root_len)]
    while stack:
        off, ln = stack.pop()
        for tid, run, length, toff in directory(data[off:off + ln]):
            if run == 0:
                stack.append((leaf_off + toff, length))
                continue
            for r in range(run):
                z, x, y = tile_id_to_zxy(tid + r)
                if z == zoom:
                    yield x, y, gzip.decompress(data[tile_off + toff:tile_off + toff + length])


# ---------------------------------------------------------------- MVT

def value_of(buf):
    for num, _, v in fields(buf):
        if num == 1:
            return v.decode("utf-8", "replace")
    return None


def mvt_names(tile, z, x, y, out):
    """Adds every named feature of the wanted layers to out: name tuple -> set of grid points."""
    for num, _, layer in fields(tile):
        if num != 3:
            continue
        name, feats, keys, values, extent = None, [], [], [], 4096
        for ln, _, lv in fields(layer):
            if ln == 1: name = lv.decode()
            elif ln == 2: feats.append(lv)
            elif ln == 3: keys.append(lv.decode())
            elif ln == 4: values.append(value_of(lv))
            elif ln == 5: extent = lv
        if name not in LAYERS:
            continue
        n = 1 << z
        for feat in feats:
            tags, geom = [], []
            for fn, _, fv in fields(feat):
                if fn == 2: tags = packed(fv)
                elif fn == 4: geom = packed(fv)
            props = {keys[tags[k]]: values[tags[k + 1]] for k in range(0, len(tags) - 1, 2)}
            labels = tuple(dict.fromkeys(s.strip() for k in NAME_KEYS if (s := props.get(k)) and str(s).strip()))
            if not labels:
                continue
            pts, cx, cy, i = out.setdefault(labels, set()), 0, 0, 0
            while i < len(geom):
                cmd, count = geom[i] & 7, geom[i] >> 3
                i += 1
                if cmd == 7:
                    continue
                for _ in range(count):
                    cx += zigzag(geom[i]); cy += zigzag(geom[i + 1]); i += 2
                    # A point in the tile's buffer belongs to its neighbour, which holds it too (M-07: kept twice).
                    if not (0 <= cx < extent and 0 <= cy < extent):
                        continue
                    lon = (x + cx / extent) / n * 360.0 - 180.0
                    lat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (y + cy / extent) / n))))
                    pts.add((round(lat * GRID), round(lon * GRID)))


def city_names(pack):
    out = {}
    for x, y, tile in pmtiles_tiles(pack, ZOOM):
        mvt_names(tile, ZOOM, x, y, out)
    scale = 100000 // GRID
    rows = []
    # One street under its first name (M-07: a piece without its English name was another entry of the same street).
    merged = {}
    for labels, pts in out.items():
        m = merged.setdefault(labels[0], [{}, set()])
        m[0].update(dict.fromkeys(labels))
        m[1] |= pts
    for labels, pts in ((tuple(v[0]), v[1]) for v in merged.values()):
        flat = []
        for la, lo in sorted(pts):
            flat += [la * scale, lo * scale]
        rows.append([list(labels), flat])
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--packs", required=True, help="folder with <city>-<build>.pmtiles from build_city_packs.py")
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
    folder = os.path.join(a.out, "names")
    os.makedirs(folder, exist_ok=True)
    done, failed = [], []
    for c in cities:
        packs = sorted(glob.glob(os.path.join(a.packs, f"{c['id']}-*.pmtiles")))
        if not packs:
            failed.append(c["id"]); print(f"{c['id']}: no map pack"); continue
        rows = city_names(packs[-1])
        if not rows:
            failed.append(c["id"]); print(f"{c['id']}: no names"); continue
        path = os.path.join(folder, f"{c['id']}.json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump({"v": 1, "n": rows}, f, ensure_ascii=False, separators=(",", ":"))
        print(f"{c['id']}: {len(rows)} names, {os.path.getsize(path) / 1024:.0f} KB")
        done.append((c["id"], path))
    # The manifest names each city's names file by its SHA-256: a phone fetches the file again as soon as it changes,
    # within the day it rereads the manifest (owner, 2026-11-22). Files first, the manifest last, as for the packs.
    from build_city_packs import published_manifest, sha256
    manifest = published_manifest()
    if manifest is not None:
        shas = {city: sha256(path) for city, path in done}
        for p in manifest.get("packs", []):
            if p.get("id") in shas:
                p["names_sha256"] = shas[p["id"]]
        mpath = os.path.join(a.out, "manifest.json")
        with open(mpath, "w", encoding="utf-8") as f:
            json.dump(manifest, f, ensure_ascii=False, indent=1)
        print(f"manifest with the names' SHA: {mpath}")
    else:
        print("the published manifest could not be read (SUPABASE_URL): the phones keep the monthly refresh")
    # As the districts: no files without the manifest that names them (audit 29 H-04).
    if a.upload and manifest is None:
        sys.exit("the published manifest could not be read (SUPABASE_URL); nothing uploaded")
    if a.upload:
        from build_city_packs import upload
        for city, path in done:
            upload(path, f"{a.country}/names/{city}.json", "application/json", "max-age=86400")
        # The manifest only when a city's names changed: with none done it would send the phones the same manifest.
        if manifest is not None and done:
            upload(os.path.join(a.out, "manifest.json"), f"{a.country}/manifest.json", "application/json", "max-age=300")
        print(f"uploaded {len(done)} cities" + (" and the manifest" if manifest is not None else ""))
    if failed:
        print("failed: " + ", ".join(failed))
        # A city that failed fails the run (audit A8-17); the others are already published.
        sys.exit(1)


if __name__ == "__main__":
    main()
