package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.safety.CrimeClassification
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.Denominator
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyTier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page's caption choice and the per-square-kilometer context line (invented names, no real community). */
class SafetyHoodCaptionTest {
    private fun cls(den: Denominator, tier: SafetyTier) = CrimeClassification(
        areaName = "Testfield Works, Exampleton", cityName = "Exampleton", tier = tier, monthsLabel = "past 12 months",
        label = CrimeLabel.MODERATE, categories = emptyList(), mainKinds = emptyList(), kindsLine = "", standout = null,
        denominator = den, index = 1.0, ratioToNational = null, ratioToWorld = 1.0,
    )

    private fun a(tier: SafetyTier, den: Denominator? = null) = SafetyAssessment(
        center = LatLng(0.5, 0.5), sourceId = "x", attribution = "x", periodLabel = "p", unitPhrase = "in the area",
        cityName = "Exampleton", notices = emptyList(), counts = emptyMap(), busiest = null, exposureAdjusted = false,
        truncated = false, computedAtMs = 0L, tier = tier, areaName = "Testfield Works, Exampleton",
        classification = den?.let { cls(it, tier) },
    )

    @Test fun `only the neighborhood tier takes the community caption`() {
        assertTrue(SafetyUiLogic.usesHoodDisclaimer(a(SafetyTier.NEIGHBOURHOOD)))
        for (t in listOf(SafetyTier.POINT, SafetyTier.CITY, SafetyTier.COUNTRY)) assertFalse(SafetyUiLogic.usesHoodDisclaimer(a(t)))
    }

    @Test fun `the context line shows for a unit scored per square kilometer only`() {
        assertTrue(SafetyUiLogic.perAreaContext(a(SafetyTier.NEIGHBOURHOOD, Denominator.AREA)))
        assertFalse(SafetyUiLogic.perAreaContext(a(SafetyTier.NEIGHBOURHOOD, Denominator.RESIDENTS)))
        assertFalse(SafetyUiLogic.perAreaContext(a(SafetyTier.NEIGHBOURHOOD, Denominator.DAYTIME)))
        assertFalse(SafetyUiLogic.perAreaContext(a(SafetyTier.NEIGHBOURHOOD)))
        assertFalse(SafetyUiLogic.perAreaContext(a(SafetyTier.CITY, Denominator.AREA)))
    }
}
