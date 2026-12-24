package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.time.LocalDate

/**
 * United States and Canada point sources that need no new generic machinery: one config row each for
 * the [SocrataSource] / [ArcGisSource] portals, none of which asks for a key. New classes live here only where the portal needs it:
 * [BostonSource] (CKAN datastore SQL), [PhiladelphiaSource] (CARTO SQL) and [MultiArcGisSource] (cities split over
 * one ArcGIS layer per year: Washington DC). A US place without a feed reads the bundled FBI tables ([UsAgencies]).
 *
 * Privacy-hidden types are never counted: Sacramento hides domestic-violence assault locations and
 * Raleigh hides sex-offence and child-abuse locations, so those rows are excluded server-side (see the
 * extraWhere clauses) from both the local query and the city totals; Columbus rows that are not
 * placed at all (IsMapped = 'No') are excluded the same way. Boston rows without coordinates (~10%
 * across types, not type-targeted) are skipped in the load and left out of the totals too.
 * Every other source below returns a location for every mapped row it publishes (checked in a
 * 1,500-row window sample per source).
 */
private const val NA_VR = "VIOLENCE,ROBBERY,VEHICLE"
private val TRACKED_VRV = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE)

/** One Socrata table per US city point feed. */
internal object NorthAmericaTables {
    fun lapd() = SocrataTable(
        "data.lacity.org", "k7nn-b2ep", "date_occ", "hndrdth_lat", "hndrdth_lon", null,
        listOf("nibr_description"), null, numericBox = true, codeField = "nibr_code",
    )

    // The table's `signal` is what the caller reported ("MAJOR DIST (VIOLENCE)"), not the offense, so it is not read.
    fun dallas() = SocrataTable(
        "www.dallasopendata.com", "qv6i-rri7", "date1", "latitude", "longitude", "geocoded_column",
        listOf("offincident"), "time1", pointCoords = true, reportField = "incidentnum", codeField = "nibrs_code",
    )

    fun kcmo() = SocrataTable(
        "data.kcmo.org", "f7wj-ckmw", "from_date", "latitude", "longitude", "location",
        listOf("offense", "description"), "from_time", pointCoords = true, reportField = "report", codeField = "ibrs",
    )

    fun cincinnati() = SocrataTable(
        "data.cincinnati-oh.gov", "t9kw-3jfx", "eventdate", "lat_x", "lon_x", null,
        listOf("starscategory", "starscategorytype"), null, numericBox = true, reportField = "reportnumber",
    )

    fun batonRouge() = SocrataTable(
        "data.brla.gov", "pbin-pcm7", "charge_date", "latitude", "longitude", "geolocation",
        listOf("offense_description", "statute_description"), reportField = "incident_number",
    )
}

/** One ArcGIS layer per US/Canadian city point feed. */
internal object NorthAmericaLayers {
    fun ottawa() = ArcGisLayer(
        "https://services7.arcgis.com/2vhcNzw0NfUwAD3d/arcgis/rest/services/CrimeMap_YTD/FeatureServer/8",
        "Occurred_Date", listOf("Offence_Summary", "Offence_Category"), "Occurred_Hour",
        tracked = TRACKED_VRV, hhmmHour = true,
    )

    fun york() = ArcGisLayer(
        "https://services8.arcgis.com/lYI034SQcOoxRCR7/arcgis/rest/services/Occurrence/FeatureServer/0",
        "rep_date", listOf("case_type_pubtrans", "occ_type"), "time_est",
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun windsor() = ArcGisLayer(
        "https://services5.arcgis.com/QFS1kYToUwENLBg0/arcgis/rest/services/Incident_Reporting/FeatureServer/0",
        "incident_date", listOf("category"),
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS),
    )

