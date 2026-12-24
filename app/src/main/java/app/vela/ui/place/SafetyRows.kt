package app.vela.ui.place

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.area.AreaClassifier
import app.vela.core.area.AreaEffectiveKind
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.safety.SafetyArea
import app.vela.core.safety.SafetyPlaceCountry
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One request per place and gate (the repository caches by grid cell); null while gated or loading. */
@Composable
internal fun rememberSafety(loc: LatLng?, placeIso: String? = null, preferHood: Boolean = false, area: SheetArea? = null): SafetyReading? {
    // Keyed state, not produceState: produceState keeps the PREVIOUS place's answer until the new one arrives, which
    // would show place A's warning on place B.
    val allowed = SafetyNotes.allowed()
    var reading by remember(loc?.lat, loc?.lng, SafetyNotes.on.value, preferHood, area) { mutableStateOf<SafetyReading?>(null) }
    LaunchedEffect(loc?.lat, loc?.lng, allowed, placeIso, preferHood, area) {
        if (loc == null || !SafetyNotes.on.value) {
            reading = null
            return@LaunchedEffect
        }
        // Some sources take many seconds: until they answer, the row says what the phone knows.
        val meanwhile = launch {
            delay(SafetyNotes.PATIENCE_MS)
            if (reading == null) reading = SafetyNotes.readOnPhone(loc, placeIso, preferHood, area)
        }
        val read = SafetyNotes.read(loc, placeIso, preferHood, area)
        meanwhile.cancel()
        // A row that is up stays up when the network goes: only a live answer may take it away.
        if (read != null || allowed) reading = read
    }
    return reading
}

/** The bundled Shield symbol's outline (Material Symbols, 960 viewport, y up negative): 640 wide and 800 tall. */
private const val SHIELD_PATH = "M467-85q-6-1-12-3-135-45-215-166.5T160-516v-189q0-25 14.5-45t37.5-29l240-90q14-5 28-5t28 5l240 90q23 9 37.5 29t14.5 45v189q0 140-80 261.5T505-88q-6 2-12 3t-13 1q-7 0-13-1Z"

/**
 * The label's shield, drawn as vector paths at the exact size (crisp at any density): the app's own shield silhouette
 * filled with the label color and a thin darker edge, a check inside for Low, a plain shield for Moderate and an
 * exclamation mark for High. No background shape, like the eco row's leaf.
 */
@Composable
internal fun SafetyShield(level: ShownLevel, dark: Boolean, modifier: Modifier = Modifier.size(26.dp)) {
    val fill = Color(SafetyUiLogic.levelArgb(level, dark))
    val edge = lerp(fill, Color.Black, 0.28f)
    val glyph = Color(SafetyUiLogic.glyphArgb(dark))
    val shield = remember { PathParser().parsePathString(SHIELD_PATH).toPath() }
    Canvas(modifier) {
        val pad = 20f // room for half the edge stroke, in path units
        val k = size.height / (800f + 2 * pad)
        withTransform({
            translate((size.width - (640f + 2 * pad) * k) / 2f, 0f)
            scale(k, k, Offset.Zero)
            translate(-160f + pad, 880f + pad)
        }) {
            drawPath(shield, fill)
            drawPath(shield, edge, style = Stroke(width = 28f, join = StrokeJoin.Round))
            val round = Stroke(width = 66f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            when (level) {
                ShownLevel.LOW -> drawPath(
                    Path().apply { moveTo(380f, -470f); lineTo(450f, -392f); lineTo(588f, -586f) },
                    glyph, style = round,
                )
                ShownLevel.MODERATE -> Unit
                ShownLevel.HIGH -> {
                    drawLine(glyph, Offset(480f, -650f), Offset(480f, -486f), strokeWidth = 76f, cap = StrokeCap.Round)
                    drawCircle(glyph, 42f, Offset(480f, -366f))
                }
            }
        }
    }
}

internal fun infoCardFill(dark: Boolean) = if (dark) SheetPalette.CardDark else Color(0xFFEFF5F6)

private val SAFETY_INFO_TEXT: TextStyle
    @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp)

/**
 * The one safety row, used on the place sheet and the route planner: the construction row's own metrics (26 dp sign,
 * 14 dp gap, 15 sp medium ink line, 13 sp gray line) with a trailing chevron. Only the shield carries the label color.
 */
