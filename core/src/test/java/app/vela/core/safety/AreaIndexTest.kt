package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.roundToInt

/** The baked box index ([AreaIndex]) against the tables it is built from. */
class AreaIndexTest {
    private val folder = File("src/main/resources/app/vela/core/safety")

    /** Every table in the [AreaTable] layout (the only one with a `ref_name`) that has outlines, by file name. */
    private fun outlineTables(): Map<String, AreaTable> =
        folder.listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }
            .map { it.name to it.readText() }
            .filter { (_, body) -> "\"ref_name\"" in body }
            .associate { (name, body) -> name to AreaTables.parse(body) }
            .filterValues { it.boxes.isNotEmpty() }

    private fun bake(tables: Map<String, AreaTable>): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeInt(tables.size)
        for ((name, table) in tables) { out.writeUTF(name); out.writeInt(table.boxes.size) }
        fun box(vararg edges: Double) = edges.forEach { out.writeInt((it * AreaIndex.UNITS).roundToInt()) }
        for (table in tables.values) {
            val all = table.boxes
            box(all.minOf { it.south }, all.minOf { it.west }, all.maxOf { it.north }, all.maxOf { it.east })
            for (b in all) box(b.south, b.west, b.north, b.east)
        }
        return bytes.toByteArray()
    }

    @Test fun `the baked index matches the tables`() {
        val expected = bake(outlineTables())
        val baked = AreaIndex::class.java.getResourceAsStream(AreaIndex.RESOURCE)?.use { it.readBytes() }
        if (baked == null || !baked.contentEquals(expected)) File("build/area_index.bin").writeBytes(expected)
        assertArrayEquals("a table changed: copy core/build/area_index.bin to core/$folder", expected, baked)
    }

    @Test fun `a box from the index is the table's own box to the last digit`() {
        for ((name, table) in outlineTables()) {
            val boxes = AreaIndex.boxes(name, 0.03)
            assertEquals(name, table.boxes.size, boxes.size)
            table.boxes.zip(boxes).forEach { (own, b) ->
                assertEquals(name, listOf(own.south - 0.03, own.west - 0.03, own.north + 0.03, own.east + 0.03), listOf(b.south, b.west, b.north, b.east))
            }
        }
    }

    @Test fun `a point is held by a box and not by the gap between two`() {
        fun square(south: Double, west: Double) = listOf(doubleArrayOf(south, west, south, west + 1, south + 1, west + 1, south + 1, west))
        val table = AreaTable("2025", "the rate", null, emptyMap(), mapOf("A" to square(38.0, -122.0), "B" to square(40.0, -120.0)))
        val boxes = AreaIndex.parse(bake(mapOf("none.json" to AreaTable("", "", null, emptyMap(), mapOf("C" to square(0.0, 0.0))), "two.json" to table)).inputStream())
            .getValue("two.json")
        assertTrue(boxes.hold(LatLng(38.5, -121.5)))
        assertTrue(boxes.hold(LatLng(40.5, -119.5)))
        assertFalse("inside the box around both, in neither", boxes.hold(LatLng(39.5, -120.5)))
        assertFalse("another table's box", boxes.hold(LatLng(0.5, 0.5)))
        assertFalse(boxes.hold(LatLng(38.5, -122.05)))
        assertTrue("within the margin", boxes.widened(0.1).hold(LatLng(38.5, -122.05)))
    }

    @Test fun `every profile has a box and an unknown table has none`() {
        assertEquals(emptyList<String>(), SafetyProfiles.all.filter { it.boxes.isEmpty() }.map { it.id })
        assertTrue(AreaIndex.boxes("missing.json").isEmpty())
    }

    @Test fun `callers at the same time share one parsed table`() = runBlocking {
        val tables = List(8) { async(Dispatchers.Default) { AreaTables.load("sg_npc.json") } }.awaitAll()
        for (t in tables) assertSame(tables[0], t)
    }
}

/** Outline rings of the bundled tables, plain or encoded ([AreaRings]). */
class AreaRingsTest {
    private fun rings(json: String) = AreaTables.parse(json).rings

    @Test fun `an encoded ring reads the same doubles as the plain one`() {
        val plain = rings("""{"u":{},"geo":{"A":[[38.5449,-121.7405,38.55,-121.7,38.6001,-121.72]]}}""")
        val line = app.vela.core.data.google.PolylineCodec.encode(listOf(LatLng(38.5449, -121.7405), LatLng(38.55, -121.7), LatLng(38.6001, -121.72)), 4)
        val encoded = rings("""{"u":{},"geo_digits":4,"geo":{"A":[${kotlinx.serialization.json.JsonPrimitive(line)}]}}""")
        assertArrayEquals(plain.getValue("A").single(), encoded.getValue("A").single(), 0.0)
    }

    @Test fun `a ring of two points is dropped`() {
        assertTrue(rings("""{"u":{},"geo":{"A":[[38.5,-121.7,38.6,-121.7]]}}""").isEmpty())
    }
}
