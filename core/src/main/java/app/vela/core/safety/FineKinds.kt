package app.vela.core.safety

/**
 * One bundled [FineTable] whose counts are keyed by [SafetyCategory] name: a country or city answered a level finer than its own source.
 * [id] is that source's id, so the profile and the cached answers see the same source.
 */
internal class FineKinds(
    val id: String,
    val resource: String,
    val attribution: String,
    val unit: AreaUnit,
    val levelLabel: String,
    val referenceName: String,
) {
    /**
     * The unit holding the point, else the nearest within the edge rule; null away from every unit. A kind the table counts somewhere and
     * not in this unit is a published zero. A unit under [FineLevels.MIN_RESIDENTS] residents shows counts and no rate.
     */
    fun at(lat: Double, lng: Double): AreaData? {
        val table = FineTables.load(resource)
        if (table.units.isEmpty() || table.refResidents <= 0) return null
        val unitHere = table.unitNear(lat, lng) ?: return null
        val tracked = table.ref.keys.mapNotNull { KINDS[it] }.toSet()
        if (tracked.isEmpty()) return null
        return AreaData(
            id, unitHere.name, unit,
            counts = tracked.associateWith { unitHere.counts[it.name] ?: 0 },
            residents = unitHere.residents.takeIf { it >= FineLevels.MIN_RESIDENTS },
            referencePer1000 = tracked.associateWith { (table.ref[it.name] ?: 0) * 1000.0 / table.refResidents },
            referenceName = referenceName, period = table.period, tracked = tracked, compare = true, levelLabel = levelLabel,
        )
    }

    /** This table first, then [base] for a point in none of its units. */
    fun before(base: SafetySource): SafetySource = FineFirstSource(base, attribution, ::at, { FineTables.load(resource) })

    companion object {
        private val KINDS = SafetyCategory.entries.associateBy { it.name }

        val NETHERLANDS = FineKinds(
            "nl-cbs", "nl_neighborhoods.json",
            "Dutch police and Statistics Netherlands, recorded crime by neighborhood (CC BY 4.0); neighborhood outlines and residents 2026 (CC BY 4.0)",
            AreaUnit.NEIGHBOURHOOD, "neighborhood level", "the Dutch national rate",
        )

        /** Police Scotland states no license for its ward workbook. */
        val SCOTLAND = FineKinds(
            "scot-council", "scot_wards.json",
            "Police Scotland, recorded crime by ward 2025; National Records of Scotland residents 2021 and Office for National Statistics ward outlines (Open Government Licence v3.0)",
            AreaUnit.NEIGHBOURHOOD, "ward level", "the Scottish rate",
        )

        val BERLIN = FineKinds(
            "de-kreis", "de_berlin.json",
            "Berlin Police, crime atlas 2025 by neighborhood (CC BY-SA); neighborhood outlines Amt für Statistik Berlin-Brandenburg (CC BY 3.0 DE)",
            AreaUnit.NEIGHBOURHOOD, "neighborhood level", "the Berlin rate",
        )

        val OSAKA = FineKinds(
            "jp-prefecture", "jp_osaka.json",
            "Osaka Prefectural Police, thefts by block 2025 (open data, CC BY 4.0 compatible); Statistics Bureau of Japan, 2020 census small-area outlines and residents (e-Stat)",
            AreaUnit.NEIGHBOURHOOD, "neighborhood level", "the Osaka Prefecture rate",
        )
    }
}
