package app.vela.ui.place

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.safety.BusiestHours
import app.vela.core.safety.RecentIncident
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.ui.SheetPalette
import app.vela.ui.VelaDialog
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import app.vela.ui.map.CoversWholeMap
import app.vela.ui.map.coversMap
import app.vela.ui.theme.isAppInDarkTheme

/** The open safety page's request: set by the place row or the route warning, drawn by [SafetyHost]. */
object SafetyOverlay {
    class Req(val assessment: SafetyAssessment, val placeName: String, val loc: LatLng, val placeIso: String? = null)
    var req by mutableStateOf<Req?>(null)
        private set
    fun show(a: SafetyAssessment, placeName: String, loc: LatLng, placeIso: String? = null) { req = Req(a, placeName, loc, placeIso) }
    fun dismiss() { req = null }
}

/** Mounted by PlaceOverlays (PlaceSheet.kt); draws the safety page above everything until dismissed. */
@Composable
fun SafetyHost() {
    val r = SafetyOverlay.req ?: return
    SafetyPage(r) { SafetyOverlay.dismiss() }
}

/** The page's colors: #E3E3E3 and #ABABAB on #131314, #1F1F1F and #5E5E5E on white. */
private class PageColors(val dark: Boolean) {
    val ink = if (dark) SheetPalette.InkDark else SheetPalette.PageInkLight
    val dim = if (dark) SheetPalette.DimDark else SheetPalette.PageDimLight
    val background = if (dark) SheetPalette.Dark else SheetPalette.Light
}

/**
 * The safety page: a full-height page in the "Your visits" style (title bar with back, scrolling body): the area name, one row per
 * category with data (worst first, each with its comparison, or its level where there is none), the busiest hours, the parking
 * note, recent incidents and a dim caption with the source and the months covered. Categories the source does not record are
 * absent, never a placeholder; those it records but leaves out of the level sit under "Not used in the rating".
 */
@Composable
private fun SafetyPage(req: SafetyOverlay.Req, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    CoversWholeMap() // docs/dpad.md, map keys
    val colors = PageColors(isAppInDarkTheme())
    var assessment by remember(req) { mutableStateOf(req.assessment) }
    val live = SafetyNotes.allowed()
    LaunchedEffect(req, live) { if (live) SafetyNotes.details(req.assessment, req.loc, req.placeIso)?.let { assessment = it } }
    val view = remember(assessment) { SafetyUiLogic.view(assessment) }
    val content = SafetyPageContent(assessment, view, req.placeName)
    var recent by remember(req.loc.lat, req.loc.lng) { mutableStateOf<List<RecentIncident>>(emptyList()) }
    LaunchedEffect(req.loc.lat, req.loc.lng) { recent = SafetyNotes.recent(req.loc) }
    var aboutOpen by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize().coversMap(), color = colors.background, contentColor = colors.ink) {
        Column(Modifier.fillMaxSize()) {
            PageTopBar(colors, onClose) { aboutOpen = true }
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp).navigationBarsPadding(),
            ) {
                PageHeading(content, perArea = SafetyUiLogic.perAreaContext(assessment), colors)
                FigureLists(content, colors)
                content.partialKinds?.let { SmallText(stringResource(R.string.safety_partial_counts, it), colors, top = 8.dp) }
                assessment.busiest?.let { BusiestHoursNote(it, colors) }
                if (content.parkingNote) {
                    SafetyGroup(Modifier.padding(top = 8.dp)) {
                        SafetyNoteRow(SymOutlined.LocalParking, stringResource(R.string.safety_parking_note), colors)
                    }
                }
                if (recent.isNotEmpty()) RecentIncidents(recent, colors)
                content.countsOnlyReason?.let { SmallText(it, colors, top = 16.dp) }
                SourceNote(content, assessment, colors)
                LearnMoreLink { aboutOpen = true }
            }
        }
        if (aboutOpen) AboutDialog(content.ratingBasis) { aboutOpen = false }
    }
}

@Composable
private fun PageTopBar(colors: PageColors, onClose: () -> Unit, onAbout: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.safety_back), tint = colors.ink)
        }
        Text(
            stringResource(R.string.safety_title), style = MaterialTheme.typography.titleLarge, color = colors.ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onAbout) {
            Icon(SymOutlined.Info, contentDescription = stringResource(R.string.safety_about_title), tint = colors.dim)
        }
    }
}

