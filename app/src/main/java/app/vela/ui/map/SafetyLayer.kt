package app.vela.ui.map

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.LatLngBounds
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.HoodShape
import app.vela.core.safety.ReportSquare
import app.vela.core.safety.ReportSquares
import app.vela.core.safety.ReportStep
import app.vela.core.safety.OverviewItem
import app.vela.core.safety.OverviewTier
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyCities
import app.vela.core.safety.SafetyOverview
import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.UsLocal
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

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

/**
 * The street reports of one map box, counted per map square, from [fromDay] on. [partial] is true when the source could not give
 * all of them. [bakedPeriod] names the months of counts that came with the app.
 */
class SafetyReports(val squares: List<ReportSquare>, val fromDay: Long, val partial: Boolean, val bakedPeriod: String? = null)

/** Where the street reports of the view stand. Every state but [NONE] and [SHOWN] takes the second line of the legend. */
enum class ReportState {
    /** This view has none to offer: it is zoomed out, or nobody publishes single reports here. */
    NONE, LOADING, SHOWN, EMPTY, FAILED,

    /** Not asked for: no connection, low data mode, or Safety notes switched off. */
    OFFLINE, LOW_DATA, NOTES_OFF,
}

/** [AREA] is any other kind of area, named by [AreaFigure.unit]. */
enum class FigureScope { CITY, COUNTY, STATE, COUNTRY, AREA }

/**
 * The one figure that stands for a close view whose center lies in no outlined area. [rings] is its boundary once known; until
 * then the legend alone shows it, because a stand-in circle would claim streets the figure does not cover.
 */
