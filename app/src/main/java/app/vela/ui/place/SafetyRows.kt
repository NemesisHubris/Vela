package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.graphics.Color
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
internal fun rememberSafety(
    loc: LatLng?, placeIso: String? = null, preferHood: Boolean = false, area: SheetArea? = null,
): SafetyReading? {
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

internal fun infoCardFill(dark: Boolean) = if (dark) SheetPalette.CardDark else Color(0xFFEFF5F6)

private val SAFETY_INFO_TEXT: TextStyle
    @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp)

/**
 * The one safety row, used on the place sheet ([card]) and the route planner, in the place sheet's info-row style: a 24 dp outline
 * shield, a 15 sp title in the level's color, a 13 sp gray line and a chevron. A [neutral] row has figures but no level, so its shield
 * is gray and its title plain.
 */
@Composable
internal fun SafetyLevelRow(
    level: ShownLevel, title: String, sub: String, dark: Boolean, ink: Color, dim: Color, modifier: Modifier,
    card: Boolean = false, neutral: Boolean = false, onClick: () -> Unit,
) {
    val description = stringResource(R.string.safety_row_desc, title, sub)
    // The barrier tape sits behind the place sheet's card on the row's worst state only; the planner's row never has it.
    val tape = card && SafetyTape.shows(level, neutral)
    val levelColor = Color(SafetyUiLogic.levelTintArgb(level, dark))
    val titleColor = when {
        tape -> Color(SafetyTape.titleArgb(dark))
        neutral -> ink
        else -> levelColor
    }
    val surface = if (card) modifier.safetyCard(dark, tape, onClick) else modifier.plainRow(onClick)
    Row(
        surface.semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SymOutlined.Shield, contentDescription = null, tint = if (neutral) dim else levelColor, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = if (card) 8.dp else 0.dp)) {
            Text(title, style = SAFETY_INFO_TEXT, color = titleColor, maxLines = 2)
            Text(
                sub, style = SAFETY_INFO_TEXT.copy(fontSize = 13.sp, lineHeight = 18.sp), color = dim,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Sym.ChevronRight, contentDescription = null, tint = dim, modifier = Modifier.size(24.dp))
    }
}

/** The place sheet's card behind a safety row, with the barrier tape when [tape] is set. */
@Composable
private fun Modifier.safetyCard(dark: Boolean, tape: Boolean, onClick: () -> Unit): Modifier {
    val shape = RoundedCornerShape(16.dp)
    val tapeBehind = if (tape) Modifier.safetyTape(dark, stringResource(R.string.safety_tape_text)) else Modifier
    return fillMaxWidth().clip(shape).background(infoCardFill(dark)).then(tapeBehind).heightIn(min = 53.dp)
        .dpadHighlight(shape).clickable(onClick = onClick).padding(horizontal = 16.dp)
}

private fun Modifier.plainRow(onClick: () -> Unit): Modifier {
    val shape = RoundedCornerShape(8.dp)
    return fillMaxWidth().clip(shape).dpadHighlight(shape).clickable(onClick = onClick)
}

/** The scopes whose sheet is about the whole area its title names. */
private val WHOLE_AREA_SCOPES = setOf(SafetyArea.Scope.CITY, SafetyArea.Scope.REGION, SafetyArea.Scope.COUNTRY)

/**
 * The place sheet's safety row (after the info group): every place or area with data shows one of the three labels; nothing without
 * data.
 */
@Composable
internal fun SafetyPlaceRow(place: Place, dark: Boolean, ink: Color, dim: Color, travelCity: Boolean = false) {
    if (!SafetyNotes.on.value) return
    // The country the place itself reports (its country code, else its address) answers before the position does.
    val placeIso = remember(place.countryCode, place.address) {
        place.countryCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 }
            ?: SafetyPlaceCountry.isoOf(place.address)
    }
    // An area sheet describes the area as a whole (city, country); a business, address or neighborhood keeps the tier under its pin.
    val kind = remember(place, travelCity) {
        AreaEffectiveKind.of(AreaClassifier.classify(place), travelCity)
    }
    val scope = SafetyArea.scopeOf(kind)
    // Only an area's row reads the title, so a business whose name resolves a moment later is not looked up again.
    val area = if (scope == SafetyArea.Scope.PLACE) null else SheetArea(kind, place.name)
    val reading = rememberSafety(place.location, placeIso, SafetyArea.prefersHood(kind, place.category), area) ?: return
    val view = reading.view
    val level = view.level ?: return
    val title = stringResource(if (view.leveled) level.titleRes else R.string.safety_level_none)
    val sub = SafetyUiLogic.secondLine(view, place.name.takeIf { scope in WHOLE_AREA_SCOPES })
    SafetyLevelRow(
        level, title, sub, dark, ink, dim, Modifier.padding(horizontal = 4.dp).padding(top = 12.dp),
        card = true, neutral = !view.leveled,
    ) {
        SafetyOverlay.show(reading.assessment, place.name, place.location, placeIso)
    }
}

/**
 * The planner's row for the DESTINATION's area, under the incident rows in the same plain style. One assess per planned
 * destination (repository-cached, shared with the place row). Tap opens the safety page. Not drawn without data.
 */
@Composable
internal fun SafetyRouteWarning(dest: LatLng?, destName: String, dark: Boolean, modifier: Modifier = Modifier) {
    if (!SafetyNotes.on.value) return
    val reading = rememberSafety(dest) ?: return
    val view = reading.view
    val level = view.level ?: return
    if (dest == null) return
    val ink = if (dark) Color(0xFFE8EAED) else Color(0xFF202124)
    val dim = if (dark) Color(0xFFBDC1C6) else Color(0xFF5F6368)
    val title = stringResource(if (view.leveled) level.plannerTitleRes else R.string.safety_level_none)
    SafetyLevelRow(level, title, SafetyUiLogic.secondLine(view), dark, ink, dim, modifier, neutral = !view.leveled) {
        SafetyOverlay.show(reading.assessment, destName, dest)
    }
}
