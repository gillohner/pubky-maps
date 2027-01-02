package to.pubky.maps.config

/**
 * The map's base look, one at a time, as Google Maps' "Map type": [key] names it in the settings
 * file and never changes. A type other than [Default] draws tiles of its [service] under the base
 * map's labels, so the names of streets and places stay readable on it.
 */
enum class MapType(
    val key: String,
    val title: String,
    /** The server list its tiles come from; null for the base map alone. */
    val service: Service?,
) {
    Default("default", "Default", null),

    /** Hills shaded from an elevation model (Terrarium tiles), over the base map. */
    Terrain("terrain", "Terrain", Service.Terrain),

    /** National aerial imagery over Sentinel-2 cloudless imagery, under the hybrid overlay. */
    Satellite("satellite", "Satellite", Service.Satellite),
    ;

    /** Only the base map draws without a connection: the others ask their servers for every tile. */
    val needsConnection: Boolean get() = service != null

    companion object {
        fun fromKey(key: String): MapType? = entries.firstOrNull { it.key == key }
    }
}

/** Which section of the Layers panel a [MapDetail] toggle belongs to. */
enum class MapDetailSection(
    val title: String,
) {
    OnTheMap("On the map"),
    HighlightPlaces("Highlight places"),
}

/**
 * What the map can draw over its base look, each switched on or off in the Layers panel under
 * **On the map** or **Highlight places**. The panel lists every entry in its [section] in this
 * order, so a new layer is a new entry here (with its look in `map/MapLayers.kt` and what it draws
 * on the map), never a new screen. [key] names it in the settings file and never changes.
 */
enum class MapDetail(
    val key: String,
    val title: String,
    /** On until the user turns it off; the others are off until turned on. */
    val onByDefault: Boolean,
    /**
     * The server list it is drawn from (its tiles, for [Bitcoin] the places kept on the phone, for
     * [Wheelchair] the places in view); null
     * for what the phone already holds or another list fetches.
     */
    val service: Service?,
    /** Drawn only with a connection and Offline mode off. */
    val needsConnection: Boolean,
    /** Section of the Layers panel where this toggle appears. */
    val section: MapDetailSection,
) {
    /** The places people referenced on Pubky; kept for the offline regions and areas too. */
    PubkyPlaces(
        "pubky_places",
        "Pubky places",
        onByDefault = true,
        service = null,
        needsConnection = false,
        section = MapDetailSection.OnTheMap,
    ),

    /** The user's own bookmarked places, from the phone. */
    Bookmarks(
        "bookmarks",
        "Bookmarks",
        onByDefault = true,
        service = null,
        needsConnection = false,
        section = MapDetailSection.OnTheMap,
    ),

    /** Street view: where Panoramax has photos of the streets, a tap opening them (its own server list, Panoramax). */
    StreetPhotos(
        "street_photos",
        "Street view",
        onByDefault = false,
        service = Service.Panoramax,
        needsConnection = true,
        section = MapDetailSection.OnTheMap,
    ),

    /** Passenger public transport routes and stops from regional vector packs, with OpenRailwayMap/custom tile fallback. */
    Transit(
        "transit",
        "Transit",
        onByDefault = false,
        service = Service.Transit,
        needsConnection = false,
        section = MapDetailSection.OnTheMap,
    ),

    /** Signed cycle routes (Waymarked Trails). */
    Cycling(
        "cycling",
        "Cycling",
        onByDefault = false,
        service = Service.Cycling,
        needsConnection = true,
        section = MapDetailSection.OnTheMap,
    ),

    /** Signed hiking trails (Waymarked Trails) and mountain trail difficulty/surface (`sac_scale` from Overpass at zoom 14+). */
    Hiking(
        "hiking",
        "Hiking",
        onByDefault = false,
        service = Service.Hiking,
        needsConnection = true,
        section = MapDetailSection.OnTheMap,
    ),

    /** Places that take bitcoin (BTC Map, plus OpenStreetMap places in kept regions and areas): drawn in Offline mode too. */
    Bitcoin(
        "bitcoin",
        "Bitcoin",
        onByDefault = false,
        service = Service.BtcMap,
        needsConnection = false,
        section = MapDetailSection.HighlightPlaces,
    ),

    /**
     * Places that cater for vegans (`diet:vegan=only`, `yes`, `limited`): through Overpass online,
     * and from the downloaded regions' and custom areas' kept details offline.
     */
    Vegan(
        "vegan",
        "Vegan",
        onByDefault = false,
        service = Service.Overpass,
        needsConnection = false,
        section = MapDetailSection.HighlightPlaces,
    ),

    /**
     * How wheelchair users get into the places in view: from OpenStreetMap's `wheelchair` through
     * Overpass online, and from the downloaded regions' and custom areas' kept details offline.
     */
    Wheelchair(
        "wheelchair",
        "Wheelchair access",
        onByDefault = false,
        service = Service.Overpass,
        needsConnection = false,
        section = MapDetailSection.HighlightPlaces,
    ),

    /** Drinking water, toilets, shelters and picnic sites, from the base map's own tiles (no server of its own). */
    Outdoor(
        "outdoor",
        "Outdoor essentials",
        onByDefault = false,
        service = null,
        needsConnection = false,
        section = MapDetailSection.HighlightPlaces,
    ),

    /**
     * Motorhome and caravan sites, camp sites, dump stations and water points from OpenStreetMap, or
     * from downloaded regions and custom offline areas.
     */
    Motorhomes(
        "motorhomes",
        "Motorhomes",
        onByDefault = false,
        service = Service.Overpass,
        needsConnection = false,
        section = MapDetailSection.HighlightPlaces,
    ),

    /**
     * Low emission and urban-toll zones from bundled boundaries, coloured for the user's vehicle.
     * Shown in the Layers panel only when Settings → My vehicle sets an emission class.
     */
    EmissionZones(
        "emission_zones",
        "Emission zones",
        onByDefault = false,
        service = null,
        needsConnection = false,
        section = MapDetailSection.HighlightPlaces,
    ),

    /**
     * Mushroom and foraging fruiting forecast from the last 14 days of rain and temperature
     * (Open-Meteo, per 0.1° grid cell) and species season. Drawn inside the [MapTheme.Nature]
     * theme, or on the normal map when Nature is pinned ([MapTheme.Nature]).
     */
    Foraging(
        "foraging",
        "Foraging",
        onByDefault = false,
        service = Service.OpenMeteo,
        needsConnection = true,
        section = MapDetailSection.HighlightPlaces,
    ),
    ;

    /** Whether this detail appears as a toggle in the Layers panel's On the map / Highlight places grids. */
    val inLayersPanel: Boolean get() = this != Foraging

    companion object {
        fun fromKey(key: String): MapDetail? = entries.firstOrNull { it.key == key }
    }
}

