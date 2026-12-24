package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds

/** The scale a US fallback figure was taken at: the city police agency, the county sheriff, or the state's city agencies. */
enum class UsScope(val word: String) { CITY("city"), COUNTY("county"), STATE("state") }

/**
 * One row of the bundled US table (`us_agencies.tsv`, from the FBI's "Offenses Known to
 * Law Enforcement" tables). [kind] C = city police agency, K = county sheriff (the population is the estimated unincorporated
 * population), S = the state's city agencies summed. Two kinds have no figures and only claim their area, so a point there reads the state: N = a county
 * with no agency row, X = a city with its own police that did not report a full year (never the sheriff's figure for the land around it). The counts are violent crime, murder, robbery, aggravated assault, property
 * crime, burglary, larceny-theft and motor vehicle theft for one year.
 * [figureText] is the end of the row as it stands in the file: population, year and the eight counts, split by tabs. A blank year
 * is the table's own, [tableYear].
 */
class UsAgency(
    val kind: Char, val state: String, val name: String, val lat: Double, val lng: Double, val radiusKm: Double,
    private val figureText: String, private val tableYear: Int,
) {
    val isCity get() = kind == 'C' || kind == 'X'

    /** Read when asked for: a lookup compares the positions of all agencies and needs the figures of one. */
    fun figures(): UsFigures {
        val f = figureText.split('\t')
        return UsFigures(f[0].toLongOrNull() ?: 0L, f.getOrNull(1)?.toIntOrNull() ?: tableYear, IntArray(8) { f.getOrNull(2 + it)?.toIntOrNull() ?: 0 })
    }
}

/** An agency's residents and crime counts for [year]; the order of [counts] is the one [UsAgency] gives. */
class UsFigures(val population: Long, val year: Int, private val counts: IntArray) {
    val violent get() = counts[0]
    val murder get() = counts[1]
    val robbery get() = counts[2]
    val larceny get() = counts[6]
    val vehicleTheft get() = counts[7]
}

class UsTable(val year: Int, val larcenyPeer: Double, val agencies: List<UsAgency>)

/** A resolved place: the classifier's row for it, the scale it was taken at and its outline (empty for a state or an agency without one). */
class UsPlace(val scope: UsScope, val name: String, val row: WorldCity, val rings: List<DoubleArray> = emptyList())

/**
 * The general US fallback: any point in the United States resolves to its city agency, else its county sheriff, else its state's
 * figures, all from the bundle (no request). Each row is a [WorldCity] on the same categories the bundled city rows use (violence
 * is violent crime without robbery, robbery, vehicle is motor vehicle theft), plus larceny-theft in the theft group, read as the general "Theft" kind ([WorldCity.generalTheft]), never "Theft from the person".
 * FBI larceny-theft covers pocket-picking and purse-snatching, shoplifting and theft from vehicles; the table has no
 * theft-from-vehicle count, so nothing here claims to be break-ins.
 */
object UsAgencies {
    private const val RESOURCE = "/app/vela/core/safety/us_agencies.tsv"
    const val SOURCE_NAME = "FBI Crime Data Explorer"
    const val SOURCE_URL = "https://cde.ucr.cjis.gov/"

    /** An agency without an outline is a circle: a point this many radii from its center still reads as that agency. */
    const val CITY_REACH = 1.25
    const val COUNTY_REACH = 2.5

    val table: UsTable by lazy { readLines { parse(it) } ?: parse(emptySequence()) }

    /** The national larceny-theft rate from the table's first line, so a place outside the US does not parse the whole table. */
    private val larcenyPeer: Double by lazy { readLines { parse(it.take(1)).larcenyPeer } ?: 0.0 }

    private fun <T> readLines(read: (Sequence<String>) -> T): T? = try {
        UsAgencies::class.java.getResourceAsStream(RESOURCE)?.bufferedReader()?.useLines(read)
    } catch (e: Exception) { null }

    fun parse(body: String): UsTable = parse(body.lineSequence())

    private fun parse(lines: Sequence<String>): UsTable {
        var year = 0
        var peer = 0.0
        val out = ArrayList<UsAgency>(12_000)
        for (line in lines) {
            if (line.isEmpty()) continue
            if (line[0] == '#') {
                Regex("year=(\\d+)").find(line)?.let { year = it.groupValues[1].toInt() }
                Regex("larceny_peer=([0-9.]+)").find(line)?.let { peer = it.groupValues[1].toDouble() }
                continue
            }
            val f = line.split('\t', limit = 7)
            if (f.size < 6) continue
            val lat = f[3].toDoubleOrNull() ?: continue
            val lng = f[4].toDoubleOrNull() ?: continue
            val rad = f[5].toDoubleOrNull() ?: continue
            out += UsAgency(f[0][0], f[1], f[2], lat, lng, rad, f.getOrElse(6) { "" }, year)
        }
        return UsTable(year, peer, out)
    }

