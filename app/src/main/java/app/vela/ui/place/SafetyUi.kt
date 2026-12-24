package app.vela.ui.place

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.area.AreaKind
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.safety.BusiestHours
import app.vela.core.safety.CityAlertSource
import app.vela.core.safety.CrimeCategoryFigure
import app.vela.core.safety.CrimeClassification
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.CrimeGridStore
import app.vela.core.safety.FigureScope
import app.vela.core.safety.FileSafetyStore
import app.vela.core.safety.MemorySafetyStore
import app.vela.core.safety.OverpassExposure
import app.vela.core.safety.RecentIncident
import app.vela.core.safety.SafetyArea
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyClassifier
import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyNotice
import app.vela.core.safety.SafetyPageModels
import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.SafetyScorer
import app.vela.core.safety.SafetySources
import app.vela.core.safety.SafetyTier
import app.vela.core.safety.SafetyWords
import app.vela.core.safety.SafetyWorldSource
import app.vela.ui.map.coversMap
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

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
        if (allowed() && grid?.refresh(app.vela.core.config.VelaLinks.crimeManifest()) == true) app.vela.ui.map.SafetyLayerFeed.onNewCounts()
    }

    /** Where answers are kept between launches; null until [init], as in a unit test. */
    private var folder: File? = null

    /** The boundaries the Safety layer draws a US city or county figure over. */
    val usOutlines: app.vela.core.safety.UsOutlineSource by lazy { app.vela.core.safety.UsOutlineSource(fetcher) }

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
        folder = File(context.cacheDir, "safety").also { FileSafetyStore(it).deleteExpired() }
        grid = app.vela.data.CrimeGridFiles.store(context.applicationContext)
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
        return withContext(Dispatchers.IO) { if (live) repository.assess(loc, placeIso, preferHood) else repository.local(loc, placeIso, preferHood) }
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

/** The three labels a place can wear (an absolute scale; there is no "typical"). Null in the logic means no data for the place. */
enum class ShownLevel(@StringRes val titleRes: Int, @StringRes val plannerTitleRes: Int, @StringRes val wordRes: Int) {
    LOW(R.string.safety_level_low, R.string.safety_planner_low, R.string.safety_word_low),
    MODERATE(R.string.safety_level_moderate, R.string.safety_planner_moderate, R.string.safety_word_moderate),
    HIGH(R.string.safety_level_high, R.string.safety_planner_high, R.string.safety_word_high),
}

/** One category line of the safety page. [level] null = the source gave a count but nothing to label it with. [included] false = shown but not counted in the level. */
class SafetyFigure(
    val category: SafetyCategory?,
    val count: Int?,
    val ratePer100k: Double?,
    val ratio: Double?,
    val level: ShownLevel?,
    val included: Boolean = true,
    /** Set from the classifier (a kind such as break-ins has no [SafetyCategory]): the row's name and the plain noun for the kinds line. */
    val name: String? = null,
    val noun: String? = null,
    /** The finished counts text from the core model (a rate for a whole area); null = [SafetyUiLogic.countsLine]. */
    val line: String? = null,
    /** The classifier's kind key ("theft", "break_enter"...); the row icon follows it, since a kind may have no [SafetyCategory]. */
    val key: String? = null,
    /** The plain comparison with the reference ("Half the US average"); the row's second line when set. */
    val comparison: String? = null,
    /** The exact numbers shown when the row is opened; null = the row has nothing more to show. */
    val detail: String? = null,
)

/** What every safety surface draws, built from an assessment by [SafetyUiLogic.view]. [area] is never blank. */
class SafetyView(
    val level: ShownLevel?,
    val area: String,
    val figures: List<SafetyFigure>,
    val periodPhrase: String,
    /** True when the label came from the classifier: [kinds] is then final (null = nothing to name). */
    val classified: Boolean = false,
    val kinds: String? = null,
    /** The tier the figures came from; a country or city figure says so instead of naming kinds of local reports. */
    val tier: SafetyTier? = null,
    /** The core model the row and the page both read (heading, caption, source, basis, elevated kinds); null for an unclassified assessment. */
    val model: app.vela.core.safety.SafetyPageModel? = null,
    /** False when nothing rates the figures (a country with no homicide rate to anchor the scale): the sheet row shows no level word and a neutral title. */
    val leveled: Boolean = true,
)

/** Pure drawing decisions for the safety surfaces, so unit tests cover them without Compose. */
object SafetyUiLogic {
    // FALLBACK thresholds, used only while an assessment carries no label from the data job's classifier.
    /** At or under 0.6 of the base: a clear 40% below, so green is never given for a marginal dip. */
    const val FALLBACK_LOW_MAX = 0.6
    /** At or over 2.5 of the base: more than twice it, so red is kept for a place that clearly stands out. */
    const val FALLBACK_HIGH_MIN = 2.5

