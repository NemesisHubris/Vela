package app.vela.core.safety

import app.vela.core.model.LatLngBounds
import java.util.Locale

/** The source and profile behind Canada's bundled levels. */
internal const val CANADA_ID = "ca-cma"

/**
 * The area-table sources (`AreaTableSource` over the bundled tables) and the profiles that route places to them. [SafetyProfiles] and [SafetySources] only splice these lists in,
 * so a new country is one entry here. Order inside [early] and [late] matters as in [SafetyProfiles]: first box wins.
 */
object WorldAreaProfiles {
    private fun b(s: Double, w: Double, n: Double, e: Double) = LatLngBounds(s, w, n, e)
    private fun p(id: String, name: String, residents: Int, box: LatLngBounds, source: String) =
        SafetyProfile(id, name, residents, listOf(box), source, fixedBaseline = true)

    /**
     * Victoria in three boxes that stay on the Victorian side of the Murray (the New South Wales box above them holds the
     * border strip, and a New South Wales town in a Victorian box would answer no data); placed before New South Wales.
     */
    val early: Array<SafetyProfile> = arrayOf(
        SafetyProfile(
            "au-vic", "Victoria", 6_700_000,
            listOf(b(-39.2, 141.1, -37.6, 150.05), b(-37.6, 141.1, -36.15, 147.9), b(-36.15, 141.1, -35.4, 143.5)),
            "au-vic-csa", fixedBaseline = true,
        ),
        // The ACT sits inside the New South Wales box; its suburb outlines come first and a place outside them goes to the New South Wales source.
        SafetyProfile("au-act", "Australian Capital Territory", 450_000, AreaIndex.boxes("au_act_suburbs.json", 0.003), "au-act", fixedBaseline = true),
    )

    /** After every entry of [SafetyProfiles] but the Eurostat country boxes. */
    val late: List<SafetyProfile> = listOf(
        // South Korea before Japan: the Japan box also holds the peninsula, and the first box wins.
        SafetyProfile("kr-district", "South Korea", 51_000_000, AreaIndex.boxes("kr_districts.json", 0.03), "kr-district", fixedBaseline = true),
        p("jp-prefecture", "Japan", 124_000_000, b(24.0, 122.9, 45.6, 146.0), "jp-prefecture"),
        SafetyProfile(
            CANADA_ID, "Canada", 40_000_000, AreaIndex.boxes("ca_cma.json"), CANADA_ID, fixedBaseline = true,
        ),
        // A municipal police service outside every CMA (its own box gate; the CMA source above chains to it for a place in a CMA box).
        SafetyProfile("ca-police", "Canada", 40_000_000, AreaIndex.boxes("ca_police.json"), "ca-police", fixedBaseline = true),
        // Sweden in three boxes that keep off Finland's west coast, Estonia and Latvia (a box point in Norway or the Torne valley goes to the Eurostat table through `otherwise`).
        SafetyProfile(
            "se-kommun", "Sweden", 10_500_000,
            listOf(b(55.35, 11.0, 62.0, 19.2), b(62.0, 11.9, 65.8, 21.0), b(65.8, 11.9, 69.1, 24.17)),
            "se-kommun", fixedBaseline = true,
        ),
        // Uruguay before Brazil: the Rio Grande do Sul outline box holds most of it.
        SafetyProfile("uy-department", "Uruguay", 3_400_000, AreaIndex.boxes("uy_departments.json", 0.02), "uy-department", fixedBaseline = true),
        SafetyProfile(
            "br-municipality", "Brazil", 213_000_000, AreaIndex.boxes("br_municipalities.json", 0.1), "br-municipality", fixedBaseline = true,
        ),
        SafetyProfile("in-state", "India", 1_400_000_000, AreaIndex.boxes("in_states.json", 0.05), "in-state", fixedBaseline = true),
        SafetyProfile("mx-municipality", "Mexico", 126_000_000, AreaIndex.boxes("mx_municipalities.json", 0.02), "mx-municipality", fixedBaseline = true),
        // Singapore before Malaysia: the Johor district boxes reach the island.
        SafetyProfile("sg-npc", "Singapore", 3_700_000, AreaIndex.boxes("sg_npc.json", 0.005), "sg-npc", fixedBaseline = true),
        SafetyProfile("my-district", "Malaysia", 33_000_000, AreaIndex.boxes("my_districts.json", 0.02), "my-district", fixedBaseline = true),
        SafetyProfile("cr-canton", "Costa Rica", 5_200_000, AreaIndex.boxes("cr_cantons.json", 0.02), "cr-canton", fixedBaseline = true),
        // Ceuta and Melilla sit south of the Spain country box; two small boxes route them to the Eurostat source, whose Spain hook answers from the municipal table.
        p("es-ceuta", "Ceuta", 83_000, b(35.84, -5.40, 35.93, -5.26), "eurostat-region"),
        p("es-melilla", "Melilla", 87_000, b(35.26, -3.00, 35.34, -2.90), "eurostat-region"),
        SafetyProfile("co-municipality", "Colombia", 53_000_000, AreaIndex.boxes("co_municipalities.json", 0.03), "co-municipality", fixedBaseline = true),
        SafetyProfile("pe-district", "Peru", 34_000_000, AreaIndex.boxes("pe_districts.json", 0.03), "pe-district", fixedBaseline = true),
        SafetyProfile("cl-comuna", "Chile", 20_000_000, AreaIndex.boxes("cl_comunas.json", 0.03), "cl-comuna", fixedBaseline = true),
        SafetyProfile("au-wa", "Western Australia", 2_980_000, listOf(b(-35.5, 112.8, -13.5, 129.0)), "au-wa", fixedBaseline = true),
        SafetyProfile("ar-ba-comuna", "Buenos Aires", 3_100_000, AreaIndex.boxes("ar_ba_comunas.json", 0.003), "ar-ba-comuna", fixedBaseline = true),
        SafetyProfile("au-nt", "Northern Territory", 260_000, AreaIndex.boxes("au_nt_areas.json", 0.0), "au-nt", fixedBaseline = true),
        p("tw-township", "Taiwan", 23_400_000, b(21.8, 119.3, 25.4, 122.1), "tw-township"),
    ) + EuropeMunicipal.profiles() + AfricaSubnational.profiles()
}

