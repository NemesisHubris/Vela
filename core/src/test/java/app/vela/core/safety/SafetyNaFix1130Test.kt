package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Review fixes: one test per fixed point. */
class SafetyNaFix1130Test {
    private fun req(lat: Double, lng: Double, end: LocalDate = LocalDate.of(2026, 11, 30)) =
        SafetyRequest(LatLng(lat, lng), SafetyWindow(end))

    @Test fun `p1 unauthorized use without a vehicle is not vehicle crime`() {
        assertNull(OffenceMapper.map("Unauthorized use of credit card"))
        assertNull(OffenceMapper.map("Unauthorized use of computer"))
        assertEquals(SafetyCategory.VEHICLE, OffenceMapper.map("Unauthorized use of motor vehicle")!!.category)
    }

    @Test fun `p2 parseHour reads strings before numbers and hhmm divides by 100`() {
        assertNull(parseHour(JsonPrimitive("0000")))
        assertEquals(0, parseHour(JsonPrimitive("0015")))
        assertEquals(0, parseHour(JsonPrimitive("0045")))
        assertEquals(22, parseHour(JsonPrimitive("22:28")))
        assertEquals(0, parseHour(JsonPrimitive(15), hhmm = true))
        assertEquals(15, parseHour(JsonPrimitive(15)))
        assertNull(parseHour(JsonPrimitive(0), hhmm = true))
        assertEquals(13, parseHour(JsonPrimitive(1310), hhmm = true))
        assertNull(parseHour(JsonPrimitive("0000"), hhmm = true))
    }

    @Test fun `p3 boston sql keeps end-day rows and casts nothing`() {
        val src = BostonSource(SafetyFetcher(FakeHttp { ok("{}") }))
        val q = src.sql(req(42.3601, -71.0589, LocalDate.of(2026, 4, 30)))
        assertTrue(q, q.contains("\"OCCURRED_ON_DATE\" < '2026-05-01'"))
        assertTrue(q, q.contains("\"Lat\" >= '42.35"))
        // The portal answers 403 to a question with NULLIF. The text of a negative longitude sorts the other way round.
        assertFalse(q, q.contains("NULLIF"))
        assertTrue(q, q.contains("\"Long\" >= '-71.055") && q.contains("\"Long\" <= '-71.062"))
    }

    @Test fun `p6 tampa never covers the prior year and dc prior depends on 2025`() = runBlocking {
        val ms = LocalDate.of(2026, 5, 1).toEpochDay() * 86_400_000L
        val feat = """{"features":[{"attributes":{"occurfrdate":$ms,"nibrscode":"13A","nibrsdesc":"Aggravated Assault","reporthour":9},"geometry":{"x":-82.45,"y":27.95}}],"exceededTransferLimit":false}"""
        val tampa = ArcGisSource("tampa", "T", SafetyFetcher(FakeHttp { ok(feat) }), NorthAmericaLayers.tampa())
            .load(req(27.9506, -82.4572)) as PointData
        assertEquals(false, tampa.priorYearCovered)
        val dcFeat = """{"features":[{"attributes":{"REPORT_DAT":$ms,"OFFENSE":"ASSAULT"},"geometry":{"x":-77.03,"y":38.90}}],"exceededTransferLimit":false}"""
        val dc = MultiArcGisSource(
            "dc", "T", SafetyFetcher(FakeHttp { ok(dcFeat) }),
            listOf(NorthAmericaLayers.dc2025(), NorthAmericaLayers.dc2026()), LocalDate.of(2025, 1, 1),
        ).load(req(38.9072, -77.0369)) as PointData
        assertEquals(false, dc.priorYearCovered) // priorStart 2024-11-30 is before 2025-01-01
    }

    @Test fun `p7 west windsor resolves to windsor not detroit`() {
        assertEquals("windsor", SafetyProfiles.at(LatLng(42.304, -83.066))!!.id)
        assertEquals("windsor", SafetyProfiles.at(LatLng(42.3149, -83.0364))!!.id)
        assertEquals("detroit", SafetyProfiles.at(LatLng(42.3314, -83.0458))!!.id)
    }
}
