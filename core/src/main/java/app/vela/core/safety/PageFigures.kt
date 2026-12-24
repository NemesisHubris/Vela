package app.vela.core.safety

/** Builds the lines of the safety page: first the figures of each source, then the text each line carries. */
internal object PageFigures {
    /** The notice minimum for a kind that has no [SafetyCategory] of its own. */
    private const val TINY_COUNT = 15

    /**
     * The country's bundled figures: the homicide rate (the level's own basis) first, the offence rates the table has after it, never
     * compared across countries.
     */
    fun ofCountry(row: WorldCountry?, classification: CrimeClassification, words: SafetyWords): List<PageFigure> {
        val figures = ArrayList<PageFigure>()
        val homicideRate = row?.homicidePer100k ?: SafetyClassifier.homicide[row?.iso2 ?: classification.areaName]
        if (homicideRate != null) {
            val worldMedian = SafetyClassifier.worldHomicide()
            figures += PageFigure(
                key = SafetyWords.HOMICIDE,
                category = null,
                name = words.kindTitle(SafetyWords.HOMICIDE, "Homicide"),
                noun = words.kindNoun(SafetyWords.HOMICIDE, "homicides"),
                count = null,
                ratePer100k = homicideRate,
                level = classification.label,
                included = true,
                ratio = homicideRate / worldMedian,
                refValue = worldMedian,
            )
        }
        for ((category, rate) in row?.ratesPer100k.orEmpty()) {
            // The same figure as the homicide row above.
            if (category == SafetyCategory.VIOLENCE && row?.violenceIsHomicide == true) continue
            figures += PageFigure(
                key = category.key,
                category = category,
                name = words.kindTitle(category.key, category.headline),
                noun = words.kindNoun(category.key, category.noun),
                count = row?.counts?.get(category),
                ratePer100k = rate,
                level = null,
                included = false,
            )
        }
        return figures
    }

    /** The classifier's own kinds, each with its level unless it is left out of the rating or has too few reports. */
    fun ofClassifier(classification: CrimeClassification, words: SafetyWords): List<PageFigure> = classification.categories.map { kind ->
        val category = SafetyCategory.entries.firstOrNull { it.key == kind.key }
        val rated = kind.included && kind.label != CrimeLabel.NONE && !isTiny(kind.count, category)
        PageFigure(
            key = kind.key,
            category = category,
            name = words.kindTitle(kind.key, kind.name),
            noun = words.kindNoun(kind.key, kind.plural),
            count = kind.count,
            ratePer100k = kind.ratePer100k,
            level = kind.label.takeIf { rated },
            included = kind.included,
            ratio = kind.ratio,
            refValue = kind.refValue,
        )
    }

    /**
     * A point or area source's own counts, the kinds that stand out first. They have no level: the source compares them with its own
     * city, not on the common scale.
     */
    fun ofAssessment(assessment: SafetyAssessment, words: SafetyWords = SafetyWords.ENGLISH): List<PageFigure> {
        val ratios = assessment.notices.associate { it.category to it.ratio }
        return SafetyCategory.entries
            .filter { assessment.counts[it] != null || assessment.ratesPer100k[it] != null }
            .map { category ->
                val generalTheft = assessment.generalTheft && category == SafetyCategory.THEFT_PERSON
                val wordingKey = if (generalTheft) SafetyClassifier.GENERAL_THEFT.key else category.key
                PageFigure(
                    key = category.key,
                    category = category,
                    name = words.kindTitle(wordingKey, if (generalTheft) "Theft" else category.headline),
                    noun = words.kindNoun(wordingKey, if (generalTheft) "theft" else category.noun),
                    count = assessment.counts[category],
                    ratePer100k = assessment.ratesPer100k[category],
                    level = null,
                    included = category != SafetyCategory.BIKE_THEFT && category != SafetyCategory.WEAPONS,
                    ratio = ratios[category],
                )
            }
            .sortedWith(compareByDescending<PageFigure> { it.ratio ?: 0.0 }.thenByDescending { it.count ?: 0 })
    }

    /** A whole-area figure with a rate reads "0.7 per 100,000 people in 2022" (with the count when the source has it). */
    fun withRateLine(figure: PageFigure, period: String, words: SafetyWords): PageFigure {
        val rate = figure.ratePer100k ?: return figure
        val count = figure.count?.let { " · ${words.reports(it)}" }.orEmpty()
        return figure.copy(line = withPeriod(words.rate(SafetyPageModels.rateText(rate)), period) + count)
    }

    /**
     * The counts line of a kind with a notice also says that it stands out: "214 reports in the past 12 months, above the usual number
     * for Toronto".
     */
    fun withUsual(figure: PageFigure, assessment: SafetyAssessment, period: String, words: SafetyWords): PageFigure {
        val notice = assessment.notices.firstOrNull { it.category == figure.category } ?: return figure
        val count = figure.count ?: return figure
        val counts = withPeriod(words.reports(count), period)
        return figure.copy(line = words.aboveUsual(counts, usualCity(assessment), well = notice.level >= SafetyLevel.HIGH))
    }

    /** The figure without its rate: an office district's reports over its few residents are not a rate. */
    fun withoutRate(figure: PageFigure, period: String, words: SafetyWords): PageFigure {
        val count = figure.count ?: return figure
        return figure.copy(ratePer100k = null, refValue = null, line = withPeriod(words.reports(count), period))
    }

    /** The comparison and the opened-row numbers for a figure that has a ratio and a reference name; the figure unchanged otherwise. */
    fun withComparison(figure: PageFigure, reference: String, period: String, words: SafetyWords): PageFigure {
        val ratio = figure.ratio ?: return figure
        if (reference.isBlank()) return figure
        if (isTiny(figure.count, figure.category)) return figure.copy(ratio = null, refValue = null)
        // The period follows the first number only.
        val rate = figure.ratePer100k?.let { withPeriod(words.rate(SafetyPageModels.rateText(it)), period) }
        val count = figure.count?.let { if (rate == null) withPeriod(words.reports(it), period) else words.reports(it) }
        val referenceRate = figure.refValue?.let { words.referenceRate(reference, SafetyPageModels.rateText(it)) }
        return figure.copy(
            comparison = SafetyPageModels.comparisonText(ratio, reference, words),
            detail = listOfNotNull(rate, count, referenceRate).joinToString(" · "),
        )
    }

    /** The city a circle's counts are held against; null when the source compares with the ground around the place. */
    fun usualCity(assessment: SafetyAssessment): String? =
        assessment.usualFor.takeIf { it.isNotBlank() && !it.startsWith("the ") }

    /** Fewer reports than the kind's own notice minimum carry neither a level nor a comparison. */
    private fun isTiny(count: Int?, category: SafetyCategory?): Boolean =
        count != null && count < (category?.minCount ?: TINY_COUNT)

    private fun withPeriod(text: String, period: String): String = if (period.isBlank()) text else "$text $period"
}
