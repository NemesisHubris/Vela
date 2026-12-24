package app.vela.core.safety

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import okio.BufferedSource
import java.time.LocalDate

/** The map asks for a wider circle than a place's sheet does. */
internal val SafetyRequest.isMapView: Boolean get() = radiusM > SAFETY_RADIUS_M

/** The first day to ask a source for: a place's sheet compares with the year before, the map draws only the last year. */
internal val SafetyRequest.firstDay: LocalDate get() = if (isMapView) window.currentStart else window.priorStart

/** For a source that answered: its data, or [SafetyResult.Empty] when it had none for the place. */
internal fun SafetyData?.orEmptyResult(): SafetyResult<SafetyData> = this?.let { SafetyResult.Data(it) } ?: SafetyResult.Empty

/** Turns each object of a large JSON list into [read]'s value as it arrives, so the list is never held as JSON. */
internal class EachObject<T>(private val read: (JsonObject) -> T?) : KSerializer<T?> {
    override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor
    override fun deserialize(decoder: Decoder): T? = read(decoder.decodeSerializableValue(JsonObject.serializer()))
    override fun serialize(encoder: Encoder, value: T?) = throw UnsupportedOperationException("read only")
}

@Serializable
private class CkanReply<T>(val success: Boolean = true, val result: CkanResult<T>? = null)

@Serializable
private class CkanResult<T>(val records: List<T>? = null)

/** One question to a CKAN portal's SQL endpoint, which takes a JSON POST only; null when it fails. */
@OptIn(ExperimentalSerializationApi::class)
internal suspend fun <T : Any> SafetyFetcher.ckanSql(endpoint: String, sql: String, read: (JsonObject) -> T?): List<T?>? {
    val serializer = CkanReply.serializer(EachObject(read))
    val body = buildJsonObject { put("sql", sql) }.toString()
    return stream(endpoint, body = body) { SAFETY_JSON.decodeFromStream(serializer, it.inputStream()) }?.takeIf { it.success }?.result?.records
}

/** A grouped count row: the category of its [label] column and its `n`. */
internal fun countOf(o: JsonObject, label: String): Pair<SafetyCategory, Int>? {
    val m = OffenceMapper.map(o.s(label) ?: return null) ?: return null
    return m.category to (o["n"].dbl()?.toInt() ?: return null)
}

internal fun sumByCategory(counts: List<Pair<SafetyCategory, Int>?>): Map<SafetyCategory, Int>? =
    counts.filterNotNull().groupingBy { it.first }.fold(0) { sum, (_, n) -> sum + n }.ifEmpty { null }

/**
 * One Socrata table of offences with point coordinates. [textFields] are joined and run through [OffenceMapper];
 * [locationField] is the point column `within_circle` reads (null when the table only has text latitude/longitude
 * columns, then a bounding box compared as text is used, exact because the digits before the point have a fixed
 * length within one city and a city's box never straddles the equator or the prime meridian; the scorer applies the exact distance); [timeField] is a separate "HH:MM:SS" column when the
 * date column has no time of day (otherwise the hour comes from the date's own time); [numericBox] is true when the
 * latitude/longitude columns are Socrata numbers (then the box compares numerically, low <= high, instead of the
 * text comparison text columns need for negative longitudes); [pointCoords] is true when the coordinates live
 * only inside the point column itself (then that column is asked for and each row's point object is read, {"latitude","longitude"} or
 * GeoJSON {"coordinates":[lng,lat]}, instead of the [latField]/[lngField] columns); [reportField] is the report number of a table
 * with a row for every person or offense in a report: a report then counts once per category; [codeField] is a NIBRS offense code column, which
 * decides the category before the words do ([OffenceMapper.map]).
 */
class SocrataTable(
    val domain: String,
    val id: String,
    val dateField: String,
    val latField: String,
    val lngField: String,
    val locationField: String?,
    val textFields: List<String>,
    val timeField: String? = null,
    val numericBox: Boolean = false,
    val pointCoords: Boolean = false,
    val reportField: String? = null,
    val codeField: String? = null,
) {
    /** The columns that decide a row's category. */
    val labelFields get() = listOfNotNull(codeField) + textFields

    fun offence(o: JsonObject): MappedOffence? = OffenceMapper.map(codeField?.let { o.s(it) }, textFields.mapNotNull { o.s(it) }.joinToString(" "))
}

