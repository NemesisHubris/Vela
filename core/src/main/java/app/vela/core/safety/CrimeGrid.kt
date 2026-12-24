package app.vela.core.safety

import app.vela.core.model.LatLngBounds
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.zip.InflaterInputStream
import kotlin.math.floor

/**
 * One police service's year in a [CrimeGrid]. [from] and [to] are its first and last month ("2025-12"), [months] how many of
 * them it delivered in full, [squares] how many map squares hold a report, [totals] its reports in the order of the file's kinds.
 * [partial] names the kinds it publishes only in part: many of those reports have no public location, or the feed files some elsewhere.
 */
@Serializable
class CrimeGridSource(
    val id: String, val name: String, val license: String, val from: String, val to: String, val months: Int,
    val squares: Int, val totals: List<Int>, val partial: List<String> = emptyList(),
) {
    /** "Dec 2025 to Nov 2026". */
    val periodLabel: String get() = "${monthLabel(from)} to ${monthLabel(to)}"

    private fun monthLabel(month: String) = SafetyScorer.monthLabel(YearMonth.parse(month).atDay(1))
}

/**
 * The reports counted in one map square. A kind missing from [counts] is not published for this square, which is not zero.
 * [source] has the most reports here, when a city and a county both report. [bakedOn] is the day the feeds were read, null when
 * the file does not say.
 */
class CrimeSquare(
    val bounds: LatLngBounds, val counts: Map<SafetyCategory, Int>, val source: CrimeGridSource,
    private val typical: Map<SafetyCategory, Double>, val bakedOn: LocalDate? = null,
    /** The kinds whose real number here is higher than the count. */
    val partial: Set<SafetyCategory> = emptySet(),
) {
    /** How [category] here compares with the average square of [source] that has any report. */
    fun level(category: SafetyCategory): SafetyLevel = compare(category).first

    /** [level] and the ratio behind it. */
    internal fun compare(category: SafetyCategory): Pair<SafetyLevel, Double> =
        SafetyScorer.levelFor(counts[category] ?: 0, expected(category), category, source.months)

    /** The reports of [category] in the average square of [source] that has any report. */
    internal fun expected(category: SafetyCategory): Double = typical[category] ?: 0.0

    /** This square as the map draws it. */
    fun forMap() = ReportSquare(bounds, counts, typical)

    /** This square with the reports another file has for it. */
    internal operator fun plus(other: CrimeSquare): CrimeSquare {
        val main = if (counts.values.sum() >= other.counts.values.sum()) this else other
        val sum = (counts.keys + other.counts.keys).associateWith { (counts[it] ?: 0) + (other.counts[it] ?: 0) }
        return CrimeSquare(bounds, sum, main.source, main.typical, main.bakedOn, partial + other.partial)
    }
}

/**
 * A baked file of police report counts per map square (`crime-<id>.bin`, SPEC 7.8), read a tile at a time. Opening it reads the
 * header only. A square that is not in the answer has no report or no source: draw nothing there, never "quiet".
 *
 * `scripts/crime_grid.py` writes the file and describes its layout.
 */
class CrimeGrid private constructor(private val file: File, private val header: Header, tilesAt: Long) {
    @Serializable
    private class Header(
        val version: Int, val squaresPerDegree: Int, val tileSquares: Int, val kinds: List<String>,
        val sources: List<CrimeGridSource>, val tiles: List<Int>,
    )

    private class Tile(val at: Long, val length: Int)

    private class Square(val row: Int, val col: Int, val source: Int, val counts: IntArray)

