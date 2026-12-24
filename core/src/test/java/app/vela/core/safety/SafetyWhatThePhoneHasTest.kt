package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Offline answers, the name a place is compared with, and whose figures and credit a place shows. */
class SafetyWhatThePhoneHasTest {
    private class Counting : SafetyHttp {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? { asked += url; return null }
    }
    private val http = Counting()
    private val day = LocalDate.of(2026, 12, 1)

    private fun repository(store: SafetyStore = MemorySafetyStore()): SafetyRepository {
        val fetcher = SafetyFetcher(http)
        return SafetyRepository(SafetySources.default(fetcher), store = store, world = SafetyWorldSource(fetcher), today = { day })
    }

    private val athens = LatLng(37.9755, 23.7348)
    private val reykjavik = LatLng(64.1466, -21.9426)
    private val vatican = LatLng(41.9029, 12.4534)
    private val mariehamn = LatLng(60.0973, 19.9348)
    private val istanbul = LatLng(41.0082, 28.9784)

    @Test fun `a place never opened before is answered from the bundled tables with no request`() = runBlocking {
        for (p in listOf(athens, reykjavik, istanbul, LatLng(-1.2864, 36.8172), LatLng(48.1374, 11.5755), LatLng(35.6896, 139.7006))) {
            assertNotNull("$p", repository().local(p))
        }
        assertEquals(emptyList<String>(), http.asked)
    }

    @Test fun `what is read offline is not stored as an answer`() = runBlocking {
        val store = object : SafetyStore by MemorySafetyStore() {
            var puts = 0
            override fun put(key: String, atMs: Long, json: String) { puts++ }
        }
        repository(store).local(athens)
        assertEquals(0, store.puts)
    }

    @Test fun `a refused call while nothing may be asked does not pause the host`() = runBlocking {
        val f = SafetyFetcher(http)
        repeat(5) { assertNull(kotlinx.coroutines.withContext(NoRequests) { f.get("https://example.org/a") }) }
        assertEquals(0, http.asked.size)
        f.get("https://example.org/a")
        assertEquals(1, http.asked.size)
    }

    @Test fun `a source read offline still asks once it can`() = runBlocking {
        val saoPaulo = LatLng(-23.5505, -46.6333)
        val tijuana = LatLng(32.5149, -117.0382)
        for ((source, p) in listOf(SaoPauloSource(SafetyFetcher(http)) to saoPaulo, MexicoSource(SafetyFetcher(http), table = null) to tijuana)) {
            http.asked.clear()
            val req = SafetyRequest(p, SafetyWindow(day))
            kotlinx.coroutines.withContext(NoRequests) { source.load(req) }
            assertEquals(0, http.asked.size)
            source.load(req)
            assertTrue(source.id, http.asked.isNotEmpty())
        }
    }

    @Test fun `a region is credited to the source that answered`() = runBlocking {
        for (p in listOf(athens, reykjavik)) {
            val a = repository().local(p)!!
            assertFalse("${a.areaName}: ${a.attribution}", a.attribution.contains("Spa") || a.attribution.contains("Interior"))
        }
    }

    @Test fun `a small state inside another country does not show that country's figures`() {
        for (p in listOf(vatican, LatLng(43.9424, 12.4578))) assertTrue("$p", SafetyProfiles.matching(p).none { it.id.startsWith("eu-") })
        assertTrue(SafetyProfiles.matching(LatLng(41.8986, 12.4769)).any { it.id == "eu-it" })
        assertTrue(SafetyProfiles.matching(mariehamn).any { it.id == "eu-fi" })
        assertTrue(SafetyProfiles.matching(athens).any { it.id == "eu-el" })
    }

    @Test fun `Istanbul reads the country row`() = runBlocking {
        val a = repository().local(istanbul)!!
        assertEquals(SafetyTier.COUNTRY, a.tier)
        assertTrue(SafetyCities::class.java.getResource("/app/vela/core/safety/cw_cities.json")!!.readText().contains("\"c\":\"TR\"").not())
    }

    @Test fun `a place in Northern Ireland is named for it and compared with the forces its rates come from`() {
        val b = UkForceRates.baseline("northern-ireland")!!
        assertEquals("Northern Ireland", b.cityName)
        assertEquals("England and Wales outside London", b.usualFor)
        assertEquals("Northern Ireland", UkForceRates.areaName("northern-ireland"))
        val back = SafetyCodec.decodeBaseline("x", SafetyCodec.encodeBaseline(b))!!
        assertEquals(b.cityName to b.usualFor, back.cityName to back.usualFor)
    }
}
