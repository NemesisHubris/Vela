package app.vela.ui.place

import app.vela.core.safety.SafetyCategory
import app.vela.ui.icons.SymOutlined
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/** Each kind has its own row icon; the house is break and enter only. */
class SafetyCategoryIconTest {
    @Test fun `theft has its own icon and the house means break and enter`() {
        val keys = listOf("violence", "robbery", "break_enter", "theft_person", "theft", "vehicle", "bike")
        val icons = keys.map { categoryIcon(it, null) }
        assertEquals(keys.size, icons.toSet().size)
        assertSame(SymOutlined.Home, categoryIcon("break_enter", null))
        assertNotSame(SymOutlined.Home, categoryIcon("theft", null))
        assertNotSame(SymOutlined.Home, categoryIcon(null, null))
        assertSame(categoryIcon("vehicle", null), categoryIcon(null, SafetyCategory.VEHICLE))
    }
}
