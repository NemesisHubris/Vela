package app.vela.ui.place

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import app.vela.R
import app.vela.core.data.ClockFormat
import app.vela.core.safety.Comparison
import app.vela.core.safety.SafetyClassifier
import app.vela.core.safety.SafetyWords
import app.vela.ui.AppLocale
import java.text.NumberFormat
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** [SafetyWords] from the string resources, in the app's language. [string] and [plural] read them, so a test can read the XML instead. */
internal class SafetyTexts(
    private val locale: Locale,
    private val string: (Int, Array<out Any>) -> String,
    private val plural: (Int, Int, Array<out Any>) -> String,
) : SafetyWords {
    private fun s(@StringRes id: Int, vararg args: Any) = string(id, args)
    private fun p(@PluralsRes id: Int, n: Int, vararg args: Any) = plural(id, n, args)

    override fun kindTitle(key: String, name: String): String = KINDS[key]?.let { s(it.first) } ?: super.kindTitle(key, name)
    override fun kindNoun(key: String, plural: String): String = KINDS[key]?.let { s(it.second) } ?: super.kindNoun(key, plural)
    override fun areaWord(word: String): String = AREAS[word.lowercase(Locale.ROOT)]?.let { s(it) } ?: word

    override fun heading(areaWord: String, area: String): String = s(R.string.safety_heading, areaWord.replaceFirstChar { it.titlecase(locale) }, area)
    override fun aroundSpot(): String = s(R.string.safety_around_spot)

    /** The sources' labels are English: "2025", or "Nov 2025 to Oct 2026". Anything else is shown as it came. */
    override fun period(label: String): String {
        MONTH.matchEntire(label.trim())?.let { return month(it.groupValues[1], it.groupValues[2]) ?: label }
        val m = MONTHS.matchEntire(label.trim()) ?: return label
        val from = month(m.groupValues[1], m.groupValues[2]) ?: return label
        val to = month(m.groupValues[3], m.groupValues[4]) ?: return label
        return s(R.string.safety_month_range, from, to)
    }

    private fun month(name: String, year: String): String? {
        val m = ENGLISH_MONTHS.indexOf(name.take(3)) + 1
        return if (m < 1) null else month(YearMonth.of(year.toInt(), m))
    }

    /** "Nov 2026" in the app's language. */
    fun month(m: YearMonth): String {
        val pattern = runCatching { android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMM") }.getOrNull() ?: "MMM yyyy"
        return m.atDay(1).format(DateTimeFormatter.ofPattern(pattern, locale))
    }

    override fun periodYear(): String = s(R.string.safety_period_year)
    override fun periodIn(label: String): String = s(R.string.safety_period_in, period(label))
    override fun periodFrom(label: String): String = s(R.string.safety_period_from, period(label))

    override fun reports(n: Int): String = p(R.plurals.safety_reports, n, NumberFormat.getIntegerInstance(locale).format(n))
    override fun rate(rate: String): String = s(R.string.safety_rate, rate)

    override fun reference(name: String): String = when (name) {
        "the national average" -> s(R.string.safety_ref_national)
        "the city average" -> s(R.string.safety_ref_city)
        "the world median" -> s(R.string.safety_ref_world)
        else -> AVERAGE.matchEntire(name)?.let { s(R.string.safety_ref_average, it.groupValues[1]) } ?: name
    }

    override fun referenceRate(name: String, rate: String): String =
        s(R.string.safety_ref_rate, reference(name).removePrefix("the ").replaceFirstChar { it.titlecase(locale) }, rate)

    override fun comparison(step: Comparison, ref: String, times: Int): String = when (step) {
        Comparison.FAR_BELOW -> s(R.string.safety_cmp_far_below, ref)
        Comparison.QUARTER -> s(R.string.safety_cmp_quarter, ref)
        Comparison.THIRD -> s(R.string.safety_cmp_third, ref)
        Comparison.HALF -> s(R.string.safety_cmp_half, ref)
        Comparison.BELOW -> s(R.string.safety_cmp_below, ref)
        Comparison.CLOSE -> s(R.string.safety_cmp_close, ref)
        Comparison.ABOVE -> s(R.string.safety_cmp_above, ref)
        Comparison.TWICE -> s(R.string.safety_cmp_twice, ref)
        Comparison.TIMES -> s(R.string.safety_cmp_times, times, ref)
    }

    override fun aboveUsual(counts: String, city: String?, well: Boolean): String = when {
        city == null -> s(if (well) R.string.safety_well_above_usual else R.string.safety_above_usual, counts)
        else -> s(if (well) R.string.safety_well_above_usual_in else R.string.safety_above_usual_in, counts, city)
    }

    override fun mostly(first: String, second: String?): String =
        if (second == null) s(R.string.safety_mostly_one, first) else s(R.string.safety_mostly_two, first, second)
    override fun some(kind: String): String = s(R.string.safety_some, kind)
    override fun fewReports(): String = s(R.string.safety_few_reports)
    override fun lowFigures(): String = s(R.string.safety_low_figures)
    override fun allReported(): String = s(R.string.safety_noun_all)

    override fun wholeArea(areaWord: String, period: String): String =
        if (period.isBlank()) s(R.string.safety_whole_area, areaWord) else s(R.string.safety_whole_area_period, areaWord, period)
    override fun policeData(area: String): String = s(R.string.safety_police_data, area)
    override fun areaData(area: String): String = s(R.string.safety_area_data, area)

    override fun captionKinds(area: String): String = s(R.string.safety_disclaimer_area, area)
    override fun captionTotal(area: String): String = s(R.string.safety_disclaimer_total, area)
    override fun fewResidents(): String = s(R.string.safety_few_residents)
    override fun scaleSpot(city: String?): String = if (city == null) s(R.string.safety_scale_spot) else s(R.string.safety_scale_spot_city, city)
    override fun scaleArea(area: String, ref: String): String = s(R.string.safety_scale_area, area, ref)
    override fun basisCountry(area: String, rate: String, median: String): String = s(R.string.safety_basis_country, area, rate, median)
    override fun basisArea(area: String, ref: String): String = s(R.string.safety_basis_area, area, ref)

    override fun busiest(start: Int, end: Int, percent: Int): String = s(R.string.safety_busiest_line, hour(start), hour(end), percent)

    /** "18:00" or "6:00 PM", on the clock the phone is set to. */
    override fun hour(h: Int): String =
        java.time.LocalTime.of(h, 0).format(DateTimeFormatter.ofPattern(ClockFormat.pattern(locale = locale), locale))

    companion object {
        /** English until the application is attached, as in a unit test. */
        fun current(): SafetyWords = AppLocale.appResources?.let { r ->
            SafetyTexts(r.configuration.locales[0] ?: Locale.US, { id, a -> r.getString(id, *a) }, { id, n, a -> r.getQuantityString(id, n, *a) })
        } ?: SafetyWords.ENGLISH

        /** A kind's row title and its word inside a sentence, by the classifier's key. */
        private val KINDS = mapOf(
            "violence" to (R.string.safety_kind_violence to R.string.safety_noun_violence),
            "robbery" to (R.string.safety_kind_robbery to R.string.safety_noun_robbery),
            "break_enter" to (R.string.safety_kind_break_in to R.string.safety_noun_break_in),
            "theft_person" to (R.string.safety_kind_pickpocketing to R.string.safety_noun_pickpocketing),
            "vehicle" to (R.string.safety_kind_vehicle to R.string.safety_noun_vehicle),
            "bike" to (R.string.safety_kind_bike to R.string.safety_noun_bike),
            "weapons" to (R.string.safety_kind_weapons to R.string.safety_noun_weapons),
            SafetyClassifier.GENERAL_THEFT.key to (R.string.safety_kind_theft to R.string.safety_noun_theft),
            SafetyClassifier.ALL_OFFENSES.key to (R.string.safety_kind_all to R.string.safety_noun_all),
            SafetyWords.HOMICIDE to (R.string.safety_kind_homicide to R.string.safety_noun_homicide),
        )

        /** The words for kinds of area the tables use most. A word that is not here stays English. */
        private val AREAS = mapOf(
            "neighborhood" to R.string.safety_area_neighborhood, "city" to R.string.safety_area_city, "borough" to R.string.safety_area_borough,
            "commune" to R.string.safety_area_commune, "municipality" to R.string.safety_area_municipality, "region" to R.string.safety_area_region,
            "country" to R.string.safety_area_country, "province" to R.string.safety_area_province, "police district" to R.string.safety_area_police,
            "district" to R.string.safety_area_district, "county" to R.string.safety_area_county, "state" to R.string.safety_area_state,
            "metro area" to R.string.safety_area_metro, "prefecture" to R.string.safety_area_prefecture,
            "department" to R.string.safety_area_department, "canton" to R.string.safety_area_canton, "council area" to R.string.safety_area_council,
        )

        private val ENGLISH_MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        private val MONTH = Regex("([A-Z][a-z]{2,8}) (\\d{4})")
        private val MONTHS = Regex("([A-Z][a-z]{2,8}) (\\d{4}) to ([A-Z][a-z]{2,8}) (\\d{4})")
        private val AVERAGE = Regex("the (.+) average")
    }
}
