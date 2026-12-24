package app.vela.core.safety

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
}

/** One line of the safety page. [line] is the finished counts text when the figure needs one of its own (a rate for a whole area); null = the UI's usual counts line. */
class PageFigure(
    val key: String,
    val category: SafetyCategory?,
    val name: String,
    val noun: String,
    val count: Int?,
    val ratePer100k: Double?,
    val level: CrimeLabel?,
    val included: Boolean,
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
    /** The noun the heading and the row use for the kind of area, lower case and translated: [FigureScope.phrase] unless the table's own tier label names a finer one ("District"). */
    val scopeWord: String = scope.phrase,
    /** Why the level and the lines under it differ, set when a reader would see them point different ways. */
    val scaleNote: String? = null,
    /** True when few people live in the area, so its rates mean nothing and the page shows counts: [basis] then says so. */
    val countsOnly: Boolean = false,
)

object SafetyPageModels {
    /** The words before " level" in a tier label ("district level" gives "district"); null for a label without that suffix or one the city wording already says. */
    fun levelNounOf(tierLabel: String): String? =
        tierLabel.trim().takeIf { it.endsWith(" level") }?.removeSuffix(" level")?.trim()?.takeIf { it.isNotEmpty() && it !in setOf("city", "point", "neighbourhood", "country") }

    /** The plain heading word for a source's own tier noun: the police and statistics terms a person does not use become the ones they do. */
    fun plainLevelNoun(noun: String): String = when (noun.lowercase()) {
        "police service" -> "police district"
        "territorial authority" -> "district"
        "metropolitan police area" -> "metro area"
        else -> noun
    }

    /** The notice minimum for a kind that has no [SafetyCategory] of its own. */
    private const val TINY_COUNT = 15

    /** How the tier label of a unit inside a city starts. */
    private val INSIDE_CITY = listOf("suburb", "barrio", "block", "neighborhood", "ward")

    /** A ratio under this reads "Below" its reference. */
    const val BELOW_AVERAGE = 0.85

    /** A ratio from this up reads "Above" its reference. */
    const val ABOVE_AVERAGE = 1.2

    /** A counted figure that is not below its reference reads as "few reports" only under this count. */
    private const val FEW_REPORTS = 20

    private val MONTH_RANGE = Regex("^[A-Z][a-z]{2,8} \\d{4} to ")

    /** The phrase after a count: a bare year is "in 2024", a month range "from Nov 2025 to Oct 2026", no label on a local tier a rolling "in the past 12 months". */
    fun periodText(label: String, scope: FigureScope, words: SafetyWords = SafetyWords.ENGLISH): String {
        val l = label.trim()
        return when {
            l.isEmpty() -> if (scope == FigureScope.POINT || scope == FigureScope.NEIGHBOURHOOD) words.periodYear() else ""
            MONTH_RANGE.containsMatchIn(l) -> words.periodFrom(l)
            else -> words.periodIn(l)
        }
    }

    private fun excluded(cat: SafetyCategory) = cat == SafetyCategory.BIKE_THEFT || cat == SafetyCategory.WEAPONS

    /** Whether a borough's row rated the place: a live source may answer for all of Mexico City while the borough gives the level. */
    private fun isBorough(a: SafetyAssessment, c: CrimeClassification): Boolean =
        c.tier == SafetyTier.CITY && SafetyWorld.cityAt(a.center)?.let { it.borough && it.name == c.areaName } == true