    fun minneapolis() = ArcGisLayer(
        "https://services.arcgis.com/afSMGVsC7QlRK1kZ/arcgis/rest/services/Police_Incidents_Last_2Years/FeatureServer/0",
        "reportedDateTime", listOf("offense", "description"), "reportedTime",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.BIKE_THEFT, SafetyCategory.THEFT_PERSON,
        ), hhmmHour = true,
    )

    fun detroit() = ArcGisLayer(
        "https://services2.arcgis.com/qvkbeam7Wirps6zC/arcgis/rest/services/RMS_Crime_Incidents/FeatureServer/0",
        "incident_occurred_at", listOf("offense_category", "offense_description"), "incident_hour_of_day",
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun charlotte() = ArcGisLayer(
        "https://gis.charlottenc.gov/arcgis/rest/services/CMPD/CMPDIncidents/MapServer/0",
        "DATE_INCIDENT_BEGAN", listOf("HIGHEST_NIBRS_DESCRIPTION"),
        // Only the offences with a category, a third of the rows: the server takes about ten seconds for a page of 2,500.
        extraWhere = "HIGHEST_NIBRS_CODE IN ('09A','09B','09C','100','11A','11B','11C','120','13A','13B','23A','23B','23F','23G','240','36B','520')",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
        pageSize = 2_500, codeField = "HIGHEST_NIBRS_CODE",
    )

    fun lasVegas() = ArcGisLayer(
        "https://services.arcgis.com/jjSk6t82vIntwDbs/arcgis/rest/services/Weekly_Public_Crimes/FeatureServer/0",
        "ReportedOn", listOf("Offense", "OffenseCategory"),
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
    )

    fun halton() = ArcGisLayer(
        "https://services2.arcgis.com/o1LYr96CpFkfsDJS/arcgis/rest/services/Crime_Map/FeatureServer/0",
        "DATE", listOf("DESCRIPTION"),
        tracked = setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS),
    )

    fun sacramento() = ArcGisLayer(
        "https://services5.arcgis.com/54falWtcpty3V47Z/arcgis/rest/services/Police_Crime_3Years/FeatureServer/0",
        "Occurrence_Date_UTC", listOf("Offense_Ext", "Offense_Category", "Description"), null,
        // The service hides locations for domestic-violence assaults (and publishes no location for
        // information reports): those rows are dropped here and in the city totals alike.
        "NOT (Description LIKE '%SPOUSE%' OR Description LIKE '%COHAB%' OR Description LIKE '%DOMESTIC VIOLENCE%' OR Description LIKE '%243(E)(1)%')",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
        codeField = "Offense_Code",
    )

    fun columbus() = ArcGisLayer(
        "https://services1.arcgis.com/9yy6msODkIBzkUXU/arcgis/rest/services/Police_Incident_Reports/FeatureServer/0",
        "OccurredOn", listOf("GeneralSubject", "ColumbusSubject"), null,
        "IsMapped = 'Yes'",
        tracked = TRACKED_VRV,
    )

    fun omaha() = ArcGisLayer(
        "https://services1.arcgis.com/tIBLyYZX96jUntYm/arcgis/rest/services/Omaha_Police_Incident_Data_(View)/FeatureServer/0",
        "dteMidpoint", listOf("NIBRSCategory"),
        tracked = TRACKED_VRV,
    )

    fun nashville() = ArcGisLayer(
        "https://services2.arcgis.com/HdTo6HJqh92wn4D8/arcgis/rest/services/Metro_Nashville_Police_Department_Incidents_view/FeatureServer/0",
        "Incident_Occurred", listOf("Offense_Description", "Weapon_Description"),
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON),
        reportField = "Incident_Number", codeField = "Offense_NIBRS",
    )

    fun tampa() = ArcGisLayer(
        "https://services1.arcgis.com/IbNXlmt2RVVRCZ6M/arcgis/rest/services/crimes_public_365days/FeatureServer/0",
        "occurfrdate", listOf("nibrsdesc"), "reporthour",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON,
        ), priorYearSupported = false, codeField = "nibrscode",
    )

    fun raleigh() = ArcGisLayer(
        "https://services.arcgis.com/v400IkDOw1ad7Yad/arcgis/rest/services/Police_Incidents/FeatureServer/0",
        "reported_date", listOf("crime_category", "crime_description"), "reported_hour",
        // The service hides locations for sex offences and child abuse: those rows are dropped here
        // and in the city totals alike (miscellaneous non-offences are unmapped anyway).
        "crime_category <> 'SEX OFFENSES' AND crime_description NOT LIKE '%Child Abuse%'",
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
    )

    fun cleveland() = ArcGisLayer(
        "https://services3.arcgis.com/dty2kHktVXHrqO8i/arcgis/rest/services/Crime_Incidents_P1RMS/FeatureServer/0",
        "OffenseDate", listOf("StatDesc", "IncidentDesc"), "HourofDay",
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun memphis() = ArcGisLayer(
        "https://services2.arcgis.com/saWmpKJIUAjyyNVc/arcgis/rest/services/MPD_Public_Safety_Incidents/FeatureServer/0",
        "Offense_Datetime", listOf("UCR_Category", "UCR_Description"),
        tracked = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS),
    )

    fun baltimore() = ArcGisLayer(
        "https://services1.arcgis.com/UWYHeuuJISiGmgXx/arcgis/rest/services/NIBRS_GroupA_Crime_Data/FeatureServer/0",
        "CrimeDateTime", listOf("Description"),
        tracked = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        ),
        reportField = "CCNumber", codeField = "CrimeCode",
    )

    fun dc2025() = ArcGisLayer(
        "https://maps2.dcgis.dc.gov/dcgis/rest/services/FEEDS/MPD/FeatureServer/7",
        "REPORT_DAT", listOf("OFFENSE"),
        tracked = TRACKED_VRV, year = 2025,
    )

    fun dc2026() = ArcGisLayer(
        "https://maps2.dcgis.dc.gov/dcgis/rest/services/FEEDS/MPD/FeatureServer/41",
        "REPORT_DAT", listOf("OFFENSE"),
        tracked = TRACKED_VRV, year = 2026,
    )
}

