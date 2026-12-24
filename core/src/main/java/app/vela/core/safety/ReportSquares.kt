package app.vela.core.safety

import app.vela.core.model.LatLngBounds
import kotlin.math.floor

/** How the reports of a map square compare with the average square: about half as many or fewer, near it, or twice as many or more. */
enum class ReportStep { FEWER, TYPICAL, MORE }

/** The reports counted in one map square, next to [typical], the average square with any report. A kind missing from [counts] is not published here. */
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
        val typical = records.groupingBy { it.category }.eachCount().mapValues { it.value.toDouble() / bySquare.size }
        return bySquare.map { (at, inside) ->
            val (row, col) = at
            val counts = inside.groupingBy { it.category }.eachCount()
            val n = PER_DEGREE.toDouble()
            ReportSquare(LatLngBounds(row / n, col / n, (row + 1) / n, (col + 1) / n), typical.keys.associateWith { counts[it] ?: 0 }, typical)
        }
    }
}