    /** The model for a classified assessment; null while the assessment carries no label (the UI then uses its fallback). */
    fun of(a: SafetyAssessment, words: SafetyWords = SafetyWords.ENGLISH): SafetyPageModel? {
        val c = a.classification ?: return null
        if (c.label == CrimeLabel.NONE) return null
        val whole = a.wholeScope
        val countryRow = if (c.tier == SafetyTier.COUNTRY) SafetyWorld.countries().values.firstOrNull { it.name == c.areaName } else null
        val useCountry = c.tier == SafetyTier.COUNTRY && (whole != null || a.tier == SafetyTier.COUNTRY)
        val useClass = !useCountry && c.categories.isNotEmpty() &&
            !(a.tier == SafetyTier.POINT && whole == null && c.tier != SafetyTier.NEIGHBOURHOOD && a.counts.isNotEmpty())

        // An area with too few residents for a rate is rated by the city or country around it: that level is then named, not the area's.
        val ratedByOther = whole == null && a.areaName != c.areaName
        val tierLabel = when {
            ratedByOther && isBorough(a, c) -> "borough level"
            ratedByOther && a.areaSource != null -> c.tier.label
            else -> a.tierLabel
        }

        val scope: FigureScope = when {
            useCountry -> FigureScope.COUNTRY
            useClass && c.tier == SafetyTier.NEIGHBOURHOOD -> FigureScope.NEIGHBOURHOOD
            useClass && whole != null -> when (whole) {
                SafetyArea.Scope.REGION -> FigureScope.REGION
                SafetyArea.Scope.COUNTRY -> FigureScope.COUNTRY
                else -> FigureScope.CITY
            }
            useClass -> if (c.tier == SafetyTier.COUNTRY) FigureScope.COUNTRY else when {
                tierLabel.startsWith("borough") -> FigureScope.BOROUGH
                tierLabel.startsWith("province") -> FigureScope.PROVINCE
                tierLabel.startsWith("police") -> FigureScope.POLICE
                // A unit inside a city (Sydney suburb, Buenos Aires barrio, Tokyo block, Scottish ward) is never worded as the whole city.
                INSIDE_CITY.any { tierLabel.startsWith(it) } -> FigureScope.NEIGHBOURHOOD
                else -> FigureScope.CITY
            }
            else -> when (a.tier) {
                SafetyTier.POINT -> FigureScope.POINT
                SafetyTier.CITY -> if (tierLabel.startsWith("borough")) FigureScope.BOROUGH else FigureScope.CITY
                SafetyTier.COUNTRY -> FigureScope.COUNTRY
                SafetyTier.NEIGHBOURHOOD -> when {
                    "commune" in a.unitPhrase -> FigureScope.COMMUNE
                    "region" in a.unitPhrase -> FigureScope.REGION
                    "municipality" in a.unitPhrase -> FigureScope.MUNICIPALITY
                    else -> FigureScope.NEIGHBOURHOOD
                }
            }
        }

        // A whole-area table names its own level ("district level" reads "District: Lilongwe"), never the city wording.
        val levelNoun = if ((scope == FigureScope.CITY && !(useClass && whole != null)) || (scope == FigureScope.POLICE && !useCountry)) levelNounOf(tierLabel)?.let { plainLevelNoun(it) } else null
        val scopeWord = words.areaWord(levelNoun ?: scope.phrase)

        val rawArea = when {
            useCountry -> countryRow?.name ?: c.areaName
            useClass -> c.areaName
            scope == FigureScope.POINT -> a.cityName.ifBlank { c.areaName }
            else -> a.areaName.ifBlank { c.areaName }
        }
        val shownArea = AdminNames.display(rawArea, c.cityName ?: a.cityName).ifBlank { a.cityName }
        // A neighborhood table's unit is named with its city, so a unit that shares its name with a city elsewhere is not read as that city.
        val area = if (useClass && scope == FigureScope.NEIGHBOURHOOD) AdminNames.withCity(shownArea, c.cityName) else shownArea

        val figures: List<PageFigure> = when {
            useCountry -> countryFigures(countryRow, c, words)
            useClass -> c.categories.map { f ->
                val cat = SafetyCategory.entries.firstOrNull { it.key == f.key }
                PageFigure(f.key, cat, words.kindTitle(f.key, f.name), words.kindNoun(f.key, f.plural), f.count, f.ratePer100k, f.label.takeIf { f.included && it != CrimeLabel.NONE && !tiny(f.count, cat) }, f.included, ratio = f.ratio, refValue = f.refValue)
            }
            else -> assessFigures(a, words)
        }.filter { it.count != null || it.ratePer100k != null }

        val sourcePeriod = when {
            useCountry -> countryRow?.year?.toString() ?: c.monthsLabel
            useClass -> c.monthsLabel
            else -> a.periodLabel.ifBlank { a.dataYear?.toString() ?: "" }
        }
        val sourceName = when {
            useCountry -> SafetyWorld.sourceNameFor(countryRow?.iso2 ?: "")
            useClass -> c.sourceName.ifBlank { a.attribution }
            a.attribution == SafetyWorld.ATTRIBUTION ->
                SafetyWorld.cities.firstOrNull { it.name == a.areaName }?.iso2?.let { SafetyWorld.sourceNameFor(it) } ?: a.attribution
            else -> a.attribution
        }
        val period = periodText(sourcePeriod, scope, words)
        val lined = when {
            scope != FigureScope.POINT && scope != FigureScope.NEIGHBOURHOOD -> figures.map { withRateLine(it, period, words) }
            useClass -> figures
            else -> figures.map { withUsual(it, a, period, words) }
        }
        val refName = when {
            useCountry -> "the world median"
            useClass -> c.refName
            // A point figure counts reports in a 300 m circle: a whole city's average is another area basis and a late exposure lookup moves it, so a circle shows its counts, never a comparison.
            else -> ""
        }
        // A whole-area ratio over a district few people live in is a daytime-population artifact (offices, visitors), not a rate: counts only, no multiplier.
        val residentsBasis = impliedResidents(lined)
        val topRatio = lined.mapNotNull { it.ratio }.maxOrNull()
        val comparable = ratioMeaningful(scope, residentsBasis, topRatio, refName)
        val shaped = if (comparable) lined.map { withComparison(it, refName, period, words) } else lined.map { countsOnly(it, period, words) }
        val elevated = shaped.filter { f -> f.included && (f.level == CrimeLabel.HIGH || (!useClass && a.notices.any { it.category == f.category && it.level >= SafetyLevel.HIGH })) }
        val totalsOnly = useClass && shaped.isNotEmpty() && shaped.all { it.category == SafetyCategory.ALL_OFFENSES }
        val kinds = if (totalsOnly) words.allReported() else kindsFor(c.label, shaped, if (useClass) c else null, words).takeUnless { !useClass && c.label == CrimeLabel.LOW && a.partial.isNotEmpty() }
        val whole2 = scope != FigureScope.POINT && scope != FigureScope.NEIGHBOURHOOD
        val tier = when (scope) {
            FigureScope.POINT -> SafetyTier.POINT
            FigureScope.NEIGHBOURHOOD -> SafetyTier.NEIGHBOURHOOD
            FigureScope.COUNTRY -> SafetyTier.COUNTRY
            FigureScope.CITY, FigureScope.BOROUGH, FigureScope.PROVINCE, FigureScope.POLICE -> SafetyTier.CITY
            FigureScope.REGION -> if (useClass) SafetyTier.CITY else SafetyTier.NEIGHBOURHOOD
            FigureScope.COMMUNE, FigureScope.MUNICIPALITY -> SafetyTier.NEIGHBOURHOOD
        }
        return SafetyPageModel(
            level = c.label, area = area, tier = tier, scope = scope,
            heading = if (whole2) headingFor(scopeWord, area, words) else if (scope == FigureScope.POINT) words.aroundSpot() else null,
            subheading = if (scope == FigureScope.POINT) area.takeIf { it.isNotBlank() } else null,
            figures = shaped, elevated = elevated, kinds = kinds, periodText = period,
            sourceName = SourceNames.display(sourceName), sourcePeriod = words.period(sourcePeriod),
            caption = if (!whole2) null else if (totalsOnly) words.captionTotal(area) else words.captionKinds(area),
            basis = basisFor(scope, area, countryRow, refName.takeIf { shaped.any { f -> f.comparison != null } }, words) ?: words.fewResidents().takeIf { !comparable },
            totalsOnly = totalsOnly, scopeWord = scopeWord,
            scaleNote = scaleNote(c.label, scope, area, shaped, a, refName, words), countsOnly = !comparable,
            footnote = if (shaped.any { it.comparison != null }) listOf(area, words.period(sourcePeriod)).filter { it.isNotBlank() }.joinToString(" · ") else null,
        )
    }

