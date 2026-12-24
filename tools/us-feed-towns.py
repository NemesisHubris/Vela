#!/usr/bin/env python3
# /// script
# requires-python = ">=3.11"
# dependencies = ["shapely==2.2.0", "pyshp==3.2.0"]
# ///
"""Writes the town tables of the US feeds (core/safety/us_towns_<name>.tsv, read by UsTownAreas).

    uv run tools/us-feed-towns.py <work folder> official|cityprotect|crimemapping|spotcrime

A feed of many agencies is asked one request at a time, with a pause. The work folder keeps the Census files and the replies, so a second
run only writes the table. Five refusals in a row end the run. A town is listed when enough reports for its residents lie inside its own
Census outline: a neighbor's reports fall outside it, and a feed with only a campus or a transit police there is too thin.
Outlines and residents: US Census Bureau, public domain.
"""
import collections, csv, datetime as dt, io, json, math, pathlib, re, sys, time, urllib.error, urllib.parse, urllib.request, zipfile

import shapefile
from shapely import STRtree, box, contains, points, prepare, unary_union
from shapely.geometry import shape

OUT = pathlib.Path(__file__).resolve().parent.parent / "core/src/main/resources/app/vela/core/safety"
KOTLIN = pathlib.Path(__file__).resolve().parent.parent / "core/src/main/java/app/vela/core/safety"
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


def write(towns, name, keys, source, tracked=None):
    areas = keys if isinstance(keys, dict) else {towns.slug(k): [k] for k in keys}
    rows, everyone = [], 0
    for town, parts in sorted(areas.items()):
        residents = sum(towns.residents[k] for k in parts)
        everyone += residents
        label = re.sub(r" unified government$", "", towns.name[parts[0]])
        rows.append(f"{town}\t{label}\t{residents}\t{rectangles(unary_union([towns.outline(k) for k in parts]))}" + (f"\t{tracked[parts[0]]}" if tracked else ""))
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


def ask_all(cache, items, ask, pause):
    """ask(item) for each, kept in the cache file; a refusal is skipped and five in a row end the run."""
    got = json.loads(cache.read_text()) if cache.exists() else {}
    bad = 0
    for key, item in items:
        if key in got:
            continue
        try:
            got[key], bad = ask(item), 0
        except Exception as e:
            bad += 1
            print("failed", key, e, flush=True)
            if bad == 5:
                print("stopped after five failures in a row")
                break
        time.sleep(pause)
    cache.write_text(json.dumps(got))
    return got


# Cities with a feed of their own in SafetyProfiles, which these tables come before: a town listed here is left out of them.
OWN_FEED = (
    "new-york-", "chicago-", "san-francisco-", "seattle-", "denver-", "los-angeles-ca", "nashville-", "detroit-", "dallas-tx", "kansas-city-mo", "cincinnati-",
    "baton-rouge-", "minneapolis-", "charlotte-nc", "las-vegas-nv", "clark-county-nv", "philadelphia-pa", "sacramento-ca", "columbus-oh", "omaha-", "tampa-",
    "raleigh-", "cleveland-oh", "memphis-tn", "baltimore-md", "washington-dc", "boston-ma",
)


def without_own_feed(towns, keys):
    official = {k for parts in OFFICIAL.values() for k in parts}
    return [k for k in keys if k not in official and not towns.slug(k).startswith(OWN_FEED)]


# CityProtect: every listed agency's reports of the last year, then counted by the town they lie in.

CITYPROTECT = "https://ce-portal-service.commandcentral.com/api/v1.0/public/"


