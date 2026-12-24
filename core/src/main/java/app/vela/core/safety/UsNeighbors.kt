package app.vela.core.safety

import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/**
 * The US cities around the ones with a neighborhood table, each in its Census outline with the level its place sheet shows, so the
 * shading of a map does not stop at the limits of the big city.
 */
object UsNeighbors {
    /** A city keeps its object, so a view that shows the same cities uploads nothing. */
    private val shapes = ConcurrentHashMap<Int, Optional<HoodShape>>()

    /** The cities of the view that none of [hoods] lies in. No request, but outlines are decoded: call it off the main thread. */
    fun beside(hoods: List<HoodShape>, south: Double, west: Double, north: Double, east: Double): List<HoodShape> {
        val rows = UsAreas.rowsIn(south, west, north, east)
        if (rows.isEmpty()) return emptyList()
        val inside = hoods.map { hood -> pointInside(hood.polygons.map { it.first() }) }
        return rows.mapNotNull { row -> shapes.getOrPut(row) { Optional.ofNullable(shapeOf(row)) }.orElse(null) }.filter { city ->
            val middle = pointInside(city.polygons.map { it.first() })
            inside.none { city.holds(it.lat, it.lng) } && hoods.none { it.holds(middle.lat, middle.lng) }
        }
    }

    private fun shapeOf(row: Int): HoodShape? {
        if (!UsAgencies.table.agencies[row].isCity) return null
        val rings = UsAreas.outerRings(row).ifEmpty { return null }
        // A city without figures of its own reads the state: that says nothing about the city.
        val us = SafetyUsLocal.at(pointInside(rings))?.takeIf { it.scope == UsScope.CITY } ?: return null
        return HoodShape(us.name, us.label, us.item.byCategory.filterKeys { it in us.chipCategories }, us.year, rings.map { listOf(it) }, boundsOf(rings))
    }
}
