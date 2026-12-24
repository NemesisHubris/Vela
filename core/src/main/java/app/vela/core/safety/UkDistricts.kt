package app.vela.core.safety

import app.vela.core.model.LatLng

/**
 * England and Wales by community safety partnership, nearly always one council district (`gb_districts.json`, built by
 * `tools/safety/uk_districts.py`): the Home Office's recorded crime of twelve months against the England and Wales rate. It gives every place its
 * label, and its counts where the street-level feed has none (Greater Manchester Police sends it nothing). Four Kent districts are not in it,
 * because the force could not assign its reports to them; a place there reads the national figure.
 */
object UkDistricts {
    const val RESOURCE = "gb_districts.json"
    const val ID = "gb-district"
    private const val ATTRIBUTION =
        "Home Office, police recorded crime by community safety partnership; ONS population estimates and boundaries (Open Government Licence)"

    fun source(fetcher: SafetyFetcher): SafetySource =
        AreaTableSource(ID, ATTRIBUTION, RESOURCE, AreaUnit.MUNICIPALITY, ScotlandAreas.LOCATOR, fetcher, levelLabel = "district level")

    fun profile(): SafetyProfile = SafetyProfile(ID, "England and Wales", 62_000_000, AreaIndex.boxes(RESOURCE, 0.02), ID, fixedBaseline = true, iso = "GB")

    /** The label of the district holding [p]; null outside England and Wales. */
    fun at(p: LatLng): CrimeClassification? {
        if (!AreaIndex.boxes(RESOURCE, 0.02).hold(p)) return null
        val table = AreaTables.load(RESOURCE)
        val row = table.rows[table.keyAt(p.lat, p.lng) ?: AreaEdge.keyNear(table, p.lat, p.lng) ?: return null] ?: return null
        val ref = table.ref ?: return null
        fun kinds(r: AreaRow) = listOf(
            SafetyCategory.VIOLENCE to r.violence, SafetyCategory.ROBBERY to r.robbery, SafetyCategory.VEHICLE to r.vehicle, SafetyCategory.THEFT_PERSON to r.person,
        ).mapNotNull { (c, n) -> n?.let { c to it } }.toMap()
        val counts = kinds(row)
        val data = AreaData(
            ID, row.name, AreaUnit.MUNICIPALITY, counts, row.residents, kinds(ref).mapValues { it.value * 1000.0 / ref.residents },
            table.referenceName, table.period, counts.keys, compare = true,
        )
        return SafetyScorer.areaClassification(data, p, "Home Office, police recorded crime")
    }
}
