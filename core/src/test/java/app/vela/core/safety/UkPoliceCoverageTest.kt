package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The months a force did not send, and the squares that cover a map view. */
class UkPoliceCoverageTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private fun value(r: SafetyResult<SafetyData>) = (r as SafetyResult.Data).value as PointData

    private val london = LatLng(51.5, -0.12)

    private fun crimes(n: Int, url: String) = ok(
        (0 until n).joinToString(",", "[", "]") { """{"category":"robbery","location":{"latitude":"51.5","longitude":"-0.12"},"month":"${url.substringAfter("date=")}"}""" },
    )

    private fun police(force: SafetyReply?, count: (String) -> Int) = FakeHttp { url ->
        when {
            url.contains("last-updated") -> ok("""{"date":"2026-10-01"}""")
            url.contains("locate-neighbourhood") -> force
            else -> count(url).let { if (it < 0) null else crimes(it, url) }
        }
    }

    private fun load(http: FakeHttp, radiusM: Int = SAFETY_RADIUS_M) =
        runBlocking { UkPoliceSource(SafetyFetcher(http), retryFirstMs = 0, retrySecondMs = 0).loadResult(SafetyRequest(london, window, radiusM)) }

    @Test fun `a month the force did not send is left out though a few stray records fall in it`() {
        val data = value(load(police(null) { if (it.endsWith("2026-10")) 1 else 200 }))
        assertEquals(11, data.monthsCovered)
        assertEquals("Nov 2025 to Sep 2026", data.periodLabel)
        assertEquals(2_200, data.records.size)
        // A place with a handful a month: one with none is a quiet month.
        assertEquals(12, value(load(police(null) { if (it.endsWith("2026-10")) 0 else 6 })).monthsCovered)
    }

    @Test fun `a force that sends nothing has no baseline`() = runBlocking {
        assertNull(UkForceRates.baseline("greater-manchester"))
        val http = police(ok("""{"force":"greater-manchester","neighbourhood":"x"}""")) { 1 }
        assertEquals(SafetyResult.Empty, load(http, 12_000))
    }

    @Test fun `the map covers its whole view with squares the api answers`() {
        val met = ok("""{"force":"metropolitan","neighbourhood":"x"}""")
        val http = police(met) { 30 }
        val wide = value(load(http, 12_000))
        val tiles = http.urls.filter { it.contains("poly=") }.drop(12)
        assertEquals(36, tiles.size)
        assertEquals(36, tiles.distinct().size)
        val corners = tiles.flatMap { it.substringAfter("poly=").substringBefore('&').split(':') }.map { it.split(',').map(String::toDouble) }
        assertEquals(51.5 + 12_000 / 110_574.0, corners.maxOf { it[0] }, 1e-4)
        assertEquals(51.5 - 12_000 / 110_574.0, corners.minOf { it[0] }, 1e-4)
        assertEquals(1, wide.monthsCovered)
        assertTrue(wide.partial)
        assertEquals("Oct 2026 to Oct 2026", wide.periodLabel)
        assertEquals(12, value(load(police(met) { 30 }, 1_500)).monthsCovered)
    }

    @Test fun `the map leaves out a missing month and one with a square missing`() {
        val met = ok("""{"force":"metropolitan","neighbourhood":"x"}""")
        val gap = value(load(police(met) { if (it.endsWith("2026-10")) 1 else 200 }, 12_000))
        assertEquals("Sep 2026 to Sep 2026", gap.periodLabel)
        val october = java.util.concurrent.atomic.AtomicInteger()
        // The first request for October is the place's own square, the second a square of the map.
        val failing = value(load(police(met) { url -> if (url.endsWith("2026-10") && october.incrementAndGet() == 2) -1 else 200 }, 4_000))
        assertFalse(failing.records.any { it.epochDay >= LocalDate.of(2026, 10, 1).toEpochDay() })
        assertEquals(SafetyResult.Empty, load(police(SafetyReply(404, null)) { 30 }, 12_000))
        assertEquals(SafetyResult.Failed, load(police(null) { 30 }, 12_000))
    }
}