/**
 * Boston, point level: the police department's "Crime Incident Reports - 2023 to Present" CKAN
 * datastore (keyless `datastore_search_sql` POST, like Montreal's). Rows carry an occurrence
 * timestamp, a text hour, text coordinates and a SHOOTING flag ("1" marks the record weapon-involved).
 * About one row in ten has no coordinates (evenly across offence types); those rows
 * cannot be placed and are left out of the city totals as well. Categories: assaults and sex
 * offences = violence, robbery, auto and larceny-from-vehicle theft = vehicle, bike theft.
 */
class BostonSource(
    private val fetcher: SafetyFetcher,
    private val resourceId: String = RESOURCE,
) : SafetySource {
    override val id = "boston"
    override val attribution = "City of Boston open data, Boston Police crime incident reports"

    private fun box(req: SafetyRequest): String {
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * kotlin.math.cos(Math.toRadians(req.center.lat.coerceIn(-85.0, 85.0))))
        fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
        // Both columns are text of a fixed width, and the portal allows no cast of an empty one: a text range, reversed for the negative longitudes.
        return "\"Lat\" >= '${f(req.center.lat - dLat)}' AND \"Lat\" <= '${f(req.center.lat + dLat)}'" +
            " AND \"Long\" >= '${f(req.center.lng + dLng)}' AND \"Long\" <= '${f(req.center.lng - dLng)}'"
    }

    private fun dates(from: LocalDate, to: LocalDate) = "\"OCCURRED_ON_DATE\" >= '$from' AND \"OCCURRED_ON_DATE\" < '${to.plusDays(1)}'"

    private suspend fun <T : Any> query(sql: String, read: (JsonObject) -> T?): List<T?>? = fetcher.ckanSql(ENDPOINT, sql, read)

    fun sql(req: SafetyRequest): String =
        "SELECT \"OFFENSE_DESCRIPTION\",\"OCCURRED_ON_DATE\",\"Lat\",\"Long\",\"HOUR\",\"SHOOTING\" FROM \"$resourceId\" " +
            "WHERE ${dates(req.firstDay, req.window.end)} AND ${box(req)} " +
            "ORDER BY \"OCCURRED_ON_DATE\" DESC LIMIT $LIMIT"

    private fun recordOf(o: JsonObject): CrimeRecord? {
        val m = OffenceMapper.map(o.s("OFFENSE_DESCRIPTION") ?: return null) ?: return null
        val lat = o.s("Lat")?.trim()?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: return null
        val lng = o.s("Long")?.trim()?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: return null
        val day = isoDay(o.s("OCCURRED_ON_DATE")) ?: return null
        val hour = o.s("HOUR")?.trim()?.toIntOrNull()?.takeIf { it in 1..23 }
        val weapon = o.s("SHOOTING")?.trim() == "1" || m.weapon
        return CrimeRecord(lat, lng, m.category, day, hour, weapon)
    }

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    private val spans = FeedSpans(
        newest = { upTo -> query("SELECT max(\"OCCURRED_ON_DATE\") AS d FROM \"$resourceId\" WHERE \"OCCURRED_ON_DATE\" < '${upTo.plusDays(1)}'") { isoDay(it.s("d")) }?.firstOrNull()?.let { LocalDate.ofEpochDay(it) } },
        count = { from, to -> query("SELECT count(*) AS n FROM \"$resourceId\" WHERE ${dates(from, to)}") { it["n"].dbl()?.toInt() }?.firstOrNull() },
    )

    override suspend fun loadResult(req: SafetyRequest) = spans.load(req, ::ask)

    private suspend fun ask(req: SafetyRequest): SafetyResult<SafetyData> {
        val rows = query(sql(req), ::recordOf) ?: return SafetyResult.Failed
        val records = rows.filterNotNull()
        if (records.isEmpty()) return SafetyResult.Empty
        val truncated = rows.size >= LIMIT
        return SafetyResult.Data(
            PointData(
                id, records, req.window.periodLabel(),
                monthsCovered = 12, priorYearCovered = !truncated && !req.isMapView, truncated = truncated, tracked = TRACKED,
            ),
        )
    }

    override suspend fun cityTotals(window: SafetyWindow) = spans.totals(window, ::totalsIn)

    private suspend fun totalsIn(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val sql = "SELECT \"OFFENSE_DESCRIPTION\", count(*) AS n FROM \"$resourceId\" " +
            "WHERE ${dates(window.currentStart, window.end)} AND \"Lat\" IS NOT NULL AND \"Lat\" <> '' AND \"Lat\" <> '0' " +
            "GROUP BY \"OFFENSE_DESCRIPTION\" ORDER BY n DESC LIMIT $LIMIT"
        return query(sql) { countOf(it, "OFFENSE_DESCRIPTION") }?.let(::sumByCategory)
    }

    companion object {
        const val ENDPOINT = "https://data.boston.gov/api/3/action/datastore_search_sql"
        const val RESOURCE = "b973d8cb-eeb2-4e7e-99da-c92938efc9c0"
        /** The most rows a CKAN portal returns for one question. */
        const val LIMIT = 32_000
        val TRACKED = setOf(
            SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT,
            SafetyCategory.WEAPONS, SafetyCategory.THEFT_PERSON,
        )
    }
}

