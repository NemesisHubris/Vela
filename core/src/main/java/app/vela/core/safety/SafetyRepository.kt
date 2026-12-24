package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import kotlin.math.floor

/**
 * What the app asks about the safety of a place. Nothing here runs on a timer: a lookup happens when a place sheet, route card, safety page or
 * the map layer asks. A place is snapped to a [CELL_DEG] grid cell first, so every place in a cell shares one answer and one cache entry, and
 * concurrent callers for one cell share one lookup. An answer is kept [ttlMs] (30 days, the data is monthly), the city baseline the same;
 * [SourceRules] has the sources that differ. [SourceBackoff] remembers what failed.
 *
 * The order in which sources answer:
 * 1. A baked square of the crime grid ([BakedAnswers]).
 * 2. The profiles that hold the cell, in the order of [SafetyProfiles.matching]. Each answers from the store, else from its source. When one
 *    has no answer, the neighborhood table comes before the next profile, and a region table comes after a bundled city row ([cityRowFirst]).
 * 3. The world tiers: the neighborhood table, Canada's bundled levels, the city, the country.
 *
 * [assess] walks all of it ([assessThrough], [worldAssess]). [cached] reads the store and the neighborhood table only ([storedAt],
 * [worldCached]), and [local] adds the baked squares and the bundled tables ([bundledAt]). A park or a named area asks the neighborhood table
 * before anything else (preferHood).
 *
 * No Google request is ever made. Every method returns null or an empty list on failure and never throws except [CancellationException].
 */
