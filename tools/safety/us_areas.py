#!/usr/bin/env python3
"""Gives every row of `us_agencies.tsv` its real outline (`us_outlines.bin`, read by `UsAreas`) and adds the cities the table lacks.

  python3 -I tools/safety/us_areas.py FOLDER core/src/main/resources/app/vela/core/safety

FOLDER holds the Census Bureau's 1:500,000 outlines of 2024 (place.zip, cousub.zip, county.zip: cb_2024_us_*_500k), its city
population estimates (pop.csv: sub-est2025.csv) and the FBI's monthly file of the table's year (reta.zip: reta-2025.zip from the
Crime Data Explorer). Run it again after the table changes: the outlines go by row number.

A city agency gets the incorporated place of its name, else the township or New England town. A city that is not in the table
but reported all twelve months to the FBI is added (kind C). One the FBI lists without a full year is added without figures
(kind X), so a place in it reads the state and not the sheriff's area around it; so is a larger city it does not list in a state whose
sheriffs do not patrol.
"""
import collections, csv, io, json, math, re, struct, sys, zipfile
from pathlib import Path

UNITS = 10_000            # one unit is 0.0001 degree, 11 m
CITY_TOLERANCE = 0.001    # degrees an outline may move when it is thinned, about 110 m
COUNTY_TOLERANCE = 0.004
SMALL_PART = 0.02         # a part or hole under this share of the area is dropped
CDP = "57"                # a census place with no government, so no police of its own (Honolulu is one on paper)
SILENT_CITY = 5_000       # a city this large that sent the FBI nothing has police; a smaller one may have none any more
SUFFIX = re.compile(r"\b(city|town|village|township|borough|county|parish|municipality|census area|saint|st|charter|the|of)\b")
NO_RURAL = ("CT", "MA", "ME", "NH", "NJ", "PA", "RI", "VT")  # all land is in a city or township, and sheriffs do not patrol
TYPES = ("township", "village", "town", "borough")
# A merged city and county carries both names in the Census file and one in the police files.
MERGED = re.compile(r"\(balance\)|metropolitan government|metro government|unified government|consolidated government|^urban ", re.I)


def norm(name):
    return re.sub("[^a-z]", "", SUFFIX.sub("", MERGED.sub("", name).lower().replace(".", "")))


def names_of(name):
    """The names a Census place may have in a police file: "Nashville-Davidson" is also "Nashville"."""
    whole = norm(name)
    first = norm(re.split("[-/]", name)[0]) if MERGED.search(name) or "/" in name or name in ("Lexington-Fayette", "Athens-Clarke") else ""
    return [n for n in dict.fromkeys((whole, first)) if n]


def shapes(path):
    """(attributes, rings as lists of (lat, lng)) of every record of a zipped shapefile."""
    z = zipfile.ZipFile(path)
    part = {n[-3:]: z.read(n) for n in z.namelist() if n[-4:] in (".shp", ".dbf")}
    dbf, shp = part["dbf"], part["shp"]
    count, head, size = struct.unpack("<IHH", dbf[4:12])
    fields, at = [], 32
    while dbf[at] != 13:
        fields.append((dbf[at:at + 11].split(b"\0")[0].decode(), dbf[at + 16]))
        at += 32
    pos = 100
    for i in range(count):
        p, row = head + i * size + 1, {}
        for name, width in fields:
            row[name] = dbf[p:p + width].decode("utf8", "replace").strip("\0 ")
            p += width
        length = struct.unpack(">I", shp[pos + 4:pos + 8])[0] * 2
        body = shp[pos + 8:pos + 8 + length]
        pos += 8 + length
        parts, points = struct.unpack("<2i", body[36:44])
        starts = list(struct.unpack(f"<{parts}i", body[44:44 + 4 * parts])) + [points]
        xy = struct.unpack(f"<{2 * points}d", body[44 + 4 * parts:44 + 4 * parts + 16 * points])
        yield row, [[(xy[2 * k + 1], xy[2 * k]) for k in range(a, b)] for a, b in zip(starts, starts[1:])]


def area(ring):
    return abs(sum(a[1] * b[0] - b[1] * a[0] for a, b in zip(ring, ring[1:]))) / 2