def cityprotect(towns, work, _):
    source = (KOTLIN / "CityProtectSource.kt").read_text()
    types = {int(t) for t in re.findall(r"(\d+) to SafetyCategory", source)} | {150}
    not_a_crime, burglary = (re.compile(re.search(name + r' = Regex\(\s*"""(.*?)"""', source, re.S)[1], re.I) for name in ("NOT_A_CRIME", "BURGLARY"))

    group = {98: "robbery", 99: "vehicle", 101: "vehicle"}

    def post(what, body):
        return json.loads(fetch(CITYPROTECT + what, json.dumps(body).encode(), **{"Content-Type": "application/json"}))["result"]["list"]

    def reports(w, s, e, n):
        """The rows of a box and whether some are missing. Each reply holds 2,000 rows more than its offset."""
        rows, offset = [], 0
        for _ in range(5):
            page = post("incidents", {"limit": 2000, "offset": offset, "geoJson": {"type": "Polygon", "coordinates": [[[w, s], [e, s], [e, n], [w, n], [w, s]]]}, "projection": False, "propertyMap": {
                "fromDate": f"{TODAY - dt.timedelta(364)}T00:00:00.000Z", "toDate": f"{TODAY}T23:59:59.999Z", "pageSize": "2000",
                "parentIncidentTypeIds": ",".join(map(str, sorted(types))), "zoomLevel": "13", "latitude": str((s + n) / 2), "longitude": str((w + e) / 2),
                "days": "1,2,3,4,5,6,7", "startHour": "0", "endHour": "24", "timezone": "+00:00", "relativeDate": "custom"}})["incidents"]
            rows += [(r["ccn"], [round(c, 5) for c in r["location"]["coordinates"]], r["date"][:10], r["parentIncidentTypeId"], r["incidentType"]) for r in page if r.get("location")]
            offset += len(page)
            if len(page) < 2000:
                return {"rows": rows, "cut": False}
            time.sleep(.5)
        return {"rows": rows, "cut": True}

    def around(agency):
        lng, lat = agency["center"]["coordinates"]
        return reports(lng - .4, lat - .4, lng + .4, lat + .4)

    def by_town(got):
        """town -> (date, group). A report counts once: agencies' boxes overlap, and a call and its report share a number."""
        rows = {(r[0], r[3], *r[1]): r for g in got for r in g["rows"] if not not_a_crime.search(r[4] or "") and not (r[3] == 98 and burglary.search(r[4] or ""))}.values()
        days = collections.defaultdict(list)
        for key, r in zip(towns.holding([r[1] for r in rows]), rows):
            days[key].append((r[2], group.get(r[3], "violence")))
        return days

    def code(agency):
        return agency.get("customerId") or str(agency["crapiId"])

    half = [[[-180, 90], [0, 90], [0, -90], [-180, -90], [-180, 90]]]
    world = {"type": "MultiPolygon", "coordinates": [half, [[[x + 180, y] for x, y in half[0]]]]}
    agencies = post("agencies", {"limit": 3000, "offset": 0, "geoJson": world, "projection": False, "propertyMap": {}})
    got = ask_all(work / "cityprotect.json", [(code(a), a) for a in agencies], around, .5)
    days = by_town(got.values())
    # A crowded box loses its oldest reports, so its towns are asked one by one.
    crowded = [k for k in by_town([g for g in got.values() if g["cut"]]) if k and len(days[k]) >= 20]
    alone = ask_all(work / "cityprotect_towns.json", [(k, towns.shape[k].bounds) for k in crowded], lambda b: reports(*b), .5)
    for k, g in alone.items():
        days[k] = by_town([g])[k]
    recent, early = str(TODAY - dt.timedelta(30)), str(TODAY - dt.timedelta(330))
    keep = [k for k, d in days.items() if k and len(d) >= 50 and len(d) * 1000 >= 2 * towns.residents[k] and max(d)[0] >= recent and min(d)[0] <= early]

    def tracked(key):
        """The groups the town's agency publishes: a group that is close to nothing is one it leaves out."""
        n = collections.Counter(g for _, g in days[key])
        least = .3 * towns.residents[key] / 1000
        return ",".join(g for g, few in (("violence", least), ("robbery", 1), ("vehicle", least)) if n[g] >= max(few, 1))

    return without_own_feed(towns, keep), "CityProtect", {k: tracked(k) for k in keep}


# crimemapping.com: the pins inside each town's outline, for every incorporated place of 20,000 residents or more.