    /** The bake's date as a number, 20261224. */
    val version: Int get() = header.version
    private val bakedOn = runCatching { LocalDate.parse(version.toString(), DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull()
    val sources: List<CrimeGridSource> get() = header.sources

    /** A kind this app does not know, from a newer bake, is null and left out. */
    private val kinds = header.kinds.map { key -> SafetyCategory.entries.firstOrNull { it.key == key } }
    private val tiles = HashMap<Pair<Int, Int>, Tile>()
    private val typical = sources.map { s -> byKind(s) { s.totals[it].toDouble() / s.squares } }

    init {
        var at = tilesAt
        for ((row, col, length) in header.tiles.chunked(3)) {
            tiles[row to col] = Tile(at, length)
            at += length
        }
        if (at != file.length()) throw IOException("a crime grid file cut short")
    }

    /** [value] for each kind [source] publishes: one it has no report of in a year is one it leaves out. */
    private fun <T> byKind(source: CrimeGridSource, value: (Int) -> T): Map<SafetyCategory, T> = buildMap {
        kinds.forEachIndexed { i, kind -> if (kind != null && source.totals[i] > 0) put(kind, value(i)) }
    }

    /** The squares with reports that touch [view]. Reads the file: call it off the main thread. */
    fun squares(view: LatLngBounds): List<CrimeSquare> {
        val n = header.squaresPerDegree
        val rows = floor(view.south * n).toInt()..floor(view.north * n).toInt()
        // A view across the antimeridian is one with its west edge east of its east edge.
        val spans = if (view.west <= view.east) listOf(view.west to view.east) else listOf(view.west to 180.0, -180.0 to view.east)
        return RandomAccessFile(file, "r").use { input ->
            spans.flatMap { (west, east) -> squares(input, rows, floor(west * n).toInt()..floor(east * n).toInt()) }
        }
    }

    private fun squares(input: RandomAccessFile, rows: IntRange, cols: IntRange): List<CrimeSquare> {
        val size = header.tileSquares
        val found = ArrayList<Square>()
        for (row in Math.floorDiv(rows.first, size)..Math.floorDiv(rows.last, size)) {
            for (col in Math.floorDiv(cols.first, size)..Math.floorDiv(cols.last, size)) {
                val tile = tiles[row to col] ?: continue
                readTile(input, tile, row * size, col * size) { if (it.row in rows && it.col in cols) found += it }
            }
        }
        return found.groupBy { it.row to it.col }.map { (_, reports) -> crimeSquare(reports) }
    }

    private inline fun readTile(input: RandomAccessFile, tile: Tile, firstRow: Int, firstCol: Int, take: (Square) -> Unit) {
        val packed = ByteArray(tile.length)
        input.seek(tile.at)
        input.readFully(packed)
        val body = ByteBuffer.wrap(InflaterInputStream(packed.inputStream()).use { it.readBytes() })
        while (body.hasRemaining()) {
            val source = body.varint()
            var index = 0
            repeat(body.varint()) {
                index += body.varint()
                val counts = IntArray(kinds.size) { body.varint() }
                take(Square(firstRow + index / header.tileSquares, firstCol + index % header.tileSquares, source, counts))
            }
        }
    }

    /** One map square from what each source has in it. */
    private fun crimeSquare(reports: List<Square>): CrimeSquare {
        val counts = HashMap<SafetyCategory, Int>()
        for (r in reports) byKind(sources[r.source]) { r.counts[it] }.forEach { (kind, count) -> counts.merge(kind, count, Int::plus) }
        val main = reports.maxBy { it.counts.sum() }
        val partial = reports.flatMap { sources[it.source].partial }.mapNotNull { key -> SafetyCategory.entries.firstOrNull { it.key == key } }.toSet()
        val n = header.squaresPerDegree.toDouble()
        val bounds = LatLngBounds(main.row / n, main.col / n, (main.row + 1) / n, (main.col + 1) / n)
        return CrimeSquare(bounds, counts, sources[main.source], typical[main.source], bakedOn, partial)
    }

    companion object {
        private const val MAGIC = "VELACRM1"

        /** The grid in [file]. Throws when it is not one or is cut short. */
        fun open(file: File): CrimeGrid = RandomAccessFile(file, "r").use { input ->
            val magic = ByteArray(MAGIC.length).also(input::readFully)
            if (String(magic, Charsets.US_ASCII) != MAGIC) throw IOException("not a crime grid file")
            val length = input.readInt()
            if (length !in 1..input.length()) throw IOException("a crime grid file with a bad header")
            val packed = ByteArray(length).also(input::readFully)
            val header = InflaterInputStream(packed.inputStream()).bufferedReader().use { it.readText() }
            CrimeGrid(file, SAFETY_JSON.decodeFromString(Header.serializer(), header), input.filePointer)
        }

        private fun ByteBuffer.varint(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val byte = get().toInt()
                value = value or ((byte and 0x7F) shl shift)
                if (byte >= 0) return value
                shift += 7
            }
        }
    }
}
