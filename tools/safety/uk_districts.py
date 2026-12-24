#!/usr/bin/env python3
"""Builds `gb_districts.json`: recorded crime by community safety partnership in England and Wales, for `UkDistricts`.

  python3 -I tools/safety/uk_districts.py FOLDER > core/src/main/resources/app/vela/core/safety/gb_districts.json

FOLDER holds four downloads:
  csp.ods       gov.uk, "Police recorded crime Community Safety Partnership open data", the newest file
  csp.geojson   ONS Open Geography, Community_Safety_Partnerships_December_2023_Boundaries_EW_BUC, outSR 4326
  lookup.json   ONS Open Geography, LAD23_CSP23_PFA23_EW_LU
  lad_pop.csv   Nomis NM_2002_1, all ages, the districts of the lookup (GEOGRAPHY_CODE, OBS_VALUE)

The last four quarters in the file are added up. A partnership with less than a fifth of the reference rate of all offenses was not
filled in by its force (the file's notes name some in Kent) and is left out, so it reads the national figure. Partnerships that
share a district after a council merger become one area, because the residents are known for the district only. "Violence" is
violence with and without injury, homicide and sexual offences; stalking and harassment is not in it.
"""
import collections, csv, json, re, sys, zipfile
from pathlib import Path

CELL = re.compile(r"<table:table-cell([^>]*?)(?:/>|>(.*?)</table:table-cell>)", re.S)
ROW = re.compile(r"<table:table-row[^>]*?(?:/>|>(.*?)</table:table-row>)", re.S)
KINDS = {"Violence with injury": "violence", "Violence without injury": "violence", "Homicide": "violence",
         "Death or serious injury - unlawful driving": None, "Rape offences": "violence", "Other sexual offences": "violence",
         "Robbery of personal property": "robbery", "Robbery of business property": "robbery",
         "Vehicle offences": "vehicle", "Theft from the person": "person"}
ORDER = ("violence", "robbery", "vehicle", "person")
MONTHS = {1: ("April", "June"), 2: ("July", "September"), 3: ("October", "December"), 4: ("January", "March")}


def ods_rows(path):
    """The sheet is 1.5 GB of XML, so it is read in pieces."""
    stream, rest = zipfile.ZipFile(path).open("content.xml"), ""
    while piece := stream.read(1 << 22):
        rest += piece.decode("utf8", "ignore")
        end = 0
        for row in ROW.finditer(rest):
            end = row.end()
            yield [re.sub("<[^>]+>", "", text or "").replace("&amp;", "&").replace("&apos;", "'") for _, text in CELL.findall(row[1] or "")]
        rest = rest[end:]


# Partnerships the crime file and the outlines spell differently.
SAME = {"londoncityof": "cityoflondon", "folkestoneandhythe": "shepway", "northerndevon": "northdevon"}


def key(name):
    k = re.sub(r"[^a-z]", "", name.lower().replace("&", "and"))
    return SAME.get(k, k)


def quarter_label(quarter, which):
    year, q = int(quarter[0][:4]), quarter[1]
    return f"{MONTHS[q][which]} {year + (q == 4)}"


def encoded(ring):
    """The ring as an encoded polyline with 4 decimals, which the app's AreaRings reads."""
    out, last = [], [0, 0]
    for lng, lat in ring:
        for i, v in enumerate((round(lat * 10_000), round(lng * 10_000))):
            d, last[i] = v - last[i], v
            d = ~(d << 1) if d < 0 else d << 1
            while d >= 0x20:
                out.append(chr((0x20 | (d & 0x1F)) + 63))
                d >>= 5
            out.append(chr(d + 63))
    return "".join(out)


def main():
    folder = Path(sys.argv[1])
    counts = collections.defaultdict(collections.Counter)
    for r in ods_rows(folder / "csp.ods"):
        if len(r) >= 9 and re.fullmatch(r"20\d\d/\d\d", r[0]) and r[1].isdigit():
            n = int(re.sub(r"[^\d-]", "", r[8]) or 0)
            counts[r[0], int(r[1])][r[3], KINDS.get(r[6])] += n
            counts[r[0], int(r[1])][r[3], "all"] += n
    quarters = sorted(counts)[-4:]
    total = sum((counts[q] for q in quarters), collections.Counter())
    by_name = collections.defaultdict(dict)
    for (name, kind), n in total.items():
        by_name[key(name)][kind] = by_name[key(name)].get(kind, 0) + n

    people = {r["GEOGRAPHY_CODE"]: int(r["OBS_VALUE"]) for r in csv.DictReader(open(folder / "lad_pop.csv"))}
    districts = {}  # partnership code -> the districts of its area; partnerships of one area share the same dict
    names = {}
    for f in json.load(open(folder / "lookup.json"))["features"]:
        a = f["attributes"]
        names[a["CSP23CD"]] = a["CSP23NM"]
        area = districts.setdefault(a["CSP23CD"], {})
        area[a["LAD23CD"]] = a["LAD23NM"]
        for code, other in list(districts.items()):
            if other is not area and a["LAD23CD"] in other:
                area.update(other)
                for c in [c for c, o in districts.items() if o is other]:
                    districts[c] = area
    areas = collections.defaultdict(list)
    for code, area in districts.items():
        areas[min(area)].append(code)

    national = [sum(v.get(k, 0) for v in by_name.values()) for k in ORDER]
    everyone = sum(people.values())
    all_rate = sum(v["all"] for v in by_name.values()) / everyone
    shapes = {f["properties"]["CSP23CD"]: f["geometry"] for f in json.load(open(folder / "csp.geojson"))["features"]}
    units, geo, left_out = {}, {}, []
    for lad, codes in sorted(areas.items()):
        area = districts[codes[0]]
        name = names[codes[0]] if len(codes) == 1 else " and ".join(area.values())
        residents = sum(people[d] for d in area)
        n = sum((collections.Counter(by_name[key(names[c])]) for c in codes), collections.Counter())
        if n["all"] / residents < all_rate / 5:
            left_out.append((name, n["all"]))
            continue
        units[lad] = [name, residents, *(n[k] for k in ORDER), None]
        geo[lad] = [
            encoded(ring)
            for c in codes
            for polygon in (shapes[c]["coordinates"] if shapes[c]["type"] == "MultiPolygon" else [shapes[c]["coordinates"]])
            for ring in polygon
        ]
    period = f"{quarter_label(quarters[0], 0)} to {quarter_label(quarters[-1], 1)}"
    json.dump({"period": period, "ref_name": "the England and Wales rate", "ref": ["", everyone, *national, None], "u": units, "geo_digits": 4, "geo": geo},
              sys.stdout, ensure_ascii=False, separators=(",", ":"))
    print(period, len(units), "areas; left out:", left_out, file=sys.stderr)


main()
