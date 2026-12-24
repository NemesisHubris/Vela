package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrimeMappingTownsTest {
    @Test fun `the table reads, and no town is in two tables`() {
        val towns = UsTownAreas.read("crimemapping").map { it.id }
        assertTrue(towns.size > 100)
        val others = (UsTownAreas.read("cityprotect") + UsTownAreas.read("official")).map { it.id }
        assertEquals(emptySet<String>(), towns.toSet() intersect others.toSet())
        assertEquals(towns.size, towns.toSet().size)
    }

    @Test fun `a town answers with its own name, inside the box of the city next to it too`() {
        assertEquals("crimemapping-chula-vista-ca", SafetyProfiles.at(LatLng(32.640, -117.050))?.id)
        assertEquals("crimemapping-lincoln-ne", SafetyProfiles.at(LatLng(40.813, -96.703))?.id)
        assertEquals("crimemapping-compton-ca", SafetyProfiles.at(LatLng(33.895, -118.220))?.id)
    }
}
