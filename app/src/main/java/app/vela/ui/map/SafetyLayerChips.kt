package app.vela.ui.map

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.ReportStep
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.SymOutlined
import app.vela.ui.theme.isAppInDarkTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The chip row shown only while the layer is on: All, Violence, Theft, Car break-ins (the map chips' style), with the legend under it. */
@Composable
internal fun SafetyLayerChips(modifier: Modifier = Modifier) {
    if (!SafetyLayer.on.value) return
    SafetyLayer.ensure(LocalContext.current)
    val dark = isAppInDarkTheme()
    val state by SafetyLayerFeed.state.collectAsState()
    // Until everything asked for has answered, every chip stays usable: a disabled flash while loading would read as "no data".
    val known = state.answered && state.reportState != ReportState.LOADING
    val drawn = if (known) SafetyLayerLogic.effectiveChip(SafetyLayer.chip.value, state.kinds) else SafetyLayer.chip.value
    Column(modifier) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SafetyChip.entries.forEach { chip ->
                Chip(chip, picked = drawn == chip, enabled = !known || SafetyLayerLogic.chipEnabled(chip, state.kinds), dark = dark)
            }
        }
        SafetyLegend(state, drawn, dark)
    }
}

@Composable
private fun Chip(chip: SafetyChip, picked: Boolean, enabled: Boolean, dark: Boolean) {
    val accent = if (dark) Color(0xFF8AB4F8) else Color(0xFF1A73E8)
    // Only the content dims: a see-through chip over a busy map cannot be read.
    val ink = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
        picked -> accent
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = { SafetyLayer.setChip(chip) },
        enabled = enabled,
        shape = CircleShape,
        color = chrome(dark),
        contentColor = ink,
        border = when {
            picked -> BorderStroke(1.5.dp, accent)
            dark -> BorderStroke(1.dp, Color(0xFF191A1C))
            else -> null
        },
        shadowElevation = if (dark) 0.dp else 2.dp,
        modifier = Modifier.height(36.dp).dpadHighlight(CircleShape),
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (chip == SafetyChip.ALL) {
                Icon(SymOutlined.Shield, contentDescription = null, modifier = Modifier.size(18.dp), tint = ink)
                Spacer(Modifier.width(6.dp))
            }
            val label = when (chip) {
                SafetyChip.ALL -> R.string.safety_chip_all
                SafetyChip.VIOLENCE -> R.string.safety_chip_violence
                SafetyChip.THEFT -> R.string.safety_chip_theft
                SafetyChip.CAR_BREAK_INS -> R.string.safety_chip_car
            }
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, fontWeight = if (picked) FontWeight.Medium else FontWeight.Normal, maxLines = 1)
        }
    }
}

@Composable
private fun chrome(dark: Boolean): Color = if (dark) Color(0xFF393939) else MaterialTheme.colorScheme.surfaceContainerLowest

/** One small card under the chips: the colors and what they stand for, or where the street reports stand. Never absent, so the map is never silently blank. */
@Composable
private fun SafetyLegend(state: SafetyMapState, chip: SafetyChip, dark: Boolean) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = chrome(dark),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (dark) 0.dp else 2.dp,
        modifier = Modifier.padding(top = 6.dp).widthIn(max = 318.dp),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LevelLines(state, chip, app.vela.ui.theme.isMapDark())
        }
    }
}

