#!/usr/bin/env python3
"""Builds the tables that `BundledCounts` reads: official counts a phone would otherwise wait seconds for.

  python3 -I tools/safety/annual_counts.py fr COMMUNES.csv.gz 2025 > fr_communes.tsv
  python3 -I tools/safety/annual_counts.py il 2025 CRIME_RESOURCE POPULATION_RESOURCE il_localities.tsv
  python3 -I tools/safety/annual_counts.py mx MUNICIPAL.xlsx SafetyLatamAfrica.kt > mx_cities.tsv

fr  the Interior Ministry's commune file (SSMSI, data.gouv.fr resource 44ef4323-1097-48d5-8719-3c544b55d294), Etalab Open License 2.0
il  the police case file and the census population of localities (data.gov.il), read through the portal's API, license "Other (Open)"
mx  the municipal file of the National Public Security System (gob.mx/sesnsp), CC BY 4.0

The Israeli table is updated in place, because it also holds the English names (statistics bureau) for its localities.
The tables go in core/src/main/resources/app/vela/core/safety/. A table starts with its period, then its column names.
An empty cell is a figure the source withholds, never zero.
"""
import csv, gzip, io, json, re, sys, time, urllib.parse, urllib.request, zipfile
from collections import defaultdict
from xml.etree import ElementTree

FR = {
    "Violences physiques hors cadre familial": "violence",
    "Vols avec armes": "robbery",
    "Vols violents sans arme": "robbery",
    "Vols sans violence contre des personnes": "theft_person",
    "Vols de véhicule": "vehicle",
    "Vols dans les véhicules": "vehicle",
    "Vols d'accessoires sur véhicules": "vehicle",
}
IL = {
    "violence": [301, 302, 303, 305, 306, 307, 308, 401, 403, 404, 405, 406, 407, 410, 412],
    "robbery": [701, 702, 704],
    "vehicle": [711, 712, 723],
    "bike": [713],
    "theft_person": [714, 722],
    "weapons": [223],
}
MX_CITIES = {
    "Mexico City": (9_209_944, ["9%03d" % n for n in range(2, 18)]),
    "Guadalajara": (1_385_621, ["14039"]),
    "Monterrey": (1_142_953, ["19039"]),
    "Puebla": (1_692_181, ["21114"]),
    "Tijuana": (1_922_523, ["2004"]),
    "Juárez": (1_512_450, ["8037"]),
}


def write(out, period, kinds, rows):
    """[rows] are (key, name, residents, {kind: count or None})."""
    out.write(f"period\t{period}\n" + "\t".join(["key", "name", "residents", *kinds]) + "\n")
    for key, name, residents, counts in rows:
        cells = ["" if counts.get(k) is None else str(counts[k]) for k in kinds]
        out.write("\t".join([key, name, str(residents), *cells]) + "\n")


def france(path, year):
    parts, residents = defaultdict(dict), {}
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for r in csv.DictReader(f, delimiter=";"):
            if r["annee"] != year or r["indicateur"] not in FR:
                continue
            code = r["CODGEO_2026"]
            residents[code] = int(r["insee_pop"]) if r["insee_pop"].isdigit() else 0
            if r["nombre"].isdigit():
                parts[code][r["indicateur"]] = int(r["nombre"])
    kinds = ["violence", "robbery", "vehicle", "theft_person"]
    rows = []
    for code in sorted(parts):
        counts = {}
        for kind in kinds:
            names = [n for n, k in FR.items() if k == kind]
            # A part of a kind against the whole national rate would read as quiet.
            if all(n in parts[code] for n in names):
                counts[kind] = sum(parts[code][n] for n in names)
        if counts and residents[code] > 0:
            rows.append((code, "", residents[code], counts))
    write(sys.stdout, year, kinds, rows)


def il_records(resource, **query):
    url = "https://data.gov.il/api/3/action/datastore_search?"
    offset, limit = 0, 30_000
    while True:
        q = urllib.parse.urlencode({"resource_id": resource, "limit": limit, "offset": offset, **query})
        with urllib.request.urlopen(url + q, timeout=90) as r:
            result = json.load(r)["result"]
        yield from result["records"]
        offset += limit
        if offset >= result["total"]:
            return
        time.sleep(0.5)


def israel(year, crime, population, target):
    english = dict(line.split("\t")[:2] for line in open(target, encoding="utf-8"))
    counts = defaultdict(lambda: dict.fromkeys(IL, 0))
    for kind, types in IL.items():
        for t in types:
            for r in il_records(crime, filters=json.dumps({"StatisticTypeKod": t}), fields="YeshuvKod"):
                if r["YeshuvKod"] is not None:
                    counts[int(r["YeshuvKod"])][kind] += 1
    rows = []
    for r in il_records(population):
        residents = (r["Total_Population"] or "").replace(",", "")
        if not residents.isdigit() or int(residents) == 0:
            continue
        code = int(r["LocalityCode"])
        # The same loose spelling as Nominatim.loose.
        key = re.sub(r"[\s\u05BE\u2013\u2014-]+", "", r["LocNameHeb"])
        rows.append((key, english.get(key, "Israel (locality)"), int(residents), counts[code]))
    with open(target, "w", encoding="utf-8") as out:
        write(out, year, list(IL), rows)


def xlsx_rows(path):
    ns = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"
    with zipfile.ZipFile(path) as z:
        shared = ["".join(t.text or "" for t in si.iter(ns + "t")) for si in ElementTree.parse(z.open("xl/sharedStrings.xml")).getroot()]
        for _, row in ElementTree.iterparse(io.BufferedReader(z.open("xl/worksheets/sheet1.xml"))):
            if row.tag != ns + "row":
                continue
            cells = {}
            for i, c in enumerate(row):
                v = c.find(ns + "v")
                if v is not None:
                    cells[i] = shared[int(v.text)] if c.get("t") == "s" else v.text
            yield cells
            row.clear()


def mexico(path, source):
    # The offenses are the ones MexicoSource reads from the same file, so the table and the live figures agree.
    phrases = dict(re.findall(r'^ {12}"(.+)" to "([a-z ]+)",$', open(source, encoding="utf-8").read(), re.M))

    def kind_of(phrase):
        if not phrase.startswith("robo"):
            return "violence"
        return "vehicle" if phrase in ("robo de vehiculo automotor", "robo de autopartes") else "robbery"

    cities = {code: name for name, (_, codes) in MX_CITIES.items() for code in codes}
    months = defaultdict(lambda: [0] * 12)
    year = None
    for row in xlsx_rows(path):
        phrase = phrases.get(" ".join(row.get(i, "") for i in (5, 6, 7)))
        if phrase is None:
            continue
        year = row[0]
        names = {"national", cities.get(row[3].lstrip("0"))} - {None}
        for name in names:
            for m in range(12):
                months[name, kind_of(phrase)][m] += int(float(row.get(9 + m, "0") or 0))
    kinds = ["violence", "robbery", "vehicle"]
    # A month not published yet is zero in every row.
    last = max(m for m in range(12) if any(months["national", k][m] for k in kinds))
    rows = [("national", "", 0, {k: sum(months["national", k]) for k in kinds})]
    rows += [(codes[0], "", residents, {k: sum(months[n, k]) for k in kinds}) for n, (residents, codes) in MX_CITIES.items()]
    write(sys.stdout, f"{year}-{last + 1:02d}", kinds, rows)


if __name__ == "__main__":
    kind, *args = sys.argv[1:]
    {"fr": france, "il": israel, "mx": mexico}[kind](*args)
