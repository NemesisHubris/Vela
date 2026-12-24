package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Labels and counts against what the publishers' own figures say. */
class SafetyAccuracyTest {
    private val peer = SafetyWorld.peers["US"]!!

    /** A US city whose rates are [times] the national ones. */
    private fun city(people: Long, times: Double, murders: Int?): WorldCity {
        val counts = peer.ratesPer100k.mapValues { (it.value * times * people / 100_000).toInt() }
        return WorldCity("Town", "US", 0.0, 0.0, 1.0, 2025, counts.mapValues { it.value * 100_000.0 / people }, counts, people, homicides = murders)
    }

    private fun label(c: WorldCity) = SafetyClassifier.city(c, peer)!!.label

    @Test fun `a small town is rated by its assaults, robberies and car crime`() {
        assertEquals(CrimeLabel.LOW, label(city(30_000, 0.2, 0)))
        assertEquals(CrimeLabel.MODERATE, label(city(30_000, 1.0, 1)))
        assertEquals(CrimeLabel.HIGH, label(city(30_000, 4.0, 1)))
    }

    @Test fun `one murder more does not move a small town's label`() {
        for (times in listOf(0.2, 1.0, 4.0)) assertEquals(label(city(30_000, times, 0)), label(city(30_000, times, 1)))
    }

    @Test fun `a row with homicides alone reads as a neighborhood table does`() {
        val c = city(500_000, 1.0, 60).let { WorldCity(it.name, it.iso2, 0.0, 0.0, 1.0, 2025, emptyMap(), emptyMap(), it.population, homicides = 60) }
        val expected = SafetyClassifier.homicide.getValue("US") * 5
        assertEquals(Math.sqrt(65 / (expected + 5)), SafetyClassifier.rowFactor(c, peer)!!, 1e-9)
    }

    @Test fun `every US outline belongs to a city or a county of the table`() {
        val t = UsAgencies.table
        val rows = t.agencies.indices.filter { UsAreas.has(it) }
        assertTrue(rows.size > 13_000)
        assertTrue(rows.none { t.agencies[it].kind == 'S' })
        assertTrue(rows.all { UsAreas.outerRings(it).isNotEmpty() })
    }

    @Test fun `a city's edge reads the city and the land around it the county`() {
        assertEquals("Davis", UsAgencies.at(LatLng(38.5640, -121.7050))!!.name)
        val davis = UsAgencies.at(LatLng(38.5449, -121.7405))!!
        assertTrue(davis.rings.any { SafetyCities.inRing(it, 38.5449, -121.7405) })
        assertEquals(UsScope.COUNTY, UsAgencies.at(LatLng(38.6100, -121.7405))!!.scope)
        assertEquals("West Sacramento", UsAgencies.at(LatLng(38.5805, -121.5302))!!.name)
    }

    @Test fun `a city with police but no full year of figures reads its state, never the sheriff`() {
        val t = UsAgencies.table
        val i = t.agencies.indices.first { t.agencies[it].kind == 'X' && t.agencies[it].state == "CA" && UsAreas.outerRings(it).any { r -> SafetyCities.inRing(r, t.agencies[it].lat, t.agencies[it].lng) } }
        val a = t.agencies[i]
        assertEquals(a.name, UsScope.STATE, UsAgencies.at(LatLng(a.lat, a.lng))!!.scope)
    }

    private fun category(code: String?, text: String) = OffenceMapper.map(code, text)?.category

    @Test fun `an offense code decides before the words`() {
        assertEquals(SafetyCategory.WEAPONS, category("520", "Felon/Addict/Possess/Etc Firearm"))
        assertEquals(SafetyCategory.THEFT_PERSON, category("23A", "LARCENY"))
        assertEquals(SafetyCategory.VEHICLE, category("240", "VEHICLE THEFT PERSONAL (HANDS)"))
        assertNull(category("90J", "CRIMINAL TRESPASS MAJOR DIST (VIOLENCE)"))
        assertNull(category("13C", "ASSAULT- FEAR OF BODILY INJURY"))
        assertEquals(SafetyCategory.BIKE_THEFT, category("23H", "Theft of bicycle"))
        assertTrue(OffenceMapper.map("13A", "AGGRAV ASSLT HANDGUN")!!.weapon)
        assertEquals("a row without a code is read by its words", SafetyCategory.ROBBERY, category(" - ", "Robbery"))
    }

