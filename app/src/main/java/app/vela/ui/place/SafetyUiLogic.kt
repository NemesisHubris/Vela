package app.vela.ui.place

import androidx.annotation.StringRes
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
import kotlin.math.roundToInt

/** The three labels a place can wear (an absolute scale; there is no "typical"). Null in the logic means no data for the place. */
enum class ShownLevel(@StringRes val titleRes: Int, @StringRes val plannerTitleRes: Int, @StringRes val wordRes: Int) {
    LOW(R.string.safety_level_low, R.string.safety_planner_low, R.string.safety_word_low),
    MODERATE(R.string.safety_level_moderate, R.string.safety_planner_moderate, R.string.safety_word_moderate),
    HIGH(R.string.safety_level_high, R.string.safety_planner_high, R.string.safety_word_high),
}

/**
 * One category line of the safety page. [level] null = the source gave a count but nothing to label it with. [included] false = shown
 * but not counted in the level.
 */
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
    /**
     * The core model the row and the page both read (heading, caption, source, basis, elevated kinds); null for an unclassified
     * assessment.
     */
    val model: SafetyPageModel? = null,
    /**
     * False when nothing rates the figures (a country with no homicide rate to anchor the scale): the sheet row shows no level word and
     * a neutral title.
     */
    val leveled: Boolean = true,
)

/** Pure drawing decisions for the safety surfaces, so unit tests cover them without Compose. */
object SafetyUiLogic {
    // The fallback thresholds rate a place only when its assessment carries no label from the classifier.

    /** At or under 0.6 of the base: a clear 40% below, so green is never given for a marginal dip. */
    const val FALLBACK_LOW_MAX = 0.6

    /** At or over 2.5 of the base: more than twice it, so red is kept for a place that clearly stands out. */
    const val FALLBACK_HIGH_MIN = 2.5

    /** The fallback label for a ratio to the base; everything between low and high is the middle label. */
    fun fallbackLevel(ratio: Double): ShownLevel = when {
        ratio <= FALLBACK_LOW_MAX -> ShownLevel.LOW
        ratio >= FALLBACK_HIGH_MIN -> ShownLevel.HIGH
        else -> ShownLevel.MODERATE
    }

    /**
     * The view of an assessment: the classifier's when it carries one, else one worked out from its notices. Null when nothing is
     * known.
     */
    fun view(a: SafetyAssessment?, words: SafetyWords = SafetyTexts.current()): SafetyView? = when {
        a == null -> null
        a.classification != null -> classifiedView(a, words)
        else -> fallbackView(a, words)
    }

    private fun fallbackView(a: SafetyAssessment, words: SafetyWords): SafetyView {
        val figures = visibleCategories(a).map { category ->
            val ratio = a.notices.firstOrNull { it.category == category }?.ratio
            SafetyFigure(category, a.counts[category], a.ratesPer100k[category], ratio, ratio?.let(::fallbackLevel))
        }.sortedWith(compareByDescending<SafetyFigure> { it.ratio ?: -1.0 }.thenByDescending { it.count ?: 0 })
        val unit = if (a.tier == SafetyTier.POINT) "" else a.areaName
        val nearby = a.tier == SafetyTier.POINT || a.tier == SafetyTier.NEIGHBOURHOOD
        val level = a.notices.maxOfOrNull { it.ratio }?.let(::fallbackLevel)
        // A bundled area table's figures with no classifier label (its country has no homicide anchor) and every count under the notice
        // minimum: they show under the neutral "Crime reports" title, never as no data and never as a level.
        val unrated = level == null && a.areaSource != null && a.counts.isNotEmpty()
        return SafetyView(
            level = if (unrated) ShownLevel.LOW else level,
            area = unit.ifBlank { a.cityName },
            figures = figures,
            periodPhrase = SafetyPageModels.periodText(a.periodLabel, if (nearby) FigureScope.POINT else FigureScope.CITY, words),
            tier = a.tier,
            leveled = !unrated,
        )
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
        val model = SafetyPageModels.of(a, words) ?: return null
        val level = shown(model.level) ?: return null
        val figures = model.figures.map { figure ->
            SafetyFigure(
                category = figure.category,
                count = figure.count,
                ratePer100k = figure.ratePer100k,
                ratio = null,
                level = figure.level?.let(::shown),
                included = figure.included,
                name = figure.name,
                noun = figure.noun,
                line = figure.line,
                key = figure.key,
                comparison = figure.comparison,
                detail = figure.detail,
            )
        }
        return SafetyView(
            level = level,
            area = model.area.ifBlank { a.cityName },
            figures = figures,
            periodPhrase = model.periodText,
            classified = true,
            kinds = model.kinds,
            tier = model.tier,
            model = model,
        )
    }

    /** The months as the sources' own period labels write them. */
    private val MONTH_NAMES = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** "2026-11-28T05:00:00.000Z" -> "Nov 2026"; blank when it does not read as a date. */
    fun monthYear(iso: String, words: SafetyWords = SafetyTexts.current()): String {
        val date = iso.trim()
        if (date.length < 7 || date[4] != '-') return ""
        val year = date.substring(0, 4)
        val month = date.substring(5, 7).toIntOrNull()
        if (year.toIntOrNull() == null || month !in 1..12) return ""
        return words.period("${MONTH_NAMES[month!! - 1]} $year")
    }