/**
 * A topic with its own map layers and bottom sheet on the same map, opened from Layers or Search.
 * When pinned to the map, its [pinnedDetail] stays drawn on the normal map after closing the theme.
 */
enum class MapTheme(
    val key: String,
    val title: String,
    /** The [MapDetail] kept in settings when the user pins this theme to the normal map. */
    val pinnedDetail: MapDetail,
) {
    Nature("nature", "Nature", MapDetail.Foraging),
    ;

    companion object {
        fun fromKey(key: String): MapTheme? = entries.firstOrNull { it.key == key }
    }
}

/**
 * The layers the user chose and what the map draws of them now. With [usable] false (Offline mode,
 * or no connection) a layer that needs a connection keeps its choice but is not drawn, and the panel
 * greys it out; the map falls back to [MapType.Default] then.
 */
data class MapLayerChoice(
    val type: MapType,
    val details: Set<MapDetail>,
    /** A connection, and Offline mode off: every layer may ask its servers. */
    val usable: Boolean,
    /**
     * The map types shown that have no tiles on the map yet: their servers are being asked, or none
     * answered. The Layers button does not count them.
     */
    val notDrawnTypes: Set<MapType> = emptySet(),
    /**
     * The map details shown that have no data on the map yet: their servers are being asked, or
     * none answered. The Layers button does not count them.
     */
    val notDrawnDetails: Set<MapDetail> = emptySet(),
) {
    /** The map type drawn. */
    val shownType: MapType get() = if (available(type)) type else MapType.Default

    /** The details drawn, in the panel's order. */
    val shownDetails: List<MapDetail> get() = MapDetail.entries.filter { it in details && available(it) }

    companion object {
        /** The details on until the user turns them off. */
        val DEFAULT_DETAILS: Set<MapDetail> = MapDetail.entries.filter { it.onByDefault }.toSet()

        /** The map as it starts: the base map with the details that are on by default. */
        fun atStart(usable: Boolean = true): MapLayerChoice = MapLayerChoice(MapType.Default, DEFAULT_DETAILS, usable)
    }

    fun available(type: MapType): Boolean = usable || !type.needsConnection

    fun available(detail: MapDetail): Boolean = usable || !detail.needsConnection

    /**
     * What the Layers button says to TalkBack, and whether its icon is tinted: the map type drawn if
     * not the default and each detail drawn that is off by default ("Terrain, Hiking on"); null when
     * the map draws as it starts (also when what was added needs a connection the phone lacks, or its
     * servers have not answered: see [notDrawnTypes] and [notDrawnDetails]).
     */
    val changedFromDefault: String?
        get() {
            val names =
                listOfNotNull(shownType.takeIf { it != MapType.Default && it !in notDrawnTypes }?.title) +
                    shownDetails.filter { !it.onByDefault && it !in notDrawnDetails }.map { it.title }
            return names.takeIf { it.isNotEmpty() }?.joinToString(", ", postfix = " on")
        }
}

/** Whether [detail] is switched on: the user's choice, or its default. */
fun AppSettings.isDetailOn(detail: MapDetail): Boolean =
    when (detail) {
        // Stored on its own since before the Layers panel had other details.
        MapDetail.StreetPhotos -> streetPhotosLayer

        else -> mapDetails[detail] ?: detail.onByDefault
    }

/** These settings with [detail] switched [on]; a choice equal to the default is not kept. */
fun AppSettings.withDetail(
    detail: MapDetail,
    on: Boolean,
): AppSettings =
    when (detail) {
        MapDetail.StreetPhotos -> copy(streetPhotosLayer = on)
        else -> copy(mapDetails = if (on == detail.onByDefault) mapDetails - detail else mapDetails + (detail to on))
    }

/** The layers switched on in these settings. */
val AppSettings.detailsOn: Set<MapDetail> get() = MapDetail.entries.filter { isDetailOn(it) }.toSet()
