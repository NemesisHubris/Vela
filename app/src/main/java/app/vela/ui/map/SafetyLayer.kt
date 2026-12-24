package app.vela.ui.map

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.HoodShape
import app.vela.core.safety.OverviewItem
import app.vela.core.safety.OverviewTier
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyOverview
import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.UsLocal
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.tan

/** The Safety map layer switch (Layers sheet tile): persisted, OFF by default, like [app.vela.ui.Traffic]. */
object SafetyLayer {
    val on = mutableStateOf(false)
    val chip = mutableStateOf(SafetyChip.ALL)
    private var inited = false

    fun ensure(context: Context) {
        if (inited) return
        inited = true
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean, src: String = "layers-tile") {
        runCatching { android.util.Log.d("VelaSafety", "layer toggle=$value src=$src") }
        ensure(context)
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
        SafetyLayerFeed.refresh()
    }

    fun setChip(c: SafetyChip) { chip.value = c }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "safety_layer"
}

enum class SafetyChip { ALL, VIOLENCE, THEFT, CAR_BREAK_INS }

/** One crime report for the heatmap: [w] is the recency weight. */
class SafetyPoint(val lat: Double, val lng: Double, val cat: SafetyCategory, val w: Double)

/** The street reports of one map box from [fromDay] on. [partial] is true when the source could not give all of them. */
class SafetyReports(val points: List<SafetyPoint>, val fromDay: Long, val partial: Boolean)

/** Where the street reports of the view stand. Every state but [NONE] has a line in the legend. */
enum class ReportState {
    /** This view has none to offer: it is zoomed out, or nobody publishes single reports here. */
    NONE, LOADING, SHOWN, EMPTY, FAILED,

    /** Not asked for: no connection, low data mode, or Safety notes switched off. */
    OFFLINE, LOW_DATA, NOTES_OFF,
}

enum class FigureScope { CITY, COUNTY, STATE, COUNTRY }

/**
 * The one figure that stands for a close view whose center lies in no outlined area. [rings] is its boundary once known; until
 * then the legend alone shows it, because a stand-in circle would claim streets the figure does not cover.
 */
class AreaFigure(
    val name: String, val label: CrimeLabel, val scope: FigureScope, val period: String,
    val byCategory: Map<SafetyCategory, CrimeLabel>, val rings: List<DoubleArray> = emptyList(),
    /** What the boundary lookup needs, for a US figure. */
    val us: UsLocal? = null,
) {
    fun sameAs(other: AreaFigure?): Boolean = other != null && name == other.name && scope == other.scope && period == other.period
    fun outlined(rings: List<DoubleArray>) = AreaFigure(name, label, scope, period, byCategory, rings, us)
}

/** The zoomed-out figures: countries, or cities and municipalities with the [backdrop] of country figures under them. */
class SafetyOverviewShown(val tier: OverviewTier, val items: List<OverviewItem>, val backdrop: List<OverviewItem>)

/** Everything the layer shows for one view, published as one value so the map, the chips and the legend never disagree. */
data class SafetyMapState(
    /** False until the bundled figures of the view are looked up: only then may the legend say there are none. */
    val answered: Boolean = false,
    val overview: SafetyOverviewShown? = null,
    val areas: List<HoodShape> = emptyList(),
    val figure: AreaFigure? = null,
    val reports: SafetyReports? = null,
    val reportState: ReportState = ReportState.NONE,
) {
    /** The kinds the data on screen publishes: a chip with none of them is shown disabled. */
    val kinds: Set<SafetyCategory> by lazy {
        SafetyOverview.categoriesIn(overview?.items.orEmpty() + overview?.backdrop.orEmpty()) +
            areas.flatMapTo(HashSet()) { it.byCategory.keys } + figure?.byCategory?.keys.orEmpty() +
            reports?.points.orEmpty().mapTo(HashSet()) { it.cat }
    }
}

/** One settled map view. [held] says why street reports may not be asked for; null when they may. */
data class LayerView(
    val south: Double, val west: Double, val north: Double, val east: Double, val zoom: Double, val held: ReportState? = null,
) {
    val centerLat: Double get() = (south + north) / 2
    val centerLng: Double get() = SafetyRepository.centerLng(west, east)
}

/** Pure layer decisions, unit-tested without Compose or MapLibre. */
object SafetyLayerLogic {
    /** From this zoom the layer shows the places under the view, below it the overview. */
    const val MIN_ZOOM = 11.0

    /** From this zoom the overview draws outlined areas in place of the circles of their cities. */
    const val AREA_ZOOM = 9.0

    /** From this zoom street reports are drawn over outlined areas; below it they blur into one patch and the outlines say more. */
    const val REPORTS_ZOOM = 13.0