/**
 * Socrata open-data portals (NYC, Chicago, San Francisco, Seattle): `within_circle` over the 24 months before the
 * window end (12 for the map), one request per table. The tables of one city go from oldest to newest, e.g. NYC's historic
 * and year-to-date. The newest is asked first, and all must answer: a city with one table missing would be scored on part
 * of a year. Newest rows first, row cap [LIMIT]; a full page marks the data truncated (counts are then lower bounds and no
 * trend is drawn), and no table then adds rows from before the day the cut one reaches, so the days left have no hole.
 * No row at all is "no data here" (outside the force's area), never a quiet place.
 */
class SocrataSource(
    override val id: String,
    override val attribution: String,
    private val fetcher: SafetyFetcher,
    private val tables: List<SocrataTable>,
    private val tracked: Set<SafetyCategory> = ALL_CATEGORIES,
) : SafetySource {
    fun url(t: SocrataTable, req: SafetyRequest, from: LocalDate = req.firstDay): String {
        val coordinates = if (t.pointCoords) listOfNotNull(t.locationField) else listOf(t.latField, t.lngField)
        val sel = (listOf(t.dateField) + coordinates + t.labelFields + listOfNotNull(t.timeField, t.reportField)).distinct().joinToString(",")
        val where = spatial(t, req) + " AND ${t.dateField} >= '${from}T00:00:00' AND ${t.dateField} <= '${req.window.end}T23:59:59'"
        return "https://${t.domain}/resource/${t.id}.json?\$select=${enc(sel)}&\$where=${enc(where)}&\$order=${enc(t.dateField + " DESC")}&\$limit=$LIMIT"
    }

    private fun spatial(t: SocrataTable, req: SafetyRequest): String {
        val lat = req.center.lat
        val lng = req.center.lng
        fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
        if (t.locationField != null) return "within_circle(${t.locationField},${f(lat)},${f(lng)},${req.radiusM})"
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * kotlin.math.cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))))
        if (t.numericBox) return numericRange(t.latField, lat - dLat, lat + dLat) + " AND " + numericRange(t.lngField, lng - dLng, lng + dLng)
        return textRange(t.latField, lat - dLat, lat + dLat) + " AND " + textRange(t.lngField, lng - dLng, lng + dLng)
    }

    /** The rows of one table: [size] counts every row, [records] only the offences with a category. */
    private class Rows(val size: Int, val oldestDay: Long?, val records: List<CrimeRecord>)

    @OptIn(ExperimentalSerializationApi::class)
    private fun read(t: SocrataTable, body: BufferedSource): Rows {
        var size = 0
        var oldestDay: Long? = null
        val records = ArrayList<CrimeRecord>()
        val counted = HashSet<Pair<String, SafetyCategory>>()
        for (o in SAFETY_JSON.decodeToSequence(body.inputStream(), JsonObject.serializer(), DecodeSequenceMode.ARRAY_WRAPPED)) {
            size++
            val day = isoDay(o.s(t.dateField)) ?: continue
            oldestDay = minOf(day, oldestDay ?: day)
            val (lat, lng) = pointOf(o, t) ?: continue
            val m = t.offence(o) ?: continue
            val report = t.reportField?.let { o.s(it) }
            if (report != null && !counted.add(report to m.category)) continue
            val hour = t.timeField?.let { clockHour(o.s(it)) } ?: isoHour(o.s(t.dateField))
            records += CrimeRecord(lat, lng, m.category, day, hour, m.weapon)
        }
        return Rows(size, oldestDay, records)
    }

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    private val spans = FeedSpans(
        newest = { upTo ->
            tables.asReversed().firstNotNullOfOrNull { t ->
                val rows = fetcher.get(question(t, "max(${t.dateField}) as d", "${t.dateField} <= '${upTo}T23:59:59'"))?.let { parseArray(it) }
                isoDay((rows?.firstOrNull() as? JsonObject)?.s("d"))?.let { LocalDate.ofEpochDay(it) }
            }
        },
        count = { from, to -> tables.map { rowsIn(it, from, to) }.let { n -> if (null in n) null else n.sumOf { it!! } } },
    )

    private fun question(t: SocrataTable, select: String, where: String) =
        "https://${t.domain}/resource/${t.id}.json?\$select=${enc(select)}&\$where=${enc(where)}"

    private suspend fun rowsIn(t: SocrataTable, from: LocalDate, to: LocalDate): Int? {
        val rows = fetcher.get(question(t, "count(*) as n", "${t.dateField} >= '${from}T00:00:00' AND ${t.dateField} <= '${to}T23:59:59'"))?.let { parseArray(it) }
        return (rows?.firstOrNull() as? JsonObject)?.get("n").dbl()?.toInt()
    }

    override suspend fun loadResult(req: SafetyRequest) = spans.load(req, ::ask)

    private suspend fun ask(req: SafetyRequest): SafetyResult<SafetyData> {
        val records = ArrayList<CrimeRecord>()
        var cutDay: Long? = null
        for (t in tables.asReversed()) {
            val from = cutDay?.let { LocalDate.ofEpochDay(it) } ?: req.firstDay
            val rows = fetcher.stream(url(t, req, from)) { read(t, it) } ?: return SafetyResult.Failed
            records += rows.records
            if (rows.size >= LIMIT) cutDay = rows.oldestDay ?: cutDay
        }
        cutDay?.let { day -> records.removeAll { it.epochDay < day } }
        if (records.isEmpty()) return SafetyResult.Empty
        val truncated = cutDay != null
        return SafetyResult.Data(
            PointData(
                id, records, req.window.periodLabel(),
                monthsCovered = 12, priorYearCovered = !truncated && !req.isMapView, truncated = truncated, tracked = tracked,
            ),
        )
    }

    override suspend fun cityTotals(window: SafetyWindow) = spans.totals(window, ::totalsIn)

    private suspend fun totalsIn(window: SafetyWindow): Map<SafetyCategory, Int>? {
        val totals = HashMap<SafetyCategory, Int>()
        for (t in tables) {
            val grp = t.labelFields.joinToString(",")
            val where = "${t.dateField} >= '${window.currentStart}T00:00:00' AND ${t.dateField} <= '${window.end}T23:59:59'"
            val count = t.reportField?.let { "count(distinct $it)" } ?: "count(*)"
            val url = "https://${t.domain}/resource/${t.id}.json?\$select=${enc("$grp,$count as n")}&\$where=${enc(where)}&\$group=${enc(grp)}&\$limit=$LIMIT"
            val rows = fetcher.get(url)?.let { parseArray(it) } ?: return null
            for (e in rows) {
                val o = e as? JsonObject ?: continue
                val n = o["n"].dbl()?.toInt() ?: continue
                val m = t.offence(o) ?: continue
                totals.merge(m.category, n, Int::plus)
            }
        }
        return totals.ifEmpty { null }
    }

    companion object {
        const val LIMIT = 50_000
    }
}

