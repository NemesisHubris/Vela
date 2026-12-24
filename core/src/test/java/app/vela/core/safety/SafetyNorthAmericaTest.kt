package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * North America sources: each saved real reply (core/src/test/resources/safety/na_*.json, trimmed
 * only to stay small) parses to the expected counts and categories, a malformed
 * reply gives no data without throwing, and the profile box holds a known point of the city but not
 * a point ~200 km away. Expected numbers were read off the live replies on 2026-11-30.
 *
 * The Nashville, Baltimore and Tampa layers also publish the victim or the officer of a report, and
 * the Memphis one its street address. Their replies here hold only the fields the parser reads, with the day and the point rounded.
 * The other replies listed in the test of the saved fields are cut down the same way.
 *
 * ArcGIS fakes answer only the first page: a real second page holds different rows, never the same
 * reply again.
 */
class SafetyNorthAmericaTest {
    private fun res(name: String): String =
        (javaClass.getResourceAsStream("/safety/$name") ?: error("missing fixture $name")).readBytes().decodeToString()

    private fun req(lat: Double, lng: Double, end: LocalDate = LocalDate.of(2026, 11, 30)) =
        SafetyRequest(LatLng(lat, lng), SafetyWindow(end))

    private fun socrata(id: String, t: SocrataTable) = SocrataSource(id, "Test", SafetyFetcher(FakeHttp { ok(res("na_$id.json")) }), listOf(t))

    private fun firstPage(fixture: String): FakeHttp = FakeHttp { url ->
        if (decoded(url).contains("resultOffset=0")) ok(res(fixture)) else ok("""{"features":[]}""")
    }

    private fun arcgis(id: String, layer: ArcGisLayer, fixture: String = "na_$id.json") =
        ArcGisSource(id, "Test", SafetyFetcher(firstPage(fixture)), layer)

    private fun counts(d: PointData): Map<SafetyCategory, Int> =
        d.records.groupingBy { it.category }.eachCount()

    // ---------- Socrata point sources ----------

