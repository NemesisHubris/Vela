package app.vela.ui.map

/**
 * The three colors of the safety layer at every zoom, in ONE place (pale yellow, orange, deep purple: they separate by
 * lightness as well as hue, checked under deuteranopia and protanopia), and the gray of missing data. The map fills, the legend
 * swatches and the tests all read these, so a revised ramp is a three-line change here.
 */
object SafetyPalette {
    const val LOW = "#FFE27A"
    const val MODERATE = "#E8710A"
    const val HIGH = "#7A1B6D"

    /** The deep purple all but disappears on a dark map. */
    const val HIGH_DARK = "#D58BCB"
    const val NO_DATA = "#9AA0A6"

    fun high(dark: Boolean) = if (dark) HIGH_DARK else HIGH
}