/** One ArcGIS feature layer: the date is epoch milliseconds, [hourField] a string/number hour column when the layer has one, [extraWhere] a server-side filter that drops offence kinds no category uses (keeps the paged download small). [hhmmHour] is true when a numeric hour column is HHMM (Ottawa Occurred_Hour, Minneapolis reportedTime: 15 means 00:15, 0 is a placeholder); [priorYearSupported] is false when the layer never holds the prior year (Tampa's rolling-365-day layer); [pageSize] is the row cap of a server that counts rows without a point and then leaves them out, so the next page starts a full page on (null: it starts after the rows that came back); [year] is the one year the layer holds; [reportField] and [codeField] are the ones of [SocrataTable]: with a report number, the first label column alone must decide the category. */
class ArcGisLayer(
    val url: String,
    val dateField: String,
    val textFields: List<String>,
    val hourField: String? = null,
    val extraWhere: String? = null,
    val tracked: Set<SafetyCategory> = ALL_CATEGORIES,
    val hhmmHour: Boolean = false,
    val priorYearSupported: Boolean = true,
    val pageSize: Int? = null,
    val year: Int? = null,
    val reportField: String? = null,
    val codeField: String? = null,
) {
    val labelFields get() = listOfNotNull(codeField) + textFields

    fun offence(a: JsonObject): MappedOffence? = OffenceMapper.map(codeField?.let { a.s(it) }, textFields.mapNotNull { a.s(it) }.joinToString(" "))
}

