package app.vela.core.safety

import app.vela.core.model.LatLng

/**
 * The boundary of a bundled city row that no area table outlines (`city_outlines.json`, built by `tools/safety/city_outlines.py`): Paris from
 * the French mapping agency IGN (Etalab Open License 2.0), Rome from the Italian statistics office through geoBoundaries (CC BY 3.0).
 */
object CityOutlines {
    private const val RESOURCE = "/app/vela/core/safety/city_outlines.json"

    private val table: Map<String, List<DoubleArray>> by lazy {
        val body = CityOutlines::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }
        val rings = parseObject(body.orEmpty())?.let(::AreaRings) ?: return@lazy emptyMap()
        rings.keys.associateWith(rings::of)
    }

    /** The rings of the bundled city whose figure stands for [p]; empty when there is none, or its boundary is not known. */
    fun at(p: LatLng): List<DoubleArray> = SafetyWorld.cityAt(p)?.let { table["${it.iso2}/${it.name}"] }.orEmpty()
}