/** Two lines: the colors on the map, then what they are compared with and the period, or in its place where the street reports stand. */
@Composable
private fun LevelLines(state: SafetyMapState, chip: SafetyChip, darkMap: Boolean) {
    val figure = state.figure
    val caption = SafetyLayerLogic.caption(state, chip)
    if (caption == SafetyLayerLogic.Caption.FIGURE && figure != null) {
        val level = SafetyLayerLogic.labelUnder(figure.label, figure.byCategory, chip) ?: figure.label
        Row(verticalAlignment = Alignment.CenterVertically) {
            Swatch(SafetyLayerLogic.fill(level, darkMap))
            Text(
                stringResource(R.string.safety_figure_title, figure.name, stringResource(word(level))),
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (SafetyLayerLogic.reportLine(state, chip)) return ReportLine(state)
        if (figure.scope == FigureScope.AREA) return Dim(stringResource(R.string.safety_figure_area, figure.unit, figure.period))
        val scope = when (figure.scope) {
            FigureScope.CITY -> R.string.safety_figure_city
            FigureScope.COUNTY -> R.string.safety_figure_county
            FigureScope.STATE -> R.string.safety_figure_state
            FigureScope.COUNTRY, FigureScope.AREA -> R.string.safety_figure_country
        }
        Dim(stringResource(scope, figure.period))
        return
    }
    val entries = SafetyLayerLogic.legendEntries(state, chip)
    if (entries.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            entries.forEach { entry ->
                val (hex, text) = key(entry, darkMap)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Swatch(hex)
                    Text(stringResource(text), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
            val level = SafetyLayerLogic.levelUnderStreets(state, chip)
            when {
                caption == SafetyLayerLogic.Caption.STREETS && state.reports?.partial == true -> Dim(stringResource(R.string.safety_reports_partial))
                level != null -> Dim(stringResource(R.string.safety_reports_area_level, stringResource(word(level))))
            }
        }
    }
    if (SafetyLayerLogic.reportLine(state, chip)) return ReportLine(state)
    val period = remember(state.areas) { state.areas.mapTo(HashSet()) { it.period }.singleOrNull()?.takeIf { it.isNotBlank() } }
    Dim(
        when (caption) {
            SafetyLayerLogic.Caption.LOADING -> stringResource(R.string.safety_map_loading)
            SafetyLayerLogic.Caption.STREETS -> streetsLine(state.reports)
            SafetyLayerLogic.Caption.COUNTRIES -> stringResource(R.string.safety_map_countries)
            SafetyLayerLogic.Caption.CITIES -> stringResource(R.string.safety_map_cities)
            SafetyLayerLogic.Caption.NO_DATA -> stringResource(R.string.safety_map_none)
            else -> if (period == null) stringResource(R.string.safety_map_areas) else stringResource(R.string.safety_map_areas_period, period)
        },
    )
}

/** What a square of street reports is compared with, and over which months. */
@Composable
private fun streetsLine(reports: SafetyReports?): String {
    val baked = reports?.bakedPeriod
    return when {
        baked != null -> stringResource(R.string.safety_reports_against, baked)
        reports?.partial == true -> stringResource(R.string.safety_reports_since, shortDate(reports.fromDay))
        else -> stringResource(R.string.safety_reports_year)
    }
}

/** The color and the word of a legend entry. */
private fun key(entry: SafetyLayerLogic.LegendEntry, dark: Boolean): Pair<String, Int> = when (entry) {
    SafetyLayerLogic.LegendEntry.LOW -> SafetyLayerLogic.fill(CrimeLabel.LOW, dark) to word(CrimeLabel.LOW)
    SafetyLayerLogic.LegendEntry.MODERATE -> SafetyLayerLogic.fill(CrimeLabel.MODERATE, dark) to word(CrimeLabel.MODERATE)
    SafetyLayerLogic.LegendEntry.HIGH -> SafetyLayerLogic.fill(CrimeLabel.HIGH, dark) to word(CrimeLabel.HIGH)
    SafetyLayerLogic.LegendEntry.FEWER -> SafetyLayerLogic.fill(ReportStep.FEWER, dark) to R.string.safety_reports_fewer
    SafetyLayerLogic.LegendEntry.TYPICAL -> SafetyLayerLogic.fill(ReportStep.TYPICAL, dark) to R.string.safety_reports_typical
    SafetyLayerLogic.LegendEntry.MORE -> SafetyLayerLogic.fill(ReportStep.MORE, dark) to R.string.safety_reports_more
    SafetyLayerLogic.LegendEntry.NO_DATA -> SafetyPalette.NO_DATA to R.string.safety_map_gap
    SafetyLayerLogic.LegendEntry.ZOOM_IN -> SafetyPalette.NO_DATA to R.string.safety_map_zoom_in
}

@Composable
private fun ReportLine(state: SafetyMapState) {
    val saved = state.reports?.bakedPeriod != null
    when (state.reportState) {
        ReportState.NONE, ReportState.SHOWN -> Unit
        ReportState.LOADING -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = dimInk())
            Spacer(Modifier.width(8.dp))
            Dim(stringResource(if (saved) R.string.safety_reports_loading_newer else R.string.safety_reports_loading))
        }
        ReportState.EMPTY -> Dim(stringResource(R.string.safety_reports_none))
        ReportState.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
            Dim(stringResource(if (saved) R.string.safety_reports_failed_newer else R.string.safety_reports_failed))
            Text(
                stringResource(R.string.safety_reports_retry),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 6.dp).clip(CircleShape).dpadHighlight(CircleShape)
                    .clickable { SafetyLayerFeed.retry() }.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        ReportState.OFFLINE -> Dim(stringResource(R.string.safety_reports_offline))
        ReportState.LOW_DATA -> Dim(stringResource(R.string.safety_reports_low_data))
        ReportState.NOTES_OFF -> Dim(stringResource(R.string.safety_reports_notes_off))
    }
}

@Composable
private fun dimInk(): Color = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun Dim(text: String) = Text(text, style = MaterialTheme.typography.labelMedium, color = dimInk())

private fun shortDate(epochDay: Long): String =
    LocalDate.ofEpochDay(epochDay).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

private fun word(level: CrimeLabel): Int = when (level) {
    CrimeLabel.HIGH -> R.string.safety_ov_high
    CrimeLabel.MODERATE -> R.string.safety_ov_moderate
    else -> R.string.safety_ov_low
}

@Composable
private fun Swatch(hex: String) {
    val edge = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    Box(Modifier.size(10.dp).background(Color(android.graphics.Color.parseColor(hex)), CircleShape).border(0.75.dp, edge, CircleShape))
    Spacer(Modifier.width(6.dp))
}
