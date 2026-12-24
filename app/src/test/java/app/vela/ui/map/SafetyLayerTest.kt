package app.vela.ui.map

import app.vela.core.model.LatLngBounds
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.ReportSquare
import app.vela.core.safety.ReportStep
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyHoods
import app.vela.core.safety.SafetyRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor

/** The pure rules of the safety map layer. */
class SafetyLayerTest {
    @Test fun `view rounds outward to the cache grid`() {
        val b = SafetyLayerLogic.roundBox(51.511, -0.141, 51.519, -0.129)
        assertEquals(51.50, b[0], 1e-9); assertEquals(-0.15, b[1], 1e-9)
        assertEquals(51.55, b[2], 1e-9); assertEquals(-0.10, b[3], 1e-9)
        assertEquals(b, SafetyLayerLogic.roundBox(51.512, -0.140, 51.518, -0.130))
    }

    @Test fun `the wide box holds the view and stays the same through a small pan`() {
        val view = LayerView(38.55, -121.53, 38.61, -121.46, 13.0)
        val wide = SafetyLayerLogic.wideBox(view, 0.125)
        assertEquals(listOf(38.5, -121.625, 38.625, -121.375), wide)
        assertEquals(wide, SafetyLayerLogic.wideBox(view.copy(south = 38.56, north = 38.62), 0.125))
        assertEquals("the world stays the world", listOf(-90.0, -180.0, 90.0, 180.0), SafetyLayerLogic.wideBox(LayerView(-80.0, -179.0, 80.0, 179.0, 1.0), 0.125))
        assertEquals(listOf(-1.0, 179.9, 1.0, -179.9), SafetyLayerLogic.wideBox(LayerView(-1.0, 179.9, 1.0, -179.9, 9.0), 0.125))
    }

    @Test fun `boxes meet and hold, across the antimeridian too`() {
        val a = listOf(0.0, 0.0, 2.0, 2.0)
        assertTrue(SafetyLayerLogic.boxesMeet(a, listOf(1.0, 1.0, 3.0, 3.0)))
        assertFalse(SafetyLayerLogic.boxesMeet(a, listOf(3.0, 0.0, 4.0, 2.0)))
        assertTrue(SafetyLayerLogic.boxesMeet(listOf(0.0, 179.0, 1.0, -179.0), listOf(0.0, -180.0, 1.0, -179.5)))
        assertTrue(SafetyLayerLogic.boxHolds(a, listOf(0.5, 0.5, 1.0, 1.0)))
        assertFalse(SafetyLayerLogic.boxHolds(a, listOf(0.5, 0.5, 1.0, 2.5)))
        assertEquals(180.0, SafetyRepository.centerLng(179.9, -179.9), 1e-9)
        assertTrue(SafetyRepository.lngInBox(-179.95, 179.9, -179.9))
    }

