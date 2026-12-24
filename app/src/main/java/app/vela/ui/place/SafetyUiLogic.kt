package app.vela.ui.place

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.toArgb
import app.vela.R
import app.vela.core.safety.AdminNames
import app.vela.core.safety.BusiestHours
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.Denominator
import app.vela.core.safety.FigureScope
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyPageModel
import app.vela.core.safety.SafetyPageModels
import app.vela.core.safety.SafetyScorer
import app.vela.core.safety.SafetyTier
import app.vela.core.safety.SafetyWords
import app.vela.ui.SheetPalette
import kotlin.math.roundToInt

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
    val model: SafetyPageModel? = null,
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
        val m = SafetyPageModels.of(a, words) ?: return null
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
            FigureScope.POLICE -> return line(if (v.area.contains("police", ignoreCase = true)) words.areaData(v.area) else words.policeData(v.area), named)
            FigureScope.PROVINCE -> return line(words.areaData(v.area), named)
            else -> {}
        }
        if (!v.leveled) return line(v.area, named)
        val kinds = figureLine(
            v.tier, v.level, named != null && v.level != ShownLevel.LOW, v.model?.scopeWord?.takeIf { it.isNotEmpty() }, v.model?.sourcePeriod.orEmpty(), words,
        ) ?: named
        // An area sheet whose title already says the area ("Paris") leaves it out of the line, unless nothing else is left to say.
        val area = if (!sheetTitle.isNullOrBlank() && !kinds.isNullOrBlank() && AdminNames.sameName(v.area, sheetTitle)) null else v.area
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
        a.tier == SafetyTier.NEIGHBOURHOOD && a.classification?.denominator == Denominator.AREA

    /** "6 pm to 9 pm (34% of reports that give a time)". Extra detail only; it never changes a level. */
    fun busiestLine(b: BusiestHours, words: SafetyWords = SafetyTexts.current()): String =
        words.busiest(b.startHour, (b.startHour + 3) % 24, (b.share * 100).roundToInt())
}