    @Test fun `lapd parses nibrs rows with numeric coordinates`() = runBlocking {
        val d = socrata("lapd", NorthAmericaTables.lapd()).load(req(34.0522, -118.2437)) as PointData
        assertEquals(90, d.records.size)
        assertEquals(47, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(31, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(6, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(4, counts(d)[SafetyCategory.THEFT_PERSON])
        assertTrue(d.records.all { it.lat in 34.0..34.2 && it.lng in -118.5..-118.1 })
    }

    @Test fun `dallas parses the point column with its own time column`() = runBlocking {
        val d = socrata("dallas", NorthAmericaTables.dallas()).load(req(32.7767, -96.7970)) as PointData
        assertEquals(31, d.records.size)
        assertEquals(13, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(17, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(1, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `kcmo counts reports, not the row of each person in one`() = runBlocking {
        val d = socrata("kcmo", NorthAmericaTables.kcmo()).load(req(39.0997, -94.5786)) as PointData
        assertEquals(34, d.records.size) // of 246 rows
        assertEquals(2, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(14, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `cincinnati parses numeric coordinates`() = runBlocking {
        val d = socrata("cincy", NorthAmericaTables.cincinnati()).load(req(39.1031, -84.5120)) as PointData
        assertEquals(99, d.records.size)
        assertEquals(90, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(7, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `baton rouge parses the point column`() = runBlocking {
        val d = socrata("brla", NorthAmericaTables.batonRouge()).load(req(30.4515, -91.1871)) as PointData
        assertEquals(54, d.records.size)
        assertEquals(24, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(25, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(3, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
    }

    // ---------- ArcGIS point sources ----------

    @Test fun `ottawa parses ytd offences with hhmm hours`() = runBlocking {
        val d = arcgis("ottawa", NorthAmericaLayers.ottawa()).load(req(45.4215, -75.6972)) as PointData
        assertEquals(15, d.records.size)
        assertEquals(11, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(3, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(1, counts(d)[SafetyCategory.VEHICLE])
        assertTrue(d.records.all { it.hour == null || it.hour in 0..23 })
    }

    @Test fun `york parses string dates with clock hours`() = runBlocking {
        val d = arcgis("york", NorthAmericaLayers.york()).load(req(43.8561, -79.3370)) as PointData
        assertEquals(17, d.records.size)
        assertEquals(10, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(5, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `windsor parses plain categories`() = runBlocking {
        val d = arcgis("windsor", NorthAmericaLayers.windsor()).load(req(42.3149, -83.0364)) as PointData
        assertEquals(17, d.records.size)
        assertEquals(14, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(1, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `minneapolis parses abbreviated offence codes`() = runBlocking {
        val d = arcgis("mpls", NorthAmericaLayers.minneapolis()).load(req(44.9778, -93.2650)) as PointData
        assertEquals(60, d.records.size)
        assertEquals(41, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(11, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(4, counts(d)[SafetyCategory.BIKE_THEFT])
        assertEquals(3, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(1, counts(d)[SafetyCategory.THEFT_PERSON])
    }

    @Test fun `detroit parses rms categories`() = runBlocking {
        val d = arcgis("detroit", NorthAmericaLayers.detroit()).load(req(42.3314, -83.0458)) as PointData
        assertEquals(24, d.records.size)
        assertEquals(17, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(4, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(1, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `charlotte parses nibrs codes`() = runBlocking {
        val d = arcgis("charlotte", NorthAmericaLayers.charlotte()).load(req(35.2271, -80.8431)) as PointData
        assertEquals(11, d.records.size)
        assertEquals(6, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(5, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `las vegas parses nibrs offences`() = runBlocking {
        val d = arcgis("lvmpd", NorthAmericaLayers.lasVegas()).load(req(36.1699, -115.1398)) as PointData
        assertEquals(13, d.records.size)
        assertEquals(9, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `halton parses the third-party crime map`() = runBlocking {
        val d = arcgis("halton", NorthAmericaLayers.halton()).load(req(43.4474, -79.6838)) as PointData
        assertEquals(22, d.records.size)
        assertEquals(19, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.BIKE_THEFT])
        assertEquals(1, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `philadelphia parses part 1 and 2 incidents`() = runBlocking {
        val d = PhiladelphiaSource(SafetyFetcher(FakeHttp { ok(res("na_philly.json")) })).load(req(39.9526, -75.1652)) as PointData
        assertEquals(56, d.records.size)
        assertEquals(40, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(10, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(4, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
    }

    @Test fun `sacramento excludes hidden domestic-violence rows`() = runBlocking {
        val d = arcgis("sac", NorthAmericaLayers.sacramento()).load(req(38.5816, -121.4943)) as PointData
        assertEquals(29, d.records.size)
        assertEquals(14, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(9, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(3, counts(d)[SafetyCategory.WEAPONS])
        // The server-side filter drops rows without locations from both the local and city queries.
        assertTrue(NorthAmericaLayers.sacramento().extraWhere!!.contains("DOMESTIC VIOLENCE"))
    }

    @Test fun `columbus parses general subjects`() = runBlocking {
        val d = arcgis("columbus", NorthAmericaLayers.columbus()).load(req(39.9612, -83.0007)) as PointData
        assertEquals(12, d.records.size)
        assertEquals(9, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(3, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `omaha parses nibrs categories`() = runBlocking {
        val d = arcgis("omaha", NorthAmericaLayers.omaha()).load(req(41.2565, -95.9345)) as PointData
        assertEquals(31, d.records.size)
        assertEquals(29, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `nashville parses the metro incidents view`() = runBlocking {
        val d = arcgis("nashville", NorthAmericaLayers.nashville()).load(req(36.1627, -86.7816)) as PointData
        assertEquals(13, d.records.size)
        assertEquals(11, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `tampa parses the 365-day layer`() = runBlocking {
        val d = arcgis("tampa", NorthAmericaLayers.tampa()).load(req(27.9506, -82.4572)) as PointData
        assertEquals(11, d.records.size)
        assertEquals(6, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(5, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `raleigh parses reported hours`() = runBlocking {
        val d = arcgis("raleigh", NorthAmericaLayers.raleigh()).load(req(35.7796, -78.6382)) as PointData
        assertEquals(13, d.records.size)
        assertEquals(7, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.THEFT_PERSON])
    }

    @Test fun `cleveland parses the live p1rms layer`() = runBlocking {
        val d = arcgis("cleveland", NorthAmericaLayers.cleveland()).load(req(41.4993, -81.6944)) as PointData
        assertEquals(9, d.records.size)
        assertEquals(7, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(1, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(1, counts(d)[SafetyCategory.WEAPONS])
    }

    @Test fun `memphis parses ucr categories`() = runBlocking {
        val d = arcgis("memphis", NorthAmericaLayers.memphis()).load(req(35.1495, -90.0490)) as PointData
        assertEquals(13, d.records.size)
        assertEquals(10, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(3, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `baltimore parses nibrs group a`() = runBlocking {
        val d = arcgis("baltimore", NorthAmericaLayers.baltimore()).load(req(39.2904, -76.6122)) as PointData
        assertEquals(30, d.records.size)
        assertEquals(17, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(9, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(4, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `the saved replies of layers that describe people or addresses hold only what the parser reads`() {
        val layers = mapOf(
            "nashville" to NorthAmericaLayers.nashville(), "baltimore" to NorthAmericaLayers.baltimore(), "tampa" to NorthAmericaLayers.tampa(),
            "memphis" to NorthAmericaLayers.memphis(), "raleigh" to NorthAmericaLayers.raleigh(), "mpls" to NorthAmericaLayers.minneapolis(),
            "cleveland" to NorthAmericaLayers.cleveland(), "omaha" to NorthAmericaLayers.omaha(), "windsor" to NorthAmericaLayers.windsor(),
            "charlotte" to NorthAmericaLayers.charlotte(), "dc25" to NorthAmericaLayers.dc2025(), "dc26" to NorthAmericaLayers.dc2026(),
            "columbus" to NorthAmericaLayers.columbus(), "detroit" to NorthAmericaLayers.detroit(), "halton" to NorthAmericaLayers.halton(),
            "lvmpd" to NorthAmericaLayers.lasVegas(), "sac" to NorthAmericaLayers.sacramento(), "ottawa" to NorthAmericaLayers.ottawa(),
            "york" to NorthAmericaLayers.york(),
        )
        for ((id, layer) in layers) {
            val features = parseObject(res("na_$id.json"))!!["features"] as JsonArray
            val held = features.flatMap { ((it as JsonObject)["attributes"] as JsonObject).keys }.toSet()
            assertEquals(id, (layer.labelFields + layer.dateField + listOfNotNull(layer.hourField)).toSet(), held)
        }
    }

    @Test fun `the other saved police replies hold no address or street field`() {
        for (name in listOf("na_dallas.json", "na_kcmo.json", "uk_covent_garden_2026-09.json")) {
            assertTrue(name, !Regex("(address|street)\"\\s*:").containsMatchIn(res(name)))
        }
    }

    // ---------- Multi-year ArcGIS ----------

    @Test fun `dc merges the 2025 and 2026 layers`() = runBlocking {
        val src = MultiArcGisSource(
            "dc", "Test", SafetyFetcher(FakeHttp { url ->
                val q = decoded(url)
                if (!q.contains("resultOffset=0")) ok("""{"features":[]}""")
                else if (q.contains("/FeatureServer/7/")) ok(res("na_dc25.json")) else ok(res("na_dc26.json"))
            }),
            listOf(NorthAmericaLayers.dc2025(), NorthAmericaLayers.dc2026()), LocalDate.of(2025, 1, 1),
        )
        val d = src.load(req(38.9072, -77.0369)) as PointData
        assertEquals(20 + 32, d.records.size)
        assertEquals(16 + 28, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(3 + 4, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(1, counts(d)[SafetyCategory.VIOLENCE])
    }

    @Test fun `dc totals merge both layers and read the uppercase count`() = runBlocking {
        val src = MultiArcGisSource(
            "dc", "Test", SafetyFetcher(FakeHttp { ok("""{"features":[{"attributes":{"OFFENSE":"ROBBERY","N":12}}]}""") }),
            listOf(NorthAmericaLayers.dc2025(), NorthAmericaLayers.dc2026()),
        )
        val t = src.cityTotals(SafetyWindow(LocalDate.of(2026, 11, 30)))!!
        assertEquals(24, t[SafetyCategory.ROBBERY])
    }

    @Test fun `a failed second layer is no data, never a half year`() = runBlocking {
        val src = MultiArcGisSource(
            "dc", "Test", SafetyFetcher(FakeHttp { url ->
                val q = decoded(url)
                if (!q.contains("resultOffset=0")) ok("""{"features":[]}""")
                else if (q.contains("/FeatureServer/7/")) ok(res("na_dc25.json")) else null
            }),
            listOf(NorthAmericaLayers.dc2025(), NorthAmericaLayers.dc2026()),
        )
        assertNull(src.load(req(38.9072, -77.0369)))
    }

    // ---------- Boston ----------

    @Test fun `boston parses the ckan sql rows with text coordinates`() = runBlocking {
        val d = BostonSource(SafetyFetcher(FakeHttp { ok(res("na_boston.json")) })).load(req(42.3601, -71.0589)) as PointData
        assertEquals(34, d.records.size)
        assertEquals(21, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(7, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(1, counts(d)[SafetyCategory.BIKE_THEFT])
        assertEquals(1, counts(d)[SafetyCategory.THEFT_PERSON])
    }

    @Test fun `boston totals skip rows without coordinates`() = runBlocking {
        val t = BostonSource(SafetyFetcher(FakeHttp { ok(res("na_boston_totals.json")) }))
            .cityTotals(SafetyWindow(LocalDate.of(2026, 11, 30)))!!
        assertEquals(4109, t[SafetyCategory.VIOLENCE])
        assertEquals(2695, t[SafetyCategory.VEHICLE])
        assertEquals(568, t[SafetyCategory.ROBBERY])
        assertEquals(421, t[SafetyCategory.BIKE_THEFT])
    }

    // ---------- Malformed replies ----------

    @Test fun `malformed replies give no data without throwing`() = runBlocking {
        val bad = FakeHttp { ok("""{"features":"oops"}""") }
        assertNull(ArcGisSource("t", "T", SafetyFetcher(bad), NorthAmericaLayers.ottawa()).load(req(45.4215, -75.6972)))
        val badSoc = FakeHttp { ok("""{"not":"an array"}""") }
        assertNull(SocrataSource("t", "T", SafetyFetcher(badSoc), listOf(NorthAmericaTables.lapd())).load(req(34.0522, -118.2437)))
        assertNull(BostonSource(SafetyFetcher(badSoc)).load(req(42.3601, -71.0589)))
        val down = FakeHttp { null }
        assertNull(ArcGisSource("t", "T", SafetyFetcher(down), NorthAmericaLayers.ottawa()).load(req(45.4215, -75.6972)))
    }

    // ---------- Coverage boxes ----------

    @Test fun `profile boxes hold their city but not a point 200 km away`() {
        val cities = mapOf(
            "lapd" to LatLng(34.0522, -118.2437),
            "dallas" to LatLng(32.7767, -96.7970),
            "kcmo" to LatLng(39.0997, -94.5786),
            "cincinnati" to LatLng(39.1031, -84.5120),
            "baton-rouge" to LatLng(30.4515, -91.1871),
            "ottawa" to LatLng(45.4215, -75.6972),
            "york" to LatLng(43.8561, -79.3370),
            "halton" to LatLng(43.4474, -79.6838),
            "windsor" to LatLng(42.3149, -83.0364),
            "detroit" to LatLng(42.3314, -83.0458),
            "minneapolis" to LatLng(44.9778, -93.2650),
            "charlotte" to LatLng(35.2271, -80.8431),
            "las-vegas" to LatLng(36.1699, -115.1398),
            "philadelphia" to LatLng(39.9526, -75.1652),
            "sacramento" to LatLng(38.5816, -121.4943),
            "columbus" to LatLng(39.9612, -83.0007),
            "omaha" to LatLng(41.2565, -95.9345),
            "nashville-mnpd" to LatLng(36.1627, -86.7816),
            "tampa" to LatLng(27.9506, -82.4572),
            "raleigh" to LatLng(35.7796, -78.6382),
            "cleveland" to LatLng(41.4993, -81.6944),
            "memphis" to LatLng(35.1495, -90.0490),
            "baltimore" to LatLng(39.2904, -76.6122),
            "dc" to LatLng(38.9072, -77.0369),
            "boston" to LatLng(42.3601, -71.0589),
        )
        val sources = SafetySources.default(SafetyFetcher(FakeHttp { null }))
        for ((id, p) in cities) {
            val profile = SafetyProfiles.at(p)
            assertEquals(id, profile?.id)
            assertTrue(id, profile!!.sourceId in sources)
            assertTrue(id, SafetyProfiles.at(LatLng(p.lat + 2.0, p.lng))?.id != profile?.id)
        }
    }
}