    @Test fun `chips map to their categories`() {
        assertEquals(SafetyCategory.entries.toSet(), SafetyLayerLogic.categoriesFor(SafetyChip.ALL))
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS), SafetyLayerLogic.categoriesFor(SafetyChip.VIOLENCE))
        assertEquals(setOf(SafetyCategory.THEFT_PERSON, SafetyCategory.BIKE_THEFT), SafetyLayerLogic.categoriesFor(SafetyChip.THEFT))
        assertEquals(setOf(SafetyCategory.VEHICLE), SafetyLayerLogic.categoriesFor(SafetyChip.CAR_BREAK_INS))
    }

    @Test fun `a chip whose kinds the screen lacks is disabled and draws as All`() {
        val brazil = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE)
        assertTrue(SafetyLayerLogic.chipEnabled(SafetyChip.ALL, emptySet()))
        assertFalse(SafetyLayerLogic.chipEnabled(SafetyChip.THEFT, brazil))
        assertEquals(SafetyChip.ALL, SafetyLayerLogic.effectiveChip(SafetyChip.THEFT, brazil))
        assertEquals(SafetyChip.VIOLENCE, SafetyLayerLogic.effectiveChip(SafetyChip.VIOLENCE, brazil))
    }

    @Test fun `a chip shows the highest level among its kinds`() {
        val kinds = mapOf(SafetyCategory.VIOLENCE to CrimeLabel.LOW, SafetyCategory.ROBBERY to CrimeLabel.HIGH)
        assertEquals(CrimeLabel.MODERATE, SafetyLayerLogic.labelUnder(CrimeLabel.MODERATE, kinds, SafetyChip.ALL))
        assertEquals(CrimeLabel.HIGH, SafetyLayerLogic.labelUnder(CrimeLabel.MODERATE, kinds, SafetyChip.VIOLENCE))
        assertNull(SafetyLayerLogic.labelUnder(CrimeLabel.MODERATE, kinds, SafetyChip.CAR_BREAK_INS))
    }

    @Test fun `street reports are held back by the notes switch, then the connection, then low data mode`() {
        assertNull(SafetyLayerLogic.held(notesOn = true, offline = false, lowData = false))
        assertEquals(ReportState.NOTES_OFF, SafetyLayerLogic.held(notesOn = false, offline = true, lowData = true))
        assertEquals(ReportState.OFFLINE, SafetyLayerLogic.held(notesOn = true, offline = true, lowData = true))
        assertEquals(ReportState.LOW_DATA, SafetyLayerLogic.held(notesOn = true, offline = false, lowData = true))
    }

    private val violence = setOf(SafetyCategory.VIOLENCE)
    private fun square(row: Int, col: Int, count: Int) =
        ReportSquare(LatLngBounds(row / 200.0, col / 200.0, (row + 1) / 200.0, (col + 1) / 200.0), mapOf(SafetyCategory.VIOLENCE to count), mapOf(SafetyCategory.VIOLENCE to 20.0))

    @Test fun `squares of one step run together and only outer corners are rounded`() {
        val lone = SafetyLayerLogic.patches(listOf(square(7700, -24300, 60)), violence).single()
        assertEquals(ReportStep.MORE, lone.step)
        assertEquals("four rounded corners", 4 * 5 * 2, lone.ring.size)
        assertTrue(lone.ring.filterIndexed { i, _ -> i % 2 == 0 }.all { it in 38.5 - 1e-9..38.505 + 1e-9 })
        assertTrue(lone.ring.filterIndexed { i, _ -> i % 2 == 1 }.all { it in -121.5 - 1e-9..-121.495 + 1e-9 })
        val pair = SafetyLayerLogic.patches(listOf(square(7700, -24300, 60), square(7700, -24299, 60)), violence)
        assertEquals("the shared side stays straight", listOf((2 * 5 + 2) * 2, (2 * 5 + 2) * 2), pair.map { it.ring.size })
        val mixed = SafetyLayerLogic.patches(listOf(square(7700, -24300, 60), square(7700, -24299, 1)), violence)
        assertEquals(listOf(ReportStep.MORE, ReportStep.FEWER), mixed.map { it.step })
        val inner = (0 until 9).map { square(7700 + it / 3, -24300 + it % 3, if (it == 4) 60 else 1) }
        val patches = SafetyLayerLogic.patches(inner, violence)
        assertEquals("nine squares and the four corners the middle one gives up", 9 + 4, patches.size)
        assertEquals(1, patches.count { it.step == ReportStep.MORE })
        assertTrue("a kind nobody publishes draws nothing", SafetyLayerLogic.patches(listOf(square(1, 1, 60)), setOf(SafetyCategory.BIKE_THEFT)).isEmpty())
    }

    @Test fun `street reports and area levels are never both on the map or in the legend`() {
        val hood = SafetyHoods.shapesIn(38.57, -121.50, 38.58, -121.49)
        val both = SafetyMapState(answered = true, areas = hood, reports = SafetyReports(listOf(square(7716, -24299, 60)), 0, false))
        assertTrue(SafetyLayerLogic.showsStreets(both, SafetyChip.ALL))
        assertEquals(listOf(SafetyLayerLogic.LegendEntry.FEWER, SafetyLayerLogic.LegendEntry.TYPICAL, SafetyLayerLogic.LegendEntry.MORE), SafetyLayerLogic.legendEntries(both, SafetyChip.ALL))
        assertEquals(SafetyLayerLogic.Caption.STREETS, SafetyLayerLogic.caption(both, SafetyChip.ALL))
        assertFalse("a kind the reports lack falls back to the areas", SafetyLayerLogic.showsStreets(both, SafetyChip.CAR_BREAK_INS))
        assertEquals(SafetyLayerLogic.Caption.AREAS, SafetyLayerLogic.caption(both, SafetyChip.CAR_BREAK_INS))
    }

    @Test fun `street steps have their own colors and the legend names the level of the area under them`() {
        for (dark in listOf(false, true)) {
            val levels = CrimeLabel.entries.map { SafetyLayerLogic.fill(it, dark) }
            assertTrue(ReportStep.entries.none { SafetyLayerLogic.fill(it, dark) in levels })
        }
        val more = SafetyReports(listOf(square(7716, -24299, 60)), 0, false)
        val low = AreaFigure("Northern Ireland", CrimeLabel.LOW, FigureScope.COUNTRY, "2026", mapOf(SafetyCategory.VIOLENCE to CrimeLabel.MODERATE))
        val state = SafetyMapState(answered = true, figure = low, reports = more)
        assertEquals(CrimeLabel.LOW, SafetyLayerLogic.levelUnderStreets(state, SafetyChip.ALL))
        assertEquals(CrimeLabel.MODERATE, SafetyLayerLogic.levelUnderStreets(state, SafetyChip.VIOLENCE))
        val hood = SafetyHoods.shapesIn(38.57, -121.50, 38.58, -121.49).first()
        assertEquals(hood.label, SafetyLayerLogic.levelUnderStreets(SafetyMapState(answered = true, reports = more, centerArea = hood), SafetyChip.ALL))
        assertNull("levels on the map need no second mention", SafetyLayerLogic.levelUnderStreets(SafetyMapState(answered = true, figure = low), SafetyChip.ALL))
    }

    @Test fun `a few street reports or a part of them never turn off the levels of the areas`() {
        val box = listOf(38.55, -121.52, 38.60, -121.47)
        val hoods = SafetyHoods.shapesIn(38.55, -121.52, 38.60, -121.47)
        val all = (7710 until 7720).flatMap { row -> (-24304 until -24294).map { col -> square(row, col, 9) } }
        fun state(squares: List<ReportSquare>, partial: Boolean = false, areas: List<app.vela.core.safety.HoodShape> = hoods) =
            SafetyMapState(answered = true, areas = areas, reports = SafetyReports(squares, 0, partial), box = box)
        assertTrue(SafetyLayerLogic.showsStreets(state(all), SafetyChip.ALL))
        for (thin in listOf(state(all.take(3)), state(all, partial = true))) {
            assertFalse(SafetyLayerLogic.showsStreets(thin, SafetyChip.ALL))
            assertEquals(SafetyLayerLogic.Caption.AREAS, SafetyLayerLogic.caption(thin, SafetyChip.ALL))
            assertFalse(SafetyLayerLogic.LegendEntry.MORE in SafetyLayerLogic.legendEntries(thin, SafetyChip.ALL))
            val spot = all.first { s -> hoods.any { it.holds(s.bounds.south + 0.002, s.bounds.west + 0.002) } }.bounds
            assertTrue("a tap opens the area", SafetyLayerLogic.tapHit(thin, spot.south + 0.002, spot.west + 0.002, SafetyChip.ALL)!!.isNotEmpty())
        }
        assertTrue("with nothing shaded a few reports are better than none", SafetyLayerLogic.showsStreets(state(all.take(3), partial = true, areas = emptyList()), SafetyChip.ALL))
    }

    @Test fun `areas around a center in none of them still speak for the view, a few at its edge do not`() {
        val hoods = SafetyHoods.shapesIn(38.53, -121.56, 38.62, -121.44)
        val view = LayerView(38.55, -121.52, 38.60, -121.47, 13.0)
        val around = hoods.filterNot { it.holds(view.centerLat, view.centerLng) }
        assertTrue(SafetyLayerLogic.standFor(view, hoods))
        assertTrue(SafetyLayerLogic.standFor(view, around))
        val davis = LayerView(38.52, -121.77, 38.57, -121.72, 13.0)
        assertFalse(SafetyLayerLogic.standFor(davis, hoods))
        assertFalse(SafetyLayerLogic.standFor(view, emptyList()))
    }

    @Test fun `no figure is never drawn as low`() {
        assertNull(SafetyLayerLogic.labelUnder(CrimeLabel.NONE, emptyMap(), SafetyChip.ALL))
        assertEquals(SafetyPalette.NO_DATA, SafetyLayerLogic.fill(CrimeLabel.NONE, dark = false))
    }

    @Test fun `the caption says what the colors are, or that there is no data`() {
        val hood = SafetyHoods.shapesIn(38.57, -121.50, 38.58, -121.49)
        assertEquals(SafetyLayerLogic.Caption.LOADING, SafetyLayerLogic.caption(SafetyMapState(), SafetyChip.ALL))
        assertEquals(SafetyLayerLogic.Caption.NO_DATA, SafetyLayerLogic.caption(SafetyMapState(answered = true), SafetyChip.ALL))
        assertEquals(SafetyLayerLogic.Caption.AREAS, SafetyLayerLogic.caption(SafetyMapState(answered = true, areas = hood), SafetyChip.ALL))
        val figure = AreaFigure("Davis", CrimeLabel.MODERATE, FigureScope.CITY, "2025", emptyMap())
        assertEquals(SafetyLayerLogic.Caption.FIGURE, SafetyLayerLogic.caption(SafetyMapState(answered = true, areas = hood, figure = figure), SafetyChip.ALL))
    }

    @Test fun `where the reports stand takes the second line of the legend, unless there is no figure at all`() {
        val hood = SafetyHoods.shapesIn(38.57, -121.50, 38.58, -121.49)
        fun line(state: ReportState, areas: List<app.vela.core.safety.HoodShape> = hood) =
            SafetyLayerLogic.reportLine(SafetyMapState(answered = true, areas = areas, reportState = state), SafetyChip.ALL)
        assertEquals(setOf(ReportState.NONE, ReportState.SHOWN), ReportState.entries.filterNot { line(it) }.toSet())
        assertFalse(line(ReportState.EMPTY, emptyList()))
        assertTrue(line(ReportState.OFFLINE, emptyList()))
    }

    @Test fun `each second line of the legend fits one line`() {
        val strings = java.io.File("src/main/res/values/strings.xml").readText()
        val longest = "Dec 2025 to Nov 2026"
        val lines = Regex("<string name=\"(safety_(?:map|figure|reports)_[a-z_]+)\">([^<]*)<").findAll(strings).filter { it.groupValues[1] !in setOf("safety_map_none", "safety_figure_title", "safety_figure_area") }.toList()
        assertTrue(lines.size > 15)
        for (l in lines) assertTrue(l.value, l.groupValues[2].replace("%1\$s", if (l.groupValues[1] == "safety_reports_since") "Nov 30, 2026" else longest).length <= 50)
    }

    @Test fun `a tap hits the square of reports, else the area that holds it, and only what the chip shows`() {
        val hood = SafetyHoods.shapesIn(38.57, -121.50, 38.58, -121.49).first { it.holds(38.5816, -121.4944) || it.holds(38.575, -121.495) }
        val (lat, lng) = if (hood.holds(38.5816, -121.4944)) 38.5816 to -121.4944 else 38.575 to -121.495
        val areas = SafetyMapState(answered = true, areas = listOf(hood))
        assertEquals(hood.name, SafetyLayerLogic.tapHit(areas, lat, lng, SafetyChip.ALL))
        val state = areas.copy(reports = SafetyReports(listOf(square((lat * 200).toInt(), floor(lng * 200).toInt(), 9)), 0, false))
        assertEquals("the square on the map, not the area under it", "", SafetyLayerLogic.tapHit(state, lat, lng, SafetyChip.VIOLENCE))
        assertEquals(hood.name, SafetyLayerLogic.tapHit(state, lat, lng, SafetyChip.CAR_BREAK_INS))
        assertNull(SafetyLayerLogic.tapHit(state, 0.0, 0.0, SafetyChip.ALL))
    }
}
