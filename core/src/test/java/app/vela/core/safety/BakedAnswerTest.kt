package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset

/** The repository over the crime grid files that ship in the app (SPEC 7.8), with a network that only counts. */
class BakedAnswerTest {
    @get:Rule val folder = TemporaryFolder()

    private val assets = listOf(File("app/src/main/assets/crimegrid"), File("../app/src/main/assets/crimegrid")).first { it.isDirectory }
    private val shipped = object : CrimeGridStore.Bundle {
        override val version get() = File(assets, "version.txt").readText().trim().toInt()
        override val names get() = assets.list()!!.toList()
        override fun open(name: String) = File(assets, name).inputStream()
    }
    private val bakedOn: LocalDate = LocalDate.parse(shipped.version.toString(), java.time.format.DateTimeFormatter.BASIC_ISO_DATE)

    private class Counting : SafetyHttp {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? { asked += url; return null }
    }
    private val http = Counting()

    private fun repository(day: LocalDate = bakedOn, store: SafetyStore = MemorySafetyStore()): SafetyRepository {
        val fetcher = SafetyFetcher(http)
        return SafetyRepository(
            SafetySources.default(fetcher), store = store, world = SafetyWorldSource(fetcher), today = { day },
            clock = { day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() },
            grid = CrimeGridStore({ File(folder.root, "grid") }, OkHttpClient(), shipped),
        )
    }

    private val unionSquare = LatLng(37.7880, -122.4075)
    private val soho = LatLng(51.5137, -0.1337)

    @Test fun `a baked place is answered with no request`() = runBlocking {
        for (place in listOf(unionSquare, soho)) {
            val a = repository().assess(place)!!
            assertEquals("crime-grid", a.sourceId)
            assertEquals(SafetyTier.POINT, a.tier)
            assertTrue(a.counts.values.sum() > 0)
        }
        assertEquals(emptyList<String>(), http.asked)
    }

    @Test fun `the label is the one the place has without the grid`() = runBlocking {
        val bundled = SafetyClassifier.at(unionSquare, null)!!
        assertEquals(bundled.label, repository().assess(unionSquare)!!.classification!!.label)
    }

    @Test fun `an old bake still answers at once and the live feed is asked behind it`() = runBlocking {
        val a = repository(bakedOn.plusDays(SafetyRepository.BAKED_CURRENT_DAYS + 1)).assess(unionSquare)
        assertEquals("crime-grid", a!!.sourceId)
        val until = System.nanoTime() + 10_000_000_000
        while (http.asked.isEmpty() && System.nanoTime() < until) Thread.sleep(10)
        assertTrue(http.asked.isNotEmpty())
    }

    @Test fun `a live answer newer than the bake is kept`() = runBlocking {
        val store = MemorySafetyStore()
        val day = bakedOn.plusDays(50)
        val now = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val r = repository(day, store)
        val c = r.snap(unionSquare)
        val live = SafetyScorer.scorePoints(PointData("sf", emptyList(), "live"), SafetyRequest(c, SafetyWindow(day)), CityBaseline("San Francisco", emptyMap()), null, "live", now)
        store.put("a2:sf:%.4f:%.4f".format(java.util.Locale.ROOT, c.lat, c.lng), now, SafetyCodec.encode(live))
        assertEquals("live", r.assess(unionSquare)!!.periodLabel)
    }

    private fun liveAnswer(c: LatLng, atMs: Long) = SafetyAssessment(
        c, "sf", "live", "live", "within 300 m", "San Francisco",
        listOf(SafetyNotice(SafetyCategory.VEHICLE, SafetyLevel.HIGH, 99, 9.0, 4.0, 3, -20, "within 300 m", "", "")),
        mapOf(SafetyCategory.VEHICLE to 99), BusiestHours(18, 0.4), true, false, atMs,
    )

