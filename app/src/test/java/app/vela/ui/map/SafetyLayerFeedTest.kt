package app.vela.ui.map

import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.HoodShape
import app.vela.core.safety.OverviewTier
import app.vela.core.model.LatLngBounds
import app.vela.core.safety.ReportSquare
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the layer shows while the map moves, a load is out, and a load fails. */
class SafetyLayerFeedTest {
    private val sacramento = LayerView(38.56, -121.52, 38.60, -121.47, 13.5)
    private val nearby = LayerView(38.58, -121.50, 38.62, -121.45, 13.5)
    private val london = LayerView(51.49, -0.15, 51.53, -0.10, 13.5)
    private fun boxOf(v: LayerView) = SafetyLayerLogic.roundBox(v.south, v.west, v.north, v.east)

    private class Fake : SafetyFigures {
        val asked = mutableListOf<List<Double>>()
        val answers = HashMap<List<Double>, CompletableDeferred<SafetyResult<SafetyReports>>>()
        var retries = 0
        fun answer(box: List<Double>) = answers.getOrPut(box) { CompletableDeferred() }

        override fun overview(view: LayerView) = SafetyOverviewShown(OverviewTier.CITY, emptyList(), emptyList())
        override fun areas(view: LayerView) = emptyList<HoodShape>()
        var scope = FigureScope.CITY
        override suspend fun figure(view: LayerView) = AreaFigure("City at ${view.south}", CrimeLabel.LOW, scope, "2025", emptyMap())
        var closer: AreaFigure? = null
        var closerAsked = 0
        override suspend fun closerFigure(view: LayerView): AreaFigure? { closerAsked++; return closer }
        override suspend fun boundary(figure: AreaFigure): AreaFigure? = null
        var live = true
        override fun hasReports(view: LayerView) = live
        var onPhone = BakedReports(null, false)
        override suspend fun baked(box: List<Double>) = onPhone
        override suspend fun reports(box: List<Double>): SafetyResult<SafetyReports> { asked += box; return answer(box).await() }
        override fun retry(box: List<Double>) { retries++; answers.remove(box) }
    }

    private val square = ReportSquare(LatLngBounds(38.58, -121.49, 38.585, -121.485), mapOf(SafetyCategory.VIOLENCE to 30), mapOf(SafetyCategory.VIOLENCE to 10.0))

    private fun reports(count: Int) =
        SafetyResult.Data(SafetyReports(List(count) { square }, 20_000, false))

    private fun test(retryAfterMs: List<Long> = listOf(1, 1), clock: () -> Long = { 0 }, body: suspend (SafetyFeed, Fake) -> Unit) = runBlocking {
        val job = Job()
        val fake = Fake()
        try {
            withTimeout(10_000) { body(SafetyFeed(fake, CoroutineScope(coroutineContext + job), retryAfterMs, clock, restMs = 1), fake) }
        } finally {
            job.cancel()
        }
    }

    private suspend fun SafetyFeed.until(state: ReportState) = this.state.first { it.reportState == state }
    private suspend fun settle() = repeat(20) { yield() }

    @Test fun `the bundled figure shows at once and the reports follow`() = test { feed, fake ->
        feed.onView(sacramento)
        val first = feed.until(ReportState.LOADING)
        assertNotNull(first.figure)
        assertNull(first.reports)
        fake.answer(boxOf(sacramento)).complete(reports(3))
        assertEquals(3, feed.until(ReportState.SHOWN).reports!!.squares.size)
    }

    @Test fun `a load that fails is tried again by itself, then waits for the user`() = test { feed, fake ->
        fake.answer(boxOf(sacramento)).complete(SafetyResult.Failed)
        feed.onView(sacramento)
        feed.state.first { fake.retries == 1 && it.reportState == ReportState.LOADING }
        fake.answer(boxOf(sacramento)).complete(SafetyResult.Failed)
        feed.state.first { fake.retries == 2 && it.reportState == ReportState.LOADING }
        fake.answer(boxOf(sacramento)).complete(SafetyResult.Failed)
        val failed = feed.until(ReportState.FAILED)
        settle()
        assertEquals("three tries, then quiet", 3, fake.asked.size)
        assertNotNull("the bundled figure stays", failed.figure)
        feed.retry()
        feed.until(ReportState.LOADING)
        fake.answer(boxOf(sacramento)).complete(reports(1))
        feed.until(ReportState.SHOWN)
    }

    @Test fun `quick pans let the request that is out land, then ask for the view on screen`() = test { feed, fake ->
        feed.onView(sacramento)
        feed.until(ReportState.LOADING); settle()
        feed.onView(nearby); settle()
        assertEquals(listOf(boxOf(sacramento)), fake.asked)
        fake.answer(boxOf(sacramento)).complete(reports(2)); settle()
        assertEquals(listOf(boxOf(sacramento), boxOf(nearby)), fake.asked)
        fake.answer(boxOf(nearby)).complete(reports(5))
        assertEquals(5, feed.until(ReportState.SHOWN).reports!!.squares.size)
    }