/**
 * ArcGIS FeatureServer layers (Toronto, Denver): `query` with a point + distance filter and a date `where`, paged by
 * `resultOffset` up to [MAX_ROWS] rows, newest first; coordinates come back in WGS84 via `outSR=4326`. A hosted layer gives
 * [PAGE] rows a page with `resultType=standard`, in about the time of the 2,000 it gives without. The pages after the first
 * are asked [PARALLEL] at a time. A page that fails or answers an error after the first marks the data truncated.
 */
class ArcGisSource(
    override val id: String,
    override val attribution: String,
    private val fetcher: SafetyFetcher,
    private val layer: ArcGisLayer,
) : SafetySource {
    private fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)

    fun url(req: SafetyRequest, offset: Int): String =
        urlIn(layer, req, req.firstDay, req.window.end, offset)

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    private val spans = FeedSpans(
        newest = { upTo ->
            val stats = """[{"statisticType":"max","onStatisticField":"${layer.dateField}","outStatisticFieldName":"d"}]"""
            val where = "${layer.dateField} <= timestamp '$upTo 23:59:59'"
            val a = fetcher.get("${layer.url}/query?where=${enc(where)}&outStatistics=${enc(stats)}&returnGeometry=false&f=json")?.let { parseObject(it) }
                ?.let { (it["features"] as? JsonArray)?.firstOrNull() as? JsonObject }?.get("attributes") as? JsonObject
            a?.let { dayOf(it, "d") ?: dayOf(it, "D") }?.let(LocalDate::ofEpochDay)
        },
        count = { from, to -> countOf(dateWhereIn(layer, from, to)) },
    )

    private suspend fun countOf(where: String, distinct: String? = null): Int? {
        val what = distinct?.let { "&outFields=${enc(it)}&returnDistinctValues=true" } ?: ""
        return fetcher.get("${layer.url}/query?where=${enc(where)}$what&returnGeometry=false&returnCountOnly=true&f=json")
            ?.let { parseObject(it) }?.get("count").dbl()?.toInt()
    }

    override suspend fun loadResult(req: SafetyRequest) = spans.load(req, ::ask)

    private suspend fun ask(req: SafetyRequest): SafetyResult<SafetyData> {
        val (records, truncated) = pageLayer(layer, req.firstDay, req.window.end, req) ?: return SafetyResult.Failed
        if (records.isEmpty()) return SafetyResult.Empty
        return SafetyResult.Data(
            PointData(
                id, records, req.window.periodLabel(), monthsCovered = 12,
                priorYearCovered = !truncated && !req.isMapView && layer.priorYearSupported, truncated = truncated, tracked = layer.tracked,
            ),
        )
    }

    /** One reply. [features] has a null for a row with no point or no category, and is null itself in an error reply. */
    @Serializable
    private class Page<T>(val features: List<T>? = null, val exceededTransferLimit: Boolean = false)

    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun page(layer: ArcGisLayer, from: LocalDate, to: LocalDate, req: SafetyRequest, offset: Int): Page<Row?>? {
        val serializer = Page.serializer(EachObject { recordOf(layer, it) })
        return fetcher.stream(urlIn(layer, req, from, to, offset)) { SAFETY_JSON.decodeFromStream(serializer, it.inputStream()) }?.takeIf { it.features != null }
    }

    /** A report with its number, when the layer counts by report. */
    private class Row(val record: CrimeRecord, val report: String?)

    /** A date and time is a number of milliseconds, a date alone is "2026-11-30". */
    private fun dayOf(a: JsonObject, field: String): Long? = a[field].dbl()?.let { (it / DAY_MS).toLong() } ?: isoDay(a.s(field))

    private fun recordOf(layer: ArcGisLayer, o: JsonObject): Row? {
        val a = o["attributes"] as? JsonObject ?: return null
        val g = o["geometry"] as? JsonObject ?: return null
        val day = dayOf(a, layer.dateField) ?: return null
        val lng = g["x"].dbl() ?: return null
        val lat = g["y"].dbl() ?: return null
        val m = layer.offence(a) ?: return null
        val hour = layer.hourField?.let { parseHour(a[it], layer.hhmmHour) }
        return Row(CrimeRecord(lat, lng, m.category, day, hour, m.weapon), layer.reportField?.let { a.s(it) })
    }

    /**
     * One layer over [from]..[to] around the request, newest first. Null when the first page fails; the flag is true when
     * a later page fails or rows are left after [MAX_ROWS]. The records then stop at the first page that is missing.
     */
    internal suspend fun pageLayer(
        layer: ArcGisLayer, from: LocalDate, to: LocalDate, req: SafetyRequest,
    ): Pair<List<CrimeRecord>, Boolean>? {
        val first = page(layer, from, to, req, 0) ?: return null
        val records = ArrayList<CrimeRecord>()
        val counted = HashSet<Pair<String, SafetyCategory>>()
        fun add(rows: List<Row?>) {
            for (r in rows) if (r != null && (r.report == null || counted.add(r.report to r.record.category))) records += r.record
        }
        add(first.features.orEmpty())
        val step = layer.pageSize ?: first.features.orEmpty().size
        val maxPages = MAX_ROWS / (layer.pageSize ?: PAGE)
        var more = first.exceededTransferLimit && step > 0
        var next = 1
        while (more && next < maxPages) {
            val numbers = next until minOf(next + PARALLEL, maxPages)
            val pages = coroutineScope { numbers.map { async { page(layer, from, to, req, it * step) } }.awaitAll() }
            for (p in pages) {
                if (p == null) return records to true
                add(p.features.orEmpty())
                more = p.exceededTransferLimit && !p.features.isNullOrEmpty()
                if (!more) break
            }
            next = numbers.last + 1
        }
        return records to more
    }

    private fun urlIn(layer: ArcGisLayer, req: SafetyRequest, from: LocalDate, to: LocalDate, offset: Int): String {
        val fields = (listOf(layer.dateField) + layer.labelFields + listOfNotNull(layer.hourField, layer.reportField)).distinct().joinToString(",")
        return "${layer.url}/query?where=${enc(dateWhereIn(layer, from, to))}&geometry=${f(req.center.lng)},${f(req.center.lat)}" +
            "&geometryType=esriGeometryPoint&inSR=4326&distance=${req.radiusM}&units=esriSRUnit_Meter&spatialRel=esriSpatialRelIntersects" +
            "&outFields=${enc(fields)}&returnGeometry=true&outSR=4326&resultOffset=$offset&resultRecordCount=${layer.pageSize ?: PAGE}&resultType=standard&orderByFields=${enc(layer.dateField + " DESC")}&f=json"
    }

    private fun dateWhereIn(layer: ArcGisLayer, from: LocalDate, to: LocalDate) =
        "${layer.dateField} >= timestamp '$from 00:00:00' AND ${layer.dateField} <= timestamp '$to 23:59:59'" +
            (layer.extraWhere?.let { " AND ($it)" } ?: "")

    override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? =
        spans.totals(window) { w -> if (layer.reportField == null) totalsOf(layer, w) else reportsOf(layer.reportField, w) }?.ifEmpty { null }

    /** The 12-month number of reports of every category: the server counts the different report numbers under the labels of each. */
    private suspend fun reportsOf(reportField: String, window: SafetyWindow): Map<SafetyCategory, Int>? {
        val field = layer.labelFields.first()
        val labels = HashMap<SafetyCategory, MutableSet<String>>()
        for ((a, _) in labelCounts(layer, window) ?: return null) labels.getOrPut((layer.offence(a) ?: continue).category) { sortedSetOf() } += a.s(field) ?: continue
        return coroutineScope {
            labels.map { (category, values) ->
                val where = dateWhereIn(layer, window.currentStart, window.end) + " AND $field IN (${values.joinToString(",") { "'${it.replace("'", "''")}'" }})"
                async { countOf(where, reportField)?.let { category to it } }
            }.awaitAll()
        }.let { counts -> if (null in counts) null else counts.filterNotNull().toMap() }
    }

    /** The 12-month count of every category in one layer, counted by the server; null when the request fails. */
    internal suspend fun totalsOf(layer: ArcGisLayer, window: SafetyWindow): Map<SafetyCategory, Int>? {
        val totals = LinkedHashMap<SafetyCategory, Int>()
        for ((a, n) in labelCounts(layer, window) ?: return null) totals.merge((layer.offence(a) ?: continue).category, n, Int::plus)
        return totals
    }

    /** Every combination of labels in the layer over 12 months with its number of rows; null when the request fails. */
    private suspend fun labelCounts(layer: ArcGisLayer, window: SafetyWindow): List<Pair<JsonObject, Int>>? {
        val grp = layer.labelFields.joinToString(",")
        val stats = """[{"statisticType":"count","onStatisticField":"${layer.dateField}","outStatisticFieldName":"n"}]"""
        val url = "${layer.url}/query?where=${enc(dateWhereIn(layer, window.currentStart, window.end))}&outStatistics=${enc(stats)}" +
            "&groupByFieldsForStatistics=${enc(grp)}&returnGeometry=false&f=json"
        val root = fetcher.get(url)?.let { parseObject(it) } ?: return null
        val feats = root["features"] as? JsonArray ?: return null
        return feats.mapNotNull { e ->
            val a = (e as? JsonObject)?.get("attributes") as? JsonObject ?: return@mapNotNull null
            a to ((a["n"] ?: a["N"]).dbl()?.toInt() ?: return@mapNotNull null)
        }
    }

    companion object {
        const val PAGE = 16_000
        const val MAX_ROWS = 64_000
        const val PARALLEL = 3
        private const val DAY_MS = 86_400_000.0
    }
}