    /** FALLBACK: the label for a ratio to the base; everything between low and high is the middle label. */
    fun fallbackLevel(ratio: Double): ShownLevel = when {
        ratio <= FALLBACK_LOW_MAX -> ShownLevel.LOW
        ratio >= FALLBACK_HIGH_MIN -> ShownLevel.HIGH
        else -> ShownLevel.MODERATE
    }

    /**
     * THE ADAPTER: the one place that reads the assessment. Today it reads the legacy fields (area name, tier, each notice's
     * ratio, counts, per-100k rates). When the data job's `classification` lands on the assessment, only this function
     * changes: take the label, the unit name, the per-category label, count and included flag from it as given.
     */
    fun view(a: SafetyAssessment?, words: SafetyWords = SafetyTexts.current()): SafetyView? {
        if (a == null) return null
        if (a.classification != null) return classifiedView(a, words)
        val figures = visibleCategories(a).map { cat ->
            val n = a.notices.firstOrNull { it.category == cat }
            SafetyFigure(cat, a.counts[cat], a.ratesPer100k[cat], n?.ratio, n?.let { fallbackLevel(it.ratio) })
        }.sortedWith(compareByDescending<SafetyFigure> { it.ratio ?: -1.0 }.thenByDescending { it.count ?: 0 })
        val unit = if (a.tier == SafetyTier.POINT) "" else a.areaName
        val period = when {
            a.tier == SafetyTier.POINT || a.tier == SafetyTier.NEIGHBOURHOOD -> SafetyPageModels.periodText(a.periodLabel, FigureScope.POINT, words)
            else -> SafetyPageModels.periodText(a.periodLabel, FigureScope.CITY, words)
        }
        val top = a.notices.maxOfOrNull { it.ratio }
        // A bundled area table's answer with no classifier label (its country has no homicide anchor) and every count under the
        // notice minimum still has figures: it shows them under the neutral "Crime reports" title, never as no data and never as a level.
        if (top == null && a.areaSource != null && a.counts.isNotEmpty()) return SafetyView(ShownLevel.LOW, unit.ifBlank { a.cityName }, figures, period, tier = a.tier, leveled = false)
        return SafetyView(top?.let { fallbackLevel(it) }, unit.ifBlank { a.cityName }, figures, period, tier = a.tier)
    }

    /** The kinds on the page that the source publishes only in part, separated by commas; null when there are none. */
    fun partialKinds(a: SafetyAssessment, words: SafetyWords = SafetyTexts.current()): String? =
        a.partial.filter { it in a.counts }.sorted().map { words.kindNoun(it.key, it.noun) }.takeIf { it.isNotEmpty() }?.joinToString(", ")

    private fun shown(l: CrimeLabel): ShownLevel? = when (l) {
        CrimeLabel.LOW -> ShownLevel.LOW
        CrimeLabel.MODERATE -> ShownLevel.MODERATE
        CrimeLabel.HIGH -> ShownLevel.HIGH
        CrimeLabel.NONE -> null
    }

    private fun classifiedView(a: SafetyAssessment, words: SafetyWords): SafetyView? {
        val m = app.vela.core.safety.SafetyPageModels.of(a, words) ?: return null
        val level = shown(m.level) ?: return null
        val figures = m.figures.map { f ->
            SafetyFigure(f.category, f.count, f.ratePer100k, null, f.level?.let { shown(it) }, f.included, f.name, f.noun, f.line, f.key, f.comparison, f.detail)
        }
        return SafetyView(level, m.area.ifBlank { a.cityName }, figures, m.periodText, classified = true, kinds = m.kinds, tier = m.tier, model = m)
    }

