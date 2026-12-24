package app.vela.ui.place

import app.vela.core.safety.FigureScope
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyPageModels
import app.vela.core.safety.SafetyTier
import app.vela.core.safety.SourceNames

/** What the safety page says about a place, worked out before anything is drawn. [view] is null when nothing rates or counts the place. */
internal class SafetyPageContent(private val assessment: SafetyAssessment, private val view: SafetyView?, placeName: String) {
    private val model = view?.model
    private val figures = view?.figures.orEmpty()

    /** What the figures cover: the model's heading, the area, or the place itself for a circle nothing classified. */
    val heading: String = model?.heading
        ?: view?.takeIf { it.classified || assessment.tier != SafetyTier.POINT }?.area
        ?: SafetyUiLogic.placeLine(placeName, assessment.cityName)
    val subheading: String? = model?.subheading
    val level: ShownLevel? = view?.level?.takeIf { view.leveled }
    val scaleNote: String? = model?.scaleNote

    val countedFigures: List<SafetyFigure> = figures.filter { it.included }
    val otherFigures: List<SafetyFigure> = figures.filter { !it.included }
    val periodPhrase: String = view?.periodPhrase.orEmpty()

    /** Set only when the page shows this source's counts, not a whole area's figures in their place. */
    val partialKinds: String? = SafetyUiLogic.partialKinds(assessment).takeIf { model == null || model.scope == FigureScope.POINT }

    /** Whether the parking note shows: vehicle crime stands out here, and is not merely close to the average it is compared with. */
    val parkingNote: Boolean = if (model == null) {
        SafetyUiLogic.parkingElevated(assessment)
    } else {
        model.elevated.any {
            it.category == SafetyCategory.VEHICLE && (it.ratio ?: Double.MAX_VALUE) >= SafetyPageModels.ABOVE_AVERAGE
        }
    }

    /** Why the page shows counts and no comparison; null when it compares. */
    val countsOnlyReason: String? = model?.takeIf { it.countsOnly }?.basis

    /** How the rating came about, for the About dialog; null = its default text. */
    val ratingBasis: String? = model?.takeIf { !it.countsOnly }?.basis

    val sourceLabel: String = SourceNames.display(model?.sourceName ?: assessment.attribution)
    val sourcePeriod: String =
        (model?.sourcePeriod ?: assessment.classification?.monthsLabel?.ifBlank { null } ?: assessment.periodLabel).trim()

    /** The model's own sentence on what the figures cover; null = one of the page's standard ones. */
    val caption: String? = model?.caption?.takeIf { it.isNotEmpty() }
}
