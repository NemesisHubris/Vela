package app.vela.core.safety

import app.vela.core.data.OverpassEndpoints
import app.vela.core.model.LatLng
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.time.LocalDate

/** A place does not wait for a slow service where the phone has the figures, or where the reply only fine-tunes them. */
class SafetySpeedTest {
    private val mexicoCity = LatLng(19.419, -99.162)
    private fun req(p: LatLng, day: LocalDate) = SafetyRequest(p, SafetyWindow(day))

    @Test fun `a mexican city answers from the bundled sums with no request`() = runBlocking {
        val http = FakeHttp { null }
        val d = MexicoSource(SafetyFetcher(http)).load(req(mexicoCity, LocalDate.of(2026, 12, 24))) as AreaData
        assertEquals(0, http.urls.size)
        // What the published file gives for the same months.
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 10_651, SafetyCategory.ROBBERY to 13_550, SafetyCategory.VEHICLE to 13_139), d.counts)
        assertEquals("Jan 2026 to Nov 2026", d.period)
        assertEquals(67_946 / MexicoSource.MX_POP * 1000.0, d.referencePer1000.getValue(SafetyCategory.ROBBERY), 1e-9)
    }

    @Test fun `every mexican city is in the table`() {
        for (c in MexicoSource.CITIES) assertEquals(c.name, c.residents, BundledCounts.MEXICO.find(c.codes.first().trimStart('0'))?.residents)
    }

    @Test fun `once the bundled sums are old the published file is asked, and they answer when it is down`() = runBlocking {
        val http = FakeHttp { null }
        val d = MexicoSource(SafetyFetcher(http)).load(req(mexicoCity, LocalDate.of(2027, 3, 1))) as AreaData
        assertTrue(http.urls.contains(MexicoSource.HISTORICO))
        assertEquals("Jan 2026 to Nov 2026", d.period)
    }

    @Test fun `the three tables of a colombian city are asked side by side`() = runBlocking {
        val all = CompletableDeferred<Unit>()
        var asked = 0
        val http = SafetyHttp { _, _, _ -> if (++asked == 3) all.complete(Unit); all.await(); SafetyReply(200, "[]") }
        withTimeout(5_000) { ColombiaSource(SafetyFetcher(http)).loadResult(req(LatLng(4.6, -74.075), LocalDate.of(2026, 12, 24))) }
        assertEquals(3, asked)
    }

    @Test fun `the police force and the newest month are asked side by side`() = runBlocking {
        val both = CompletableDeferred<Unit>()
        val asked = java.util.concurrent.atomic.AtomicInteger(0)
        val http = SafetyHttp { url, _, _ ->
            if (asked.incrementAndGet() == 2) both.complete(Unit)
            both.await()
            SafetyReply(200, if (url.contains("crime-last-updated")) """{"date":"2026-10-01"}""" else """{"force":"northern-ireland"}""")
        }
        val source = UkPoliceSource(SafetyFetcher(http))
        val day = LocalDate.of(2026, 12, 24)
        assertTrue(withTimeout(5_000) { source.localBaseline(LatLng(54.5973, -5.9301), SafetyWindow(day), null) } != null)
        source.newestPublished(day)
        assertEquals("the newest month is kept", 2, asked.get())
    }

    @Test fun `a world table that does not arrive leaves the bundled one after two seconds`() = runBlocking {
        var asked = 0
        val world = SafetyWorldSource(SafetyFetcher(SafetyHttp { _, _, _ -> asked++; awaitCancellation() }))
        withTimeout(SafetyWorldSource.WAIT_MS * 3) { world.refreshIfStale() }
        world.refreshIfStale() // not asked again for the next place
        assertEquals(1, asked)
        assertTrue(world.assess(LatLng(48.2082, 16.3738), 0L) != null)
    }

    @Test fun `an area does not wait for a slow overpass`() = runBlocking {
        OverpassEndpoints.resetCooldown()
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { silent ->
            val http = OkHttpClient.Builder().addInterceptor { it.proceed(it.request().newBuilder().url("http://127.0.0.1:${silent.localPort}/").build()) }.build()
            val t = System.nanoTime()
            assertNull(OverpassExposure(http).at(48.0, 2.0, SafetyModel.AREA_RADIUS_M))
            assertTrue((System.nanoTime() - t) / 1_000_000 < OverpassExposure.AREA_WAIT_MS * 2)
        }
    }
}
