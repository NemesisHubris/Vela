package app.vela.ui.map

import app.vela.core.data.LowDataMode
import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.safety.AdminNames
import app.vela.core.safety.CityOutlines
import app.vela.core.safety.HoodShape
import app.vela.core.safety.FigureScope as PageScope
import app.vela.core.safety.OverviewTier
import app.vela.core.safety.ReportSquares
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyOverview
import app.vela.core.safety.SafetyPageModels
import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.SafetyResult
import app.vela.core.safety.SafetyTier
import app.vela.core.safety.SafetyUsLocal
import app.vela.core.safety.UsNeighbors
import app.vela.core.safety.UsScope
import app.vela.ui.MemoryPressure
import app.vela.ui.place.SafetyNotes
import app.vela.ui.place.SafetyTexts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Report counts that came with the app. [current] is true when a request could add nothing to them. */
class BakedReports(val reports: SafetyReports?, val current: Boolean)

/** Where [SafetyFeed] gets its figures. Only [boundary], [closerFigure] and [reports] may use the network. */
interface SafetyFigures {
    fun overview(view: LayerView): SafetyOverviewShown

    /** The outlined areas in and around the view. */
    fun areas(view: LayerView): List<HoodShape>

    /** The figure that stands for the view when no area holds its center, from what is on the phone; null in the open sea. */
    suspend fun figure(view: LayerView): AreaFigure?

    /** The same figure from the source a place at the center is answered by, which may know a smaller area than its country. */
    suspend fun closerFigure(view: LayerView): AreaFigure?

    /** [figure] with its boundary, or null when nobody has one. */
    suspend fun boundary(figure: AreaFigure): AreaFigure?

    /** True when somebody publishes single reports at the center of the view. */
    fun hasReports(view: LayerView): Boolean

    /** The reports of [box] that are already on the phone. */
    suspend fun baked(box: List<Double>): BakedReports
    suspend fun reports(box: List<Double>): SafetyResult<SafetyReports>

    /** The next [reports] for [box] asks again although the last one failed a moment ago. */
    fun retry(box: List<Double>)
}

/**
 * Turns settled map views into [SafetyMapState]. The bundled figures of a view are published first, usually at once; street
 * reports follow when they arrive, and a load that fails is tried again by itself and leaves the bundled figures standing.
 *
 * [scope] must run one thing at a time: the fields below have no lock.
 */
