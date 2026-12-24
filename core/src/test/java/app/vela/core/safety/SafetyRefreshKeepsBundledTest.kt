package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The monthly refresh replaces the bundled table, but a bundled country the feed omits (the hand-added Taiwan row) must survive it. */
class SafetyRefreshKeepsBundledTest {
    private val taiwan = LatLng(23.5, 121.0)
    private val now = 1_800_000_000_000L

    /** A feed with 60 countries, none of them TW; "AD" carries a rate that differs from the bundled one. */
    private fun feed(): String {
        val rows = (0 until 60).map { i ->
            val code = if (i == 0) "AD" else "Z" + ('A' + i / 26) + ('A' + i % 26)
            """{"country_code":"$code","country_name":"Fake $i","latest_year":2022,"homicide_rate_per_100k":${1.0 + i},"population":1000000,"by_type":[]}"""
        }
        return """{"version":2,"countries":[${rows.joinToString(",")}]}"""
    }

    private fun source(): SafetyWorldSource {
        val http = FakeHttp { SafetyReply(200, feed()) }
        return SafetyWorldSource(SafetyFetcher(http), clock = { now })
    }

    @Test fun `bundled table has a Taiwan row`() {
        assertNotNull(SafetyWorld.countries()["TW"])
    }

    @Test fun `Taiwan still answers after a refresh whose feed omits it`() = runBlocking {
        val s = source()
        s.refreshIfStale()
        assertNotNull(s.assess(taiwan, now, "TW"))
    }

    @Test fun `refreshed rows replace bundled ones`() = runBlocking {
        val s = source()
        s.refreshIfStale()
        val ad = s.assess(LatLng(42.5, 1.52), now, "AD")
        assertEquals("Fake 0", ad?.cityName)
    }

    @Test fun `a feed with fewer than 50 countries changes nothing`() = runBlocking {
        val http = FakeHttp { SafetyReply(200, """{"version":2,"countries":[{"country_code":"AD","country_name":"Fake","latest_year":2022,"homicide_rate_per_100k":9.0,"population":1000000,"by_type":[]}]}""") }
        val s = SafetyWorldSource(SafetyFetcher(http), clock = { now })
        s.refreshIfStale()
        assertNotNull(s.assess(taiwan, now, "TW"))
    }

    @Test fun `a new launch takes the stored table and asks again after a month`() = runBlocking {
        var asked = 0
        var time = now
        val store = MemorySafetyStore()
        fun launch() = SafetyWorldSource(SafetyFetcher(FakeHttp { asked++; SafetyReply(200, feed()) }), clock = { time })
        launch().refreshIfStale(store)
        val second = launch()
        second.refreshIfStale(store)
        assertEquals(1, asked)
        assertEquals("Fake 0", second.assess(LatLng(42.5, 1.52), now, "AD")?.cityName)
        time += SafetyWorldSource.MONTH_MS
        second.refreshIfStale(store)
        assertEquals(2, asked)
    }

    @Test fun `a failed refresh is tried again after half an hour`() = runBlocking {
        var asked = 0
        var time = now
        val s = SafetyWorldSource(SafetyFetcher(FakeHttp { asked++; if (asked == 1) null else SafetyReply(200, feed()) }), clock = { time })
        s.refreshIfStale()
        s.refreshIfStale()
        assertEquals(1, asked)
        time += SafetyWorldSource.RETRY_MS
        s.refreshIfStale()
        assertEquals("Fake 0", s.assess(LatLng(42.5, 1.52), now, "AD")?.cityName)
    }
}
