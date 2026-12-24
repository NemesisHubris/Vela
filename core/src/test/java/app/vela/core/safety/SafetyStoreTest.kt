package app.vela.core.safety

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext

class SafetyStoreTest {
    private val dir = Files.createTempDirectory("safety").toFile()

    private fun store(maxBytes: Long = 1_000_000) = FileSafetyStore(dir, maxBytes, Dispatchers.Unconfined)

    @After fun cleanUp() { dir.deleteRecursively() }

    @Test fun `an entry is read back by a new store and the newest write wins`() {
        store().apply { put("a", 1, "{}"); put("a", 2, "{\n\"x\":1}"); put("b", 3, "{}") }
        assertEquals(2, dir.listFiles()!!.size)
        assertEquals(2L to "{\n\"x\":1}", store().get("a"))
        assertEquals(3L to "{}", store().get("b"))
        assertNull(store().get("c"))
    }

    @Test fun `a file name never shows the place in the key`() {
        store().put("a:sacramento:38.5800:-121.4900", 1, "{}")
        assertTrue(dir.listFiles()!!.single().name.matches(Regex("[0-9a-f]{64}")))
    }

    @Test fun `the oldest files go once the folder is over its size`() {
        val s = store(maxBytes = 250)
        val old = System.currentTimeMillis() - 100_000
        for (i in 0 until 3) {
            val before = dir.listFiles().orEmpty().toSet()
            s.put("k$i", i.toLong(), "x".repeat(100))
            (dir.listFiles()!!.toSet() - before).single().setLastModified(old + i * 10_000)
        }
        val fresh = store()
        assertNull(fresh.get("k0"))
        assertEquals(1L, fresh.get("k1")!!.first)
        assertEquals(2L, fresh.get("k2")!!.first)
    }

    @Test fun `expired files are deleted and newer ones stay`() {
        val now = System.currentTimeMillis()
        store().put("old", 1, "{}")
        dir.listFiles()!!.single().setLastModified(now - FileSafetyStore.MAX_AGE_MS - 60_000)
        store().put("new", 2, "{}")
        store().deleteExpired(nowMs = now)
        assertEquals(1, dir.listFiles()!!.size)
        assertNull(store().get("old"))
        assertEquals(2L, store().get("new")!!.first)
    }

    @Test fun `a file that is not an entry is a miss`() {
        store().put("a", 1, "{}")
        dir.listFiles()!!.single().writeText("garbage")
        assertNull(store().get("a"))
    }

    @Test fun `clearing empties the memory and the folder, with a write that was still waiting`() {
        val waiting = ArrayDeque<Runnable>()
        val writer = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
        }
        store().put("a", 1, "{}")
        val s = FileSafetyStore(dir, writer = writer)
        s.get("a")
        s.put("b", 2, "{}")
        s.clear()
        assertNull(s.get("a"))
        assertNull(s.get("b"))
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
        assertEquals(0, dir.listFiles()!!.size)
        s.put("c", 3, "{}")
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
        assertEquals(3L to "{}", store().get("c"))
    }

    @Test fun `the memory store drops the least recently used entry`() {
        val s = MemorySafetyStore(maxEntries = 2)
        s.put("a", 1, "{}")
        s.put("b", 2, "{}")
        s.get("a")
        s.put("c", 3, "{}")
        assertNull(s.get("b"))
        assertEquals(1L, s.get("a")!!.first)
        assertEquals(3L, s.get("c")!!.first)
    }

    @Test fun `a full store keeps its size and its newest entries`() {
        val s = store(maxBytes = 1_000)
        for (i in 0 until 50) s.put("k$i", i.toLong(), "x".repeat(100))
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 1_000)
        s.put("k49", 99, "{}") // a rewrite counts once
        assertTrue(dir.listFiles()!!.size in 5..9)
    }

    @Test fun `an entry stored while an older one is read is not replaced by it`() {
        val s = MemorySafetyStore()
        s.put("a", 2, "new")
        assertEquals(2L to "new", s.putIfAbsent("a", 1L to "old"))
        assertEquals(2L to "new", s.get("a"))
        assertEquals(1L to "old", s.putIfAbsent("b", 1L to "old"))
    }
}
