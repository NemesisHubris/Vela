#!/usr/bin/env python3
"""Refreshes the US agency table (us_agencies.tsv, SPEC 7.8) from the FBI's monthly master file.

  build-us-agencies.py [--out DIR] [--master YEAR=ZIP]

Writes OUT/us-agencies.tsv in the layout of the bundled table: the same agencies, places and
residents, with the counts of the newest 12 months in place of the bundled year's. These are
figures for a whole city or county, never for a street.

A row keeps its bundled figures when the agency did not report every one of the 12 months, or when
its new figures look like a gap in reporting: some agencies are marked as reporting and send zeros.

The master file is the FBI's "Return A": one line of fixed-width text per agency and year. Its
address was read from the FBI's own page and is not documented. US government work, public domain.

Exit 3: the FBI did not answer, and the published file should stay.
"""
import argparse
import collections
import datetime as dt
import io
import json
import os
import re
import sys
import urllib.request
import zipfile

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
BUNDLED = os.path.join(ROOT, "core/src/main/resources/app/vela/core/safety/us_agencies.tsv")
SIGNED_URL = "https://cde.ucr.cjis.gov/LATEST/s3/signedurl?key="
UA = "VelaMaps-bake (https://github.com/PimpinPumpkin/Vela)"
NO_ANSWER = 3

# The master file: a header, then a block per month with a five-digit count per offense.
LINE = 7385
HEADER = 305
MONTH = 590
COUNTS = 157
# The master file writes Nebraska as NB in its agency codes.
STATES = {"NB": "NE"}
# North Dakota's lines hold other counts than the FBI publishes (Fargo 2025: 76 robberies, 105 published).
UNLIKE_PUBLISHED = {"ND"}

# An agency this large with no crime at all in a month did not report it.
NEVER_ZERO_RESIDENTS = 10_000
# A count this large in the bundled year does not fall under a fifth of itself; the kind was not sent.
KNOWN_COUNT = 20
LEAST_SHARE = 0.2
# The newest month is one that agencies for this share of the best month's residents have sent.
MONTH_SENT = 0.9

Agency = collections.namedtuple("Agency", "kind state name residents months")


def download(year):
    key = f"master_files/reta/reta-{year}.zip"

    def ask(url):
        return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": UA}), timeout=300)

    with ask(SIGNED_URL + key) as reply:
        link = json.load(reply)[key]
    # The signed link refuses a request with headers of its own.
    with urllib.request.urlopen(link, timeout=300) as reply:
        return reply.read()


def count_at(block, place):
    """One count. A negative adjustment has a letter for its last digit."""
    text = block[COUNTS + 5 * place:COUNTS + 5 * place + 5]
    last = "}JKLMNOPQR".find(text[-1:]) if text.strip() else -1
    if last >= 0:
        return -int((text[:-1].strip() or "0") + str(last))
    return int(text) if text.strip().isdigit() else 0


def month_counts(block, residents):
    """Violent crime, murder, robbery, aggravated assault, property crime, burglary, larceny and
    vehicle theft of one month, or None when the agency sent nothing."""
    if not block[2:8].strip("0 "):
        return None
    murder, rape, robbery, assault, simple, burglary, larceny, vehicle = (count_at(block, i) for i in (0, 2, 5, 10, 15, 16, 20, 21))
    aggravated = assault - simple
    counts = [murder + rape + robbery + aggravated, murder, robbery, aggravated, burglary + larceny + vehicle, burglary, larceny, vehicle]
    if residents >= NEVER_ZERO_RESIDENTS and not any(counts):
        return None
    return counts


def read_master(data):
    """Agency code to Agency, from one year's zip. A code that ends in 00 is a county sheriff (K), any
    other a city or special agency (C), as in the table."""
    agencies = {}
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for line in io.TextIOWrapper(archive.open(archive.namelist()[0]), "latin-1"):
            line = line.rstrip("\r\n")
            if len(line) < LINE:
                continue
            code, residents = line[3:10], int(line[44:53].strip() or 0)
            months = [month_counts(line[HEADER + MONTH * m:HEADER + MONTH * (m + 1)], residents) for m in range(12)]
            agencies[code] = Agency("K" if code[5:] == "00" else "C", STATES.get(code[:2], code[:2]), plain(line[120:144]), residents, months)
    return agencies


def plain(name):
    return re.sub(r"[^a-z]", "", name.lower())


def newest_year(this_year, last_year):
    """Each agency's 12 newest months joined from two files, and the last of them as (year offset, month)."""
    sent = [sum(a.residents for a in this_year.values() if a.months[m]) for m in range(12)]
    end = max((m for m in range(12) if sent[m] and sent[m] >= MONTH_SENT * max(sent)), default=-1)
    empty = Agency("", "", "", 0, [None] * 12)
    joined = {code: a._replace(months=last_year.get(code, empty).months[end + 1:] + a.months[:end + 1]) for code, a in this_year.items()}
    return joined, end


def believable(new, old):
    return all(n >= 0 and (o < KNOWN_COUNT or n >= LEAST_SHARE * o) for n, o in zip(new, old))


def refresh(lines, agencies, year, period):
    """The table's lines with new figures where there are any, and how many rows took them."""
    by_name = collections.defaultdict(list)
    for a in agencies.values():
        by_name[a.kind, a.state, a.name].append(a)
    out, taken = [], 0
    for line in lines:
        if line.startswith("#"):
            out.append(f"{line} period={period}")
            continue
        fields = line.split("\t")
        if fields[1] in UNLIKE_PUBLISHED:
            out.append(line)
            continue
        kind, state, name = fields[0], fields[1], plain(fields[2])
        # The master file has a county sheriff under the county's name without "County".
        same = by_name.get((kind, state, name.removesuffix("county") if kind == "K" else name))
        if same:
            residents, old = int(fields[6]), [int(n) for n in fields[8:16]]
            agency = min(same, key=lambda a: abs(a.residents - residents))
            if all(agency.months) and abs(agency.residents - residents) <= residents / 4:
                new = [sum(kind) for kind in zip(*agency.months)]
                if believable(new, old):
                    fields[7:16] = map(str, [year, *new])
                    taken += 1
        out.append("\t".join(fields))
    return out, taken


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", default="out")
    parser.add_argument("--master", action="append", default=[], help="YEAR=ZIP, a master file on disk")
    args = parser.parse_args()
    today = dt.date.today()
    given = dict(m.split("=", 1) for m in args.master)

    def master(year):
        if str(year) in given:
            with open(given[str(year)], "rb") as f:
                return read_master(f.read())
        return read_master(download(year))

    try:
        year = today.year
        joined, end = newest_year(master(year), master(year - 1))
        if end < 0:  # January: this year's file has no month yet
            year -= 1
            joined, end = newest_year(master(year), master(year - 1))
    except (OSError, KeyError, ValueError, zipfile.BadZipFile) as e:
        print(f"the FBI did not answer: {e}", file=sys.stderr)
        sys.exit(NO_ANSWER)

    first = f"{year}-01" if end == 11 else f"{year - 1}-{end + 2:02}"
    period = f"{first}..{year}-{end + 1:02}"
    with open(BUNDLED, encoding="utf-8") as f:
        lines = f.read().splitlines()
    out, taken = refresh(lines, joined, year, period)
    os.makedirs(args.out, exist_ok=True)
    with open(os.path.join(args.out, "us-agencies.tsv"), "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")
    rows = sum(line[:1] in "CK" for line in lines)
    print(f"us-agencies.tsv: {period}, {taken} of {rows} city and county rows refreshed")


if __name__ == "__main__":
    main()
