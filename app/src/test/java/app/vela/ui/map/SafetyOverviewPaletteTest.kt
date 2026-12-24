package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.OverviewItem
import app.vela.core.safety.SafetyUsLocal
import app.vela.core.safety.OverviewTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** The layer's one color ramp, how light its fills are and which swatches the legend names. */
class SafetyOverviewPaletteTest {
    private val town = SafetyUsLocal.at(LatLng(38.5449, -121.7405))!!.item

    private fun rgb(hex: String) = doubleArrayOf(
        hex.substring(1, 3).toInt(16) / 255.0, hex.substring(3, 5).toInt(16) / 255.0, hex.substring(5, 7).toInt(16) / 255.0,
    )

    private fun lin(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    /** Relative luminance of a color seen through a color-vision matrix (Machado 2009, severity 1) applied to linear RGB. */
    private fun luminance(c: DoubleArray, m: Array<DoubleArray>?): Double {
        val l = c.map(::lin)
        val v = if (m == null) l else m.map { row -> (row[0] * l[0] + row[1] * l[1] + row[2] * l[2]).coerceIn(0.0, 1.0) }
        return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2]
    }

    private val deuteranopia = arrayOf(doubleArrayOf(0.367322, 0.860646, -0.227968), doubleArrayOf(0.280085, 0.672501, 0.047413), doubleArrayOf(-0.011820, 0.042940, 0.968881))
    private val protanopia = arrayOf(doubleArrayOf(0.152286, 1.052583, -0.204868), doubleArrayOf(0.114503, 0.786281, 0.099216), doubleArrayOf(-0.003882, -0.048116, 1.051998))

    @Test fun `the ramp separates by lightness for normal vision, deuteranopia and protanopia`() {
        val low = rgb(SafetyLayerLogic.fill(CrimeLabel.LOW, dark = false))
        val mod = rgb(SafetyLayerLogic.fill(CrimeLabel.MODERATE, dark = false))
        val high = rgb(SafetyLayerLogic.fill(CrimeLabel.HIGH, dark = false))
        for (m in listOf(null, deuteranopia, protanopia)) {
            val l = luminance(low, m); val o = luminance(mod, m); val h = luminance(high, m)
            assertTrue("low lighter than moderate", l - o > 0.12)
            assertTrue("moderate lighter than high", o - h > 0.08)
        }
    }

    @Test fun `the top color stands out from the dark legend card`() {
        val card = luminance(rgb("#393939"), null)
        assertTrue((luminance(rgb(SafetyLayerLogic.fill(CrimeLabel.HIGH, dark = true)), null) + 0.05) / (card + 0.05) > 4)
    }

    @Test fun `fills are light and grow with the level`() {
        assertTrue(SafetyLayerLogic.overviewOpacity(CrimeLabel.LOW) < SafetyLayerLogic.overviewOpacity(CrimeLabel.MODERATE))
        assertTrue(SafetyLayerLogic.overviewOpacity(CrimeLabel.MODERATE) < SafetyLayerLogic.overviewOpacity(CrimeLabel.HIGH))
        assertTrue(SafetyLayerLogic.overviewOpacity(CrimeLabel.HIGH) <= 0.35)
        assertTrue(SafetyLayerLogic.NO_DATA_OPACITY < SafetyLayerLogic.overviewOpacity(CrimeLabel.LOW))
        assertTrue(SafetyLayerLogic.MUNI_FADE_FACTOR < 1.0 && SafetyLayerLogic.MUNI_FADE_ZOOM in 6.0..8.0)
    }

    @Test fun `the legend has gray only for a regional view with land that has no figure of its own`() {
        val levels = listOf(SafetyLayerLogic.LegendEntry.LOW, SafetyLayerLogic.LegendEntry.MODERATE, SafetyLayerLogic.LegendEntry.HIGH)
        fun view(tier: OverviewTier, vararg backdrop: OverviewItem) = SafetyMapState(answered = true, overview = SafetyOverviewShown(tier, listOf(town), backdrop.toList()))
        assertEquals(levels + SafetyLayerLogic.LegendEntry.ZOOM_IN, SafetyLayerLogic.legendEntries(view(OverviewTier.CITY, town), SafetyChip.ALL))
        assertEquals(levels, SafetyLayerLogic.legendEntries(view(OverviewTier.CITY), SafetyChip.ALL))
        assertEquals(levels, SafetyLayerLogic.legendEntries(view(OverviewTier.COUNTRY, town), SafetyChip.ALL))
        assertEquals("a blank map names no colors", emptyList<Any>(), SafetyLayerLogic.legendEntries(SafetyMapState(answered = true), SafetyChip.ALL))
    }
}
