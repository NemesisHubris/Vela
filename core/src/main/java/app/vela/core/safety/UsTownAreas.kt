package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds

/**
 * The towns a set of US feeds answers for, from a bundled table (`us_towns_<name>.tsv`): id, name, residents and the
 * town's outline as rectangles on a grid (south, west, north, east in 1/1000 degree). The rectangles follow the town's own border, so a
 * point in the next town never asks for this one's reports. A last column, where a table has one, names the categories the town's agency
 * publishes. `tools/us-feed-towns.py` writes the tables.
 */
internal object UsTownAreas {
    class Town(val id: String, val name: String, val residents: Int, val boxes: List<LatLngBounds>, val tracked: Set<SafetyCategory>? = null) {
        fun contains(p: LatLng): Boolean = boxes.hold(p)
    }

    fun read(table: String): List<Town> =
        (UsTownAreas::class.java.getResourceAsStream("/app/vela/core/safety/us_towns_$table.tsv") ?: error("us_towns_$table.tsv is missing"))
            .bufferedReader().useLines { lines -> lines.filter { it.isNotBlank() && !it.startsWith("#") }.map(::town).toList() }

    private fun town(line: String): Town {
        val columns = line.split('\t')
        val (id, name, residents, boxes) = columns
        val tracked = columns.getOrNull(4)?.split(',')?.map { key -> SafetyCategory.entries.first { it.key == key } }?.toSet()
        return Town(id, name, residents.toInt(), boxes.split(' ').map { box ->
            val (s, w, n, e) = box.split(',').map { it.toInt() / 1000.0 }
            LatLngBounds(s, w, n, e)
        }, tracked)
    }

    /** One profile per town of [table], each read against its own surroundings because the feed has no total for a town. */
    fun profiles(table: String, sourceId: String): List<SafetyProfile> = read(table).map {
        SafetyProfile("$sourceId-${it.id}", it.name, it.residents, it.boxes, sourceId, fixedBaseline = true, placeBaseline = true)
    }
}
