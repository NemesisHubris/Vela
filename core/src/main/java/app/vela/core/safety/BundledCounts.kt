package app.vela.core.safety

import java.io.InputStream

/** One line of a [BundledCounts] table. A kind that is not in [counts] is withheld by the source. [name] is empty where the lookup of the place gives it. */
internal class CountRow(val period: String, val name: String, val residents: Int, val counts: Map<SafetyCategory, Int>)

/**
 * Official counts by area code, bundled because their service takes seconds to answer (`tools/safety/annual_counts.py` writes them).
 * A lookup reads the file line by line and keeps nothing.
 */
internal class BundledCounts(private val open: () -> InputStream?) {
    /** The row of [key], null when the table has none. Reads a file: not for the main thread. */
    fun find(key: String): CountRow? = open()?.bufferedReader()?.use { lines ->
        val period = lines.readLine()?.substringAfter('\t') ?: return null
        val kinds = lines.readLine()?.split('\t')?.drop(FIXED)?.map { k -> SafetyCategory.entries.first { it.key == k } } ?: return null
        val start = "$key\t"
        val cells = lines.lineSequence().firstOrNull { it.startsWith(start) }?.split('\t') ?: return null
        val counts = kinds.zip(cells.drop(FIXED)).mapNotNull { (kind, n) -> n.toIntOrNull()?.let { kind to it } }.toMap()
        CountRow(period, cells[1], cells[2].toInt(), counts)
    }

    companion object {
        /** The columns before the counts: key, name, residents. */
        private const val FIXED = 3

        /** French communes, 2025 (Interior Ministry, Etalab Open License 2.0), by INSEE code. A commune with every kind withheld is left out. */
        val FRANCE = of("fr_communes.tsv")

        /** Israeli localities, 2025 (Israel Police and the 2022 census, data.gov.il), by the Hebrew name as [Nominatim.loose] spells it. */
        val ISRAEL = of("il_localities.tsv")

        /** The six cities of [MexicoSource] and the `national` sums (SESNSP, CC BY 4.0), by municipality code; its period is the last month counted. */
        val MEXICO = of("mx_cities.tsv")

        private fun of(resource: String) = BundledCounts { BundledCounts::class.java.getResourceAsStream("/app/vela/core/safety/$resource") }
    }
}
