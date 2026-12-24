package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The map shades a bundled area in its own outline, with the label its place sheet shows, and asks nobody for it. */
class AreaShapesTest {
    private val noNetwork = SafetyFetcher(SafetyHttp { _, _, _ -> error("no request expected") })
    private val repository = SafetyRepository(SafetySources.default(noNetwork))

    private fun around(p: LatLng, half: Double = 0.03) = repository.shapesIn(p.lat - half, p.lng - half, p.lat + half, p.lng + half)

    private fun shapeAt(p: LatLng) = around(p).first { it.holds(p.lat, p.lng) }

    @Test fun `cities around the world have outlines with no request`() {
        val cities = mapOf(
            "San Francisco" to LatLng(37.7749, -122.4194), "Tokyo" to LatLng(35.6812, 139.7671), "Sydney" to LatLng(-33.8688, 151.2093),
            "Sao Paulo" to LatLng(-23.5505, -46.6333), "Buenos Aires" to LatLng(-34.6037, -58.3816), "Rio de Janeiro" to LatLng(-22.9068, -43.1729),
            "Berlin" to LatLng(52.5200, 13.4050), "Prague" to LatLng(50.0755, 14.4378), "Singapore" to LatLng(1.3521, 103.8198),
            "Edinburgh" to LatLng(55.9533, -3.1883), "Seoul" to LatLng(37.5665, 126.9780),
        )
        for ((name, p) in cities) assertTrue(name, around(p).isNotEmpty())
        assertTrue("no table covers Davis", around(LatLng(38.5449, -121.7405)).isEmpty())
    }

    @Test fun `an area's color is the label of its place sheet`() = runBlocking {
        val cities = listOf(LatLng(-33.8688, 151.2093), LatLng(52.5200, 13.4050), LatLng(-34.6037, -58.3816), LatLng(28.6139, 77.2090), LatLng(4.7110, -74.0721), LatLng(-6.7924, 39.2083), LatLng(52.2297, 21.0122))
        for (p in cities) {
            assertEquals("$p", repository.assess(p)!!.classification!!.label, shapeAt(p).label)
        }
    }

    @Test fun `Madrid has its outline, with the label of its place sheet`() = runBlocking {
        val madrid = LatLng(40.4168, -3.7038)
        assertEquals("Madrid", shapeAt(madrid).name)
        assertEquals(repository.assess(madrid)!!.classification!!.label, shapeAt(madrid).label)
    }

    @Test fun `Paris and Rome have the boundary their figure covers`() {
        for ((center, outside) in mapOf(LatLng(48.8566, 2.3522) to LatLng(48.95, 2.35), LatLng(41.9028, 12.4964) to LatLng(42.5, 12.5))) {
            val rings = CityOutlines.at(center)
            assertTrue(rings.any { SafetyCities.inRing(it, center.lat, center.lng) })
            assertFalse(rings.any { SafetyCities.inRing(it, outside.lat, outside.lng) })
        }
        assertTrue(CityOutlines.at(LatLng(0.0, -30.0)).isEmpty())
    }

    @Test fun `the same area is the same object, so an unchanged view needs no upload`() {
        val p = LatLng(-33.8688, 151.2093)
        assertEquals(around(p), around(p))
    }

    @Test fun `the point inside a bent area is inside it`() {
        // A U: the middle of its box is in the open part.
        val bent = doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 2.0, 2.0, 2.0, 2.0, 6.0, 10.0, 6.0, 10.0, 9.0, 0.0, 9.0)
        val p = pointInside(listOf(bent))
        assertTrue(SafetyCities.inRing(bent, p.lat, p.lng))
        assertFalse(SafetyCities.inRing(bent, 5.0, 4.5))
    }

    @Test fun `only the sources that list reports are asked for a close map view`() {
        assertTrue(repository.listsReportsAt(LatLng(37.7749, -122.4194)))
        assertTrue(repository.listsReportsAt(LatLng(51.5074, -0.1278)))
        assertFalse(repository.listsReportsAt(LatLng(48.8566, 2.3522)))
        assertFalse(repository.listsReportsAt(LatLng(38.5449, -121.7405)))
    }
}
