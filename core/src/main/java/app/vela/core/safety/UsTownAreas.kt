package app.vela.core.safety

import app.vela.core.model.LatLngBounds

/**
 * The towns a set of US feeds answers for, from a bundled table (`us_towns_<name>.tsv`): id, name, residents and the
 * town's outline as rectangles on a grid (south, west, north, east in 1/1000 degree). The rectangles follow the town's own border, so a
 * point in the next town never asks for this one's reports. `tools/us-feed-towns.py` writes the tables.
 */
internal object UsTownAreas {
    class Town(val id: String, val name: String, val residents: Int, val boxes: List<LatLngBounds>)

    fun read(table: String): List<Town> =
        (UsTownAreas::class.java.getResourceAsStream("us_towns_$table.tsv") ?: error("us_towns_$table.tsv is missing"))
            .bufferedReader().useLines { lines -> lines.filter { it.isNotBlank() && !it.startsWith("#") }.map(::town).toList() }

    private fun town(line: String): Town {
        val (id, name, residents, boxes) = line.split('\t')
        return Town(id, name, residents.toInt(), boxes.split(' ').map { box ->
            val (s, w, n, e) = box.split(',').map { it.toInt() / 1000.0 }
            LatLngBounds(s, w, n, e)
        })
    }
}
