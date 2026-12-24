package app.vela.ui.map

import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyHoods
import app.vela.core.safety.SafetyRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test fun `weight falls with age and clamps`() {
        assertEquals(1.0, SafetyLayerLogic.weight(20_000, 20_000), 1e-9)
        assertEquals(0.676, SafetyLayerLogic.weight(20_000 - 182, 20_000), 0.001)
        assertEquals(0.35, SafetyLayerLogic.weight(20_000 - 900, 20_000), 1e-9)
        assertEquals(1.0, SafetyLayerLogic.weight(20_010, 20_000), 1e-9)
    }

    @Test fun `street reports are held back by the notes switch, then the connection, then low data mode`() {
        assertNull(SafetyLayerLogic.held(notesOn = true, offline = false, lowData = false))
        assertEquals(ReportState.NOTES_OFF, SafetyLayerLogic.held(notesOn = false, offline = true, lowData = true))
        assertEquals(ReportState.OFFLINE, SafetyLayerLogic.held(notesOn = true, offline = true, lowData = true))
        assertEquals(ReportState.LOW_DATA, SafetyLayerLogic.held(notesOn = true, offline = false, lowData = true))
    }

    /** [perSpot] reports on each corner of a [side] x [side] grid 0.005 degrees apart. */
    private fun grid(side: Int, perSpot: Int) = (0 until side * side).flatMap { i ->
        List(perSpot) { SafetyPoint(38.55 + i / side * 0.005, -121.50 + i % side * 0.005, SafetyCategory.VIOLENCE, 1.0) }
    }

    @Test fun `heat strength follows how busy the view is, so a big city is no solid sheet`() {
        val busy = SafetyLayerLogic.heatStrength(grid(10, 200))
        val calm = SafetyLayerLogic.heatStrength(grid(10, 20))
        busy.zip(calm).forEach { (b, c) -> assertTrue("zoom ${b.first}", b.second < c.second) }
        assertTrue("closer in, fewer reports share one spot", busy.zipWithNext().all { (a, b) -> a.second <= b.second })
    }

    @Test fun `a lone report is pale at every zoom and shows on a street`() {
        val lone = SafetyLayerLogic.heatStrength(grid(1, 1)).map { (zoom, strength) -> zoom to 0.3989 * strength }
        assertTrue(lone.all { (_, density) -> density < 0.3 })
        assertTrue("clear up to 0.08", lone.last().second > 0.2)
    }

    @Test fun `the caption says what the colors are, or that there is no data`() {
        val hood = SafetyHoods.shapesIn(38.57, -121.50, 38.58, -121.49)
        assertEquals(SafetyLayerLogic.Caption.LOADING, SafetyLayerLogic.caption(SafetyMapState()))
        assertEquals(SafetyLayerLogic.Caption.NO_DATA, SafetyLayerLogic.caption(SafetyMapState(answered = true)))
        assertEquals(SafetyLayerLogic.Caption.AREAS, SafetyLayerLogic.caption(SafetyMapState(answered = true, areas = hood)))
        val figure = AreaFigure("Davis", CrimeLabel.MODERATE, FigureScope.CITY, "2025", emptyMap())
        assertEquals(SafetyLayerLogic.Caption.FIGURE, SafetyLayerLogic.caption(SafetyMapState(answered = true, areas = hood, figure = figure)))
    }

    @Test fun `a tap hits the area that holds it, else a report near it, and only what the chip shows`() {
        val hood = SafetyHoods.shapesIn(38.57, -121.50, 38.58, -121.49).first { it.holds(38.5816, -121.4944) || it.holds(38.575, -121.495) }
        val (lat, lng) = if (hood.holds(38.5816, -121.4944)) 38.5816 to -121.4944 else 38.575 to -121.495
        val finger = 0.001 to 0.001
        assertEquals(hood.name, SafetyLayerLogic.tapHit(SafetyMapState(answered = true, areas = listOf(hood)), lat, lng, finger, SafetyChip.ALL))
        val report = SafetyPoint(0.0, 179.9995, SafetyCategory.VIOLENCE, 1.0)
        val state = SafetyMapState(answered = true, reports = SafetyReports(listOf(report), 0, false))
        assertEquals("", SafetyLayerLogic.tapHit(state, 0.0, -179.9998, finger, SafetyChip.VIOLENCE))
        assertNull(SafetyLayerLogic.tapHit(state, 0.0, -179.9998, finger, SafetyChip.THEFT))
        assertNull(SafetyLayerLogic.tapHit(state, 0.002, -179.9998, finger, SafetyChip.ALL))
    }
}
