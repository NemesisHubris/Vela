package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyRepository.LayerData
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Failed, empty and partial answers, for the map layer and the place sheet. Synthetic points on the Sacramento and Toronto boxes. */
class SafetyLayerDataTest {
    private val today = LocalDate.of(2026, 11, 29)
    private val yearStart = today.minusMonths(12).toEpochDay()
    private val downtown = LatLng(38.5800, -121.4900)

    private class FakeSource(override val id: String, val answer: (SafetyRequest) -> SafetyResult<SafetyData>) : SafetySource {
        var asked = 0
        override val attribution = "test"
        override suspend fun loadResult(req: SafetyRequest): SafetyResult<SafetyData> { asked++; return answer(req) }
        override suspend fun load(req: SafetyRequest): SafetyData? = (loadResult(req) as? SafetyResult.Data)?.value
        override suspend fun cityTotals(window: SafetyWindow) = mapOf(SafetyCategory.ROBBERY to 1_000)
    }

    private fun robbery(at: LatLng, daysAgo: Long = 10) = CrimeRecord(at.lat, at.lng, SafetyCategory.ROBBERY, today.toEpochDay() - daysAgo)

    private fun points(vararg records: CrimeRecord, truncated: Boolean = false, months: Int = 12) =
        SafetyResult.Data(PointData("test", records.toList(), "p", monthsCovered = months, truncated = truncated))

    private fun repo(vararg sources: FakeSource) = SafetyRepository(sources.associateBy { it.id }, clock = { 1_000_000_000L }, today = { today })

    /** A view of about 2 by 2 km around [c]. */
    private suspend fun SafetyRepository.view(c: LatLng, half: Double = 0.01) = layerData(c.lat - half, c.lng - half, c.lat + half, c.lng + half)

    private fun SafetyResult<LayerData>.points() = (this as SafetyResult.Data).value as LayerData.Points

    @Test fun `an empty place keeps its source in use for the rest of the city`() = runBlocking {
        val suburb = LatLng(38.6500, -121.4900)
        val source = FakeSource("sacramento") { if (it.center.lat > 38.62) SafetyResult.Empty else points(robbery(it.center)) }
        val r = repo(source)
        assertNull(r.assess(suburb))
        assertEquals(SafetyResult.Empty, r.view(suburb))
        assertNotNull(r.assess(downtown))
        assertEquals(1, r.view(downtown).points().records.size)
    }

    @Test fun `a failed source is held back for the whole city`() = runBlocking {
        val source = FakeSource("sacramento") { SafetyResult.Failed }
        val r = repo(source)
        assertEquals(SafetyResult.Failed, r.view(downtown))
        assertEquals(SafetyResult.Failed, r.view(LatLng(38.6000, -121.4900)))
        assertNull(r.assess(downtown))
        assertEquals(1, source.asked)
    }

    @Test fun `a source that throws has failed`() = runBlocking {
        assertEquals(SafetyResult.Failed, repo(FakeSource("sacramento") { error("bad reply") }).view(downtown))
    }

    @Test fun `a view no source holds is empty`() = runBlocking {
        assertEquals(SafetyResult.Empty, repo().view(downtown))
    }

    @Test fun `a full year is not partial and starts a year ago`() = runBlocking {
        val p = repo(FakeSource("sacramento") { points(robbery(downtown), robbery(downtown, daysAgo = 500)) }).view(downtown).points()
        assertFalse(p.partial)
        assertEquals(yearStart, p.fromDay)
        assertEquals(1, p.records.size) // the older report is outside the year
    }

    @Test fun `a list that was cut is partial from its oldest report`() = runBlocking {
        val p = repo(FakeSource("sacramento") { points(robbery(downtown), robbery(downtown, daysAgo = 40), truncated = true) }).view(downtown).points()
        assertTrue(p.partial)
        assertEquals(today.toEpochDay() - 40, p.fromDay)
    }

    @Test fun `a missing month and a view wider than the circle are partial`() = runBlocking {
        assertTrue(repo(FakeSource("sacramento") { points(robbery(downtown), months = 11) }).view(downtown).points().partial)
        assertTrue(repo(FakeSource("sacramento") { points(robbery(downtown)) }).view(downtown, half = 0.12).points().partial)
    }

    /** Just inside the north edge of the Toronto box: the north corners of a view here are in the York box. */
    private val edge = LatLng(43.795, -79.4000)

    @Test fun `a view across a border has the reports of both sides once`() = runBlocking {
        val inToronto = LatLng(43.790, -79.4000)
        val toronto = FakeSource("toronto") { points(robbery(inToronto)) }
        val york = FakeSource("york") { points(robbery(inToronto), robbery(inYork)) }
        val p = repo(toronto, york).view(edge).points()
        assertEquals(listOf(inToronto, inYork), p.records.map { LatLng(it.lat, it.lng) })
        assertFalse(p.partial)
        assertEquals(1, york.asked)
    }

