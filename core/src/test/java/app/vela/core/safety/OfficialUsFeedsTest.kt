package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class OfficialUsFeedsTest {
    private val fetcher = SafetyFetcher(FakeHttp { null })

    @Test fun `every town of the table has its feed and every feed its town`() {
        val ids = OfficialUsFeeds.profiles.map { it.id }
        assertEquals(ids, OfficialUsFeeds.sources(fetcher).map { it.id })
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(ids.toSet(), OfficialUsFeeds.configured)
        assertTrue(OfficialUsFeeds.profiles.all { it.residents > 50_000 })
    }

    @Test fun `an official feed answers before crimemapping and before a neighbor's box`() {
        assertEquals("oakland-ca", SafetyProfiles.at(LatLng(37.8044, -122.2712))?.id)
        assertEquals("fort-worth-tx", SafetyProfiles.at(LatLng(32.7555, -97.3308))?.id)
        assertEquals("crimemapping", SafetyProfiles.matching(LatLng(37.8044, -122.2712))[1].sourceId)
    }

    @Test fun `a layer with a date and no time is read`() = runBlocking {
        val http = FakeHttp { ok("""{"features":[{"attributes":{"DAY":"2026-11-02","WHAT":"Robbery, Firearm"},"geometry":{"x":-101.7400,"y":40.0450}}]}""") }
        val source = ArcGisSource("t", "T", SafetyFetcher(http), ArcGisLayer("https://gis.example.org/0", "DAY", listOf("WHAT")))
        val data = (source.loadResult(SafetyRequest(LatLng(40.0450, -101.7400), SafetyWindow(LocalDate.of(2026, 11, 29)))) as SafetyResult.Data).value as PointData
        assertEquals(LocalDate.of(2026, 11, 2).toEpochDay(), data.records.single().epochDay)
    }
}