object WorldAreaSources {
    /** Spain by municipality: not a profile of its own (a test pins Madrid to the Eurostat profile), asked first by the Eurostat source for a place in Spain. */
    fun spain(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "es-municipality", "Ministerio del Interior, Balance de Criminalidad by municipality, sexual offenses not counted as violence (Ley 37/2007 reuse); Wikidata population (CC0) and Eurostat national population; geoBoundaries outlines (CC BY 4.0)",
        "es_municipalities.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher,
    )

    /**
     * Canada's levels behind the census metropolitan area: a municipal police service outside every CMA, then the province or territory.
     * The `ca-cma` source answers through this chain, so a place in a CMA box but outside the CMA outline still gets the finest level there is.
     */
    private fun canadaPolice(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "ca-police", "Statistics Canada, crime statistics by police department (Open Government License, Canada)",
        "ca_police.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "police service level",
        otherwise = canadaProvince(fetcher),
    )

    private fun canadaProvince(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "ca-prov", "Statistics Canada, police-reported crime by province and territory, table 35-10-0177 (OGL Canada); province and territory boundaries (Esri Canada copy)",
        "ca_prov.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher, levelLabel = "province level",
    )

    /** Mexico City's 16 boroughs are rows of the municipal table, keys 09002 to 09017. */
    private val MEXICO_CITY_BOROUGHS = (2..17).associate { "%05d".format(Locale.ROOT, 9000 + it) to "borough level" }

    /** Japan by prefecture: also the level a place outside the Osaka neighborhoods answers at. */
    private fun japanPrefecture(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "jp-prefecture", "National Police Agency recorded offences by prefecture, police yearbook 2025; 2025 census, preliminary counts; GSI reverse geocoder",
        "jp_prefectures.json", AreaUnit.REGION, AreaTableSource.JAPAN_PREFECTURE, fetcher, levelLabel = "prefecture level",
    )

