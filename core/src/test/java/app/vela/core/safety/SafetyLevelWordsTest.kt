package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page's heading and caption name the level a table's own tier label names ("district level" reads "District: ..."), never "City". */
class SafetyLevelWordsTest {
    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    /** Without the source of the six Mexican cities, which answers for the whole city ahead of the municipality table. */
    private fun model(p: LatLng, iso: String? = null): SafetyPageModel {
        val a = runBlocking { SafetyRepository(SafetySources.default(SafetyFetcher(Http())) - "mx-sesnsp", world = SafetyWorldSource()).assess(p, iso) } ?: error("no answer at $p")
        return SafetyPageModels.of(a) ?: error("no model at $p")
    }

    private fun check(p: LatLng, word: String, iso: String? = null) {
        val m = model(p, iso)
        assertTrue("${m.heading} at $p", m.heading!!.startsWith("$word: ") || (m.heading == m.area && m.area.contains(word, ignoreCase = true)))
        assertEquals(word.lowercase(), m.scopeWord)
        assertTrue(m.caption!!, m.caption!!.startsWith("These figures cover all of ${m.area}, not this spot."))
    }

    @Test fun `the noun comes from the words before level, and a label without that suffix has none`() {
        assertEquals("district", SafetyPageModels.levelNounOf("district level"))
        assertEquals("council area", SafetyPageModels.levelNounOf("council area level"))
        assertEquals("territorial authority", SafetyPageModels.levelNounOf("territorial authority level"))
        assertEquals("Garda station area", SafetyPageModels.levelNounOf("Garda station area level"))
        assertNull(SafetyPageModels.levelNounOf("neighborhood level, Nov 2025 to Oct 2026"))
        assertNull(SafetyPageModels.levelNounOf("city level"))
        assertNull(SafetyPageModels.levelNounOf("country level"))
        assertNull(SafetyPageModels.levelNounOf(""))
    }

    @Test fun `Malawi and Uganda read district, Kenya county, Tanzania region`() {
        check(LatLng(-13.9626, 33.7741), "District")
        check(LatLng(2.7747, 32.2990), "District")        // Gulu
        check(LatLng(-1.2864, 36.8172), "County")
        check(LatLng(-6.7924, 39.2083), "Region")
    }

    @Test fun `Indian states, Korean and Peruvian districts and Mexico City boroughs are not worded as cities`() {
        check(LatLng(18.9388, 72.8354), "State")
        check(LatLng(37.5665, 126.9780), "District")
        check(LatLng(-12.0464, -77.0428), "District")
        check(LatLng(19.4326, -99.1332), "Borough")
        check(LatLng(20.6597, -103.3496), "Municipality")
    }

    @Test fun `a Singapore police center reads as its neighborhood`() {
        val m = model(LatLng(1.2897, 103.8501))
        assertEquals(FigureScope.NEIGHBOURHOOD, m.scope)
        assertTrue(m.area, "NPC" !in m.area)
    }

    @Test fun `a precinct rated by its city is worded as the city`() {
        val m = model(LatLng(-22.9068, -43.1729))
        assertEquals("City: Rio de Janeiro", m.heading)
    }

    @Test fun `Hong Kong is not compared with itself`() {
        val m = model(LatLng(22.2819, 114.1589))
        assertTrue(m.figures.isNotEmpty())
        assertTrue(m.figures.all { it.comparison == null && it.line != null })
    }

    @Test fun `Zimbabwe keeps its province wording`() = check(LatLng(-17.8292, 31.0522), "Province")

    @Test fun `German districts, Scottish council areas, New Zealand territorial authorities and Finnish municipalities`() {
        check(LatLng(47.9990, 7.8421), "District", "DE")
        check(LatLng(58.2090, -6.3890), "Council area")          // Stornoway: no ward figures
        check(LatLng(-36.8485, 174.7633), "District")
        check(LatLng(60.1699, 24.9384), "Municipality", "FI")
    }

    @Test fun `a ward or neighborhood inside a city reads neighborhood, not city`() {
        for (p in listOf(LatLng(55.86375, -4.25125), LatLng(52.37375, 4.88125), LatLng(52.52125, 13.40625), LatLng(34.66875, 135.50125))) {
            val m = model(p)
            assertEquals("$p", FigureScope.NEIGHBOURHOOD, m.scope)
            assertEquals("$p", "neighborhood", m.scopeWord)
        }
    }

    @Test fun `the United States fallback reads city, county and state`() {
        check(LatLng(38.5449, -121.7405), "City")
        check(LatLng(38.70, -121.95), "County")
        check(LatLng(37.779, -117.632), "State")
    }

    @Test fun `Kampala reads the metropolitan police area`() {
        val m = model(LatLng(0.3136, 32.5811))
        assertEquals("Metro area: Kampala", m.heading)
        assertTrue(m.caption!!, m.caption!!.startsWith("These figures cover all of Kampala, not this spot."))
    }
}