class SafetyFeed(
    private val figures: SafetyFigures,
    private val scope: CoroutineScope,
    /** The waits before a failed load is tried again. After the last one only a new view or [retry] asks. */
    private val retryAfterMs: List<Long> = listOf(10_000, 30_000),
    private val now: () -> Long = System::currentTimeMillis,
    /** How long the map rests before a figure for a smaller area is asked for. */
    private val restMs: Long = 1_000,
) {
    private class Kept(val box: List<Double>, val atMs: Long, val reports: SafetyReports?)

    private class Request(val box: List<Double>) {
        var job: Job? = null
        /** When the request now out was sent; null while it waits to be tried again. */
        var sentAt: Long? = null
    }

    private val views = MutableStateFlow<LayerView?>(null)
    private val shown = MutableStateFlow(SafetyMapState())
    val state: StateFlow<SafetyMapState> = shown.asStateFlow()

    private val kept = object : LinkedHashMap<List<Double>, Kept>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<Double>, Kept>) = size > MAX_KEPT
    }
    private var request: Request? = null

    /** The box of the view on screen while it wants street reports. */
    private var wanted: List<Double>? = null
    private var shownView: LayerView? = null

    /** What the phone already has for the view on screen: drawn while its street reports load, and when they do not. */
    private var onPhone: SafetyReports? = null
    private var boundaryJob: Job? = null

    init {
        scope.launch { views.collectLatest { if (it == null) hide() else show(it) } }
    }

    /** The map settled on [view]; null while the layer is off. */
    fun onView(view: LayerView?) { views.value = view }

    /** The user asked for the street reports again. */
    fun retry() {
        scope.launch {
            val box = wanted ?: return@launch
            stopRequest()
            figures.retry(box)
            askReports(box)
        }
    }

    /** Frees the street reports of places that are not on screen. */
    fun trim() {
        scope.launch { kept.values.removeAll { it.reports !== shown.value.reports } }
    }

    private fun hide() {
        stopRequest()
        wanted = null
        onPhone = null
        shownView = null
        shown.value = SafetyMapState()
    }

    private suspend fun show(view: LayerView) {
        // The figures of another place go at once: its name must not stand over this one while the new figures are looked up.
        if (shownView?.let { SafetyLayerLogic.boxesMeet(boxOf(it), boxOf(view)) } == false) shown.value = SafetyMapState()
        shownView = view
        if (view.zoom < SafetyLayerLogic.MIN_ZOOM) {
            stopRequest()
            wanted = null
            onPhone = null
            val areas = if (view.zoom >= SafetyLayerLogic.AREA_ZOOM) figures.areas(view) else emptyList()
            shown.value = SafetyMapState(answered = true, overview = figures.overview(view), areas = areas)
            note(shown.value)
        } else {
            showClose(view)
        }
    }

    private suspend fun showClose(view: LayerView) {
        val areas = figures.areas(view)
        val outlined = SafetyLayerLogic.standFor(view, areas)
        val figure = if (outlined) null else figures.figure(view)
        val before = shown.value
        shown.value = SafetyMapState(
            answered = true, areas = areas, figure = if (figure?.sameAs(before.figure) == true) before.figure else figure,
            reports = before.reports, reportState = before.reportState, box = boxOf(view),
            centerArea = areas.firstOrNull { it.holds(view.centerLat, view.centerLng) },
        )
        val box = boxOf(view)
        val useful = !outlined || view.zoom >= SafetyLayerLogic.REPORTS_ZOOM
        // Many police services are only in the counts on the phone, so those are drawn whether or not a live feed is there.
        val live = useful && figures.hasReports(view)
        val baked = if (useful) figures.baked(box) else null
        onPhone = baked?.reports
        wanted = box.takeIf { live && baked?.current != true && view.held == null }
        when {
            wanted != null -> askReports(box)
            else -> {
                stopRequest()
                val old = keptFor(box).takeIf { live && baked?.current != true }
                val state = if (onPhone != null) ReportState.SHOWN else view.held.takeIf { live } ?: ReportState.NONE
                if (old != null) publish(old) else shown.update { it.copy(reports = onPhone, reportState = state) }
            }
        }
        note(shown.value)
        if (view.held != null) return
        askBoundary()
        // Last, because this function is left when the map moves on.
        askCloser(view)
    }

    /** Asks for a smaller area than the country or city in the legend, unless street reports are what the map shows. */
    private suspend fun askCloser(view: LayerView) {
        val figure = shown.value.figure ?: return
        if (figure.us != null || figure.scope !in WIDE || shown.value.streets) return
        delay(restMs)
        val closer = figures.closerFigure(view)?.takeIf { it.scope != FigureScope.COUNTRY && it.name != figure.name } ?: return
        shown.update { if (it.figure === figure) it.copy(figure = closer) else it }
        note(shown.value)
    }

    private fun askBoundary() {
        val figure = shown.value.figure?.takeIf { it.us != null && it.rings.isEmpty() } ?: return
        boundaryJob?.cancel()
        boundaryJob = scope.launch {
            val outlined = figures.boundary(figure) ?: return@launch
            shown.update { if (it.figure === figure) it.copy(figure = outlined) else it }
        }
    }

    private fun askReports(box: List<Double>) {
        keptFor(box)?.let { publish(it); return }
        val out = request
        // Panning inside one box neither starts its load over nor cuts the wait after a failure short.
        if (out != null && out.box == box) return
        shown.update { s -> s.copy(reports = s.reports?.takeIf { reachesInto(it, box) } ?: onPhone, reportState = ReportState.LOADING) }
        val since = out?.sentAt
        // A request for a view that touches this one is left to land, or a map that keeps moving would never get an answer.
        if (out != null && since != null && now() - since < ViewFetch.WIRE_DEADLINE_MS && SafetyLayerLogic.boxesMeet(out.box, box)) return
        stopRequest()
        val next = Request(box)
        request = next
        next.job = scope.launch { load(next) }
    }

    private suspend fun load(r: Request) {
        for (attempt in 0..retryAfterMs.size) {
            if (attempt > 0) {
                shown.update { it.copy(reportState = ReportState.FAILED) }
                delay(retryAfterMs[attempt - 1])
                figures.retry(r.box)
                shown.update { it.copy(reportState = ReportState.LOADING) }
            }
            r.sentAt = now()
            val answer = figures.reports(r.box)
            r.sentAt = null
            if (answer != SafetyResult.Failed) kept[r.box] = Kept(r.box, now(), (answer as? SafetyResult.Data)?.value)
            val box = wanted
            if (box != r.box || answer != SafetyResult.Failed) {
                request = null
                box?.let(::askReports)
                note(shown.value)
                return
            }
            note(shown.value, "reports failed attempt=${attempt + 1}")
        }
        request = null
        shown.update { it.copy(reportState = ReportState.FAILED) }
    }

    private fun publish(k: Kept) {
        // Part of the reports says less than whole counts that are already on the phone.
        val r = k.reports?.takeIf { !it.partial || onPhone == null } ?: onPhone
        shown.update {
            it.copy(reports = r, reportState = if (r == null || (r.squares.isEmpty() && !r.partial)) ReportState.EMPTY else ReportState.SHOWN)
        }
    }

    private fun keptFor(box: List<Double>): Kept? = kept.values.lastOrNull {
        now() - it.atMs < KEEP_MS && (it.box == box || (SafetyLayerLogic.boxHolds(it.box, box) && it.reports?.partial != true))
    }

    private fun reachesInto(reports: SafetyReports, box: List<Double>): Boolean =
        kept.values.any { it.reports === reports && SafetyLayerLogic.boxesMeet(it.box, box) }

    private fun stopRequest() {
        request?.job?.cancel()
        request = null
    }

    private fun boxOf(v: LayerView) = SafetyLayerLogic.roundBox(v.south, v.west, v.north, v.east)

    private fun note(s: SafetyMapState, text: String = "layer ${if (s.overview != null) "overview" else "close view"}") {
        val ov = s.overview?.let { " tier=${it.tier.name.lowercase()} items=${it.items.size} backdrop=${it.backdrop.size}" }.orEmpty()
        val points = s.reports?.let { " streets=${s.streets} ${if (it.bakedPeriod != null) "baked" else "squares"}=${it.squares.size} partial=${it.partial}" }.orEmpty()
        runCatching { android.util.Log.i("VelaSafety", "$text$ov areas=${s.areas.size} figure=${s.figure?.scope?.name?.lowercase()} reports=${s.reportState.name.lowercase()}$points") }
    }

    companion object {
        /** Figures of areas so large that the page of a place in them may name a smaller one. */
        private val WIDE = setOf(FigureScope.COUNTRY, FigureScope.CITY)

        /** How long street reports are drawn again without asking. */
        const val KEEP_MS = 10 * 60_000L

        /** Boxes of street reports held in memory; a big city's holds up to 50,000 of them. */
        const val MAX_KEPT = 6
    }
}

