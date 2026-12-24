package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Read from the sources, as [FullPagesHideMapTest] does: neither the page's host nor the connectivity callback runs in a JVM test. */
class SafetyHostingTest {
    private fun source(name: String) = File("src/main/java/app/vela/ui/map/$name").readText()

    @Test fun theSafetyPageStaysOutOfPictureInPicture() {
        val calls = source("MapScreen.kt").lines().filter { "SafetyHost()" in it }
        assertEquals(1, calls.size)
        assertTrue(calls.single().trim().startsWith("if (!pipUi) "))
    }

    /** Back online with a place open, its safety row comes without a map move. */
    @Test fun theOfflineFlagFollowsConnectivity() {
        val body = source("MapViewModel.kt").substringAfter("private fun observeConnectivity()").substringBefore("private fun offlineNow()")
        assertTrue("SafetyNotes.offline.value = false" in body.substringAfter("if (!off) {").substringBefore("} else if"))
        assertTrue("SafetyNotes.offline.value = off" in body.substringAfter("navSession.offline = off").substringBefore("staleJob"))
    }
}
