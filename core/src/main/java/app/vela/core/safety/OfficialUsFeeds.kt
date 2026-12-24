package app.vela.core.safety

/**
 * Official US city and county feeds, one row each: the point sources of the towns in `us_towns_official.tsv`. Each has a year of dated
 * reports with a point. The 15 that could be compared with the FBI's robbery count for the same agency are within 30% of it. A feed that
 * puts its reports on the middle of a reporting area is left out: a place would read the whole area or nothing.
 * The areas follow the agencies' own borders, so these come before every feed that covers many towns.
 */
internal object OfficialUsFeeds {
    private val VRVW = setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.WEAPONS)

    /** The offense groups of the FBI's reporting system that have a category; feeds that carry the group name are asked for these only. */
    private fun nibrsGroups(field: String) =
        "$field LIKE 'Assault%' OR $field LIKE 'ASSAULT%' OR $field LIKE 'Motor Vehicle%' OR $field LIKE 'MOTOR VEHICLE%' OR $field LIKE 'Robbery%' OR " +
            "$field LIKE 'ROBBERY%' OR $field LIKE 'Weapon%' OR $field LIKE 'WEAPON%' OR $field LIKE 'Sex%' OR $field LIKE 'SEX%' OR " +
            "$field LIKE 'Kidnap%' OR $field LIKE 'KIDNAP%' OR $field LIKE 'Homicide%' OR $field LIKE 'HOMICIDE%'"

    private fun nibrs(url: String, date: String, field: String, hour: String? = null) =
        ArcGisLayer(url, date, listOf(field), hour, nibrsGroups(field), VRVW)

    private val arcGis: Map<String, ArcGisLayer> = mapOf(
        "san-diego-ca" to nibrs("https://webmaps.sandiego.gov/arcgis/rest/services/SDPD/SDPD_NIBRS_Crime_Offenses_Geo/FeatureServer/0", "OCCURED_ON", "IBR_CATEGORY"),
        "fort-worth-tx" to ArcGisLayer(
            "https://mapit.fortworthtexas.gov/ags/rest/services/CIVIC/Crime_Data/MapServer/0", "Reported_Date", listOf("Nature_Of_Call"),
            extraWhere = "Nature_Of_Call LIKE '%ASSAULT%' OR Nature_Of_Call LIKE '%VEHICLE%' OR Nature_Of_Call LIKE '%AUTO%' OR Nature_Of_Call LIKE '%ROBBERY%' OR " +
                "Nature_Of_Call LIKE '%WEAPON%' OR Nature_Of_Call LIKE '%HOMICIDE%' OR Nature_Of_Call LIKE '%MURDER%' OR Nature_Of_Call LIKE '%KIDNAP%'",
            tracked = VRVW, pageSize = 1_000,
        ),
        // The city maps no assault, so violence is not tracked.
        "portland-or" to ArcGisLayer(
            "https://www.portlandmaps.com/arcgis/rest/services/Public/Crime/MapServer/1", "REPORTED_DATETIME", listOf("OffenseGroupDescription"),
            extraWhere = "OffenseGroupDescription IN ('Motor Vehicle Theft','Robbery')", tracked = setOf(SafetyCategory.ROBBERY, SafetyCategory.VEHICLE), pageSize = 4_000,
        ),
        "grand-rapids-mi" to nibrs("https://services2.arcgis.com/L81TiOwAPO1ZvU9b/arcgis/rest/services/CRIME_DALLLLLLL/FeatureServer/0", "USER_DATEOFOFFENSE", "USER_NIBRS_GRP"),
        "st-louis-county-mo" to ArcGisLayer("https://services2.arcgis.com/w657bnjzrjguNyOy/arcgis/rest/services/crimedata2023_XYTableToPoint2/FeatureServer/0", "occurred", listOf("OffenseName"), tracked = VRVW),
        "miami-fl" to nibrs("https://services1.arcgis.com/CvuPhqcTQpZPT9qY/arcgis/rest/services/Crimes_public_67c0535145c14baf897e47a8d4986539/FeatureServer/0", "reportdate", "nibrsoffense"),
        "king-county-wa" to ArcGisLayer("https://services.arcgis.com/Ej0PsM5Aw677QF1W/arcgis/rest/services/PublicCrimeMappingData/FeatureServer/1", "incident_datetime", listOf("name"), tracked = VRVW),
        "bakersfield-ca" to ArcGisLayer("https://services3.arcgis.com/OKildAHLkXjQX8Ca/arcgis/rest/services/PublicCrimeView/FeatureServer/0", "USER_event_date", listOf("USER_nibrs_desc"), tracked = VRVW),
        "riverside-ca" to nibrs("https://services.arcgis.com/Fu2oOWg1Aw7azh41/arcgis/rest/services/View_CrimesRPD/FeatureServer/4", "offendate", "nibrsdesc"),
        "boise-city-id" to nibrs("https://services1.arcgis.com/WHM6qC35aMtyAAlN/arcgis/rest/services/BPD_Crimes_Public/FeatureServer/0", "ReportedDate", "CrimeCodeGroup"),
        "des-moines-ia" to nibrs("https://services.arcgis.com/HT7H9QGiZQoRJDpJ/arcgis/rest/services/PSDP_Crime_Layer_View/FeatureServer/0", "reported_date", "offense_category", "reported_hour_of_day"),
        "tempe-az" to ArcGisLayer(
            "https://services.arcgis.com/lQySeXwbBg53XWDi/arcgis/rest/services/General_Offenses_(Open_Data)/FeatureServer/0", "OccurrenceDatetime", listOf("OffenseCustom"), "OccurrenceHour",
            // The two groups left out are contacts and impounds, not offenses.
            "OffenseCustom NOT LIKE '[GO-0]%' AND OffenseCustom NOT LIKE '[SC-0]%'", VRVW,
        ),
        "sonoma-county-ca" to ArcGisLayer("https://services1.arcgis.com/P5Mv5GY5S66M8Z1Q/arcgis/rest/services/Sheriff_Incidents/FeatureServer/0", "date_time", listOf("incident_type"), tracked = VRVW),
        "charleston-sc" to ArcGisLayer("https://gis.charleston-sc.gov/arcgis2/rest/services/External/Applications/MapServer/16", "DateOccurred", listOf("ChargeDescription"), "IncidentHour", tracked = VRVW),
        "dayton-oh" to nibrs("https://services2.arcgis.com/3dDB2Kk6kuA2gIGw/arcgis/rest/services/Crimes_Greater2016_TYPE/FeatureServer/0", "FBIRDATE", "NIBRSCat"),
        "columbia-mo" to ArcGisLayer("https://services.arcgis.com/GHhNHT1xiCkCAXvo/arcgis/rest/services/Crimes_public_5065541538a64410b0dc75b9276284aa/FeatureServer/0", "reportdate", listOf("nibrsdesc"), tracked = VRVW),
        "athens-clarke-county-ga" to ArcGisLayer("https://services2.arcgis.com/xSEULKvB31odt3XQ/arcgis/rest/services/Crime_Web_Layer_CAU_view/FeatureServer/0", "Date", listOf("Crime_Description"), tracked = VRVW),
        "concord-ca" to ArcGisLayer("https://services8.arcgis.com/FG4A542N5FDZJrJK/arcgis/rest/services/crime_public/FeatureServer/20", "offense_start_date", listOf("nibrs_code_name"), tracked = VRVW),
        "gresham-or" to ArcGisLayer("https://services6.arcgis.com/8RqShouHu44gYmHT/arcgis/rest/services/Crimes_public_322ab2e53c114550be2571e79ee69a2f/FeatureServer/0", "offendatefr", listOf("ucrdesc"), tracked = VRVW),
        "san-buenaventura-ca" to nibrs("https://services.arcgis.com/dBVj4EXO3IdRPOqb/arcgis/rest/services/OpenData_Police_Crimes/FeatureServer/0", "Incident_Date_Start", "Offense_Category"),
        "yakima-wa" to nibrs("https://services5.arcgis.com/drBwGNA3YMS2QPJd/arcgis/rest/services/Crimes_public_fc349e427d9945729c4e985666b31686/FeatureServer/0", "reportdate", "nibrsoffense", "reporthour"),
        "duluth-mn" to ArcGisLayer("https://services.arcgis.com/DgKyOSWnVuXUe0Jp/arcgis/rest/services/Mapped_Crimes_view/FeatureServer/0", "Reported_DateTime", listOf("Crime_Description"), tracked = VRVW),
        "woodland-ca" to nibrs("https://services5.arcgis.com/QfFJJU2FARaLlY26/arcgis/rest/services/Crimes_9ee49c37eaf04a0abe7d43eef61a7f3a/FeatureServer/0", "reportdate", "nibrsoffense"),
    )

    private val socrata: Map<String, SocrataTable> = mapOf(
        "montgomery-county-md" to SocrataTable("data.montgomerycountymd.gov", "icn6-v9z3", "start_date", "latitude", "longitude", "geolocation", listOf("crimename3")),
        "mesa-az" to SocrataTable("citydata.mesaaz.gov", "t445-fism", "occurred_date", "latitude", "longitude", "location_wkt", listOf("crime_type")),
        "colorado-springs-co" to SocrataTable("policedata.coloradosprings.gov", "bc88-hemr", "occurredfromdate", "latitude", "longitude", "location_point", listOf("nciccodedescription"), pointCoords = true, reportField = "casenumber"),
        "oakland-ca" to SocrataTable("data.oaklandca.gov", "ppgh-7dqv", "datetime", "latitude", "longitude", "location", listOf("crimetype"), pointCoords = true, reportField = "casenumber"),
        "buffalo-ny" to SocrataTable("data.buffalony.gov", "d6g9-xbgu", "incident_datetime", "latitude", "longitude", "location", listOf("incident_type_primary"), reportField = "case_number"),
        "marin-county-ca" to SocrataTable("data.marincounty.gov", "ahxi-5nsc", "incident_date_time", "latitude", "longitude", "location", listOf("crime_class")),
    )

    internal val configured: Set<String> get() = arcGis.keys + socrata.keys

    private val towns by lazy { UsTownAreas.read("official") }

    val profiles: List<SafetyProfile> by lazy { towns.map { SafetyProfile(it.id, it.name, it.residents, it.boxes, it.id) } }

    fun sources(fetcher: SafetyFetcher): List<SafetySource> = towns.map { town ->
        val attribution = "${town.name} open data, police reports"
        arcGis[town.id]?.let { ArcGisSource(town.id, attribution, fetcher, it) }
            ?: SocrataSource(town.id, attribution, fetcher, listOf(socrata.getValue(town.id)), VRVW)
    }
}
