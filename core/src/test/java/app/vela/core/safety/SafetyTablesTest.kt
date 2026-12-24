package app.vela.core.safety

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class SafetyTablesTest {
    private val reader = SafetyHoods.reader

    @After fun restore() {
        SafetyHoods.reader = reader
        SafetyHoods.reset()
    }

    @Test fun `only the last four cities stay parsed`() {
        val read = ArrayList<String>()
        SafetyHoods.reset()
        SafetyHoods.reader = { path -> read += path.substringAfterLast('/').removeSuffix(".json"); null }
        for (id in listOf("a", "b", "c", "d", "a", "e", "a", "b")) SafetyHoods.city(id)
        assertEquals(listOf("a", "b", "c", "d", "e", "b"), read)
    }

    @Test fun `a release drops the parsed tables and the next use reads them again`() {
        val area = AreaTables.load("ke_counties.json")
        val fine = FineTables.load(FineLevels.TOKYO_RESOURCE)
        assertSame(area, AreaTables.load("ke_counties.json"))
        SafetyTables.release()
        assertNotSame(area, AreaTables.load("ke_counties.json"))
        assertNotSame(fine, FineTables.load(FineLevels.TOKYO_RESOURCE))
        assertEquals(area.rows.keys, AreaTables.load("ke_counties.json").rows.keys)
    }
}