    private fun undated(vararg records: CrimeRecord) = SafetyResult.Data(
        PointData("test", records.toList(), "p", monthsCovered = 5, currentFromDay = today.minusMonths(5).toEpochDay(), undated = true),
    )

    @Test fun `a neighbor's reports without dates are left out when the center's list starts later`() = runBlocking {
        val cut = FakeSource("toronto") { points(robbery(edge, daysAgo = 1), robbery(edge, daysAgo = 3), truncated = true) }
        val p = repo(cut, FakeSource("york") { undated(robbery(inYork, daysAgo = 0)) }).view(edge).points()
        assertEquals(2, p.records.size)
        assertTrue(p.partial)
        val whole = repo(FakeSource("toronto") { points(robbery(edge, daysAgo = 10), robbery(edge, daysAgo = 300)) }, FakeSource("york") { undated(robbery(inYork, daysAgo = 0)) }).view(edge).points()
        assertEquals("both sides from the start of the undated list", 2, whole.records.size)
        assertEquals(today.minusMonths(5).toEpochDay(), whole.fromDay)
    }

    @Test fun `reports without dates at the center stay when the neighbor's list was cut`() = runBlocking {
        val york = FakeSource("york") { points(robbery(inYork, daysAgo = 1), truncated = true) }
        val p = repo(FakeSource("toronto") { undated(robbery(edge, daysAgo = 0)) }, york).view(edge).points()
        assertEquals(listOf(edge), p.records.map { LatLng(it.lat, it.lng) })
        assertEquals(today.minusMonths(5).toEpochDay(), p.fromDay)
    }

    @Test fun `a second source that fails makes the view partial, not failed`() = runBlocking {
        val p = repo(FakeSource("toronto") { points(robbery(edge)) }, FakeSource("york") { SafetyResult.Failed }).view(edge).points()
        assertEquals(1, p.records.size)
        assertTrue(p.partial)
    }

    private val inYork = LatLng(43.803, -79.4000)

    @Test fun `a neighbor's feed that fails at a corner still answers its own places`() = runBlocking {
        val york = FakeSource("york") { if (it.radiusM > SAFETY_RADIUS_M) SafetyResult.Failed else points(robbery(it.center)) }
        var now = 1_000_000_000L
        val sources = listOf(FakeSource("toronto") { points(robbery(edge)) }, york).associateBy { it.id }
        val r = SafetyRepository(sources, clock = { now }, today = { today })
        r.view(edge)
        r.view(edge)
        assertEquals(1, york.asked) // the corners leave it alone for a minute
        assertNotNull(r.assess(inYork))
        assertEquals(2, york.asked)
        now += SafetyRepository.CORNER_WAIT_MS
        r.view(edge)
        assertEquals(3, york.asked)
    }

    @Test fun `a corner's source the circle does not reach is not asked`() = runBlocking {
        val york = FakeSource("york") { points(robbery(inYork)) }
        val r = repo(FakeSource("toronto") { points(robbery(it.center)) }, york)
        assertTrue(r.view(LatLng(43.68, -79.40), half = 0.2).points().partial)
        assertEquals(0, york.asked)
    }

    @Test fun `every report starts at the first day of the view`() = runBlocking {
        val toronto = FakeSource("toronto") { points(robbery(edge), robbery(edge, daysAgo = 300)) }
        val york = FakeSource("york") { points(robbery(inYork, daysAgo = 1), robbery(inYork, daysAgo = 30), truncated = true) }
        val p = repo(toronto, york).view(edge).points()
        assertEquals(today.toEpochDay() - 30, p.fromDay)
        assertEquals(3, p.records.size)
        assertTrue(p.records.all { it.epochDay >= p.fromDay })
        assertTrue(p.partial)
    }

    /** West of the Toronto box, inside the Halton box, which reaches over the west of Toronto. */
    private val halton = LatLng(43.65, -79.66)
    private val westToronto = LatLng(43.65, -79.63)

    @Test fun `reports where two city boxes overlap are kept`() = runBlocking {
        val p = repo(FakeSource("halton") { points(robbery(halton)) }, FakeSource("toronto") { points(robbery(westToronto)) }).view(halton, half = 0.04).points()
        assertEquals(listOf(halton, westToronto), p.records.map { LatLng(it.lat, it.lng) })
    }

    @Test fun `one report of the first source hides one like it, and like reports of one source all stay`() = runBlocking {
        val moved = LatLng(westToronto.lat + 0.0005, westToronto.lng) // about 55 m
        val first = FakeSource("halton") { points(robbery(westToronto)) }
        val second = FakeSource("toronto") { points(robbery(moved), robbery(moved), robbery(westToronto, daysAgo = 11)) }
        assertEquals(3, repo(first, second).view(halton, half = 0.04).points().records.size)
    }
}