def thin(ring, tolerance):
    """Douglas-Peucker on a closed ring, split at the point farthest from its start."""
    k = math.cos(math.radians(ring[0][0]))
    far = max(range(len(ring)), key=lambda i: (ring[i][0] - ring[0][0]) ** 2 + ((ring[i][1] - ring[0][1]) * k) ** 2)
    keep, todo = {0, far, len(ring) - 1}, [(0, far), (far, len(ring) - 1)]
    while todo:
        a, b = todo.pop()
        (ay, ax), (by, bx) = ring[a], ring[b]
        dy, dx = by - ay, (bx - ax) * k
        span = dy * dy + dx * dx
        worst, at = tolerance * tolerance, None
        for i in range(a + 1, b):
            y, x = ring[i][0] - ay, (ring[i][1] - ax) * k
            t = min(1, max(0, (y * dy + x * dx) / span)) if span else 0
            d = (y - t * dy) ** 2 + (x - t * dx) ** 2
            if d > worst:
                worst, at = d, i
        if at:
            keep.add(at)
            todo += [(a, at), (at, b)]
    return [ring[i] for i in sorted(keep)]


def units(rings, tolerance):
    """The rings worth keeping, thinned, as whole units without the closing point."""
    whole = max(area(r) for r in rings)
    out = []
    for r in rings:
        if area(r) < whole * SMALL_PART:
            continue
        points = []
        for lat, lng in thin(r, tolerance):
            p = (round(lat * UNITS), round(lng * UNITS))
            if not points or p != points[-1]:
                points.append(p)
        if points[0] == points[-1]:
            points.pop()
        if len(points) >= 3:
            out.append(points)
    return out


def number(v):
    """A signed number in 7-bit groups, low group first."""
    v = v * 2 if v >= 0 else -v * 2 - 1
    out = bytearray()
    while v > 127:
        out.append(v & 127 | 128)
        v >>= 7
    out.append(v)
    return bytes(out)


def pack(outlines):
    """The number of outlines, then for each its row, box and data position (six ints), then the rings as steps from point to point."""
    index, data = bytearray(struct.pack(">i", len(outlines))), bytearray()
    for row, rings in outlines:
        lats, lngs = [p[0] for r in rings for p in r], [p[1] for r in rings for p in r]
        index += struct.pack(">6i", row, min(lats), min(lngs), max(lats), max(lngs), len(data))
        data += number(len(rings))
        for r in rings:
            data += number(len(r))
            y = x = 0
            for lat, lng in r:
                data += number(lat - y) + number(lng - x)
                y, x = lat, lng
    return bytes(index + data)


def fbi_cities(path):
    """City agencies of the FBI's monthly file by (state, name): (population, months reported, the table's eight counts)."""
    out = collections.defaultdict(list)
    z = zipfile.ZipFile(path)
    for line in io.TextIOWrapper(z.open(z.namelist()[0]), "latin-1"):
        line = line.rstrip("\r\n")
        population = int(line[44:53].strip() or 0) if len(line) >= 7385 else 0
        ori = line[3:10]
        if population == 0 or (ori[2:].isdigit() and ori.endswith("00")):  # nobody of its own, or a sheriff
            continue
        total, months = [0] * 7, 0
        for m in range(12):
            block = line[305 + 590 * m:305 + 590 * (m + 1)]
            if block[2:8].strip("0 ") == "":
                continue
            months += 1

            def count(i):
                s = block[157 + i * 5:162 + i * 5]
                if s.strip().isdigit():
                    return int(s)
                last = "}JKLMNOPQR".find(s[-1:])  # a negative correction has a letter in the last place
                return -int((s[:4].strip() or "0") + str(last)) if last >= 0 and (s[:4].strip() or "0").isdigit() else 0

            # murder, rape, robbery, assault without simple assault, burglary, larceny, vehicle theft
            for i, n in enumerate((count(0), count(2), count(5), count(10) - count(15), count(16), count(20), count(21))):
                total[i] += n
        murder, rape, robbery, assault, burglary, larceny, vehicle = total
        counts = [murder + rape + robbery + assault, murder, robbery, assault, burglary + larceny + vehicle, burglary, larceny, vehicle]
        state = {"NB": "NE"}.get(ori[:2], ori[:2])
        name = re.sub(r"\b(POLICE|POL|PD|DE?PT?|DEPARTMENT|METRO(POLITAN)?|P)\b", "", line[120:144])
        out[state, norm(name)].append((population, months, counts))
    return out