    @Test fun `another city drops the old request, reports and figure at once`() = test { feed, fake ->
        fake.answer(boxOf(sacramento)).complete(reports(2))
        feed.onView(sacramento)
        feed.until(ReportState.SHOWN)
        feed.onView(london)
        val there = feed.until(ReportState.LOADING)
        assertNull(there.reports)
        assertEquals("City at 51.49", there.figure!!.name)
        settle()
        assertEquals(boxOf(london), fake.asked.last())
    }

    @Test fun `reports are kept for a return and asked again when they are old`() {
        var now = 0L
        test(clock = { now }) { feed, fake ->
            fake.answer(boxOf(sacramento)).complete(reports(2))
            fake.answer(boxOf(london)).complete(reports(4))
            feed.onView(sacramento); feed.state.first { it.reports?.squares?.size == 2 }
            feed.onView(london); feed.state.first { it.reports?.squares?.size == 4 }
            feed.onView(sacramento); feed.state.first { it.reports?.squares?.size == 2 }
            assertEquals(2, fake.asked.size)
            now = SafetyFeed.KEEP_MS + 1
            feed.onView(london); settle()
            assertEquals(3, fake.asked.size)
        }
    }

    @Test fun `safety notes off, offline and low data ask nobody and say so`() = test { feed, fake ->
        for (held in listOf(ReportState.NOTES_OFF, ReportState.OFFLINE, ReportState.LOW_DATA)) {
            feed.onView(sacramento.copy(held = held))
            assertNotNull(feed.until(held).figure)
        }
        assertTrue(fake.asked.isEmpty())
    }

    private val baked = SafetyReports(listOf(square), 0, false, "Dec 2025 to Nov 2026")

    @Test fun `current counts on the phone are drawn at once, also offline, and nobody is asked`() = test { feed, fake ->
        fake.onPhone = BakedReports(baked, current = true)
        feed.onView(sacramento)
        assertEquals(baked, feed.until(ReportState.SHOWN).reports)
        feed.onView(nearby.copy(held = ReportState.OFFLINE)); settle()
        assertEquals(ReportState.SHOWN, feed.state.value.reportState)
        assertTrue(fake.asked.isEmpty())
    }

    @Test fun `counts on the phone are drawn where no live feed is, and nobody is asked`() = test { feed, fake ->
        fake.live = false
        fake.onPhone = BakedReports(baked, false)
        feed.onView(sacramento)
        assertEquals(baked, feed.until(ReportState.SHOWN).reports)
        settle()
        assertTrue(fake.asked.isEmpty())
        feed.onView(sacramento.copy(held = ReportState.OFFLINE)); settle()
        assertEquals("there is nothing to be offline for", ReportState.SHOWN, feed.state.value.reportState)
        fake.onPhone = BakedReports(null, false)
        feed.onView(london)
        assertNull(feed.state.first { it.figure?.name == "City at 51.49" && it.reportState == ReportState.NONE }.reports)
        settle()
        assertTrue(fake.asked.isEmpty())
    }

    @Test fun `old counts stay drawn while newer reports load and when they do not`() = test { feed, fake ->
        fake.onPhone = BakedReports(baked, current = false)
        fake.answer(boxOf(sacramento)).complete(SafetyResult.Empty)
        feed.onView(sacramento)
        assertEquals(baked, feed.until(ReportState.LOADING).reports)
        assertEquals("an empty answer does not wipe them", baked, feed.until(ReportState.SHOWN).reports)
        feed.onView(london)
        assertEquals(baked, feed.until(ReportState.LOADING).reports)
        fake.answer(boxOf(london)).complete(reports(5))
        assertEquals(5, feed.until(ReportState.SHOWN).reports!!.squares.size)
    }

    @Test fun `part of the live reports never takes the place of whole counts on the phone`() = test { feed, fake ->
        fake.onPhone = BakedReports(baked, current = false)
        fake.answer(boxOf(sacramento)).complete(SafetyResult.Data(SafetyReports(List(9) { square }, 20_000, partial = true)))
        feed.onView(sacramento)
        assertEquals(baked, feed.until(ReportState.SHOWN).reports)
    }

    @Test fun `where only the country or city has a figure the source of the place is asked for a closer one`() = test { feed, fake ->
        fake.live = false
        fake.scope = FigureScope.COUNTRY
        fake.closer = AreaFigure("Somewhere", CrimeLabel.HIGH, FigureScope.AREA, "2025", emptyMap(), unit = "district")
        feed.onView(sacramento.copy(held = ReportState.OFFLINE)); settle()
        assertEquals("nobody is asked while offline", 0, fake.closerAsked)
        feed.onView(sacramento)
        assertEquals("Somewhere", feed.state.first { it.figure?.scope == FigureScope.AREA }.figure!!.name)
        fake.live = true
        fake.answer(boxOf(london)).complete(reports(3))
        fake.onPhone = BakedReports(baked, true)
        feed.onView(london); feed.until(ReportState.SHOWN); settle()
        assertEquals("street reports are close enough", 1, fake.closerAsked)
    }

    @Test fun `a view with no reports says so and the layer switched off shows nothing`() = test { feed, fake ->
        fake.answer(boxOf(sacramento)).complete(SafetyResult.Empty)
        feed.onView(sacramento)
        feed.until(ReportState.EMPTY)
        feed.onView(null)
        feed.state.first { !it.answered }
        assertEquals(SafetyMapState(), feed.state.value)
    }
}