    /** "2026-11-28T05:00:00.000Z" -> "Nov 2026"; blank when it does not read as a date. */
    fun monthYear(iso: String, words: SafetyWords = SafetyTexts.current()): String {
        val t = iso.trim()
        if (t.length < 7 || t[4] != '-') return ""
        val year = t.substring(0, 4)
        val i = (t.substring(5, 7).toIntOrNull() ?: return "") - 1
        if (year.toIntOrNull() == null || i !in 0..11) return ""
        return words.period("${listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")[i]} $year")
    }

    /** The label to draw; null = no data, nothing drawn. */
    fun shownLevel(a: SafetyAssessment?): ShownLevel? = view(a)?.level

    /** One kind is "mostly X" alone when it makes up at least this share of the reports counted in the level. */
    const val DOMINANT_SHARE = 0.6
    /** In a low area a kind is named ("some X") only when it is at least this share of the reports, at least twice the next, and at least [STAND_OUT_MIN] reports. */
    const val STAND_OUT_SHARE = 0.5
    const val STAND_OUT_MIN = 10

    private fun noun(f: SafetyFigure, words: SafetyWords): String = f.noun ?: f.category?.let { words.kindNoun(it.key, it.noun) } ?: ""

    private fun weight(f: SafetyFigure): Double = f.count?.toDouble() ?: f.ratePer100k ?: 0.0

    /** The kinds phrase of the second line, from the figures counted in the level: "mostly assaults and robberies", "mostly car break-ins", "some car break-ins", "few reports of any kind"; null when a raised area has nothing to name. */
    fun kindsText(figures: List<SafetyFigure>, level: ShownLevel, words: SafetyWords = SafetyTexts.current()): String? {
        val ranked = figures.filter { it.included }.map { it to weight(it) }.filter { it.second > 0 }.sortedByDescending { it.second }
        val top = ranked.firstOrNull()
        val total = ranked.sumOf { it.second }
        if (level == ShownLevel.LOW) {
            val standsOut = top != null && top.second / total >= STAND_OUT_SHARE && top.second >= STAND_OUT_MIN &&
                (ranked.size < 2 || top.second >= 2 * ranked[1].second)
            return if (standsOut) words.some(noun(top!!.first, words)) else words.fewReports()
        }
        if (top == null) return null
        if (ranked.size == 1 || top.second / total >= DOMINANT_SHARE) return words.mostly(noun(top.first, words), null)
        return words.mostly(noun(top.first, words), noun(ranked[1].first, words))
    }

    /** What a figure stands for when it covers a whole country, or a whole city with no kinds to name: "figure for the whole country, 2023". [period] is the country figure's year. */
    fun figureLine(
        tier: SafetyTier?, level: ShownLevel?, hasKinds: Boolean = false, scopeWord: String? = null, period: String = "", words: SafetyWords = SafetyTexts.current(),
    ): String? {
        if (level == null) return null
        return when (tier) {
            SafetyTier.COUNTRY -> words.wholeArea(words.areaWord("country"), period)
            SafetyTier.CITY -> if (hasKinds) null else words.wholeArea(scopeWord ?: words.areaWord("city"), "")
            else -> null
        }
    }

    /** The row's second line: "Etobicoke · mostly assaults and robberies"; the area alone when no kinds can be named. Never empty. */
    fun secondLine(v: SafetyView, sheetTitle: String? = null, words: SafetyWords = SafetyTexts.current()): String {
        fun line(vararg parts: String?) = parts.filter { !it.isNullOrBlank() }.joinToString(" · ")
        val named = if (v.classified) v.kinds else v.level?.let { kindsText(v.figures, it, words) }
        // A table with only an all-offenses total names no kind and never the "<area> data" wording: "Ontario · all reported crime".
        if (v.model?.totalsOnly == true) return line(v.area, named)
        // Canada's police-service and province levels name the level they used: "Halifax police data", "Ontario data".
        when (v.model?.scope) {
            // A name that already says police ("Peel Regional Police") does not say it twice.
            app.vela.core.safety.FigureScope.POLICE -> return line(if (v.area.contains("police", ignoreCase = true)) words.areaData(v.area) else words.policeData(v.area), named)
            app.vela.core.safety.FigureScope.PROVINCE -> return line(words.areaData(v.area), named)
            else -> {}
        }
        if (!v.leveled) return line(v.area, named)
        val kinds = figureLine(
            v.tier, v.level, named != null && v.level != ShownLevel.LOW, v.model?.scopeWord?.takeIf { it.isNotEmpty() }, v.model?.sourcePeriod.orEmpty(), words,
        ) ?: named
        // An area sheet whose title already says the area ("Paris") leaves it out of the line, unless nothing else is left to say.
        val area = if (!sheetTitle.isNullOrBlank() && !kinds.isNullOrBlank() && app.vela.core.safety.AdminNames.sameName(v.area, sheetTitle)) null else v.area
        return line(area, kinds)
    }

    /** The counts line under a category: "268 reports in the past 12 months", "1 report", or the per-100k rate for a rates-only source. */
    fun countsLine(f: SafetyFigure, periodPhrase: String, words: SafetyWords = SafetyTexts.current()): String = when {
        f.count != null -> words.reports(f.count) + if (periodPhrase.isNotBlank()) " $periodPhrase" else ""
        f.ratePer100k != null -> words.rate(SafetyScorer.ratioText(f.ratePer100k))
        else -> ""
    }

    /**
     * The label color, theme-aware like the rest of the sheet: green is the sheet's own status green (SheetPalette
     * EtaGreenDark #81C995 on dark, EtaGreenLight #188038 on light), yellow the pastel #FDD663 on dark and the deep amber
     * #E37400 on light (the amber the delayed/agency rows use), red the pastel #F28B82 on dark and #D93025 on light.
     * One color per label and theme: the shield, the dot and the word on the page all use it.
     */
    fun levelArgb(l: ShownLevel, dark: Boolean): Int = when (l) {
        ShownLevel.LOW -> if (dark) SheetPalette.EtaGreenDark.toArgb() else SheetPalette.EtaGreenLight.toArgb()
        ShownLevel.MODERATE -> if (dark) 0xFFFDD663.toInt() else 0xFFE37400.toInt()
        ShownLevel.HIGH -> if (dark) 0xFFF28B82.toInt() else 0xFFD93025.toInt()
    }

    /**
     * The color of a level word on the page and the sheet row, the way the sheet tints "Open", "Closes soon" and
     * "Closed": green, amber and red, each at least 3:1 on the info card in
     * both themes. [levelArgb] stays the old shield's.
     */
    fun levelTintArgb(l: ShownLevel, dark: Boolean): Int = when (l) {
        ShownLevel.LOW -> if (dark) 0xFF6DD58C.toInt() else 0xFF2B7F3F.toInt()
        ShownLevel.MODERATE -> if (dark) 0xFFFFBB29.toInt() else 0xFF9F6108.toInt()
        ShownLevel.HIGH -> if (dark) 0xFFF2B8B5.toInt() else 0xFFB3261E.toInt()
    }

    /** The glyph knocked into the shield: the sheet's dark ink on the pastel dark-theme shields, white on the deep light-theme ones. */
    fun glyphArgb(dark: Boolean): Int = if (dark) 0xFF202124.toInt() else 0xFFFFFFFF.toInt()

    /** The page's place line ("Liberty · London"), or the one part that exists. */
    fun placeLine(placeName: String, cityName: String): String =
        listOf(placeName, cityName).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" · ")

    /** Vehicle crime (theft of/from a vehicle) is elevated when it has a notice. */
    fun parkingElevated(a: SafetyAssessment?): Boolean =
        a?.notices?.any { it.category == SafetyCategory.VEHICLE } == true

    /** Categories the source has figures for: counted or with a per-100k rate (rates-only has no count to print). */
    fun visibleCategories(a: SafetyAssessment): List<SafetyCategory> =
        SafetyCategory.entries.filter { a.counts[it] != null || a.ratesPer100k[it] != null }

    /** City/country figures need the area disclaimer, never the "near this spot" one. */
    fun usesAreaDisclaimer(a: SafetyAssessment): Boolean =
        a.tier == SafetyTier.CITY || a.tier == SafetyTier.COUNTRY

    /** A neighborhood-tier figure is a whole community's 12-month total: it gets its own caption, never the "near this spot" one. */
    fun usesHoodDisclaimer(a: SafetyAssessment): Boolean = a.tier == SafetyTier.NEIGHBOURHOOD

    /** True when the unit's level is scored per square kilometer (no or few residents), so the page says so under the area name. */
    fun perAreaContext(a: SafetyAssessment): Boolean =
        a.tier == SafetyTier.NEIGHBOURHOOD && a.classification?.denominator == app.vela.core.safety.Denominator.AREA

    /** "6 pm to 9 pm (34% of reports that give a time)". Extra detail only; it never changes a level. */
    fun busiestLine(b: BusiestHours, words: SafetyWords = SafetyTexts.current()): String =
        words.busiest(b.startHour, (b.startHour + 3) % 24, (b.share * 100).roundToInt())
}

