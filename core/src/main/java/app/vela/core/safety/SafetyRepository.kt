package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.util.AtomicFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/** Where assessments and city baselines are kept between launches. Entries older than the repository's TTL are ignored. */
interface SafetyStore {
    fun get(key: String): Pair<Long, String>?
    fun put(key: String, atMs: Long, json: String)

    /** Forgets every entry. */
    fun clear()
}

/** Keeps the [maxEntries] most recently used entries. */
class MemorySafetyStore(private val maxEntries: Int = 500) : SafetyStore {
    private val map = object : LinkedHashMap<String, Pair<Long, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, String>>) = size > maxEntries
    }
    @Synchronized override fun get(key: String) = map[key]
    @Synchronized override fun put(key: String, atMs: Long, json: String) { map[key] = atMs to json }
    @Synchronized override fun clear() = map.clear()

    /** Stores [entry] only when [key] has none, and returns the entry that is kept. */
    @Synchronized internal fun putIfAbsent(key: String, entry: Pair<Long, String>): Pair<Long, String> = map.getOrPut(key) { entry }
}

/**
 * One small file per key in [dir], named by a hash of the key, behind a [MemorySafetyStore]. A [put] shows in [get] at once and is written
 * on [writer], one write at a time. Past [maxBytes] the oldest files go. The name hides the place, the contents do not: an answer holds the
 * center of its grid cell. The first [get] of a key reads its file, so call it off the main thread.
 */
class FileSafetyStore(
    private val dir: File,
    private val maxBytes: Long = 4L * 1024 * 1024,
    writer: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) : SafetyStore {
    private val memory = MemorySafetyStore()
    private val writes = CoroutineScope(SupervisorJob() + writer)

    /** The first line of a file is the time, the rest is the JSON. */
    override fun get(key: String): Pair<Long, String>? {
        memory.get(key)?.let { return it }
        val text = try { fileFor(key).readText() } catch (e: IOException) { return null }
        val at = text.substringBefore('\n').toLongOrNull() ?: return null
        val json = text.substringAfter('\n')
        return memory.putIfAbsent(key, at to json) // a put since the read above is newer than the file
    }

    override fun put(key: String, atMs: Long, json: String) {
        memory.put(key, atMs, json)
        writes.launch {
            try {
                dir.mkdirs()
                val file = fileFor(key)
                val replaced = file.length()
                AtomicFiles.writeText(file, "$atMs\n$json")
                bytes = if (bytes < 0) folderBytes() else bytes + file.length() - replaced
                if (bytes > maxBytes) trim()
            } catch (e: IOException) {
                // A cache that cannot be written is only a cache miss next time.
            }
        }
    }

    /** Deletes the files on the calling thread, and again after the writes that were already waiting. Call it off the main thread. */
    override fun clear() {
        deleteFiles()
        memory.clear()
        writes.launch {
            deleteFiles()
            bytes = -1L
        }
    }

    private fun deleteFiles() = dir.listFiles().orEmpty().forEach { it.delete() }

    /** The size of the folder, -1 until a write lists it. Only [writer] touches it. */
    private var bytes = -1L

    private fun folderBytes(): Long = dir.listFiles().orEmpty().sumOf { it.length() }

    /** Deletes the files last written more than [maxAgeMs] ago, on [writer]. */
    fun deleteExpired(maxAgeMs: Long = MAX_AGE_MS, nowMs: Long = System.currentTimeMillis()) {
        writes.launch {
            dir.listFiles().orEmpty().filter { nowMs - it.lastModified() > maxAgeMs }.forEach { it.delete() }
            bytes = -1L
        }
    }

    /** Leaves an eighth free, so a full store does not list its folder on every write. */
    private fun trim() {
        val limit = maxBytes - maxBytes / 8
        var kept = 0L
        for (f in dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }) {
            val size = f.length()
            if (kept + size <= limit) kept += size else f.delete()
        }
        bytes = kept
    }

    private fun fileFor(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(dir, hash.joinToString("") { "%02x".format(Locale.ROOT, it) })
    }

    companion object {
        /** No answer is used after 30 days, so no file is kept longer. */
        const val MAX_AGE_MS = 30L * 24 * 3_600_000
    }
}

