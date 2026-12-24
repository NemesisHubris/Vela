package app.vela.core.safety

import java.util.Locale

/** What a page's figures cover: the pin's circle, a neighborhood table's unit, or a whole city, region or country. */
enum class FigureScope(val phrase: String) {
    POINT(""),
    NEIGHBOURHOOD("neighborhood"),
    CITY("city"),
    BOROUGH("borough"),
    COMMUNE("commune"),
    MUNICIPALITY("municipality"),
    REGION("region"),
    COUNTRY("country"),
    PROVINCE("province"),
    POLICE("police district"),
    ;

    /** True when the figures cover a whole area, not the place's own circle or neighborhood. */
    val coversWholeArea: Boolean get() = this != POINT && this != NEIGHBOURHOOD
}

/** One line of the safety page. */
data class PageFigure(
    val key: String,
    val category: SafetyCategory?,
    val name: String,
    val noun: String,
    val count: Int?,
    val ratePer100k: Double?,
    val level: CrimeLabel?,
    val included: Boolean,
    /** The finished counts text when the figure needs one of its own (a rate for a whole area); null = the UI's usual counts line. */
    val line: String? = null,
    /** The area's rate over the reference's; null = no reference for this kind (never invented). */
    val ratio: Double? = null,
    /** The reference's own rate per 100,000, when it has one. */
    val refValue: Double? = null,
    /** The plain comparison ("About half the US average"); null = the row shows [line] or the UI's counts line. */
    val comparison: String? = null,
    /** The exact numbers a row shows when opened ("170 per 100,000 in 2025 · 114 reports · US average 360"). */
    val detail: String? = null,
)

/**
 * Everything the safety row and the safety page say about one assessment, computed once from the same classified result so
 * the row and the page cannot disagree. [level] is the classifier's level for the place, the one the Safety map layer shades it with;
 * [elevated] are the counted rows that stand out, which the page's parking note reads.
 * [heading] ("Region: Ile-de-France") is null for a place's own circle or neighborhood; [caption] states what a whole-area figure covers
 * and is null for the circle and the neighborhood (the UI's own captions). [sourceName] and [sourcePeriod] name where the
 * figures shown came from, not where the level came from; [periodText] is the phrase after a count ("in 2024", "from Nov 2025 to Oct 2026").
 */
class SafetyPageModel(
    val level: CrimeLabel,
    val area: String,
    val tier: SafetyTier,
    val scope: FigureScope,
    val heading: String?,
    val figures: List<PageFigure>,
    val elevated: List<PageFigure>,
    val kinds: String?,
    val periodText: String,
    val sourceName: String,
    val sourcePeriod: String,
    val caption: String?,
    val basis: String?,
    /** "<Area> · <period>", set when any row carries a comparison. */
    val footnote: String? = null,
    /** The smaller second line under [heading] for a circle: the city the circle lies in. */
    val subheading: String? = null,
    /** True when the only figure is the all-offenses total (a table without kinds): the row's second line says so and no kind is named. */
    val totalsOnly: Boolean = false,
    /**
     * The noun the heading and the row use for the kind of area, lower case and translated: [FigureScope.phrase] unless the table's own
     * tier label names a finer one ("District").
     */
    val scopeWord: String = scope.phrase,
    /** Why the level and the lines under it differ, set when a reader would see them point different ways. */
    val scaleNote: String? = null,
    /** True when few people live in the area, so its rates mean nothing and the page shows counts: [basis] then says so. */
    val countsOnly: Boolean = false,
)

/** The rules and thresholds of the safety page, and the way in to its model ([of]). */
object SafetyPageModels {
    /** A ratio under this reads "Below" its reference. */
    const val BELOW_AVERAGE = 0.85

    /** A ratio from this up reads "Above" its reference. */
    const val ABOVE_AVERAGE = 1.2

    /**
     * Below this many residents a whole-district ratio (city, borough, municipality, region) is not read as a level: fitted on the
     * 12-city sweep, where Tokyo Chiyoda (about 69,000) and Seoul Jung-gu (about 117,000) are office districts whose per-resident ratio
     * read 4 to 11 times a national figure, and the smallest district that reads sensibly (Setagaya, about 930,000) sits far above.
     */
    const val MIN_RATIO_RESIDENTS = 150_000L

    /** A multiplier of a nationwide average from this ratio up is the claim the residents basis must carry. */
    const val MULTIPLIER_RATIO = 2.5