    /** The view rounded outward to 0.05 degrees, so a small pan asks for the same box (the incident feed's shape). */
    fun roundBox(south: Double, west: Double, north: Double, east: Double): List<Double> {
        fun f(v: Double) = floor(v * 20) / 20
        fun c(v: Double) = ceil(v * 20) / 20
        return listOf(f(south), f(west), c(north), c(east))
    }

    /**
     * The view widened to a grid as coarse as the view is tall ([minStep] degrees at least), so most pans stay in one box and
     * bundled figures are looked up and uploaded once. A view across the antimeridian is left as it is.
     */
    fun wideBox(v: LayerView, minStep: Double): List<Double> {
        if (v.west > v.east) return listOf(v.south, v.west, v.north, v.east)
        val step = 2.0.pow(ceil(log2((v.north - v.south).coerceAtLeast(minStep))))
        fun f(x: Double, min: Double) = (floor(x / step) * step).coerceAtLeast(min)
        fun c(x: Double, max: Double) = (ceil(x / step) * step).coerceAtMost(max)
        return listOf(f(v.south, -90.0), f(v.west, -180.0), c(v.north, 90.0), c(v.east, 180.0))
    }

    /** True when the boxes (south, west, north, east) touch. A box across the antimeridian touches every longitude. */
    fun boxesMeet(a: List<Double>, b: List<Double>): Boolean =
        a[0] <= b[2] && a[2] >= b[0] && (a[1] > a[3] || b[1] > b[3] || (a[1] <= b[3] && a[3] >= b[1]))

    fun boxHolds(outer: List<Double>, inner: List<Double>): Boolean = outer == inner ||
        outer[1] <= outer[3] && inner[1] <= inner[3] && outer[0] <= inner[0] && outer[1] <= inner[1] && outer[2] >= inner[2] && outer[3] >= inner[3]

