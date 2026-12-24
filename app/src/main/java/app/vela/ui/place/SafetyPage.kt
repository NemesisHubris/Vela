package app.vela.ui.place

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import app.vela.core.safety.FigureScope
import app.vela.core.safety.RecentIncident
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyPageModels
import app.vela.core.safety.SafetyTier
import app.vela.core.safety.SourceNames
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
private fun SafetyGroup(@Suppress("UNUSED_PARAMETER") dark: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), content = content)
}

/** The thin divider between rows of a group, inset past the 24 dp glyph. */
@Composable
private fun SafetyDivider(dark: Boolean, dim: Color, inset: Dp = 52.dp) {
    HorizontalDivider(Modifier.padding(start = inset), thickness = 0.5.dp, color = SheetPalette.divider(dark, dim))
}

/** A section heading: the theme's title-medium (16 sp medium), as the Settings page's group headings. */
@Composable
private fun SafetySectionTitle(text: String, ink: Color) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = ink, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp))
}

/** A single row of text with a leading glyph, for the busiest-hours and parking notes. */
@Composable
private fun SafetyNoteRow(icon: ImageVector, tint: Color, text: String, dark: Boolean, ink: Color) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = ink, modifier = Modifier.weight(1f))
    }
}

/** One category row of the page: glyph, name, level label, optional expand chevron, and counts/comparison line. */
@Composable
private fun SafetyFigureRow(f: SafetyFigure, periodPhrase: String, dark: Boolean, ink: Color, dim: Color, open: Boolean = false, onToggle: (() -> Unit)? = null) {
    val t = MaterialTheme.typography
    // 14 dp above and below: Google's two-line Settings row is 72 dp pitch (24 dp title + 20 dp second line + 2 x 14 dp).
    val shape = RoundedCornerShape(8.dp)
    val expandable = onToggle != null && f.detail != null
    val tap = if (expandable) Modifier.clip(shape).dpadHighlight(shape).clickable(onClick = onToggle!!).semantics(mergeDescendants = true) {} else Modifier
    Row(Modifier.fillMaxWidth().then(tap).padding(vertical = 14.dp), verticalAlignment = Alignment.Top) {
        // Plain outline icon in the dim ink, like Google's Settings icons; only the level word carries the level color.
        Icon(categoryIcon(f.key, f.category), contentDescription = null, tint = dim, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.name ?: f.category?.let { SafetyTexts.current().kindTitle(it.key, it.headline) }.orEmpty(), style = t.bodyLarge, color = ink, modifier = Modifier.weight(1f))
                // A row with a comparison leaves its level out: "Moderate" over "above the average" reads as two answers to one question.
                // The level word at body size in Google's status color: no dot, no bold, no oversized colored word.
                f.level?.takeIf { f.comparison == null }?.let { l -> Text(stringResource(l.wordRes), style = t.bodyLarge, color = Color(SafetyUiLogic.levelTintArgb(l, dark)), modifier = Modifier.padding(start = 12.dp)) }
                if (expandable) {
                    Icon(
                        if (open) Sym.ExpandLess else Sym.ExpandMore,
                        contentDescription = null,
                        tint = dim,
                        modifier = Modifier.padding(start = 4.dp).size(20.dp),
                    )
                }
            }
            val counts = f.comparison ?: f.line ?: SafetyUiLogic.countsLine(f, periodPhrase)
            if (counts.isNotEmpty()) Text(counts, style = t.bodyMedium, color = dim)
            if (f.detail != null) {
                AnimatedVisibility(
                    open,
                    enter = fadeIn(tween(150)) + expandVertically(tween(180)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
                ) {
                    Text(f.detail, style = t.bodyMedium, color = dim, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/**
 * The safety page: a full-height page in the "Your visits" style (title bar with back, scrolling body): the area name,
 * one row per category with data (worst first, each with its comparison, or its level where there is none), the busiest hours, the parking note, recent
 * incidents and a dim caption with the source and the months covered. Categories the source does not record are absent,
 * never a placeholder; those it records but leaves out of the level sit under "Not used in the rating".
 */
@Composable
private fun SafetyPage(req: SafetyOverlay.Req, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    CoversWholeMap() // docs/dpad.md, map keys
    val dark = isAppInDarkTheme()
    // #E3E3E3 / #ABABAB on #131314, #1F1F1F / #5E5E5E on white.
    val ink = if (dark) SheetPalette.InkDark else SheetPalette.PageInkLight
    val dim = if (dark) SheetPalette.DimDark else SheetPalette.PageDimLight
    val bg = if (dark) SheetPalette.Dark else SheetPalette.Light
    val sub = dim
    var a by remember(req) { mutableStateOf(req.assessment) }
    val live = SafetyNotes.allowed()
    LaunchedEffect(req, live) { if (live) SafetyNotes.details(req.assessment, req.loc, req.placeIso)?.let { a = it } }
    val v = remember(a) { SafetyUiLogic.view(a) }
    var recent by remember(req.loc.lat, req.loc.lng) { mutableStateOf<List<RecentIncident>>(emptyList()) }
    var aboutOpen by remember { mutableStateOf(false) }
    LaunchedEffect(req.loc.lat, req.loc.lng) { recent = SafetyNotes.recent(req.loc) }
    Surface(Modifier.fillMaxSize().coversMap(), color = bg, contentColor = ink) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.safety_back), tint = ink)
                }
                Text(
                    stringResource(R.string.safety_title), style = MaterialTheme.typography.titleLarge, color = ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { aboutOpen = true }) {
                    Icon(SymOutlined.Info, contentDescription = stringResource(R.string.safety_about_title), tint = dim)
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding()) {
                val name = v?.model?.heading ?: if (v != null && (v.classified || a.tier != SafetyTier.POINT)) v.area else SafetyUiLogic.placeLine(req.placeName, a.cityName)
                if (name.isNotEmpty()) Text(name, style = MaterialTheme.typography.titleMedium, color = ink, modifier = Modifier.padding(top = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                v?.model?.subheading?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                v?.level?.takeIf { v.leveled }?.let { level ->
                    Text(stringResource(level.titleRes), style = MaterialTheme.typography.titleMedium, color = Color(SafetyUiLogic.levelTintArgb(level, dark)), modifier = Modifier.padding(top = 4.dp))
                }
                if (SafetyUiLogic.perAreaContext(a)) Text(stringResource(R.string.safety_per_area_context), style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 4.dp))
                v?.model?.scaleNote?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 4.dp)) }
                val figures = v?.figures.orEmpty()
                val period = v?.periodPhrase.orEmpty()
                var openKey by remember { mutableStateOf<String?>(null) }
                if (figures.any { it.included }) SafetyGroup(dark, Modifier.padding(top = 8.dp)) {
                    figures.filter { it.included }.forEach { f ->
                        SafetyFigureRow(f, period, dark, ink, dim, openKey == f.name, { openKey = if (openKey == f.name) null else f.name })
                    }
                }
                if (figures.any { !it.included }) {
                    SafetySectionTitle(stringResource(R.string.safety_not_counted), sub)
                    SafetyGroup(dark) {
                        figures.filter { !it.included }.forEach { f ->
                            SafetyFigureRow(f, period, dark, ink, dim, openKey == f.name, { openKey = if (openKey == f.name) null else f.name })
                        }
                    }
                }
                // Only when the page shows this source's counts, not a whole area's figures in their place.
                SafetyUiLogic.partialKinds(a)?.takeIf { v?.model == null || v.model.scope == FigureScope.POINT }?.let {
                    Text(stringResource(R.string.safety_partial_counts, it), style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 8.dp))
                }
                a.busiest?.let { b ->
                    SafetySectionTitle(stringResource(R.string.safety_busiest_title), ink)
                    SafetyGroup(dark) { SafetyNoteRow(SymOutlined.Schedule, sub, SafetyUiLogic.busiestLine(b), dark, ink) }
                }
                val vehicleFigure = v?.model?.elevated?.firstOrNull { it.category == SafetyCategory.VEHICLE && (it.ratio ?: Double.MAX_VALUE) >= SafetyPageModels.ABOVE_AVERAGE }
                if (if (v?.model != null) vehicleFigure != null else SafetyUiLogic.parkingElevated(a)) {
                    SafetyGroup(dark, Modifier.padding(top = 8.dp)) { SafetyNoteRow(SymOutlined.LocalParking, sub, stringResource(R.string.safety_parking_note), dark, ink) }
                }
                if (recent.isNotEmpty()) {
                    SafetySectionTitle(stringResource(R.string.safety_recent_title), ink)
                    SafetyGroup(dark) {
                        recent.take(20).forEachIndexed { i, r ->
                            if (i > 0) SafetyDivider(dark, dim, inset = 0.dp)
                            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                                Text(r.title.ifBlank { r.type }, style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val line = listOf(r.type, SafetyUiLogic.monthYear(r.timeIso)).filter { it.isNotBlank() }.joinToString(" · ")
                                if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, color = sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                val basis = v?.model?.basis
                if (basis != null && v?.model?.countsOnly == true) {
                    Text(basis, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 16.dp))
                }
                val sourceLabel = SourceNames.display(v?.model?.sourceName ?: a.attribution)
                val sourcePeriod = (v?.model?.sourcePeriod ?: a.classification?.monthsLabel?.ifBlank { null } ?: a.periodLabel).trim()
                val sourceLine = if (sourcePeriod.isNotEmpty()) {
                    stringResource(R.string.safety_period_source, sourceLabel, sourcePeriod)
                } else {
                    stringResource(R.string.safety_source_only, sourceLabel)
                }
                Text(sourceLine, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 24.dp))
                val disclaimer = when {
                    !v?.model?.caption.isNullOrEmpty() -> v?.model?.caption.orEmpty()
                    SafetyUiLogic.usesHoodDisclaimer(a) -> stringResource(R.string.safety_disclaimer_hood, a.areaName)
                    SafetyUiLogic.usesAreaDisclaimer(a) -> stringResource(R.string.safety_disclaimer_area, a.areaName)
                    else -> stringResource(R.string.safety_disclaimer)
                }
                Text(disclaimer, style = MaterialTheme.typography.bodyMedium, color = sub, modifier = Modifier.padding(top = 6.dp))
                val learnShape = RoundedCornerShape(8.dp)
                Text(
                    stringResource(R.string.safety_learn_more),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 6.dp, bottom = 24.dp)
                        .clip(learnShape)
                        .dpadHighlight(learnShape)
                        .clickable { aboutOpen = true }
                        .padding(vertical = 6.dp, horizontal = 2.dp),
                )
            }
        }
        if (aboutOpen) {
            val detailBasis = v?.model?.takeIf { !it.countsOnly }?.basis
                ?: stringResource(R.string.safety_about_default)
            VelaDialog(
                onDismissRequest = { aboutOpen = false },
                title = stringResource(R.string.safety_about_title),
                confirmText = stringResource(R.string.safety_about_ok),
                onConfirm = { aboutOpen = false },
                dismissText = "",
                onDismiss = { aboutOpen = false },
            ) {
                Column {
                    Text(detailBasis, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.safety_about_note), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
