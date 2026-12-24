#!/usr/bin/env python3
"""Bakes the police report counts the Safety layer reads on the phone (SPEC 7.8).

Reads the official feeds listed in tools/crime-sources.json, counts the last year of reports per map
square and writes one file per "file" name: OUT/crime-<file>.bin (layout in crime_grid.py), plus
OUT/crime-manifest.json. The reports themselves are dropped as they are counted.

  build-crime-grid.py [--out DIR] [--previous DIR] [--only ID,ID] [--base-url URL] [--labels FILE]

--previous holds the published files: a source that fails, or answers with under half of its
published reports, keeps its published counts. --labels writes every offense label read, with its
count and the kind it was put in, to check a new source.

A source is one entry in the catalog. Every kind of feed needs "id", "file", "name" (what the app
credits), "license" (one of LICENSES, which all allow a reworked copy), "licensePage" (where the
publisher states it), "type" and "url" (one or a list; "{year}" stands for this year and the one
before). A feed whose publisher names no license has "license": "none stated" and goes in a file of
its own, as share-alike data does. Delete a feed's line to drop it, or set BAKE_UNLICENSED to False
to drop them all. A feed whose terms forbid a reworked copy is not listed.

  socrata   the .json address; "date", "text" (label columns), then "lat" and "lng" or "point"
  arcgis    the layer address; "date" and "text". "layer" picks a layer by its name instead
  csv       a CSV file, plain or in a zip; the same columns as socrata, "delimiter" when not a comma
  ckan      a CKAN datastore_search address with its resource_id; the same columns as socrata
  json      a JSON object with its rows under "rows"; the same columns as socrata
  nzpolice  the New Zealand Police workbook, counts per census block (needs tableauhyperapi)
  policeuk  the data.police.uk archive; every force in it becomes a source of its own

Optional: "where" (a filter in the feed's own language, socrata and arcgis), "case" (the report
number, when a feed has several rows per report), "without" (texts that rule a label out), "skip"
(forces of policeuk to leave out), "reach" (how many degrees from its middle a feed's reports lie,
1 unless given).

Exit 0: built. Exit 3: no source answered, and the published files should stay.
"""
import argparse
import calendar
import collections
import concurrent.futures
import csv
import datetime as dt
import http.client
import io
import json
import os
import re
import statistics
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import crime_grid  # noqa: E402
import offence_mapper  # noqa: E402

CATALOG = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "tools", "crime-sources.json")
UA = "VelaMaps-bake (https://github.com/PimpinPumpkin/Vela)"
NOTHING_ANSWERED = 3
TRIES = 4
WORKERS = 8
SOCRATA_PAGE = 50_000
CKAN_PAGE = 32_000

MONTHS = 12
# A feed with fewer usable months than this is left out: a season is not a year.
MIN_MONTHS = 6
# A month with under this share of the feed's median month was not delivered in full.
SHORT_MONTH = 0.3
# A feed whose newest full month is older than this has stopped.
MAX_AGE_MONTHS = 18
# Fewer reports than this in a year is a test layer or a leftover, not a police service.
MIN_REPORTS = 100
LONGEST_REPLY = 600
# A census block larger than this has no one place its count could be drawn at.
MAX_BLOCK_M2 = 1_000_000
# A report farther than this from the middle of its feed has a wrong position.
REACH_DEG = 1.0
# More than this share dropped that way means the feed covers more ground than its "reach".
MAX_FAR = 0.2

LICENSES = {
    "Public domain", "CC0 1.0", "PDDL 1.0", "CC BY", "CC BY 4.0", "ODC-By 1.0", "ODbL 1.0",
    "Open Government Licence v3.0", "Open Government Licence - Ontario",
}
NO_LICENSE = "none stated"
BAKE_UNLICENSED = True

Report = collections.namedtuple("Report", "day lat lng label case number", defaults=[None, 1])


class Unusable(Exception):
    """A feed that did not answer, or whose answer cannot be counted."""


# --- Reading the feeds. Each reader yields Reports for the days from `since` on.


