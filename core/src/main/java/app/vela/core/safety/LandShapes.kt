package app.vela.core.safety

import java.nio.ByteBuffer

/**
 * The land of each country as the regional map tints it (`land_shapes.bin`, Natural Earth 1:10m, thinned to about 330 m by
 * `tools/safety/land_shapes.py`, which has the layout). For drawing only: which country a point is in is up to
 * [SafetyCountryOutlines]. The file is kept as it is read, and only the rings in view are decoded.
 */
internal object LandShapes {
    private const val RESOURCE = "/app/vela/core/safety/land_shapes.bin"
    private const val UNIT = 1e-3

    /** Two letters of the country, then five ints: the box and the position of the points. */
    private const val ENTRY_BYTES = 22

    private val data: ByteBuffer by lazy {
        val bytes = try { LandShapes::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes() } } catch (e: Exception) { null }
        ByteBuffer.wrap(bytes ?: ByteArray(4))
    }

    /** The rings whose box meets the view, by country, as flat lat, lng pairs. */
    fun inView(south: Double, west: Double, north: Double, east: Double): Map<String, List<DoubleArray>> {
        val count = data.getInt(0)
        val out = LinkedHashMap<String, ArrayList<DoubleArray>>()
        for (e in 0 until count) {
            val at = 4 + e * ENTRY_BYTES
            if (!boxMeetsView(DoubleArray(4) { data.getInt(at + 2 + 4 * it) * UNIT }, south, west, north, east)) continue
            val iso = "${data.get(at).toInt().toChar()}${data.get(at + 1).toInt().toChar()}"
            out.getOrPut(iso) { ArrayList() } += PackedSteps(data, 4 + count * ENTRY_BYTES + data.getInt(at + 18)).ring(UNIT)
        }
        return out
    }
}