/** Coordinates of one Socrata row: the [latField]/[lngField] columns, or the point column's own
 * {"latitude","longitude"} / GeoJSON {"coordinates":[lng,lat]} object when the table keeps them only there. */
internal fun pointOf(o: JsonObject, t: SocrataTable): Pair<Double, Double>? {
    val lat = o[t.latField].dbl()
    val lng = o[t.lngField].dbl()
    if (lat != null && lng != null) return lat to lng
    if (!t.pointCoords) return null
    val p = o[t.locationField] as? JsonObject ?: return null
    (p["latitude"] ?: p["lat"])?.dbl()?.let { la ->
        (p["longitude"] ?: p["lng"] ?: p["lon"])?.dbl()?.let { ln -> return la to ln }
    }
    val c = p["coordinates"] as? JsonArray
    if (c != null && c.size >= 2) {
        val ln = (c[0] as? JsonPrimitive)?.doubleOrNull ?: return null
        val la = (c[1] as? JsonPrimitive)?.doubleOrNull ?: return null
        return la to ln
    }
    return null
}

/** `field` between [lo] and [hi] compared as text: for negative numbers the text order is the reverse of the numeric one. */
internal fun textRange(field: String, lo: Double, hi: Double): String {
    fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
    return if (hi < 0) "$field >= '${f(hi)}' AND $field <= '${f(lo)}'" else "$field >= '${f(lo)}' AND $field <= '${f(hi)}'"
}

