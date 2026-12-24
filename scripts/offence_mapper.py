"""OffenceMapper of :core for the bakes: the kind of crime a police label names.

The patterns are read out of OffenceMapper.kt, so there is one copy of them. The order of the tests
is repeated here. core/src/test/resources/safety/offence_labels.tsv holds real labels with their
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
