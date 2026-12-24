package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SpotCrimeTest {
    private val view = SafetyRequest(LatLng(38.5450, -121.7400), SafetyWindow(LocalDate.of(2026, 11, 29)), 2_000)

    /** The site with a new key on each page load; [crimes] answers the pin request. */
    private class Site(val crimes: () -> String?) : SafetyHttp {
        val asked = ArrayList<String>()
        val keys = ArrayList<String?>()
        var loads = 0
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            asked += url
            return when {
                url == SpotCrimeSource.PAGE -> ok("""<div data-api-key="k${++loads}"></div><script src="https://x.cloudfront.net/a.js"></script>""")
                url.endsWith("a.js") -> ok("""h={"Spotcrime-API-Test":k}""")
                else -> crimes().also { keys += headers["Spotcrime-API-Test"] }?.let(::ok)
            }
        }
    }

    private fun pins(n: Int, type: String = "Assault") =
        """{"crimes":[${List(n) { """{"type":"$type","date":"11/20/2026 09:15 PM","lat":38.545,"lon":-121.74}""" }.joinToString(",")}]}"""

    @Test fun `a view shows the pins and says when the list is cut`() = runBlocking {
        val few = (SpotCrimeSource(SafetyFetcher(Site { pins(3) })).loadResult(view) as SafetyResult.Data).value as PointData
        assertEquals(3, few.records.size)
        assertEquals(21, few.records[0].hour)
        assertEquals(LocalDate.of(2026, 11, 20).toEpochDay(), few.records[0].epochDay)
        assertFalse(few.truncated)
        val full = (SpotCrimeSource(SafetyFetcher(Site { pins(50) })).loadResult(view) as SafetyResult.Data).value as PointData
        assertTrue(full.truncated)
    }

    @Test fun `the key is read again for each view`() = runBlocking {
        val site = Site { pins(1) }
        val source = SpotCrimeSource(SafetyFetcher(site))
        repeat(2) { source.loadResult(view) }
        assertEquals(listOf("k1", "k2"), site.keys)
    }

    @Test fun `a place is never asked for`() = runBlocking {
        val site = Site { pins(5) }
        assertEquals(SafetyResult.Empty, SpotCrimeSource(SafetyFetcher(site)).loadResult(SafetyRequest(view.center, view.window)))
        assertTrue(site.asked.isEmpty())
    }

    @Test fun `a refusal stops all requests for an hour`() = runBlocking {
        var now = 0L
        val site = Site { null }
        val source = SpotCrimeSource(SafetyFetcher(site)) { now }
        assertEquals(SafetyResult.Failed, source.loadResult(view))
        val sent = site.asked.size
        now = SpotCrimeSource.REFUSED_WAIT_MS - 1
        assertEquals(SafetyResult.Failed, source.loadResult(view))
        assertEquals(sent, site.asked.size)
        now = SpotCrimeSource.REFUSED_WAIT_MS
        source.loadResult(view)
        assertTrue(site.asked.size > sent)
    }

    @Test fun `every city is a gap no other source covers`() {
        val cities = SpotCrimeSource.profiles
        assertTrue(cities.isNotEmpty())
        for (c in cities) {
            val b = c.boxes.maxBy { (it.north - it.south) * (it.east - it.west) }
            assertEquals(c.id, SafetyProfiles.at(LatLng((b.north + b.south) / 2, (b.east + b.west) / 2))?.id)
        }
    }
}
