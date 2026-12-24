package app.vela.core.safety

import java.util.Locale

/**
 * The sentences and words the safety row and page are made of. The defaults are the US English the core and its tests read; the app
 * overrides every one with a string resource, so a translation never has to touch the page model. Names of areas and sources are data.
 */
interface SafetyWords {
    /** The row title of a kind; [key] is the classifier's, [name] the source's own word for a key nobody knows. */
    fun kindTitle(key: String, name: String): String = SafetyLabels.kindTitle(key, name)

    /** The kind inside a sentence ("mostly robberies and car crime"). */
    fun kindNoun(key: String, plural: String): String = if (key == HOMICIDE) "homicides" else SafetyClassifier.kind(key)?.plural ?: plural

    /** The kind of area a figure covers, lower case, from its English word ("police district"). */
    fun areaWord(word: String): String = word

    fun heading(areaWord: String, area: String): String = "${areaWord.replaceFirstChar { it.uppercase() }}: $area"
    fun aroundSpot(): String = "Around this spot"

    /** A source's period as people read it: a year, or "Nov 2025 to Oct 2026". */
    fun period(label: String): String = label
    fun periodYear(): String = "in the past 12 months"
    fun periodIn(label: String): String = "in ${period(label)}"
    fun periodFrom(label: String): String = "from ${period(label)}"

    fun reports(n: Int): String = if (n == 1) "1 report" else String.format(Locale.US, "%,d reports", n)
    fun rate(rate: String): String = "$rate per 100,000 people"

    /** What figures are compared with, inside a sentence, from the classifier's English ("the US average"). */
    fun reference(name: String): String = name

    /** The opened row's own line for the reference's figure: "US average 360". */
    fun referenceRate(name: String, rate: String): String = "${reference(name).removePrefix("the ").replaceFirstChar { it.uppercase() }} $rate"

    /** The comparison for a ratio to [ref], already through [reference]; [times] is the rounded ratio, read by [Comparison.TIMES] only. */
    fun comparison(step: Comparison, ref: String, times: Int): String = when (step) {
        Comparison.FAR_BELOW -> "Far below $ref"
        Comparison.QUARTER -> "About a quarter of $ref"
        Comparison.THIRD -> "About a third of $ref"
        Comparison.HALF -> "About half $ref"
        Comparison.BELOW -> "Below $ref"
        Comparison.CLOSE -> "Close to $ref"
        Comparison.ABOVE -> "Above $ref"
        Comparison.TWICE -> "About twice $ref"
        Comparison.TIMES -> "About $times times $ref"
    }

    /** A circle's [counts] that stand out in [city]; null = no city to name. */
    fun aboveUsual(counts: String, city: String?, well: Boolean): String =
        "$counts, ${if (well) "well " else ""}above the usual number" + (city?.let { " for $it" } ?: "")

    fun mostly(first: String, second: String?): String = if (second == null) "mostly $first" else "mostly $first and $second"
    fun some(kind: String): String = "some $kind"
    fun fewReports(): String = "few reports of any kind"
    fun lowFigures(): String = "low figures for every kind"
    fun allReported(): String = "all reported crime"

    /** [period] is blank when the source names none. */
    fun wholeArea(areaWord: String, period: String): String = "figure for the whole $areaWord" + (if (period.isBlank()) "" else ", $period")
    fun policeData(area: String): String = "$area police data"
    fun areaData(area: String): String = "$area data"

    fun captionKinds(area: String): String = "These figures cover all of $area, not this spot. A kind of crime that is not listed is not published for $area."
    fun captionTotal(area: String): String = "These figures cover all of $area, not this spot. The source publishes one total for all reported crime."
    fun fewResidents(): String = "Few people live here compared with the number who work or visit, so this page shows report counts and no comparison with an average."

    /** Why the level and the lines under it can point different ways: for a circle, with the [city] its counts are held against. */
    fun scaleSpot(city: String?): String =
        "The level uses one scale for every country. The lines below compare this spot with " + (city?.let { "the usual number for $it." } ?: "the area around it.") +
            " Fewer, Typical and More on the map compare it with the streets nearby."

    /** The same for a whole area read against [ref]. */
    fun scaleArea(area: String, ref: String): String = "The level uses one scale for every country. The lines below compare $area with $ref."

    fun basisCountry(area: String, rate: String, median: String): String =
        "The rating for $area uses its homicide rate: $rate per 100,000 people. The middle value for all countries is $median."
    fun basisArea(area: String, ref: String): String =
        "Every place is rated on one scale from Low to High, the same one the map uses. The line under each kind of crime compares $area with $ref. " +
            "A place can be rated Low and still be above that average."

    fun busiest(start: Int, end: Int, percent: Int): String = "${hour(start)} to ${hour(end)} ($percent% of reports that give a time)"
    fun hour(h: Int): String = BusiestHours.hour12(h)

    companion object {
        /** The key of the country page's first row, which the classifier has no kind for. */
        const val HOMICIDE = "homicide"
        val ENGLISH = object : SafetyWords {}
    }
}

/** How a figure stands to its reference. A step is a range of ratios, so its words say "about". */
enum class Comparison {
    FAR_BELOW, QUARTER, THIRD, HALF, BELOW, CLOSE, ABOVE, TWICE, TIMES;

    companion object {
        fun of(ratio: Double): Comparison = when {
            ratio < 0.15 -> FAR_BELOW
            ratio < 0.29 -> QUARTER
            ratio < 0.42 -> THIRD
            ratio < 0.6 -> HALF
            ratio < SafetyPageModels.BELOW_AVERAGE -> BELOW
            ratio < SafetyPageModels.ABOVE_AVERAGE -> CLOSE
            ratio < 1.7 -> ABOVE
            ratio < SafetyPageModels.MULTIPLIER_RATIO -> TWICE
            else -> TIMES
        }
    }
}