/**
 * Philadelphia, point level: the city's own incident table on its keyless CARTO SQL service. It answers a year within 12 km
 * (about 60,000 rows) in 3 seconds, where the ArcGIS copy of the table takes 25 for each 16,000. Only the labels with a
 * category are asked for ([LABELS]); general theft is not one of them. A row without a point is left out of the city totals too.
 */
class PhiladelphiaSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "philadelphia"
    override val attribution = "City of Philadelphia, police incidents part 1 and 2"

    @Serializable
    private class Reply<T>(val rows: List<T>? = null)

    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun <T : Any> query(sql: String, read: (JsonObject) -> T?): List<T?>? {
        val serializer = Reply.serializer(EachObject(read))
        return fetcher.stream("$ENDPOINT?q=${enc(sql)}") { SAFETY_JSON.decodeFromStream(serializer, it.inputStream()) }?.rows
    }

    private fun where(from: LocalDate, to: LocalDate) =
        "dispatch_date >= '$from' AND dispatch_date <= '$to' AND text_general_code IN (${LABELS.joinToString(",") { "'$it'" }})"

    fun sql(req: SafetyRequest): String {
        fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
        return "SELECT dispatch_date,hour,text_general_code,point_x,point_y FROM $TABLE WHERE ${where(req.firstDay, req.window.end)} AND " +
            "ST_DWithin(the_geom::geography,ST_SetSRID(ST_Point(${f(req.center.lng)},${f(req.center.lat)}),4326)::geography,${req.radiusM}) " +
            "ORDER BY dispatch_date DESC LIMIT $LIMIT"
    }

    private fun recordOf(o: JsonObject): CrimeRecord? {
        val m = OffenceMapper.map(o.s("text_general_code") ?: return null) ?: return null
        val lat = o["point_y"].dbl() ?: return null
        val lng = o["point_x"].dbl() ?: return null
        return CrimeRecord(lat, lng, m.category, isoDay(o.s("dispatch_date")) ?: return null, parseHour(o["hour"]), m.weapon)
    }

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    private val spans = FeedSpans(
        newest = { upTo -> query("SELECT max(dispatch_date) AS d FROM $TABLE WHERE dispatch_date <= '$upTo'") { isoDay(it.s("d")) }?.firstOrNull()?.let { LocalDate.ofEpochDay(it) } },
        count = { from, to -> query("SELECT count(*) AS n FROM $TABLE WHERE ${where(from, to)}") { it["n"].dbl()?.toInt() }?.firstOrNull() },
    )

    override suspend fun loadResult(req: SafetyRequest) = spans.load(req, ::ask)

    private suspend fun ask(req: SafetyRequest): SafetyResult<SafetyData> {
        val rows = query(sql(req), ::recordOf) ?: return SafetyResult.Failed
        val records = rows.filterNotNull()
        if (records.isEmpty()) return SafetyResult.Empty
        val truncated = rows.size >= LIMIT
        return SafetyResult.Data(
            PointData(
                id, records, req.window.periodLabel(),
                monthsCovered = 12, priorYearCovered = !truncated && !req.isMapView, truncated = truncated, tracked = TRACKED,
            ),
        )
    }

    override suspend fun cityTotals(window: SafetyWindow) = spans.totals(window, ::totalsIn)

    private suspend fun totalsIn(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val sql = "SELECT text_general_code,count(*) AS n FROM $TABLE WHERE ${where(window.currentStart, window.end)} " +
            "AND the_geom IS NOT NULL GROUP BY text_general_code"
        return query(sql) { countOf(it, "text_general_code") }?.let(::sumByCategory)
    }

    companion object {
        const val ENDPOINT = "https://phl.carto.com/api/v2/sql"
        const val TABLE = "incidents_part1_part2"
        const val LIMIT = 100_000
        val LABELS = listOf(
            "Homicide - Criminal", "Rape", "Other Sex Offenses (Not Commercialized)", "Aggravated Assault Firearm",
            "Aggravated Assault No Firearm", "Other Assaults", "Robbery Firearm", "Robbery No Firearm", "Weapon Violations",
            "Motor Vehicle Theft", "Theft from Vehicle",
        )
        val TRACKED = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS)
    }
}