/** The open safety page's request: set by the place row or the route warning, drawn by [SafetyHost]. */
object SafetyOverlay {
    class Req(val assessment: SafetyAssessment, val placeName: String, val loc: LatLng, val placeIso: String? = null)
    var req by mutableStateOf<Req?>(null)
        private set
    fun show(a: SafetyAssessment, placeName: String, loc: LatLng, placeIso: String? = null) { req = Req(a, placeName, loc, placeIso) }
    fun dismiss() { req = null }
}

/** Mounted by PlaceOverlays (PlaceSheet.kt); draws the safety page above everything until dismissed. */
@Composable
fun SafetyHost() {
    val r = SafetyOverlay.req ?: return
    SafetyPage(r) { SafetyOverlay.dismiss() }
}

/** One request per place and gate (the repository caches by grid cell); null while gated or loading. */
@Composable
internal fun rememberSafety(loc: LatLng?, placeIso: String? = null, preferHood: Boolean = false, area: SheetArea? = null): SafetyReading? {
    // Keyed state, not produceState: produceState keeps the PREVIOUS place's answer until the new one arrives, which
    // would show place A's warning on place B.
    val allowed = SafetyNotes.allowed()
    var reading by androidx.compose.runtime.remember(loc?.lat, loc?.lng, SafetyNotes.on.value, preferHood, area) { mutableStateOf<SafetyReading?>(null) }
    androidx.compose.runtime.LaunchedEffect(loc?.lat, loc?.lng, allowed, placeIso, preferHood, area) {
        if (loc == null || !SafetyNotes.on.value) {
            reading = null
            return@LaunchedEffect
        }
        // Some sources take many seconds: until they answer, the row says what the phone knows.
        val meanwhile = launch {
            kotlinx.coroutines.delay(SafetyNotes.PATIENCE_MS)
            if (reading == null) reading = SafetyNotes.readOnPhone(loc, placeIso, preferHood, area)
        }
        val read = SafetyNotes.read(loc, placeIso, preferHood, area)
        meanwhile.cancel()
        // A row that is up stays up when the network goes: only a live answer may take it away.
        if (read != null || allowed) reading = read
    }
    return reading
}

