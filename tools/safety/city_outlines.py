#!/usr/bin/env python3
"""Builds `city_outlines.json`: the boundary of a bundled city row that no area table outlines, for `CityOutlines`.

  python3 -I tools/safety/city_outlines.py PARIS ROME > core/src/main/resources/app/vela/core/safety/city_outlines.json

PARIS  IGN, ADMIN EXPRESS COG CARTO, the commune 75056 (data.geopf.fr/wfs, ADMINEXPRESS-COG-CARTO.LATEST:commune, CRS:84)
ROME   geoBoundaries, gbOpen ITA ADM3 simplified (ISTAT), which holds the metropolitan city of Rome

An outline is the area its figures cover: the row of Rome counts the whole metropolitan city. Holes are left out.
"""
import json, math, sys

CITIES = [("FR", "Paris", 48.8566, 2.3522, 15), ("IT", "Rome", 41.892, 12.511, 100)]


def rings(path, lat, lng):
    for feature in json.load(open(path))["features"]:
        shape = feature["geometry"]
        parts = shape["coordinates"] if shape["type"] == "MultiPolygon" else [shape["coordinates"]]
        outer = [[(y, x) for x, y, *_ in part[0]] for part in parts]
        if any(inside(ring, lat, lng) for ring in outer):
            return outer
    raise SystemExit(f"{path}: no area holds {lat}, {lng}")


def inside(ring, lat, lng):
    odd = False
    for (y1, x1), (y2, x2) in zip(ring, ring[1:]):
        if (y1 > lat) != (y2 > lat) and lng < x1 + (lat - y1) / (y2 - y1) * (x2 - x1):
            odd = not odd
    return odd


def simplify(ring, meters):
    """Douglas and Peucker, on a closed ring cut at its two far ends."""
    wide = math.cos(math.radians(ring[0][0]))

    def off(p, a, b):
        px, py, bx, by = (p[1] - a[1]) * wide, p[0] - a[0], (b[1] - a[1]) * wide, b[0] - a[0]
        t = max(0, min(1, (px * bx + py * by) / (bx * bx + by * by or 1)))
        return math.hypot(px - t * bx, py - t * by) * 111_320

    def cut(line):
        if len(line) < 3:
            return line
        far = max(range(1, len(line) - 1), key=lambda i: off(line[i], line[0], line[-1]))
        if off(line[far], line[0], line[-1]) <= meters:
            return [line[0], line[-1]]
        return cut(line[: far + 1])[:-1] + cut(line[far:])

    half = max(range(len(ring)), key=lambda i: math.dist(ring[i], ring[0]))
    return cut(ring[: half + 1])[:-1] + cut(ring[half:])[:-1]


def encode(ring):
    """The encoded polyline with 5 decimals."""
    text, last = "", (0, 0)
    for point in ring:
        now = tuple(round(v * 1e5) for v in point)
        for a, b in zip(now, last):
            v = (a - b) << 1
            v = ~v if v < 0 else v
            while v >= 0x20:
                text, v = text + chr((0x20 | (v & 0x1F)) + 63), v >> 5
            text += chr(v + 63)
        last = now
    return text


geo = {f"{iso}/{name}": [encode(simplify(r, tolerance)) for r in rings(path, lat, lng)] for path, (iso, name, lat, lng, tolerance) in zip(sys.argv[1:], CITIES)}
print(json.dumps({
    "sources": {"FR/Paris": "IGN ADMIN EXPRESS, Etalab Open License 2.0", "IT/Rome": "ISTAT through geoBoundaries, CC BY 3.0"},
    "geo_digits": 5, "geo": geo,
}, ensure_ascii=False, separators=(",", ":")))
