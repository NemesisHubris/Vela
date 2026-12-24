package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Country figures under a regional view, city circles by population, land shaded in the country view. */
class SafetyOverviewBackdropTest {
    @Test fun `a city whose boundary is bundled is drawn in it, any other as its circle`() {
        fun city(south: Double, west: Double, north: Double, east: Double, name: String) =
            SafetyOverview.items(OverviewTier.CITY, south, west, north, east).first { it.name == name }
        for (c in listOf(city(48.5, 2.0, 49.2, 2.7, "Paris"), city(33.0, -112.6, 33.9, -111.5, "Phoenix"))) {
            assertTrue(c.name, c.rings.isEmpty() && SafetyOverview.inBoundary(c).rings.isNotEmpty())
        }
        val seoul = city(37.0, 126.5, 38.0, 127.5, "Seoul")
        assertTrue(SafetyOverview.inBoundary(seoul) === seoul)
    }

    // The Sao Paulo state view of the overview fixture: neighboring Parana and Minas Gerais are in view, so is the sea.
    private val south = -27.0; private val west = -52.0; private val north = -19.0; private val east = -43.0

    @Test fun `a regional view tints the land in it by its country figure`() {
        val back = SafetyOverview.backdrop(south, west, north, east)
        val br = back.firstOrNull { it.name == "Brazil" }
        assertTrue("Brazil's land is in the backdrop", br != null)
        assertTrue(br!!.rings.isNotEmpty())
        val cls = SafetyClassifier.country("BR", "Brazil", SafetyWorld.countries()["BR"]?.year)!!
        assertEquals(cls.label, br.label)
    }

    @Test fun `the coast of a regional view is where the coast is`() {
        val land = LandShapes.inView(37.0, -123.5, 38.5, -121.5)["US"]!!
        fun onLand(lat: Double, lng: Double) = land.any { SafetyCities.inRing(it, lat, lng) }
        // Ocean Beach, the Marin Headlands and Oakland; then the water 1.5 km off Ocean Beach and the middle of the bay.
        for ((lat, lng) in listOf(37.760 to -122.500, 37.840 to -122.520, 37.805 to -122.270)) assertTrue("$lat $lng", onLand(lat, lng))
        for ((lat, lng) in listOf(37.760 to -122.530, 37.700 to -122.300)) assertTrue("$lat $lng", !onLand(lat, lng))
    }

    @Test fun `every country the lookup knows by outline has a drawn shape`() {
        val drawn = LandShapes.inView(-90.0, -180.0, 90.0, 180.0).keys
        assertEquals(emptySet<String>(), SafetyCountryOutlines.landInView(-90.0, -180.0, 90.0, 180.0).keys - drawn)
    }

    @Test fun `the cities beside a neighborhood table are shaded with their own level`() {
        val (s, w, n, e) = listOf(37.70, -122.52, 37.95, -122.15)
        val hoods = SafetyHoods.shapesIn(s, w, n, e)
        val beside = UsNeighbors.beside(hoods, s, w, n, e)
        val names = beside.map { it.name }
        assertTrue("$names", names.containsAll(listOf("Berkeley", "Alameda", "Emeryville")))
        assertTrue("$names", names.none { it == "San Francisco" || it == "Oakland" })
        val berkeley = beside.first { it.name == "Berkeley" }
        assertEquals(SafetyUsLocal.at(app.vela.core.model.LatLng(37.8716, -122.2727))!!.label, berkeley.label)
        assertTrue("the same objects again", UsNeighbors.beside(hoods, s, w, n, e).zip(beside).all { (a, b) -> a === b })
    }

    @Test fun `open sea has no backdrop`() {
        assertTrue(SafetyOverview.backdrop(-30.0, -30.0, -25.0, -25.0).isEmpty())
    }

    @Test fun `a municipality and a bundled city circle can both be in view and the circle grows with residents`() {
        assertTrue(SafetyOverview.cityRadiusKm(12_000_000) > SafetyOverview.cityRadiusKm(1_000_000))
        assertTrue(SafetyOverview.cityRadiusKm(1_000_000) > SafetyOverview.cityRadiusKm(100_000))
        assertEquals(5.2, SafetyOverview.cityRadiusKm(100_000), 0.05)
        val items = SafetyOverview.items(OverviewTier.CITY, south, west, north, east)
        assertTrue(items.any { it.rings.isNotEmpty() })
        assertTrue(items.any { it.rings.isEmpty() && !it.dot })
    }

    @Test fun `the country view shades the land of each country under its dot`() {
        val dots = SafetyOverview.items(OverviewTier.COUNTRY, 35.0, -10.0, 60.0, 30.0)
        val land = SafetyOverview.backdrop(35.0, -10.0, 60.0, 30.0, detailed = false)
        assertTrue(dots.isNotEmpty() && dots.all { it.dot })
        assertTrue(land.size >= dots.size / 2)
        assertTrue(land.all { it.rings.isNotEmpty() })
    }
}
