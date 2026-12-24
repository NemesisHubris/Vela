"""The crime grid file (SPEC 7.8): police reports of one year, counted per square of the map.

A square is 1/200 degree on each side, about 550 m north to south. It holds counts and nothing
else: no report, address, date or position of a report is in the file. 100 by 100 squares make a
tile, and each tile is compressed by itself, so a phone reads the few it needs.

The file, integers big endian:

    8 bytes   MAGIC
    4 bytes   length of the compressed header
    header    zlib, JSON: version, squaresPerDegree, tileSquares, kinds, sources, tiles
    tiles     zlib each, one after the other, in the order of the header's "tiles"

"tiles" is a flat list of row, column and compressed length per tile. A tile is a run of varints:
for each source in it the source's place in "sources", the number of squares, then per square the
step from the last square's index (row * 100 + column in the tile) and one count per kind.
"""
import collections
import json
import struct
import zlib

MAGIC = b"VELACRM1"
SQUARES_PER_DEGREE = 200
TILE_SQUARES = 100
# SafetyCategory.key in :core, in the order the counts are written.
KINDS = ["theft_person", "vehicle", "robbery", "violence", "bike", "weapons"]


class Source:
    """One police service's year. [info] is what the header says about it, [squares] maps
    (row, column) to a count per kind."""

    def __init__(self, info, squares):
        self.info = info
        self.squares = squares

    def totals(self):
        return [sum(counts) for counts in zip(*self.squares.values())] or [0] * len(KINDS)


def square_of(lat, lng):
    return int(lat * SQUARES_PER_DEGREE // 1), int(lng * SQUARES_PER_DEGREE // 1)


def write_varint(out, value):
    while value > 0x7F:
        out.append(value & 0x7F | 0x80)
        value >>= 7
    out.append(value)


def read_varints(data):
    value = shift = 0
    for byte in data:
        value |= (byte & 0x7F) << shift
        shift += 7
        if byte < 0x80:
            yield value
            value = shift = 0


def encode(sources, version):
    """The file's bytes for [sources]."""
    tiles = collections.defaultdict(lambda: collections.defaultdict(list))
    for number, source in enumerate(sources):
        for (row, col), counts in source.squares.items():
            index = row % TILE_SQUARES * TILE_SQUARES + col % TILE_SQUARES
            tiles[row // TILE_SQUARES, col // TILE_SQUARES][number].append((index, counts))

    directory, bodies = [], []
    for (row, col), by_source in sorted(tiles.items()):
        body = bytearray()
        for number, squares in sorted(by_source.items()):
            write_varint(body, number)
            write_varint(body, len(squares))
            last = 0
            for index, counts in sorted(squares):
                write_varint(body, index - last)
                last = index
                for count in counts:
                    write_varint(body, count)
        packed = zlib.compress(bytes(body), 9)
        directory += [row, col, len(packed)]
        bodies.append(packed)

    header = zlib.compress(json.dumps({
        "version": version,
        "squaresPerDegree": SQUARES_PER_DEGREE,
        "tileSquares": TILE_SQUARES,
        "kinds": KINDS,
        "sources": [dict(s.info, squares=len(s.squares), totals=s.totals()) for s in sources],
        "tiles": directory,
    }, ensure_ascii=False, separators=(",", ":")).encode(), 9)
    return b"".join([MAGIC, struct.pack(">i", len(header)), header, *bodies])


def decode(data):
    """The header and the sources of a file, the reverse of [encode]."""
    if data[:8] != MAGIC:
        raise ValueError("not a crime grid file")
    start = 12 + struct.unpack(">i", data[8:12])[0]
    header = json.loads(zlib.decompress(data[12:start]))
    if header["kinds"] != KINDS or header["squaresPerDegree"] != SQUARES_PER_DEGREE:
        raise ValueError("a crime grid file of another layout")
    sources = [Source(info, {}) for info in header["sources"]]
    directory = iter(header["tiles"])
    for row, col, length in zip(directory, directory, directory):
        numbers = read_varints(zlib.decompress(data[start:start + length]))
        start += length
        for number in numbers:
            index = 0
            for _ in range(next(numbers)):
                index += next(numbers)
                square = row * TILE_SQUARES + index // TILE_SQUARES, col * TILE_SQUARES + index % TILE_SQUARES
                sources[number].squares[square] = [next(numbers) for _ in KINDS]
    return header, sources
