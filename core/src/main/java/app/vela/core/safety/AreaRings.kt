package app.vela.core.safety

import app.vela.core.data.google.PolylineCodec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The outlines of a bundled table as flat lat, lng pairs. A ring is either a list of numbers or, in about a third of the room, an encoded
 * polyline with the table's `geo_digits` decimals; both read to the same doubles.
 */
internal class AreaRings(root: JsonObject) {
    private val geo = root["geo"] as? JsonObject
    private val digits = root["geo_digits"].dbl()?.toInt() ?: 5

    val keys: Set<String> get() = geo?.keys.orEmpty()

    /** The rings of one area; a ring of fewer than three points is dropped. */
    fun of(key: String): List<DoubleArray> = (geo?.get(key) as? JsonArray)?.mapNotNull { ring(it) }.orEmpty()

    private fun ring(e: JsonElement): DoubleArray? = when (e) {
        is JsonPrimitive -> PolylineCodec.decode(e.content, digits).let { path -> DoubleArray(path.size * 2) { if (it % 2 == 0) path[it / 2].lat else path[it / 2].lng } }
        is JsonArray -> e.mapNotNull { it.dbl() }.toDoubleArray()
        else -> null
    }?.takeIf { it.size >= 6 && it.size % 2 == 0 }
}
