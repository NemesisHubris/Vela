package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate

/** Loads what the map layer draws for a view from [sources]; [profileAt] names the source that answers at a point. */
internal class LayerLoader(
    private val sources: Map<String, SafetySource>,
    private val backoff: SourceBackoff,
    private val today: () -> LocalDate,
    private val profileAt: (LatLng) -> SafetyProfile?,
) {
    /** See [SafetyRepository.layerData]. */
    suspend fun load(south: Double, west: Double, north: Double, east: Double): SafetyResult<SafetyRepository.LayerData> {
        val center = LatLng((south + north) / 2, Longitudes.center(west, east))
        val main = profileAt(center) ?: return SafetyResult.Empty
        val eastU = if (west > east) east + 360.0 else east
        val halfDiagM = SafetyScorer.distanceM(center.lat, (west + eastU) / 2, north, eastU).toInt()
        val req = SafetyRequest(center, SafetyWindow(today()), halfDiagM.coerceIn(SAFETY_RADIUS_M, SafetyRepository.LAYER_RADIUS_M))
        val mainData = when (val result = loadCenter(main, req)) {
            SafetyResult.Failed -> return SafetyResult.Failed
            SafetyResult.Empty -> return SafetyResult.Empty
            is SafetyResult.Data -> when (val data = result.value) {
                is AreaData -> return SafetyResult.Data(SafetyRepository.LayerData.Area(data))
                is PointData -> data
            }
        }

        val others = cornersOf(south, west, north, east).mapNotNull { profileAt(it) }.distinctBy { it.sourceId }
            .filter { it.sourceId != main.sourceId && it.within(req.radiusM, center) }
        val otherResults = coroutineScope { others.map { async { loadCorner(it, req) } }.awaitAll() }
        val neighbors = otherResults.mapNotNull { (it as? SafetyResult.Data)?.value as? PointData }

        val merger = ReportMerger(req.window) { it.lat in south..north && Longitudes.inBox(it.lng, west, east) }
        merger.add(mainData)
        val left = merger.addNeighbors(mainData, neighbors)
        val cutShort = halfDiagM > SafetyRepository.LAYER_RADIUS_M || SafetyResult.Failed in otherResults || left > 0
        return SafetyResult.Data(merger.result(mainData.periodLabel, cutShort))
    }

    private suspend fun loadCenter(profile: SafetyProfile, req: SafetyRequest): SafetyResult<SafetyData> {
        if (backoff.sourceWaiting(profile)) return SafetyResult.Failed
        val result = sources.getValue(profile.sourceId).loadSafely(req)
        if (result == SafetyResult.Failed) backoff.markSource(profile)
        return result
    }

    private suspend fun loadCorner(profile: SafetyProfile, req: SafetyRequest): SafetyResult<SafetyData> {
        if (backoff.sourceWaiting(profile) || backoff.cornerWaiting(profile)) return SafetyResult.Failed
        val result = sources.getValue(profile.sourceId).loadSafely(req)
        if (result == SafetyResult.Failed) backoff.markCorner(profile)
        return result
    }
}

internal fun cornersOf(south: Double, west: Double, north: Double, east: Double): List<LatLng> =
    listOf(LatLng(south, west), LatLng(south, east), LatLng(north, west), LatLng(north, east))

internal fun centerAndCorners(south: Double, west: Double, north: Double, east: Double): List<LatLng> =
    listOf(LatLng((south + north) / 2, Longitudes.center(west, east))) + cornersOf(south, west, north, east)

/**
 * Joins the reports of several sources for one view, over [window] and where [inView]. The order of the calls matters: a report that an
 * earlier source already gave is left out, and every source moves [fromDay] to the latest start so far.
 */
private class ReportMerger(private val window: SafetyWindow, private val inView: (CrimeRecord) -> Boolean) {
    private val records = ArrayList<CrimeRecord>()
    private val seen = HashMap<Long, MutableList<CrimeRecord>>()
    private var fromDay = Long.MIN_VALUE
    private var partial = false

    fun add(data: PointData) {
        val from = startOf(data)
        val added = data.records.filter { inView(it) && it.epochDay in from..window.end.toEpochDay() && !takeSame(it) }
        added.forEach { seen.getOrPut(sameKey(it)) { ArrayList() } += it } // after the filter: two like reports of one source are two crimes
        records += added
        fromDay = maxOf(fromDay, from)
        partial = partial || data.partial
    }

    /**
     * Adds the [neighbors] that can share a start with [main], and returns how many could not. Reports with no date cannot be cut to a later
     * start. A neighbor that has only those joins when its list starts with the common one or later, and a source at the center that has only
     * those is joined by the neighbors that reach back as far as it does.
     */
    fun addNeighbors(main: PointData, neighbors: List<PointData>): Int {
        val dated = neighbors.filter { !it.undated && (!main.undated || startOf(it) <= startOf(main)) }
        dated.forEach(::add)
        val undated = neighbors.filter { it.undated && startOf(it) >= fromDay && (!main.undated || startOf(it) == startOf(main)) }
        val common = maxOf(fromDay, undated.maxOfOrNull(::startOf) ?: fromDay)
        val joining = undated.filter { startOf(it) == common }
        joining.forEach(::add)
        return neighbors.size - dated.size - joining.size
    }

    /** One start for the whole view: a side whose list was cut must not look calmer than the side that has the year. */
    fun result(periodLabel: String, cutShort: Boolean): SafetyRepository.LayerData.Points =
        SafetyRepository.LayerData.Points(records.filter { it.epochDay >= fromDay }, periodLabel, fromDay, window.end.toEpochDay(), partial || cutShort)

    private fun startOf(data: PointData): Long {
        val yearStart = data.currentFromDay ?: window.currentStart.toEpochDay()
        // The newest rows come first, so a list that was cut starts at its oldest record.
        return if (data.truncated && !data.undated) maxOf(yearStart, data.records.minOfOrNull { it.epochDay } ?: yearStart) else yearStart
    }

    private fun sameKey(r: CrimeRecord): Long = r.epochDay * SafetyCategory.entries.size + r.category.ordinal

    /**
     * True when another source already gave [r]: same day, same kind, within [SafetyRepository.SAME_REPORT_M]. The match is used up, so two
     * reports here are never both dropped for one there.
     */
    private fun takeSame(r: CrimeRecord): Boolean {
        val like = seen[sameKey(r)] ?: return false
        val i = like.indexOfFirst { SafetyScorer.distanceM(it.lat, it.lng, r.lat, r.lng) <= SafetyRepository.SAME_REPORT_M }
        if (i >= 0) like.removeAt(i)
        return i >= 0
    }
}