    /** Below this many residents a whole-district ratio (city, borough, municipality, region) is not read as a level: fitted on the 12-city sweep, where Tokyo Chiyoda (about 69,000) and Seoul Jung-gu (about 117,000) are office districts whose per-resident ratio read 4 to 11 times a national figure, and the smallest district that reads sensibly (Setagaya, about 930,000) sits far above. */
    const val MIN_RATIO_RESIDENTS = 150_000L

    /** The resident count the figures imply (count over rate per 100,000) from the row with the most reports; null when no row has both. */
    fun impliedResidents(figures: List<PageFigure>): Long? {
        val f = figures.filter { (it.count ?: 0) > 0 && (it.ratePer100k ?: 0.0) > 0.0 }.maxByOrNull { it.count!! } ?: return null
        return Math.round(f.count!! * 100_000.0 / f.ratePer100k!!)
    }

    /** A multiplier of a nationwide average from this ratio up is the claim the residents basis must carry. */
    const val MULTIPLIER_RATIO = 2.5

    /** A unit inside a city (neighborhood, suburb, barrio, block) at this ratio or more is a daytime-population artifact (offices and visitors over few residents), never a multiplier: counts only. */
    const val UNIT_RATIO_CAP = 10.0

    /**
     * False for a whole-area scope (not a neighborhood or circle) whose implied residents are under [MIN_RATIO_RESIDENTS] while its top ratio is
     * [MULTIPLIER_RATIO] or more against a nationwide average (the reference's name says "national" or "average"): an office district's reports over
     * its few residents, never a multiplier. A reference that is the unit's own region (a territory's rate) and unknown residents keep the ratio.
     * Neighborhoods carry their own denominator rule.
     */
    fun ratioMeaningful(scope: FigureScope, residents: Long?, topRatio: Double?, refName: String): Boolean {
        if (scope == FigureScope.NEIGHBOURHOOD && topRatio != null && topRatio >= UNIT_RATIO_CAP) return false
        val whole = scope == FigureScope.CITY || scope == FigureScope.BOROUGH || scope == FigureScope.MUNICIPALITY || scope == FigureScope.REGION || scope == FigureScope.COMMUNE ||
            scope == FigureScope.PROVINCE || scope == FigureScope.POLICE
        if (!whole || residents == null || topRatio == null) return true
        val nationwide = refName.contains("national", ignoreCase = true) || refName.contains("average", ignoreCase = true)
        return !(residents < MIN_RATIO_RESIDENTS && topRatio >= MULTIPLIER_RATIO && nationwide)
    }

