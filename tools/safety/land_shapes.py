#!/usr/bin/env python3
"""Builds `land_shapes.bin`: the land of each country as the zoomed-out Safety map tints it, read by `LandShapes`.

  python3 -I tools/safety/land_shapes.py ne_10m_admin_0_countries.zip core/src/main/resources/app/vela/core/safety/land_shapes.bin

The zip is Natural Earth 1:10m Admin 0 countries (public domain, naturalearthdata.com). Holes are left out. The country lookup has its
own, coarser outlines (`outlines.bin`).

Layout: the number of rings, then for each its country (two ASCII letters), its box (south, west, north, east) and the position of its
points, then the points of every ring: their number and the steps from point to point, as in `us_outlines.bin`.
"""
import struct, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from us_areas import area, shapes, thin

UNITS = 1_000           # one unit is 0.001 degree, 111 m
TOLERANCE = 0.003       # degrees an outline may move when it is thinned, about 330 m
SMALLEST = 0.0002       # square degrees, about 2 square km: a smaller island is dropped
# Pieces the file gives no country code or another one, under the country the lookup answers with.
CODES = {"N. Cyprus": "CY", "Somaliland": "SO", "Kosovo": "XK", "Siachen Glacier": "IN",
         "Cyprus U.N. Buffer Zone": "CY", "Akrotiri": "CY", "Dhekelia": "CY", "USNB Guantanamo Bay": "CU", "Baikonur": "KZ", "Indian Ocean Ter.": "CX"}


def varint(n):
    n = n << 1 if n >= 0 else (-n << 1) - 1
    out = bytearray()
    while n > 127:
        out.append(n & 127 | 128)
        n >>= 7
    out.append(n)
    return out


def clockwise(ring):
    return sum((b[1] - a[1]) * (b[0] + a[0]) for a, b in zip(ring, ring[1:])) > 0


def main(source, target):
    index, body, count = bytearray(), bytearray(), 0
    for row, rings in shapes(source):
        iso = CODES.get(row["NAME"], row["ISO_A2_EH"])
        if len(iso) != 2 or not iso.isalpha():
            continue
        for ring in rings:
            if not clockwise(ring) or area(ring) < SMALLEST:
                continue
            points = []
            for lat, lng in thin(ring, TOLERANCE):
                p = (round(lat * UNITS), round(lng * UNITS))
                if not points or p != points[-1]:
                    points.append(p)
            if points[0] == points[-1]:
                points.pop()
            if len(points) < 3:
                continue
            ys, xs = zip(*points)
            index += iso.encode() + struct.pack(">5i", min(ys), min(xs), max(ys), max(xs), len(body))
            body += varint(len(points))
            y = x = 0
            for a, b in points:
                body += varint(a - y) + varint(b - x)
                y, x = a, b
            count += 1
    Path(target).write_bytes(struct.pack(">i", count) + index + body)
    print(count, "rings,", len(index) + len(body) + 4, "bytes")


if __name__ == "__main__":
    main(*sys.argv[1:])