    fun all(fetcher: SafetyFetcher): List<SafetySource> = listOf(
        canadaPolice(fetcher), canadaProvince(fetcher),
        AreaTableSource(
            "au-vic-csa", "Crime Statistics Agency Victoria, recorded offences by local government area (CC BY 4.0); ABS ASGS 2021 boundaries",
            "au_vic_lga.json", AreaUnit.MUNICIPALITY, AreaTableSource.australiaLga(setOf("2")), fetcher, levelLabel = "council area level",
        ),
        japanPrefecture(fetcher),
        AreaTableSource(
            CANADA_ID, "Statistics Canada, police-reported crime by census metropolitan area, table 35-10-0177 (OGL Canada); Esri Canada copy of the 2021 CMA boundaries",
            "ca_cma.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "metro area level", otherwise = canadaPolice(fetcher),
        ),
        // Northern Ireland by district: built and tested, not routed by a profile (the England, Wales and Northern Ireland profile gives street points there, which are finer).
        AreaTableSource(
            "gb-ni-district", "Police Service of Northern Ireland (Open Government Licence)",
            "gb_ni_districts.json", AreaUnit.MUNICIPALITY, AreaTableSource.onsDistrict("N09"), fetcher, levelLabel = "district level",
        ),
        AreaTableSource(
            "se-kommun", "Brottsförebyggande rådet (Brå), reported assaults, attempted murders and robberies by municipality, and vehicle crime via Kolada (RKA, CC BY 4.0); SCB municipality outlines",
            "se_kommun.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "municipality level", otherwise = EurostatRegionSource(fetcher),
        ),
        AreaTableSource(
            "br-municipality", "Ministerio da Justica e Seguranca Publica, Sinesp VDE occurrences by municipality (violence is killings and attempted killings only); IBGE population and boundaries",
            "br_municipalities.json", AreaUnit.MUNICIPALITY, BrazilMunicipalityLocator(), fetcher, levelLabel = "municipality level",
        ),
        AreaTableSource(
            "in-state", "National Crime Records Bureau, Crime in India 2024 (Table 1A.4, Government Open Data License - India); geoBoundaries (CC BY 2.5 IN)",
            "in_states.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher, levelLabel = "state level",
        ),
        AreaTableSource(
            "mx-municipality", "Mexico's National Public Security System, crimes reported to prosecutors by municipality (CC BY 4.0); INEGI Census 2020 residents; geoBoundaries outlines (CC BY 4.0)",
            "mx_municipalities.json", AreaUnit.MUNICIPALITY, ScotlandAreas.LOCATOR, fetcher, levelLabel = "municipality level", levelByKey = MEXICO_CITY_BOROUGHS,
        ),
        AreaTableSource(
            "my-district", "PDRM police-recorded crime by police district via DOSM (CC BY 4.0), mapped to administrative districts; DOSM Census 2020 population and boundaries",
            "my_districts.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "district level",
        ),
        AreaTableSource(
            "cr-canton", "Poder Judicial de Costa Rica, OIJ police-recorded offenses by canton (CC BY); Wikidata population (INEC Census 2022); geoBoundaries outlines",
            "cr_cantons.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "canton level",
        ),
        AreaTableSource(
            "co-municipality", "Policia Nacional de Colombia, datos.gov.co (CC BY-SA 4.0) by municipality; DANE population projections; geoBoundaries outlines (CC BY 4.0)",
            "co_municipalities.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "municipality level",
        ),
        AreaTableSource(
            "pe-district", "Peruvian Ministry of the Interior, police reports by district (Open Data Commons Attribution License)",
            "pe_districts.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "district level", minResidents = FineLevels.MIN_SUBURB_RESIDENTS,
        ),
        AreaTableSource(
            "kr-district", "Korean National Police Agency; Statistics Korea",
            "kr_districts.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "district level",
        ),
        AreaTableSource(
            "cl-comuna", "Biblioteca del Congreso Nacional, Estadisticas Territoriales (denuncias from the Subsecretaria de Prevencion del Delito) by comuna; INE population projections; geoBoundaries outlines (CC BY 3.0 IGO)",
            "cl_comunas.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "commune level",
        ),
        AreaTableSource(
            "sg-npc", "Singapore Police Force, offences by neighbourhood police centre (Singapore Open Data Licence); SingStat population by planning area overlaid on the centre boundaries",
            "sg_npc.json", AreaUnit.NEIGHBOURHOOD, AreaTableSource.POLYGONS, fetcher, levelLabel = "neighborhood level",
        ),
        WaPoliceSource(fetcher),
        AreaTableSource(
            "au-act", "ACT Policing crime statistics by suburb (CC BY 4.0); ABS Census 2021 population and suburb boundaries",
            "au_act_suburbs.json", AreaUnit.NEIGHBOURHOOD, AreaTableSource.POLYGONS, fetcher, levelLabel = "suburb level", minResidents = FineLevels.MIN_SUBURB_RESIDENTS, otherwise = NswBocsSource(fetcher),
        ),
        buenosAiresComuna(fetcher),
        AreaTableSource(
            "au-nt", "Northern Territory Police crime statistics by police region and SA2 (CC BY); ABS ERP and ASGS 2021 SA2 boundaries (urban regions are unions of SA2s)",
            "au_nt_areas.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher, levelLabel = "region level",
        ),
        AreaTableSource(
            "uy-department", "Ministerio del Interior de Uruguay, delitos denunciados by department (Licencia de DAG); INE Census 2023 population via Wikidata (CC0); geoBoundaries outlines (ODbL)",
            "uy_departments.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher, levelLabel = "department level",
        ),
        AreaTableSource(
            "tw-township", "Taiwan National Police Agency",
            "tw_townships.json", AreaUnit.MUNICIPALITY, AreaTableSource.TAIWAN_TOWNSHIP, fetcher, levelLabel = "district level",
        ),
    ) + AfricaSubnational.sources(fetcher) + EuropeMunicipal.sources(fetcher) + fineLevels(fetcher)

