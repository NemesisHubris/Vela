package app.vela.ui.map

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.net.ValidatedEdge
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.OverviewItem
import app.vela.core.safety.OverviewTier
import app.vela.core.safety.SafetyRepository
import app.vela.ui.place.SafetyNotes
import app.vela.ui.place.SafetyOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/** Keeps the map's safety sources and layers in step with the feed, the chip and the style, and the feed with the switches. */
@Composable
@androidx.compose.runtime.NonRestartableComposable
internal fun SafetyLayerEffects(styleRefState: MutableState<Style?>, safetyOn: Boolean, navMode: Boolean) {
    val ctx = LocalContext.current
    SafetyLayer.ensure(ctx)
    val dark = app.vela.ui.theme.isMapDark()
    LaunchedEffect(safetyOn, navMode) {
        if (safetyOn && !navMode) snapshotFlow { SafetyNotes.on.value }.collect { SafetyLayerFeed.refresh() }
    }
    LaunchedEffect(safetyOn, navMode, dark) {
        combine(snapshotFlow { styleRefState.value }, SafetyLayerFeed.state, snapshotFlow { SafetyLayer.chip.value }) { style, state, chip -> Triple(style, state, chip) }
            .collectLatest { (style, state, chip) ->
                if (style == null) return@collectLatest
                val shown = if (safetyOn && !navMode) state else SafetyMapState()
                SafetyLayerDrawing.of(style).show(shown, SafetyLayerLogic.effectiveChip(chip, shown.kinds), dark)
            }
    }
    if (safetyOn) DisposableEffect(Unit) {
        val connectivity = ctx.getSystemService(ConnectivityManager::class.java)
        // Signal ticks keep the network validated: only a connection coming back asks again.
        val edge = ValidatedEdge()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (edge.back(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))) SafetyLayerFeed.onConnected()
            }

            override fun onLost(network: Network) { edge.back(false) }
        }
        val registered = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
        onDispose { if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) } }
    }
}

private const val HEAT_SRC = "vela-safety-src"
private const val HEAT = "vela-safety-heat"
private const val AREA_SRC = "vela-safety-area-src"
private const val AREA_FILL = "vela-safety-fill"
private const val AREA_LINE = "vela-safety-line"
private const val OV_BACK_SRC = "vela-safety-ov-back"
private const val OV_BACK_FILL = "vela-safety-ov-back-fill"
private const val OV_BACK_LINE = "vela-safety-ov-back-line"
private const val OV_POLY_SRC = "vela-safety-ov-poly"
private const val OV_FILL = "vela-safety-ov-fill"
private const val OV_LINE = "vela-safety-ov-line"
private const val OV_CIRC_SRC = "vela-safety-ov-circ"
private const val OV_CIRC_FILL = "vela-safety-ov-circ-fill"
private const val OV_CIRC_LINE = "vela-safety-ov-circ-line"
private const val OV_DOT_SRC = "vela-safety-ov-pt"
private const val OV_DOT = "vela-safety-ov-dot"

/**
 * The safety sources and layers of one loaded [style]. Features are built off the main thread, and a source is written only when
 * what it draws changed, so a pan over figures already on the map uploads nothing. Main thread only.
 */
internal class SafetyLayerDrawing private constructor(private val style: Style) {
    /** What each source was last given. */
    private val drawn = HashMap<String, Any>()

