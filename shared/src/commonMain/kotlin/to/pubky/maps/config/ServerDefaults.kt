package to.pubky.maps.config

/** The servers the app starts with. Every default server address lives here. */
object ServerDefaults {
    /**
     * The credit for OpenStreetMap data (ODbL). Settings always list it, and a map style the user adds
     * carries it, since nearly every web map style draws OSM data.
     */
    val openStreetMap =
        AttributionLink("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright")
    private val openFreeMap = AttributionLink("OpenFreeMap", "https://openfreemap.org")
    private val openMapTiles = AttributionLink("© OpenMapTiles", "https://www.openmaptiles.org/")
    private val versaTiles = AttributionLink("VersaTiles", "https://versatiles.org")

    private val openFreeMapCredits = listOf(openFreeMap, openMapTiles, openStreetMap)
    private val versaTilesCredits = listOf(versaTiles, openStreetMap)

    /** The credits of the downloaded regions' map: OpenMapTiles tiles of OpenStreetMap data, the world map cut by VersaTiles. */
    val regionsAttribution = listOf(openMapTiles, openStreetMap, versaTiles)

    /**
     * Credits for Overture Maps places (`<region>.overture.db`): Overture Maps Foundation
     * (CDLA-Permissive-2.0), Foursquare OS Places (Apache-2.0, including its NOTICE.txt) and
     * AllThePlaces (CC0-1.0).
     */
    val overtureAttribution =
        listOf(
            AttributionLink("Overture Maps Foundation (CDLA-Permissive-2.0)", "https://docs.overturemaps.org/attribution/"),
            AttributionLink(
                "Foursquare OS Places (Apache-2.0; Copyright 2024 Foursquare Labs, Inc.)",
                "https://opensource.foursquare.com/places-notice-txt/",
            ),
            AttributionLink("AllThePlaces (CC0-1.0)", "https://alltheplaces.xyz/"),
        )

    /** Search results come from Photon's OpenStreetMap index (komoot's public server by default). */
    val photon = AttributionLink("Search: Photon by komoot", "https://photon.komoot.io")

    /** Routes from FOSSGIS' Valhalla server; its terms ask for a way to report errors in OSM's data. */
    val fossgisRouting =
        AttributionLink("Routing: Valhalla by FOSSGIS", "https://www.fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen")

    // The Layers panel's tiles. Each credit shows in Map data while its layer is drawn.
    private val terrainTiles =
        AttributionLink("Terrain Tiles (Mapzen, AWS)", "https://github.com/tilezen/joerd/blob/master/docs/attribution.md")
    private val mapterhorn = AttributionLink("© Mapterhorn", "https://mapterhorn.com/attribution")
    private val swisstopo =
        AttributionLink(
            "© swisstopo",
            "https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices",
        )
    private val ignFrance = AttributionLink("© IGN", "https://cartes.gouv.fr/cgu")
    private val basemapAt = AttributionLink("© basemap.at", "https://basemap.at")
    private val pdok = AttributionLink("© PDOK / Beeldmateriaal", "https://www.pdok.nl")
    private val pnoa = AttributionLink("© IGN España (PNOA)", "https://www.ign.es")
    private val usgs =
        AttributionLink(
            "USGS The National Map",
            "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer",
            chipLabel = "USGS",
        )
    private val sentinel2 =
        AttributionLink(
            "Sentinel-2 cloudless 2016 by EOX (modified Copernicus Sentinel data 2016 & 2017)",
            "https://s2maps.eu",
            chipLabel = "Sentinel-2 by EOX",
        )
    private val openRailwayMap = AttributionLink("OpenRailwayMap", "https://www.openrailwaymap.org")
    private val waymarkedTrails = AttributionLink("Waymarked Trails", "https://waymarkedtrails.org")
    private val btcMap = AttributionLink("BTC Map", "https://btcmap.org")
    private val openMeteo = AttributionLink("Open-Meteo (CC BY 4.0)", "https://open-meteo.com/en/terms")

    /** Where users report a wrong road or a missing path in OpenStreetMap. */
    val fixTheMap = AttributionLink("Report a map error", "https://www.openstreetmap.org/fixthemap")

