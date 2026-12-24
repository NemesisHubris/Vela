package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The newest pins of spotcrime.com, for the map layer in large US cities that no other feed covers. A reply holds [LIMIT] pins at most,
 * which is days or weeks in a big city, so a place's sheet never asks: it would read a rate into them.
 *
 * The site's map page gives every visitor a key, and its script names the header that carries it. Both are read again for each
 * view and dropped after it. When the site refuses, whatever the reason, nothing is sent to it for [REFUSED_WAIT_MS].
 */
class SpotCrimeSource(private val fetcher: SafetyFetcher, private val clock: () -> Long = System::currentTimeMillis) : SafetySource {
    override val id = ID
    override val attribution = "SpotCrime"

    @Volatile private var quietUntil = 0L

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    override suspend fun loadResult(req: SafetyRequest): SafetyResult<SafetyData> {
        if (!req.isMapView) return SafetyResult.Empty
        if (clock() < quietUntil) return SafetyResult.Failed
        val crimes = crimes(req)
        if (crimes == null) {
            quietUntil = clock() + REFUSED_WAIT_MS
            return SafetyResult.Failed
        }
        val records = crimes.mapNotNull { (it as? JsonObject)?.let(::recordOf) }
        if (records.isEmpty()) return SafetyResult.Empty
        return SafetyResult.Data(
            PointData(id, records, req.window.periodLabel(), monthsCovered = 1, truncated = crimes.size >= LIMIT, tracked = TRACKED),
        )
    }

    /** The pins around the view's center, or null when the site did not give them. */
    private suspend fun crimes(req: SafetyRequest): JsonArray? {
        val page = fetcher.get(PAGE) ?: return null
        val key = KEY.find(page)?.groupValues?.get(1) ?: return null
        val header = SCRIPT.findAll(page).firstNotNullOfOrNull { script ->
            fetcher.get(script.groupValues[1])?.let { HEADER.find(it) }?.groupValues?.get(1)
        } ?: return null
        val radius = (req.radiusM / 110_574.0).coerceAtMost(MAX_RADIUS_DEG)
        val url = "https://spotcrime.com/crimes.json?lat=%.4f&lon=%.4f&radius=%.3f".format(Locale.ROOT, req.center.lat, req.center.lng, radius)
        return fetcher.get(url, mapOf(header to key))?.let { parseObject(it) }?.get("crimes") as? JsonArray
    }

    private fun recordOf(o: JsonObject): CrimeRecord? {
        val offense = OffenceMapper.map(o.s("type") ?: return null)?.takeIf { it.category in TRACKED } ?: return null
        val at = try {
            LocalDateTime.parse(o.s("date") ?: return null, DATE)
        } catch (e: DateTimeException) {
            return null
        }
        return CrimeRecord(
            o["lat"].dbl() ?: return null, o["lon"].dbl() ?: return null, offense.category, at.toLocalDate().toEpochDay(),
            at.hour.takeIf { it != 0 || at.minute != 0 }, offense.weapon,
        )
    }

    companion object {
        const val ID = "spotcrime"
        const val PAGE = "https://spotcrime.com/map"
        const val LIMIT = 50
        const val MAX_RADIUS_DEG = 0.05
        const val REFUSED_WAIT_MS = 60 * 60_000L
        private val KEY = Regex("data-api-key=\"([^\"]+)\"")
        private val SCRIPT = Regex("src=\"(https://[^\"]+cloudfront[^\"]+\\.js[^\"]*)\"")
        private val HEADER = Regex("\"(Spotcrime-API-\\w+)\":", RegexOption.IGNORE_CASE)
        private val DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy hh:mm a", Locale.US)
        val TRACKED = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY)

        /** The feed has no city total and gives no figure for a place, so no baseline is asked of it. */
        val profiles: List<SafetyProfile> by lazy {
            UsTownAreas.read(ID).map { SafetyProfile("$ID-${it.id}", it.name, it.residents, it.boxes, ID, fixedBaseline = true) }
        }
    }
}