    @Test fun `threats, found cars and disputes are not counted`() {
        assertNull(category(null, "ASSAULT INTIMIDATION / STALKING"))
        assertNull(category(null, "STOLEN PROPERTY MOTOR VEHICLE AS STOLEN PROPERTY (RECOVERED ONLY)"))
        assertNull(category(null, "Domestic Dispute 148 - Domestic Dispute (NO Violence)"))
        assertEquals(SafetyCategory.VEHICLE, category(null, "MOTOR VEHICLE THEFT THEFT / RECOVERY - AUTOMOBILE"))
        assertEquals(SafetyCategory.VEHICLE, category(null, "MOTOR VEHICLE THEFT CYCLE, SCOOTER, BIKE WITH VIN"))
        assertEquals(SafetyCategory.VIOLENCE, category(null, "Menacing (simple assault) Simple Assault"))
        assertEquals(SafetyCategory.WEAPONS, category(null, "weapon-flourishing"))
    }

    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))

    @Test fun `a report with several victims counts once, here and in the city's total`() = runBlocking {
        val layer = ArcGisLayer("https://gis.example.org/FeatureServer/0", "day", listOf("words"), reportField = "report", codeField = "code")
        val ms = LocalDate.of(2026, 5, 1).toEpochDay() * 86_400_000L
        fun row(report: String, code: String) = """{"attributes":{"day":$ms,"words":"X","code":"$code","report":"$report"},"geometry":{"x":-121.49,"y":38.58}}"""
        val http = FakeHttp { url ->
            val q = decoded(url)
            when {
                "outStatistics" in q -> ok("""{"features":[{"attributes":{"code":"13A","words":"X","n":70}},{"attributes":{"code":"13B","words":"X","n":30}},{"attributes":{"code":"120","words":"X","n":9}}]}""")
                "code IN ('13A','13B')" in q -> ok("""{"count":80}""")
                "code IN ('120')" in q -> ok("""{"count":8}""")
                else -> ok("""{"features":[${row("1", "13A")},${row("1", "13B")},${row("1", "120")},${row("2", "13B")}]}""")
            }
        }
        val source = ArcGisSource("t", "T", SafetyFetcher(http), layer)
        val d = source.load(SafetyRequest(LatLng(38.58, -121.49), window)) as PointData
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 2, SafetyCategory.ROBBERY to 1), d.records.groupingBy { it.category }.eachCount())
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 80, SafetyCategory.ROBBERY to 8), source.cityTotals(window))
    }

    @Test fun `a kind the city never reports is left out instead of zero`() {
        val here = LatLng(38.58, -121.49)
        val d = PointData("t", listOf(CrimeRecord(38.58, -121.49, SafetyCategory.ROBBERY, window.end.toEpochDay() - 9, null, false)), "p")
        val baseline = CityBaseline.fromTotals("Town", mapOf(SafetyCategory.ROBBERY to 900, SafetyCategory.VIOLENCE to 2_000), 500_000)
        val a = SafetyScorer.scorePoints(d, SafetyRequest(here, window), baseline, null, "", 0)
        assertEquals(mapOf(SafetyCategory.ROBBERY to 1, SafetyCategory.VIOLENCE to 0), a.counts)
    }

    @Test fun `a place in England or Wales has the label of its own district`() {
        val leeds = SafetyClassifier.at(LatLng(53.7997, -1.5492))!!
        assertEquals("Leeds", leeds.areaName)
        val manchester = SafetyClassifier.at(LatLng(53.4794, -2.2453))!!
        assertTrue(manchester.categories.first { it.key == "violence" }.count!! > 10_000)
        assertEquals("the England and Wales average", manchester.refName)
        assertEquals(CrimeLabel.MODERATE, SafetyClassifier.at(LatLng(51.5115, -0.1300))!!.label)
        assertNull(UkDistricts.at(LatLng(55.9533, -3.1883)))
        assertFalse(SafetyClassifier.at(LatLng(55.9533, -3.1883))!!.areaName.isBlank())
    }
}