    const val SWISSTOPO_URL =
        "https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissimage/default/current/3857/{z}/{x}/{y}.jpeg"
    const val IGN_FRANCE_URL =
        "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTHOIMAGERY.ORTHOPHOTOS&STYLE=normal&FORMAT=image/jpeg&TILEMATRIXSET=PM&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}"
    const val BASEMAP_AT_URL =
        "https://mapsneu.wien.gv.at/basemap/bmaporthofoto30cm/normal/google3857/{z}/{y}/{x}.jpeg"
    const val PDOK_NL_URL =
        "https://service.pdok.nl/hwh/luchtfotorgb/wmts/v1_0/Actueel_orthoHR/EPSG:3857/{z}/{x}/{y}.jpeg"
    const val PNOA_SPAIN_URL =
        "https://www.ign.es/wmts/pnoa-ma?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=OI.OrthoimageCoverage&STYLE=default&FORMAT=image/jpeg&TILEMATRIXSET=GoogleMapsCompatible&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}"
    const val USGS_URL =
        "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/{z}/{y}/{x}"
    const val SENTINEL2_URL =
        "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/{z}/{y}/{x}.jpg"

    const val WIKIPEDIA_DEFAULT_URL = "https://wikipedia.org"
    const val WIKIVOYAGE_DEFAULT_URL = "https://wikivoyage.org"
    const val WIKIDATA_COMPANION_URL = "https://www.wikidata.org"
    const val MANGROVE_DEFAULT_URL = "https://api.mangrove.reviews"
    const val MANGROVE_WEB_URL = "https://mangrove.reviews"
    const val CC_BY_4_URL = "https://creativecommons.org/licenses/by/4.0/"
    const val CC_BY_SA_4_URL = "https://creativecommons.org/licenses/by-sa/4.0/"
    const val CC_BY_SA_3_URL = "https://creativecommons.org/licenses/by-sa/3.0/"