class AreaFigure(
    val name: String, val label: CrimeLabel, val scope: FigureScope, val period: String,
    val byCategory: Map<SafetyCategory, CrimeLabel>, val rings: List<DoubleArray> = emptyList(),
    /** What the boundary lookup needs, for a US figure. */
    val us: UsLocal? = null,
    /** The word for a [FigureScope.AREA] ("region"), in the app's language. */
    val unit: String = "",
) {
    fun sameAs(other: AreaFigure?): Boolean = other != null && name == other.name && scope == other.scope && period == other.period
    fun outlined(rings: List<DoubleArray>) = AreaFigure(name, label, scope, period, byCategory, rings, us, unit)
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
    /** The box (south, west, north, east) a close view asked for; null in the overview. */
    val box: List<Double>? = null,
    /** The outlined area at the center of a close view. */
    val centerArea: HoodShape? = null,
) {
    /** True when the street reports take the place of the area levels, see [SafetyLayerLogic.replacesAreas]. */
    val streets: Boolean by lazy { overview == null && reports != null && SafetyLayerLogic.replacesAreas(reports, box, areas, figure) }

    /** The kinds the data on screen publishes: a chip with none of them is shown disabled. */
    val kinds: Set<SafetyCategory> by lazy {
        SafetyOverview.categoriesIn(overview?.items.orEmpty() + overview?.backdrop.orEmpty()) +
            areas.flatMapTo(HashSet()) { it.byCategory.keys } + figure?.byCategory?.keys.orEmpty() +
            reports?.squares.orEmpty().takeIf { streets }.orEmpty().flatMapTo(HashSet()) { it.counts.keys }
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

    /** From this zoom street reports are drawn over outlined areas; below it the outlines say more. */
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

    /** The level an area shows under [chip]: its own for All, else the highest among the chip's kinds; null = no figure, which is never the same as low. */
    fun labelUnder(label: CrimeLabel, byCategory: Map<SafetyCategory, CrimeLabel>, chip: SafetyChip): CrimeLabel? =
        (if (chip == SafetyChip.ALL) label else categoriesFor(chip).mapNotNull { byCategory[it] }.maxByOrNull { it.ordinal }).takeIf { it != CrimeLabel.NONE }

    /** The share of the shaded land in view that street reports must reach before they take the place of its levels. */
    const val STREETS_SHARE = 0.5

    /** The box is looked at in this many points each way. */
    private const val SAMPLES = 20

    /**
     * Whether [reports] say enough to turn off the levels of [areas] and of an outlined [figure] in [box]. A partial set never does, and
     * a whole one only when its squares reach half of the shaded land: a few squares on a blank city would read as "no crime" everywhere
     * else. Where nothing is shaded any report is better than none.
     */
    fun replacesAreas(reports: SafetyReports, box: List<Double>?, areas: List<HoodShape>, figure: AreaFigure?): Boolean {
        val shaded = areas.filter { it.label != CrimeLabel.NONE }
        val rings = figure?.rings.orEmpty()
        if (shaded.isEmpty() && rings.isEmpty()) return true
        if (reports.partial) return false
        val (south, west, north, east) = box ?: return true
        fun cell(lat: Double, lng: Double) = floor(lat * ReportSquares.PER_DEGREE).toInt() to floor(lng * ReportSquares.PER_DEGREE).toInt()
        val reached = reports.squares.mapTo(HashSet()) { cell((it.bounds.south + it.bounds.north) / 2, (it.bounds.west + it.bounds.east) / 2) }
        var land = 0
        var hit = 0
        for (y in 0 until SAMPLES) for (x in 0 until SAMPLES) {
            val lat = south + (y + 0.5) / SAMPLES * (north - south)
            val lng = west + (x + 0.5) / SAMPLES * (east - west)
            if (shaded.none { it.holds(lat, lng) } && rings.none { SafetyCities.inRing(it, lat, lng) }) continue
            land++
            if (cell(lat, lng) in reached) hit++
        }
        return hit >= land * STREETS_SHARE
    }

    /** The points of the view, each way, that [standFor] looks at, and how many of them the areas must hold. */
    private const val VIEW_POINTS = 7
    private const val VIEW_POINTS_HELD = 12

    /**
     * Whether [areas] speak for [view]: one holds its center, or they hold about a quarter of it. A map of Austin centered on the river is still a map of
     * its neighborhoods, and the figure of the whole city must not lie over them.
     */
    fun standFor(view: LayerView, areas: List<HoodShape>): Boolean {
        if (areas.any { it.holds(view.centerLat, view.centerLng) }) return true
        if (areas.isEmpty() || view.west > view.east) return false
        val steps = (0 until VIEW_POINTS).map { (it + 0.5) / VIEW_POINTS }
        return steps.sumOf { y ->
            steps.count { x ->
                val lat = view.south + y * (view.north - view.south)
                val lng = view.west + x * (view.east - view.west)
                areas.any { it.holds(lat, lng) }
            }
        } >= VIEW_POINTS_HELD
    }

    /** True while [chip] shows street reports: then they are the only fill, and the areas under them keep a thin outline. */
    fun showsStreets(state: SafetyMapState, chip: SafetyChip): Boolean =
        state.streets && state.reports?.squares.orEmpty().any { it.step(categoriesFor(chip)) != null }

    // ---------------------------------------------------------------- map squares

    /** How much of a map square's side a rounded corner takes. */
    private const val CORNER = 0.4
    private const val CORNER_POINTS = 4

    /** One patch of the street shading: [ring] is flat lat, lng pairs. */
    class Patch(val step: ReportStep, val ring: DoubleArray)

    /**
     * The squares of [reports] under [kinds]. Squares of one step run together, and the corners of such a shape are rounded, so it
     * reads as a soft area and not as a checkerboard. What a corner gives up goes to the step around it, so no gap shows between two.
     */
    fun patches(reports: List<ReportSquare>, kinds: Set<SafetyCategory>): List<Patch> {
        fun at(b: LatLngBounds) = (b.south * ReportSquares.PER_DEGREE).roundToInt() to (b.west * ReportSquares.PER_DEGREE).roundToInt()
        val steps = HashMap<Pair<Int, Int>, ReportStep>()
        for (r in reports) r.step(kinds)?.let { steps[at(r.bounds)] = it }
        val out = ArrayList<Patch>()
        for (r in reports) {
            val (row, col) = at(r.bounds)
            val step = steps[row to col] ?: continue
            val ring = ArrayList<Double>()
            for ((turn, corner) in CORNERS.withIndex()) {
                val (up, right) = corner
                val point = listOf(if (up > 0) r.bounds.north else r.bounds.south, if (right > 0) r.bounds.east else r.bounds.west)
                val beside = steps[row + up to col]
                // Where three steps meet, or the edge of the data crosses two, a straight corner fits all of them.
                if (beside == step || beside != steps[row to col + right]) {
                    ring += point
                    continue
                }
                val arc = arc(r.bounds, point, up, right, turn)
                ring += arc
                if (beside != null) out += Patch(beside, (point + arc).toDoubleArray())
            }
            out += Patch(step, ring.toDoubleArray())
        }
        return out
    }

    /** The corners of a square counterclockwise from the southwest: up (1 or -1) and right (1 or -1). */
    private val CORNERS = listOf(-1 to -1, -1 to 1, 1 to 1, 1 to -1)

    /** The rounding of the corner at [point], the [turn]th of [CORNERS], as flat lat, lng pairs. */
    private fun arc(b: LatLngBounds, point: List<Double>, up: Int, right: Int, turn: Int): List<Double> {
        val high = (b.north - b.south) * CORNER
        val wide = (b.east - b.west) * CORNER
        return (0..CORNER_POINTS).flatMap { k ->
            val angle = PI + (turn + k.toDouble() / CORNER_POINTS) * PI / 2
            listOf(point[0] - up * high + high * sin(angle), point[1] - right * wide + wide * cos(angle))
        }
    }

    // ---------------------------------------------------------------- tints

    /** The one ramp of the levels, at every zoom (see [SafetyPalette]). */
    fun fill(label: CrimeLabel, dark: Boolean): String = when (label) {
        CrimeLabel.HIGH -> SafetyPalette.high(dark)
        CrimeLabel.MODERATE -> SafetyPalette.MODERATE
        CrimeLabel.LOW -> SafetyPalette.LOW
        CrimeLabel.NONE -> SafetyPalette.NO_DATA
    }

    /** Street reports have a ramp of their own: a block with more reports than its neighbors can lie in an area whose level is Low. */
    fun fill(step: ReportStep, dark: Boolean): String = when (step) {
        ReportStep.MORE -> SafetyPalette.more(dark)
        ReportStep.TYPICAL -> SafetyPalette.typical(dark)
        ReportStep.FEWER -> SafetyPalette.fewer(dark)
    }

    fun streetOpacity(step: ReportStep): Double = when (step) {
        ReportStep.MORE -> 0.36
        ReportStep.TYPICAL -> 0.28
        ReportStep.FEWER -> 0.24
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

    /** Below this zoom a large rural municipality fill is halved: the fill is a per-capita rate, so a thin-peopled area must not shout as loudly as a dense city. */
    const val MUNI_FADE_ZOOM = 7.0
    const val MUNI_FADE_FACTOR = 0.5

    /** The flat gray of a place that has no figure of its own on a map that shows its neighbors'. */
    const val NO_DATA_OPACITY = 0.16

    /** True when the overview has figures finer than the countries: then a country's own color would be a second meaning, and its land is gray. */
    fun finerThanCountries(state: SafetyMapState): Boolean =
        state.overview?.let { it.tier == OverviewTier.CITY && (it.items.isNotEmpty() || state.areas.isNotEmpty()) } == true

    // ---------------------------------------------------------------- legend

    /** What the legend names: the levels of areas, or the steps of street reports, and gray only while a gap is on the map. In the overview a gap may have a figure close in. */
    enum class LegendEntry { LOW, MODERATE, HIGH, FEWER, TYPICAL, MORE, NO_DATA, ZOOM_IN }

    /** The swatches: none while nothing on the map wears a color. */
    fun legendEntries(state: SafetyMapState, chip: SafetyChip): List<LegendEntry> {
        val ov = state.overview
        val levels = listOf(LegendEntry.LOW, LegendEntry.MODERATE, LegendEntry.HIGH)
        val gap = if (ov != null) finerThanCountries(state) && ov.backdrop.isNotEmpty() else state.areas.any { labelUnder(it.label, it.byCategory, chip) == null }
        return when {
            showsStreets(state, chip) -> listOf(LegendEntry.FEWER, LegendEntry.TYPICAL, LegendEntry.MORE)
            state.areas.isEmpty() && (ov == null || ov.items.isEmpty() && ov.backdrop.isEmpty()) -> emptyList()
            gap -> levels + if (ov != null) LegendEntry.ZOOM_IN else LegendEntry.NO_DATA
            else -> levels
        }
    }

    /** The level of the place under street reports, the one its safety page shows, for the legend to name beside their steps; null when nothing gives one. */
    fun levelUnderStreets(state: SafetyMapState, chip: SafetyChip): CrimeLabel? =
        if (!showsStreets(state, chip)) null
        else state.figure?.let { labelUnder(it.label, it.byCategory, chip) } ?: state.centerArea?.let { labelUnder(it.label, it.byCategory, chip) }

    /** The legend's main line: what the colors stand for, or why there are none. */
    enum class Caption { LOADING, STREETS, COUNTRIES, CITIES, AREAS, FIGURE, NO_DATA }

    /** True when where the street reports stand takes the second line, so the legend never grows to a third. */
    fun reportLine(state: SafetyMapState, chip: SafetyChip): Boolean = state.answered && when (state.reportState) {
        ReportState.NONE, ReportState.SHOWN -> false
        // Where there is no figure either, "no crime data" says more than "no street reports".
        ReportState.EMPTY -> caption(state, chip) != Caption.NO_DATA
        else -> true
    }

    fun caption(state: SafetyMapState, chip: SafetyChip): Caption {
        val ov = state.overview
        return when {
            !state.answered -> Caption.LOADING
            showsStreets(state, chip) -> Caption.STREETS
            ov != null && finerThanCountries(state) -> Caption.CITIES
            ov != null -> if (ov.items.isEmpty() && ov.backdrop.isEmpty()) Caption.NO_DATA else Caption.COUNTRIES
            state.figure != null -> Caption.FIGURE
            state.areas.isNotEmpty() -> Caption.AREAS
            else -> Caption.NO_DATA
        }
    }

    // ---------------------------------------------------------------- tap

    /**
     * What a tap on a close view hits: "" for a square of street reports, a shaded area's name, null for nothing. Only what [chip]
     * shows can catch it.
     */
    fun tapHit(state: SafetyMapState, lat: Double, lng: Double, chip: SafetyChip): String? {
        if (state.overview != null) return null
        val kinds = categoriesFor(chip)
        val street = state.streets && state.reports?.squares.orEmpty().any { r ->
            lat in r.bounds.south..r.bounds.north && lng in r.bounds.west..r.bounds.east && r.step(kinds) != null
        }
        if (street) return ""
        return state.areas.firstOrNull { it.holds(lat, lng) && labelUnder(it.label, it.byCategory, chip) != null }?.name
    }
}