/** The app's one [SafetyFeed], fed by the map's settled views. */
object SafetyLayerFeed {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val feed = SafetyFeed(AppSafetyFigures, CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)))
    val state: StateFlow<SafetyMapState> = feed.state

    init {
        MemoryPressure.register { level -> if (MemoryPressure.isSevere(level)) feed.trim() }
    }

    @Volatile private var last: LayerView? = null
    @Volatile private var navigating = false

    fun onViewport(south: Double, west: Double, north: Double, east: Double, zoom: Double, offline: Boolean, navMode: Boolean) {
        last = LayerView(south, west, north, east, zoom)
        navigating = navMode
        refresh(offline)
    }

    /** Asks for the last view again: a switch or the connection changed. */
    fun refresh(offline: Boolean = SafetyNotes.offline.value) {
        val held = SafetyLayerLogic.held(SafetyNotes.on.value, offline, LowDataMode.enabled)
        feed.onView(last?.takeIf { SafetyLayer.on.value && !navigating }?.copy(held = held))
    }

    fun retry() = feed.retry()

    /** Newer counts were downloaded: the ones kept for the last map box are old. */
    fun onNewCounts() = AppSafetyFigures.forgetSquares()

    /** The phone has a working connection again: street reports that waited for one are asked for without the map moving. */
    fun onConnected() {
        SafetyNotes.offline.value = false
        when (state.value.reportState) {
            ReportState.OFFLINE -> refresh()
            ReportState.FAILED -> retry()
            else -> Unit
        }
    }
}