    suspend fun show(s: SafetyMapState, chip: SafetyChip, dark: Boolean) {
        val empty = s.overview == null && s.areas.isEmpty() && s.figure == null && s.reports == null
        if (empty && drawn.isEmpty()) return
        val points = s.reports?.points.orEmpty()
        val categories = SafetyLayerLogic.categoriesFor(chip)
        val picked = withContext(Dispatchers.Default) { if (chip == SafetyChip.ALL) points else points.filter { it.cat in categories } }
        val strength = withContext(Dispatchers.Default) { SafetyLayerLogic.heatStrength(picked) }
        if (!style.isFullyLoaded) return
        addLayers()

        // The strength goes first, so new reports are never drawn with the strength of another city.
        style.getLayer(HEAT)?.setProperties(PropertyFactory.heatmapIntensity(byZoom(strength)))
        put(HEAT_SRC, s.reports to chip) { picked.map { p -> Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply { addNumberProperty("w", p.w) } } }

        val under = if (picked.isEmpty()) 1.0 else SafetyLayerLogic.AREA_UNDER_REPORTS
        style.getLayer(AREA_FILL)?.setProperties(PropertyFactory.fillOpacity(Expression.product(Expression.get("o"), Expression.literal(under * darkGain(dark)))))
        put(AREA_SRC, listOf(s.areas, s.figure, chip)) { areaFeatures(s, chip) }

        val overview = s.overview
        val gain = darkGain(dark)
        listOf(OV_BACK_FILL, OV_CIRC_FILL).forEach { id ->
            style.getLayer(id)?.setProperties(PropertyFactory.fillOpacity(Expression.product(Expression.get("o"), Expression.literal(gain))))
        }
        style.getLayer(OV_DOT)?.setProperties(PropertyFactory.circleStrokeColor(if (dark) "#E8EAED" else "#FFFFFF"))
        val key = listOf(overview, chip)
        put(OV_BACK_SRC, key) {
            overview?.backdrop.orEmpty().flatMap { country ->
                // Under finer figures a country is a faint backdrop; in the country view it is the figure itself.
                rings(country, chip) { if (overview?.tier == OverviewTier.COUNTRY) SafetyLayerLogic.overviewOpacity(it) else SafetyLayerLogic.BACKDROP_OPACITY }
            }
        }
        val (dots, places) = overview?.items.orEmpty().partition { it.dot }
        val (circles, outlined) = places.partition { it.rings.isEmpty() }
        put(OV_POLY_SRC, key) { outlined.flatMap { rings(it, chip, SafetyLayerLogic::overviewOpacity) } }
        put(OV_CIRC_SRC, key) { circles.flatMap { rings(it, chip, SafetyLayerLogic::overviewOpacity) } }
        put(OV_DOT_SRC, key) {
            dots.mapNotNull { dot ->
                val label = SafetyLayerLogic.labelUnder(dot.label, dot.byCategory, chip) ?: return@mapNotNull null
                Feature.fromGeometry(Point.fromLngLat(dot.lng, dot.lat)).apply { addStringProperty("c", SafetyLayerLogic.fill(label)) }
            }
        }
    }

    private fun areaFeatures(s: SafetyMapState, chip: SafetyChip): List<Feature> {
        val areas = s.areas.mapNotNull { area ->
            val label = SafetyLayerLogic.labelUnder(area.label, area.byCategory, chip) ?: return@mapNotNull null
            area.polygons.map { polygon(it, label, SafetyLayerLogic.areaOpacity(label)) }
        }
        val figure = s.figure?.let { f ->
            SafetyLayerLogic.labelUnder(f.label, f.byCategory, chip)?.let { label -> f.rings.map { polygon(listOf(it), label, SafetyLayerLogic.areaOpacity(label)) } }
        }
        return areas.flatten() + figure.orEmpty()
    }

    private fun rings(item: OverviewItem, chip: SafetyChip, opacity: (CrimeLabel) -> Double): List<Feature> {
        val label = SafetyLayerLogic.labelUnder(item.label, item.byCategory, chip) ?: return emptyList()
        return item.polygons().map { polygon(listOf(it), label, opacity(label)) }
    }

    /** [rings] are the outer ring and its holes, flat lat, lng pairs. */
    private fun polygon(rings: List<DoubleArray>, label: CrimeLabel, opacity: Double): Feature =
        Feature.fromGeometry(Polygon.fromLngLats(rings.map(::closedRing))).apply {
            addStringProperty("c", SafetyLayerLogic.fill(label))
            addNumberProperty("o", opacity)
        }

    /** The bundled tables leave out the closing corner; without it MapLibre drops part of the shape at a tile edge. */
    private fun closedRing(r: DoubleArray): List<Point> {
        val corners = List(r.size / 2) { Point.fromLngLat(r[2 * it + 1], r[2 * it]) }
        return if (corners.first() == corners.last()) corners else corners + corners.first()
    }

    /** Writes [id] when [key], what its features are made from, is not what it already shows. */
    private suspend fun put(id: String, key: Any, features: () -> List<Feature>) {
        if (drawn[id] == key) return
        val made = withContext(Dispatchers.Default) { FeatureCollection.fromFeatures(features()) }
        if (!style.isFullyLoaded) return
        style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(made)
        drawn[id] = key
    }

