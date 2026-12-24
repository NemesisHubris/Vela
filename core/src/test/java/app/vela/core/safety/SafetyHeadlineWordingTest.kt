package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The level is the classifier's; what stands out for the city is said in words, never as a second level. */
class SafetyHeadlineWordingTest {
    private fun assessment(area: String, counts: Map<SafetyCategory, Int>, notices: List<SafetyNotice>) = SafetyAssessment(
        LatLng(1.28, 103.85), "x", "src", "", "near this spot", area, notices, counts, null, false, false, 0L, SafetyTier.POINT, area, null, emptyMap(),
        SafetyTier.POINT.label, SafetyClassifier.country("GB", "United Kingdom", 2021)!!, null,
    )

    private fun notice(cat: SafetyCategory, level: SafetyLevel, n: Int) = SafetyNotice(cat, level, n, 1.0, 3.0, 0, null, "", "", "")

    private val high = listOf(notice(SafetyCategory.VEHICLE, SafetyLevel.HIGHER, 40), notice(SafetyCategory.ROBBERY, SafetyLevel.VERY_HIGH, 9))
    private val counts = mapOf(SafetyCategory.VEHICLE to 40, SafetyCategory.ROBBERY to 9)

    @Test fun `a spot that stands out keeps the level of the place, and its rows say what stands out`() {
        val m = SafetyPageModels.of(assessment("Singapore", counts, high))!!
        assertEquals(CrimeLabel.LOW, m.level)
        assertTrue(m.figures.all { it.level == null })
        assertEquals("9 reports in the past 12 months, well above the usual number for Singapore", m.figures.first { it.category == SafetyCategory.ROBBERY }.line)
        assertEquals("40 reports in the past 12 months, above the usual number for Singapore", m.figures.first { it.category == SafetyCategory.VEHICLE }.line)
    }

    @Test fun `a reference that is not a city is not named`() {
        val m = SafetyPageModels.of(assessment("the Norwegian national rate", counts, high))!!
        assertTrue(m.figures.all { it.line!!.endsWith("above the usual number") })
    }

    @Test fun `a quiet spot keeps its level and says there are few reports`() {
        val m = SafetyPageModels.of(assessment("Singapore", mapOf(SafetyCategory.VEHICLE to 4), emptyList()))!!
        assertEquals(null, m.figures.single().line)
        assertNotEquals(CrimeLabel.HIGH, m.level)
        assertEquals("few reports of any kind", m.kinds)
    }
}