/** The bundled tables and the repository the place sheet reads too. */
private object AppSafetyFigures : SafetyFigures {
    private val world by lazy { overviewIn(OverviewTier.COUNTRY, listOf(-90.0, -180.0, 90.0, 180.0)) }
    private var region: Pair<Any, SafetyOverviewShown>? = null

    /** The box is a grid step wider than the view, so most pans get the very same object and nothing is drawn again. */
    override fun overview(view: LayerView): SafetyOverviewShown {
        val tier = SafetyOverview.tierFor(view.zoom, SafetyLayerLogic.MIN_ZOOM) ?: OverviewTier.CITY
        if (tier == OverviewTier.COUNTRY) return world
        val outlined = view.zoom >= SafetyLayerLogic.AREA_ZOOM
        val key = SafetyLayerLogic.wideBox(view, MIN_STEP) to outlined
        region?.takeIf { it.first == key }?.let { return it.second }
        val all = overviewIn(tier, key.first)
        // A city whose areas are drawn needs no circle, and one whose boundary is known is drawn in it.
        val drawn = if (outlined) {
            val areas = areas(view)
            SafetyOverviewShown(tier, all.items.filterNot { c -> areas.any { it.holds(c.lat, c.lng) } }.map(SafetyOverview::inBoundary), all.backdrop)
        } else all
        return drawn.also { region = key to it }
    }

    private fun overviewIn(tier: OverviewTier, box: List<Double>): SafetyOverviewShown {
        val (south, west, north, east) = box
        val land = SafetyOverview.backdrop(south, west, north, east, detailed = tier == OverviewTier.CITY)
        val filled = land.mapTo(HashSet()) { it.name }
        // A country whose land is tinted needs no dot; the dots are for the islands too small to have an outline here.
        val items = SafetyOverview.items(tier, south, west, north, east).filterNot { it.dot && it.name in filled }
        return SafetyOverviewShown(tier, items, land)
    }

    override fun areas(view: LayerView): List<HoodShape> {
        val (south, west, north, east) = SafetyLayerLogic.wideBox(view, MIN_STEP)
        val shapes = SafetyNotes.repository.shapesIn(south, west, north, east)
        return if (shapes.isEmpty()) shapes else shapes + UsNeighbors.beside(shapes, south, west, north, east)
    }

    override suspend fun figure(view: LayerView): AreaFigure? {
        val center = LatLng(view.centerLat, view.centerLng)
        SafetyUsLocal.inView(LatLngBounds(view.south, view.west, view.north, view.east))?.let { us ->
            val scope = when (us.scope) { UsScope.CITY -> FigureScope.CITY; UsScope.COUNTY -> FigureScope.COUNTY; UsScope.STATE -> FigureScope.STATE }
            return AreaFigure(us.name, us.label, scope, us.year, us.item.byCategory.filterKeys { it in us.chipCategories }, us.item.rings, us)
        }
        return attempt { SafetyNotes.repository.local(center) }?.let { figureOf(it, center) }
    }