    /** A rate as it is: one decimal under 10, whole numbers under 1,000, a thousands separator above; never capped ("over 50" hid the real figure). */
    fun rateText(r: Double): String = when {
        r < 10.0 -> SafetyScorer.ratioText(r)
        else -> String.format(java.util.Locale.US, "%,d", Math.round(r))
    }

    /** The plain comparison for a ratio to its reference ([ref] reads "the US average"), by [Comparison]. */
    fun comparisonText(ratio: Double, ref: String, words: SafetyWords = SafetyWords.ENGLISH): String =
        words.comparison(Comparison.of(ratio), words.reference(ref), Math.round(ratio).toInt())

    /** "Region: Attica"; the name alone when it says what it is ("Police district 1"). */
    private fun headingFor(areaWord: String, area: String, words: SafetyWords): String =
        if (area.contains(areaWord, ignoreCase = true)) area else words.heading(areaWord, area)

    /** The city a circle's counts are held against; null when the source compares with the ground around the place. */
    private fun usualCity(a: SafetyAssessment): String? = a.usualFor.takeIf { it.isNotBlank() && !it.startsWith("the ") }

    /**
     * The sentence for a page whose level and lines seem to disagree, since the level follows one world scale and the lines a city or a country:
     * a circle with a kind above the usual under a level that is not High, or an area rated Low with a kind above its average, High with one
     * below it, or Moderate with one on either side.
     */
    private fun scaleNote(
        level: CrimeLabel, scope: FigureScope, area: String, figures: List<PageFigure>, a: SafetyAssessment, ref: String, words: SafetyWords,
    ): String? {
        if (scope == FigureScope.POINT) return words.scaleSpot(usualCity(a)).takeIf { level != CrimeLabel.HIGH && a.notices.any { n -> figures.any { it.category == n.category } } }
        val odd = figures.any { f ->
            val r = f.ratio.takeIf { f.comparison != null } ?: return@any false
            when (level) {
                CrimeLabel.LOW -> r >= ABOVE_AVERAGE
                CrimeLabel.MODERATE -> r < BELOW_AVERAGE || r >= ABOVE_AVERAGE
                CrimeLabel.HIGH -> r < BELOW_AVERAGE
                else -> false
            }
        }
        return if (odd) words.scaleArea(area, words.reference(ref)) else null
    }

