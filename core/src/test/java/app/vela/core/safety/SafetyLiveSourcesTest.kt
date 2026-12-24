package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** What the live sources ask for, and what they make of a cut list, a missing part, an empty reply and a failed one. */
class SafetyLiveSourcesTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val center = LatLng(37.7793, -122.4193)
    private val place = SafetyRequest(center, window)
    private val view = SafetyRequest(center, window, 12_000)

    private fun value(r: SafetyResult<SafetyData>) = (r as SafetyResult.Data).value as PointData
    private fun after(url: String, key: String) = decoded(url).substringAfter("$key=").substringBefore('&')

    // Socrata

    private fun table(id: String, point: Boolean = false) =
        SocrataTable("d.example.org", id, "day", "latitude", "longitude", "spot", listOf("what"), pointCoords = point)

    private fun row(day: String) = """{"day":"${day}T00:00:00.000","what":"ROBBERY","latitude":"37.7793","longitude":"-122.4193"}"""

    @Test fun `the map asks for one year and a place for two`() = runBlocking {
        val http = FakeHttp { ok("[${row("2026-03-04")}]") }
        val source = SocrataSource("t", "T", SafetyFetcher(http), listOf(table("aaaa-1111")))
        assertFalse(value(source.loadResult(view)).priorYearCovered)
        assertTrue(decoded(http.urls.last()).contains("day >= '2025-11-29T00:00:00'"))
        assertTrue(value(source.loadResult(place)).priorYearCovered)
        assertTrue(decoded(http.urls.last()).contains("day >= '2024-11-29T00:00:00'"))
    }

    @Test fun `a table with its coordinates in the point column is asked for that column only`() = runBlocking {
        val http = FakeHttp { ok("""[{"day":"2026-03-04 00:00:00.0000000","what":"ROBBERY","spot":{"latitude":"32.7767","longitude":"-96.797"}}]""") }
        val data = value(SocrataSource("t", "T", SafetyFetcher(http), listOf(table("aaaa-1111", point = true))).loadResult(place))
        assertEquals("day,spot,what", after(http.urls.single(), "\$select"))
        assertEquals(32.7767, data.records.single().lat, 1e-9)
    }

    @Test fun `a report with a row per person counts once`() = runBlocking {
        fun person(report: String, what: String) = """{"day":"2026-03-04T00:00:00.000","what":"$what","latitude":"39.0997","longitude":"-94.5786","report":"$report"}"""
        val http = FakeHttp { ok(listOf(person("A1", "ROBBERY"), person("A1", "ROBBERY"), person("A1", "Assault"), person("B2", "ROBBERY")).joinToString(",", "[", "]")) }
        val source = SocrataSource("t", "T", SafetyFetcher(http), listOf(SocrataTable("d.example.org", "aaaa-1111", "day", "latitude", "longitude", "spot", listOf("what"), reportField = "report")))
        assertEquals(mapOf(SafetyCategory.ROBBERY to 2, SafetyCategory.VIOLENCE to 1), value(source.loadResult(place)).records.groupingBy { it.category }.eachCount())
        source.cityTotals(window)
        assertTrue(decoded(http.urls.last()).contains("count(distinct report) as n"))
    }

    @Test fun `a cut newest table leaves no hole before the older one`() = runBlocking {
        val cut = (0 until SocrataSource.LIMIT).joinToString(",", "[", "]") { row(if (it < 10) "2026-08-20" else "2026-08-08") }
        val http = FakeHttp { url -> if (url.contains("new-table")) ok(cut) else ok("[${row("2026-08-08")},${row("2025-12-30")}]") }
        val data = value(SocrataSource("t", "T", SafetyFetcher(http), listOf(table("old-table"), table("new-table"))).loadResult(view))
        assertTrue(http.urls[0].contains("new-table"))
        assertTrue(decoded(http.urls[1]).contains("day >= '2026-08-08T00:00:00'"))
        assertTrue(data.truncated)
        assertEquals(LocalDate.of(2026, 8, 8).toEpochDay(), data.records.minOf { it.epochDay })
    }

    @Test fun `no row is empty and no reply is a failure`() = runBlocking {
        fun socrata(body: String?) = SocrataSource("t", "T", SafetyFetcher(FakeHttp { body?.let(::ok) }), listOf(table("aaaa-1111")))
        assertEquals(SafetyResult.Empty, socrata("[]").loadResult(place))
        assertEquals(SafetyResult.Failed, socrata(null).loadResult(place))
        assertEquals(SafetyResult.Failed, socrata("""{"error":true,"message":"No such column"}""").loadResult(place))
        fun arcgis(body: String?) = ArcGisSource("t", "T", SafetyFetcher(FakeHttp { body?.let(::ok) }), layer())
        assertEquals(SafetyResult.Empty, arcgis("""{"features":[]}""").loadResult(place))
        assertEquals(SafetyResult.Failed, arcgis("""{"error":{"code":400}}""").loadResult(place))
        fun philadelphia(body: String?) = PhiladelphiaSource(SafetyFetcher(FakeHttp { body?.let(::ok) }))
        assertEquals(SafetyResult.Empty, philadelphia("""{"rows":[]}""").loadResult(place))
        assertEquals(SafetyResult.Failed, philadelphia("""{"error":["no"]}""").loadResult(place))
        assertEquals(SafetyResult.Failed, NetherlandsSource(SafetyFetcher(FakeHttp { null })).loadResult(place))
        assertEquals(SafetyResult.Empty, NetherlandsSource(SafetyFetcher(FakeHttp { ok("""{"response":{"docs":[]}}""") })).loadResult(place))
    }

    // ArcGIS

    private fun layer(pageSize: Int? = null, year: Int? = null) =
        ArcGisLayer("https://gis.example.org/MPD/FeatureServer/${year ?: 0}", "DAY", listOf("WHAT"), pageSize = pageSize, year = year)

    private fun page(more: Boolean, rows: Int = 1, day: LocalDate = LocalDate.of(2026, 5, 1)) = ok(
        (0 until rows).joinToString(",", """{"features":[""", """],"exceededTransferLimit":$more}""") {
            """{"attributes":{"DAY":${day.toEpochDay() * 86_400_000L},"WHAT":"Robbery"},"geometry":{"x":-122.4193,"y":37.7793}}"""
        },
    )

    @Test fun `a server that drops rows after its limit is paged by the limit`() = runBlocking {
        val http = FakeHttp { url -> page(more = after(url, "resultOffset") == "0", rows = 3) }
        val data = value(ArcGisSource("t", "T", SafetyFetcher(http), layer(pageSize = 2_500)).loadResult(view))
        assertEquals("2500", after(http.urls[0], "resultRecordCount"))
        assertTrue(http.urls.any { after(it, "resultOffset") == "2500" })
        assertEquals(6, data.records.size)
        assertFalse(data.truncated)
    }

    @Test fun `the records stop at the first page that failed`() = runBlocking {
        val http = FakeHttp { url -> if (after(url, "resultOffset") == "2") null else page(more = true) }
        val data = value(ArcGisSource("t", "T", SafetyFetcher(http), layer()).loadResult(view))
        assertEquals(2, data.records.size)
        assertTrue(data.truncated)
    }

    private val list = """{"layers":[{"id":8,"name":"Crime Incidents - 2027"},{"id":41,"name":"Crime Incidents - 2026"},{"id":3,"name":"Homicides"}]}"""

    private fun yearly(end: LocalDate, list: String?): Pair<FakeHttp, SafetyResult<SafetyData>> {
        val http = FakeHttp { url -> if (url.contains("/query")) page(false) else list?.let(::ok) }
        val source = MultiArcGisSource("dc", "T", SafetyFetcher(http), listOf(layer(year = 2025), layer(year = 2026)), LocalDate.of(2025, 1, 1))
        return http to runBlocking { source.loadResult(SafetyRequest(center, SafetyWindow(end), 12_000)) }
    }

    @Test fun `a new year's layer is found by its name`() {
        val (known, _) = yearly(LocalDate.of(2026, 11, 29), list)
        assertEquals(listOf("2026", "2025"), known.urls.map { it.substringAfter("FeatureServer/").substringBefore('/') })
        val (http, result) = yearly(LocalDate.of(2027, 2, 10), list)
        assertEquals("https://gis.example.org/MPD/FeatureServer?f=json", http.urls[0])
        assertEquals(listOf("8", "2026"), http.urls.drop(1).map { it.substringAfter("FeatureServer/").substringBefore('/') })
        assertEquals(12, value(result).monthsCovered)
    }

    @Test fun `a year without a layer yet covers fewer months, and a failed list is a failure`() {
        val (_, result) = yearly(LocalDate.of(2027, 2, 10), """{"layers":[]}""")
        assertEquals(10, value(result).monthsCovered)
        assertTrue(value(result).partial)
        assertEquals(SafetyResult.Failed, yearly(LocalDate.of(2027, 2, 10), null).second)
    }
}