    /**
     * A unit inside a city (neighborhood, suburb, barrio, block) at this ratio or more is a daytime-population artifact (offices and
     * visitors over few residents), never a multiplier: counts only.
     */
    const val UNIT_RATIO_CAP = 10.0

    /** Tier nouns the page has its own wording for, so they never replace it. */
    private val NOT_A_LEVEL_NOUN = setOf("city", "point", "neighbourhood", "country")

    /** The start of a period that runs over months: "Nov 2025 to ". */
    private val MONTH_RANGE = Regex("^[A-Z][a-z]{2,8} \\d{4} to ")

    /** The model for a classified assessment; null while the assessment carries no label (the UI then uses its fallback). */
    fun of(assessment: SafetyAssessment, words: SafetyWords = SafetyWords.ENGLISH): SafetyPageModel? {
        val classification = assessment.classification ?: return null
        if (classification.label == CrimeLabel.NONE) return null
        return SafetyPageModelBuilder(assessment, classification, words).build()
    }

    /**
     * The words before " level" in a tier label ("district level" gives "district"); null for a label without that suffix or one the
     * city wording already says.
     */
    fun levelNounOf(tierLabel: String): String? {
        val label = tierLabel.trim()
        if (!label.endsWith(" level")) return null
        return label.removeSuffix(" level").trim().takeIf { it.isNotEmpty() && it !in NOT_A_LEVEL_NOUN }
    }

    /**
     * The plain heading word for a source's own tier noun: the police and statistics terms a person does not use become the ones they
     * do.
     */
    fun plainLevelNoun(noun: String): String = when (noun.lowercase()) {
        "police service" -> "police district"
        "territorial authority" -> "district"
        "metropolitan police area" -> "metro area"
        else -> noun
    }

    /**
     * The phrase after a count: a bare year is "in 2024", a month range "from Nov 2025 to Oct 2026", no label on a local tier a rolling
     * "in the past 12 months".
     */
    fun periodText(label: String, scope: FigureScope, words: SafetyWords = SafetyWords.ENGLISH): String {
        val period = label.trim()
        return when {
            period.isEmpty() -> if (scope.coversWholeArea) "" else words.periodYear()
            MONTH_RANGE.containsMatchIn(period) -> words.periodFrom(period)
            else -> words.periodIn(period)
        }
    }

    /** The resident count the figures imply (count over rate per 100,000) from the row with the most reports; null when no row has both. */
    fun impliedResidents(figures: List<PageFigure>): Long? {
        val largest = figures.filter { (it.count ?: 0) > 0 && (it.ratePer100k ?: 0.0) > 0.0 }.maxByOrNull { it.count!! } ?: return null
        return Math.round(largest.count!! * 100_000.0 / largest.ratePer100k!!)
    }

    /**
     * False for a whole-area scope (not a neighborhood or circle) whose implied residents are under [MIN_RATIO_RESIDENTS] while its top ratio is
     * [MULTIPLIER_RATIO] or more against a nationwide average (the reference's name says "national" or "average"): an office district's reports over
     * its few residents, never a multiplier. A reference that is the unit's own region (a territory's rate) and unknown residents keep the ratio.
     * Neighborhoods carry their own denominator rule.
     */
    fun ratioMeaningful(scope: FigureScope, residents: Long?, topRatio: Double?, refName: String): Boolean {
        if (scope == FigureScope.NEIGHBOURHOOD && topRatio != null && topRatio >= UNIT_RATIO_CAP) return false
        val district = scope.coversWholeArea && scope != FigureScope.COUNTRY
        if (!district || residents == null || topRatio == null) return true
        val nationwide = refName.contains("national", ignoreCase = true) || refName.contains("average", ignoreCase = true)
        return !(residents < MIN_RATIO_RESIDENTS && topRatio >= MULTIPLIER_RATIO && nationwide)
    }

    /**
     * A rate as it is: one decimal under 10, whole numbers under 1,000, a thousands separator above; never capped ("over 50" hid the
     * real figure).
     */
    fun rateText(rate: Double): String = when {
        rate < 10.0 -> SafetyScorer.ratioText(rate)
        else -> String.format(Locale.US, "%,d", Math.round(rate))
    }

    /** The plain comparison for a ratio to its reference ([ref] reads "the US average"), by [Comparison]. */
    fun comparisonText(ratio: Double, ref: String, words: SafetyWords = SafetyWords.ENGLISH): String =
        words.comparison(Comparison.of(ratio), words.reference(ref), Math.round(ratio).toInt())
}
