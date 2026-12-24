package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The bundled neighborhood tables read through [FineKinds]. Expected figures are the source's own, looked up by unit code. */
class FineKindsTest {
    private fun assess(lat: Double, lng: Double) = runBlocking {
        SafetyRepository(
            SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 2) },
        ).assess(LatLng(lat, lng))
    }

    /** A place, its unit's code, residents, and counts in the order violence, robbery, vehicle, person, bike (null = not counted). */
    private class Place(val lat: Double, val lng: Double, val code: String, val residents: Int, vararg val counts: Int?)

    private val order = listOf(
        SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON, SafetyCategory.BIKE_THEFT,
    )

    private fun check(table: FineKinds, places: List<Place>) {
        for (p in places) {
            val row = FineTables.load(table.resource).unitAt(p.lat, p.lng)!!
            assertEquals(p.code, row.key)
            assertEquals(p.code, p.residents, row.residents)
            val a = assess(p.lat, p.lng)!!
            assertEquals(table.id, a.sourceId)
            assertEquals(row.name, a.areaName)
            assertEquals(table.levelLabel, a.tierLabel)
            assertNotNull(p.code, a.classification)
            val d = table.at(p.lat, p.lng)!!
            assertEquals(p.code, p.counts.toList(), order.map { d.counts[it] })
        }
    }

    /** The units cover the area whole: each kind's sum is within [share] of the published total, never above it. */
    private fun checkSums(table: FineKinds, units: Int, share: Double) {
        val t = FineTables.load(table.resource)
        assertEquals(units, t.units.size)
        for ((kind, total) in t.ref) {
            val sum = t.units.sumOf { it.counts[kind] ?: 0 }
            assertTrue("$kind: $sum of $total", sum <= total && sum >= total * share)
        }
        val residents = t.units.sumOf { it.residents.toLong() }
        assertTrue("residents $residents of ${t.refResidents}", residents in (t.refResidents * 0.99).toLong()..(t.refResidents * 1.01).toLong())
        assertTrue(t.units.all { u -> u.name.all { it.code < 592 } })
    }

    @Test fun `places in the Netherlands read their own neighborhood`() = check(
        FineKinds.NETHERLANDS,
        listOf(
            Place(52.37375, 4.88125, "BU0363AB07", 2975, 18, 0, 15, 11, 40),
            Place(51.91875, 4.48875, "BU05990110", 18865, 269, 26, 300, 70, 412),
            Place(53.21875, 6.56625, "BU00140000", 4680, 119, 15, 8, 11, 329),
            Place(50.85125, 5.69125, "BU09350000", 2335, 95, 6, 16, 100, 174),
        ),
    )

    @Test fun `the Dutch neighborhoods add up to the national total`() = checkSums(FineKinds.NETHERLANDS, 7384, 0.98)

    @Test fun `a point in Belgium or far out at sea is in no Dutch neighborhood`() {
        assertNull(FineKinds.NETHERLANDS.at(51.05, 3.73))
        assertNull(FineKinds.NETHERLANDS.at(53.0, 3.9))
    }

    @Test fun `places in Scotland read their own ward`() = check(
        FineKinds.SCOTLAND,
        listOf(
            Place(55.86375, -4.25125, "S13002976", 34926, 3031, 96, 141, null, 204),
            Place(55.95375, -3.18875, "S13002929", 32104, 1683, 77, 154, null, 272),
            Place(57.14875, -2.09375, "S13002842", 19588, 618, 36, 62, null, 92),
            Place(55.07125, -3.60625, "S13002888", 13335, 332, 5, 17, null, 16),
        ),
    )

    @Test fun `the Scottish wards add up to the national total and the Western Isles read their council`() {
        checkSums(FineKinds.SCOTLAND, 342, 0.98)
        val stornoway = LatLng(58.2090, -6.3890)
        assertNull(FineKinds.SCOTLAND.at(stornoway.lat, stornoway.lng))
        assertEquals("council area level", assess(stornoway.lat, stornoway.lng)!!.tierLabel)
    }

    @Test fun `places in Berlin read their own neighborhood`() = check(
        FineKinds.BERLIN,
        listOf(
            Place(52.52125, 13.40625, "011003", 62365, 1980, 217, 573, null, 790),
            Place(52.49875, 13.41875, "021001", 40958, 995, 150, 565, null, 309),
            Place(52.50625, 13.30375, "043006", 50863, 760, 79, 530, null, 419),
            Place(52.45625, 13.57375, "095019", 12498, 213, 14, 70, null, 132),
        ),
    )

    // The atlas counts up to seven percent of a kind for the city or a borough and no neighborhood.
    @Test fun `the Berlin neighborhoods add up to the city and Potsdam reads its district`() {
        checkSums(FineKinds.BERLIN, 143, 0.93)
        assertNull(FineKinds.BERLIN.at(52.4000, 13.0500))
        assertEquals("district level", assess(52.4000, 13.0500)!!.tierLabel)
    }

    @Test fun `places in Osaka read the thefts of their own neighborhood`() = check(
        FineKinds.OSAKA,
        listOf(
            Place(34.66875, 135.50125, "27128-524", 6905, null, null, 107, null, 603),
            Place(34.70375, 135.49625, "27127-485", 3129, null, null, 41, null, 382),
            Place(34.64625, 135.51375, "27119-258", 14082, null, null, 12, null, 150),
            Place(34.81625, 135.56875, "27211-1882", 15759, null, null, 10, null, 62),
        ),
    )

    @Test fun `the Osaka neighborhoods add up to the prefecture and Kobe is in none`() {
        checkSums(FineKinds.OSAKA, 1330, 0.99)
        assertNull(FineKinds.OSAKA.at(34.6900, 135.1900))
    }
}
