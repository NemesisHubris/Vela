package app.vela.core.safety

import app.vela.core.model.LatLngBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReportSquaresTest {
    private fun record(lat: Double, lng: Double, kind: SafetyCategory) = CrimeRecord(lat, lng, kind, 20_000)

    private val theft = SafetyCategory.THEFT_PERSON
    private val violence = SafetyCategory.VIOLENCE
    private val bounds = LatLngBounds(38.5, -121.5, 38.505, -121.495)
    private fun square(count: Int, typical: Double) = ReportSquare(bounds, mapOf(violence to count), mapOf(violence to typical))

    @Test fun `half the average is fewer and twice is more`() {
        assertEquals(ReportStep.FEWER, square(5, 20.0).step(setOf(violence)))
        assertEquals(ReportStep.TYPICAL, square(20, 20.0).step(setOf(violence)))
        assertEquals(ReportStep.MORE, square(60, 20.0).step(setOf(violence)))
    }

    @Test fun `one report never stands out and an unpublished kind has no step`() {
        assertEquals(ReportStep.TYPICAL, square(1, 0.1).step(setOf(violence)))
        assertNull(square(60, 20.0).step(setOf(theft)))
    }

    @Test fun `live reports are counted on the grid of the baked squares`() {
        val reports = List(6) { record(38.5012, -121.4988, violence) } + record(38.5012, -121.4938, theft)
        val squares = ReportSquares.of(reports).sortedBy { it.bounds.west }
        assertEquals(listOf(-121.5, -121.495), squares.map { it.bounds.west })
        assertEquals("a kind reported next door is a zero here", mapOf(violence to 6, theft to 0), squares[0].counts)
    }

    @Test fun `a square is compared with the squares near it, not with the whole city`() {
        val quiet = (0 until 20).map { record(38.5012, -121.4988 + it * 0.005 + 0.2, violence) }
        val busy = (0 until 5).flatMap { i -> List(40) { record(38.5012, -121.4988 + i * 0.005, violence) } }
        val steps = ReportSquares.of(quiet + busy).associate { it.bounds.west to it.step(setOf(violence)) }
        assertEquals("a busy center is typical of itself", setOf(ReportStep.TYPICAL), steps.values.toSet())
        val one = ReportSquares.of(busy + List(200) { record(38.5062, -121.4888, violence) })
        assertEquals(1, one.count { it.step(setOf(violence)) == ReportStep.MORE })
    }
}
