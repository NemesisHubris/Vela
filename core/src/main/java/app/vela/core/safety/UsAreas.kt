package app.vela.core.safety

import java.nio.ByteBuffer

/**
 * The real outlines of the US agencies (`us_outlines.bin`, Census Bureau cartographic boundaries, built by `tools/safety/us_areas.py`):
 * which rows of `us_agencies.tsv` hold a point. The file is kept as it is read, about 2 MB; a lookup compares boxes and decodes only the
 * outlines whose box holds the point.
 *
 * Layout: the number of outlines, then six ints for each (row in the table, south, west, north, east, position of its rings), then the
 * rings: their number, and for each its number of points and the steps from point to point. A coordinate is a whole number of
 * 1/10,000 degree; the numbers of the rings are zigzag values in 7-bit groups, low group first.
 */
internal object UsAreas {
    private const val RESOURCE = "/app/vela/core/safety/us_outlines.bin"
    private const val UNIT = 1e-4
    private const val ENTRY = 6

    private val data: ByteBuffer by lazy {
        val bytes = try { UsAreas::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes() } } catch (e: Exception) { null }
        ByteBuffer.wrap(bytes ?: ByteArray(4))
    }
    private val count: Int by lazy { data.getInt(0) }

    private fun field(entry: Int, i: Int): Int = data.getInt(4 + 4 * (ENTRY * entry + i))

    /** The outline number of each table row that has one. */
    private val entryOf: Map<Int, Int> by lazy { HashMap<Int, Int>(count * 2).apply { for (e in 0 until count) put(field(e, 0), e) } }

    fun has(row: Int): Boolean = row in entryOf

    /** The table rows whose outline holds the point, smallest box first. */
    fun rowsAt(lat: Double, lng: Double): List<Int> {
        val y = Math.round(lat / UNIT).toInt()
        val x = Math.round(lng / UNIT).toInt()
        return (0 until count)
            .filter { e -> y >= field(e, 1) && y <= field(e, 3) && x >= field(e, 2) && x <= field(e, 4) }
            .filter { e -> rings(e).count { SafetyCities.inRing(it, lat, lng) } % 2 == 1 }
            .sortedBy { e -> (field(e, 3) - field(e, 1)).toDouble() * (field(e, 4) - field(e, 2)) }
            .map { field(it, 0) }
    }

    /** The outer rings of a row's outline as flat lat/lng pairs; empty when it has none. The Census files draw an outer ring clockwise and a hole the other way. */
    fun outerRings(row: Int): List<DoubleArray> = entryOf[row]?.let { rings(it) }.orEmpty().filter { clockwise(it) }

    private fun clockwise(r: DoubleArray): Boolean {
        var sum = 0.0
        var j = r.size - 2
        for (i in r.indices step 2) {
            sum += (r[i + 1] - r[j + 1]) * (r[i] + r[j])
            j = i
        }
        return sum > 0
    }

    private fun rings(entry: Int): List<DoubleArray> {
        var at = 4 + 4 * ENTRY * count + field(entry, 5)
        fun next(): Int {
            var v = 0
            var shift = 0
            while (true) {
                val b = data.get(at++).toInt()
                v = v or ((b and 127) shl shift)
                if (b >= 0) return (v ushr 1) xor -(v and 1)
                shift += 7
            }
        }
        return List(next()) {
            var y = 0
            var x = 0
            val ring = DoubleArray(2 * next())
            for (i in ring.indices step 2) {
                y += next(); x += next()
                ring[i] = y * UNIT; ring[i + 1] = x * UNIT
            }
            ring
        }
    }
}
