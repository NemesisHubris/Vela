package app.vela.ui.map

/**
 * The three level colors of the safety layer at every zoom, in ONE place (pale yellow, orange, deep purple: they separate by
 * lightness as well as hue, checked under deuteranopia and protanopia). The map fills, the legend swatches and the tests all
 * read these, so a revised ramp is a three-line change here.
 */
object SafetyPalette {
    const val LOW = "#FFE27A"
    const val MODERATE = "#E8710A"
    const val HIGH = "#7A1B6D"

    /** The heatmap ramp over the same colors: density, color, alpha. The lowest part is clear, so a lone report leaves no stain. */
    val HEAT = listOf(
        Triple(0.0, LOW, 0.0), Triple(0.08, LOW, 0.0), Triple(0.3, LOW, 0.65), Triple(0.65, MODERATE, 0.75), Triple(1.0, HIGH, 0.85),
    )
    const val HEAT_OPACITY = 0.6f
}
