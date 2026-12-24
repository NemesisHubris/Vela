package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * The baseline of a feed that has no city-wide total: its own reports in the 3 km square around the place's 2 km grid cell, put through
 * the exposure model. The notice then reads against "the surrounding area".
 */
internal object SurroundingArea {
    const val CELL = 0.02
    const val HALF = 0.0135

    fun cellOf(center: LatLng): LatLng = LatLng((floor(center.lat / CELL) + 0.5) * CELL, (floor(center.lng / CELL) + 0.5) * CELL)

    /** Shared by every place of one cell. */
    fun key(center: LatLng): String = cellOf(center).let { "%.3f:%.3f".format(java.util.Locale.ROOT, it.lat, it.lng) }

    /** Half the square's width in degrees of longitude. */
    fun halfLng(cell: LatLng): Double = HALF / cos(Math.toRadians(cell.lat))

    /**
     * [counts] are the reports in the square around [cell] over [months]. A square with none still has a baseline, the lowest one: a missing
     * baseline would count as a failure of the feed and hold back the whole town. The circle around the place lies inside the square, so
     * its own answer is "no data" either way.
     */
    suspend fun baseline(cell: LatLng, counts: Map<SafetyCategory, Int>, tracked: Set<SafetyCategory>, months: Int, exposure: ExposureSource?): CityBaseline {
        // The square holds about as much as a circle of this radius: the exposure model's expected count is taken for that circle.
        val radius = (HALF * 2 * 110_574.0 / sqrt(PI)).toInt()
        val units = if (counts.isEmpty()) null else exposure?.at(cell.lat, cell.lng, radius)?.units
        return CityBaseline("the surrounding area", tracked.associateWith { c ->
            ((counts[c] ?: 0) / SafetyModel.expected(c, 1.0, units, months, radius)).coerceIn(0.05, 20.0)
        })
    }
}
