package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.IntBuffer

/**
 * The box of every outline in the bundled area tables, baked into one small file, so a place finds the table that may
 * cover it without parsing any table. `AreaIndexTest` builds the file from the tables and fails when the two differ.
 *
 * The layout, big endian: the number of tables, then each table's file name and outline count, then the boxes in the
 * same order. A table's boxes start with one around the whole table. A box is south, west, north and east, each an int
 * in 1/[UNITS] degree, which holds the tables' own decimals exactly.
 */
internal object AreaIndex {
    const val RESOURCE = "/app/vela/core/safety/area_index.bin"
    const val UNITS = 100_000.0

    private val tables: Map<String, OutlineBoxes> by lazy {
        AreaIndex::class.java.getResourceAsStream(RESOURCE)?.use { parse(it) }.orEmpty()
    }

    /** One box per outline of [table], each [margin] degrees wider on every side; empty for a table that is not in the index. */
    fun boxes(table: String, margin: Double = 0.02): List<LatLngBounds> = tables[table]?.widened(margin).orEmpty()

    fun parse(stream: InputStream): Map<String, OutlineBoxes> {
        val input = DataInputStream(stream.buffered())
        val counts = List(input.readInt()) { input.readUTF() to input.readInt() }
        val bytes = ByteArray(counts.sumOf { (_, count) -> count + 1 } * BOX_BYTES).also(input::readFully)
        val edges = ByteBuffer.wrap(bytes).asIntBuffer()
        var first = 0
        return counts.associate { (table, count) ->
            val boxes = OutlineBoxes(edges, first, count)
            first += count + 1
            table to boxes
        }
    }

    private const val BOX_BYTES = 4 * Int.SIZE_BYTES
}

/**
 * The [size] outline boxes of one table, read from the index only when asked for. [first] is the position in [edges] of
 * the box around the whole table; the outlines' own boxes follow it.
 */
internal class OutlineBoxes(
    private val edges: IntBuffer, private val first: Int, override val size: Int, private val margin: Double = 0.0,
) : AbstractList<LatLngBounds>() {
    fun widened(margin: Double) = OutlineBoxes(edges, first, size, margin)

    override fun get(index: Int): LatLngBounds {
        if (index !in indices) throw IndexOutOfBoundsException("$index of $size")
        val box = first + 1 + index
        return LatLngBounds(south(box), west(box), north(box), east(box))
    }

    /** True when any box holds [p]. A point outside the whole table costs one comparison and nothing is allocated. */
    fun holdPoint(p: LatLng): Boolean = boxHolds(first, p) && (first + 1..first + size).any { boxHolds(it, p) }

    private fun boxHolds(box: Int, p: LatLng) = p.lat in south(box)..north(box) && p.lng in west(box)..east(box)

    private fun south(box: Int) = edges.get(4 * box) / AreaIndex.UNITS - margin
    private fun west(box: Int) = edges.get(4 * box + 1) / AreaIndex.UNITS - margin
    private fun north(box: Int) = edges.get(4 * box + 2) / AreaIndex.UNITS + margin
    private fun east(box: Int) = edges.get(4 * box + 3) / AreaIndex.UNITS + margin
}

/** True when any of the boxes holds [p]. */
internal fun List<LatLngBounds>.hold(p: LatLng): Boolean =
    if (this is OutlineBoxes) holdPoint(p) else any { p.lat in it.south..it.north && p.lng in it.west..it.east }