def read_all(reply):
    """The whole body, or an error once it has taken LONGEST_REPLY: a timeout alone only limits each wait."""
    end = time.monotonic() + LONGEST_REPLY
    body = io.BytesIO()
    while chunk := reply.read1(1 << 20):
        body.write(chunk)
        if time.monotonic() > end:
            raise TimeoutError(f"still sending after {LONGEST_REPLY} s")
    if reply.length:
        raise EOFError(f"cut off {reply.length} bytes early")
    return body.getvalue()


def fetch(url, headers=None):
    """The body of [url], asked again after a pause when the server fails."""
    request = urllib.request.Request(urllib.parse.quote(url, safe="%/:=&?~#+!$,;'@()*[]"),
                                     headers={"User-Agent": UA, **(headers or {})})
    for attempt in range(TRIES):
        if attempt:
            time.sleep(5 * 3 ** (attempt - 1))
        try:
            with urllib.request.urlopen(request, timeout=90) as reply:
                return read_all(reply)
        except urllib.error.HTTPError as e:
            error = e
            if e.code in (400, 401, 403, 404):
                break
        except (OSError, EOFError, http.client.HTTPException) as e:
            error = e
    raise Unusable(f"{urllib.parse.urlsplit(url).netloc}: {error}")


def fetch_json(url, params):
    body = json.loads(fetch(f"{url}?{urllib.parse.urlencode(params)}"))
    if isinstance(body, dict) and "error" in body:
        raise Unusable(f"{urllib.parse.urlsplit(url).netloc}: {body['error']}")
    return body