    val lists =
        ServerLists(
            mapOf(
                Service.MapStyleLight to
                    listOf(
                        ServerEntry(
                            name = "OpenFreeMap Liberty",
                            url = "https://tiles.openfreemap.org/styles/liberty",
                            attribution = openFreeMapCredits,
                        ),
                        ServerEntry(
                            name = "VersaTiles Colorful",
                            url = "https://tiles.versatiles.org/assets/styles/colorful/style.json",
                            attribution = versaTilesCredits,
                        ),
                    ),
                Service.MapStyleDark to
                    listOf(
                        ServerEntry(
                            name = "OpenFreeMap Dark",
                            url = "https://tiles.openfreemap.org/styles/dark",
                            attribution = openFreeMapCredits,
                        ),
                        ServerEntry(
                            name = "VersaTiles Colorful Dark",
                            url = "https://tiles.versatiles.org/assets/styles/colorful-dark/style.json",
                            attribution = versaTilesCredits,
                        ),
                    ),
                // The signed list of region packs, a file of the pipeline's latest published release
                // (github.com/gillohner/pubky-maps-regions). Any mirror can serve it and the packs
                // beside it: the app checks the signature and each file's SHA-256, not the server.
                Service.Regions to
                    listOf(
                        ServerEntry(
                            "Pubky Maps regions (GitHub)",
                            "https://github.com/gillohner/pubky-maps-regions/releases/latest/download/regions.json",
                        ),
                    ),
                Service.Photon to listOf(ServerEntry("Photon by Komoot", "https://photon.komoot.io", listOf(photon, openStreetMap))),
                Service.Pinakes to
                    listOf(ServerEntry("Pinakes (development)", "https://8092--main--pinakes--gil.coder.riginode.xyz")),
                // Wikipedia introductions in the phone's language (else English), fetched when a
                // place page opens. Off in Offline mode except cached introductions.
                Service.Wikipedia to listOf(ServerEntry("Wikipedia", WIKIPEDIA_DEFAULT_URL)),
                // Wikivoyage travel guides for towns, districts and sights in the phone's language
                // (else English), fetched when a place page opens. Off in Offline mode except cached guides.
                Service.Wikivoyage to listOf(ServerEntry("Wikivoyage", WIKIVOYAGE_DEFAULT_URL)),
                // Open place reviews (CC BY 4.0 / CC BY-SA per review), read-only on place pages.
                Service.Mangrove to listOf(ServerEntry("Mangrove", MANGROVE_DEFAULT_URL)),
                Service.Nexus to
                    listOf(ServerEntry("Nexus (development)", "https://8080--main--pubky-staging--gil.coder.riginode.xyz")),
                // Public Overpass instances that need no key. dresel.systems' default endpoint holds
                // Europe only (fast for the Swiss and German areas the app starts with); elsewhere its
                // empty answer hands over to the next server. FOSSGIS and private.coffee hold the planet.
                Service.Overpass to
                    listOf(
                        ServerEntry("Overpass Europe (dresel.systems)", "https://ovp.dresel.systems/api/interpreter"),
                        ServerEntry("Overpass (FOSSGIS)", "https://overpass-api.de/api/interpreter"),
                        ServerEntry("Overpass (private.coffee)", "https://overpass.private.coffee/api/interpreter"),
                    ),
                // FOSSGIS' public Valhalla, the one keyless routing server for apps: at most one request
                // a second, an app User-Agent, OSM credits with a link to report map errors, and not
                // hard-coded (fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen). It learns the
                // start and end of every route the user asks for.
                Service.Valhalla to
                    listOf(ServerEntry("Valhalla (FOSSGIS)", "https://valhalla1.openstreetmap.de", listOf(fossgisRouting, openStreetMap))),
                // The OpenStreetMap API, for notes about map problems: it takes a note without an
                // account (shown as anonymous), asks apps for a User-Agent of their own and modest use
                // (operations.osmfoundation.org/policies/api). There is one OSM database, so no
                // fallback holds the same notes; the list lets a user point the app elsewhere.
                Service.OsmApi to listOf(ServerEntry("OpenStreetMap", "https://api.openstreetmap.org")),
                // Street-level photos: Panoramax is a federation of keyless open instances (photos under
                // CC BY-SA 4.0 or Etalab 2.0, credited on the page). Its federation index searches every
                // instance; the two largest instances answer for their own photos when it is down.
                Service.Panoramax to
                    listOf(
                        ServerEntry("Panoramax (all instances)", "https://api.panoramax.xyz"),
                        ServerEntry("Panoramax OpenStreetMap France", "https://panoramax.openstreetmap.fr"),
                        ServerEntry("Panoramax IGN", "https://panoramax.ign.fr"),
                    ),
                // The Terrain map type: elevation as Terrarium tiles, which MapLibre shades into hills.
                // AWS' Terrain Tiles are open data (Registry of Open Data, keyless, to zoom 15);
                // Mapterhorn serves the same encoding from its own open sources when AWS does not answer.
                Service.Terrain to
                    listOf(
                        ServerEntry(
                            "Terrain Tiles (AWS Open Data)",
                            "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png",
                            listOf(terrainTiles),
                        ),
                        ServerEntry("Mapterhorn", "https://tiles.mapterhorn.com/{z}/{x}/{y}.webp", listOf(mapterhorn)),
                    ),
                // The Satellite map type: national aerial orthophotos inside their countries and zoom
                // ranges (IGN France and basemap.at draw over swisstopo so their blank border tiles
                // let swisstopo through while sharp French/Austrian photos cover swisstopo's blurry
                // out-of-country mosaic), over EOX's Sentinel-2 cloudless mosaic of 2016 (CC BY 4.0)
                // for the world, low zooms and any tile that falls through.
                Service.Satellite to
                    listOf(
                        ServerEntry("IGN France", IGN_FRANCE_URL, listOf(ignFrance)),
                        ServerEntry("basemap.at", BASEMAP_AT_URL, listOf(basemapAt)),
                        ServerEntry("swisstopo SWISSIMAGE", SWISSTOPO_URL, listOf(swisstopo)),
                        ServerEntry("PDOK Netherlands", PDOK_NL_URL, listOf(pdok)),
                        ServerEntry("PNOA Spain", PNOA_SPAIN_URL, listOf(pnoa)),
                        ServerEntry("USGS The National Map", USGS_URL, listOf(usgs)),
                        ServerEntry("Sentinel-2 cloudless 2016 (EOX)", SENTINEL2_URL, listOf(sentinel2)),
                    ),
                // The Layers panel's overlays, keyless volunteer tile servers drawing OpenStreetMap data:
                // OpenRailwayMap for transit, Waymarked Trails for signed cycle routes and hiking trails.
                Service.Transit to
                    listOf(
                        ServerEntry(
                            "OpenRailwayMap",
                            "https://tiles.openrailwaymap.org/standard/{z}/{x}/{y}.png",
                            listOf(openRailwayMap, openStreetMap),
                        ),
                    ),
                Service.Cycling to
                    listOf(
                        ServerEntry(
                            "Waymarked Trails cycling",
                            "https://tile.waymarkedtrails.org/cycling/{z}/{x}/{y}.png",
                            listOf(waymarkedTrails, openStreetMap),
                        ),
                    ),
                Service.Hiking to
                    listOf(
                        ServerEntry(
                            "Waymarked Trails hiking",
                            "https://tile.waymarkedtrails.org/hiking/{z}/{x}/{y}.png",
                            listOf(waymarkedTrails, openStreetMap),
                        ),
                    ),
                // The Bitcoin layer: BTC Map's places API, keyless, the OpenStreetMap elements tagged as
                // taking bitcoin (ODbL, as the map). Asked for its whole set once and then for what
                // changed since, when a day old: never for an area, so it never learns where the
                // user looks. No other server serves the same API; the list lets a user add a mirror.
                Service.BtcMap to listOf(ServerEntry("BTC Map", "https://api.btcmap.org", listOf(btcMap, openStreetMap))),
                // The Foraging layer: Open-Meteo's keyless forecast API (CC BY 4.0). Asked per 0.1°
                // grid cell centroid (~11 km) for the past 14 days of rain and temperature, never the
                // exact view or user point.
                Service.OpenMeteo to listOf(ServerEntry("Open-Meteo", "https://api.open-meteo.com", listOf(openMeteo))),
                // Departures from public transport stops: Opendata.ch's Transport API, keyless, the Swiss
                // national timetable and its real-time data (opentransportdata.swiss, credited under the
                // departures). No fixed limit per client; it asks apps to cache and not to ask the same every
                // few seconds (transport.opendata.ch/docs.html), so an open stop is asked once a minute. It
                // passes no request on and keeps its access log 30 days (transport.opendata.ch/privacy.html).
                // No other keyless server answers the same API; the list lets a user add one.
                Service.Departures to listOf(ServerEntry("Transport API (Opendata.ch)", "https://transport.opendata.ch")),
                // The Pubky SDK's default relays (pkarr::DEFAULT_RELAYS).
                Service.PkarrRelay to
                    listOf(
                        ServerEntry("Pubky Pkarr relay", "https://pkarr.pubky.app"),
                        ServerEntry("Pubky Pkarr relay (pubky.org)", "https://pkarr.pubky.org"),
                    ),
                // The Pubky SDK's default sign-in relay (DEFAULT_HTTP_RELAY_INBOX).
                Service.AuthRelay to listOf(ServerEntry("Pubky HTTP relay", "https://httprelay.pubky.app/inbox")),
                // Pubky Passport's production page (pubky/pubky-passport); its staging page,
                // passport.staging.pubky.app, keeps other identities, so it is not a fallback.
                Service.Passport to listOf(ServerEntry("Pubky Passport", "https://passport.pubky.app")),
                // A Nexus fork that also indexes typed posts (experimental; their kind, author and place,
                // never what they say), beside the development Nexus on the same staging homeserver.
                Service.ExperimentalNexus to
                    listOf(
                        ServerEntry(
                            "Nexus (typed posts, experimental)",
                            "https://18480--main--music-node--gil.coder.riginode.xyz",
                        ),
                    ),
            ),
        )

    // The signed update feeds are release assets on GitHub (scripts/release/update-feed.py). Any
    // mirror can serve the same files: the app checks the signature, not the server.
    private const val RELEASES = "https://github.com/gillohner/pubky-maps/releases"

    val updateFeeds =
        UpdateFeedServers(
            edge = listOf("$RELEASES/download/edge/update-edge.json"),
            stable = listOf("$RELEASES/latest/download/update.json"),
            dev = listOf("$RELEASES/download/dev/update-dev.json"),
        )

    val config = ServerConfig(updateFeeds = updateFeeds)
}
