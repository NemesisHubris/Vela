package app.vela.core.safety

import app.vela.core.model.LatLngBounds
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/** How the reports of a map square compare with the average square nearby: about half as many or fewer, near it, or twice as many or more. */
enum class ReportStep { FEWER, TYPICAL, MORE }

/** The reports counted in one map square, next to [typical], the average square with any report within [ReportSquares.NEARBY_M]. A kind missing from [counts] is not published here. */
class ReportSquare(val bounds: LatLngBounds, val counts: Map<SafetyCategory, Int>, private val typical: Map<SafetyCategory, Double>) {
    /** The step for [kinds] taken together; null when none of them is published here. A few reports never make a square stand out. */
    fun step(kinds: Set<SafetyCategory>): ReportStep? {
        val known = counts.keys intersect kinds
        if (known.isEmpty()) return null
        val count = known.sumOf { counts.getValue(it) }
        val ratio = (count + SafetyModel.SMOOTH) / (known.sumOf { typical[it] ?: 0.0 } + SafetyModel.SMOOTH)
        return when {
            ratio >= SafetyLevel.HIGHER.minRatio && count >= known.minOf { it.minCount } -> ReportStep.MORE
            ratio <= 1 / SafetyLevel.HIGHER.minRatio -> ReportStep.FEWER
            else -> ReportStep.TYPICAL
        }
    }
}

/** Counts live reports per map square, on the same grid as the baked ones ([CrimeGrid]), so both are drawn and compared alike. */
object ReportSquares {
    const val PER_DEGREE = 200

    fun of(records: List<CrimeRecord>): List<ReportSquare> {
        val bySquare = records.groupBy { floor(it.lat * PER_DEGREE).toInt() to floor(it.lng * PER_DEGREE).toInt() }
        val kinds = records.mapTo(HashSet()) { it.category }
        val n = PER_DEGREE.toDouble()
        val counted = bySquare.map { (at, inside) ->
            val (row, col) = at
            val counts = inside.groupingBy { it.category }.eachCount()
            Counted(LatLngBounds(row / n, col / n, (row + 1) / n, (col + 1) / n), kinds.associateWith { counts[it] ?: 0 }, "")
        }
        return againstNearby(counted, counted)
    }

    /** [shown] as the map draws them, each against the squares of its own police service in [around], which reaches [NEARBY_M] past the view. */
    fun ofBaked(shown: List<CrimeSquare>, around: List<CrimeSquare>): List<ReportSquare> {
        fun counted(s: CrimeSquare) = Counted(s.bounds, s.counts, s.source.id)
        return againstNearby(shown.map(::counted), around.map(::counted))
    }

    private class Counted(val bounds: LatLngBounds, val counts: Map<SafetyCategory, Int>, val source: String) {
        val row = (bounds.south * PER_DEGREE).roundToInt()
        val col = (bounds.west * PER_DEGREE).roundToInt()
    }

    /**
     * A city center has many times the reports of its city's average square, so against that average it is one color from end to end.
     * Against the squares around it, the streets that stand out from their surroundings are the ones that show.
     */
    private fun againstNearby(shown: List<Counted>, around: List<Counted>): List<ReportSquare> {
        val rows = around.groupBy { it.source }.mapValues { (_, own) -> own.groupBy { it.row }.mapValues { (_, row) -> row.associateBy { it.col } } }
        val up = nearbyRows()
        return shown.map { s ->
            val sum = HashMap<SafetyCategory, Int>()
            val squares = HashMap<SafetyCategory, Int>()
            val side = nearbyCols(s.bounds.south)
            for (row in s.row - up..s.row + up) {
                val inRow = rows[s.source]?.get(row) ?: continue
                for (col in s.col - side..s.col + side) inRow[col]?.counts?.forEach { (kind, count) ->
                    sum.merge(kind, count, Int::plus)
                    squares.merge(kind, 1, Int::plus)
                }
            }
            ReportSquare(s.bounds, s.counts, sum.mapValues { (kind, count) -> count.toDouble() / squares.getValue(kind) })
        }
    }

    /** How far around a square its average reaches: a walkable part of a city, not the whole of it. */
    const val NEARBY_M = 3_000.0
    private const val DEGREE_M = 111_320.0

    internal fun nearbyRows(): Int = (NEARBY_M / DEGREE_M * PER_DEGREE).roundToInt()
    internal fun nearbyCols(lat: Double): Int = (NEARBY_M / (DEGREE_M * cos(Math.toRadians(lat)).coerceAtLeast(0.1)) * PER_DEGREE).roundToInt()
}
