package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the map shades is what the place sheet says: each neighborhood in its own outline and its own label. */
class SafetyHoodShapesTest {
    private fun HoodShape.contains(lat: Double, lng: Double) = polygons.any { rings ->
        SafetyCities.inRing(rings.first(), lat, lng) && rings.drop(1).none { SafetyCities.inRing(it, lat, lng) }
    }

    /** The centers of the grid cells in the box, [step] degrees apart. */
    private fun cells(box: DoubleArray, step: Double): List<LatLng> =
        generateSequence(box[0] + step / 2) { it + step }.takeWhile { it < box[2] }.flatMap { lat ->
            generateSequence(box[1] + step / 2) { it + step }.takeWhile { it < box[3] }.map { lng -> LatLng(lat, lng) }
        }.toList()

    @Test fun `every grid cell in a neighborhood is shaded with the label its place sheet shows`() {
        for (id in listOf("sacramento", "sf", "nyc", "chicago")) {
            val city = SafetyHoods.city(id)!!
            val box = SafetyHoods.index().first { it.id == id }.box
            val shapes = SafetyHoods.shapesIn(box[0], box[1], box[2], box[3])
            var checked = 0
            for (p in cells(box, 2 * SafetyRepository.CELL_DEG)) {
                val unit = city.unitAt(p.lat, p.lng) ?: continue
                val shape = shapes.first { it.contains(p.lat, p.lng) }
                assertEquals("$id ${unit.name}", SafetyClassifier.unit(city, unit)!!.label, shape.label)
                checked++
            }
            assertTrue("$id checked $checked cells", checked > 100)
        }
    }

    @Test fun `the polygons of every bundled unit cover exactly the unit, holes left open`() {
        for (entry in SafetyHoods.index()) {
            val city = SafetyHoods.city(entry.id)!!
            assertEquals(entry.id, city.units.size, city.shapes.size)
            for ((unit, shape) in city.units.zip(city.shapes)) {
                val step = (unit.box[2] - unit.box[0]).coerceAtLeast(unit.box[3] - unit.box[1]) / 12
                for (p in cells(unit.box, step)) {
                    assertEquals("${entry.id} ${unit.name} $p", unit.contains(p.lat, p.lng), shape.contains(p.lat, p.lng))
                }
            }
        }
    }

    @Test fun `an island in a hole is a polygon of its own`() {
        fun square(from: Double, to: Double) = doubleArrayOf(from, from, from, to, to, to, to, from)
        val outer = square(0.0, 10.0); val hole = square(2.0, 8.0); val island = square(4.0, 6.0)
        val polygons = HoodCity.polygonsOf(listOf(island, outer, hole))
        assertEquals(2, polygons.size)
        assertSame(island, polygons[0].single())
        assertSame(outer, polygons[1][0])
        assertSame(hole, polygons[1][1])
    }

    @Test fun `a view gets only the neighborhoods it meets, and none away from every table`() {
        val all = SafetyHoods.city("sacramento")!!.shapes
        val part = SafetyHoods.shapesIn(38.57, -121.50, 38.58, -121.49)
        assertTrue(part.isNotEmpty() && part.size < all.size)
        assertTrue(part.all { it in all })
        assertTrue(SafetyHoods.shapesIn(38.53, -121.77, 38.56, -121.72).isEmpty())
        // Fiji: a view across the antimeridian.
        assertTrue(SafetyHoods.shapesIn(-19.0, 176.0, -16.0, -178.0).isEmpty())
    }
}
