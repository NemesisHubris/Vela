package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.roundToInt

/** The baked `outlines.bin` against the two JSON files it is built from ([SafetyCountryOutlines]). */
class OutlinesBakeTest {
    private fun source(file: String, list: String): JsonObject =
        parseObject(javaClass.getResource("/app/vela/core/safety/$file")!!.readText())!![list] as JsonObject

    /** Each outline's polygons by key. A country in the detailed file is one polygon of all its rings. */
    private fun countries() = source("country_outlines.json", "countries").mapValues { (_, rings) -> listOf(rings.items()) }
    private fun lands() = source("land_outlines.json", "land").mapValues { (_, land) -> (land as JsonObject)["r"]!!.items().map { it.items() } }

    private fun JsonElement.items(): List<JsonElement> = this as JsonArray

    private fun bake(vararg lists: Map<String, List<List<JsonElement>>>): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        for (outlines in lists) {
            out.writeInt(outlines.size)
            for ((key, polygons) in outlines) {
                out.writeByte(key.length); out.writeBytes(key)
                out.writeInt(polygons.size)
                for (rings in polygons) {
                    out.writeInt(rings.size)
                    for (ring in rings) {
                        out.writeInt(ring.items().size)
                        for (value in ring.items()) {
                            val units = (value.dbl()!! * SafetyCountryOutlines.UNITS).roundToInt()
                            assertEquals("$key keeps every decimal", value.dbl()!!, units / SafetyCountryOutlines.UNITS, 0.0)
                            out.writeInt(units)
                        }
                    }
                }
            }
        }
        return bytes.toByteArray()
    }

    @Test fun `the baked outlines match their sources`() {
        val expected = bake(countries(), lands())
        val baked = javaClass.getResourceAsStream(SafetyCountryOutlines.RESOURCE)?.use { it.readBytes() }
        if (baked == null || !baked.contentEquals(expected)) File("build/outlines.bin").writeBytes(expected)
        assertArrayEquals("a source changed: copy core/build/outlines.bin to core/src/main/resources/app/vela/core/safety", expected, baked)
    }
}
