package to.pubky.maps.config

import to.pubky.maps.place.GeoBox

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
        AttributionLink(
            "Terrain Tiles (Mapzen, AWS)",
            "https://github.com/tilezen/joerd/blob/master/docs/attribution.md",
            chipLabel = "Terrain Tiles",
        )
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
    private val berlinAerial =
        AttributionLink(
            "© Geoportal Berlin",
            "https://www.govdata.de/dl-de/zero-2-0",
            chipLabel = "© Berlin",
        )
    private val nrwAerial = AttributionLink("© Geobasis NRW", "https://www.bezreg-koeln.nrw.de/geobasis-nrw")
    private val bavariaAerial =
        AttributionLink(
            "© Bayerische Vermessungsverwaltung (CC BY 4.0)",
            "https://geodatenonline.bayern.de",
            chipLabel = "© Bayern",
        )
    private val flandersAerial =
        AttributionLink(
            "© Digitaal Vlaanderen",
            "https://www.vlaanderen.be/digitaal-vlaanderen/onze-oplossingen/geografische-webdiensten/" +
                "gebruiksrecht-en-privacyverklaring-geografische-webdiensten",
            chipLabel = "© Vlaanderen",
        )
    private val polandAerial =
        AttributionLink(
            "© GUGiK (Geoportal.gov.pl)",
            "https://www.geoportal.gov.pl",
            chipLabel = "© GUGiK",
        )
    private val japanGsi =
        AttributionLink(
            "Geospatial Information Authority of Japan (GSI)",
            "https://maps.gsi.go.jp/development/ichiran.html",
            chipLabel = "GSI Japan",
        )
    private val nswAerial =
        AttributionLink(
            "© NSW Spatial Services (CC BY 4.0)",
            "https://www.spatial.nsw.gov.au",
            chipLabel = "© NSW",
        )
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
    private val openRailwayMap =
        AttributionLink("OpenRailwayMap", "https://www.openrailwaymap.org", chipLabel = "OpenRailwayMap")
    private val waymarkedTrails =
        AttributionLink("Waymarked Trails", "https://waymarkedtrails.org", chipLabel = "Waymarked Trails")
    private val btcMap = AttributionLink("BTC Map", "https://btcmap.org", chipLabel = "BTC Map")
    private val openMeteo =
        AttributionLink("Open-Meteo (CC BY 4.0)", "https://open-meteo.com/en/terms", chipLabel = "Open-Meteo")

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
    const val BERLIN_URL =
        "https://gdi.berlin.de/services/wms/truedop_2024?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&" +
            "LAYERS=truedop_2024&STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256&" +
            "FORMAT=image/png&TRANSPARENT=TRUE"
    const val NRW_URL =
        "https://www.wms.nrw.de/geobasis/wms_nw_dop?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&" +
            "LAYERS=nw_dop_rgb&STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256&" +
            "FORMAT=image/png&TRANSPARENT=TRUE"
    const val BAVARIA_URL =
        "https://geoservices.bayern.de/od/wms/dop/v1/dop20?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&" +
            "LAYERS=by_dop20c&STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256&" +
            "FORMAT=image/vnd.jpeg-png&TRANSPARENT=TRUE"
    const val FLANDERS_URL =
        "https://geo.api.vlaanderen.be/OMWRGBMRVL/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&" +
            "LAYER=omwrgbmrvl&STYLE=&FORMAT=image/png&TILEMATRIXSET=GoogleMapsVL&TILEMATRIX={z}&" +
            "TILEROW={y}&TILECOL={x}"
    const val POLAND_URL =
        "https://mapy.geoportal.gov.pl/wss/service/PZGIK/ORTO/WMTS/StandardResolution?SERVICE=WMTS&" +
            "REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTOFOTOMAPA&STYLE=default&FORMAT=image/jpeg&" +
            "TILEMATRIXSET=EPSG:3857&TILEMATRIX=EPSG:3857:{z}&TILEROW={y}&TILECOL={x}"
    const val JAPAN_GSI_URL =
        "https://cyberjapandata.gsi.go.jp/xyz/seamlessphoto/{z}/{x}/{y}.jpg"
    const val NSW_URL =
        "https://maps.six.nsw.gov.au/arcgis/rest/services/public/NSW_Imagery/MapServer/tile/{z}/{y}/{x}"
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
                // Mapterhorn serves 512 px WebP tiles (zoom 12 worldwide, up to zoom 17 in some
                // countries; sharper at 256 dp on 2x+ phones); AWS' Terrain Tiles (256 px PNG to
                // zoom 15 worldwide, Registry of Open Data) act as fallback.
                Service.Terrain to
                    listOf(
                        ServerEntry(
                            "Mapterhorn",
                            "https://tiles.mapterhorn.com/{z}/{x}/{y}.webp",
                            listOf(mapterhorn),
                            tile = RasterTileSpec(imageSizePx = 512, minZoom = 0, maxZoom = 17),
                        ),
                        ServerEntry(
                            "Terrain Tiles (AWS Open Data)",
                            "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png",
                            listOf(terrainTiles),
                            tile = RasterTileSpec(imageSizePx = 256, minZoom = 0, maxZoom = 15),
                        ),
                    ),
                // The Satellite map type: national aerial orthophotos inside their countries and zoom
                // ranges (IGN France and basemap.at draw over swisstopo so their blank border tiles
                // let swisstopo through while sharp French/Austrian photos cover swisstopo's blurry
                // out-of-country mosaic), over EOX's Sentinel-2 cloudless mosaic of 2016 (CC BY 4.0)
                // for the world, low zooms and any tile that falls through.
                Service.Satellite to
                    listOf(
                        ServerEntry(
                            "IGN France",
                            IGN_FRANCE_URL,
                            listOf(ignFrance),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Metropolitan France + Corsica stepped along Belgium/Channel/Pyrenees/Alps/German/Swiss
                                    // borders (central strip first so regionalProbeTile lands inland; including Mulhouse,
                                    // Strasbourg, Lauterbourg, Forbach, Creutzwald, Stiring-Wendel, Petite-Rosselle, Seltz,
                                    // Rhinau, Saint-Lary-Soulan, Osseja, Prats-de-Mollo, Annecy and Chamonix; excluding
                                    // Brighton, Brussels, Luxembourg, Saarbruecken, Freiburg, Turin, Aosta, Andorra,
                                    // Puigcerda, Pamplona and Irun).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 1.78, south = 42.44, east = 3.70, north = 51.10),
                                            GeoBox(west = -5.20, south = 43.36, east = -1.78, north = 50.12),
                                            GeoBox(west = -1.78, south = 42.85, east = 0.50, north = 50.12),
                                            GeoBox(west = 0.50, south = 42.75, east = 1.40, north = 50.12),
                                            GeoBox(west = 1.40, south = 42.62, east = 1.78, north = 51.10),
                                            GeoBox(west = 3.70, south = 42.95, east = 5.95, north = 50.32),
                                            GeoBox(west = 5.95, south = 49.20, east = 6.55, north = 49.50),
                                            GeoBox(west = 6.55, south = 49.20, east = 6.72, north = 49.26),
                                            GeoBox(west = 6.85, south = 49.20, east = 6.94, north = 49.225),
                                            GeoBox(west = 5.95, south = 48.90, east = 8.24, north = 49.20),
                                            GeoBox(west = 5.95, south = 48.35, east = 8.05, north = 48.90),
                                            GeoBox(west = 8.05, south = 48.82, east = 8.13, north = 48.90),
                                            GeoBox(west = 5.95, south = 47.45, east = 7.62, north = 48.35),
                                            GeoBox(west = 7.62, south = 48.28, east = 7.72, north = 48.35),
                                            GeoBox(west = 5.95, south = 44.30, east = 7.12, north = 47.45),
                                            GeoBox(west = 5.95, south = 42.95, east = 7.65, north = 44.30),
                                            GeoBox(west = 0.28, south = 42.78, east = 0.36, north = 42.85),
                                            GeoBox(west = 1.935, south = 42.40, east = 2.02, north = 42.44),
                                            GeoBox(west = 2.42, south = 42.36, east = 2.66, north = 42.44),
                                            GeoBox(west = 8.50, south = 41.30, east = 9.60, north = 43.05),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Flanders (Belgium)",
                            FLANDERS_URL,
                            listOf(flandersAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // Flemish Region and Brussels-Capital Region (excluding Lille, Dunkirk,
                                    // Sas van Gent, Maastricht, Eindhoven, Breda, Liege, Namur, Charleroi, Mons).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 3.30, south = 50.76, east = 5.55, north = 51.21),
                                            GeoBox(west = 4.15, south = 51.21, east = 5.15, north = 51.48),
                                            GeoBox(west = 2.55, south = 50.78, east = 3.30, north = 51.36),
                                            GeoBox(west = 3.45, south = 50.72, east = 3.70, north = 50.76),
                                            GeoBox(west = 5.55, south = 50.74, east = 5.82, north = 50.79),
                                            GeoBox(west = 5.15, south = 50.78, east = 5.62, north = 51.22),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Geoportal Berlin",
                            BERLIN_URL,
                            listOf(berlinAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Berlin city bounds (excluding Potsdam, Oranienburg, Bernau, Teltow, Falkensee).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 13.28, south = 52.415, east = 13.62, north = 52.655),
                                            GeoBox(west = 13.095, south = 52.405, east = 13.28, north = 52.57),
                                            GeoBox(west = 13.28, south = 52.37, east = 13.755, north = 52.48),
                                            GeoBox(west = 13.42, south = 52.48, east = 13.65, north = 52.665),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Geobasis NRW",
                            NRW_URL,
                            listOf(nrwAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // North Rhine-Westphalia stepped along Dutch, Belgian and German state borders
                                    // (including Aachen and Kleve; excluding Venlo, Nijmegen, Enschede, Kerkrade,
                                    // Vaals, Maastricht, Liege, Koblenz, Kassel and Osnabrueck).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 6.40, south = 50.85, east = 8.60, north = 52.10),
                                            GeoBox(west = 6.07, south = 50.65, east = 6.40, north = 50.84),
                                            GeoBox(west = 6.14, south = 50.84, east = 6.40, north = 51.30),
                                            GeoBox(west = 6.20, south = 51.30, east = 6.40, north = 51.72),
                                            GeoBox(west = 6.04, south = 51.72, east = 6.40, north = 51.90),
                                            GeoBox(west = 6.95, south = 52.10, east = 7.90, north = 52.38),
                                            GeoBox(west = 8.40, south = 52.10, east = 9.10, north = 52.52),
                                            GeoBox(west = 6.40, south = 50.52, east = 8.45, north = 50.85),
                                            GeoBox(west = 8.60, south = 51.10, east = 9.45, north = 52.10),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Bavaria (BVV)",
                            BAVARIA_URL,
                            listOf(bavariaAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Bavaria stepped along Austrian, Swiss, Czech and German state borders
                                    // (including Lindau, Garmisch, Berchtesgaden and Passau; excluding Salzburg,
                                    // Innsbruck, Bregenz, Konstanz, Ulm, Stuttgart, Frankfurt, Fulda, Erfurt,
                                    // Plzen and Linz).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 10.20, south = 47.85, east = 12.90, north = 50.10),
                                            GeoBox(west = 9.05, south = 49.55, east = 10.20, north = 50.25),
                                            GeoBox(west = 10.20, south = 50.10, east = 12.30, north = 50.55),
                                            GeoBox(west = 10.10, south = 47.42, east = 12.90, north = 47.85),
                                            GeoBox(west = 9.64, south = 47.52, east = 10.10, north = 47.78),
                                            GeoBox(west = 12.90, south = 47.85, east = 13.80, north = 49.25),
                                            GeoBox(west = 12.90, south = 47.55, east = 13.08, north = 47.75),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "basemap.at",
                            BASEMAP_AT_URL,
                            listOf(basemapAt),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // West Austria (Vorarlberg/Tyrol, excluding Munich/Rosenheim/Bolzano), Central Austria/Carinthia,
                                    // and Styria/East Austria (excluding Maribor and Bratislava while keeping Spielfeld, Kittsee,
                                    // Berg and Hainburg).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 9.52, south = 46.85, east = 12.75, north = 47.72),
                                            GeoBox(west = 12.15, south = 46.37, east = 14.95, north = 49.02),
                                            GeoBox(west = 14.95, south = 46.64, east = 17.00, north = 49.02),
                                            GeoBox(west = 14.95, south = 46.64, east = 17.16, north = 48.104),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "swisstopo SWISSIMAGE",
                            SWISSTOPO_URL,
                            listOf(swisstopo),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    boxes = listOf(GeoBox(west = 5.95, south = 45.81, east = 10.50, north = 47.81)),
                                ),
                        ),
                        ServerEntry(
                            "PDOK Netherlands",
                            PDOK_NL_URL,
                            listOf(pdok),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Netherlands stepped along the Belgian and German borders (excluding Brussels, Antwerp,
                                    // Ghent, Assenede, Kleve and Aachen while keeping Sas van Gent, Venlo, Nijmegen, Vaals and Kerkrade).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 3.35, south = 51.84, east = 7.23, north = 53.56),
                                            GeoBox(west = 3.35, south = 51.65, east = 6.00, north = 51.84),
                                            GeoBox(west = 3.35, south = 51.25, east = 6.24, north = 51.65),
                                            GeoBox(west = 3.76, south = 51.20, east = 4.02, north = 51.25),
                                            GeoBox(west = 5.55, south = 50.83, east = 6.12, north = 51.25),
                                            GeoBox(west = 5.55, south = 50.75, east = 6.04, north = 50.83),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "PNOA Spain",
                            PNOA_SPAIN_URL,
                            listOf(pnoa),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Mainland Spain stepped along Portugal, the Pyrenees and Gibraltar/Tarifa (including
                                    // Aviles, Bera, Llivia, Olivenza, Valencia de Alcantara, La Codosera, Alcantara and
                                    // Rosal de la Frontera; excluding Braganca, Chaves, Lisbon, Porto, Portalegre, Elvas,
                                    // Mourao, Amareleja, Faro, Andorra, French border towns, Tangier, Algiers and Mostaganem), plus
                                    // Balearics, Ceuta, Melilla and Canary Islands.
                                    boxes =
                                        listOf(
                                            GeoBox(west = -9.35, south = 41.88, east = -6.55, north = 43.82),
                                            GeoBox(west = -6.55, south = 40.80, east = -1.75, north = 43.70),
                                            GeoBox(west = -6.80, south = 40.80, east = -6.55, north = 41.25),
                                            GeoBox(west = -6.85, south = 39.50, east = -1.75, north = 40.80),
                                            GeoBox(west = -6.95, south = 40.15, east = -6.85, north = 40.27),
                                            GeoBox(west = -6.95, south = 39.68, east = -6.85, north = 39.90),
                                            GeoBox(west = -7.05, south = 37.80, east = -1.75, north = 39.50),
                                            GeoBox(west = -7.28, south = 39.15, east = -7.05, north = 39.46),
                                            GeoBox(west = -7.30, south = 38.45, east = -7.05, north = 38.78),
                                            GeoBox(west = -7.22, south = 38.22, east = -7.05, north = 38.45),
                                            GeoBox(west = -7.26, south = 37.92, east = -7.05, north = 38.00),
                                            GeoBox(west = -7.45, south = 35.98, east = -1.75, north = 37.80),
                                            GeoBox(west = -1.75, south = 37.30, east = 3.35, north = 42.45),
                                            GeoBox(west = -1.75, south = 42.45, east = 1.35, north = 42.86),
                                            GeoBox(west = -1.78, south = 42.86, east = -1.45, north = 43.31),
                                            GeoBox(west = 1.93, south = 42.44, east = 2.02, north = 42.49),
                                            GeoBox(west = 1.15, south = 38.60, east = 4.40, north = 40.15),
                                            GeoBox(west = -5.38, south = 35.87, east = -5.27, north = 35.92),
                                            GeoBox(west = -3.00, south = 35.25, east = -2.90, north = 35.33),
                                            GeoBox(west = -18.20, south = 27.60, east = -13.30, north = 29.50),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Poland (GUGiK ORTO)",
                            POLAND_URL,
                            listOf(polandAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 19,
                                    // Poland stepped along German, Czech, Slovak, Ukrainian, Belarusian,
                                    // Lithuanian and Russian borders (including Szczecin, Swinoujscie, Slubice,
                                    // Zgorzelec, Cieszyn, Zakopane, Suwalki and Bialystok; excluding Frankfurt
                                    // (Oder), Berlin, Dresden, Prague, Ostrava, Kosice, Lviv, Brest, Vilnius
                                    // and Kaliningrad).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 16.00, south = 50.00, east = 22.80, north = 53.80),
                                            GeoBox(west = 14.15, south = 52.60, east = 16.00, north = 54.05),
                                            GeoBox(west = 14.553, south = 51.05, east = 16.00, north = 52.60),
                                            GeoBox(west = 16.00, south = 53.80, east = 19.60, north = 54.85),
                                            GeoBox(west = 20.90, south = 53.80, east = 23.45, north = 54.40),
                                            GeoBox(west = 22.80, south = 52.55, east = 23.95, north = 53.80),
                                            GeoBox(west = 22.80, south = 49.60, east = 23.60, north = 52.55),
                                            GeoBox(west = 18.50, south = 49.25, east = 22.80, north = 50.00),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Japan (GSI)",
                            JAPAN_GSI_URL,
                            listOf(japanGsi),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 18,
                                    // Japan archipelago (Honshu, Kyushu, Shikoku, Hokkaido and Okinawa/Sakishima;
                                    // excluding Busan, Seoul, Shanghai, Taipei, Vladivostok and Sakhalin).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 132.00, south = 33.00, east = 141.00, north = 38.50),
                                            GeoBox(west = 129.50, south = 31.20, east = 132.00, north = 34.40),
                                            GeoBox(west = 139.50, south = 38.50, east = 145.80, north = 45.55),
                                            GeoBox(west = 123.80, south = 24.00, east = 128.50, north = 27.00),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "New South Wales",
                            NSW_URL,
                            listOf(nswAerial),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 20,
                                    // New South Wales and Australian Capital Territory (including Sydney, Canberra,
                                    // Wollongong, Newcastle, Broken Hill, Tweed Heads, Albury and Eden; excluding
                                    // Brisbane, Gold Coast, Melbourne, Wodonga, Mildura and Adelaide).
                                    boxes =
                                        listOf(
                                            GeoBox(west = 145.00, south = -35.80, east = 152.50, north = -29.00),
                                            GeoBox(west = 141.00, south = -34.00, east = 145.00, north = -29.00),
                                            GeoBox(west = 152.50, south = -33.00, east = 153.70, north = -28.17),
                                            GeoBox(west = 146.85, south = -36.08, east = 150.20, north = -35.80),
                                            GeoBox(west = 148.50, south = -37.20, east = 150.10, north = -36.08),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "USGS The National Map",
                            USGS_URL,
                            listOf(usgs),
                            tile =
                                RasterTileSpec(
                                    imageSizePx = 256,
                                    minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                                    maxZoom = 16,
                                    // CONUS stepped along both the Canadian border (including Houghton and Oswego; excluding
                                    // Toronto, Ottawa, Montreal and Vancouver) and the Mexican border (including San Diego,
                                    // El Paso, Big Bend, Laredo and Brownsville; excluding Ensenada, Hermosillo, Chihuahua
                                    // and Monterrey), plus Alaska split at -141 to keep Whitehorse/Yukon outside, Hawaii,
                                    // and Puerto Rico / USVI.
                                    boxes =
                                        listOf(
                                            GeoBox(west = -125.0, south = 32.47, east = -114.5, north = 49.00),
                                            GeoBox(west = -114.5, south = 31.30, east = -106.7, north = 49.00),
                                            GeoBox(west = -106.7, south = 31.25, east = -105.0, north = 49.00),
                                            GeoBox(west = -105.0, south = 28.95, east = -101.5, north = 49.00),
                                            GeoBox(west = -101.5, south = 28.20, east = -99.9, north = 49.00),
                                            GeoBox(west = -99.9, south = 27.35, east = -99.3, north = 49.00),
                                            GeoBox(west = -99.3, south = 26.35, east = -98.8, north = 49.00),
                                            GeoBox(west = -98.8, south = 25.80, east = -95.2, north = 49.00),
                                            GeoBox(west = -95.2, south = 28.80, east = -89.5, north = 49.00),
                                            GeoBox(west = -89.5, south = 24.40, east = -82.4, north = 46.85),
                                            GeoBox(west = -89.50, south = 46.85, east = -87.60, north = 47.50),
                                            GeoBox(west = -82.4, south = 24.40, east = -76.2, north = 43.35),
                                            GeoBox(west = -76.75, south = 43.35, east = -76.20, north = 43.65),
                                            GeoBox(west = -76.2, south = 35.00, east = -70.5, north = 45.01),
                                            GeoBox(west = -70.5, south = 41.20, east = -66.9, north = 47.46),
                                            GeoBox(west = -179.9, south = 51.00, east = -141.0, north = 71.50),
                                            GeoBox(west = -141.0, south = 54.50, east = -129.9, north = 60.30),
                                            GeoBox(west = -160.6, south = 18.80, east = -154.7, north = 22.40),
                                            GeoBox(west = -67.4, south = 17.60, east = -64.5, north = 18.60),
                                        ),
                                ),
                        ),
                        ServerEntry(
                            "Sentinel-2 cloudless 2016 (EOX)",
                            SENTINEL2_URL,
                            listOf(sentinel2),
                            tile = RasterTileSpec(imageSizePx = 256, minZoom = 0, maxZoom = SENTINEL_MAX_ZOOM),
                        ),
                    ),
                // The Layers panel's overlays, keyless volunteer tile servers drawing OpenStreetMap data:
                // OpenRailwayMap serves 512 px tiles to z19 (capped at 256 dp on all screens so labels stay
                // readable and crisp); Waymarked Trails serves 256 px tiles to z18 whose baked guidepost labels
                // become unreadable (~2.7 dp) at 128 dp, so minTileSizeDp = 256 preserves legibility until vectors.
                Service.Transit to
                    listOf(
                        ServerEntry(
                            "OpenRailwayMap",
                            "https://tiles.openrailwaymap.org/standard/{z}/{x}/{y}.png",
                            listOf(openRailwayMap, openStreetMap),
                            tile = RasterTileSpec(imageSizePx = 512, minZoom = 0, maxZoom = 19, minTileSizeDp = 256, maxTileSizeDp = 256),
                        ),
                    ),
                Service.Cycling to
                    listOf(
                        ServerEntry(
                            "Waymarked Trails cycling",
                            "https://tile.waymarkedtrails.org/cycling/{z}/{x}/{y}.png",
                            listOf(waymarkedTrails, openStreetMap),
                            tile = RasterTileSpec(imageSizePx = 256, minZoom = 0, maxZoom = 18, minTileSizeDp = 256),
                        ),
                    ),
                Service.Hiking to
                    listOf(
                        ServerEntry(
                            "Waymarked Trails hiking",
                            "https://tile.waymarkedtrails.org/hiking/{z}/{x}/{y}.png",
                            listOf(waymarkedTrails, openStreetMap),
                            tile = RasterTileSpec(imageSizePx = 256, minZoom = 0, maxZoom = 18, minTileSizeDp = 256),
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
