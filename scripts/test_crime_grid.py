#!/usr/bin/env python3
"""Tests for the crime grid bake: the file layout, what is counted, and when a feed is refused.

    python3 -m unittest discover -s scripts -p 'test_*.py'

Fixture: made-up reports in Davis, California.
"""
import collections
import contextlib
import datetime as dt
import importlib.util
import io
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import crime_grid as grid  # noqa: E402


def load(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), os.path.join(HERE, name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


bake = load("build-crime-grid")
agencies = load("build-us-agencies")

TODAY = dt.date(2026, 12, 24)
DAVIS = (38.5449, -121.7405)
ENTRY = {"id": "us-ca-davis", "file": "us", "name": "Davis, CA", "license": "Public domain"}


def reports(per_month, months=range(1, 13), year=2026, label="Robbery", at=DAVIS):
    return [bake.Report(dt.date(year, m, d % 28 + 1), *at, label) for m in months for d in range(per_month)]


def count(rows, entry=ENTRY):
    return bake.count(entry, rows, TODAY, collections.Counter())


def catalog():
    with open(bake.CATALOG, encoding="utf-8") as f:
        return json.load(f)["sources"]


class FileTest(unittest.TestCase):
    def test_a_file_reads_back_as_it_was_written(self):
        info = {"id": "a", "name": "A", "license": "CC0 1.0", "from": "2025-12", "to": "2026-11", "months": 12}
        # Both signs of latitude and longitude, two tiles, and a count that needs two bytes.
        squares = {(7708, -24349): [0, 1, 2, 300, 0, 0], (7709, -24349): [1, 0, 0, 0, 0, 0], (-6923, 34955): [0, 0, 0, 1, 0, 0]}
        header, sources = grid.decode(grid.encode([grid.Source(info, squares), grid.Source(dict(info, id="b"), dict(squares))], 20261224))
        self.assertEqual(header["version"], 20261224)
        self.assertEqual([s.info["id"] for s in sources], ["a", "b"])
        self.assertEqual(sources[0].squares, squares)
        self.assertEqual(sources[1].squares, squares)
        self.assertEqual(sources[0].info["totals"], [1, 1, 2, 301, 0, 0])

    def test_the_file_holds_no_position_finer_than_a_square(self):
        near, same = (38.5449, -121.7405), (38.5401, -121.7449)
        self.assertEqual(grid.square_of(*near), grid.square_of(*same))


class CountTest(unittest.TestCase):
    def test_the_year_ends_with_the_last_full_month(self):
        source = count(reports(20, range(1, 13)) + reports(20, range(1, 13), 2025))
        self.assertEqual((source.info["from"], source.info["to"], source.info["months"]), ("2025-12", "2026-11", 12))
        self.assertEqual(sum(source.totals()), 240)

    def test_a_month_that_was_not_sent_is_left_out_and_not_read_as_quiet(self):
        source = count(reports(40, range(1, 10)) + reports(1, [10]) + reports(40, [11, 12]))
        self.assertEqual(source.info["months"], 10)
        self.assertEqual(sum(source.totals()), 400)

    def test_a_feed_that_is_a_season_stopped_or_nearly_empty_is_refused(self):
        for rows in (reports(100, range(9, 13)), reports(100, year=2024), reports(2)):
            with self.assertRaises(bake.Unusable):
                count(rows)

    def test_a_report_with_a_wrong_place_or_no_known_kind_is_not_counted(self):
        extra = reports(1, at=(0, 0)) + reports(1, at=(38.5, 121.7)) + reports(1, label="Vandalism") + reports(1, label=None or "")
        self.assertEqual(sum(count(reports(20) + extra).totals()), sum(count(reports(20)).totals()))

    def test_a_feed_wider_than_its_reach_is_refused_and_not_clipped(self):
        rows = reports(20) + reports(10, at=(36.7, -119.8))
        with self.assertRaises(bake.Unusable):
            count(rows)
        self.assertEqual(sum(count(rows, dict(ENTRY, reach=3)).totals()), 330)

    def test_rows_of_one_report_count_once_when_the_feed_has_report_numbers(self):
        rows = [r._replace(case=i // 2) for i, r in enumerate(reports(40))]
        self.assertEqual(sum(count(rows).totals()), sum(count(reports(40)).totals()) // 2)

    def test_a_code_is_read_before_the_words(self):
        for code, words, kind in (("13C", "Assault", None), ("23F", "Larceny", "vehicle"), ("13B-Simple Assault", "", "violence"),
                                  ("90Z", "Bicycle theft", "bike"), (None, "Robbery", "robbery"), ("4050", "Robbery", "robbery")):
            row = bake.Report(TODAY, *DAVIS, words, code=code)
            self.assertEqual(bake.kinds_in(row, ENTRY), {kind}, (code, words))
        self.assertEqual(bake.kinds_in(bake.Report(TODAY, *DAVIS, "", code="13B;520;90Z"), ENTRY), {"violence", "weapons"})

    def test_a_kind_with_withheld_locations_is_marked_and_a_lost_one_left_out(self):
        rows = reports(20) + reports(5, label="Assault") + reports(5, label="Assault", at=(None, None)) \
            + reports(1, label="Bicycle theft") + reports(30, label="Bicycle theft", at=(0, 0))
        source = count(rows)
        self.assertEqual(source.info["unplaced"], [0, 0, 0, 50, 97, 0])
        self.assertEqual(source.info["partial"], ["violence"])
        self.assertEqual(source.totals()[4], 0)
        self.assertNotIn("partial", count(reports(20)).info)

    def test_a_report_with_one_placed_row_is_not_withheld(self):
        rows = [r._replace(case=i) for i, r in enumerate(reports(20))]
        self.assertNotIn("unplaced", count([r._replace(lat=None) for r in rows] + rows).info)

    def test_a_stray_kind_is_dropped_and_not_read_as_zero_elsewhere(self):
        source = count(reports(20) + reports(1, label="Bicycle theft"), dict(ENTRY, omits=["bike"], partial=["robbery"]))
        self.assertEqual(source.totals()[4], 0)
        self.assertEqual(source.info["partial"], ["robbery"])

    def test_reports_in_an_area_without_data_are_dropped(self):
        manchester, preston = (53.4794, -2.2453), (53.7590, -2.7033)
        entry = next(e for e in catalog() if e["id"] == "gb")
        source = count(reports(20, at=preston) + reports(1, at=manchester), dict(ENTRY, outside=entry["outside"]))
        self.assertEqual(list(source.squares), [grid.square_of(*preston)])

    def test_projected_positions(self):
        # Vancouver City Hall and the Tallinn town hall, to about 20 m.
        for values, projection, place in (({"y": "5456320", "x": "491654"}, "utm10", (49.2609, -123.1147)),
                                          ({"y": "6589000-6589499", "x": "542250-542749"}, "lest97", (59.4374, 24.7494))):
            entry = {"lat": "y", "lng": "x", "projection": projection}
            for got, want in zip(bake.position_of(values, entry), place):
                self.assertAlmostEqual(got, want, 2)

    def test_dates_in_every_form(self):
        self.assertEqual(bake.date_of({"y": 2026, "m": "Dec", "d": 24}, {"date": ["y", "m", "d"]}), TODAY)
        for value in (1798070400000, "2026-12-24T10:00:00.000", "12/24/2026 10:00", "20261224"):
            self.assertEqual(bake.day_of(value), TODAY, value)
        self.assertEqual(bake.day_of("2026-02"), dt.date(2026, 2, 28))
        self.assertIsNone(bake.day_of("unknown"))


class SettleTest(unittest.TestCase):
    def test_a_failed_or_short_feed_keeps_the_published_counts(self):
        published, short = count(reports(40)), count(reports(15))
        self.assertIs(bake.settle(ENTRY, None, "HTTP 503", published, TODAY)[0], published)
        self.assertIs(bake.settle(ENTRY, short, None, published, TODAY)[0], published)
        self.assertIs(bake.settle(ENTRY, short, None, None, TODAY)[0], short)

    def test_published_counts_take_the_license_from_the_catalog(self):
        kept = bake.settle(dict(ENTRY, license=bake.NO_LICENSE), None, "HTTP 503", count(reports(40)), TODAY)[0]
        self.assertEqual(kept.info["license"], bake.NO_LICENSE)

    def test_published_counts_are_dropped_once_they_are_too_old(self):
        self.assertIsNone(bake.settle(ENTRY, None, "HTTP 503", count(reports(40)), dt.date(2029, 1, 1))[0])


class ReplyTest(unittest.TestCase):
    def test_a_reply_cut_short_is_an_error(self):
        self.assertEqual(bake.read_all(mock.Mock(read1=io.BytesIO(b"abc").read1, length=0)), b"abc")
        with self.assertRaises(EOFError):
            bake.read_all(mock.Mock(read1=io.BytesIO(b"abc").read1, length=5))


class RunTest(unittest.TestCase):
    def test_a_run_for_one_source_keeps_the_others(self):
        with tempfile.TemporaryDirectory() as folder:
            entries = [dict(ENTRY, id=i, type="fake") for i in ("a", "b")]
            catalog, previous, out = (os.path.join(folder, n) for n in ("catalog.json", "previous", "out"))
            with open(catalog, "w", encoding="utf-8") as f:
                json.dump({"sources": entries}, f)
            args = ["build-crime-grid.py", "--previous", previous, "--only", "a", "--out", out]
            os.mkdir(previous)
            with open(os.path.join(previous, "crime-us.bin"), "wb") as f:
                f.write(grid.encode([count(reports(20), e) for e in entries], 1))
            with mock.patch.object(bake, "CATALOG", catalog), mock.patch.object(sys, "argv", args), \
                    mock.patch.object(bake, "bake", lambda entry, today, labels: count(reports(40), entry)), \
                    contextlib.redirect_stdout(io.StringIO()):
                bake.main()
            with open(os.path.join(out, "crime-us.bin"), "rb") as f:
                sums = {s.info["id"]: sum(s.info["totals"]) for s in grid.decode(f.read())[1]}
        self.assertEqual(sums["a"], 2 * sums["b"])


class CatalogTest(unittest.TestCase):
    def test_every_source_names_its_license_and_unlicensed_ones_are_apart(self):
        with open(bake.CATALOG, encoding="utf-8") as f:
            entries = json.load(f)["sources"]
        self.assertEqual(len({e["id"] for e in entries}), len(entries))
        for e in entries:
            if e["license"] == bake.NO_LICENSE:
                self.assertTrue(e["file"].endswith("-unlicensed"), e["id"])
            else:
                self.assertIn(e["license"], bake.LICENSES, e["id"])
                self.assertTrue(e["licensePage"].startswith("https://"), e["id"])
                self.assertEqual(e["license"].startswith("ODbL"), e["file"].endswith("-odbl"), e["id"])

    def test_the_book_lists_every_source(self):
        with open(bake.CATALOG, encoding="utf-8") as f, open(os.path.join(HERE, "../docs/book/15-safety.md"), encoding="utf-8") as book:
            text = book.read()
            self.assertEqual([e["id"] for e in json.load(f)["sources"] if e["name"] not in text], [])


class AgenciesTest(unittest.TestCase):
    ROW = "C\tCA\tDavis\t38.545\t-121.741\t3.1\t67000\t2025\t100\t0\t40\t50\t900\t100\t700\t100"

    def refresh(self, months, residents=67000, kind="C"):
        table = {"CA05701": agencies.Agency(kind, "CA", "davis", residents, months)}
        lines, taken = agencies.refresh(["#us-agencies v1 year=2025 larceny_peer=1.0", self.ROW], table, 2026, "2025-11..2026-10")
        return lines[1].split("\t"), taken

    def test_a_full_year_replaces_the_figures(self):
        row, taken = self.refresh([[10, 0, 4, 5, 80, 10, 60, 10]] * 12)
        self.assertEqual((taken, row[6:]), (1, ["67000", "2026", "120", "0", "48", "60", "960", "120", "720", "120"]))

    def test_a_gap_keeps_the_bundled_figures(self):
        month = [10, 0, 4, 5, 80, 10, 60, 10]
        no_robbery = [6, 0, 0, 5, 80, 10, 60, 10]
        for months in ([month] * 11 + [None], [no_robbery] * 12):
            self.assertEqual(self.refresh(months), (self.ROW.split("\t"), 0))
        self.assertEqual(self.refresh([month] * 12, residents=9000)[1], 0)
        self.assertEqual(self.refresh([month] * 12, kind="K")[1], 0)

    def test_a_large_agency_with_only_zeros_did_not_report(self):
        block = "0 011426" + " " * 149 + "00000" * 28
        self.assertIsNone(agencies.month_counts(block, 500_000))
        self.assertEqual(agencies.month_counts(block, 900), [0] * 8)

    def test_a_negative_adjustment(self):
        self.assertEqual(agencies.count_at(" " * agencies.COUNTS + "0001K", 0), -12)


if __name__ == "__main__":
    unittest.main()
