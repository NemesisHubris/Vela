package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** R8 moves classes to another package in a release build, so a resource path without a leading slash is found in tests and missing in the app. */
class ResourcePathTest {
    @Test fun `every bundled table is read by its full path`() {
        val relative = Regex("""getResourceAsStream\("[^/]""")
        val found = File("src/main/java").walk().filter { it.extension == "kt" && relative.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), found)
    }
}