    /** One kind is "mostly X" alone when it makes up at least this share of the reports counted in the level. */
    const val DOMINANT_SHARE = 0.6

    /**
     * In a low area a kind is named ("some X") only when it is at least this share of the reports, at least twice the next, and at
     * least [STAND_OUT_MIN] reports.
     */
    const val STAND_OUT_SHARE = 0.5

    /** See [STAND_OUT_SHARE]. */
    const val STAND_OUT_MIN = 10

    private fun noun(f: SafetyFigure, words: SafetyWords): String = f.noun ?: f.category?.let { words.kindNoun(it.key, it.noun) } ?: ""

    private fun weight(f: SafetyFigure): Double = f.count?.toDouble() ?: f.ratePer100k ?: 0.0

    /**
     * The kinds phrase of the second line, from the figures counted in the level: "mostly assaults and robberies", "mostly car
     * break-ins", "some car break-ins", "few reports of any kind"; null when a raised area has nothing to name.
     */
    fun kindsText(figures: List<SafetyFigure>, level: ShownLevel, words: SafetyWords = SafetyTexts.current()): String? {
        val ranked = figures.filter { it.included && weight(it) > 0 }.sortedByDescending(::weight)
        val top = ranked.getOrNull(0) ?: return if (level == ShownLevel.LOW) words.fewReports() else null
        val second = ranked.getOrNull(1)
        val share = weight(top) / ranked.sumOf { weight(it) }
        if (level == ShownLevel.LOW) {
            val standsOut = share >= STAND_OUT_SHARE && weight(top) >= STAND_OUT_MIN &&
                (second == null || weight(top) >= 2 * weight(second))
            return if (standsOut) words.some(noun(top, words)) else words.fewReports()
        }
        val alone = second == null || share >= DOMINANT_SHARE
        return words.mostly(noun(top, words), if (alone) null else noun(second, words))
    }

    /**
     * What a figure stands for when it covers a whole country, or a whole city with no kinds to name: "figure for the whole country,
     * 2023". [period] is the country figure's year.
     */
    fun figureLine(
        tier: SafetyTier?, level: ShownLevel?, hasKinds: Boolean = false, scopeWord: String? = null, period: String = "",
        words: SafetyWords = SafetyTexts.current(),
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
        val model = v.model
        // A table with only an all-offenses total names no kind and never the "<area> data" wording: "Ontario · all reported crime".
        if (model?.totalsOnly == true) return line(v.area, named)
        // Canada's police-service and province levels name the level they used: "Halifax police data", "Ontario data".
        if (model?.scope == FigureScope.POLICE) {
            // A name that already says police ("Peel Regional Police") does not say it twice.
            val saysPolice = v.area.contains("police", ignoreCase = true)
            return line(if (saysPolice) words.areaData(v.area) else words.policeData(v.area), named)
        }
        if (model?.scope == FigureScope.PROVINCE) return line(words.areaData(v.area), named)
        if (!v.leveled) return line(v.area, named)
        val hasKinds = named != null && v.level != ShownLevel.LOW
        val scopeWord = model?.scopeWord?.takeIf { it.isNotEmpty() }
        val kinds = figureLine(v.tier, v.level, hasKinds, scopeWord, model?.sourcePeriod.orEmpty(), words) ?: named
        // An area sheet whose title already says the area ("Paris") leaves it out of the line, unless nothing else is left to say.
        val titleSaysArea = !sheetTitle.isNullOrBlank() && !kinds.isNullOrBlank() && AdminNames.sameName(v.area, sheetTitle)
        return line(v.area.takeUnless { titleSaysArea }, kinds)
    }

    /** The counts line under a category: "268 reports in the past 12 months", "1 report", or the per-100k rate for a rates-only source. */
    fun countsLine(f: SafetyFigure, periodPhrase: String, words: SafetyWords = SafetyTexts.current()): String = when {
        f.count != null -> words.reports(f.count) + if (periodPhrase.isNotBlank()) " $periodPhrase" else ""
        f.ratePer100k != null -> words.rate(SafetyScorer.ratioText(f.ratePer100k))
        else -> ""
    }

    /**
     * The color of a level's shield and word on the page and the sheet row, the way the sheet tints "Open", "Closes soon" and
     * "Closed": green, amber and red, each at least 3:1 on the info card in both themes.
     */
    fun levelTintArgb(l: ShownLevel, dark: Boolean): Int = when (l) {
        ShownLevel.LOW -> if (dark) 0xFF6DD58C.toInt() else 0xFF2B7F3F.toInt()
        ShownLevel.MODERATE -> if (dark) 0xFFFFBB29.toInt() else 0xFF9F6108.toInt()
        ShownLevel.HIGH -> if (dark) 0xFFF2B8B5.toInt() else 0xFFB3261E.toInt()
    }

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