    /** The agency's figures as the classifier's city row. */
    fun rowOf(a: UsAgency, name: String = if (a.kind == 'S') displayName(a) else "${a.name}, ${a.state}", center: LatLng? = null): WorldCity {
        val f = a.figures()
        val counts = mapOf(
            SafetyCategory.VIOLENCE to (f.violent - f.robbery).coerceAtLeast(0), SafetyCategory.ROBBERY to f.robbery,
            SafetyCategory.THEFT_PERSON to f.larceny, SafetyCategory.VEHICLE to f.vehicleTheft,
        )
        val rates = counts.mapValues { SafetyCities.ratePer100k(it.value, f.population) }
        return WorldCity(
            name, "US", center?.lat ?: a.lat, center?.lng ?: a.lng, a.radiusKm, f.year, rates, counts, f.population,
            sourceName = SOURCE_NAME, sourceUrl = SOURCE_URL, homicides = f.murder, generalTheft = true,
        )
    }

    fun displayName(a: UsAgency): String = if (a.kind == 'S') STATE_NAMES[a.state] ?: a.state else a.name

    /** The US peer line with the larceny-theft rate added, so the classifier can read a theft figure against the same national source. */
    fun withLarceny(peers: Map<String, CityPeer>): Map<String, CityPeer> {
        val us = peers["US"] ?: return peers
        if (larcenyPeer <= 0 || SafetyCategory.THEFT_PERSON in us.ratesPer100k) return peers
        return peers + ("US" to CityPeer(us.iso2, us.name, us.ratesPer100k + (SafetyCategory.THEFT_PERSON to larcenyPeer)))
    }

    /** The bundled city rows by name. Their figures and hand-checked centers go first, so the sheet and the regional map agree. */
    private val bundled: Map<String, List<WorldCity>> by lazy {
        try {
            SafetyWorld.cities.filter { it.iso2 == "US" && !it.borough }.groupBy { it.name.lowercase() }
        } catch (e: Exception) { emptyMap() }
    }

    /** The bundled row of a city agency: the same name in the same area (two bundled cities can share a name). */
    private fun bundledRow(a: UsAgency): WorldCity? =
        bundled[a.name.lowercase()]?.map { it to SafetyScorer.distanceM(a.lat, a.lng, it.lat, it.lng) / 1000.0 }
            ?.minByOrNull { it.second }?.takeIf { it.second <= CENTER_FIX_KM }?.first

    /** The Census point of a city with far islands is out at sea, so a bundled row of the same name counts as the same city this far away. */
    const val CENTER_FIX_KM = 100.0

    /**
     * The place holding [p] (callers have checked the point is in the United States): the smallest city outline, else the county outline, else
     * the state. An agency without an outline is matched by its circle, and so is a point no county outline holds (a pier, open water near the
     * coast). Null when no agency is near.
     */
    fun at(p: LatLng, t: UsTable = table): UsPlace? {
        val outlined = t === table
        val inside = if (outlined) UsAreas.rowsAt(p.lat, p.lng) else emptyList()
        val city = inside.firstOrNull { t.agencies[it].isCity } ?: nearest(p, t, CITY_REACH) { i, a -> a.isCity && !(outlined && UsAreas.has(i)) }
        val county = inside.firstOrNull { !t.agencies[it].isCity }
        val holder = city ?: county ?: nearest(p, t, COUNTY_REACH) { _, a -> !a.isCity } ?: return null
        val a = t.agencies[holder]
        val rings = if (outlined) UsAreas.outerRings(holder) else emptyList()
        if (a.isCity) bundledRow(a)?.let { return UsPlace(UsScope.CITY, it.name, it, rings) }
        if (a.kind == 'C') return UsPlace(UsScope.CITY, a.name, rowOf(a), rings)
        if (a.kind == 'K') return UsPlace(UsScope.COUNTY, a.name, rowOf(a), rings)
        val s = t.agencies.firstOrNull { it.kind == 'S' && it.state == a.state } ?: return null
        return UsPlace(UsScope.STATE, displayName(s), rowOf(s))
    }