    @Test fun `the live details are added and nothing shown before changes`() = runBlocking {
        val store = MemorySafetyStore()
        val r = repository(store = store)
        val c = r.snap(unionSquare)
        val first = r.assess(unionSquare)!!
        assertEquals(null, first.busiest)
        val now = bakedOn.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        store.put("a2:sf:%.4f:%.4f".format(java.util.Locale.ROOT, c.lat, c.lng), now, SafetyCodec.encode(liveAnswer(c, now)))
        for (full in listOf(r.details(first, unionSquare)!!, r.assess(unionSquare)!!)) {
            assertEquals(18, full.busiest!!.startHour)
            assertEquals(first.counts, full.counts)
            assertEquals(first.periodLabel, full.periodLabel)
            assertEquals(first.classification!!.label, full.classification!!.label)
            assertEquals(first.notices.map { it.category to it.level }, full.notices.map { it.category to it.level })
            val vehicle = full.notices.first { it.category == SafetyCategory.VEHICLE }
            assertEquals(3, vehicle.weaponCount)
            assertEquals(-20, vehicle.trendPct)
        }
        assertEquals(emptyList<String>(), http.asked)
    }

    @Test fun `details ask the feed and a failure leaves the answer alone`() = runBlocking {
        val r = repository()
        assertEquals(null, r.details(r.assess(unionSquare)!!, unionSquare))
        assertTrue(http.asked.isNotEmpty())
        http.asked.clear()
        assertEquals(null, r.details(liveAnswer(r.snap(unionSquare), 0), unionSquare))
        assertEquals(emptyList<String>(), http.asked)
    }

    @Test fun `details do not wait for the building count`() = runBlocking {
        val fetcher = SafetyFetcher(FakeHttp { url ->
            if (url.contains("crime-last-updated")) SafetyReply(200, """{"date":"2026-10-01"}""")
            else SafetyReply(200, List(60) { """{"category":"violent-crime","location":{"latitude":"51.5137","longitude":"-0.1337"},"month":"${url.substringAfter("date=")}"}""" }.joinToString(",", "[", "]"))
        })
        val r = SafetyRepository(
            SafetySources.default(fetcher), exposure = ExposureSource { _, _, _ -> awaitCancellation() }, today = { bakedOn },
            grid = CrimeGridStore({ File(folder.root, "grid") }, OkHttpClient(), shipped),
        )
        val shown = r.assess(soho)!!
        assertEquals("crime-grid", shown.sourceId)
        assertNotNull(withTimeoutOrNull(SafetyRepository.EXPOSURE_TIMEOUT_MS / 2) { r.details(shown, soho) })
    }

    @Test fun `offline the phone answers from the grid and asks nobody`() = runBlocking {
        val late = repository(bakedOn.plusDays(300))
        assertEquals("crime-grid", late.local(unionSquare)!!.sourceId)
        assertEquals(emptyList<String>(), http.asked)
    }

    @Test fun `a place with no square is left to the live feed`() = runBlocking {
        repository().assess(LatLng(37.7500, -122.5150)) // the ocean beside San Francisco, inside its box
        assertTrue(http.asked.isNotEmpty())
    }

    /** A square from the middle of [id]'s list in file crime-[file].bin. */
    private fun placeIn(file: String, id: String): LatLng {
        val b = CrimeGrid.open(File(assets, "crime-$file.bin")).squares(LatLngBounds(-90.0, -180.0, 90.0, 180.0)).filter { it.source.id == id }.let { it[it.size / 2] }.bounds
        return LatLng((b.south + b.north) / 2, (b.west + b.east) / 2)
    }

    @Test fun `a police service only the bake reads is answered from its square, by name`() = runBlocking {
        val names = mapOf(
            placeIn("us-unlicensed", "us-wa-pierce-county") to "Pierce County", placeIn("us-unlicensed", "us-co-boulder") to "Boulder",
            placeIn("lt-unlicensed", "lt") to "Lithuania", placeIn("ca", "ca-sherbrooke") to "Sherbrooke",
        )
        for ((place, name) in names) for (r in listOf(repository(), repository(bakedOn.plusDays(300)))) {
            val a = r.assess(place)!!
            assertEquals(name, SafetyScorer.SQUARE_SOURCE, a.sourceId)
            assertEquals(name, a.cityName)
            assertEquals(name, FigureScope.POINT, SafetyPageModels.of(a)!!.scope)
            assertEquals(name, null, r.details(a, place))
        }
        assertEquals(emptyList<String>(), http.asked)
    }