def main():
    folder, resources = Path(sys.argv[1]), Path(sys.argv[2])
    table = resources / "us_agencies.tsv"
    lines = table.read_text().splitlines()
    rows = [line.split("\t") for line in lines[1:]]
    year = re.search(r"year=(\d+)", lines[0])[1]

    people = {}
    for r in csv.DictReader(open(folder / "pop.csv", encoding="latin-1")):
        if r["SUMLEV"] in ("162", "170"):
            people[r["STATE"] + r["PLACE"]] = int(r["POPESTIMATE2025"])
    found = {"place": collections.defaultdict(list), "cousub": collections.defaultdict(list), "county": collections.defaultdict(list)}
    for kind, by_name in found.items():
        for a, rings in shapes(folder / f"{kind}.zip"):
            if a["LSAD"] == CDP and a["NAME"] != "Urban Honolulu":
                continue
            biggest = max(rings, key=area)
            middle = (sum(p[0] for p in biggest) / len(biggest), sum(p[1] for p in biggest) / len(biggest))
            entry = dict(id=a["GEOID"], name=a["NAME"], full=a["NAMELSAD"].lower(), state=a["STUSPS"], middle=middle, rings=rings, used=False)
            for n in names_of(a["NAME"]) if kind == "place" else [norm(a["NAME"])]:
                by_name[a["STUSPS"], n].append(entry)

    def km(row, entry):
        lat, lng = float(row[3]), float(row[4])
        return math.hypot(entry["middle"][0] - lat, (entry["middle"][1] - lng) * math.cos(math.radians(lat))) * 111.3

    def outline_of(row):
        kinds = ("county",) if row[0] in "KN" else ("cousub", "place") if "township" in row[2].lower() else ("place", "cousub")
        # "Lansing Township" and "Hot Springs Village" are not the cities of Lansing and Hot Springs.
        type_word = row[2].lower().split()[-1]
        for kind in kinds:
            near = [e for e in found[kind][row[1], norm(row[2])] if not e["used"] and (type_word not in TYPES or type_word in e["full"])]
            near.sort(key=lambda e: km(row, e))
            # The table's point of a city with far islands is out at sea, so a name that is alone in its state may be far.
            if near and km(row, near[0]) <= (100 if len(near) == 1 else 15 + float(row[5])):
                near[0]["used"] = True
                return near[0]

    outlines, missed = [], collections.Counter()
    for i, row in enumerate(rows):
        if row[0] == "S":
            continue
        entry = outline_of(row)
        if entry:
            outlines.append((i, entry, COUNTY_TOLERANCE if row[0] in "KN" else CITY_TOLERANCE))
        else:
            missed[row[0]] += 1

    bundled = [c for c in json.loads((resources / "cw_cities.json").read_text())["cities"] if c["c"] == "US"]
    fbi, added = fbi_cities(folder / "reta.zip"), collections.Counter()
    for entry in {e["id"]: e for v in found["place"].values() for e in v if not e["used"]}.values():
        residents = people.get(entry["id"], 0)
        names = names_of(entry["name"])
        lat, lng = entry["middle"]
        radius = max(1.0, math.sqrt(sum(area(r) for r in entry["rings"]) * math.cos(math.radians(lat)) / math.pi) * 111.3)
        reports = [r for n in names for r in fbi.get((entry["state"], n), []) if residents and 0.6 < r[0] / residents < 1.6]
        known = next((c for c in bundled if norm(c["n"]) in names and math.hypot(c["la"] - lat, c["lo"] - lng) < 0.4), None)
        if not reports and not known and (entry["state"] not in NO_RURAL or residents < SILENT_CITY):
            continue
        population, months, counts = max(reports, default=(0, 0, None), key=lambda r: (r[1], r[0]))
        if not known and months == 0 and residents < SILENT_CITY:
            continue
        # A city of the other bundled table is read from there; its row here only gives it an outline.
        name = known["n"] if known else re.split("[-/]", entry["name"])[0] if MERGED.search(entry["name"]) else entry["name"]
        row = ["C" if months == 12 else "X", entry["state"], name, f"{lat:.3f}", f"{lng:.3f}", f"{radius:.1f}"]
        if row[0] == "C":
            row += [str(population), year, *map(str, counts)]
        added[row[0] + (" bundled" if known else "")] += 1
        rows.append(row)
        outlines.append((len(rows) - 1, entry, CITY_TOLERANCE))

    table.write_text("\n".join([lines[0], *("\t".join(r) for r in rows)]) + "\n")
    packed = pack([(i, units(e["rings"], tolerance)) for i, e, tolerance in outlines])
    (resources / "us_outlines.bin").write_bytes(packed)
    print(len(outlines), "outlines,", len(packed), "bytes; rows with none:", dict(missed), "; added:", dict(added), file=sys.stderr)


if __name__ == "__main__":
    main()