/** The bundled Shield symbol's outline (Material Symbols, 960 viewport, y up negative): 640 wide and 800 tall. */
private const val SHIELD_PATH = "M467-85q-6-1-12-3-135-45-215-166.5T160-516v-189q0-25 14.5-45t37.5-29l240-90q14-5 28-5t28 5l240 90q23 9 37.5 29t14.5 45v189q0 140-80 261.5T505-88q-6 2-12 3t-13 1q-7 0-13-1Z"

/**
 * The label's shield, drawn as vector paths at the exact size (crisp at any density): the app's own shield silhouette
 * filled with the label color and a thin darker edge, a check inside for Low, a plain shield for Moderate and an
 * exclamation mark for High. No background shape, like the eco row's leaf.
 */
@Composable
internal fun SafetyShield(level: ShownLevel, dark: Boolean, modifier: Modifier = Modifier.size(26.dp)) {
    val fill = Color(SafetyUiLogic.levelArgb(level, dark))
    val edge = androidx.compose.ui.graphics.lerp(fill, Color.Black, 0.28f)
    val glyph = Color(SafetyUiLogic.glyphArgb(dark))
    val shield = androidx.compose.runtime.remember { androidx.compose.ui.graphics.vector.PathParser().parsePathString(SHIELD_PATH).toPath() }
    Canvas(modifier) {
        val pad = 20f // room for half the edge stroke, in path units
        val k = size.height / (800f + 2 * pad)
        withTransform({
            translate((size.width - (640f + 2 * pad) * k) / 2f, 0f)
            scale(k, k, Offset.Zero)
            translate(-160f + pad, 880f + pad)
        }) {
            drawPath(shield, fill)
            drawPath(shield, edge, style = Stroke(width = 28f, join = StrokeJoin.Round))
            val round = Stroke(width = 66f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            when (level) {
                ShownLevel.LOW -> drawPath(
                    Path().apply { moveTo(380f, -470f); lineTo(450f, -392f); lineTo(588f, -586f) },
                    glyph, style = round,
                )
                ShownLevel.MODERATE -> Unit
                ShownLevel.HIGH -> {
                    drawLine(glyph, Offset(480f, -650f), Offset(480f, -486f), strokeWidth = 76f, cap = StrokeCap.Round)
                    drawCircle(glyph, 42f, Offset(480f, -366f))
                }
            }
        }
    }
}

internal fun infoCardFill(dark: Boolean) = if (dark) SheetPalette.CardDark else Color(0xFFEFF5F6)

private val SAFETY_INFO_TEXT: androidx.compose.ui.text.TextStyle
    @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp)

/**
 * The one safety row, used on the place sheet and the route planner: the construction row's own metrics (26 dp sign,
 * 14 dp gap, 15 sp medium ink line, 13 sp gray line) with a trailing chevron. Only the shield carries the label color.
 */
@Composable
internal fun SafetyLevelRow(level: ShownLevel, title: String, sub: String, dark: Boolean, ink: Color, dim: Color, modifier: Modifier, card: Boolean = false, neutral: Boolean = false, onClick: () -> Unit) {
    val hitShape = if (card) RoundedCornerShape(16.dp) else RoundedCornerShape(8.dp)
    val desc = stringResource(R.string.safety_row_desc, title, sub)
    // The holographic barrier tape (SafetyTape) sits behind the place sheet's card on the row's worst state only; the planner's row never has it.
    val tape = card && SafetyTape.shows(level, neutral)
    val tapeBehind = if (tape) Modifier.safetyTape(dark, stringResource(R.string.safety_tape_text)) else Modifier
    val rowMod = if (card) {
        modifier.fillMaxWidth().clip(hitShape).background(infoCardFill(dark)).then(tapeBehind).heightIn(min = 53.dp)
            .dpadHighlight(hitShape).clickable(onClick = onClick).padding(horizontal = 16.dp)
    } else {
        modifier.fillMaxWidth().clip(hitShape).dpadHighlight(hitShape).clickable(onClick = onClick)
    }
    Row(
        rowMod.semantics(mergeDescendants = true) { contentDescription = desc },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The place sheet's info-row idiom: a 24 dp outline icon in the dim ink, the 15 sp info line (regular) in the
        // level color like Google's "Closed", the gray second line, a chevron. The word carries the level.
        // The shield always matches the title: the level's color, or dim for a row with no level.
        val shieldTint = if (neutral) dim else Color(SafetyUiLogic.levelTintArgb(level, dark))
        Icon(SymOutlined.Shield, contentDescription = null, tint = shieldTint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = if (card) 8.dp else 0.dp)) {
            val titleTint = if (tape) Color(SafetyTape.titleArgb(dark)) else if (neutral) ink else Color(SafetyUiLogic.levelTintArgb(level, dark))
            Text(title, style = SAFETY_INFO_TEXT, color = titleTint, maxLines = 2)
            Text(sub, style = SAFETY_INFO_TEXT.copy(fontSize = 13.sp, lineHeight = 18.sp), color = dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = Modifier.size(24.dp))
    }
}

private val AREA_WHOLE = setOf(SafetyArea.Scope.CITY, SafetyArea.Scope.REGION, SafetyArea.Scope.COUNTRY)