    @Test fun `a square over an area table keeps the level of the area`() = runBlocking {
        for (place in listOf(placeIn("lt-unlicensed", "lt"), placeIn("ca", "ca-sherbrooke"), placeIn("ca", "ca-maple-ridge"), placeIn("ca-unlicensed", "ca-durham"))) {
            val fetcher = SafetyFetcher(http)
            val without = SafetyRepository(SafetySources.default(fetcher), store = MemorySafetyStore(), world = SafetyWorldSource(fetcher), today = { bakedOn })
            assertEquals("$place", without.local(place)!!.classification!!.label, repository().assess(place)!!.classification!!.label)
        }
    }

    @Test fun `an area table without such a source still answers first`() = runBlocking {
        assertFalse(repository().local(placeIn("mx", "mx-mexico-city"))!!.sourceId == SafetyScorer.SQUARE_SOURCE)
    }

    @Test fun `a map view of a baked city needs nothing live until the bake is old`() = runBlocking {
        val now = repository().baked(37.75, -122.45, 37.80, -122.40)
        assertTrue(now.squares.isNotEmpty())
        assertTrue(now.current)
        assertFalse(repository(bakedOn.plusDays(60)).baked(37.75, -122.45, 37.80, -122.40).current)
        assertEquals(emptyList<String>(), http.asked)
    }

    @Test fun `a view with nothing baked is empty and not current`() = runBlocking {
        val v = repository().baked(48.84, 2.32, 48.88, 2.38)
        assertTrue(v.squares.isEmpty())
        assertFalse(v.current)
    }

    @Test fun `the map has the squares of a police service with no live feed, and none a place sheet leaves out`() = runBlocking {
        suspend fun near(p: LatLng) = repository().baked(p.lat - 0.02, p.lng - 0.02, p.lat + 0.02, p.lng + 0.02)
        for (p in listOf(placeIn("us-unlicensed", "us-wa-pierce-county"), placeIn("us-unlicensed", "us-co-boulder"), placeIn("lt-unlicensed", "lt"), placeIn("ca", "ca-sherbrooke"))) {
            assertTrue("$p", near(p).forMap.any { p.lat in it.bounds.south..it.bounds.north && p.lng in it.bounds.west..it.bounds.east })
        }
        assertTrue("an area table answers there", near(placeIn("mx", "mx-mexico-city")).squares.isEmpty())
        assertEquals(emptyList<String>(), http.asked)
    }

    @Test fun `central London is not one color, and a square keeps its step when the map moves`() = runBlocking {
        val all = SafetyCategory.entries.toSet()
        val view = repository().baked(51.49, -0.15, 51.53, -0.10).forMap
        val steps = view.groupingBy { it.step(all) }.eachCount()
        assertTrue("$steps", steps.getValue(ReportStep.MORE) < view.size / 3)
        assertTrue("$steps", steps.getValue(ReportStep.TYPICAL) > view.size / 3)
        val moved = repository().baked(51.51, -0.13, 51.55, -0.08).forMap.associateBy { it.bounds }
        val both = view.filter { it.bounds in moved }
        assertTrue(both.size > 10)
        for (s in both) assertEquals("${s.bounds}", s.step(all), moved.getValue(s.bounds).step(all))
    }

    @Test fun `every bundled file opens and is of the bundled version`() {
        val files = shipped.names.filter { it.endsWith(".bin") }
        assertTrue(files.isNotEmpty())
        for (name in files) assertEquals(name, shipped.version, CrimeGrid.open(File(assets, name)).version)
        assertNotNull(files.find { it == "crime-us.bin" })
    }
}