/**
 * Cities whose ArcGIS feed is split over one layer per year (Washington DC). [layers] are the years known when this was
 * written. Another year's layer is found by its name in the service's own list ("Crime Incidents - 2027"), because the
 * layer numbers follow no order. A year of the last twelve months that has no layer yet lowers the months covered.
 */
class MultiArcGisSource(
    override val id: String,
    override val attribution: String,
    private val fetcher: SafetyFetcher,
    private val layers: List<ArcGisLayer>,
    private val priorStartMin: LocalDate? = null,
) : SafetySource {
    private val one = ArcGisSource(id, attribution, fetcher, layers.first())
    @Volatile private var listed: Map<Int, ArcGisLayer> = emptyMap()

    /** The layers for the years [from]..[to], newest first; a year the service does not list is left out. Null when the list was needed and failed. */
    private suspend fun layersFor(from: LocalDate, to: LocalDate): List<ArcGisLayer>? {
        val years = (to.year downTo from.year).toList()
        fun known(year: Int) = layers.firstOrNull { it.year == year } ?: listed[year]
        if (years.any { known(it) == null }) listed = listLayers() ?: return null
        return years.mapNotNull { known(it) }
    }

    private suspend fun listLayers(): Map<Int, ArcGisLayer>? {
        val like = layers.first()
        val service = like.url.substringBeforeLast('/')
        val list = fetcher.get("$service?f=json")?.let { parseObject(it) }?.get("layers") as? JsonArray ?: return null
        return list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val year = o.s("name")?.let { YEAR_LAYER.find(it) }?.groupValues?.get(1)?.toInt() ?: return@mapNotNull null
            val number = o.s("id") ?: return@mapNotNull null
            year to ArcGisLayer("$service/$number", like.dateField, like.textFields, like.hourField, like.extraWhere, like.tracked, year = year)
        }.toMap()
    }

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    override suspend fun loadResult(req: SafetyRequest): SafetyResult<SafetyData> {
        val end = req.window.end
        val from = if (priorStartMin == null) req.firstDay else maxOf(req.firstDay, minOf(priorStartMin, req.window.currentStart))
        val used = layersFor(from, end) ?: return SafetyResult.Failed
        val records = ArrayList<CrimeRecord>()
        var truncated = false
        for (layer in used) {
            val (rows, capped) = one.pageLayer(layer, from, end, req) ?: return SafetyResult.Failed
            records += rows
            truncated = capped
            if (capped) break // older years would leave a hole after the day this one reaches
        }
        if (records.isEmpty()) return SafetyResult.Empty
        val missingMonths = if (used.none { it.year == end.year }) end.monthValue else 0
        return SafetyResult.Data(
            PointData(
                id, records, req.window.periodLabel(), monthsCovered = 12 - missingMonths.coerceAtMost(11),
                priorYearCovered = !truncated && !req.isMapView && from == req.window.priorStart && used.any { it.year == from.year },
                truncated = truncated, tracked = layers.flatMap { it.tracked }.toSet(),
            ),
        )
    }

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val totals = HashMap<SafetyCategory, Int>()
        for (layer in layersFor(window.currentStart, window.end) ?: return null) {
            (one.totalsOf(layer, window) ?: return null).forEach { (c, n) -> totals.merge(c, n, Int::plus) }
        }
        return totals.ifEmpty { null }
    }

    private companion object {
        val YEAR_LAYER = Regex("""^Crime Incidents - (20\d\d)$""")
    }
}