    /** The row of the agency among [wanted] whose circle, [reach] times its radius, holds [p] with the smallest distance for its size. */
    private inline fun nearest(p: LatLng, t: UsTable, reach: Double, wanted: (Int, UsAgency) -> Boolean): Int? {
        var best: Int? = null
        var bestScore = reach
        for ((i, a) in t.agencies.withIndex()) {
            if (a.kind == 'S' || kotlin.math.abs(a.lat - p.lat) * 111.32 > a.radiusKm * reach || !wanted(i, a)) continue
            val score = SafetyScorer.distanceM(p.lat, p.lng, a.lat, a.lng) / 1000.0 / a.radiusKm
            if (score <= bestScore) { best = i; bestScore = score }
        }
        return best
    }

    private val STATE_NAMES = mapOf(
        "AL" to "Alabama", "AK" to "Alaska", "AZ" to "Arizona", "AR" to "Arkansas", "CA" to "California", "CO" to "Colorado",
        "CT" to "Connecticut", "DE" to "Delaware", "DC" to "District of Columbia", "FL" to "Florida", "GA" to "Georgia",
        "HI" to "Hawaii", "ID" to "Idaho", "IL" to "Illinois", "IN" to "Indiana", "IA" to "Iowa", "KS" to "Kansas",
        "KY" to "Kentucky", "LA" to "Louisiana", "ME" to "Maine", "MD" to "Maryland", "MA" to "Massachusetts",
        "MI" to "Michigan", "MN" to "Minnesota", "MS" to "Mississippi", "MO" to "Missouri", "MT" to "Montana",
        "NE" to "Nebraska", "NV" to "Nevada", "NH" to "New Hampshire", "NJ" to "New Jersey", "NM" to "New Mexico",
        "NY" to "New York", "NC" to "North Carolina", "ND" to "North Dakota", "OH" to "Ohio", "OK" to "Oklahoma",
        "OR" to "Oregon", "PA" to "Pennsylvania", "RI" to "Rhode Island", "SC" to "South Carolina", "SD" to "South Dakota",
        "TN" to "Tennessee", "TX" to "Texas", "UT" to "Utah", "VT" to "Vermont", "VA" to "Virginia", "WA" to "Washington",
        "WV" to "West Virginia", "WI" to "Wisconsin", "WY" to "Wyoming",
    )
}

/**
 * What the map draws for a close view with no incident feed: the place's [item] (its tint and chip labels, from the same
 * [SafetyClassifier.city] tier the place sheet uses) and the words of the pill.
 */
class UsLocal(val scope: UsScope, val name: String, val label: CrimeLabel, val year: String, val item: OverviewItem, val chipCategories: Set<SafetyCategory>)

object SafetyUsLocal {
    /** The local figure for the view center [p], or null outside the United States or with no agency near. */
    fun at(p: LatLng): UsLocal? {
        if (SafetyWorld.countryIsoAt(p) != "US") return null
        val place = UsAgencies.at(p) ?: return null
        val row = place.row
        val cls = SafetyClassifier.city(row, SafetyWorld.peers["US"]) ?: return null
        val by = cls.labelsByCategory()
        // A state figure has no outline: a soft disc around the view center stands in for it.
        val (lat, lng, radius) = if (place.scope == UsScope.STATE) Triple(p.lat, p.lng, STATE_DISC_KM) else Triple(row.lat, row.lng, row.radiusKm)
        val item = OverviewItem(place.name, lat, lng, radius, place.rings, cls.label, by, row.year?.toString() ?: "", local = true)
        // Motor vehicle theft is not break-ins: the Car break-ins chip stays disabled even though the figure counts toward the level.
        return UsLocal(place.scope, place.name, cls.label, row.year?.toString() ?: "", item, by.keys - SafetyCategory.VEHICLE)
    }

    /**
     * The one figure for a map view: the city at its center, else the city that takes up most of the view, else the county or state at the
     * center. The center alone is not enough: a map of Davis whose center lies just past the city limits is still a map of Davis, not of
     * the county next door.
     */
    fun inView(view: LatLngBounds): UsLocal? {
        val center = at(view.center)
        // A view across the antimeridian has its west edge east of its east edge.
        if (center == null || center.scope == UsScope.CITY || view.west > view.east) return center
        val steps = (0 until SAMPLES).map { (it + 0.5) / SAMPLES }
        val cities = steps.flatMap { y -> steps.mapNotNull { x -> at(LatLng(view.south + y * (view.north - view.south), view.west + x * (view.east - view.west))) } }
            .filter { it.scope == UsScope.CITY }.groupBy { it.name }.values
        return cities.maxByOrNull { it.size }?.takeIf { it.size >= CITY_SAMPLES }?.first() ?: center
    }

    /** The view is looked up at this many points each way. */
    private const val SAMPLES = 7

    /** The points a city must hold to stand for a view whose center is outside it, about a twelfth of the view. */
    private const val CITY_SAMPLES = 4

    const val STATE_DISC_KM = 20.0
}
