package app.vela.core.safety

/** Which figures a page shows. */
private enum class FigureBasis {
    /** The country's bundled rates. */
    COUNTRY,

    /** The kinds the classifier rated the place by. */
    CLASSIFIER,

    /** The counts of the source that answered for the place. */
    OWN_COUNTS,
}

/** Works out one [SafetyPageModel]. The basis is chosen first; the scope, names, figures and source all follow from it. */
internal class SafetyPageModelBuilder(
    private val assessment: SafetyAssessment,
    private val classification: CrimeClassification,
    private val words: SafetyWords,
) {
    private val wholeScope = assessment.wholeScope
    private val countryRow: WorldCountry? = when (classification.tier) {
        SafetyTier.COUNTRY -> SafetyWorld.countries().values.firstOrNull { it.name == classification.areaName }
        else -> null
    }
    private val basis = chooseBasis()
    private val tierLabel = ratingTierLabel()
    private val scope = when (basis) {
        FigureBasis.COUNTRY -> FigureScope.COUNTRY
        FigureBasis.CLASSIFIER -> classifierScope()
        FigureBasis.OWN_COUNTS -> ownCountsScope()
    }
    private val scopeWord = words.areaWord(ownLevelNoun() ?: scope.phrase)
    private val area = areaName()
    private val sourcePeriod = sourcePeriod()
    private val period = SafetyPageModels.periodText(sourcePeriod, scope, words)

    /** What the lines compare with; blank when they compare with nothing. */
    private val reference = when (basis) {
        FigureBasis.COUNTRY -> "the world median"
        FigureBasis.CLASSIFIER -> classification.refName
        // A point figure counts reports in a 300 m circle: a whole city's average is another area basis and a late exposure lookup moves
        // it, so a circle shows its counts, never a comparison.
        FigureBasis.OWN_COUNTS -> ""
    }

    fun build(): SafetyPageModel {
        val lined = figuresWithLines()
        // A whole-area ratio over a district few people live in is a daytime-population artifact (offices, visitors), not a rate: counts
        // only, no multiplier.
        val comparable = SafetyPageModels.ratioMeaningful(
            scope, SafetyPageModels.impliedResidents(lined), lined.mapNotNull { it.ratio }.maxOrNull(), reference,
        )
        val figures = lined.map {
            if (comparable) PageFigures.withComparison(it, reference, period, words) else PageFigures.withoutRate(it, period, words)
        }
        val compared = figures.any { it.comparison != null }
        val totalsOnly = basis == FigureBasis.CLASSIFIER && figures.isNotEmpty() && figures.all { it.category == SafetyCategory.ALL_OFFENSES }
        return SafetyPageModel(
            level = classification.label,
            area = area,
            tier = tier(),
            scope = scope,
            heading = heading(),
            figures = figures,
            elevated = figures.filter(::standsOut),
            kinds = if (totalsOnly) words.allReported() else kinds(figures),
            periodText = period,
            sourceName = SourceNames.display(sourceName()),
            sourcePeriod = words.period(sourcePeriod),
            caption = when {
                !scope.coversWholeArea -> null
                totalsOnly -> words.captionTotal(area)
                else -> words.captionKinds(area)
            },
            basis = ratingBasis(compared) ?: words.fewResidents().takeIf { !comparable },
            footnote = if (compared) listOf(area, words.period(sourcePeriod)).filter { it.isNotBlank() }.joinToString(" · ") else null,
            subheading = area.takeIf { scope == FigureScope.POINT && it.isNotBlank() },
            totalsOnly = totalsOnly,
            scopeWord = scopeWord,
            scaleNote = scaleNote(figures),
            countsOnly = !comparable,
        )
    }

    private fun chooseBasis(): FigureBasis {
        val aboutCountry = wholeScope != null || assessment.tier == SafetyTier.COUNTRY
        if (classification.tier == SafetyTier.COUNTRY && aboutCountry) return FigureBasis.COUNTRY
        // A circle with counts of its own shows them, not the figures of the city or country that rated it.
        val circleWithCounts = assessment.tier == SafetyTier.POINT && wholeScope == null &&
            classification.tier != SafetyTier.NEIGHBOURHOOD && assessment.counts.isNotEmpty()
        return if (classification.categories.isNotEmpty() && !circleWithCounts) FigureBasis.CLASSIFIER else FigureBasis.OWN_COUNTS
    }

    /** An area with too few residents for a rate is rated by the city or country around it: that level is then named, not the area's. */
    private fun ratingTierLabel(): String {
        val ratedByOther = wholeScope == null && assessment.areaName != classification.areaName
        return when {
            ratedByOther && ratedByBorough() -> "borough level"
            ratedByOther && assessment.areaSource != null -> classification.tier.label
            else -> assessment.tierLabel
        }
    }

    /** Whether a borough's row rated the place: a live source may answer for all of Mexico City while the borough gives the level. */
    private fun ratedByBorough(): Boolean = classification.tier == SafetyTier.CITY &&
        SafetyWorld.cityAt(assessment.center)?.let { it.borough && it.name == classification.areaName } == true

    private fun classifierScope(): FigureScope = when {
        classification.tier == SafetyTier.NEIGHBOURHOOD -> FigureScope.NEIGHBOURHOOD
        wholeScope == SafetyArea.Scope.REGION -> FigureScope.REGION
        wholeScope == SafetyArea.Scope.COUNTRY -> FigureScope.COUNTRY
        wholeScope != null -> FigureScope.CITY
        classification.tier == SafetyTier.COUNTRY -> FigureScope.COUNTRY
        tierLabel.startsWith("borough") -> FigureScope.BOROUGH
        tierLabel.startsWith("province") -> FigureScope.PROVINCE
        tierLabel.startsWith("police") -> FigureScope.POLICE
        // A unit inside a city (Sydney suburb, Buenos Aires barrio, Tokyo block, Scottish ward) is never worded as the whole city.
        INSIDE_CITY.any { tierLabel.startsWith(it) } -> FigureScope.NEIGHBOURHOOD
        else -> FigureScope.CITY
    }

    private fun ownCountsScope(): FigureScope = when (assessment.tier) {
        SafetyTier.POINT -> FigureScope.POINT
        SafetyTier.CITY -> if (tierLabel.startsWith("borough")) FigureScope.BOROUGH else FigureScope.CITY
        SafetyTier.COUNTRY -> FigureScope.COUNTRY
        SafetyTier.NEIGHBOURHOOD -> when {
            "commune" in assessment.unitPhrase -> FigureScope.COMMUNE
            "region" in assessment.unitPhrase -> FigureScope.REGION
            "municipality" in assessment.unitPhrase -> FigureScope.MUNICIPALITY
            else -> FigureScope.NEIGHBOURHOOD
        }
    }

    /** A whole-area table names its own level ("district level" reads "District: Lilongwe"), never the city wording. */
    private fun ownLevelNoun(): String? {
        val namesLevel = when (scope) {
            FigureScope.CITY -> basis != FigureBasis.CLASSIFIER || wholeScope == null
            FigureScope.POLICE -> true
            else -> false
        }
        return if (namesLevel) SafetyPageModels.levelNounOf(tierLabel)?.let { SafetyPageModels.plainLevelNoun(it) } else null
    }

    private fun areaName(): String {
        val raw = when {
            basis == FigureBasis.COUNTRY -> countryRow?.name ?: classification.areaName
            basis == FigureBasis.CLASSIFIER -> classification.areaName
            scope == FigureScope.POINT -> assessment.cityName.ifBlank { classification.areaName }
            else -> assessment.areaName.ifBlank { classification.areaName }
        }
        val shown = AdminNames.display(raw, classification.cityName ?: assessment.cityName).ifBlank { assessment.cityName }
        // A neighborhood table's unit is named with its city, so a unit that shares its name with a city elsewhere is not read as that
        // city.
        val tableUnit = basis == FigureBasis.CLASSIFIER && scope == FigureScope.NEIGHBOURHOOD
        return if (tableUnit) AdminNames.withCity(shown, classification.cityName) else shown
    }

    private fun sourcePeriod(): String = when (basis) {
        FigureBasis.COUNTRY -> countryRow?.year?.toString() ?: classification.monthsLabel
        FigureBasis.CLASSIFIER -> classification.monthsLabel
        FigureBasis.OWN_COUNTS -> assessment.periodLabel.ifBlank { assessment.dataYear?.toString().orEmpty() }
    }

    private fun sourceName(): String = when (basis) {
        FigureBasis.COUNTRY -> SafetyWorld.sourceNameFor(countryRow?.iso2.orEmpty())
        FigureBasis.CLASSIFIER -> classification.sourceName.ifBlank { assessment.attribution }
        FigureBasis.OWN_COUNTS -> {
            // The bundled world table joins several sources: name the one behind this city.
            val fromWorldTable = assessment.attribution == SafetyWorld.ATTRIBUTION
            val city = if (fromWorldTable) SafetyWorld.cities.firstOrNull { it.name == assessment.areaName } else null
            city?.let { SafetyWorld.sourceNameFor(it.iso2) } ?: assessment.attribution
        }
    }

    private fun figuresWithLines(): List<PageFigure> {
        val figures = when (basis) {
            FigureBasis.COUNTRY -> PageFigures.ofCountry(countryRow, classification, words)
            FigureBasis.CLASSIFIER -> PageFigures.ofClassifier(classification, words)
            FigureBasis.OWN_COUNTS -> PageFigures.ofAssessment(assessment, words)
        }.filter { it.count != null || it.ratePer100k != null }
        return when {
            scope.coversWholeArea -> figures.map { PageFigures.withRateLine(it, period, words) }
            basis == FigureBasis.CLASSIFIER -> figures
            else -> figures.map { PageFigures.withUsual(it, assessment, period, words) }
        }
    }

    private fun standsOut(figure: PageFigure): Boolean {
        if (!figure.included) return false
        if (figure.level == CrimeLabel.HIGH) return true
        return basis != FigureBasis.CLASSIFIER && assessment.notices.any { it.category == figure.category && it.level >= SafetyLevel.HIGH }
    }

    private fun tier(): SafetyTier = when (scope) {
        FigureScope.POINT -> SafetyTier.POINT
        FigureScope.NEIGHBOURHOOD, FigureScope.COMMUNE, FigureScope.MUNICIPALITY -> SafetyTier.NEIGHBOURHOOD
        FigureScope.CITY, FigureScope.BOROUGH, FigureScope.PROVINCE, FigureScope.POLICE -> SafetyTier.CITY
        FigureScope.REGION -> if (basis == FigureBasis.CLASSIFIER) SafetyTier.CITY else SafetyTier.NEIGHBOURHOOD
        FigureScope.COUNTRY -> SafetyTier.COUNTRY
    }

    /** "Region: Attica"; the name alone when it says what it is ("Police district 1"). */
    private fun heading(): String? = when {
        scope == FigureScope.POINT -> words.aroundSpot()
        !scope.coversWholeArea -> null
        area.contains(scopeWord, ignoreCase = true) -> area
        else -> words.heading(scopeWord, area)
    }

    /**
     * The row's second-line kinds. A low area says "few reports of any kind" when the page lists few,
     * and "low figures for every kind" when every kind is below its average; a raised area names its main
     * kinds. Null when there is nothing honest to name.
     */
    private fun kinds(figures: List<PageFigure>): String? {
        val counted = figures.filter { it.included }
        if (classification.label != CrimeLabel.LOW) return raisedKinds(counted)
        // Kinds the source publishes only in part have more reports than it lists, so nothing is called few.
        if (basis != FigureBasis.CLASSIFIER && assessment.partial.isNotEmpty()) return null
        // A level of Low is on the common scale: a big city can have it with thousands of reports, which are not few.
        fun few(figure: PageFigure) = (figure.count ?: 0) < FEW_REPORTS && figure.ratePer100k == null
        return when {
            counted.all(::few) -> words.fewReports()
            counted.all { (it.ratio ?: 1.0) < SafetyPageModels.BELOW_AVERAGE || few(it) } -> words.lowFigures()
            else -> null
        }
    }

    /** The one or two main kinds of a raised area, the classifier's own choice first. */
    private fun raisedKinds(counted: List<PageFigure>): String? {
        // A kind the page rates Low is never named as what makes the area stand out.
        val raised = counted.filter { it.level != CrimeLabel.LOW && ((it.count ?: 0) > 0 || (it.ratePer100k ?: 0.0) > 0.0) }
        val raisedKeys = raised.map { it.key }.toSet()
        val mainKinds = if (basis == FigureBasis.CLASSIFIER) classification.mainKinds else emptyList()
        val nouns = mainKinds.filter { it.included && it.key in raisedKeys }.map { words.kindNoun(it.key, it.plural) }
            .ifEmpty { raised.sortedByDescending { it.count?.toDouble() ?: it.ratePer100k ?: 0.0 }.map { it.noun } }
        return if (nouns.isEmpty()) null else words.mostly(nouns[0], nouns.getOrNull(1))
    }

    /**
     * The sentence for a page whose level and lines seem to disagree, since the level follows one world scale and the lines a city or a country:
     * a circle with a kind above the usual under a level that is not High, or an area rated Low with a kind above its average, High with one
     * below it, or Moderate with one on either side.
     */
    private fun scaleNote(figures: List<PageFigure>): String? {
        val level = classification.label
        if (scope == FigureScope.POINT) {
            val standsOut = assessment.notices.any { notice -> figures.any { it.category == notice.category } }
            return if (level != CrimeLabel.HIGH && standsOut) words.scaleSpot(PageFigures.usualCity(assessment)) else null
        }
        val disagrees = figures.filter { it.comparison != null }.mapNotNull { it.ratio }.any { ratio ->
            val below = ratio < SafetyPageModels.BELOW_AVERAGE
            val above = ratio >= SafetyPageModels.ABOVE_AVERAGE
            when (level) {
                CrimeLabel.LOW -> above
                CrimeLabel.MODERATE -> below || above
                CrimeLabel.HIGH -> below
                CrimeLabel.NONE -> false
            }
        }
        return if (disagrees) words.scaleArea(area, words.reference(reference)) else null
    }

    /** How the place's rating came about, for the About dialog; null for a circle and for an area with nothing to compare. */
    private fun ratingBasis(compared: Boolean): String? {
        if (scope == FigureScope.COUNTRY) {
            val homicideRate = countryRow?.homicidePer100k ?: return null
            return words.basisCountry(area, SafetyScorer.ratioText(homicideRate), SafetyScorer.ratioText(SafetyClassifier.worldHomicide()))
        }
        return if (compared) words.basisArea(area, words.reference(reference)) else null
    }

    private companion object {
        /** How the tier label of a unit inside a city starts. */
        val INSIDE_CITY = listOf("suburb", "barrio", "block", "neighborhood", "ward")

        /** A counted figure that is not below its reference reads as "few reports" only under this count. */
        const val FEW_REPORTS = 20
    }
}
