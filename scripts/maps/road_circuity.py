# Road ÷ straight-line distance per Sabbaq city (RoadCircuity.kt): 30 OSRM driving routes per city, one request a second
# (the public server's limit). python scripts/maps/road_circuity.py ; writes circuity_all.json beside it.
import json, math, random, time, urllib.request, statistics, sys
random.seed(7)
import os
R = os.path.dirname(os.path.abspath(__file__)) + "/"
load = lambda f: (lambda d: d if isinstance(d, list) else d["cities"])(json.load(open(R + f, encoding="utf-8")))
cities = load("cities_sa.json") + load("cities_jo.json")
def hav(a, b, c, d):
    p1, p2 = math.radians(a), math.radians(c); dp = p2 - p1; dl = math.radians(d - b)
    h = math.sin(dp/2)**2 + math.cos(p1)*math.cos(p2)*math.sin(dl/2)**2
    return 2*6371.0*math.asin(math.sqrt(h))
out = {}
for c in cities:
    w0, s0, e0, n0 = c["bbox"]; rows = []; tries = 0
    while len(rows) < 30 and tries < 90:
        tries += 1
        a = (random.uniform(s0, n0), random.uniform(w0, e0)); b = (random.uniform(s0, n0), random.uniform(w0, e0))
        url = f"http://router.project-osrm.org/route/v1/driving/{a[1]:.5f},{a[0]:.5f};{b[1]:.5f},{b[0]:.5f}?overview=false"
        try: j = json.load(urllib.request.urlopen(url, timeout=15))
        except Exception: time.sleep(3); continue
        finally: time.sleep(1.05)
        if j.get("code") != "Ok": continue
        w = j["waypoints"]
        if max(w[0]["distance"], w[1]["distance"]) > 250: continue
        (lo1, la1), (lo2, la2) = w[0]["location"], w[1]["location"]
        s = hav(la1, lo1, la2, lo2); r = j["routes"][0]["distance"] / 1000.0
        if s < 2 or s > 60: continue
        rows.append((round(s, 2), round(r, 2)))
    out[c["id"]] = rows
    rs = sorted(r / s for s, r in rows)
    if rs: print(f'{c["id"]}: n={len(rs)} median={statistics.median(rs):.2f} p75={rs[int(0.75*len(rs))]:.2f}', flush=True)
    else: print(f'{c["id"]}: n=0', flush=True)
    json.dump(out, open("circuity_all.json", "w"))
allr = sorted(r / s for rows in out.values() for s, r in rows)
print(f"ALL n={len(allr)} median={statistics.median(allr):.2f} p75={allr[int(.75*len(allr))]:.2f} p90={allr[int(.9*len(allr))]:.2f}", flush=True)