/** What the page is about, its level, and the notes on how to read that level. */
@Composable
private fun PageHeading(content: SafetyPageContent, perArea: Boolean, colors: PageColors) {
    val type = MaterialTheme.typography
    if (content.heading.isNotEmpty()) {
        Text(
            content.heading, style = type.titleMedium, color = colors.ink, modifier = Modifier.padding(top = 8.dp),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
    content.subheading?.let {
        Text(
            it, style = type.bodyMedium, color = colors.dim, modifier = Modifier.padding(top = 2.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    content.level?.let { level ->
        Text(
            stringResource(level.titleRes), style = type.titleMedium, color = Color(SafetyUiLogic.levelTintArgb(level, colors.dark)),
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    if (perArea) SmallText(stringResource(R.string.safety_per_area_context), colors, top = 4.dp)
    content.scaleNote?.let { SmallText(it, colors, top = 4.dp) }
}

/** The kinds counted in the level, then the others under their own title. One row at a time is open across both lists. */
@Composable
private fun FigureLists(content: SafetyPageContent, colors: PageColors) {
    var openName by remember { mutableStateOf<String?>(null) }

    @Composable
    fun rows(figures: List<SafetyFigure>) = figures.forEach { figure ->
        val open = openName == figure.name
        SafetyFigureRow(figure, content.periodPhrase, colors, open) { openName = if (open) null else figure.name }
    }
    if (content.countedFigures.isNotEmpty()) SafetyGroup(Modifier.padding(top = 8.dp)) { rows(content.countedFigures) }
    if (content.otherFigures.isNotEmpty()) {
        SafetySectionTitle(stringResource(R.string.safety_not_counted), colors.dim)
        SafetyGroup { rows(content.otherFigures) }
    }
}

@Composable
private fun BusiestHoursNote(busiest: BusiestHours, colors: PageColors) {
    SafetySectionTitle(stringResource(R.string.safety_busiest_title), colors.ink)
    SafetyGroup { SafetyNoteRow(SymOutlined.Schedule, SafetyUiLogic.busiestLine(busiest), colors) }
}

@Composable
private fun RecentIncidents(incidents: List<RecentIncident>, colors: PageColors) {
    val type = MaterialTheme.typography
    SafetySectionTitle(stringResource(R.string.safety_recent_title), colors.ink)
    SafetyGroup {
        incidents.take(MAX_RECENT).forEachIndexed { i, incident ->
            if (i > 0) HorizontalDivider(thickness = 0.5.dp, color = SheetPalette.divider(colors.dark, colors.dim))
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Text(
                    incident.title.ifBlank { incident.type }, style = type.bodyLarge, color = colors.ink,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                val line = listOf(incident.type, SafetyUiLogic.monthYear(incident.timeIso)).filter { it.isNotBlank() }.joinToString(" · ")
                if (line.isNotEmpty()) {
                    Text(line, style = type.bodyMedium, color = colors.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private const val MAX_RECENT = 20

/** Where the figures come from, the months they cover, and what area they stand for. */
@Composable
private fun SourceNote(content: SafetyPageContent, assessment: SafetyAssessment, colors: PageColors) {
    val source = if (content.sourcePeriod.isNotEmpty()) {
        stringResource(R.string.safety_period_source, content.sourceLabel, content.sourcePeriod)
    } else {
        stringResource(R.string.safety_source_only, content.sourceLabel)
    }
    SmallText(source, colors, top = 24.dp)
    val disclaimer = content.caption ?: when {
        SafetyUiLogic.usesHoodDisclaimer(assessment) -> stringResource(R.string.safety_disclaimer_hood, assessment.areaName)
        SafetyUiLogic.usesAreaDisclaimer(assessment) -> stringResource(R.string.safety_disclaimer_area, assessment.areaName)
        else -> stringResource(R.string.safety_disclaimer)
    }
    SmallText(disclaimer, colors, top = 6.dp)
}

@Composable
private fun LearnMoreLink(onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Text(
        stringResource(R.string.safety_learn_more),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(top = 6.dp, bottom = 24.dp)
            .clip(shape)
            .dpadHighlight(shape)
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
    )
}

/** [ratingBasis] says how this place's rating came about; null = the general text. */
@Composable
private fun AboutDialog(ratingBasis: String?, onClose: () -> Unit) {
    VelaDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.safety_about_title),
        confirmText = stringResource(R.string.safety_about_ok),
        onConfirm = onClose,
        dismissText = "",
        onDismiss = onClose,
    ) {
        Column {
            Text(ratingBasis ?: stringResource(R.string.safety_about_default), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.safety_about_note), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A line of small gray text on the page, [top] below what is above it. */
@Composable
private fun SmallText(text: String, colors: PageColors, top: Dp) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.dim, modifier = Modifier.padding(top = top))
}

/**
 * The leading glyph of a category row (the app's bundled outline symbols), by the classifier's kind key first:
 * violence = warning triangle, robbery = person, break and enter = house, theft from the person = banknote,
 * general theft = bag, vehicle = car, bike = bicycle, weapons = shield. A kind with no key falls back to its category,
 * then to the neutral shield (never the house, which means break and enter).
 */
internal fun categoryIcon(key: String?, cat: SafetyCategory?): ImageVector = when (key ?: cat?.key) {
    "violence" -> SymOutlined.Warning
    "robbery" -> SymOutlined.Person
    "break_enter" -> SymOutlined.Home
    "theft_person" -> SymOutlined.LocalAtm
    "theft" -> SymOutlined.Luggage
    "vehicle" -> SymOutlined.DirectionsCar
    "bike" -> SymOutlined.DirectionsBike
    else -> SymOutlined.Shield
}

/**
 * A group of rows on the page itself, the way Google's full-screen list pages (Settings) set theirs: no card, no tint,
 * the rows straight on the page color. (The tinted card is the place sheet's; on a page it read as a foreign color.)
 */
@Composable
private fun SafetyGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), content = content)
}

/** A section heading: the theme's title-medium (16 sp medium), as the Settings page's group headings. */
@Composable
private fun SafetySectionTitle(text: String, ink: Color) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = ink, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp))
}

/** A single row of text with a leading glyph, for the busiest-hours and parking notes. */
@Composable
private fun SafetyNoteRow(icon: ImageVector, text: String, colors: PageColors) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = colors.dim, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = colors.ink, modifier = Modifier.weight(1f))
    }
}

/** One category row of the page: glyph, name, level or expand chevron, the counts or comparison line, and the exact numbers when [open]. */
@Composable
private fun SafetyFigureRow(figure: SafetyFigure, periodPhrase: String, colors: PageColors, open: Boolean, onToggle: () -> Unit) {
    val type = MaterialTheme.typography
    val shape = RoundedCornerShape(8.dp)
    val tap = if (figure.detail == null) Modifier else {
        Modifier.clip(shape).dpadHighlight(shape).clickable(onClick = onToggle).semantics(mergeDescendants = true) {}
    }
    // 14 dp above and below: Google's two-line Settings row is 72 dp pitch (24 dp title + 20 dp second line + 2 x 14 dp).
    Row(Modifier.fillMaxWidth().then(tap).padding(vertical = 14.dp), verticalAlignment = Alignment.Top) {
        // Plain outline icon in the dim ink, like Google's Settings icons; only the level word carries the level color.
        Icon(categoryIcon(figure.key, figure.category), contentDescription = null, tint = colors.dim, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            FigureTitle(figure, colors, open)
            val counts = figure.comparison ?: figure.line ?: SafetyUiLogic.countsLine(figure, periodPhrase)
            if (counts.isNotEmpty()) Text(counts, style = type.bodyMedium, color = colors.dim)
            if (figure.detail != null) {
                AnimatedVisibility(
                    open,
                    enter = fadeIn(tween(150)) + expandVertically(tween(180)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
                ) {
                    Text(figure.detail, style = type.bodyMedium, color = colors.dim, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/** The first line of a category row: the kind's name, its level, and a chevron when the row opens. */
@Composable
private fun FigureTitle(figure: SafetyFigure, colors: PageColors, open: Boolean) {
    val style = MaterialTheme.typography.bodyLarge
    val name = figure.name ?: figure.category?.let { SafetyTexts.current().kindTitle(it.key, it.headline) }.orEmpty()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = style, color = colors.ink, modifier = Modifier.weight(1f))
        // A row with a comparison leaves its level out: "Moderate" over "above the average" reads as two answers to one question.
        // The level word at body size in Google's status color: no dot, no bold, no oversized colored word.
        if (figure.level != null && figure.comparison == null) {
            val levelColor = Color(SafetyUiLogic.levelTintArgb(figure.level, colors.dark))
            Text(stringResource(figure.level.wordRes), style = style, color = levelColor, modifier = Modifier.padding(start = 12.dp))
        }
        if (figure.detail != null) {
            Icon(
                if (open) Sym.ExpandLess else Sym.ExpandMore,
                contentDescription = null,
                tint = colors.dim,
                modifier = Modifier.padding(start = 4.dp).size(20.dp),
            )
        }
    }
}
