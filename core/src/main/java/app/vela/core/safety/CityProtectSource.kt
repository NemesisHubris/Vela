package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.put
import java.time.LocalDate
import kotlin.math.cos

/**
 * US police agencies that publish through cityprotect.com (the site's own map call, no key, no account): dated reports with a block-level
 * point, up to 12 months back, newest first. Nothing is bundled. Times are in UTC with no word on the agency's own zone, so no hour is given.
 *
 * The map also lists traffic stops, patrols, medical calls and fires. They have types of their own, so only the crime types
 * in [CATEGORIES] are asked for. Agencies file other rows under a crime type as well, such as disturbances, checks on registered
 * offenders and indecent exposure: [NOT_A_CRIME] drops them, and a report listed twice (the call and the report made from it share a case number) counts once per category.
 */
class CityProtectSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = ID
    override val attribution = "CityProtect, police agency data"

    @Serializable private class Reply(val result: Result? = null)
    @Serializable private class Result(val list: Rows? = null)
    @Serializable private class Rows(val incidents: List<Row>? = null)
    @Serializable private class Point(val coordinates: List<Double> = emptyList())

    @Serializable
    private class Row(
        val ccn: String? = null, val customerId: String? = null, val date: String? = null, val incidentType: String? = null,
        val parentIncidentTypeId: Int? = null, val location: Point? = null,
    )

    private class Reports(val records: List<CrimeRecord>, val cut: Boolean)

    internal fun body(south: Double, west: Double, north: Double, east: Double, from: LocalDate, to: LocalDate, offset: Int): String {
        fun corner(lng: Double, lat: Double) = JsonArray(listOf(JsonPrimitive(lng), JsonPrimitive(lat)))
        val ring = JsonArray(listOf(corner(west, south), corner(east, south), corner(east, north), corner(west, north), corner(west, south)))
        return buildJsonObject {
            put("limit", PAGE)
            put("offset", offset)
            put("geoJson", buildJsonObject { put("type", "Polygon"); put("coordinates", buildJsonArray { add(ring) }) })
            put("projection", false)
            // Every value here has to be text, the numbers too.
            put("propertyMap", buildJsonObject {
                put("fromDate", "${from}T00:00:00.000Z")
                put("toDate", "${to}T23:59:59.999Z")
                put("pageSize", PAGE.toString())
                put("parentIncidentTypeIds", CATEGORIES.keys.joinToString(","))
                put("zoomLevel", "13")
                put("latitude", ((south + north) / 2).toString())
                put("longitude", ((west + east) / 2).toString())
                put("days", "1,2,3,4,5,6,7")
                put("startHour", "0")
                put("endHour", "24")
                put("timezone", "+00:00")
                put("relativeDate", "custom")
            })
        }.toString()
    }

    private fun recordOf(row: Row): CrimeRecord? {
        val category = CATEGORIES[row.parentIncidentTypeId] ?: return null
        val text = row.incidentType.orEmpty()
        if (NOT_A_CRIME.containsMatchIn(text)) return null
        if (category == SafetyCategory.ROBBERY && BURGLARY.containsMatchIn(text)) return null // some agencies file burglaries as robbery
        val (lng, lat) = row.location?.coordinates?.takeIf { it.size == 2 } ?: return null
        val weapon = row.parentIncidentTypeId == DEADLY_WEAPON || OffenceMapper.map(text)?.weapon == true
        return CrimeRecord(lat, lng, category, isoDay(row.date) ?: return null, null, weapon)
    }

    /** The reports in a box, newest first; null when a page fails. */
    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun reports(south: Double, west: Double, north: Double, east: Double, window: SafetyWindow): Reports? {
        val records = ArrayList<CrimeRecord>()
        val counted = HashSet<Triple<String?, String, SafetyCategory>>()
        var offset = 0
        repeat(MAX_PAGES) {
            val body = body(south, west, north, east, firstDay(window), window.end, offset)
            val rows = fetcher.stream(URL, body = body) { SAFETY_JSON.decodeFromStream(Reply.serializer(), it.inputStream()) }?.result?.list?.incidents ?: return null
            for (row in rows) {
                val record = recordOf(row) ?: continue
                if (row.ccn == null || counted.add(Triple(row.customerId, row.ccn, record.category))) records += record
            }
            if (rows.size < PAGE) return Reports(records, cut = false)
            // A reply holds [PAGE] rows more than the offset asked for, so the next one starts after the rows read.
            offset += rows.size
        }
        return Reports(records, cut = true)
    }

    /** The service refuses a first day more than 12 months back. */
    private fun firstDay(window: SafetyWindow): LocalDate = maxOf(window.currentStart, window.end.minusDays(364))

    /** What the agency at a place publishes. Several leave out assaults or vehicle thefts, which has to read as not tracked and never as none. */
    private fun trackedAt(center: LatLng): Set<SafetyCategory> = towns.firstOrNull { it.contains(center) }?.tracked ?: TRACKED

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    override suspend fun loadResult(req: SafetyRequest): SafetyResult<SafetyData> {
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * cos(Math.toRadians(req.center.lat)))
        val found = reports(req.center.lat - dLat, req.center.lng - dLng, req.center.lat + dLat, req.center.lng + dLng, req.window) ?: return SafetyResult.Failed
        if (found.records.isEmpty()) return SafetyResult.Empty
        return SafetyResult.Data(
            PointData(
                id, found.records, req.window.periodLabel(), monthsCovered = MONTHS, truncated = found.cut,
                currentFromDay = firstDay(req.window).toEpochDay(), tracked = trackedAt(req.center),
            ),
        )
    }

    override fun baselineKey(center: LatLng): String = SurroundingArea.key(center)

    override suspend fun localBaseline(center: LatLng, window: SafetyWindow, exposure: ExposureSource?): CityBaseline? {
        val cell = SurroundingArea.cellOf(center)
        val halfLng = SurroundingArea.halfLng(cell)
        val found = reports(cell.lat - SurroundingArea.HALF, cell.lng - halfLng, cell.lat + SurroundingArea.HALF, cell.lng + halfLng, window) ?: return null
        if (found.cut) return null
        return SurroundingArea.baseline(cell, found.records.groupingBy { it.category }.eachCount(), trackedAt(center), MONTHS, exposure)
    }

    companion object {
        const val ID = "cityprotect"
        const val URL = "https://ce-portal-service.commandcentral.com/api/v1.0/public/incidents"
        const val PAGE = 2_000
        const val MAX_PAGES = 3 // 14,000 rows
        const val MONTHS = 12
        private const val DEADLY_WEAPON = 150

        /** The service's own incident types that are a crime with a category here. */
        internal val CATEGORIES: Map<Int, SafetyCategory> = mapOf(
            148 to SafetyCategory.VIOLENCE, // sexual assault
            149 to SafetyCategory.VIOLENCE, // assault
            DEADLY_WEAPON to SafetyCategory.VIOLENCE,
            8 to SafetyCategory.VIOLENCE, 97 to SafetyCategory.VIOLENCE, // sexual offenses
            104 to SafetyCategory.VIOLENCE, // homicide
            165 to SafetyCategory.VIOLENCE, // kidnapping
            98 to SafetyCategory.ROBBERY,
            99 to SafetyCategory.VEHICLE, // theft of a vehicle
            101 to SafetyCategory.VEHICLE, // theft from a vehicle
        )
        internal val NOT_A_CRIME = Regex(
            """traffic|crash|medical|ambulance|welfare|\bassist|disturbance|disorder|suspicious|alarm|patrol|follow.?up|unfounded|\binfo(rmation)?\b|recovered|regist(ration|ry)|pornogra|obscen|expos""",
            RegexOption.IGNORE_CASE,
        )
        internal val BURGLARY = Regex("""^(?!.*robbery).*burglary""", RegexOption.IGNORE_CASE)
        val TRACKED = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE)

        private val towns by lazy { UsTownAreas.read(ID) }
        val profiles: List<SafetyProfile> by lazy { UsTownAreas.profiles(ID, ID) }
    }
}
