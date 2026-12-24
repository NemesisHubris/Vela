package app.vela.ui.place

import app.vela.core.safety.SafetyTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A country or city figure says what it is; local tiers keep the kinds phrase. */
class SafetyFigureLineTest {
    @Test fun `country and city levels read as figures, local tiers as kinds`() {
        assertEquals("figure for the whole country", SafetyUiLogic.figureLine(SafetyTier.COUNTRY, ShownLevel.LOW))
        assertEquals("figure for the whole country", SafetyUiLogic.figureLine(SafetyTier.COUNTRY, ShownLevel.HIGH))
        assertEquals("figure for the whole city", SafetyUiLogic.figureLine(SafetyTier.CITY, ShownLevel.MODERATE))
        assertNull(SafetyUiLogic.figureLine(SafetyTier.CITY, ShownLevel.HIGH, hasKinds = true))
        assertEquals("figure for the whole country", SafetyUiLogic.figureLine(SafetyTier.COUNTRY, ShownLevel.HIGH, hasKinds = true))
        assertNull(SafetyUiLogic.figureLine(SafetyTier.POINT, ShownLevel.LOW))
        assertNull(SafetyUiLogic.figureLine(SafetyTier.NEIGHBOURHOOD, ShownLevel.HIGH))
        assertNull(SafetyUiLogic.figureLine(null, ShownLevel.LOW))
        assertNull(SafetyUiLogic.figureLine(SafetyTier.COUNTRY, null))
    }

    @Test fun `the second line of a country row has no kinds phrase`() {
        val v = SafetyView(ShownLevel.LOW, "Testland", emptyList(), "", classified = true, kinds = "few reports of any kind", tier = SafetyTier.COUNTRY)
        assertEquals("Testland · figure for the whole country", SafetyUiLogic.secondLine(v))
    }
}
