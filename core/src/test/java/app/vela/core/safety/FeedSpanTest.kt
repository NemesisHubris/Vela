package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The period, months and trend of a feed that stopped, or that holds only this year. */
class FeedSpanTest {
    private val today = LocalDate.of(2026, 12, 24)
    private val window = SafetyWindow(today)

    /** A feed with 100 rows a day from [first] to [last]. */
    private fun spans(first: String, last: String, questions: MutableList<String> = ArrayList()) = FeedSpans(
        newest = { questions += "newest"; LocalDate.parse(last) },
        count = { from, to ->
            questions += "count"
            val a = maxOf(from, LocalDate.parse(first))
            val b = minOf(to, LocalDate.parse(last))
            (100 * (b.toEpochDay() - a.toEpochDay() + 1)).toInt().coerceAtLeast(0)
        },
    )

    private fun find(first: String, last: String) = runBlocking { spans(first, last).of(window)!! }

    @Test fun `a feed that runs a few days behind is a full year with a trend`() {
        val s = find("2020-01-01", "2026-12-15")
        assertEquals(listOf(today, 12, true), listOf(s.end, s.months, s.priorYear))
    }

    @Test fun `a feed that stopped in September ends its year there`() {
        val s = find("2020-01-01", "2026-09-30")
        assertEquals(listOf(LocalDate.of(2026, 9, 30), 12, true), listOf(s.end, s.months, s.priorYear))
    }

    @Test fun `a feed without the year before has no trend`() = assertFalse(find("2025-11-01", "2026-12-23").priorYear)

    @Test fun `a file that starts inside the year covers its own months`() {
        assertEquals(6, find("2026-06-20", "2026-12-23").months)
        assertEquals(mapOf(SafetyCategory.ROBBERY to 100), find("2026-06-20", "2026-12-23").yearly(mapOf(SafetyCategory.ROBBERY to 50)))
    }

    @Test fun `the answer is kept and a failed question means the usual year`() = runBlocking {
        val asked = ArrayList<String>()
        val s = spans("2020-01-01", "2026-12-20", asked)
        s.of(window); s.of(window)
        assertEquals(5, asked.size)
        assertNull(FeedSpans(newest = { null }, count = { _, _ -> 1 }).of(window))
    }

    private val center = LatLng(38.5816, -121.4944)
    private val table = SocrataTable("data.example.org", "abcd-1234", "day", "latitude", "longitude", "point", listOf("label"))

    private fun source(newest: String, rowsInMonth: (from: String) -> Int, day: String) = SocrataSource(
        "t", "Test",
        SafetyFetcher(FakeHttp(spans = { q -> ok(if ("max(" in q) """[{"d":"${newest}T00:00:00.000"}]""" else """[{"n":"${rowsInMonth(q.substringAfter(">= '").take(10))}"}]""") }) {
            ok("""[{"day":"${day}T10:00:00.000","label":"ROBBERY","latitude":"38.5816","longitude":"-121.4944"}]""")
        }),
        listOf(table),
    )

    @Test fun `a place names the months a stopped feed holds`() = runBlocking {
        val d = source("2026-09-30", { 500 }, "2026-08-01").load(SafetyRequest(center, window)) as PointData
        assertEquals("Oct 2025 to Sep 2026", d.periodLabel)
        assertEquals(LocalDate.of(2025, 9, 30).toEpochDay(), d.currentFromDay)
        assertEquals(12, d.monthsCovered)
        assertTrue(d.priorYearCovered)
    }

    @Test fun `a year-to-date file in spring counts its months and shows no trend`() = runBlocking {
        val april = SafetyRequest(center, SafetyWindow(LocalDate.of(2026, 5, 10)))
        val d = source("2026-05-08", { if (it >= "2026-01") 500 else 8 }, "2026-03-01").load(april) as PointData
        assertEquals(4, d.monthsCovered)
        assertEquals("Feb 2026 to May 2026", d.periodLabel)
        assertFalse(d.priorYearCovered)
        assertTrue(d.partial)
    }

    @Test fun `a few weeks of a new file are no answer`() = runBlocking {
        val january = SafetyRequest(center, SafetyWindow(LocalDate.of(2027, 2, 20)))
        assertEquals(SafetyResult.Empty, source("2027-02-18", { if (it >= "2027-01-01") 500 else 8 }, "2027-02-01").loadResult(january))
    }
}