class SafetyRepository(
    private val sources: Map<String, SafetySource>,
    private val exposure: ExposureSource? = null,
    private val cityAlert: CityAlertSource? = null,
    private val store: SafetyStore = MemorySafetyStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val ttlMs: Long = 30L * 24 * 3_600_000,
    private val failTtlMs: Long = 30L * 60_000,
    private val recentTtlMs: Long = 15L * 60_000,
    private val world: SafetyWorldSource? = null,
    private val grid: CrimeGridStore? = null,
) {
    private val locks = HashMap<String, Mutex>()
    private val recent = HashMap<String, Pair<Long, List<RecentIncident>>>()
    private val backoff = SourceBackoff(clock, failTtlMs)
    private val bakedAnswers = BakedAnswers(grid, sources.keys, clock, today, ::hoodAssess, ::layerProfile)
    private val layerLoader = LayerLoader(sources, backoff, today, ::layerProfile)

    /** Background refreshes and late exposure refinements; never blocks a published answer. */
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Synchronized private fun lockFor(key: String): Mutex {
        if (locks.size > MAX_BOOKKEEPING) locks.entries.removeAll { !it.value.isLocked }
        return locks.getOrPut(key) { Mutex() }
    }

    /** The center of the grid cell holding [p]: what every place in the cell is scored at. */
    fun snap(p: LatLng): LatLng = LatLng(
        (floor(p.lat / CELL_DEG) + 0.5) * CELL_DEG,
        (floor(p.lng / CELL_DEG) + 0.5) * CELL_DEG,
    )

    /** True when a crime source is wired for the place (cheap, no request): the cue to show a safety row at all. */
    fun covers(p: LatLng): Boolean =
        SafetyProfiles.matching(snap(p)).any { it.sourceId in sources } || (world != null && SafetyWorld.countryAt(snap(p)) != null)

    private fun cellText(cell: LatLng): String = "${"%.4f".format(Locale.ROOT, cell.lat)}:${"%.4f".format(Locale.ROOT, cell.lng)}"

    private fun key(profile: SafetyProfile, cell: LatLng): String {
        // The number goes up when a stored answer lacks something the page reads, so older ones are asked for again.
        val base = "a2:${profile.sourceId}:${cellText(cell)}"
        return if (profile.rules.keyedByMonth) "$base:${YearMonth.from(today())}" else base
    }

    private fun ttlFor(profile: SafetyProfile): Long = profile.rules.answerTtlMs ?: ttlMs

    private fun worldKey(cell: LatLng, placeIso: String?): String? {
        val iso = SafetyWorld.countryIsoAt(cell, placeIso) ?: return null
        val city = SafetyWorld.cityAt(cell)?.takeIf { it.iso2 == iso }
        return if (city != null) "wc:$iso:${if (city.borough) "b:" else ""}${city.name}" else "w:$iso"
    }

    // What the phone has, without a request

    /** The stored answer for the place, without a request; null when absent or older than the TTL. Carries the place's classification. */
    fun cached(p: LatLng, placeIso: String? = null): SafetyAssessment? {
        val cell = snap(p)
        return classified(p, storedAt(cell, p, placeIso) ?: worldCached(cell, p, placeIso), placeIso)
    }

    /** What the phone itself knows about the place, with no request: for when it is offline or saving data. */
    suspend fun local(p: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        val cell = snap(p)
        val hood = if (preferHood) hoodAssess(p) else null
        val a = hood
            ?: bakedAnswers.at(SafetyProfiles.matching(cell, placeIso), cell)?.let { (profile, square) -> bakedAnswer(square, profile, cell, p, placeIso) }
            ?: storedAt(cell, p, placeIso)
            ?: bundledAt(cell, p, placeIso)
        return classified(p, a, placeIso)
    }

    /** The stored answer of the first profile that has one; null when none has. A profile without one lets the neighborhood table answer first. */
    private fun storedAt(cell: LatLng, place: LatLng, placeIso: String?): SafetyAssessment? {
        for (profile in SafetyProfiles.matching(cell, placeIso)) {
            val stored = store.get(key(profile, cell))?.takeIf { (at, _) -> clock() - at in 0 until ttlFor(profile) }
            if (stored != null) return SafetyCodec.decode(stored.second)
            hoodAssess(place)?.let { return it }
        }
        return null
    }

    /**
     * The answer of the bundled tables: neighborhood, area, city, country. Sources that would have to ask the network get no reply
     * ([NoRequests]) and are passed over. It is not stored, so the live answer still comes once it can.
     */
    private suspend fun bundledAt(cell: LatLng, place: LatLng, placeIso: String?): SafetyAssessment? = withContext(NoRequests) {
        hoodAssess(place)?.let { return@withContext it }
        val req = SafetyRequest(cell, SafetyWindow(today()))
        suspend fun area(profile: SafetyProfile): SafetyAssessment? {
            val source = sources[profile.sourceId]?.takeIf { !profile.listsReports } ?: return null
            val data = (source.loadSafely(req) as? SafetyResult.Data)?.value as? AreaData ?: return null
            return SafetyScorer.scoreArea(data, cell, source.creditFor(data), clock())
        }
        for (profile in SafetyProfiles.matching(cell, placeIso)) {
            if (cityRowFirst(profile, place, placeIso)) break
            area(profile)?.let { return@withContext it }
        }
        if (world == null) return@withContext null
        canadaProfile(place, placeIso)?.let { (profile, _) -> area(profile) } ?: world.assess(cell, clock(), placeIso)
    }

    /** A stored answer of a profile, with its age and raw JSON. */
    private class Stored(val assessment: SafetyAssessment, val ageMs: Long, val json: String)

    /** The stored answer of [profile] for the cell; null when absent, expired, undecodable or of a city or country tier. */
    private fun stored(profile: SafetyProfile, cell: LatLng): Stored? {
        val (at, json) = store.get(key(profile, cell)) ?: return null
        val ageMs = clock() - at
        if (ageMs !in 0 until ttlFor(profile)) return null
        val a = SafetyCodec.decode(json) ?: return null
        if (a.tier != SafetyTier.POINT && a.tier != SafetyTier.NEIGHBOURHOOD) return null
        return Stored(a, ageMs, json)
    }

    /**
     * Every answer carries one label from the finest bundled tier that holds the place (neighborhood, then city, then
     * country), whichever tier supplied the figures, so a place never changes label because a different source answered.
     */
    private fun classified(place: LatLng, a: SafetyAssessment?, placeIso: String?): SafetyAssessment? {
        if (a == null || a.classification != null) return a
        a.areaSource?.let { d -> SafetyScorer.areaClassification(d, a.center, a.attribution)?.let { return a.withClassification(it) } }
        return a.withClassification(orNullOnError { SafetyClassifier.at(place, placeIso) })
    }

    // The lookup

    suspend fun assess(p: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        val a = classified(p, assessRaw(p, placeIso, preferHood), placeIso)
        log("assess hood=$preferHood -> ${tierName(a)}")
        return a
    }

    private suspend fun assessRaw(place: LatLng, placeIso: String?, preferHood: Boolean): SafetyAssessment? {
        // The table's figures cover the whole of a park or a named area and carry a level for each kind.
        if (preferHood) hoodAssess(place)?.let { return it }
        val cell = snap(place)
        val profiles = SafetyProfiles.matching(cell, placeIso)
        bakedAnswers.at(profiles, cell)?.let { (profile, square) ->
            if (profile != null && !bakedAnswers.isCurrent(square)) refreshScope.launch { assessThrough(profiles, cell, place, placeIso) }
            return bakedAnswer(square, profile, cell, place, placeIso)
        }
        return assessThrough(profiles, cell, place, placeIso)
    }

    private suspend fun bakedAnswer(square: CrimeSquare, profile: SafetyProfile?, cell: LatLng, place: LatLng, placeIso: String?): SafetyAssessment =
        bakedAnswers.answer(square, profile, cell, live = profile?.let { stored(it, cell)?.assessment }) {
            classified(place, bundledAt(cell, place, placeIso), placeIso)?.classification
        }

    /**
     * [shown], an answer from a baked square, with the details only the live feed has ([SafetyScorer.withDetails]). Asks the feed unless its
     * answer is stored. The building count is not waited for, since the levels stay those of the square. Null when [shown] is not from a
     * square or the feed has no answer: what is on screen stays.
     */
    suspend fun details(shown: SafetyAssessment, p: LatLng, placeIso: String? = null): SafetyAssessment? {
        if (shown.sourceId != SafetyScorer.SQUARE_SOURCE) return null
        val cell = snap(p)
        val profile = SafetyProfiles.matching(cell, placeIso).firstOrNull { it.sourceId in sources }?.takeIf { it.listsReports } ?: return null
        if (stored(profile, cell) == null) ask(profile, sources.getValue(profile.sourceId), cell, exposureWaitMs = 0)
        return stored(profile, cell)?.let { SafetyScorer.withDetails(shown, it.assessment) }
    }

    /** What asking one profile came to. */
    private sealed interface Attempt {
        class Answer(val assessment: SafetyAssessment) : Attempt

        /** No answer. [reason] is for the log. */
        class Miss(val reason: String) : Attempt
    }

    /** The first answer of [profiles], then the world tiers. */
    private suspend fun assessThrough(profiles: List<SafetyProfile>, cell: LatLng, place: LatLng, placeIso: String?): SafetyAssessment? {
        val ukMisses = ArrayList<String>()
        val answer = profileAnswer(profiles, cell, place, placeIso, ukMisses) ?: worldAssess(cell, place, placeIso)
        for (reason in ukMisses.asReversed()) log("uk fallback from=point to=${tierName(answer)} reason=$reason")
        return answer
    }

    /** The first answer of [profiles]; null when the world tiers, which begin with the neighborhood table, answer next. */
    private suspend fun profileAnswer(
        profiles: List<SafetyProfile>, cell: LatLng, place: LatLng, placeIso: String?, ukMisses: MutableList<String>,
    ): SafetyAssessment? {
        for ((i, profile) in profiles.withIndex()) {
            if (cityRowFirst(profile, place, placeIso)) return null
            val source = sources[profile.sourceId]
            val reason = when (val attempt = if (source == null) Attempt.Miss("no-source") else ask(profile, source, cell)) {
                is Attempt.Answer -> return attempt.assessment
                is Attempt.Miss -> attempt.reason
            }
            log("hand-over reason=$reason left=${profiles.size - i - 1}")
            if (source != null && profile.sourceId == UkPoliceSource.ID) ukMisses += reason
            if (hoodAssess(place) != null) return null
        }
        return null
    }

    /** The answer of [profile] from the store, else from [source], unless one of them failed lately. */
    private suspend fun ask(profile: SafetyProfile, source: SafetySource, cell: LatLng, exposureWaitMs: Long = EXPOSURE_TIMEOUT_MS): Attempt {
        if (backoff.sourceWaiting(profile) && stored(profile, cell) == null) return Attempt.Miss("source-waiting")
        val key = key(profile, cell)
        fun storedOrWaiting(): Attempt? =
            storedOrRefresh(profile, source, cell)?.let { Attempt.Answer(it) } ?: if (backoff.cellWaiting(profile, key)) Attempt.Miss("recent-failure") else null
        storedOrWaiting()?.let { return it }
        return lockFor(key).withLock {
            // Another caller may have asked while this one waited for the lock.
            storedOrWaiting()?.let { return@withLock it }
            val attempt = computeSafely(profile, source, cell, exposureWaitMs)
            if (attempt is Attempt.Miss) {
                backoff.markCell(key)
                // A source that failed is held back for every cell; one with nothing here is a cell matter.
                if (attempt.reason != NO_LOCAL_DATA) backoff.markSource(profile)
            }
            attempt
        }
    }

    /** The stored answer, shown at once; one older than [REFRESH_AFTER_MS] is also refreshed in the background. */
    private fun storedOrRefresh(profile: SafetyProfile, source: SafetySource, cell: LatLng): SafetyAssessment? {
        val stored = stored(profile, cell) ?: return null
        if (profile.sourceId == UkPoliceSource.ID) {
            log("uk months=${SafetyCodec.monthsOf(stored.json) ?: 12}/12 ms=0 retries=0 source=store tier=${tierName(stored.assessment)}")
        }
        if (stored.ageMs > REFRESH_AFTER_MS && !backoff.cellWaiting(profile, key(profile, cell))) {
            refreshScope.launch { refreshInBackground(profile, source, cell) }
        }
        return stored.assessment
    }

    /** Recomputes a stale answer off the caller's thread; a failure keeps the stale answer (remembered briefly so retries are throttled, never a stored failure). */
    private suspend fun refreshInBackground(profile: SafetyProfile, source: SafetySource, cell: LatLng) {
        val key = key(profile, cell)
        lockFor(key).withLock {
            val (at, _) = store.get(key) ?: return@withLock
            if (clock() - at <= REFRESH_AFTER_MS || backoff.cellWaiting(profile, key)) return@withLock
            if (computeSafely(profile, source, cell) is Attempt.Miss) backoff.markCell(key)
        }
    }

    /** True when a bundled city row answers for [place] ahead of [profile], a region table: the finest level comes first. */
    private fun cityRowFirst(profile: SafetyProfile, place: LatLng, placeIso: String?): Boolean =
        profile.yieldsToCityRow && world != null && cityRowHolds(place, placeIso)

    /** True when a bundled city row holds [p] inside the place's own country (the row [SafetyWorldSource.assess] would answer with). */
    private fun cityRowHolds(p: LatLng, placeIso: String?): Boolean =
        SafetyWorld.cityHitAt(p)?.row?.iso2.let { it != null && SafetyWorld.countryIsoAt(p, placeIso).let { c -> c == null || c == it } }

    // The world tiers: neighborhood, Canada's levels, city, country

    /**
     * The NEIGHBORHOOD tier: a bundled city table's unit (synchronous, no request); null outside every table. Like the
     * city and country tiers it is part of the bundled fallback, so it answers only when [world] is wired.
     */
    private fun hoodAssess(p: LatLng): SafetyAssessment? =
        if (world == null) null else orNullOnError { SafetyHoods.assess(p, clock()) }

    private suspend fun worldAssess(cell: LatLng, place: LatLng, placeIso: String?): SafetyAssessment? {
        hoodAssess(place)?.let { return it }
        val w = world ?: return null
        canadaAssess(cell, place, placeIso)?.let { return it }
        worldCached(cell, place, placeIso)?.let { return it }
        val key = worldKey(cell, placeIso) ?: return null
        return lockFor(key).withLock {
            worldCached(cell, place, placeIso)?.let { return@withLock it }
            orNullOnError { w.refreshIfStale(store) }
            val base = orNullOnError { w.assess(cell, clock(), placeIso) } ?: return@withLock null
            store.put(key, clock(), SafetyCodec.encode(base))
            base
        }
    }

    private fun worldCached(cell: LatLng, place: LatLng, placeIso: String?): SafetyAssessment? {
        hoodAssess(place)?.let { return it }
        if (world != null) canadaProfile(place, placeIso)?.let { (profile, _) -> stored(profile, cell) }?.let { return it.assessment }
        val (at, json) = store.get(worldKey(cell, placeIso) ?: return null) ?: return null
        return if (clock() - at in 0 until ttlMs) SafetyCodec.decode(json) else null
    }

    /**
     * Canada's bundled levels (the census metropolitan area, the municipal police service, the province: the chain behind [CANADA_ID])
     * answer a Canadian place that no finer source answered, ahead of the country row. The tables are bundled, so this is
     * a lookup, and a miss is never counted against the source.
     */
    private fun canadaProfile(place: LatLng, placeIso: String?): Pair<SafetyProfile, SafetySource>? {
        val source = sources[CANADA_ID] ?: return null
        val profile = SafetyProfiles.byId(CANADA_ID) ?: return null
        return if (SafetyWorld.countryIsoAt(place, placeIso) == "CA") profile to source else null
    }

    private suspend fun canadaAssess(cell: LatLng, place: LatLng, placeIso: String?): SafetyAssessment? {
        val (profile, source) = canadaProfile(place, placeIso) ?: return null
        stored(profile, cell)?.let { return it.assessment }
        return when (val attempt = lockFor(key(profile, cell)).withLock { computeSafely(profile, source, cell) }) {
            is Attempt.Answer -> attempt.assessment
            is Attempt.Miss -> {
                log("fall-through to country reason=${attempt.reason}")
                null
            }
        }
    }

    // Asking a source and scoring its data

    private suspend fun computeSafely(
        profile: SafetyProfile, source: SafetySource, cell: LatLng, exposureWaitMs: Long = EXPOSURE_TIMEOUT_MS,
    ): Attempt = orNullOnError { compute(profile, source, cell, exposureWaitMs) } ?: Attempt.Miss("error")

    /** Asks [source], scores what it says and stores the answer. */
    private suspend fun compute(profile: SafetyProfile, source: SafetySource, cell: LatLng, exposureWaitMs: Long): Attempt {
        val key = key(profile, cell)
        val req = SafetyRequest(cell, SafetyWindow(today()))
        val baseline = (if (profile.placeBaseline) placeBaseline(source, cell, req.window) else cityBaseline(profile, source, req.window))
            ?: return Attempt.Miss("no-baseline")
        val data = when (val result = source.loadSafely(req)) {
            SafetyResult.Failed -> return Attempt.Miss("no-data")
            SafetyResult.Empty -> return Attempt.Miss(NO_LOCAL_DATA)
            is SafetyResult.Data -> result.value
        }
        if (data is PointData && !SafetyScorer.hasLocalData(data, req)) return Attempt.Miss(NO_LOCAL_DATA)
        val now = clock()
        val a = when (data) {
            is PointData -> scorePoints(data, req, baseline, source, now, key, exposureWaitMs)
            is AreaData -> {
                // A table with its own comparison does not use the building count, so nobody waits for it.
                val e = exposure?.takeIf { !data.compare }?.let { ex ->
                    orNullOnError { withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { ex.at(cell.lat, cell.lng, SafetyModel.AREA_RADIUS_M) } }
                }
                SafetyScorer.scoreArea(data, cell, source.creditFor(data), now, e)
            }
        }
        store.put(key, now, SafetyCodec.encode(a, (data as? PointData)?.monthsCovered))
        return Attempt.Answer(a)
    }

    /** The score with the exposure reading when it comes in time; else without it, and [refineLater] waits on. */
    private suspend fun scorePoints(
        data: PointData, req: SafetyRequest, baseline: CityBaseline, source: SafetySource, now: Long, key: String, exposureWaitMs: Long,
    ): SafetyAssessment {
        val reading = exposure?.let { ex -> refreshScope.async { orNullOnError { ex.at(req.center.lat, req.center.lng, req.radiusM) } } }
        val e = try {
            orNullOnError { withTimeoutOrNull(exposureWaitMs) { reading?.await() } }
        } catch (cancelled: CancellationException) {
            reading?.cancel()
            throw cancelled
        }
        val scored = SafetyScorer.scorePoints(data, req, baseline, e, source.creditFor(data), now)
        if (e == null && reading != null) refineLater(reading, data, req, baseline, source, key)
        return scored
    }

    /** Rescores with the exposure reading when it arrives (bounded wait); the crime answer is already published. */
    private fun refineLater(
        reading: Deferred<Exposure?>, data: PointData, req: SafetyRequest, baseline: CityBaseline, source: SafetySource, key: String,
    ) {
        refreshScope.launch {
            val e = orNullOnError { withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { reading.await() } }
            if (e == null) {
                reading.cancel()
                return@launch
            }
            lockFor(key).withLock {
                // On an error the published answer stands.
                orNullOnError {
                    val refined = SafetyScorer.scorePoints(data, req, baseline, e, source.creditFor(data), clock())
                    store.put(key, clock(), SafetyCodec.encode(refined, data.monthsCovered))
                }
            }
        }
    }

    /** The city's rates relative to London's: computed once per city (one aggregate request per table), kept 30 days. */
    private suspend fun cityBaseline(profile: SafetyProfile, source: SafetySource, window: SafetyWindow): CityBaseline? {
        if (profile.fixedBaseline) return CityBaseline(profile.cityName, emptyMap())
        return keptBaseline("b:${profile.id}", profile.cityName) {
            // No usable total: a baseline of "1.0 everywhere" would silently mean London's rates, so it is no baseline.
            source.cityTotals(window)?.let { CityBaseline.fromTotals(profile.cityName, it, profile.residents) }?.takeIf { it.scale.isNotEmpty() }
        }
    }

    /** A baseline the source works out per place (a force, the wide area): shared by every cell with the same key, kept 30 days. */
    private suspend fun placeBaseline(source: SafetySource, cell: LatLng, window: SafetyWindow): CityBaseline? {
        val key = source.baselineKey(cell) ?: return source.localBaseline(cell, window, exposure)
        return keptBaseline("b:${source.id}:$key", source.id) { source.localBaseline(cell, window, exposure) }
    }

    /** The stored baseline under [key], else the one [work] finds. One lock per key, so cells opened together share one set of requests. */
    private suspend fun keptBaseline(key: String, name: String, work: suspend () -> CityBaseline?): CityBaseline? {
        fun stored(): CityBaseline? = store.get(key)?.takeIf { (at, _) -> clock() - at in 0 until ttlMs }
            ?.let { (_, json) -> SafetyCodec.decodeBaseline(name, json) }
        return stored() ?: lockFor(key).withLock {
            stored() ?: work()?.also { store.put(key, clock(), SafetyCodec.encodeBaseline(it)) }
        }
    }

    // The map layer

    /** The baked squares of a map view, and the same squares [forMap], each against the ones near it. [current] is false when a live feed may add to them, so [layerData] is worth asking. */
    class BakedView(val squares: List<CrimeSquare>, val current: Boolean, val forMap: List<ReportSquare> = emptyList())

    /**
     * The baked squares that touch the view, with no request. A square that is not there has no data: draw nothing, never "quiet".
     * A view is current when each feed of single reports at its center and corners has a recent square within [BAKED_NEAR_DEG].
     */
    suspend fun baked(south: Double, west: Double, north: Double, east: Double): BakedView = bakedAnswers.view(south, west, north, east)

    /** The map layer's data for one view box. */
    sealed interface LayerData {
        /**
         * The reports inside the box from [fromDay] to [windowEndDay]. [partial] is true when they are less than the last year of the box: a
         * source was cut short or missed a month, a second source failed, or the box reaches past [LAYER_RADIUS_M]. [fromDay] is the first day
         * that every source reaches.
         */
        class Points(val records: List<CrimeRecord>, val periodLabel: String, val fromDay: Long, val windowEndDay: Long, val partial: Boolean) : LayerData

        /** The area source's answer for the box center. */
        class Area(val data: AreaData) : LayerData
    }

    /**
     * The source at the box center decides what the view shows. When it has reports, the sources at the corners add theirs, so a view across a
     * city limit is filled on both sides; a corner that has only area figures adds nothing. [SafetyResult.Empty] when no source holds the center
     * or its source has nothing there. A corner's source is asked only when the circle reaches its boxes, and a failure there never holds it
     * back for its own places.
     */
    suspend fun layerData(south: Double, west: Double, north: Double, east: Double): SafetyResult<LayerData> = layerLoader.load(south, west, north, east)

    /**
     * The bundled areas in the view, each in its own outline with the label its place sheet shows: neighborhoods where a city table
     * has them, else the areas of the sources at the center and the corners. No request, but tables are parsed: call it off the main thread.
     */
    fun shapesIn(south: Double, west: Double, north: Double, east: Double): List<HoodShape> {
        val hoods = SafetyHoods.shapesIn(south, west, north, east)
        if (hoods.isNotEmpty()) return hoods
        val tried = HashSet<String>()
        return centerAndCorners(south, west, north, east).flatMap { p ->
            SafetyProfiles.matching(snap(p)).asSequence().filter { tried.add(it.sourceId) }
                .map { sources[it.sourceId]?.shapesIn(south, west, north, east).orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        }.distinct()
    }

    /** True when a source at [p] lists single reports, so a close map view there has more to ask for than the bundled areas. */
    fun listsReportsAt(p: LatLng): Boolean = layerProfile(p)?.listsReports == true

    /** Lets the map ask the sources of a view again although they failed less than [SOURCE_WAIT_MS] ago. */
    fun retryLayer(south: Double, west: Double, north: Double, east: Double) =
        backoff.retry(centerAndCorners(south, west, north, east).mapNotNull { layerProfile(it)?.id }.toSet())

    /** The profile whose source answers the map layer at [p]. */
    private fun layerProfile(p: LatLng): SafetyProfile? = SafetyProfiles.matching(snap(p)).firstOrNull { it.sourceId in sources }

    /** Last 7 days of exact-point police incidents near the place (CityAlert), kept 15 minutes; empty when none or on failure.
     * The host gets a box around the center of the place's grid cell, never the place; distances are measured here. */
    suspend fun recentIncidents(p: LatLng, radiusM: Int = 1000): List<RecentIncident> {
        val src = cityAlert ?: return emptyList()
        val cell = snap(p)
        val key = "r:${cellText(cell)}:$radiusM"
        fun fresh(): List<RecentIncident>? = synchronized(this) {
            if (recent.size > MAX_BOOKKEEPING) recent.entries.removeAll { clock() - it.value.first !in 0 until recentTtlMs }
            recent[key]?.takeIf { clock() - it.first in 0 until recentTtlMs }?.second
        }
        fresh()?.let { return src.within(it, p.lat, p.lng, radiusM) }
        val around = lockFor(key).withLock {
            fresh()?.let { return@withLock it }
            val list = orNullOnError { src.near(cell.lat, cell.lng, radiusM + CELL_REACH_M) } ?: return@withLock emptyList()
            synchronized(this) { recent[key] = clock() to list }
            list
        }
        return src.within(around, p.lat, p.lng, radiusM)
    }

    /** Forgets every place asked about, on the phone and in memory. Call it off the main thread. */
    fun clear() {
        store.clear()
        synchronized(this) { recent.clear() }
        backoff.clearCells()
    }

    private fun tierName(a: SafetyAssessment?): String = a?.tier?.name?.lowercase() ?: "none"

    /** Unit tests have no log, so a failure to write one is nothing. */
    private fun log(line: String) {
        runCatching { android.util.Log.i("VelaSafety", line) }
    }

    companion object {
        /** The reason of an [Attempt.Miss] whose source answered and has nothing for the cell. */
        private const val NO_LOCAL_DATA = "no-local-data"

        /** About 275 m of latitude: finer than the 300 m radius so a cell's answer is a fair answer for any place in it. */
        const val CELL_DEG = 0.0025

        /** No place in a cell is farther than this from its center (196 m at the equator). */
        const val CELL_REACH_M = 200

        /** How long a source whose load or city totals failed is skipped by every cell and map-layer box. */
        const val SOURCE_WAIT_MS = 30L * 60_000

        /** How long the corners of map views skip a source that failed at one. */
        const val CORNER_WAIT_MS = 60_000L

        /** Two sources' reports of one day and kind this close are one crime: each city moves a point to its own block or crossing. */
        const val SAME_REPORT_M = 100.0

        /** How long after a bake its squares stand alone: the bake runs every 30 days and the feeds add a month at a time. */
        const val BAKED_CURRENT_DAYS = 45L

        /** The side of the block of baked squares that is looked up once, about 5 km. */
        const val ANSWER_BLOCK_DEG = 0.05

        /** How near a baked square must be for a point of the view to count as baked, about 2 km. */
        const val BAKED_NEAR_DEG = 0.02

        /** The widest circle a map view asks a source for. */
        const val LAYER_RADIUS_M = 12_000

        /** Size at which expired lock, failure and recent-incident entries are swept out. */
        internal const val MAX_BOOKKEEPING = 256

        /** From this age a stored answer of a profile is shown and refreshed in the background. */
        const val REFRESH_AFTER_MS = 7L * 24 * 3_600_000

        /** Exposure never blocks a fresh answer longer than this; a late reading refines the stored answer. */
        const val EXPOSURE_TIMEOUT_MS = 8_000L

        /** [Longitudes.center], for the map layer. */
        fun centerLng(west: Double, east: Double): Double = Longitudes.center(west, east)

        /** [Longitudes.inBox], for the map layer. */
        fun lngInBox(lng: Double, west: Double, east: Double): Boolean = Longitudes.inBox(lng, west, east)
    }
}
