package app.vela.core.safety

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * The days a feed really holds: its reports end at [end], cover [months] of the twelve months up to it, and also the twelve months before
 * when [priorYear] is true. A feed can stop (a quarterly file, a city that changed its system) or start inside the year (a year-to-date file).
 */
internal class FeedSpan(val end: LocalDate, val months: Int, val priorYear: Boolean) {
    /** The last year that ends with the feed's newest day, instead of today. */
    val window get() = SafetyWindow(end)

    /** Twelve months' worth of a count over [window], so a short feed's city totals compare with a year. */
    fun yearly(totals: Map<SafetyCategory, Int>): Map<SafetyCategory, Int> = if (months >= 12) totals else totals.mapValues { it.value * 12 / months }

    /** What a place got from this feed for [window], with the period and the trend the feed really has. */
    fun applied(d: PointData, asked: SafetyWindow): PointData {
        if (months >= 12 && end == asked.end && (priorYear || !d.priorYearCovered)) return d
        val first = end.minusMonths(months.toLong())
        return PointData(
            d.sourceId, d.records, "${SafetyScorer.monthLabel(end.minusMonths(months - 1L))} to ${SafetyScorer.monthLabel(end)}",
            monthsCovered = minOf(months, d.monthsCovered), priorYearCovered = d.priorYearCovered && priorYear, truncated = d.truncated,
            currentFromDay = first.toEpochDay(), tracked = d.tracked,
        )
    }
}

/**
 * Finds a feed's [FeedSpan] with a few small questions, once in [KEPT_MS]: its newest day ([newest], up to a given day), then the number of
 * rows ([count]) in single months. A month counts as covered from a quarter of the rows of the fullest of the newest two, because a file that starts in
 * January also holds a few late reports about the year before. Null (unknown) when a question fails: the feed is then read as a full year.
 */
internal class FeedSpans(
    private val clock: () -> Long = System::currentTimeMillis,
    private val newest: suspend (upTo: LocalDate) -> LocalDate?,
    private val count: suspend (from: LocalDate, to: LocalDate) -> Int?,
) {
    private class Kept(val asked: LocalDate, val at: Long, val span: FeedSpan?)

    private val lock = Mutex()
    @Volatile private var kept: Kept? = null

    private fun known(window: SafetyWindow): Kept? = kept?.takeIf { it.asked == window.end && clock() - it.at in 0 until (if (it.span == null) RETRY_MS else KEPT_MS) }

    suspend fun of(window: SafetyWindow): FeedSpan? {
        known(window)?.let { return it.span }
        return lock.withLock {
            known(window)?.let { return@withLock it.span }
            val span = try {
                withTimeoutOrNull(TIMEOUT_MS) { find(window) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            kept = Kept(window.end, clock(), span)
            span
        }
    }

    private suspend fun find(window: SafetyWindow): FeedSpan? = coroutineScope {
        val last = newest(window.end) ?: return@coroutineScope null
        // Every feed runs a few days behind; those days stay inside the year.
        val end = if (ChronoUnit.DAYS.between(last, window.end) <= USUAL_LAG_DAYS) window.end else last
        // The rows of the month that starts [m] months before the end.
        suspend fun month(m: Int) = count(end.minusMonths(m.toLong()), end.minusMonths(m - 1L).minusDays(1))
        val counts = listOf(1, 2, 12, 24).map { async { month(it) } }.awaitAll().filterNotNull()
        if (counts.size < 4) return@coroutineScope null
        val (newest, second, oldest, before) = counts
        val recent = maxOf(newest, second)
        if (recent == 0) return@coroutineScope null
        fun covered(n: Int) = n * 4 >= recent
        if (covered(oldest)) return@coroutineScope FeedSpan(end, 12, covered(before))
        var from = 1
        var none = 12
        while (none - from > 1) {
            val m = (from + none) / 2
            if (covered(month(m) ?: return@coroutineScope null)) from = m else none = m
        }
        FeedSpan(end, from, false)
    }

    /**
     * [read] for the days the feed holds. The usual question goes out beside the span's, so a feed that is up to date costs no extra wait; one that
     * is not is asked again for its own last year. Less than [MIN_MONTHS] is no answer: a bundled table says more than a few weeks.
     */
    suspend fun load(req: SafetyRequest, read: suspend (SafetyRequest) -> SafetyResult<SafetyData>): SafetyResult<SafetyData> = coroutineScope {
        val usual = if (known(req.window) == null) async { read(req) } else null
        val span = of(req.window)
        if (span != null && (span.months < MIN_MONTHS || span.end < req.window.currentStart)) {
            usual?.cancel()
            return@coroutineScope SafetyResult.Empty
        }
        val result = if (span == null || span.end == req.window.end) usual?.await() ?: read(req) else {
            usual?.cancel()
            read(SafetyRequest(req.center, span.window, req.radiusM))
        }
        val data = (result as? SafetyResult.Data)?.value as? PointData
        if (span == null || data == null) result else SafetyResult.Data(span.applied(data, req.window))
    }

    /** City totals of a year, by [read] over the days the feed holds. */
    suspend fun totals(window: SafetyWindow, read: suspend (SafetyWindow) -> Map<SafetyCategory, Int>?): Map<SafetyCategory, Int>? {
        val span = of(window) ?: return read(window)
        return read(span.window)?.let { span.yearly(it) }
    }

    companion object {
        const val KEPT_MS = 6 * 3_600_000L
        const val RETRY_MS = 10 * 60_000L
        const val TIMEOUT_MS = 20_000L
        const val USUAL_LAG_DAYS = 14L
        const val MIN_MONTHS = 3
    }
}