    private fun addLayers() {
        if (style.getLayer(AREA_FILL) != null) return
        listOf(OV_BACK_SRC, OV_POLY_SRC, OV_CIRC_SRC, OV_DOT_SRC, AREA_SRC, HEAT_SRC).forEach { style.ensureEmptyGeoJson(it) }
        val color = Expression.toColor(Expression.get("c"))
        fun fill(id: String, src: String, opacity: Expression = Expression.get("o")) =
            FillLayer(id, src).withProperties(PropertyFactory.fillColor(color), PropertyFactory.fillOpacity(opacity))
        fun line(id: String, src: String, width: Float, opacity: Float) = LineLayer(id, src).withProperties(
            PropertyFactory.lineColor(color), PropertyFactory.lineWidth(width), PropertyFactory.lineOpacity(opacity), PropertyFactory.lineJoin("round"),
        )
        val fade = Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            Expression.stop(SafetyLayerLogic.MUNI_FADE_ZOOM - 1.5, Expression.product(Expression.get("o"), Expression.literal(SafetyLayerLogic.MUNI_FADE_FACTOR))),
            Expression.stop(SafetyLayerLogic.MUNI_FADE_ZOOM, Expression.get("o")),
        )
        placeShading(
            listOf(
                fill(OV_BACK_FILL, OV_BACK_SRC),
                line(OV_BACK_LINE, OV_BACK_SRC, 1f, 0.5f).withProperties(PropertyFactory.lineDasharray(arrayOf(2f, 2f))),
                fill(OV_FILL, OV_POLY_SRC, fade),
                line(OV_LINE, OV_POLY_SRC, 0.8f, 0.5f),
                fill(OV_CIRC_FILL, OV_CIRC_SRC),
                line(OV_CIRC_LINE, OV_CIRC_SRC, 1f, 0.6f),
                fill(AREA_FILL, AREA_SRC),
                line(AREA_LINE, AREA_SRC, 0.8f, 0.5f),
                heat(),
            ),
        )
        style.place(
            CircleLayer(OV_DOT, OV_DOT_SRC).withProperties(
                PropertyFactory.circleRadius(5f), PropertyFactory.circleColor(color), PropertyFactory.circleOpacity(0.9f), PropertyFactory.circleStrokeWidth(1.2f),
            ),
            MapLayerOrder.drawingLabels(StyleStack(style)),
        )
    }

    private fun heat() = HeatmapLayer(HEAT, HEAT_SRC).withProperties(
        PropertyFactory.heatmapWeight(Expression.get("w")),
        PropertyFactory.heatmapRadius(byZoom(SafetyLayerLogic.HEAT_RADIUS)),
        PropertyFactory.heatmapOpacity(SafetyPalette.HEAT_OPACITY),
        PropertyFactory.heatmapColor(
            Expression.interpolate(
                Expression.linear(), Expression.heatmapDensity(),
                *SafetyPalette.HEAT.map { (density, hex, alpha) -> Expression.stop(density, rgba(hex, alpha)) }.toTypedArray(),
            ),
        ),
    )

    /** Adds [layers], bottom to top, where [MapLayerOrder.shapes] puts a shading: over the roads and any imagery, under the route and every label. */
    private fun placeShading(layers: List<Layer>) {
        var slot = MapLayerOrder.shapes(StyleStack(style))
        for (layer in layers) {
            style.place(layer, slot)
            if (slot is MapLayerOrder.Slot.Above) slot = MapLayerOrder.Slot.Above(layer.id)
        }
    }

    private fun byZoom(stops: List<Pair<Double, Double>>) =
        Expression.interpolate(Expression.linear(), Expression.zoom(), *stops.map { (zoom, value) -> Expression.stop(zoom, value) }.toTypedArray())

    private fun rgba(hex: String, alpha: Double): Expression {
        val c = android.graphics.Color.parseColor(hex)
        return Expression.rgba(android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c), alpha)
    }

    companion object {
        /** The dark map swallows the light tints, so they are drawn stronger there. */
        private fun darkGain(dark: Boolean) = if (dark) 1.5 else 1.0

        private var latest: SafetyLayerDrawing? = null

        /** The drawing of [style]; a reloaded style starts over with nothing drawn. */
        fun of(style: Style): SafetyLayerDrawing = latest?.takeIf { it.style === style } ?: SafetyLayerDrawing(style).also { latest = it }
    }
}

/** A tap on the shaded map opens the safety page for that spot. True when the tap hit the shading. */
internal object SafetyLayerTap {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** [box] is the finger's reach around the tap, in screen pixels. */
    fun handle(map: org.maplibre.android.maps.MapLibreMap, box: android.graphics.RectF, tapped: LatLng, navMode: Boolean): Boolean {
        // The page needs an answer from the repository: while that is not allowed the tap belongs to the map.
        if (!SafetyLayer.on.value || navMode || !SafetyNotes.allowed()) return false
        val state = SafetyLayerFeed.state.value
        val corner = map.projection.fromScreenLocation(android.graphics.PointF(box.right, box.bottom))
        val reach = abs(corner.latitude - tapped.lat) to SafetyRepository.lngDelta(corner.longitude, tapped.lng)
        val name = SafetyLayerLogic.tapHit(state, tapped.lat, tapped.lng, reach, SafetyLayerLogic.effectiveChip(SafetyLayer.chip.value, state.kinds)) ?: return false
        scope.launch {
            val a = runCatching { SafetyNotes.assess(tapped) }.getOrNull() ?: return@launch
            SafetyOverlay.show(a, name.ifEmpty { app.vela.ui.AppLocale.appResources?.getString(R.string.safety_this_spot).orEmpty() }, tapped)
        }
        return true
    }
}
