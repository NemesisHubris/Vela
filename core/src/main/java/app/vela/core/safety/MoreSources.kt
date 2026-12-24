package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/**
 * South Africa, police-precinct level: ISS Africa's CrimeHub map reads a keyless CARTO SQL endpoint; one request finds
 * the SAPS precinct polygon holding the place and returns its annual counts and residents. Annual (latest 2024/25), so
 * the unit is the whole precinct and a notice says "in the police precinct of X". A point outside every precinct
 * (Lesotho, the sea) answers no rows: null, never "quiet". Categories: violence = murder + grievous-bodily-harm assault
 * + common assault + sexual offences, robbery = common + aggravated, vehicle = theft of and from motor vehicles; the
 * reference is the same sums over all 1,168 precincts per 1,000 of their 63.0 M residents (queried 2026-11-29).
 */
class SouthAfricaSource(private val fetcher: SafetyFetcher, private val table: String = "stats_202425") : SafetySource {
    override val id = "za-saps"
    override val attribution = "South African Police Service via ISS Africa"

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    override suspend fun loadResult(req: SafetyRequest): SafetyResult<SafetyData> {
        val f = { d: Double -> "%.6f".format(java.util.Locale.ROOT, d) }
        val sql = "select station,pop24,m,aigb,ca,tsc,cr,rac,tmv,tomv from $table where " +
            "ST_Intersects(the_geom,ST_SetSRID(ST_Point(${f(req.center.lng)},${f(req.center.lat)}),4326)) limit 1"
        val rows = fetcher.get("$ENDPOINT?q=${enc(sql)}")?.let { parseObject(it) }?.get("rows") as? JsonArray ?: return SafetyResult.Failed
        return (rows.firstOrNull() as? JsonObject)?.let(::precinctOf).orEmptyResult()
    }

    private fun precinctOf(row: JsonObject): AreaData? {
        val residents = row["pop24"].dbl()?.toInt()?.takeIf { it > 0 } ?: return null
        fun sum(vararg k: String): Int? = k.map { row[it].dbl() }.let { v -> if (v.any { it == null }) null else v.sumOf { it!! }.toInt() }
        val counts = HashMap<SafetyCategory, Int>()
        sum("m", "aigb", "ca", "tsc")?.let { counts[SafetyCategory.VIOLENCE] = it }
        sum("cr", "rac")?.let { counts[SafetyCategory.ROBBERY] = it }
        sum("tmv", "tomv")?.let { counts[SafetyCategory.VEHICLE] = it }
        if (counts.isEmpty()) return null
        return AreaData(id, row.s("station") ?: return null, AreaUnit.PRECINCT, counts, residents, NATIONAL_PER_1000, "the South African national rate", "2024/25")
    }

    companion object {
        const val ENDPOINT = "https://map.issafrica.org/user/dev/api/v2/sql"
        val NATIONAL_PER_1000: Map<SafetyCategory, Double> = mapOf(
            SafetyCategory.VIOLENCE to 7.074, SafetyCategory.ROBBERY to 2.888, SafetyCategory.VEHICLE to 1.758,
        )
    }
}

/**
 * Montreal (SPVM "actes criminels", the island's police): the City's CKAN datastore, whose SQL endpoint takes a JSON
 * POST only. Rows are block-rounded points with a date and a day/evening/night shift (no hour). Only the "Vol ..."
 * categories are asked for (vehicle theft, theft from vehicles, robbery); coordinates are text columns, so the circle's
 * box is compared as text like the Socrata tables without a point column; rows without coordinates cannot be placed and
 * are left out of the city totals as well, so the baseline and the local count measure the same rows.
 */
class MontrealSource(private val fetcher: SafetyFetcher, private val resourceId: String = RESOURCE) : SafetySource {
    override val id = "montreal"
    override val attribution = "Montreal Police, City of Montreal open data (CC BY 4.0)"

    private fun dates(from: LocalDate, to: LocalDate) = "\"DATE\" >= '$from' AND \"DATE\" <= '$to' AND \"CATEGORIE\" LIKE 'Vol%'"

    private suspend fun <T : Any> query(sql: String, read: (JsonObject) -> T?): List<T?>? = fetcher.ckanSql(ENDPOINT, sql, read)

    fun sql(req: SafetyRequest): String {
        val dLat = req.radiusM / 110_574.0
        val dLng = req.radiusM / (111_320.0 * kotlin.math.cos(Math.toRadians(req.center.lat.coerceIn(-85.0, 85.0))))
        return "SELECT \"CATEGORIE\",\"DATE\",\"LATITUDE\",\"LONGITUDE\" FROM \"$resourceId\" WHERE ${dates(req.firstDay, req.window.end)} AND " +
            textRange("\"LATITUDE\"", req.center.lat - dLat, req.center.lat + dLat) + " AND " +
            textRange("\"LONGITUDE\"", req.center.lng - dLng, req.center.lng + dLng) + " ORDER BY \"DATE\" DESC LIMIT $LIMIT"
    }

    private fun recordOf(o: JsonObject): CrimeRecord? {
        val m = OffenceMapper.map(o.s("CATEGORIE") ?: return null) ?: return null
        return CrimeRecord(o["LATITUDE"].dbl() ?: return null, o["LONGITUDE"].dbl() ?: return null, m.category, isoDay(o.s("DATE")) ?: return null, null, m.weapon)
    }

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    private val spans = FeedSpans(
        newest = { upTo -> query("SELECT max(\"DATE\") AS d FROM \"$resourceId\" WHERE \"DATE\" <= '$upTo'") { isoDay(it.s("d")) }?.firstOrNull()?.let { LocalDate.ofEpochDay(it) } },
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
        val sql = "SELECT \"CATEGORIE\", count(*) AS n FROM \"$resourceId\" WHERE ${dates(window.currentStart, window.end)} AND \"LATITUDE\" >= '4' GROUP BY \"CATEGORIE\""
        return query(sql) { countOf(it, "CATEGORIE") }?.let(::sumByCategory)
    }

    companion object {
        const val ENDPOINT = "https://donnees.montreal.ca/api/3/action/datastore_search_sql"
        const val RESOURCE = "c6f482bf-bf0f-4960-8b2f-9982c211addd"
        /** The most rows a CKAN portal returns for one question. */
        const val LIMIT = 32_000
        val TRACKED = setOf(SafetyCategory.VEHICLE, SafetyCategory.ROBBERY)
    }
}