/**
 * The seam the app calls (BUILD B draws from it). Nothing here runs on a timer: a lookup happens when a place sheet,
 * route card or safety page asks. A place is snapped to a [CELL_DEG] grid cell first, so every place in a cell shares
 * one answer and one cache entry; an answer is kept [ttlMs] (30 days, the data is monthly), the city baseline the
 * same. A failed or empty lookup is remembered for [failTtlMs] (30 minutes) in memory only so a re-open does not hammer a
 * refused host, and a source whose load or city totals failed is not asked again by ANY cell or map-layer box for
 * [SOURCE_WAIT_MS] (the UK street-level source keeps its own one-minute cell rule: one bad request of twelve must not hide
 * a whole country).
 * Concurrent callers for one cell share one lookup. No Google request is ever made. Every method returns null or an
 * empty list on failure and never throws except [CancellationException].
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
    private val failures = HashMap<String, Long>()
    private val recent = HashMap<String, Pair<Long, List<RecentIncident>>>()
    private val sourceFailures = HashMap<String, Long>()
    private val cornerFailures = HashMap<String, Long>()

    /**
     * True while [profile]'s source failed a load or its city totals within [SOURCE_WAIT_MS]: every cell of that profile
     * skips it to the next tier. Keyed by profile, so one crimemapping agency that fails never holds back another city.
     */
    @Synchronized private fun sourceWaiting(profile: SafetyProfile): Boolean {
        val at = sourceFailures[profile.id] ?: return false
        if (clock() - at in 0 until SOURCE_WAIT_MS) return true
        sourceFailures.remove(profile.id)
        return false
    }

    @Synchronized private fun markSourceFailed(profile: SafetyProfile) {
        if (profile.sourceId != "uk-police") sourceFailures[profile.id] = clock()
    }

    /** True while [profile]'s source failed at a map corner within [CORNER_WAIT_MS]. Only the corners of other views skip it: its own places still ask. */
    @Synchronized private fun cornerWaiting(profile: SafetyProfile): Boolean =
        cornerFailures[profile.id].let { it != null && clock() - it in 0 until CORNER_WAIT_MS }

    @Synchronized private fun markCornerFailed(profile: SafetyProfile) { cornerFailures[profile.id] = clock() }

    /** Background refreshes and late exposure refinements; never blocks a published answer. */
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Synchronized private fun lockFor(k: String): Mutex {
        if (locks.size > MAX_BOOKKEEPING) locks.entries.removeAll { !it.value.isLocked }
        return locks.getOrPut(k) { Mutex() }
    }

    /** The failure marker for [k] when it is still inside [failTtlMs]; expired markers are dropped so the map stays small. */
    @Synchronized private fun recentFailure(k: String): Boolean {
        if (failures.size > MAX_BOOKKEEPING) failures.entries.removeAll { clock() - it.value !in 0 until failTtlMs }
        val at = failures[k] ?: return false
        // A street-level UK lookup is 12 plain requests: one bad link must not hide the place's own data for ten minutes.
        val ttl = if (k.startsWith("a2:uk-police:")) minOf(failTtlMs, UK_FAIL_TTL_MS) else failTtlMs
        return clock() - at in 0 until ttl
    }

    /** The center of the grid cell holding [p]: what every place in the cell is scored at. */
    fun snap(p: LatLng): LatLng = LatLng(
        (floor(p.lat / CELL_DEG) + 0.5) * CELL_DEG,
        (floor(p.lng / CELL_DEG) + 0.5) * CELL_DEG,
    )

    /** True when a crime source is wired for the place (cheap, no request): the cue to show a safety row at all. */
    fun covers(p: LatLng): Boolean =
        SafetyProfiles.matching(snap(p)).any { it.sourceId in sources } || (world != null && SafetyWorld.countryAt(snap(p)) != null)

    private fun key(profile: SafetyProfile, c: LatLng, end: LocalDate = today()): String {
        // The number goes up when a stored answer lacks something the page reads, so older ones are asked for again.
        val base = "a2:${profile.sourceId}:${"%.4f".format(Locale.ROOT, c.lat)}:${"%.4f".format(Locale.ROOT, c.lng)}"
        // UK answers cover a published month range that moves monthly; the window month keeps ranges apart.
        return if (profile.sourceId == "uk-police") "$base:${YearMonth.from(end)}" else base
    }

    /** UK point answers expire after 14 days; everything else keeps the repository TTL. */
    private fun ttlFor(sourceId: String): Long = if (sourceId == "uk-police") UK_TTL_MS else ttlMs

    private fun worldKey(c: LatLng, placeIso: String? = null): String? {
        val iso = SafetyWorld.countryIsoAt(c, placeIso) ?: return null
        val city = SafetyWorld.cityAt(c)?.takeIf { it.iso2 == iso }
        return if (city != null) "wc:$iso:${if (city.borough) "b:" else ""}${city.name}" else "w:$iso"
    }

    /** The stored answer for the place, without a request; null when absent or older than the TTL. Carries the place's classification. */
    fun cached(p: LatLng, placeIso: String? = null): SafetyAssessment? = classified(p, cachedRaw(p, placeIso), placeIso)

    private fun cachedRaw(p: LatLng, placeIso: String? = null): SafetyAssessment? {
        val c = snap(p)
        return storedAt(c, p, placeIso) ?: worldCached(c, p, placeIso)
    }

    /** The stored answer of the profiles that hold the place, else its neighborhood table's; null when neither has one. */
    private fun storedAt(c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment? {
        // Every profile that holds the cell, in the order assessRaw tries them: the first stored answer wins.
        for (profile in SafetyProfiles.matching(c, placeIso)) {
            val stored = store.get(key(profile, c))?.takeIf { (at, _) -> clock() - at in 0 until ttlFor(profile.sourceId) }
            if (stored == null) { hoodAssess(p)?.let { return it }; continue }
            return SafetyCodec.decode(stored.second)
        }
        return null
    }

    /**
     * The answer of the bundled tables, in the order [assessThrough] tries them: neighborhood, area, city, country. Sources that would have
     * to ask the network get no reply ([NoRequests]) and are passed over. It is not stored, so the live answer still comes once it can.
     */
    private suspend fun bundledAt(c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment? = withContext(NoRequests) {
        hoodAssess(p)?.let { return@withContext it }
        val req = SafetyRequest(c, SafetyWindow(today()))
        suspend fun area(profile: SafetyProfile): SafetyAssessment? {
            val source = sources[profile.sourceId]?.takeIf { !profile.listsReports } ?: return null
            val data = (load(source, req) as? SafetyResult.Data)?.value as? AreaData ?: return null
            return SafetyScorer.scoreArea(data, c, source.creditFor(data), clock())
        }
        for (profile in SafetyProfiles.matching(c, placeIso)) {
            if (cityRowFirst(profile, p, placeIso)) break
            area(profile)?.let { return@withContext it }
        }
        if (world == null) return@withContext null
        canadaProfile(p, placeIso)?.let { (profile, _) -> area(profile) } ?: world.assess(c, clock(), placeIso)
    }

    /**
     * Every answer carries one label from the finest bundled tier that holds the place (neighborhood, then city, then
     * country), whichever tier supplied the figures, so a place never changes label because a different source answered.
     */
    private fun classified(p: LatLng, a: SafetyAssessment?, placeIso: String? = null): SafetyAssessment? {
        if (a == null || a.classification != null) return a
        a.areaSource?.let { d -> SafetyScorer.areaClassification(d, a.center, a.attribution)?.let { return a.withClassification(it) } }
        val c = try { SafetyClassifier.at(p, placeIso) } catch (e: Exception) { null }
        return a.withClassification(c)
    }

    /**
     * Canada's bundled levels (the census metropolitan area, the municipal police service, the province: the chain behind the `ca-cma`
     * source) answer a Canadian place that no finer source answered, ahead of the country row. The tables are bundled, so this is
     * a lookup, and a miss is never counted against the source.
     */
    private fun canadaProfile(p: LatLng, placeIso: String?): Pair<SafetyProfile, SafetySource>? {
        val source = sources["ca-cma"] ?: return null
        val profile = SafetyProfiles.byId("ca-cma") ?: return null
        return if (SafetyWorld.countryIsoAt(p, placeIso) == "CA") profile to source else null
    }

    private fun canadaCached(c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment? {
        val (profile, _) = canadaProfile(p, placeIso) ?: return null
        return pointCached(key(profile, c), profile.sourceId)?.first
    }

    private suspend fun canadaAssess(c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment? {
        val (profile, source) = canadaProfile(p, placeIso) ?: return null
        val k = key(profile, c)
        pointCached(k, profile.sourceId)?.let { return it.first }
        return lockFor(k).withLock {
            val r = try { compute(profile, source, c, k) } catch (e: CancellationException) { throw e } catch (e: Exception) { Pair(null, "error") }
            if (r.first == null) runCatching { android.util.Log.i("VelaSafety", "fall-through to country reason=${r.second ?: "no-area"}") }
            r.first
        }
    }

    private fun worldCached(c: LatLng, p: LatLng = c, placeIso: String? = null): SafetyAssessment? {
        hoodAssess(p)?.let { return it }
        if (world != null) canadaCached(c, p, placeIso)?.let { return it }
        val k = worldKey(c, placeIso) ?: return null
        val (at, json) = store.get(k) ?: return null
        if (clock() - at !in 0 until ttlMs) return null
        return SafetyCodec.decode(json)
    }

    suspend fun assess(p: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        val a = classified(p, assessRaw(p, placeIso, preferHood), placeIso)
        runCatching { android.util.Log.i("VelaSafety", "assess hood=$preferHood -> ${a?.tier?.name?.lowercase() ?: "none"}") }
        return a
    }

    /**
     * The NEIGHBORHOOD tier: a bundled city table's unit (synchronous, no request); null outside every table. Like the
     * city and country tiers it is part of the bundled fallback, so it answers only when [world] is wired.
     */
    private fun hoodAssess(p: LatLng): SafetyAssessment? =
        if (world == null) null else try { SafetyHoods.assess(p, clock()) } catch (e: Exception) { null }

    private suspend fun assessRaw(p: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        // A park, a neighborhood or another named area asks for the city's neighborhood table first: its figures cover the area and carry per-category levels.
        if (preferHood) hoodAssess(p)?.let { return it }
        val c = snap(p)
        val profiles = SafetyProfiles.matching(c, placeIso)
        bakedAt(profiles, c)?.let { (profile, square) ->
            if (profile != null && !isCurrent(square)) refreshScope.launch { assessThrough(profiles, c, p, placeIso) }
            return bakedAnswer(square, profile, c, p, placeIso)
        }
        return assessThrough(profiles, c, p, placeIso)
    }

    /** What the phone itself knows about the place, with no request: for when it is offline or saving data. */
    suspend fun local(p: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        val c = snap(p)
        val hood = if (preferHood) hoodAssess(p) else null
        val a = hood ?: bakedAt(SafetyProfiles.matching(c, placeIso), c)?.let { (profile, square) ->
            bakedAnswer(square, profile, c, p, placeIso)
        } ?: storedAt(c, p, placeIso) ?: bundledAt(c, p, placeIso)
        return classified(p, a, placeIso)
    }

    /**
     * The baked square that holds [c] and the profile of the live feed behind it, null when only the bake reads that police service. An area
     * table keeps its place, because its figures carry the level, except under the sources of [BAKED_OVER_AREAS].
     */
    private suspend fun bakedAt(profiles: List<SafetyProfile>, c: LatLng): Pair<SafetyProfile?, CrimeSquare>? {
        val first = profiles.firstOrNull { it.sourceId in sources }
        val square = grid?.squares(LatLngBounds(c.lat, c.lng, c.lat, c.lng))?.firstOrNull { it.counts.isNotEmpty() } ?: return null
        return when {
            first?.listsReports == true -> first to square
            square.source.id in BAKED_OVER_AREAS || (first == null && hoodAssess(c) == null) -> null to square
            else -> null
        }
    }

    /**
     * The answer from [square], with the details of a stored live answer; once the bake is old, a live answer from after it comes first.
     * With no [profile] there is no live feed, and a place under an area table keeps the level of its area.
     */
    private suspend fun bakedAnswer(square: CrimeSquare, profile: SafetyProfile?, c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment {
        val live = profile?.let { pointCachedQuiet(it, c) }
        if (live != null && !isCurrent(square)) {
            val bakedOn = square.bakedOn
            if (bakedOn == null || Instant.ofEpochMilli(live.computedAtMs).atZone(ZoneOffset.UTC).toLocalDate() > bakedOn) return live
        }
        val baked = SafetyScorer.scoreSquare(square, c, bakedArea(square, profile), clock())
        if (square.source.id in BAKED_OVER_AREAS && profile == null) return baked.withClassification(classified(p, bundledAt(c, p, placeIso), placeIso)?.classification)
        return if (live == null) baked else SafetyScorer.withDetails(baked, live)
    }

    /** What a place in [square] is labeled with: the police force's area where one profile covers many forces, else the profile's city, else the source's area. */
    private fun bakedArea(square: CrimeSquare, profile: SafetyProfile?): String = when {
        profile == null -> BAKED_OVER_AREAS[square.source.id] ?: square.source.name.substringBefore(",")
        profile.sourceId == "uk-police" -> UkForceRates.areaName(square.source.id.substringAfter('/'))
        else -> profile.cityName
    }

    /**
     * [shown], an answer from a baked square, with the details only the live feed has ([SafetyScorer.withDetails]). Asks the feed unless its
     * answer is stored. Null when [shown] is not from a square or the feed has no answer: what is on screen stays.
     */
    suspend fun details(shown: SafetyAssessment, p: LatLng, placeIso: String? = null): SafetyAssessment? {
        if (shown.sourceId != SafetyScorer.SQUARE_SOURCE) return null
        val c = snap(p)
        val profile = SafetyProfiles.matching(c, placeIso).firstOrNull { it.sourceId in sources }?.takeIf { it.listsReports } ?: return null
        if (pointCachedQuiet(profile, c) == null) assessThrough(listOf(profile), c, p, placeIso)
        return pointCachedQuiet(profile, c)?.let { SafetyScorer.withDetails(shown, it) }
    }

    /** True while the feed behind [square] can hardly have a month the bake did not. */
    private fun isCurrent(square: CrimeSquare): Boolean = square.bakedOn?.let { today() <= it.plusDays(BAKED_CURRENT_DAYS) } == true

    /** The baked squares of a map view, and the same squares [forMap], each against the ones near it. [current] is false when a live feed may add to them, so [layerData] is worth asking. */
    class BakedView(val squares: List<CrimeSquare>, val current: Boolean, val forMap: List<ReportSquare> = emptyList())

    /**
     * The baked squares that touch the view, with no request. A square that is not there has no data: draw nothing, never "quiet".
     * A view is current when each feed of single reports at its center and corners has a recent square within [BAKED_NEAR_DEG].
     */
    suspend fun baked(south: Double, west: Double, north: Double, east: Double): BakedView {
        val up = (ReportSquares.nearbyRows() + 1.0) / ReportSquares.PER_DEGREE
        val side = (ReportSquares.nearbyCols(maxOf(abs(south), abs(north))) + 1.0) / ReportSquares.PER_DEGREE
        val wide = if (west <= east) LatLngBounds(south - up, (west - side).coerceAtLeast(-180.0), north + up, (east + side).coerceAtMost(180.0))
        else LatLngBounds(south - up, west, north + up, east)
        val around = answering(grid?.squares(wide).orEmpty())
        val squares = around.filter { s -> boxMeetsView(doubleArrayOf(s.bounds.south, s.bounds.west, s.bounds.north, s.bounds.east), south, west, north, east) }
        val recent = squares.filter(::isCurrent)
        val probes = listOf(LatLng((south + north) / 2, centerLng(west, east)), LatLng(south, west), LatLng(south, east), LatLng(north, west), LatLng(north, east))
        val current = squares.isNotEmpty() && probes.mapNotNull { p -> layerProfile(p)?.takeIf { it.listsReports }?.let { it.sourceId to p } }
            .distinctBy { it.first }
            .all { (_, p) -> recent.any { abs(it.bounds.south - p.lat) <= BAKED_NEAR_DEG && lngDelta(it.bounds.west, p.lng) <= BAKED_NEAR_DEG } }
        return BakedView(squares, current, ReportSquares.ofBaked(squares, around))
    }

    /** The [squares] a place sheet would answer from ([bakedAt]), so the map never draws counts the sheet does not use. Looked up once per service and small block. */
    private suspend fun answering(squares: List<CrimeSquare>): List<CrimeSquare> = squares
        .groupBy { Triple(it.source.id, floor(it.bounds.south / ANSWER_BLOCK_DEG), floor(it.bounds.west / ANSWER_BLOCK_DEG)) }
        .values.flatMap { block ->
            val b = block.first().bounds
            val middle = LatLng((b.south + b.north) / 2, (b.west + b.east) / 2)
            if (bakedAt(SafetyProfiles.matching(middle), middle) != null) block else emptyList()
        }

    /**
     * The first profile of [profiles] answers when it can; a profile with no source, a source that is waiting or failed, or one with no
     * data for the cell hands over to the next matching profile (a later box, then the bundled region tables), and only after the last
     * one do the neighborhood, city and country tiers of [worldAssess] answer.
     */
    private suspend fun assessThrough(profiles: List<SafetyProfile>, c: LatLng, p: LatLng, placeIso: String?): SafetyAssessment? {
        val profile = profiles.firstOrNull() ?: return worldAssess(c, p, placeIso)
        val rest = profiles.drop(1)
        // The bundled neighborhood table is finer than any profile after this one, so it answers before the hand-over goes on.
        suspend fun handOver(why: String): SafetyAssessment? {
            runCatching { android.util.Log.i("VelaSafety", "hand-over reason=$why left=${rest.size}") }
            return hoodAssess(p) ?: assessThrough(rest, c, p, placeIso)
        }
        // Finest level first: a bundled city row is finer than a NUTS region, so it answers before the region profiles (Spain's municipal table is a city level of its own and keeps its place).
        if (cityRowFirst(profile, p, placeIso)) return worldAssess(c, p, placeIso)
        val source = sources[profile.sourceId] ?: return handOver("no-source")
        if (sourceWaiting(profile) && pointCachedQuiet(profile, c) == null) return handOver("source-waiting")
        val k = key(profile, c)
        val isUk = profile.sourceId == "uk-police"
        // A stored point answer shows at once; when older than 7 days it is refreshed in the background.
        pointCached(k, profile.sourceId)?.let { (a, ageMs, json) ->
            if (isUk) logUkStore(a, json)
            if (ageMs > UK_STALE_MS && !recentFailure(k)) refreshScope.launch { refreshInBackground(profile, source, c, k) }
            return a
        }
        if (recentFailure(k)) {
            val w = handOver("recent-failure")
            if (isUk) logUkFallback("recent-failure", w)
            return w
        }
        val result: Pair<SafetyAssessment?, String?> = lockFor(k).withLock {
            pointCached(k, profile.sourceId)?.let { (a, ageMs, json) ->
                if (isUk) logUkStore(a, json)
                if (ageMs > UK_STALE_MS && !recentFailure(k)) refreshScope.launch { refreshInBackground(profile, source, c, k) }
                return@withLock Pair<SafetyAssessment?, String?>(a, null)
            }
            if (recentFailure(k)) return@withLock Pair<SafetyAssessment?, String?>(null, "recent-failure")
            val out = try {
                compute(profile, source, c, k)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Pair<SafetyAssessment?, String?>(null, "error")
            }
            if (out.first == null) synchronized(this) { failures[k] = clock() }
            // A source that failed is held back for every cell; one with nothing here is a cell matter.
            if (out.first == null && out.second != NO_LOCAL_DATA) markSourceFailed(profile)
            out
        }
        val (local, reason) = result
        if (local != null) return local
        val w = handOver(reason ?: "unknown")
        if (isUk) logUkFallback(reason ?: "unknown", w)
        return w
    }

    /** True when a bundled city row answers for [p] ahead of [profile], a region table. */
    private fun cityRowFirst(profile: SafetyProfile, p: LatLng, placeIso: String?): Boolean =
        profile.sourceId == "eurostat-region" && profile.id != "eu-es" && world != null && cityRowHolds(p, placeIso)

    /** True when a bundled city row holds [p] inside the place's own country (the row [SafetyWorldSource.assess] would answer with). */
    private fun cityRowHolds(p: LatLng, placeIso: String?): Boolean =
        SafetyWorld.cityHitAt(p)?.row?.iso2.let { it != null && SafetyWorld.countryIsoAt(p, placeIso).let { c -> c == null || c == it } }

    /** The stored answer for the cell, if any, so a waiting source still shows what it answered before. */
    private fun pointCachedQuiet(profile: SafetyProfile, c: LatLng): SafetyAssessment? = pointCached(key(profile, c), profile.sourceId)?.first

    /** The stored point/neighborhood answer with its age and raw JSON; null when absent, expired or undecodable. */
    private fun pointCached(k: String, sourceId: String): Triple<SafetyAssessment, Long, String>? {
        val (at, json) = store.get(k) ?: return null
        val ageMs = clock() - at
        if (ageMs !in 0 until ttlFor(sourceId)) return null
        val a = SafetyCodec.decode(json) ?: return null
        if (a.tier != SafetyTier.POINT && a.tier != SafetyTier.NEIGHBOURHOOD) return null
        return Triple(a, ageMs, json)
    }

    /** Recomputes a stale answer off the caller's thread; a failure keeps the stale answer (remembered briefly so retries are throttled, never a stored failure). */
    private suspend fun refreshInBackground(profile: SafetyProfile, source: SafetySource, c: LatLng, k: String) {
        lockFor(k).withLock {
            val (at, _) = store.get(k) ?: return@withLock
            if (clock() - at <= UK_STALE_MS) return@withLock
            if (recentFailure(k)) return@withLock
            val ok = try {
                compute(profile, source, c, k).first != null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!ok) synchronized(this) { failures[k] = clock() }
        }
    }

    private fun logUkStore(a: SafetyAssessment, json: String) {
        val mc = SafetyCodec.monthsOf(json) ?: 12
        runCatching { android.util.Log.i("VelaSafety", "uk months=$mc/12 ms=0 retries=0 source=store tier=${a.tier.name.lowercase()}") }
    }

    private fun logUkFallback(reason: String, world: SafetyAssessment?) {
        val to = world?.tier?.name?.lowercase() ?: "none"
        runCatching { android.util.Log.i("VelaSafety", "uk fallback from=point to=$to reason=$reason") }
    }

    /** Neighborhood tier, then city tier, then country tier; fills only when no finer tier answered. */
    private suspend fun worldAssess(c: LatLng, p: LatLng = c, placeIso: String? = null): SafetyAssessment? {
        hoodAssess(p)?.let { return it }
        val w = world ?: return null
        canadaAssess(c, p, placeIso)?.let { return it }
        worldCached(c, p, placeIso)?.let { return it }
        val k = worldKey(c, placeIso) ?: return null
        return lockFor(k).withLock {
            worldCached(c, p, placeIso)?.let { return@withLock it }
            try { w.refreshIfStale(store) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
            val base = try { w.assess(c, clock(), placeIso) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return@withLock null
            store.put(k, clock(), SafetyCodec.encode(base))
            base
        }
    }

    /**
     * Asks [source]; an exception is a failure. A bundled table never goes down: its null is a point in none of its units, and holding the
     * profile back for that would blank every other cell of the country.
     */
    private suspend fun load(source: SafetySource, req: SafetyRequest): SafetyResult<SafetyData> {
        val result = try {
            source.loadResult(req)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafetyResult.Failed
        }
        return if (result == SafetyResult.Failed && source is AreaTableSource) SafetyResult.Empty else result
    }

    private suspend fun compute(profile: SafetyProfile, source: SafetySource, c: LatLng, k: String): Pair<SafetyAssessment?, String?> {
        val window = SafetyWindow(today())
        val baseline = (if (profile.placeBaseline) placeBaseline(source, c, window) else baselineFor(profile, source, window))
            ?: return Pair(null, "no-baseline")
        val req = SafetyRequest(c, window)
        val data = when (val result = load(source, req)) {
            SafetyResult.Failed -> return Pair(null, "no-data")
            SafetyResult.Empty -> return Pair(null, NO_LOCAL_DATA)
            is SafetyResult.Data -> result.value
        }
        val now = clock()
        val a = when (data) {
            is PointData -> {
                if (!SafetyScorer.hasLocalData(data, req)) return Pair(null, NO_LOCAL_DATA)
                val deferred = exposure?.let { ex ->
                    refreshScope.async {
                        try {
                            ex.at(c.lat, c.lng, req.radiusM)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    }
                }
                val e = deferred?.let { d ->
                    try {
                        withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { d.await() }
                    } catch (e: CancellationException) {
                        d.cancel()
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
                val scored = SafetyScorer.scorePoints(data, req, baseline, e, source.creditFor(data), now)
                if (e == null && deferred != null) launchExposureRefine(deferred, data, req, baseline, source, k)
                scored
            }
            is AreaData -> {
                val e = try {
                    // A table with its own comparison does not use the building count, so nobody waits for it.
                    exposure?.takeIf { !data.compare }?.let { ex -> withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { ex.at(c.lat, c.lng, SafetyModel.AREA_RADIUS_M) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                SafetyScorer.scoreArea(data, c, source.creditFor(data), now, e)
            }
        }
        store.put(k, now, SafetyCodec.encode(a, (data as? PointData)?.monthsCovered))
        return Pair(a, null)
    }

    /** Rescores with the exposure reading when it arrives (bounded wait); the crime answer is already published. */
    private fun launchExposureRefine(
        deferred: Deferred<Exposure?>,
        data: PointData,
        req: SafetyRequest,
        baseline: CityBaseline,
        source: SafetySource,
        k: String,
    ) {
        refreshScope.launch {
            val e = try {
                withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { deferred.await() }
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Exception) {
                null
            }
            if (e == null) { deferred.cancel(); return@launch }
            lockFor(k).withLock {
                try {
                    val refined = SafetyScorer.scorePoints(data, req, baseline, e, source.creditFor(data), clock())
                    store.put(k, clock(), SafetyCodec.encode(refined, data.monthsCovered))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The published crime answer stands.
                }
            }
        }
    }

    /** The city's rates relative to London's: computed once per city (one aggregate request per table), kept 30 days. */
    private suspend fun baselineFor(profile: SafetyProfile, source: SafetySource, window: SafetyWindow): CityBaseline? {
        if (profile.fixedBaseline) return CityBaseline(profile.cityName, emptyMap())
        val k = "b:${profile.id}"
        fun stored(): CityBaseline? = store.get(k)?.let { (at, json) ->
            if (clock() - at in 0 until ttlMs) SafetyCodec.decodeBaseline(profile.cityName, json) else null
        }
        stored()?.let { return it }
        // One lock per city (not per cell): cells of one city opened together share one set of aggregate requests.
        return lockFor(k).withLock {
            stored()?.let { return@withLock it }
            val totals = source.cityTotals(window) ?: return@withLock null
            val b = CityBaseline.fromTotals(profile.cityName, totals, profile.residents)
            // No usable total: a baseline of "1.0 everywhere" would silently mean London's rates, so it is no baseline.
            if (b.scale.isEmpty()) return@withLock null
            store.put(k, clock(), SafetyCodec.encodeBaseline(b))
            b
        }
    }

    /** A baseline the source works out per place (a force, the wide area): shared by every cell with the same key, kept 30 days. */
    private suspend fun placeBaseline(source: SafetySource, c: LatLng, window: SafetyWindow): CityBaseline? {
        val key = source.baselineKey(c)?.let { "b:${source.id}:$it" } ?: return source.localBaseline(c, window, exposure)
        fun stored(): CityBaseline? = store.get(key)?.let { (at, json) -> if (clock() - at in 0 until ttlMs) SafetyCodec.decodeBaseline(source.id, json) else null }
        stored()?.let { return it }
        return lockFor(key).withLock {
            stored()?.let { return@withLock it }
            val b = source.localBaseline(c, window, exposure) ?: return@withLock null
            store.put(key, clock(), SafetyCodec.encodeBaseline(b))
            b
        }
    }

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
    suspend fun layerData(south: Double, west: Double, north: Double, east: Double): SafetyResult<LayerData> {
        val center = LatLng((south + north) / 2, centerLng(west, east))
        val main = layerProfile(center) ?: return SafetyResult.Empty
        val eastU = if (west > east) east + 360.0 else east
        val halfDiagM = SafetyScorer.distanceM(center.lat, (west + eastU) / 2, north, eastU).toInt()
        val req = SafetyRequest(center, SafetyWindow(today()), halfDiagM.coerceIn(SAFETY_RADIUS_M, LAYER_RADIUS_M))
        val mainData = when (val result = loadForLayer(main, req)) {
            SafetyResult.Failed -> return SafetyResult.Failed
            SafetyResult.Empty -> return SafetyResult.Empty
            is SafetyResult.Data -> when (val data = result.value) {
                is AreaData -> return SafetyResult.Data(LayerData.Area(data))
                is PointData -> data
            }
        }

        val corners = listOf(LatLng(south, west), LatLng(south, east), LatLng(north, west), LatLng(north, east))
        val others = corners.mapNotNull { layerProfile(it) }.distinctBy { it.sourceId }
            .filter { it.sourceId != main.sourceId && it.within(req.radiusM, center) }
        val otherResults = coroutineScope { others.map { async { loadCorner(it, req) } }.awaitAll() }

        val windowStart = req.window.currentStart.toEpochDay()
        val to = req.window.end.toEpochDay()
        val records = ArrayList<CrimeRecord>()
        val seen = HashMap<Long, MutableList<CrimeRecord>>()
        var fromDay = Long.MIN_VALUE
        var partial = halfDiagM > LAYER_RADIUS_M || SafetyResult.Failed in otherResults

        fun startOf(data: PointData): Long {
            val yearStart = data.currentFromDay ?: windowStart
            // The newest rows come first, so a list that was cut starts at its oldest record.
            return if (data.truncated && !data.undated) maxOf(yearStart, data.records.minOfOrNull { it.epochDay } ?: yearStart) else yearStart
        }

        fun add(data: PointData) {
            val from = startOf(data)
            val added = data.records.filter {
                it.lat in south..north && lngInBox(it.lng, west, east) && it.epochDay in from..to && !takeSame(seen, it)
            }
            added.forEach { seen.getOrPut(sameKey(it)) { ArrayList() } += it } // after the filter: two like reports of one source are two crimes
            records += added
            fromDay = maxOf(fromDay, from)
            partial = partial || data.partial
        }
        add(mainData)
        // Reports with no date cannot be cut to a later start. A neighbor that has only those joins when its list starts with the common one or
        // later, and a source at the center that has only those is joined by the neighbors that reach back as far as it does.
        val neighbors = otherResults.mapNotNull { (it as? SafetyResult.Data)?.value as? PointData }
        val dated = neighbors.filter { !it.undated && (!mainData.undated || startOf(it) <= startOf(mainData)) }
        dated.forEach(::add)
        val undated = neighbors.filter { it.undated && startOf(it) >= fromDay && (!mainData.undated || startOf(it) == startOf(mainData)) }
        val common = maxOf(fromDay, undated.maxOfOrNull(::startOf) ?: fromDay)
        val joining = undated.filter { startOf(it) == common }
        joining.forEach(::add)
        partial = partial || dated.size + joining.size < neighbors.size
        // One start for the whole view: a side whose list was cut must not look calmer than the side that has the year.
        records.removeAll { it.epochDay < fromDay }
        return SafetyResult.Data(LayerData.Points(records, mainData.periodLabel, fromDay, to, partial))
    }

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
    fun retryLayer(south: Double, west: Double, north: Double, east: Double) {
        val asked = centerAndCorners(south, west, north, east).mapNotNull { layerProfile(it)?.id }.toSet()
        synchronized(this) {
            sourceFailures.keys.removeAll(asked)
            cornerFailures.keys.removeAll(asked)
        }
    }

    private fun centerAndCorners(south: Double, west: Double, north: Double, east: Double): List<LatLng> =
        listOf(LatLng((south + north) / 2, centerLng(west, east)), LatLng(south, west), LatLng(south, east), LatLng(north, west), LatLng(north, east))

    /** The profile whose source answers the map layer at [p]. */
    private fun layerProfile(p: LatLng): SafetyProfile? = SafetyProfiles.matching(snap(p)).firstOrNull { it.sourceId in sources }

    private suspend fun loadForLayer(profile: SafetyProfile, req: SafetyRequest): SafetyResult<SafetyData> {
        if (sourceWaiting(profile)) return SafetyResult.Failed
        val result = load(sources.getValue(profile.sourceId), req)
        if (result == SafetyResult.Failed) markSourceFailed(profile)
        return result
    }

    /** Forgets every place asked about, on the phone and in memory. Call it off the main thread. */
    fun clear() {
        store.clear()
        synchronized(this) {
            recent.clear()
            failures.clear()
        }
    }

    /** [loadForLayer] for a corner of the view. */
    private suspend fun loadCorner(profile: SafetyProfile, req: SafetyRequest): SafetyResult<SafetyData> {
        if (sourceWaiting(profile) || cornerWaiting(profile)) return SafetyResult.Failed
        val result = load(sources.getValue(profile.sourceId), req)
        if (result == SafetyResult.Failed) markCornerFailed(profile)
        return result
    }

    private fun sameKey(r: CrimeRecord): Long = r.epochDay * SafetyCategory.entries.size + r.category.ordinal

    /**
     * True when another source already gave [r]: same day, same kind, within [SAME_REPORT_M]. The match is used up, so two reports here
     * are never both dropped for one there.
     */
    private fun takeSame(seen: Map<Long, MutableList<CrimeRecord>>, r: CrimeRecord): Boolean {
        val like = seen[sameKey(r)] ?: return false
        val i = like.indexOfFirst { SafetyScorer.distanceM(it.lat, it.lng, r.lat, r.lng) <= SAME_REPORT_M }
        if (i >= 0) like.removeAt(i)
        return i >= 0
    }

    /** Last 7 days of exact-point police incidents near the place (CityAlert), kept 15 minutes; empty when none or on failure.
     * The host gets a box around the center of the place's grid cell, never the place; distances are measured here. */
    suspend fun recentIncidents(p: LatLng, radiusM: Int = 1000): List<RecentIncident> {
        val src = cityAlert ?: return emptyList()
        val c = snap(p)
        val k = "r:${"%.4f".format(Locale.ROOT, c.lat)}:${"%.4f".format(Locale.ROOT, c.lng)}:$radiusM"
        fun fresh(): List<RecentIncident>? = synchronized(this) {
            if (recent.size > MAX_BOOKKEEPING) recent.entries.removeAll { clock() - it.value.first !in 0 until recentTtlMs }
            recent[k]?.takeIf { clock() - it.first in 0 until recentTtlMs }?.second
        }
        fresh()?.let { return src.within(it, p.lat, p.lng, radiusM) }
        val cell = lockFor(k).withLock {
            fresh()?.let { return@withLock it }
            val list = try {
                src.near(c.lat, c.lng, radiusM + CELL_REACH_M)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return@withLock emptyList()
            synchronized(this) { recent[k] = clock() to list }
            list
        }
        return src.within(cell, p.lat, p.lng, radiusM)
    }

    companion object {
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

        /** Police services that only the bake reads, in places an area table covers too: their squares are finer than its areas. By id, with the name of the area. */
        private val BAKED_OVER_AREAS = mapOf("lt" to "Lithuania", "ca-durham" to "Durham Region", "ca-sherbrooke" to "Sherbrooke", "ca-maple-ridge" to "Maple Ridge")

        /** How long after a bake its squares stand alone: the bake runs every 30 days and the feeds add a month at a time. */
        const val BAKED_CURRENT_DAYS = 45L

        /** The side of the block of baked squares that is looked up once, about 5 km. */
        const val ANSWER_BLOCK_DEG = 0.05

        /** How near a baked square must be for a point of the view to count as baked, about 2 km. */
        const val BAKED_NEAR_DEG = 0.02

        /** The widest circle a map view asks a source for. */
        const val LAYER_RADIUS_M = 12_000

        /** [compute]'s reason when the source answered and has nothing for the cell. */
        private const val NO_LOCAL_DATA = "no-local-data"

        /** How long a failed street-level UK lookup is remembered (the other sources keep [failTtlMs]). */
        const val UK_FAIL_TTL_MS = 60_000L

        /** Size at which expired lock, failure and recent-incident entries are swept out. */
        private const val MAX_BOOKKEEPING = 256

        /** UK point answers: stored 14 days, refreshed in the background after 7. */
        const val UK_TTL_MS = 14L * 24 * 3_600_000
        const val UK_STALE_MS = 7L * 24 * 3_600_000

        /** Exposure never blocks a fresh answer longer than this; a late reading refines the stored answer. */
        const val EXPOSURE_TIMEOUT_MS = 8_000L

        /** Longitude helpers for boxes that may cross the antimeridian (west > east). */
        fun normLng(lng: Double): Double {
            var x = lng
            while (x > 180.0) x -= 360.0
            while (x < -180.0) x += 360.0
            return x
        }

        /** The wrapped distance between two longitudes, in degrees (0..180). */
        fun lngDelta(a: Double, b: Double): Double {
            var d = a - b
            while (d > 180.0) d -= 360.0
            while (d < -180.0) d += 360.0
            return kotlin.math.abs(d)
        }

        /** Center longitude of a box, unwrapping a box that crosses the antimeridian. */
        fun centerLng(west: Double, east: Double): Double {
            val e = if (west > east) east + 360.0 else east
            return normLng((west + e) / 2)
        }

        /** True when [lng] lies in a box that may cross the antimeridian. */
        fun lngInBox(lng: Double, west: Double, east: Double): Boolean =
            if (west <= east) lng in west..east else lng >= west || lng <= east

        /** Width of a box in degrees, unwrapping a box that crosses the antimeridian. */
        fun boxWidthDeg(west: Double, east: Double): Double =
            if (west <= east) east - west else east + 360.0 - west
    }
}

/** JSON for the stored assessment and baseline. */
internal object SafetyCodec {
    fun encode(a: SafetyAssessment, monthsCovered: Int? = null): String = buildJsonObject {
        put("lat", a.center.lat); put("lng", a.center.lng); put("src", a.sourceId); put("attr", a.attribution)
        put("period", a.periodLabel); put("unit", a.unitPhrase); put("city", a.cityName)
        if (a.usualFor != a.cityName) put("usual", a.usualFor)
        put("exp", a.exposureAdjusted); put("trunc", a.truncated); put("at", a.computedAtMs)
        if (a.generalTheft) put("gt", true)
        a.areaSource?.let { d ->
            put("ad", buildJsonObject {
                put("n", d.areaName); put("u", d.unit.name); put("res", d.residents ?: 0); put("ref", d.referenceName); put("per", d.period); put("gt", d.generalTheft)
                put("c", buildJsonObject { d.counts.forEach { (c, n) -> put(c.key, n) } })
                put("r", buildJsonObject { d.referencePer1000.forEach { (c, v) -> put(c.key, v) } })
            })
        }
        put("tier", a.tier.name); put("tierLabel", a.tierLabel); put("area", a.areaName); a.dataYear?.let { put("year", it) }
        if (monthsCovered != null) put("mc", monthsCovered)
        put("rates", buildJsonObject { a.ratesPer100k.forEach { (c, v) -> put(c.key, v) } })
        a.busiest?.let { put("busyStart", it.startHour); put("busyShare", it.share) }
        put("counts", buildJsonObject { a.counts.forEach { (c, n) -> put(c.key, n) } })
        put(
            "notices",
            buildJsonArray {
                a.notices.forEach { n ->
                    add(
                        buildJsonObject {
                            put("cat", n.category.key); put("lvl", n.level.name); put("n", n.count); put("exp", n.expected)
                            put("ratio", n.ratio); put("w", n.weaponCount); n.trendPct?.let { put("trend", it) }
                            put("unit", n.unitPhrase); put("head", n.headline); put("text", n.text)
                        },
                    )
                }
            },
        )
    }.toString()

    fun decode(json: String): SafetyAssessment? = try {
        val o = parseObject(json)!!
        val notices = (o["notices"] as JsonArray).map { e ->
            val n = e as JsonObject
            SafetyNotice(
                category = cat(n.s("cat")!!), level = SafetyLevel.valueOf(n.s("lvl")!!), count = n["n"].dbl()!!.toInt(),
                expected = n["exp"].dbl()!!, ratio = n["ratio"].dbl()!!, weaponCount = n["w"].dbl()!!.toInt(),
                trendPct = n["trend"].dbl()?.toInt(), unitPhrase = n.s("unit")!!, headline = n.s("head")!!, text = n.s("text")!!,
            )
        }
        val counts = o["counts"] as JsonObject
        SafetyAssessment(
            center = LatLng(o["lat"].dbl()!!, o["lng"].dbl()!!), sourceId = o.s("src")!!, attribution = o.s("attr")!!,
            periodLabel = o.s("period")!!, unitPhrase = o.s("unit")!!, cityName = o.s("city")!!, notices = notices,
            counts = SafetyCategory.entries.mapNotNull { c -> counts[c.key].dbl()?.toInt()?.let { c to it } }.toMap(),
            busiest = o["busyStart"].dbl()?.let { BusiestHours(it.toInt(), o["busyShare"].dbl() ?: 0.0) },
            exposureAdjusted = (o["exp"] as JsonPrimitive).content == "true", truncated = (o["trunc"] as JsonPrimitive).content == "true",
            computedAtMs = o["at"].dbl()!!.toLong(),
            tier = o.s("tier")?.let { SafetyTier.valueOf(it) } ?: SafetyTier.POINT,
            tierLabel = o.s("tierLabel") ?: (o.s("tier")?.let { SafetyTier.valueOf(it) } ?: SafetyTier.POINT).label,
            areaName = o.s("area") ?: o.s("city")!!, dataYear = o["year"].dbl()?.toInt(),
            ratesPer100k = (o["rates"] as? JsonObject)?.let { r -> SafetyCategory.entries.mapNotNull { c -> r[c.key].dbl()?.let { c to it } }.toMap() } ?: emptyMap(),
            generalTheft = (o["gt"] as? JsonPrimitive)?.content == "true",
            areaSource = (o["ad"] as? JsonObject)?.let { ad ->
                val cs = ad["c"] as JsonObject; val rs = ad["r"] as JsonObject
                val counts = SafetyCategory.entries.mapNotNull { c -> cs[c.key].dbl()?.toInt()?.let { c to it } }.toMap()
                AreaData(
                    o.s("src")!!, ad.s("n")!!, AreaUnit.valueOf(ad.s("u")!!), counts, ad["res"].dbl()?.toInt(),
                    SafetyCategory.entries.mapNotNull { c -> rs[c.key].dbl()?.let { c to it } }.toMap(), ad.s("ref")!!, ad.s("per")!!,
                    counts.keys, (ad["gt"] as? JsonPrimitive)?.content == "true", compare = true,
                )
            },
            usualFor = o.s("usual") ?: o.s("city")!!,
        )
    } catch (e: Exception) {
        null
    }

    private fun cat(key: String): SafetyCategory = SafetyCategory.entries.first { it.key == key }

    /** The stored month count for the store-hit log (null when an older entry has none). */
    fun monthsOf(json: String): Int? = try {
        parseObject(json)?.get("mc").dbl()?.toInt()
    } catch (e: Exception) {
        null
    }

    fun encodeBaseline(b: CityBaseline): String = buildJsonObject { put("_name", b.cityName); put("_usual", b.usualFor); b.scale.forEach { (c, v) -> put(c.key, v) } }.toString()

    fun decodeBaseline(cityName: String, json: String): CityBaseline? = try {
        val o = parseObject(json)!!
        val name = o.s("_name") ?: cityName
        CityBaseline(name, SafetyCategory.entries.mapNotNull { c -> o[c.key].dbl()?.let { c to it } }.toMap(), o.s("_usual") ?: name)
    } catch (e: Exception) {
        null
    }
}