def day_of(value):
    """The date in a feed's own form: epoch milliseconds, 2026-11-30..., 2026-11, 11/30/2026... or
    20261130. A bare month counts as its last day. None when there is no date."""
    if isinstance(value, (int, float)):
        return dt.date(1970, 1, 1) + dt.timedelta(days=value // 86_400_000)
    text = (value or "").strip()
    try:
        if re.match(r"\d{4}-\d{2}-\d{2}", text):
            return dt.date.fromisoformat(text[:10])
        if re.fullmatch(r"\d{4}-\d{2}", text):
            year, month = int(text[:4]), int(text[5:])
            return dt.date(year, month, calendar.monthrange(year, month)[1])
        if m := re.match(r"(\d{1,2})/(\d{1,2})/(\d{4})", text):
            return dt.date(int(m[3]), int(m[1]), int(m[2]))
        if re.fullmatch(r"\d{8}", text):
            return dt.datetime.strptime(text, "%Y%m%d").date()
    except ValueError:
        pass
    return None


def number(value):
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def label_of(row, entry):
    return " ".join(str(row[c]).strip() for c in entry["text"] if row.get(c))


def position_of(row, entry):
    """Latitude and longitude from two columns or from a Socrata point."""
    if "point" not in entry:
        return number(row.get(entry["lat"])), number(row.get(entry["lng"]))
    point = row.get(entry["point"]) or {}
    if "coordinates" in point:
        lng, lat = point["coordinates"][:2]
        return lat, lng
    return number(point.get("latitude")), number(point.get("longitude"))


def report_of(row, entry):
    return Report(day_of(row.get(entry["date"])), *position_of(row, entry), label_of(row, entry), row.get(entry.get("case")))


def read_socrata(entry, url, since):
    place = [entry["point"]] if "point" in entry else [entry["lat"], entry["lng"]]
    columns = dict.fromkeys([entry["date"], *place, *entry["text"], *([entry["case"]] if "case" in entry else [])])
    date, more = entry["date"], f" AND ({entry['where']})" if "where" in entry else ""
    # The newest date first, so a feed that is up to date sends one year and not all that MAX_AGE_MONTHS allows.
    now = dt.datetime.now().isoformat(timespec="seconds")
    newest = day_of(fetch_json(url, {"$select": f"max({date}) as day", "$where": f"{date} <= '{now}'"})[0].get("day"))
    if newest is None:
        return
    month = max(since, (newest - dt.timedelta(days=31 * (MONTHS + 1))).replace(day=1))
    # A month at a time: a server with millions of rows takes minutes to put a year of them in order.
    while month <= newest:
        end = (month + dt.timedelta(days=31)).replace(day=1)
        where, offset = f"{date} >= '{month}T00:00:00' AND {date} < '{end}T00:00:00'{more}", 0
        while True:
            rows = fetch_json(url, {"$select": ",".join(columns), "$where": where, "$order": ":id",
                                    "$limit": SOCRATA_PAGE, "$offset": offset})
            yield from (report_of(row, entry) for row in rows)
            if len(rows) < SOCRATA_PAGE:
                break
            offset += len(rows)
        month = end


def layer_url(entry, url, year):
    """The address of the layer called entry["layer"] in the service at [url]."""
    name = entry["layer"].replace("{year}", str(year))
    for layer in fetch_json(url, {"f": "json"})["layers"]:
        if layer["name"] == name:
            return f"{url}/{layer['id']}"
    raise Unusable(f"no layer {name}")


def read_arcgis(entry, url, since):
    about = fetch_json(url, {"f": "json"})
    fields = {f["name"]: f["type"] for f in about["fields"]}
    missing = [c for c in [entry["date"], *entry["text"]] if c not in fields]
    if missing:
        raise Unusable(f"no field {missing}")
    key = about.get("objectIdField") or next(n for n, t in fields.items() if t == "esriFieldTypeOID")
    filters = [entry["where"]] if "where" in entry else []
    if fields[entry["date"]] == "esriFieldTypeDate":
        filters.append(f"{entry['date']} >= timestamp '{since} 00:00:00'")
    columns = dict.fromkeys([key, entry["date"], *entry["text"], *([entry["case"]] if "case" in entry else [])])
    last = -1
    while True:
        # Paging by key: an offset skips and repeats rows when the server's order is not stable.
        where = " AND ".join(f"({f})" for f in [*filters, f"{key} > {last}"])
        page = fetch_json(f"{url}/query", {"where": where, "outFields": ",".join(columns), "orderByFields": key,
                                           "returnGeometry": "true", "outSR": 4326, "f": "json"})
        rows = page.get("features", [])
        for row in rows:
            values, at = row["attributes"], row.get("geometry") or {}
            yield Report(day_of(values[entry["date"]]), number(at.get("y")), number(at.get("x")),
                         label_of(values, entry), values.get(entry.get("case")))
        if not rows:
            return
        last = rows[-1]["attributes"][key]


def read_csv(entry, url, since):
    body = fetch(url)
    if body[:2] == b"PK":
        with zipfile.ZipFile(io.BytesIO(body)) as archive:
            body = archive.read(next(n for n in archive.namelist() if n.lower().endswith(".csv")))
    text = io.StringIO(body.decode("utf-8-sig", "replace"), newline="")
    for row in csv.DictReader(text, delimiter=entry.get("delimiter", ",")):
        yield report_of(row, entry)


def read_ckan(entry, url, since):
    offset = 0
    while True:
        rows = json.loads(fetch(f"{url}&sort=_id&limit={CKAN_PAGE}&offset={offset}"))["result"]["records"]
        yield from (report_of(row, entry) for row in rows)
        if not rows:
            return
        offset += len(rows)


def read_json(entry, url, since):
    yield from (report_of(row, entry) for row in json.loads(fetch(url))["rows"])


def middle_of(outline):
    """The middle of the box around a POLYGON or MULTIPOLYGON text."""
    lngs, lats = zip(*((float(x), float(y)) for x, y in re.findall(r"(-?[\d.]+) (-?[\d.]+)", outline)))
    return (min(lats) + max(lats)) / 2, (min(lngs) + max(lngs)) / 2


def read_nzpolice(entry, url, since):
    from tableauhyperapi import Connection, HyperProcess, Telemetry

    with tempfile.TemporaryDirectory() as folder:
        with zipfile.ZipFile(io.BytesIO(fetch(url))) as workbook:
            # The larger of its two extracts has the outlines of the blocks.
            extract = max((i for i in workbook.infolist() if i.filename.endswith(".hyper")), key=lambda i: i.file_size)
            extract.filename = "extract.hyper"
            path = workbook.extract(extract, folder)
        with HyperProcess(Telemetry.DO_NOT_SEND_USAGE_DATA_TO_TABLEAU, parameters={"log_config": ""}) as hyper, \
                Connection(hyper.endpoint, path) as db:
            table = '"Extract"."Extract"'
            blocks = dict(db.execute_list_query(
                f'select "MB2014", min(cast("Geometry" as text)) from {table} where "SHAPE_Area" <= {MAX_BLOCK_M2} group by 1'))
            places = {block: middle_of(outline) for block, outline in blocks.items() if outline}
            for month, block, division, group, victims in db.execute_list_query(
                    'select "YEAR_MONTH", "MB2014", "ANZSOC_DIVISION", "ANZSOC_GROUP", sum("VICTIMISATIONS") '
                    f"from {table} where \"YEAR_MONTH\" >= date '{since}' group by 1, 2, 3, 4"):
                if block in places:
                    day = day_of(f"{month.year}-{month.month:02}")
                    yield Report(day, *places[block], f"{division} {group}", number=int(victims))


READERS = {"socrata": read_socrata, "arcgis": read_arcgis, "csv": read_csv, "ckan": read_ckan,
           "json": read_json, "nzpolice": read_nzpolice}


def read_feed(entry, since, today):
    """Every report of one catalog entry. Of a feed with a file or layer per year, one of the two
    may be missing: the new year's is often late."""
    reader = READERS[entry["type"]]
    urls = entry["url"] if isinstance(entry["url"], list) else [entry["url"]]
    by_year = "{year}" in "".join(urls) + entry.get("layer", "")
    answered, error = False, None
    for url in urls:
        for year in (today.year, today.year - 1) if by_year else (None,):
            try:
                address = layer_url(entry, url, year) if "layer" in entry else url.replace("{year}", str(year))
                yield from reader(entry, address, since)
                answered = True
            except Unusable as e:
                if not by_year:
                    raise
                error = e
    if not answered:
        raise error


class RemoteFile(io.RawIOBase):
    """A file on a server that answers byte ranges, so a few members of a large zip can be read."""

    def __init__(self, url):
        with urllib.request.urlopen(urllib.request.Request(url, method="HEAD", headers={"User-Agent": UA}), timeout=60) as r:
            self.url, self.size = r.url, int(r.headers["Content-Length"])
        self.at = 0

    def readable(self):
        return True

    def seekable(self):
        return True

    def seek(self, offset, whence=io.SEEK_SET):
        self.at = offset + {io.SEEK_SET: 0, io.SEEK_CUR: self.at, io.SEEK_END: self.size}[whence]
        return self.at

    def readinto(self, buffer):
        end = min(self.at + len(buffer), self.size)
        if self.at >= end:
            return 0
        data = fetch(self.url, {"Range": f"bytes={self.at}-{end - 1}"})
        buffer[:len(data)] = data
        self.at += len(data)
        return len(data)


def policeuk_forces(entry):
    """One entry per force in the archive, each with the names of its newest files."""
    with zipfile.ZipFile(io.BufferedReader(RemoteFile(entry["url"]), 1 << 20)) as archive:
        files = [m.groups() + (m[0],) for n in archive.namelist() if (m := re.fullmatch(r"(\d{4}-\d{2})/\1-(.+)-street\.csv", n))]
    newest = sorted({month for month, _, _ in files})[-MONTHS:]
    members = collections.defaultdict(list)
    for month, force, name in files:
        if month in newest and force not in entry.get("skip", []):
            members[force].append(name)
    return [dict(entry, id=f"{entry['id']}/{force}", name=f"{entry['name']}, {force.replace('-', ' ').title()}", members=names)
            for force, names in sorted(members.items())]


def read_policeuk(entry):
    with zipfile.ZipFile(io.BufferedReader(RemoteFile(entry["url"]), 1 << 20)) as archive:
        for name in entry["members"]:
            for row in csv.DictReader(io.TextIOWrapper(archive.open(name), encoding="utf-8", newline="")):
                yield Report(day_of(row["Month"]), number(row["Latitude"]), number(row["Longitude"]), row["Crime type"])


# --- Counting.


def month_number(day):
    return day.year * 12 + day.month - 1


def month_text(month):
    return f"{month // 12}-{month % 12 + 1:02}"


def last_full_month(newest):
    """The month of the feed's newest day when that is its last day, else the month before."""
    ends = newest.day == calendar.monthrange(newest.year, newest.month)[1]
    return month_number(newest) - (0 if ends else 1)


def usable_months(per_month, newest, today):
    """The months to count: up to [MONTHS] ending with the last full one, less the short ones."""
    end = min(last_full_month(newest), month_number(today) - 1)
    if month_number(today) - end > MAX_AGE_MONTHS:
        raise Unusable(f"stopped in {month_text(end)}")
    window = [m for m in range(end - MONTHS + 1, end + 1) if per_month[m]]
    if window:
        floor = SHORT_MONTH * statistics.median(per_month[m] for m in window)
        window = [m for m in window if per_month[m] >= floor]
    if len(window) < MIN_MONTHS:
        raise Unusable(f"only {len(window)} usable months")
    return window


def near(reports, reach):
    """[reports] without the ones whose position is far from the others (a zero, a swapped sign)."""
    if not reports:
        return reports
    lat, lng = (statistics.median(r[i] for r in reports) for i in (1, 2))
    kept = [r for r in reports if abs(r[1] - lat) <= reach and abs(r[2] - lng) <= reach]
    if len(kept) < (1 - MAX_FAR) * len(reports):
        raise Unusable(f"{len(reports) - len(kept)} of {len(reports)} reports are over {reach} degrees from the middle one")
    return kept


def count(entry, reports, today, labels):
    """The Source for one entry's reports."""
    placed, seen = [], set()
    newest = None
    for r in reports:
        if r.day is None or r.day > today:
            continue
        newest = max(newest or r.day, r.day)
        kind = None if any(t in r.label for t in entry.get("without", [])) else offence_mapper.kind_of(r.label)
        labels[r.label, kind] += r.number
        if kind is None or not r.lat or not r.lng:
            continue
        if r.case is not None:
            if (r.case, kind) in seen:
                continue
            seen.add((r.case, kind))
        placed.append((month_number(r.day), r.lat, r.lng, crime_grid.KINDS.index(kind), r.number))
    placed = near(placed, entry.get("reach", REACH_DEG))
    if newest is None or len(placed) < MIN_REPORTS:
        raise Unusable(f"only {len(placed)} reports with a place and a known kind")
    per_month = collections.Counter()
    for month, _, _, _, n in placed:
        per_month[month] += n
    months = usable_months(per_month, newest, today)
    squares = collections.defaultdict(lambda: [0] * len(crime_grid.KINDS))
    for month, lat, lng, kind, n in placed:
        if month in months:
            squares[crime_grid.square_of(lat, lng)][kind] += n
    info = {"id": entry["id"], "name": entry["name"], "license": entry["license"], "from": month_text(months[0]), "to": month_text(months[-1]), "months": len(months)}
    return crime_grid.Source(info, dict(squares))


def bake(entry, today, labels):
    since = (today.replace(day=1) - dt.timedelta(days=31 * (MAX_AGE_MONTHS + MONTHS))).replace(day=1)
    if entry["type"] == "policeuk":
        return count(entry, read_policeuk(entry), today, labels)
    return count(entry, read_feed(entry, since, today), today, labels)


def yearly(source):
    return sum(source.totals()) / source.info["months"] * MONTHS


def settle(entry, built, error, published, today):
    """What goes in the file for one entry, and the line to log: the new counts, the published ones
    when the new are missing or far too few, or nothing."""
    if built and published and yearly(built) < yearly(published) / 2:
        built, error = None, f"{yearly(built):.0f} reports a year, {yearly(published):.0f} published"
    if built:
        info = built.info
        return built, f"{sum(built.totals()):>8} reports {len(built.squares):>6} squares  {info['from']} to {info['to']} ({info['months']})"
    if published:
        year, month = map(int, published.info["to"].split("-"))
        if month_number(today) - (year * 12 + month - 1) <= MAX_AGE_MONTHS:
            published.info["license"] = entry["license"]
            return published, f"kept as published: {error}"
    return None, f"LEFT OUT: {error}"


# --- Files.


def read_published(folder):
    sources = {}
    for name in sorted(os.listdir(folder)) if folder else []:
        if re.fullmatch(r"crime-.+\.bin", name):
            with open(os.path.join(folder, name), "rb") as f:
                sources.update({s.info["id"]: s for s in crime_grid.decode(f.read())[1]})
    return sources


def write_files(out, groups, version, base_url):
    rows = []
    for name, sources in sorted(groups.items()):
        data = crime_grid.encode(sources, version)
        with open(os.path.join(out, f"crime-{name}.bin"), "wb") as f:
            f.write(data)
        rows.append({"id": name, "url": f"{base_url}/crime-{name}.bin", "sizeBytes": len(data), "sources": len(sources),
                     "licenses": sorted({s.info["license"] for s in sources}),
                     "reports": sum(sum(s.totals()) for s in sources)})
    with open(os.path.join(out, "crime-manifest.json"), "w", encoding="utf-8") as f:
        json.dump({"version": version, "files": rows}, f, indent=2)
    return rows


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", default="out")
    parser.add_argument("--previous")
    parser.add_argument("--only", help="ids of catalog entries to read, separated by commas; the others keep their published counts")
    parser.add_argument("--base-url", default="https://github.com/PimpinPumpkin/Vela/releases/download/crime-grid")
    parser.add_argument("--labels")
    args = parser.parse_args()

    today = dt.date.today()
    with open(CATALOG, encoding="utf-8") as f:
        catalog = json.load(f)["sources"]
    for entry in catalog:
        if entry["license"] not in LICENSES | {NO_LICENSE}:
            parser.error(f"{entry['id']}: {entry['license']} is not a license that allows a reworked copy")
    if not BAKE_UNLICENSED:
        catalog = [e for e in catalog if e["license"] != NO_LICENSE]
    only = set(filter(None, (args.only or "").split(",")))
    unknown = only - {e["id"] for e in catalog}
    if unknown:
        parser.error(f"not in the catalog: {', '.join(sorted(unknown))}")
    # A source that was dropped, or lost its license, is not carried over.
    published = read_published(args.previous)
    labels = collections.Counter()

    entries = []
    for entry in catalog:
        chosen = not only or entry["id"] in only
        if entry["type"] != "policeuk":
            entries.append(dict(entry, chosen=chosen))
            continue
        forces = [dict(entry, id=i, chosen=False) for i in published if i.startswith(entry["id"] + "/")]
        if chosen:
            try:
                forces = [dict(e, chosen=True) for e in policeuk_forces(entry)]
            except (Unusable, OSError) as e:
                print(f"{entry['id']}: {e}", flush=True)
        entries += forces

    def attempt(entry):
        if not entry["chosen"]:
            return None, "not read this time"
        try:
            return bake(entry, today, labels), None
        except (Unusable, OSError, KeyError, ValueError) as e:
            return None, f"{type(e).__name__}: {e}"

    groups = collections.defaultdict(list)
    answered = 0
    with concurrent.futures.ThreadPoolExecutor(WORKERS) as pool:
        for entry, (built, error) in zip(entries, pool.map(attempt, entries)):
            source, line = settle(entry, built, error, published.get(entry["id"]), today)
            print(f"{entry['id']:32} {line}", flush=True)
            answered += source is not None and source is built
            if source:
                groups[entry["file"]].append(source)
    os.makedirs(args.out, exist_ok=True)
    if args.labels:
        with open(args.labels, "w", encoding="utf-8") as f:
            f.writelines(f"{n}\t{kind or '-'}\t{label}\n" for (label, kind), n in labels.most_common())
    if not answered:
        print("no source answered", file=sys.stderr)
        sys.exit(NOTHING_ANSWERED)
    for row in write_files(args.out, groups, int(today.strftime("%Y%m%d")), args.base_url):
        print(f"crime-{row['id']}.bin: {row['sizeBytes']} bytes, {row['sources']} sources, {row['reports']} reports")


if __name__ == "__main__":
    main()
