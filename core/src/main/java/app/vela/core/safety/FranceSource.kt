package app.vela.core.safety

import kotlinx.serialization.json.JsonObject

/**
 * France, commune level: the commune holding the place from `geo.api.gouv.fr/communes?lat&lon` (name and INSEE code), then its row in the
 * bundled commune table of the Interior Ministry's statistical service ([BundledCounts.FRANCE]). The ministry's own query service takes
 * 6 to 15 seconds for one commune. Annual, 2025. The reference is the national rate per 1,000 residents ([NATIONAL_PER_1000], the 18
 * regions of the regional table summed for 2025). The unit is the whole commune, so a notice says "in the commune of X": a big city is one
 * commune and its counts say how many offences, not where. No data for a place outside France: null, never "quiet".
 */
class FranceSource internal constructor(
    private val fetcher: SafetyFetcher,
    private val table: BundledCounts,
) : SafetySource {
    constructor(fetcher: SafetyFetcher) : this(fetcher, BundledCounts.FRANCE)

    override val id = "fr-ssmsi"
    override val attribution = "French Ministry of the Interior (Etalab open license)"

    private class Commune(val code: String, val name: String)

    override suspend fun load(req: SafetyRequest) = (loadResult(req) as? SafetyResult.Data)?.value

    override suspend fun loadResult(req: SafetyRequest): SafetyResult<SafetyData> {
        val f = { d: Double -> "%.5f".format(java.util.Locale.ROOT, d) }
        val geo = fetcher.get("https://geo.api.gouv.fr/communes?lat=${f(req.center.lat)}&lon=${f(req.center.lng)}&fields=nom,code") ?: return SafetyResult.Failed
        val commune = parseCommune(geo) ?: return SafetyResult.Empty
        // The figures of a small commune are withheld: that is this commune, not a source that is down.
        val row = table.find(commune.code) ?: return SafetyResult.Empty
        return SafetyResult.Data(AreaData(id, commune.name, AreaUnit.COMMUNE, row.counts, row.residents, NATIONAL_PER_1000, "the French national rate", row.period))
    }

    private fun parseCommune(body: String): Commune? {
        val o = parseArray(body)?.firstOrNull() as? JsonObject ?: return null
        return Commune(o.s("code") ?: return null, o.s("nom") ?: return null)
    }

    companion object {
        /** 2025 national totals over residents, per 1,000 (regional table, 68.35 M residents): the indicators of the table summed the same way. */
        val NATIONAL_PER_1000: Map<SafetyCategory, Double> = mapOf(
            SafetyCategory.VIOLENCE to 3.156,
            SafetyCategory.ROBBERY to 0.836,
            SafetyCategory.THEFT_PERSON to 9.101,
            SafetyCategory.VEHICLE to 6.635,
        )
    }
}