/** The place sheet's safety row (after the info group): every place or area with data shows one of the three labels; nothing without data. */
@Composable
internal fun SafetyPlaceRow(place: Place, dark: Boolean, ink: Color, dim: Color, travelCity: Boolean = false) {
    if (!SafetyNotes.on.value) return
    // The country the place itself reports (its country code, else its address) answers before the position does.
    val placeIso = androidx.compose.runtime.remember(place.countryCode, place.address) {
        place.countryCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 }
            ?: app.vela.core.safety.SafetyPlaceCountry.isoOf(place.address)
    }
    // An area sheet describes the area as a whole (city, country); a business, address or neighborhood keeps the tier under its pin.
    val kind = androidx.compose.runtime.remember(place, travelCity) { app.vela.core.area.AreaEffectiveKind.of(app.vela.core.area.AreaClassifier.classify(place), travelCity) }
    val scope = SafetyArea.scopeOf(kind)
    // Only an area's row reads the title, so a business whose name resolves a moment later is not looked up again.
    val area = if (scope == SafetyArea.Scope.PLACE) null else SheetArea(kind, place.name)
    val reading = rememberSafety(place.location, placeIso, SafetyArea.prefersHood(kind, place.category), area) ?: return
    val v = reading.view
    val level = v.level ?: return
    val title = stringResource(if (v.leveled) level.titleRes else R.string.safety_level_none)
    val sub = SafetyUiLogic.secondLine(v, place.name.takeIf { scope in AREA_WHOLE })
    SafetyLevelRow(level, title, sub, dark, ink, dim, Modifier.padding(horizontal = 4.dp).padding(top = 12.dp), card = true, neutral = !v.leveled) {
        SafetyOverlay.show(reading.assessment, place.name, place.location, placeIso)
    }
}

/**
 * The planner's row for the DESTINATION's area, under the incident rows in the same plain style. One assess per planned
 * destination (repository-cached, shared with the place row). Tap opens the safety page. Not drawn without data.
 * A "high crime along this walk" row is not built: it needs an assessment per sampled point of the walking line,
 * one network fetch per grid cell, which is not cheap enough for a row that draws while the route loads.
 */
@Composable
internal fun SafetyRouteWarning(dest: LatLng?, destName: String, dark: Boolean, modifier: Modifier = Modifier) {
    if (!SafetyNotes.on.value) return
    val reading = rememberSafety(dest) ?: return
    val v = reading.view
    val level = v.level ?: return
    if (dest == null) return
    val ink = if (dark) Color(0xFFE8EAED) else Color(0xFF202124)
    val dim = if (dark) Color(0xFFBDC1C6) else Color(0xFF5F6368)
    val title = stringResource(if (v.leveled) level.plannerTitleRes else R.string.safety_level_none)
    SafetyLevelRow(level, title, SafetyUiLogic.secondLine(v), dark, ink, dim, modifier, neutral = !v.leveled) { SafetyOverlay.show(reading.assessment, destName, dest) }
}

/**
 * The leading glyph of a category row (the app's bundled outline symbols), by the classifier's kind key first:
 * violence = warning triangle, robbery = person, break and enter = house, theft from the person = banknote,
 * general theft = bag, vehicle = car, bike = bicycle, weapons = shield. A kind with no key falls back to its category,
 * then to the neutral shield (never the house, which means break and enter).
 */
internal fun categoryIcon(key: String?, cat: SafetyCategory?): ImageVector = when (key ?: cat?.key) {
    "violence" -> SymOutlined.Warning
    "robbery" -> SymOutlined.Person
    "break_enter" -> SymOutlined.Home
    "theft_person" -> SymOutlined.LocalAtm
    "theft" -> SymOutlined.Luggage
    "vehicle" -> SymOutlined.DirectionsCar
    "bike" -> SymOutlined.DirectionsBike
    else -> SymOutlined.Shield
}

/**
 * A group of rows on the page itself, the way Google's full-screen list pages (Settings) set theirs: no card, no tint,
 * the rows straight on the page color. (The tinted card is the place sheet's; on a page it read as a foreign color.)
 */
@Composable
private fun SafetyGroup(@Suppress("UNUSED_PARAMETER") dark: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), content = content)
}

/** The thin divider between rows of a group, inset past the 24 dp glyph. */
@Composable
private fun SafetyDivider(dark: Boolean, dim: Color, inset: Dp = 52.dp) {
    HorizontalDivider(Modifier.padding(start = inset), thickness = 0.5.dp, color = SheetPalette.divider(dark, dim))
}

/** A section heading: the theme's title-medium (16 sp medium), as the Settings page's group headings. */
@Composable
private fun SafetySectionTitle(text: String, ink: Color) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = ink, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp))
}

/** A single row of text with a leading glyph, for the busiest-hours and parking notes. */
@Composable
private fun SafetyNoteRow(icon: ImageVector, tint: Color, text: String, dark: Boolean, ink: Color) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = ink, modifier = Modifier.weight(1f))
    }
}