def crimemapping(towns, work, _):
    def merc(lat, lng):
        return lng * 20037508.34 / 180, math.log(math.tan((90 + lat) * math.pi / 360)) / math.pi * 20037508.34

    def pins(key):
        w, s, e, n = towns.shape[key].bounds
        (x0, y0), (x1, y1) = merc(s, w), merc(n, e)
        ring = json.dumps({"rings": [[[x0, y0], [x0, y1], [x1, y1], [x1, y0], [x0, y0]]], "spatialReference": {"wkid": 102100}})
        for days in (60, 14, 3, 1):  # a reply over 1,000 reports comes back without pins
            asked = json.dumps({
                "SelectedCategories": ["2", "8", "9", "10", "11", "14", "15"], "SpatialFilter": {"FilterType": 2, "Filter": ring}, "AgencyFilter": [],
                "TemporalFilter": {"FilterType": "Explicit", "ExplicitStartDate": f"{TODAY - dt.timedelta(days):%Y%m%d}", "ExplicitEndDate": f"{TODAY:%Y%m%d}"}})
            form = urllib.parse.urlencode({"filterdata": asked, "shareMapID": "", "shareMapExtent": "", "alertID": "", "spatfilter": ring}).encode()
            r = json.loads(fetch("https://www.crimemapping.com/map/MapUpdated", form, **{"X-Requested-With": "XMLHttpRequest", "Referer": "https://www.crimemapping.com/map"}))["result"]
            if (r.get("nr") or 0) < 1000:
                break
            time.sleep(.5)
        at = [(p["x"] * 180 / 20037508.34, math.atan(math.exp(p["y"] * math.pi / 20037508.34)) * 360 / math.pi - 90) for p in r["rs"]]
        inside = contains(towns.shape[key], points(at)) if at else []
        return {"days": days, "inside": sum(len(p.get("i") or [1]) for p, i in zip(r["rs"], inside) if i), "agencies": [a["na"] for a in r["or"]]}

    items = sorted((k for k in towns.places if towns.residents[k] >= 20_000), key=lambda k: -towns.residents[k])
    got = ask_all(work / "crimemapping.json", [(k, k) for k in items], pins, .5)

    def plain(text):
        return re.sub(r"[^a-z]+", " ", text.lower())

    def served(key, r):
        """The agencies in the reply have to be the town's own, or a county's that polices it: a neighbor's pins are not enough."""
        return any(plain(towns.name[key]) in plain(a) or "sheriff" in a.lower() or "county" in a.lower() for a in r["agencies"])

    keep = [k for k, r in got.items() if r["inside"] >= 10 and r["inside"] * 365 / r["days"] * 1000 >= 2 * towns.residents[k] and served(k, r)]
    listed = {line.split("\t")[0] for line in (OUT / "us_towns_cityprotect.tsv").read_text().splitlines()}
    return [k for k in without_own_feed(towns, keep) if towns.slug(k) not in listed], "crimemapping.com"


# SpotCrime: cities of 400,000 or more that no other table and no feed of their own covers. The site refuses after some 70 requests, which ends the run.


def spotcrime(towns, work, _):
    page = fetch("https://spotcrime.com/map").decode()
    key = re.search(r'data-api-key="([^"]+)"', page)[1]  # the page gives one to every visitor; it stays in memory
    scripts = [fetch(u).decode() for u in re.findall(r'src="(https://[^"]+cloudfront[^"]+\.js[^"]*)"', page)]
    header = next(m[1] for m in (re.search(r'"(Spotcrime-API-\w+)":', s, re.I) for s in scripts) if m)
    covered = {line.split("\t")[0] for t in ("cityprotect", "crimemapping") for line in (OUT / f"us_towns_{t}.tsv").read_text().splitlines()}

    def pins(key_):
        at = towns.shape[key_].representative_point()
        try:
            reply = json.loads(fetch(f"https://spotcrime.com/crimes.json?lat={at.y:.4f}&lon={at.x:.4f}&radius=0.050", **{header: key}))["crimes"]
        except urllib.error.HTTPError as e:
            sys.exit(f"refused ({e.code}), stopped")
        inside = contains(towns.shape[key_], points([(float(c["lon"]), float(c["lat"])) for c in reply])) if reply else []
        return [(c["type"], dt.datetime.strptime(c["date"][:10], "%m/%d/%Y").date().isoformat()) for c, i in zip(reply, inside) if i]

    big = sorted((k for k in towns.places if towns.residents[k] >= 400_000), key=lambda k: -towns.residents[k])
    gaps = [k for k in without_own_feed(towns, big) if towns.slug(k) not in covered]
    got = ask_all(work / "spotcrime.json", [(k, k) for k in gaps], pins, 2)
    recent = str(TODAY - dt.timedelta(14))
    keep = [k for k in gaps if sum(t in ("Assault", "Robbery", "Shooting") and d >= recent for t, d in got.get(k, [])) >= 5]
    return keep, "SpotCrime"


if __name__ == "__main__":
    work, name = pathlib.Path(sys.argv[1]), sys.argv[2]
    work.mkdir(parents=True, exist_ok=True)
    towns = Towns(work)
    write(towns, name, *globals()[name](towns, work, sys.argv[3:]))
