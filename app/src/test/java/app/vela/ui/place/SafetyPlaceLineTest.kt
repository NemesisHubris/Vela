package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** The safety page's place line (fixtures: Sacramento). */
class SafetyPlaceLineTest {
    @Test fun `the place line joins name and city once`() {
        assertEquals("Capitol Mall · Sacramento", SafetyUiLogic.placeLine("Capitol Mall", "Sacramento"))
        assertEquals("Sacramento", SafetyUiLogic.placeLine("Sacramento", "Sacramento"))
        assertEquals("Sacramento", SafetyUiLogic.placeLine("  ", "Sacramento"))
        assertEquals("", SafetyUiLogic.placeLine("", ""))
    }
}