    fun categoriesFor(chip: SafetyChip): Set<SafetyCategory> = when (chip) {
        SafetyChip.ALL -> SafetyCategory.entries.toSet()
        SafetyChip.VIOLENCE -> setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS)
        SafetyChip.THEFT -> setOf(SafetyCategory.THEFT_PERSON, SafetyCategory.BIKE_THEFT)
        SafetyChip.CAR_BREAK_INS -> setOf(SafetyCategory.VEHICLE)
    }

    /** Recency weight within the source period: 1.0 at the period end, 0.35 a year earlier, clamped. */
    fun weight(epochDay: Long, windowEndDay: Long): Double {
        val age = (windowEndDay - epochDay).coerceIn(0, 365)
        return 1.0 - 0.65 * age / 365.0
    }

    /** Why street reports may not be asked for; null when they may. The bundled figures need no permission. */
    fun held(notesOn: Boolean, offline: Boolean, lowData: Boolean): ReportState? = when {
        !notesOn -> ReportState.NOTES_OFF
        offline -> ReportState.OFFLINE
        lowData -> ReportState.LOW_DATA
        else -> null
    }

    /** A chip is usable when All, or when the data on screen publishes at least one of its kinds. */
    fun chipEnabled(chip: SafetyChip, present: Set<SafetyCategory>): Boolean = chip == SafetyChip.ALL || categoriesFor(chip).any { it in present }

    /** The chip that draws: a chosen chip whose kinds the screen's data lacks falls back to All (the chip itself shows disabled). */
    fun effectiveChip(chip: SafetyChip, present: Set<SafetyCategory>): SafetyChip = if (chipEnabled(chip, present)) chip else SafetyChip.ALL

    /** The level an area shows under [chip]: its own for All, else the highest among the chip's kinds; null = it publishes none of them. */
    fun labelUnder(label: CrimeLabel, byCategory: Map<SafetyCategory, CrimeLabel>, chip: SafetyChip): CrimeLabel? =
        if (chip == SafetyChip.ALL) label else categoriesFor(chip).mapNotNull { byCategory[it] }.maxByOrNull { it.ordinal }

    // ---------------------------------------------------------------- heatmap strength

    /** The heatmap's zoom stops: the reach of one report in dp at each. */
    val HEAT_RADIUS = listOf(11.0 to 18.0, 13.0 to 26.0, 15.0 to 40.0, 17.0 to 64.0)

    /** The share of the busy spots that may reach the top color. */
    private const val HEAT_TOP_SHARE = 0.05

    /**
     * A spot needs this many recent reports within one radius to reach the top color at each stop, so a handful in a quiet town stays
     * pale. Fewer close in, where a lone report must still show.
     */
    private val HEAT_MIN_BUSY = mapOf(11.0 to 12.0, 13.0 to 10.0, 15.0 to 8.0, 17.0 to 6.0)

    /** What one report per squared radius adds to MapLibre's heatmap density: the integral of its kernel, 0.3989 x 2 pi / 9. */
    private const val HEAT_KERNEL = 0.2785

    /**
     * The heatmap strength at each stop of [HEAT_RADIUS], fitted to [points]: only the busiest spots of what is on screen reach the
     * top color. With one fixed strength a big city is a solid sheet and a small one is blank.
     */
    fun heatStrength(points: List<SafetyPoint>): List<Pair<Double, Double>> = HEAT_RADIUS.map { (zoom, radius) ->
        val cells = 512 * 2.0.pow(zoom) / radius
        val sums = HashMap<Long, Double>()
        for (p in points) {
            val x = floor((p.lng + 180) / 360 * cells).toLong()
            val lat = Math.toRadians(p.lat.coerceIn(-85.0, 85.0))
            val y = floor((1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2 * cells).toLong()
            sums.merge(x shl 32 or y, p.w, Double::plus)
        }
        val busy = sums.values.sortedDescending().getOrElse((sums.size * HEAT_TOP_SHARE).toInt()) { 0.0 }
        zoom to 1 / (HEAT_KERNEL * busy.coerceAtLeast(HEAT_MIN_BUSY.getValue(zoom)))
    }

    // ---------------------------------------------------------------- tints

    /** The one ramp of the layer, at every zoom (see [SafetyPalette]). */
    fun fill(label: CrimeLabel): String = when (label) {
        CrimeLabel.HIGH -> SafetyPalette.HIGH
        CrimeLabel.MODERATE -> SafetyPalette.MODERATE
        else -> SafetyPalette.LOW
    }

    /** Light fills with a same-hue border: labels and roads keep their contrast. */
    fun overviewOpacity(label: CrimeLabel): Double = when (label) {
        CrimeLabel.HIGH -> 0.34
        CrimeLabel.MODERATE -> 0.30
        else -> 0.26
    }

    /** A close view is lighter than the overview: street names and labels sit on top of few, big fills. */
    fun areaOpacity(label: CrimeLabel): Double = when (label) {
        CrimeLabel.HIGH -> 0.26
        CrimeLabel.MODERATE -> 0.22
        else -> 0.18
    }

    /** Area fills step back by this much under street reports, so two shadings never add up to a dark patch. */
    const val AREA_UNDER_REPORTS = 0.4

    /** Below this zoom a large rural municipality fill is halved: the fill is a per-capita rate, so a thin-peopled area must not shout as loudly as a dense city. */
    const val MUNI_FADE_ZOOM = 7.0
    const val MUNI_FADE_FACTOR = 0.5

    /** The fill under the figures, tinted by the best coarser figure (the country's) where the view has nothing finer: faint, with a dashed border. */
    const val BACKDROP_OPACITY = 0.16

    // ---------------------------------------------------------------- legend

    /** What the legend names. FALLBACK ("Country data") appears only with a regional view that has country figures under finer ones. */
    enum class LegendEntry { LOW, MODERATE, HIGH, FALLBACK }

    /** The swatches: none while nothing on the map wears a level. */
    fun legendEntries(state: SafetyMapState): List<LegendEntry> {
        val ov = state.overview
        val levels = listOf(LegendEntry.LOW, LegendEntry.MODERATE, LegendEntry.HIGH)
        return when {
            ov != null && ov.items.isEmpty() && ov.backdrop.isEmpty() -> emptyList()
            ov != null && ov.tier == OverviewTier.CITY && ov.items.isNotEmpty() && ov.backdrop.isNotEmpty() -> levels + LegendEntry.FALLBACK
            ov != null || state.areas.isNotEmpty() -> levels
            else -> emptyList()
        }
    }

    /** The legend's main line: what the colors stand for, or why there are none. */
    enum class Caption { LOADING, COUNTRIES, CITIES, AREAS, FIGURE, NO_DATA }

    fun caption(state: SafetyMapState): Caption {
        val ov = state.overview
        return when {
            !state.answered -> Caption.LOADING
            ov != null && ov.items.isEmpty() && ov.backdrop.isEmpty() -> Caption.NO_DATA
            ov != null && (ov.tier == OverviewTier.COUNTRY || ov.items.isEmpty()) -> Caption.COUNTRIES
            ov != null -> Caption.CITIES
            state.figure != null -> Caption.FIGURE
            state.areas.isNotEmpty() -> Caption.AREAS
            else -> Caption.NO_DATA
        }
    }

    // ---------------------------------------------------------------- tap

    /**
     * What a tap on a close view hits: a shaded area's name, "" for a report within [reach] degrees of latitude and longitude, null
     * for nothing. Only what [chip] shows can catch it.
     */
    fun tapHit(state: SafetyMapState, lat: Double, lng: Double, reach: Pair<Double, Double>, chip: SafetyChip): String? {
        if (state.overview != null) return null
        state.areas.firstOrNull { it.holds(lat, lng) && labelUnder(it.label, it.byCategory, chip) != null }?.let { return it.name }
        val cats = categoriesFor(chip)
        val near = state.reports?.points.orEmpty().any {
            it.cat in cats && abs(it.lat - lat) <= reach.first && SafetyRepository.lngDelta(it.lng, lng) <= reach.second
        }
        return if (near) "" else null
    }
}