    /**
     * Cities answered one level finer than their old source, in front of it (later entries of the source map win by id): Tokyo by cho-chome, Rio de Janeiro by
     * police precinct. Each falls through to the old source for a point in no unit.
     */
    fun fineLevels(fetcher: SafetyFetcher): List<SafetySource> = listOf(
        FineFirstSource(TokyoMpdSource(fetcher), FineLevels.TOKYO_ATTRIBUTION, FineLevels::tokyo, { FineTables.load(FineLevels.TOKYO_RESOURCE) }),
        FineFirstSource(RioSource(fetcher), FineLevels.RIO_ATTRIBUTION, FineLevels::rio, FineLevels::rioTable),
        // Sao Paulo by police district, Sydney by suburb, Buenos Aires by barrio.
        FineFirstSource(SaoPauloSource(fetcher), FineLevels2.SAO_PAULO_ATTRIBUTION, FineLevels2::saoPaulo, { FineTables.load(FineLevels2.SAO_PAULO_RESOURCE) }),
        FineFirstSource(NswBocsSource(fetcher), FineLevels2.SYDNEY_ATTRIBUTION, FineLevels2::sydney, { FineTables.load(FineLevels2.SYDNEY_RESOURCE) }),
        FineFirstSource(buenosAiresComuna(fetcher), FineLevels2.BUENOS_AIRES_ATTRIBUTION, FineLevels2::buenosAires, { FineTables.load(FineLevels2.BUENOS_AIRES_RESOURCE) }),
        FineKinds.NETHERLANDS.before(NetherlandsSource(fetcher)),
        FineKinds.SCOTLAND.before(ScotlandAreas.source(fetcher)),
        FineKinds.BERLIN.before(EuropeMunicipal.sources(fetcher).first { it.id == "de-kreis" }),
        FineKinds.OSAKA.before(japanPrefecture(fetcher)),
    )

    /** Buenos Aires by comuna: the level a point outside every barrio outline still answers at. */
    private fun buenosAiresComuna(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "ar-ba-comuna", "Gobierno de la Ciudad de Buenos Aires, delitos 2025 by comuna (open data); Census 2022 population via Wikidata (CC0); comuna boundaries",
        "ar_ba_comunas.json", AreaUnit.NEIGHBOURHOOD, AreaTableSource.POLYGONS, fetcher, levelLabel = "neighborhood level",
    )
}