@Composable
internal fun SafetyLevelRow(level: ShownLevel, title: String, sub: String, dark: Boolean, ink: Color, dim: Color, modifier: Modifier, card: Boolean = false, neutral: Boolean = false, onClick: () -> Unit) {
    val hitShape = if (card) RoundedCornerShape(16.dp) else RoundedCornerShape(8.dp)
    val desc = stringResource(R.string.safety_row_desc, title, sub)
    // The holographic barrier tape (SafetyTape) sits behind the place sheet's card on the row's worst state only; the planner's row never has it.
    val tape = card && SafetyTape.shows(level, neutral)
    val tapeBehind = if (tape) Modifier.safetyTape(dark, stringResource(R.string.safety_tape_text)) else Modifier
    val rowMod = if (card) {
        modifier.fillMaxWidth().clip(hitShape).background(infoCardFill(dark)).then(tapeBehind).heightIn(min = 53.dp)
            .dpadHighlight(hitShape).clickable(onClick = onClick).padding(horizontal = 16.dp)
    } else {
        modifier.fillMaxWidth().clip(hitShape).dpadHighlight(hitShape).clickable(onClick = onClick)
    }
    Row(
        rowMod.semantics(mergeDescendants = true) { contentDescription = desc },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The place sheet's info-row idiom: a 24 dp outline icon in the dim ink, the 15 sp info line (regular) in the
        // level color like Google's "Closed", the gray second line, a chevron. The word carries the level.
        // The shield always matches the title: the level's color, or dim for a row with no level.
        val shieldTint = if (neutral) dim else Color(SafetyUiLogic.levelTintArgb(level, dark))
        Icon(SymOutlined.Shield, contentDescription = null, tint = shieldTint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = if (card) 8.dp else 0.dp)) {
            val titleTint = if (tape) Color(SafetyTape.titleArgb(dark)) else if (neutral) ink else Color(SafetyUiLogic.levelTintArgb(level, dark))
            Text(title, style = SAFETY_INFO_TEXT, color = titleTint, maxLines = 2)
            Text(sub, style = SAFETY_INFO_TEXT.copy(fontSize = 13.sp, lineHeight = 18.sp), color = dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = Modifier.size(24.dp))
    }
}

private val AREA_WHOLE = setOf(SafetyArea.Scope.CITY, SafetyArea.Scope.REGION, SafetyArea.Scope.COUNTRY)

/** The place sheet's safety row (after the info group): every place or area with data shows one of the three labels; nothing without data. */
@Composable
internal fun SafetyPlaceRow(place: Place, dark: Boolean, ink: Color, dim: Color, travelCity: Boolean = false) {
    if (!SafetyNotes.on.value) return
    // The country the place itself reports (its country code, else its address) answers before the position does.
    val placeIso = remember(place.countryCode, place.address) {
        place.countryCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 }
            ?: SafetyPlaceCountry.isoOf(place.address)
    }
    // An area sheet describes the area as a whole (city, country); a business, address or neighborhood keeps the tier under its pin.
    val kind = remember(place, travelCity) { AreaEffectiveKind.of(AreaClassifier.classify(place), travelCity) }
    val scope = SafetyArea.scopeOf(kind)
    // Only an area's row reads the title, so a business whose name resolves a moment later is not looked up again.
    val area = if (scope == SafetyArea.Scope.PLACE) null else SheetArea(kind, place.name)
    val reading = rememberSafety(place.location, placeIso, SafetyArea.prefersHood(kind, place.category), area) ?: return
    val v = reading.view
    val level = v.level ?: return
    val title = stringResource(if (v.leveled) level.titleRes else R.string.safety_level_none)
    val sub = SafetyUiLogic.secondLine(v, place.name.takeIf { scope in AREA_WHOLE })
    SafetyLevelRow(level, title, sub, dark, ink, dim, Modifier.padding(horizontal = 4.dp).padding(top = 12.dp), card = true, neutral = !v.leveled) {
        SafetyOverlay.show(reading.assessment, place.name, place.location, placeIso)
    }
}

/**
 * The planner's row for the DESTINATION's area, under the incident rows in the same plain style. One assess per planned
 * destination (repository-cached, shared with the place row). Tap opens the safety page. Not drawn without data.
 * A "high crime along this walk" row is not built: it needs an assessment per sampled point of the walking line,
 * one network fetch per grid cell, which is not cheap enough for a row that draws while the route loads.
 */
@Composable
internal fun SafetyRouteWarning(dest: LatLng?, destName: String, dark: Boolean, modifier: Modifier = Modifier) {
    if (!SafetyNotes.on.value) return
    val reading = rememberSafety(dest) ?: return
    val v = reading.view
    val level = v.level ?: return
    if (dest == null) return
    val ink = if (dark) Color(0xFFE8EAED) else Color(0xFF202124)
    val dim = if (dark) Color(0xFFBDC1C6) else Color(0xFF5F6368)
    val title = stringResource(if (v.leveled) level.plannerTitleRes else R.string.safety_level_none)
    SafetyLevelRow(level, title, SafetyUiLogic.secondLine(v), dark, ink, dim, modifier, neutral = !v.leveled) { SafetyOverlay.show(reading.assessment, destName, dest) }
}