/** One category row of the page: glyph, name, level label, optional expand chevron, and counts/comparison line. */
@Composable
private fun SafetyFigureRow(f: SafetyFigure, periodPhrase: String, dark: Boolean, ink: Color, dim: Color, open: Boolean = false, onToggle: (() -> Unit)? = null) {
    val t = MaterialTheme.typography
    // 14 dp above and below: Google's two-line Settings row is 72 dp pitch (24 dp title + 20 dp second line + 2 x 14 dp).
    val shape = RoundedCornerShape(8.dp)
    val expandable = onToggle != null && f.detail != null
    val tap = if (expandable) Modifier.clip(shape).dpadHighlight(shape).clickable(onClick = onToggle!!).semantics(mergeDescendants = true) {} else Modifier
    Row(Modifier.fillMaxWidth().then(tap).padding(vertical = 14.dp), verticalAlignment = Alignment.Top) {
        // Plain outline icon in the dim ink, like Google's Settings icons; only the level word carries the level color.
        Icon(categoryIcon(f.key, f.category), contentDescription = null, tint = dim, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.name ?: f.category?.let { SafetyTexts.current().kindTitle(it.key, it.headline) }.orEmpty(), style = t.bodyLarge, color = ink, modifier = Modifier.weight(1f))
                // A row with a comparison leaves its level out: "Moderate" over "above the average" reads as two answers to one question.
                // The level word at body size in Google's status color: no dot, no bold, no oversized colored word.
                f.level?.takeIf { f.comparison == null }?.let { l -> Text(stringResource(l.wordRes), style = t.bodyLarge, color = Color(SafetyUiLogic.levelTintArgb(l, dark)), modifier = Modifier.padding(start = 12.dp)) }
                if (expandable) {
                    Icon(
                        if (open) Sym.ExpandLess else Sym.ExpandMore,
                        contentDescription = null,
                        tint = dim,
                        modifier = Modifier.padding(start = 4.dp).size(20.dp),
                    )
                }
            }
            val counts = f.comparison ?: f.line ?: SafetyUiLogic.countsLine(f, periodPhrase)
            if (counts.isNotEmpty()) Text(counts, style = t.bodyMedium, color = dim)
            if (f.detail != null) {
                AnimatedVisibility(
                    open,
                    enter = fadeIn(tween(150)) + expandVertically(tween(180)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
                ) {
                    Text(f.detail, style = t.bodyMedium, color = dim, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/**
 * The safety page: a full-height page in the "Your visits" style (title bar with back, scrolling body): the area name,
 * one row per category with data (worst first, each with its comparison, or its level where there is none), the busiest hours, the parking note, recent
 * incidents and a dim caption with the source and the months covered. Categories the source does not record are absent,
 * never a placeholder; those it records but leaves out of the level sit under "Not used in the rating".
 */
@Composable
private fun SafetyPage(req: SafetyOverlay.Req, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    app.vela.ui.map.CoversWholeMap() // docs/dpad.md, map keys
    val dark = isAppInDarkTheme()
    // #E3E3E3 / #ABABAB on #131314, #1F1F1F / #5E5E5E on white.
    val ink = if (dark) SheetPalette.InkDark else SheetPalette.PageInkLight
    val dim = if (dark) SheetPalette.DimDark else SheetPalette.PageDimLight
    val bg = if (dark) SheetPalette.Dark else SheetPalette.Light
    val sub = dim
    var a by androidx.compose.runtime.remember(req) { mutableStateOf(req.assessment) }
    val live = SafetyNotes.allowed()
    androidx.compose.runtime.LaunchedEffect(req, live) { if (live) SafetyNotes.details(req.assessment, req.loc, req.placeIso)?.let { a = it } }
    val v = androidx.compose.runtime.remember(a) { SafetyUiLogic.view(a) }
    var recent by androidx.compose.runtime.remember(req.loc.lat, req.loc.lng) { mutableStateOf<List<RecentIncident>>(emptyList()) }
    var aboutOpen by androidx.compose.runtime.remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(req.loc.lat, req.loc.lng) { recent = SafetyNotes.recent(req.loc) }
    Surface(Modifier.fillMaxSize().coversMap(), color = bg, contentColor = ink) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.safety_back), tint = ink)
                }
                Text(
                    stringResource(R.string.safety_title), style = MaterialTheme.typography.titleLarge, color = ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { aboutOpen = true }) {
                    Icon(SymOutlined.Info, contentDescription = stringResource(R.string.safety_about_title), tint = dim)
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding()) {
                val name = v?.model?.heading ?: if (v != null && (v.classified || a.tier != SafetyTier.POINT)) v.area else SafetyUiLogic.placeLine(req.placeName, a.cityName)
                if (name.isNotEmpty()) Text(name, style = MaterialTheme.typography.titleMedium, color = ink, modifier = Modifier.padding(top = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                v?.model?.subheading?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                v?.level?.takeIf { v.leveled }?.let { level ->
                    Text(stringResource(level.titleRes), style = MaterialTheme.typography.titleMedium, color = Color(SafetyUiLogic.levelTintArgb(level, dark)), modifier = Modifier.padding(top = 4.dp))
                }
                if (SafetyUiLogic.perAreaContext(a)) Text(stringResource(R.string.safety_per_area_context), style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 4.dp))
                v?.model?.scaleNote?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 4.dp)) }
                val figures = v?.figures.orEmpty()
                val period = v?.periodPhrase.orEmpty()
                var openKey by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
                if (figures.any { it.included }) SafetyGroup(dark, Modifier.padding(top = 8.dp)) {
                    figures.filter { it.included }.forEach { f ->
                        SafetyFigureRow(f, period, dark, ink, dim, openKey == f.name, { openKey = if (openKey == f.name) null else f.name })
                    }
                }
                if (figures.any { !it.included }) {
                    SafetySectionTitle(stringResource(R.string.safety_not_counted), sub)
                    SafetyGroup(dark) {
                        figures.filter { !it.included }.forEach { f ->
                            SafetyFigureRow(f, period, dark, ink, dim, openKey == f.name, { openKey = if (openKey == f.name) null else f.name })
                        }
                    }
                }
                // Only when the page shows this source's counts, not a whole area's figures in their place.
                SafetyUiLogic.partialKinds(a)?.takeIf { v?.model == null || v.model.scope == FigureScope.POINT }?.let {
                    Text(stringResource(R.string.safety_partial_counts, it), style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 8.dp))
                }
                a.busiest?.let { b ->
                    SafetySectionTitle(stringResource(R.string.safety_busiest_title), ink)
                    SafetyGroup(dark) { SafetyNoteRow(SymOutlined.Schedule, sub, SafetyUiLogic.busiestLine(b), dark, ink) }
                }
                val vehicleFigure = v?.model?.elevated?.firstOrNull { it.category == SafetyCategory.VEHICLE && (it.ratio ?: Double.MAX_VALUE) >= app.vela.core.safety.SafetyPageModels.ABOVE_AVERAGE }
                if (if (v?.model != null) vehicleFigure != null else SafetyUiLogic.parkingElevated(a)) {
                    SafetyGroup(dark, Modifier.padding(top = 8.dp)) { SafetyNoteRow(SymOutlined.LocalParking, sub, stringResource(R.string.safety_parking_note), dark, ink) }
                }
                if (recent.isNotEmpty()) {
                    SafetySectionTitle(stringResource(R.string.safety_recent_title), ink)
                    SafetyGroup(dark) {
                        recent.take(20).forEachIndexed { i, r ->
                            if (i > 0) SafetyDivider(dark, dim, inset = 0.dp)
                            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                                Text(r.title.ifBlank { r.type }, style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val line = listOf(r.type, SafetyUiLogic.monthYear(r.timeIso)).filter { it.isNotBlank() }.joinToString(" · ")
                                if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, color = sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                val basis = v?.model?.basis
                if (basis != null && v?.model?.countsOnly == true) {
                    Text(basis, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 16.dp))
                }
                val sourceLabel = app.vela.core.safety.SourceNames.display(v?.model?.sourceName ?: a.attribution)
                val sourcePeriod = (v?.model?.sourcePeriod ?: a.classification?.monthsLabel?.ifBlank { null } ?: a.periodLabel).trim()
                val sourceLine = if (sourcePeriod.isNotEmpty()) {
                    stringResource(R.string.safety_period_source, sourceLabel, sourcePeriod)
                } else {
                    stringResource(R.string.safety_source_only, sourceLabel)
                }
                Text(sourceLine, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 24.dp))
                val disclaimer = when {
                    !v?.model?.caption.isNullOrEmpty() -> v?.model?.caption.orEmpty()
                    SafetyUiLogic.usesHoodDisclaimer(a) -> stringResource(R.string.safety_disclaimer_hood, a.areaName)
                    SafetyUiLogic.usesAreaDisclaimer(a) -> stringResource(R.string.safety_disclaimer_area, a.areaName)
                    else -> stringResource(R.string.safety_disclaimer)
                }
                Text(disclaimer, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 6.dp))
                val learnShape = RoundedCornerShape(8.dp)
                Text(
                    stringResource(R.string.safety_learn_more),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 6.dp, bottom = 24.dp)
                        .clip(learnShape)
                        .dpadHighlight(learnShape)
                        .clickable { aboutOpen = true }
                        .padding(vertical = 6.dp, horizontal = 2.dp),
                )
            }
        }
        if (aboutOpen) {
            val detailBasis = v?.model?.takeIf { !it.countsOnly }?.basis
                ?: stringResource(R.string.safety_about_default)
            app.vela.ui.VelaDialog(
                onDismissRequest = { aboutOpen = false },
                title = stringResource(R.string.safety_about_title),
                confirmText = stringResource(R.string.safety_about_ok),
                onConfirm = { aboutOpen = false },
                dismissText = "",
                onDismiss = { aboutOpen = false },
            ) {
                Column {
                    Text(detailBasis, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.safety_about_note), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
