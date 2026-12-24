package app.vela.ui.place

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.area.AreaKind
import app.vela.core.config.VelaLinks
import app.vela.core.data.LowDataMode
import app.vela.core.model.LatLng
import app.vela.core.safety.CityAlertSource
import app.vela.core.safety.CrimeGridStore
import app.vela.core.safety.FileSafetyStore
import app.vela.core.safety.MemorySafetyStore
import app.vela.core.safety.OverpassExposure
import app.vela.core.safety.RecentIncident
import app.vela.core.safety.SafetyArea
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.SafetySources
import app.vela.core.safety.SafetyWorldSource
import app.vela.core.safety.UsOutlineSource
import app.vela.data.CrimeGridFiles
import app.vela.ui.map.SafetyLayerFeed
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Safety notes in the app (the data layer is core/safety): the process-wide switch (Settings > Places,
 * pref `safety_notes`, ON by default), the one [SafetyRepository], and the gate every surface asks
 * before it fetches or shows anything.
 * A null assessment means no data and is never drawn as "safe".
 */
object SafetyNotes {
    val on = mutableStateOf(true)
    val offline = mutableStateOf(false)

    private val fetcher: SafetyFetcher by lazy { SafetyFetcher() }

    val repository: SafetyRepository by lazy {
        SafetyRepository(
            SafetySources.default(fetcher),
            exposure = OverpassExposure(),
            cityAlert = CityAlertSource(SafetyFetcher(timeoutMs = 8_000)),
            store = folder?.let { FileSafetyStore(it) } ?: MemorySafetyStore(),
            world = SafetyWorldSource(fetcher),
            grid = grid,
        )
    }

    /** The baked police reports (SPEC 7.8); null until [init], as in a unit test. */
    private var grid: CrimeGridStore? = null

    /** Fetches newer baked reports when there are any, while the notes are on. Once per launch, off the main thread. */
    suspend fun refreshGrid() {
        if (allowed() && grid?.refresh(VelaLinks.crimeManifest()) == true) SafetyLayerFeed.onNewCounts()
    }

    /** Where answers are kept between launches; null until [init], as in a unit test. */
    private var folder: File? = null

    /** The boundaries the Safety layer draws a US city or county figure over. */
    val usOutlines: UsOutlineSource by lazy { UsOutlineSource(fetcher) }

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
        folder = File(context.cacheDir, "safety").also { FileSafetyStore(it).deleteExpired() }
        grid = CrimeGridFiles.store(context.applicationContext)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
        if (!value) CoroutineScope(Dispatchers.IO).launch { repository.clear() } // off keeps no record of the places looked at
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "safety_notes"

    /** How long a live answer is waited for before the one on the phone is shown. */
    const val PATIENCE_MS = 1_200L

    /** No fetch while the toggle is off, the app is offline or in low data mode. */
    fun allowed(): Boolean = allowed(on.value, offline.value, LowDataMode.enabled)

    internal fun allowed(on: Boolean, offline: Boolean, lowData: Boolean): Boolean = on && !offline && !lowData

    /**
     * The assessment for [loc], off the caller's thread; null when switched off, uncovered or failed. Cached by the repository. Offline
     * and in low data mode it is what the phone already has.
     */
    suspend fun assess(loc: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? {
        if (!on.value) return null
        val live = allowed()
        return withContext(Dispatchers.IO) {
            if (live) repository.assess(loc, placeIso, preferHood) else repository.local(loc, placeIso, preferHood)
        }
    }

    /**
     * What a safety row says about [loc], worked out off the caller's thread; null when there is nothing to say. [area] is set on the
     * sheet of an area: the row then describes the area as a whole, not the spot under its pin.
     */
    suspend fun read(loc: LatLng, placeIso: String? = null, preferHood: Boolean = false, area: SheetArea? = null): SafetyReading? =
        assess(loc, placeIso, preferHood)?.let { reading(it, loc, placeIso, area) }

    /** [read] from what is on the phone, for while a slow source is waited for. */
    suspend fun readOnPhone(loc: LatLng, placeIso: String? = null, preferHood: Boolean = false, area: SheetArea? = null): SafetyReading? =
        assessOnPhone(loc, placeIso, preferHood)?.let { reading(it, loc, placeIso, area) }

    /** The assessment from what is on the phone, with no request. */
    suspend fun assessOnPhone(loc: LatLng, placeIso: String? = null, preferHood: Boolean = false): SafetyAssessment? =
        withContext(Dispatchers.IO) { repository.local(loc, placeIso, preferHood) }

    private suspend fun reading(here: SafetyAssessment, loc: LatLng, placeIso: String?, area: SheetArea?): SafetyReading? {
        return withContext(Dispatchers.Default) {
            val shown = if (area == null) here else SafetyArea.apply(here, area.kind, loc, area.name, placeIso)
            shown?.let { a -> SafetyUiLogic.view(a)?.let { SafetyReading(a, it) } }
        }
    }

    /** [shown] with the busiest hours, trend and weapon counts of the live feed; null when gated or there is nothing to add. */
    suspend fun details(shown: SafetyAssessment, loc: LatLng, placeIso: String?): SafetyAssessment? {
        if (!allowed()) return null
        return withContext(Dispatchers.IO) { repository.details(shown, loc, placeIso) }
    }

    /** Recent incidents for the safety page; empty when gated or none. */
    suspend fun recent(loc: LatLng): List<RecentIncident> {
        if (!allowed()) return emptyList()
        return withContext(Dispatchers.IO) { repository.recentIncidents(loc) }
    }
}

/** The area a sheet is about, by its title. */
data class SheetArea(val kind: AreaKind, val name: String)

/** An assessment and the view drawn from it. */
class SafetyReading(val assessment: SafetyAssessment, val view: SafetyView)