/** `field` between [lo] and [hi] compared numerically (Socrata number columns): always low <= high. */
internal fun numericRange(field: String, lo: Double, hi: Double): String {
    fun f(d: Double) = "%.6f".format(java.util.Locale.ROOT, d)
    return "$field >= ${f(lo)} AND $field <= ${f(hi)}"
}

/**
 * The hour of an ArcGIS hour column: a 0-23 number, an HHMM number when [hhmm] is true
 * (Minneapolis 1105, Ottawa 1400; 15 means 00:15 and 0 is a placeholder), an "HH:MM" string
 * (York "14:00") or an "HHMM" string. Null when absent or a midnight placeholder.
 */
internal fun parseHour(v: kotlinx.serialization.json.JsonElement?, hhmm: Boolean = false): Int? {
    val prim = v as? JsonPrimitive ?: return null
    if (prim.isString) {
        val s = prim.contentOrNull?.trim() ?: return null
        clockHour(s)?.let { return it }
        if (s.length == 4 && s.all { it.isDigit() }) {
            val h = s.substring(0, 2).toInt()
            val m = s.substring(2, 4).toInt()
            if (h in 0..23 && m in 0..59 && !(h == 0 && m == 0)) return h
            return null
        }
        return hourOf(s.toDoubleOrNull() ?: return null, hhmm)
    }
    return hourOf(prim.doubleOrNull ?: return null, hhmm)
}

private fun hourOf(n: Double, hhmm: Boolean): Int? {
    val i = n.toInt()
    if (hhmm) {
        if (i == 0) return null
        val h = i / 100
        val m = i % 100
        if (h in 0..23 && m in 0..59) return h
        return null
    }
    if (i in 0..23) return i
    val h = i / 100
    val m = i % 100
    if (i in 100..2359 && h in 0..23 && m in 0..59 && !(h == 0 && m == 0)) return h
    return null
}

internal fun parseObject(body: String): JsonObject? = try {
    SAFETY_JSON.parseToJsonElement(body) as? JsonObject
} catch (e: Exception) {
    null
}
