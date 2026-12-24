package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.cos

/**
 * England, Wales and Northern Ireland: `data.police.uk/api/crimes-street/all-crime`, one request per month and square
 * (street-snapped, anonymised points, month only, no time of day). A place asks a small square around it (the 300 m
 * counted circle plus a 50 percent margin). The map covers its view with squares of at most [TILE_M] a side, because the
 * API refuses a square with more than 10,000 crimes, and [MAX_TILE_REQUESTS] bounds how many months a wide view asks for.
 * The newest month comes from `crime-last-updated` (one request per session, cached 6 hours), falling back to the two-month lag.
 *
 * An empty month inside the published range is a true zero for the tracked categories, except where the force sent nothing
 * for that month: its count then falls below [GAP_SHARE] of the usual month, and the month is left out ([withoutGaps]). A year
 * with no offence of any kind is outside the forces this API serves and is no answer, never a quiet place. More than
 * [maxFailedMonths] failed months is no answer too. A 429 or 503 on one month is retried twice for that month without
 * backing off the host; the host backs off only after 3 consecutive failures.
 */
class UkPoliceSource(
    private val fetcher: SafetyFetcher,
    private val lagMonths: Int = 2,
    private val maxFailedMonths: Int = 2,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryFirstMs: Long = 2_000L,
    private val retrySecondMs: Long = 5_000L,
) : SafetySource {
    override val id = ID
    override val attribution = "UK Police open data (Open Government Licence)"

    @Serializable private class Loc(val latitude: String? = null, val longitude: String? = null)
    @Serializable private class Crime(val category: String = "", val location: Loc? = null, val month: String? = null)

    private val categories = mapOf(
        "theft-from-the-person" to SafetyCategory.THEFT_PERSON,
        "vehicle-crime" to SafetyCategory.VEHICLE,
        "robbery" to SafetyCategory.ROBBERY,
        "violent-crime" to SafetyCategory.VIOLENCE,
        "bicycle-theft" to SafetyCategory.BIKE_THEFT,
        "possession-of-weapons" to SafetyCategory.WEAPONS,
    )

    /** The place's own force: its rates relative to London's from [UkForceRates]; null when the force cannot be named (then no answer, never London's rates).
     * The newest month is asked for beside it, so [loadResult] does not have to wait for that too. */
    override suspend fun localBaseline(center: LatLng, window: SafetyWindow, exposure: ExposureSource?): CityBaseline? = coroutineScope {
        val newest = launch { newestPublished(window.end) }
        val force = fetcher.get(UkForceRates.locateUrl(center))?.let { parseObject(it) }?.s("force")
        val baseline = force?.let { UkForceRates.baseline(it) }
        if (baseline == null) newest.cancel() else newest.join()
        baseline
    }

    /** A place's square: the counted circle plus a 50 percent margin. */
    fun urlFor(lat: Double, lng: Double, month: YearMonth): String = squareUrl(lat, lng, POINT_HALF_M, month)

    private fun squareUrl(lat: Double, lng: Double, halfM: Double, month: YearMonth): String {
        val dLat = halfM / M_PER_DEG_LAT
        val dLng = halfM / mPerDegLng(lat)
        fun f(v: Double): String = "%.5f".format(java.util.Locale.ROOT, v)
        val poly = "${f(lat + dLat)},${f(lng - dLng)}:${f(lat + dLat)},${f(lng + dLng)}:" +
            "${f(lat - dLat)},${f(lng + dLng)}:${f(lat - dLat)},${f(lng - dLng)}"
        return "https://data.police.uk/api/crimes-street/all-crime?poly=$poly&date=$month"
    }

    private fun mPerDegLng(lat: Double) = 111_320.0 * cos(Math.toRadians(lat.coerceIn(-85.0, 85.0)))

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    override suspend fun loadResult(req: SafetyRequest): SafetyResult<SafetyData> {
        if (req.isMapView) return loadMap(req)
        val t0 = System.nanoTime()
        val newest = newestPublished(req.window.end)
        val retries = AtomicInteger(0)
        val months = fetchPlace(req.center, newest, retries)
        val ok = months.size
        if (12 - ok > maxFailedMonths) { vlog("uk load failed: ok=$ok/12 newest=$newest"); return SafetyResult.Failed }
        // No offence of any kind in a year: outside the forces this API serves, never a quiet place.
        if (months.values.all { it.rawCount == 0 }) { vlog("uk load empty: reason=raw-total-zero ok=$ok/12 newest=$newest"); return SafetyResult.Empty }
        val sent = withoutGaps(months)
        if (sent.size < 12 - maxFailedMonths - 1) { vlog("uk load empty: reason=too-few-months sent=${sent.size}"); return SafetyResult.Empty }
        val ms = (System.nanoTime() - t0) / 1_000_000
        runCatching { android.util.Log.i("VelaSafety", "uk months=${sent.size}/12 ms=$ms retries=${retries.get()} source=network tier=point") }
        return SafetyResult.Data(dataOf(sent))
    }

    private fun dataOf(months: Map<YearMonth, Month>): PointData {
        val oldest = months.keys.min().atDay(1)
        return PointData(
            sourceId = id, records = months.values.flatMap { it.records }, monthsCovered = months.size,
            periodLabel = "${SafetyScorer.monthLabel(oldest)} to ${SafetyScorer.monthLabel(months.keys.max().atDay(1))}",
            currentFromDay = oldest.toEpochDay(),
        )
    }

    /**
     * [months] without those the force sent nothing for. A few records of another force still fall inside the square, so such
     * a month is not empty: it is far below the median of the others. Where that median is under [GAP_MIN_MEDIAN], a quiet month and a missing one look the same.
     */
    private fun withoutGaps(months: Map<YearMonth, Month>): Map<YearMonth, Month> = months.filter { (m, month) ->
        val others = months.filterKeys { it != m }.values.map { it.rawCount }.sorted()
        val median = others.getOrElse(others.size / 2) { 0 }
        median < GAP_MIN_MEDIAN || month.rawCount >= median * GAP_SHARE
    }

    /** The map: the newest months, over every square of the view. A month with a square missing is left out whole. */
    private suspend fun loadMap(req: SafetyRequest): SafetyResult<SafetyData> {
        val retries = AtomicInteger(0)
        // The place's months are waited for: where the force lookup answers 404 (Scotland, the sea), their replies keep the host out of its pause.
        val (reply, place) = coroutineScope {
            val months = async { fetchPlace(req.center, newestPublished(req.window.end), retries) }
            val reply = fetcher.getWithStatus(UkForceRates.locateUrl(req.center))
            val force = reply?.body?.let { parseObject(it) }?.s("force")
            // A force that sends no data: its months would only be waited for.
            if (force != null && UkForceRates.baseline(force) == null) {
                months.cancel()
                reply to null
            } else {
                reply to months.await()
            }
        }
        if (reply == null) return SafetyResult.Failed
        if (reply.status == 404 || place == null) return SafetyResult.Empty
        if (reply.body?.let { parseObject(it) }?.s("force") == null) return SafetyResult.Failed

        val tiles = tiles(req)
        val wanted = withoutGaps(place).keys.sortedDescending().take((MAX_TILE_REQUESTS / tiles.size).coerceAtLeast(1))
        val months = coroutineScope {
            wanted.map { m ->
                async {
                    val parts = tiles.map { t -> async { fetchMonth(squareUrl(t.lat, t.lng, TILE_HALF_M, m), m, retries, MAP_GATE) } }.awaitAll().filterNotNull()
                    if (parts.size < tiles.size) null else m to Month(parts.sumOf { it.rawCount }, parts.flatMap { it.records })
                }
            }.awaitAll()
        }.filterNotNull().toMap()
        if (months.isEmpty()) return SafetyResult.Failed
        val sent = withoutGaps(months)
        return if (sent.values.all { it.rawCount == 0 }) SafetyResult.Empty else SafetyResult.Data(dataOf(sent))
    }

    /** Centers of the squares that cover the request's circle. Neighbors share an edge, so no crime is counted twice but one on the edge itself. */
    private fun tiles(req: SafetyRequest): List<LatLng> {
        val n = ceil(req.radiusM * 2 / TILE_M).toInt()
        val offsets = (0 until n).map { (it - (n - 1) / 2.0) * TILE_M }
        val lngScale = mPerDegLng(req.center.lat)
        return offsets.flatMap { y -> offsets.map { x -> LatLng(req.center.lat + y / M_PER_DEG_LAT, req.center.lng + x / lngScale) } }
    }

    /** The place's square in each of the 12 months ending at [newest]; a month that failed is left out. */
    private suspend fun fetchPlace(center: LatLng, newest: YearMonth, retries: AtomicInteger): Map<YearMonth, Month> = coroutineScope {
        (0 until 12).map { newest.minusMonths(it.toLong()) }.map { m ->
            async { fetchMonth(urlFor(center.lat, center.lng, m), m, retries, GATE)?.let { m to it } }
        }.awaitAll()
    }.filterNotNull().toMap()

    /** One month of one square, retried twice on 429/503 (Retry-After or 2 s, then 5 s) without backing off the host. [gate] wraps only the request, never the retry wait. */
    private suspend fun fetchMonth(url: String, month: YearMonth, retries: AtomicInteger, gate: Semaphore): Month? {
        var retryAfterMs: Long? = null
        for (attempt in 0..MAX_RETRIES) {
            if (attempt > 0) {
                retries.incrementAndGet()
                val waitMs = if (attempt == 1) (retryAfterMs ?: retryFirstMs) else retrySecondMs
                try {
                    delay(waitMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A broken clock never stops the lookup.
                }
            }
            val t0 = System.nanoTime()
            val reply = try {
                gate.withPermit { fetcher.getWithStatus(url, countThrottle = attempt == MAX_RETRIES) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vlog("uk month=$month try=$attempt exc=${e.javaClass.simpleName} ms=${(System.nanoTime() - t0) / 1_000_000}")
                null
            }
            if (reply == null) {
                vlog("uk month=$month try=$attempt reply=null (socket failure, timeout or host backoff) ms=${(System.nanoTime() - t0) / 1_000_000}")
                return null
            }
            if (reply.status == 429 || reply.status == 503) {
                retryAfterMs = reply.retryAfterMs
                if (attempt < MAX_RETRIES) continue else return null
            }
            val parsed = parseMonth(reply.body, month)
            vlog("uk month=$month try=$attempt status=${reply.status} bytes=${reply.body?.length ?: -1} raw=${parsed?.rawCount ?: -1} kept=${parsed?.records?.size ?: -1} ms=${(System.nanoTime() - t0) / 1_000_000}")
            return parsed
        }
        return null
    }

    /** The newest published month, asked once per session (6 hours); the two-month lag when it fails (a failed lookup is never cached, so recovery is retried). */
    internal suspend fun newestPublished(windowEnd: LocalDate): YearMonth {
        val now = clock()
        newestCache?.let { if (now - newestCacheAt in 0 until LAST_UPDATED_TTL_MS) return it }
        val fallback = YearMonth.from(windowEnd).minusMonths(lagMonths.toLong())
        var raw: String? = null
        val newest = try {
            fetcher.get(LAST_UPDATED_URL)?.also { raw = it }?.let { parseLastUpdated(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            vlog("uk last-updated exc=${e.javaClass.simpleName}")
            null
        }
        if (newest == null) {
            vlog("uk last-updated raw=${raw?.take(80)} parsed=null fallback=$fallback")
            return fallback
        }
        vlog("uk last-updated raw=${raw?.take(80)} newest=$newest months=${newest.minusMonths(11)}..$newest")
        newestCache = newest
        newestCacheAt = now
        return newest
    }

    internal fun parseLastUpdated(body: String): YearMonth? = try {
        YearMonth.parse((parseObject(body)?.s("date") ?: return null).substring(0, 7))
    } catch (e: Exception) {
        null
    }

    private fun vlog(msg: String) {
        runCatching { android.util.Log.i("VelaSafety", msg) }
    }

    companion object {
        const val ID = "uk-police"

        /** A lookup is 12 plain requests: one bad link must not hide the place's own data for long, nor a whole country. */
        internal val RULES = SourceRules(answerTtlMs = 14L * 24 * 3_600_000, failTtlMs = 60_000, keyedByMonth = true, failsPerCell = true)

        /** Shared by every place: 3 crime-month requests at a time. */
        internal val GATE = Semaphore(3)

        /** The map's own gate, so a place opened over the map does not wait for the map's squares. The API starts to answer 429 at about 10 at a time. */
        private val MAP_GATE = Semaphore(5)

        /** Side of a map square. The busiest one, in central London, holds about 7,000 crimes a month; the API's limit is 10,000. */
        const val TILE_M = 4_000.0
        private const val TILE_HALF_M = TILE_M / 2

        /** Squares times months the map asks for in one view: one month at the widest view, twelve in a close one. */
        const val MAX_TILE_REQUESTS = 36

        /** A month under this share of the median month was not sent by the force. */
        const val GAP_SHARE = 0.05
        const val GAP_MIN_MEDIAN = 20

        private const val M_PER_DEG_LAT = 110_574.0

        /** Half-side of the point box: the 300 m counted circle plus a 50 percent margin. */
        const val POINT_HALF_M = 450.0

        /** The newest published month; at most one request per session (6 hours). */
        const val LAST_UPDATED_URL = "https://data.police.uk/api/crime-last-updated"
        const val LAST_UPDATED_TTL_MS = 6L * 60 * 60 * 1_000

        /** A 429 or 503 is retried twice: after Retry-After or 2 s, then after 5 s. */
        const val MAX_RETRIES = 2
    }

    @Volatile private var newestCache: YearMonth? = null
    @Volatile private var newestCacheAt: Long = 0L

    /** [rawCount] counts every offence the API listed; [records] only the traveller categories among them. */
    private class Month(val rawCount: Int, val records: List<CrimeRecord>)

    private fun parseMonth(body: String?, month: YearMonth): Month? {
        if (body == null) return null
        val list = try {
            SAFETY_JSON.decodeFromString(ListSerializer(Crime.serializer()), body)
        } catch (e: Exception) {
            vlog("uk month=$month parse failed exc=${e.javaClass.simpleName} msg=${e.message?.take(120)}")
            return null
        }
        val out = ArrayList<CrimeRecord>()
        for (c in list) {
            val cat = categories[c.category] ?: continue
            val loc = c.location ?: continue
            val lat = loc.latitude?.toDoubleOrNull() ?: continue
            val lng = loc.longitude?.toDoubleOrNull() ?: continue
            val day = try { YearMonth.parse(c.month ?: continue).atDay(1).toEpochDay() } catch (e: Exception) { continue }
            out += CrimeRecord(lat, lng, cat, day, null, cat == SafetyCategory.WEAPONS)
        }
        return Month(list.size, out)
    }
}
