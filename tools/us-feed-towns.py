#!/usr/bin/env python3
# /// script
# requires-python = ">=3.11"
# dependencies = ["shapely==2.2.0", "pyshp==3.2.0"]
# ///
"""Writes the town tables of the US feeds (core/safety/us_towns_<name>.tsv, read by UsTownAreas).

    uv run tools/us-feed-towns.py <work folder> official

The work folder keeps the Census files.
Outlines and residents: US Census Bureau, public domain.
"""
import csv, datetime as dt, io, math, pathlib, re, sys, urllib.request, zipfile

import shapefile
from shapely import STRtree, box, contains, points, prepare, unary_union
from shapely.geometry import shape

OUT = pathlib.Path(__file__).resolve().parent.parent / "core/src/main/resources/app/vela/core/safety"
CENSUS = {
    "place.zip": "https://www2.census.gov/geo/tiger/GENZ2024/shp/cb_2024_us_place_500k.zip",
    "county.zip": "https://www2.census.gov/geo/tiger/GENZ2024/shp/cb_2024_us_county_500k.zip",
    "pop.csv": "https://www2.census.gov/programs-surveys/popest/datasets/2020-2025/cities/totals/sub-est2025.csv",
}
AGENT = {"User-Agent": "okhttp/4.12.0"}
TODAY = dt.date.today()


def fetch(url, data=None, **headers):
    return urllib.request.urlopen(urllib.request.Request(url, data, {**AGENT, **headers}), timeout=60).read()


def shapes(path):
    z = zipfile.ZipFile(path)
    name = next(n for n in z.namelist() if n.endswith(".shp"))[:-4]
    r = shapefile.Reader(**{e: io.BytesIO(z.read(f"{name}.{e}")) for e in ("shp", "dbf", "shx")}, encoding="utf-8")
    return [(s.record.as_dict(), shape(s.shape.__geo_interface__)) for s in r.iterShapeRecords()]


class Towns:
    """Every incorporated place (P + code) and the rest of every county (B + code), with residents and outline."""

    def __init__(self, work):
        for name, url in CENSUS.items():
            if not (work / name).exists():
                (work / name).write_bytes(fetch(url))
        self.residents = {}
        for r in csv.DictReader(io.StringIO((work / "pop.csv").read_bytes().decode("latin-1"))):
            n = int(r["POPESTIMATE2025"])
            if r["SUMLEV"] in ("162", "170", "172"):
                self.residents["P" + r["STATE"] + r["PLACE"]] = n
            elif r["SUMLEV"] == "157" and r["PLACE"] == "99990":
                self.residents["B" + r["STATE"] + r["COUNTY"]] = n
        self.name, self.state, self.shape = {}, {}, {}
        for r, g in shapes(work / "place.zip"):
            if "P" + r["GEOID"] in self.residents:
                self.add("P" + r["GEOID"], re.sub(r" \(.*\)$", "", r["NAME"]), r["STUSPS"], g)
        self.places = [k for k in self.shape]
        self.place_tree = STRtree([self.shape[k] for k in self.places])
        for r, g in shapes(work / "county.zip"):
            if "B" + r["GEOID"] in self.residents:
                self.add("B" + r["GEOID"], r["NAMELSAD"], r["STUSPS"], g)
        self.counties = [k for k in self.shape if k[0] == "B"]
        self.county_tree = STRtree([self.shape[k] for k in self.counties])

    def add(self, key, name, state, outline):
        self.name[key], self.state[key], self.shape[key] = name, state, outline

    def holding(self, coordinates):
        """The town of each (lng, lat)."""
        g, found = points(coordinates), {}
        for tree, keys in ((self.place_tree, self.places), (self.county_tree, self.counties)):
            for i, j in zip(*tree.query(g, predicate="intersects")):
                found.setdefault(i, keys[j])
        return [found.get(i) for i in range(len(coordinates))]

    def outline(self, key):
        g = self.shape[key]
        if key[0] == "P":
            return g
        return g.difference(unary_union([self.shape[self.places[i]] for i in self.place_tree.query(g, predicate="intersects")]))

    def slug(self, key):
        return re.sub(r"[^a-z]+", "-", f"{self.name[key]} {self.state[key]}".lower()).strip("-")