    /** The figure without its rate: an office district's reports over its few residents are not a rate. */
    private fun countsOnly(f: PageFigure, period: String, words: SafetyWords): PageFigure {
        val n = f.count ?: return f
        return PageFigure(f.key, f.category, f.name, f.noun, n, null, f.level, f.included, listOf(words.reports(n), period).filter { it.isNotBlank() }.joinToString(" "), f.ratio)
    }

    /** Fewer reports than the kind's own notice minimum carry neither a level nor a comparison. */
    private fun tiny(count: Int?, cat: SafetyCategory?): Boolean = count != null && count < (cat?.minCount ?: TINY_COUNT)

    /** The comparison and the opened-row numbers for a figure that has a ratio and a reference name; the figure unchanged otherwise. */
    private fun withComparison(f: PageFigure, ref: String, period: String, words: SafetyWords): PageFigure {
        val r = f.ratio ?: return f
        if (ref.isBlank()) return f
        if (tiny(f.count, f.category)) return PageFigure(f.key, f.category, f.name, f.noun, f.count, f.ratePer100k, f.level, f.included, f.line)
        val parts = ArrayList<String>()
        f.ratePer100k?.let { parts += words.rate(rateText(it)) + (if (period.isNotBlank()) " $period" else "") }
        f.count?.let { parts += words.reports(it) + (if (f.ratePer100k == null && period.isNotBlank()) " $period" else "") }
        f.refValue?.let { parts += words.referenceRate(ref, rateText(it)) }
        return PageFigure(f.key, f.category, f.name, f.noun, f.count, f.ratePer100k, f.level, f.included, f.line, f.ratio, f.refValue, comparisonText(r, ref, words), parts.joinToString(" · "))
    }

    /** A whole-area figure with a rate reads "0.7 per 100,000 people in 2022" (with the count when the source has it). */
    private fun withRateLine(f: PageFigure, period: String, words: SafetyWords): PageFigure {
        val r = f.ratePer100k ?: return f
        val line = words.rate(rateText(r)) + (if (period.isNotBlank()) " $period" else "") +
            (f.count?.let { " · ${words.reports(it)}" } ?: "")
        return PageFigure(f.key, f.category, f.name, f.noun, f.count, f.ratePer100k, f.level, f.included, line, f.ratio, f.refValue)
    }

    /** The country's bundled figures: the homicide rate (the level's own basis) first, the offence rates the table has after it, never compared across countries. */
    private fun countryFigures(row: WorldCountry?, c: CrimeClassification, words: SafetyWords): List<PageFigure> {
        val out = ArrayList<PageFigure>()
        val h = row?.homicidePer100k ?: SafetyClassifier.homicide[row?.iso2 ?: c.areaName]
        if (h != null) out += PageFigure(SafetyWords.HOMICIDE, null, words.kindTitle(SafetyWords.HOMICIDE, "Homicide"), words.kindNoun(SafetyWords.HOMICIDE, "homicides"), null, h, c.label, true, ratio = h / SafetyClassifier.worldHomicide(), refValue = SafetyClassifier.worldHomicide())
        if (row != null) for ((cat, rate) in row.ratesPer100k) {
            if (cat == SafetyCategory.VIOLENCE && row.violenceIsHomicide) continue
            out += PageFigure(cat.key, cat, words.kindTitle(cat.key, cat.headline), words.kindNoun(cat.key, cat.noun), row.counts[cat], rate, null, false)
        }
        return out
    }

