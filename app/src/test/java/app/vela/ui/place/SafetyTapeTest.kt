package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The holographic tape shows only on the row's worst state, and the title stays at 4.5:1 on every backdrop it can sit on. */
class SafetyTapeTest {
    private fun lum(argb: Int): Double {
        fun ch(v: Int): Double { val c = v / 255.0; return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((argb shr 16) and 0xFF) + 0.7152 * ch((argb shr 8) and 0xFF) + 0.0722 * ch(argb and 0xFF)
    }

    private fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    @Test fun `only a High row has the tape`() {
        for (level in ShownLevel.entries) {
            assertEquals("$level", level == ShownLevel.HIGH, SafetyTape.shows(level, neutral = false))
            assertFalse("$level on a row with no level", SafetyTape.shows(level, neutral = true))
        }
    }

    @Test fun `the title holds 4_5 to 1 on every backdrop of the tape in both themes`() {
        for (dark in listOf(false, true)) {
            val backdrops = SafetyTape.worstCaseBackdrops(dark)
            assertTrue(backdrops.isNotEmpty())
            for (bg in backdrops) {
                assertTrue("high title, dark=$dark, bg=${Integer.toHexString(bg)}", contrast(SafetyTape.titleArgb(dark = dark), bg) >= 4.5)
            }
        }
    }

    @Test fun `the tape row title is the plain row color or a deeper step of it`() {
        // Dark keeps the plain row's colors; light is darker than the plain row's so it still reads on the yellow band.
        assertEquals(SafetyUiLogic.levelTintArgb(ShownLevel.HIGH, true), SafetyTape.titleArgb(dark = true))
        assertTrue(lum(SafetyTape.titleArgb(dark = false)) < lum(SafetyUiLogic.levelTintArgb(ShownLevel.HIGH, false)))
    }

    @Test fun `the band alpha is 18 to 25 percent in light and quieter in dark`() {
        assertTrue(SafetyTape.LIGHT.fill in 0.18f..0.25f)
        assertTrue(SafetyTape.DARK.fill < SafetyTape.LIGHT.fill)
        assertTrue(SafetyTape.DARK.glow < SafetyTape.LIGHT.glow)
        assertTrue(SafetyTape.SHIMMER_MS <= 800)
    }
}
