#!/usr/bin/env python3
"""Holds the bake's label reader to the file OffenceLabelsTest holds the app's OffenceMapper to."""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import offence_mapper  # noqa: E402

LABELS = os.path.join(HERE, "../core/src/test/resources/safety/offence_labels.tsv")


class LabelsTest(unittest.TestCase):
    def test_labels_are_read_as_the_app_reads_them(self):
        with open(LABELS, encoding="utf-8") as f:
            for line in f:
                if not line.startswith("#"):
                    label, kind = line.rstrip("\n").split("\t")
                    self.assertEqual(offence_mapper.kind_of(label) or "-", kind, label)


if __name__ == "__main__":
    unittest.main()
