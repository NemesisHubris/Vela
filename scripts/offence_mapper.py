"""OffenceMapper of :core for the bakes: the kind of crime a police label names.

The patterns and the NIBRS codes are read out of OffenceMapper.kt, so there is one copy of them. The
order of the tests is repeated here. core/src/test/resources/safety/offence_labels.tsv holds real labels with their
kinds; test_offence_mapper.py and OffenceLabelsTest check both sides against it.
"""
import functools
import os
import re
import unicodedata

KOTLIN = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "core", "src", "main", "java",
                      "app", "vela", "core", "safety", "OffenceMapper.kt")


def read_patterns(path=KOTLIN):
    with open(path, encoding="utf-8") as f:
        found = re.findall(r'private val (\w+) = Regex\("""(.*?)"""\)', f.read())
    # Java's \p{M} (accents) is not in Python's re; [plain] drops accents instead.
    return {name: re.compile(pattern) for name, pattern in found if name != "ACCENTS"}


P = read_patterns()


def read_codes(path=KOTLIN):
    """The kind of each NIBRS offense code the app shows."""
    keys = {"VIOLENCE": "violence", "ROBBERY": "robbery", "THEFT_PERSON": "theft_person", "VEHICLE": "vehicle", "WEAPONS": "weapons"}
    with open(path, encoding="utf-8") as f:
        table = f.read().split("val CODES", 1)[1].split("flatMap", 1)[0]
    return {code: keys[name] for name, codes in re.findall(r"SafetyCategory\.(\w+) to listOf\(([^)]*)\)", table)
            for code in re.findall(r'"(\w+)"', codes)}


CODES = read_codes()


def plain(label):
    """Lower case, no accents, punctuation as single spaces, "non violent" removed."""
    letters = "".join(c for c in unicodedata.normalize("NFD", label) if not unicodedata.category(c).startswith("M"))
    text = P["SPACES"].sub(" ", P["SEPARATORS"].sub(" ", letters.lower())).strip()
    return P["NON_VIOLENT"].sub("", text)


@functools.lru_cache(maxsize=None)
def kind_of(label):
    """The SafetyCategory key for [label], or None for a crime the app does not show."""
    text = plain(label)

    def has(name):
        return P[name].search(text) is not None

    if has("WEAPON_POSSESSION") and not has("VIOLENT_WORDS") and not has("ROBBERY"):
        return "weapons"
    if has("RECOVERED") or (has("THREAT") and not has("CONTACT")):
        return None
    if has("BIKE") and has("THEFT_WORDS") and not has("SCOOTER"):
        return "bike"
    if has("VEHICLE_WORDS") and has("ROBBERY_ES_PT") and not has("PERSON") and not has("VIOLENT_WORDS"):
        return "vehicle"
    if has("ROBBERY"):
        return "robbery"
    if has("PERSON_STRONG") or (has("PERSON_WEAK") and has("THEFT_WORDS")):
        return "theft_person"
    if has("VEHICLE_WORDS") and has("THEFT_WORDS") and not has("VIOLENT_WORDS"):
        return "vehicle"
    if text == "vehicle crime":
        return "vehicle"
    if has("VIOLENT_WORDS"):
        return "violence"
    return None


def code_of(value):
    """The NIBRS code at the start of a code column ("13B", "9A ", "13B-Simple Assault"), or None."""
    m = re.match(r"\s*(\d{2}[A-Z0-9]|\d[A-Z])(?![A-Z0-9])", str(value or "").upper())
    return m[1].rjust(3, "0") if m else None


def kind_of_row(code, label):
    """The kind of a row that may have a NIBRS code; the words then only tell a bike theft."""
    code = code_of(code)
    if code is None:
        return kind_of(label)
    return CODES.get(code) or ("bike" if kind_of(label) == "bike" else None)