    /** A point or area source's own counts, the kinds that stand out first. They have no level: the source compares them with its own city, not on the common scale. */
    internal fun assessFigures(a: SafetyAssessment, words: SafetyWords = SafetyWords.ENGLISH): List<PageFigure> {
        val ratios = a.notices.associate { it.category to it.ratio }
        return SafetyCategory.entries.filter { a.counts[it] != null || a.ratesPer100k[it] != null }.map { cat ->
            val general = a.generalTheft && cat == SafetyCategory.THEFT_PERSON
            PageFigure(
                cat.key, cat, if (general) words.kindTitle(SafetyClassifier.GENERAL_THEFT.key, "Theft") else words.kindTitle(cat.key, cat.headline),
                if (general) words.kindNoun(SafetyClassifier.GENERAL_THEFT.key, "theft") else words.kindNoun(cat.key, cat.noun),
                a.counts[cat], a.ratesPer100k[cat], null, !excluded(cat), ratio = ratios[cat],
            )
        }.sortedWith(compareByDescending<PageFigure> { it.ratio ?: 0.0 }.thenByDescending { it.count ?: 0 })
    }

    /** The counts line of a kind with a notice also says that it stands out: "214 reports in the past 12 months, above the usual number for Toronto". */
    private fun withUsual(f: PageFigure, a: SafetyAssessment, period: String, words: SafetyWords): PageFigure {
        val notice = a.notices.firstOrNull { it.category == f.category } ?: return f
        val count = f.count ?: return f
        val counts = listOf(words.reports(count), period).filter { it.isNotBlank() }.joinToString(" ")
        val line = words.aboveUsual(counts, usualCity(a), well = notice.level >= SafetyLevel.HIGH)
        return PageFigure(f.key, f.category, f.name, f.noun, f.count, f.ratePer100k, null, f.included, line, f.ratio)
    }

    /**
     * The row's second-line kinds. A low area says "few reports of any kind" when the page lists few,
     * and "low figures for every kind" when every kind is below its average; a raised area names its main
     * kinds. Null when there is nothing honest to name.
     */
    private fun kindsFor(level: CrimeLabel, figures: List<PageFigure>, c: CrimeClassification?, words: SafetyWords): String? {
        if (level == CrimeLabel.LOW) {
            // A level of Low is on the common scale: a big city can have it with thousands of reports, which are not few.
            val counted = figures.filter { it.included }
            fun few(f: PageFigure) = (f.count ?: 0) < FEW_REPORTS && f.ratePer100k == null
            return when {
                counted.all(::few) -> words.fewReports()
                counted.all { (it.ratio ?: 1.0) < BELOW_AVERAGE || few(it) } -> words.lowFigures()
                else -> null
            }
        }
        // A kind the page rates Low is never named as what makes the area stand out.
        val raised = figures.filter { it.included && it.level != CrimeLabel.LOW && ((it.count ?: 0) > 0 || (it.ratePer100k ?: 0.0) > 0.0) }
        val keys = raised.map { it.key }.toSet()
        val nouns = c?.mainKinds.orEmpty().filter { it.included && it.key in keys }.map { words.kindNoun(it.key, it.plural) }
            .ifEmpty { raised.sortedByDescending { it.count?.toDouble() ?: it.ratePer100k ?: 0.0 }.map { it.noun } }.take(2)
        return if (nouns.isEmpty()) null else words.mostly(nouns[0], nouns.getOrNull(1))
    }

    /** How the place's rating came about, for the About dialog; null for a circle and for an area with nothing to compare. */
    private fun basisFor(scope: FigureScope, area: String, row: WorldCountry?, refName: String?, words: SafetyWords): String? {
        if (scope == FigureScope.COUNTRY) {
            val h = row?.homicidePer100k ?: return null
            return words.basisCountry(area, SafetyScorer.ratioText(h), SafetyScorer.ratioText(SafetyClassifier.worldHomicide()))
        }
        return refName?.let { words.basisArea(area, words.reference(it)) }
    }
}