def rectangles(g, most=30):
    """The grid squares whose center lies in g, joined into rectangles; the finest grid (0.01 to 0.1 degree) that needs at most [most]."""
    prepare(g)
    w, s, e, n = g.bounds
    for step in (10, 15, 20, 30, 50, 100):
        rows = {}
        for y in range(math.floor(s * 1000 / step), math.ceil(n * 1000 / step)):
            xs = range(math.floor(w * 1000 / step), math.ceil(e * 1000 / step))
            inside = contains(g, points([((x + .5) * step / 1000, (y + .5) * step / 1000) for x in xs]))
            runs, start = [], None
            for x, hit in zip([*xs, xs.stop], [*inside, False]):
                if hit and start is None:
                    start = x
                elif not hit and start is not None:
                    runs.append((start, x))
                    start = None
            rows[y] = runs
        done, open_ = [], {}
        for y in [*sorted(rows), None]:
            now = {r: open_.get(r, y) for r in rows.get(y, [])}
            done += [(first, a, y if y is not None else last + 1, b) for (a, b), first in open_.items() if (a, b) not in now]
            open_, last = now, y
        if 0 < len(done) <= most:
            break
    return " ".join(",".join(str(v * step) for v in r) for r in sorted(done))


def write(towns, name, keys, source):
    areas = keys if isinstance(keys, dict) else {towns.slug(k): [k] for k in keys}
    rows, everyone = [], 0
    for town, parts in sorted(areas.items()):
        residents = sum(towns.residents[k] for k in parts)
        everyone += residents
        label = re.sub(r" unified government$", "", towns.name[parts[0]])
        rows.append(f"{town}\t{label}\t{residents}\t{rectangles(unary_union([towns.outline(k) for k in parts]))}")
    (OUT / f"us_towns_{name}.tsv").write_text(f"# {source}, asked {TODAY}; outlines and residents: US Census Bureau (public domain). Written by tools/us-feed-towns.py\n" + "\n".join(rows) + "\n")
    print(name, len(rows), "towns,", f"{everyone:,}", "residents")


# Official feeds (OfficialUsFeeds): the places each agency serves, with a name where the Census one reads badly.

OFFICIAL = {
    "san-diego-ca": ["P0666000"], "fort-worth-tx": ["P4827000"], "portland-or": ["P4159000"], "grand-rapids-mi": ["P2634000"],
    "st-louis-county-mo": ["B29189", "P2937178", "P2931276", "P2923986", "P2946586", "P2945830", "P2955550", "P2908398", "P2913600", "P2961706"],
    "miami-fl": ["P1245000"], "king-county-wa": ["B53033", "P5308850", "P5362288", "P5363960", "P5315290", "P5343150"],
    "bakersfield-ca": ["P0603526"], "riverside-ca": ["P0662000"], "boise-city-id": ["P1608830"], "des-moines-ia": ["P1921000"],
    "tempe-az": ["P0473000"], "sonoma-county-ca": ["B06097", "P0685922", "P0672646"], "charleston-sc": ["P4513330"], "dayton-oh": ["P3921000"],
    "columbia-mo": ["P2915670"], "athens-clarke-county-ga": ["P1303440"], "concord-ca": ["P0616000"], "gresham-or": ["P4131250"],
    "san-buenaventura-ca": ["P0665042"], "yakima-wa": ["P5380010"], "duluth-mn": ["P2717000"], "woodland-ca": ["P0686328"],
    "montgomery-county-md": ["B24031", "P2467675", "P2431175"], "mesa-az": ["P0446000"], "colorado-springs-co": ["P0816000"],
    "oakland-ca": ["P0653000"], "buffalo-ny": ["P3611000"], "marin-county-ca": ["B06041", "P0668364"],
}


def official(towns, work, _):
    listed = [k for keys in OFFICIAL.values() for k in keys]
    assert len(listed) == len(set(listed)) and all(k in towns.shape for k in listed)
    return OFFICIAL, "Areas of the feeds in OfficialUsFeeds.kt"


if __name__ == "__main__":
    work, name = pathlib.Path(sys.argv[1]), sys.argv[2]
    work.mkdir(parents=True, exist_ok=True)
    towns = Towns(work)
    keys, source = globals()[name](towns, work, sys.argv[3:])
    write(towns, name, keys, source)