    override suspend fun closerFigure(view: LayerView): AreaFigure? {
        val center = LatLng(view.centerLat, view.centerLng)
        return attempt { SafetyNotes.repository.assess(center) }?.let { figureOf(it, center) }
    }

    /** The area and the level the safety page of [center] names, so the map and the page agree. */
    private fun figureOf(a: SafetyAssessment, center: LatLng): AreaFigure? {
        val words = SafetyTexts.current()
        val page = SafetyPageModels.of(a, words) ?: return null
        val c = a.classification ?: return null
        // The page of a spot counts the reports around it; the figure is the one its level comes from.
        val spot = page.scope == PageScope.POINT
        val country = page.scope == PageScope.COUNTRY || spot && c.tier == SafetyTier.COUNTRY
        val scope = when {
            country -> FigureScope.COUNTRY
            spot || page.scopeWord == words.areaWord(PageScope.CITY.phrase) -> FigureScope.CITY
            else -> FigureScope.AREA
        }
        return AreaFigure(
            name = if (spot) AdminNames.display(c.areaName) else page.area, label = page.level, scope = scope,
            period = if (spot) words.period(c.monthsLabel) else page.sourcePeriod,
            byCategory = c.labelsByCategory().ifEmpty { mapOf(SafetyCategory.VIOLENCE to c.label) },
            rings = if (scope == FigureScope.CITY) CityOutlines.at(center) else emptyList(), unit = page.scopeWord,
        )
    }

    override suspend fun boundary(figure: AreaFigure): AreaFigure? {
        val rings = attempt { SafetyNotes.usOutlines.rings(figure.us ?: return@attempt null) }
        return rings?.takeIf { it.isNotEmpty() }?.let { figure.outlined(it) }
    }

    override fun hasReports(view: LayerView) = SafetyNotes.repository.listsReportsAt(LatLng(view.centerLat, view.centerLng))

    @Volatile private var squares: Pair<List<Double>, BakedReports>? = null

    fun forgetSquares() { squares = null }

    override suspend fun baked(box: List<Double>): BakedReports {
        squares?.takeIf { it.first == box }?.let { return it.second }
        val (south, west, north, east) = box
        val view = attempt { SafetyNotes.repository.baked(south, west, north, east) } ?: return BakedReports(null, false)
        // The legend gives the months of the police service with the most squares in view.
        val main = view.squares.groupingBy { it.source }.eachCount().maxByOrNull { it.value }?.key
        val reports = main?.let { SafetyReports(view.forMap, 0, partial = false, bakedPeriod = it.periodLabel) }
        return BakedReports(reports, view.current).also { squares = box to it }
    }

    override suspend fun reports(box: List<Double>): SafetyResult<SafetyReports> {
        val (south, west, north, east) = box
        return when (val answer = attempt { SafetyNotes.repository.layerData(south, west, north, east) }) {
            null, SafetyResult.Failed -> SafetyResult.Failed
            SafetyResult.Empty -> SafetyResult.Empty
            is SafetyResult.Data -> when (val data = answer.value) {
                is SafetyRepository.LayerData.Area -> SafetyResult.Empty
                is SafetyRepository.LayerData.Points -> SafetyResult.Data(
                    SafetyReports(
                        ReportSquares.of(data.records), data.fromDay, data.partial,
                    ),
                )
            }
        }
    }

    override fun retry(box: List<Double>) {
        val (south, west, north, east) = box
        SafetyNotes.repository.retryLayer(south, west, north, east)
    }

    /** [ask] off this thread; null when it throws. */
    private suspend fun <T> attempt(ask: suspend () -> T): T? = withContext(Dispatchers.IO) {
        try {
            ask()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** The smallest grid step of a bundled lookup, in degrees (about 14 km): a whole town center at once. */
    private const val MIN_STEP = 0.125
}
