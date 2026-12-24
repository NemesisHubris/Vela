package app.vela.core.safety

import app.vela.core.model.LatLng
import java.nio.ByteBuffer

/** True when [outline] (south, west, north, east) touches the view. A view across the antimeridian has west greater than east. */
internal fun boxMeetsView(outline: DoubleArray, south: Double, west: Double, north: Double, east: Double): Boolean =
    outline[0] <= north && outline[2] >= south &&
        if (west <= east) outline[1] <= east && outline[3] >= west else outline[1] <= east || outline[3] >= west

/** A point inside the largest of [rings]: the middle of the widest stretch the ring covers at half its height. */
internal fun pointInside(rings: List<DoubleArray>): LatLng {
    val ring = rings.maxBy { val b = boundsOf(listOf(it)); (b[2] - b[0]) * (b[3] - b[1]) }
    val bounds = boundsOf(listOf(ring))
    val lat = (bounds[0] + bounds[2]) / 2
    val corners = ring.size / 2
    val crossings = (0 until corners).mapNotNull { i ->
        val next = (i + 1) % corners
        val (lat1, lng1) = ring[2 * i] to ring[2 * i + 1]
        val (lat2, lng2) = ring[2 * next] to ring[2 * next + 1]
        if ((lat1 > lat) == (lat2 > lat)) null else lng1 + (lat - lat1) / (lat2 - lat1) * (lng2 - lng1)
    }.sorted()
    val widest = crossings.chunked(2).filter { it.size == 2 }.maxByOrNull { it[1] - it[0] }
    return LatLng(lat, widest?.average() ?: ((bounds[1] + bounds[3]) / 2))
}

/**
 * One bundled area as the map shades it, read the way its place sheet reads it. Null when it has no level: too few residents for
 * a rate, or a country the classifier has no figures for.
 */
internal fun shapeOf(data: AreaData, rings: List<DoubleArray>, box: DoubleArray): HoodShape? {
    val reading = SafetyScorer.areaClassification(data, pointInside(rings)) ?: return null
    return HoodShape(data.areaName, reading.label, reading.labelsByCategory(), data.period, HoodCity.polygonsOf(rings), box)
}

/** Reads the packed rings of `us_outlines.bin` and `land_shapes.bin` from byte [at]: zigzag numbers in 7-bit groups, low group first. */
internal class PackedSteps(private val data: ByteBuffer, private var at: Int) {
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

    /** A ring as flat lat, lng pairs: its number of points, then the steps from point to point in [unit] degrees. */
    fun ring(unit: Double): DoubleArray {
        var y = 0
        var x = 0
        val ring = DoubleArray(2 * next())
        for (i in ring.indices step 2) {
            y += next(); x += next()
            ring[i] = y * unit; ring[i + 1] = x * unit
        }
        return ring
    }
}
