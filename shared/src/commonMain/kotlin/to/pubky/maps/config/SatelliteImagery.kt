package to.pubky.maps.config

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.tan

/**
 * Zoom range and geographic coverage of a Satellite imagery entry in [Service.Satellite].
 * Entries with non-empty [boxes] are national aerial layers drawn only inside those boxes from
 * [minZoom] up to [maxZoom], so zero requests leave the phone outside their country and tiles
 * fall through to the global layer ([ServerDefaults.sentinel2Url]) underneath.
 */
data class AerialSourceSpec(
    val minZoom: Int,
    val maxZoom: Int,
    val boxes: List<GeoBox> = emptyList(),
) {
    val isRegional: Boolean get() = boxes.isNotEmpty()

    fun covers(point: GeoPoint): Boolean = boxes.any { it.contains(point) }
}

/** One MapLibre raster source/layer entry produced for [MapType.Satellite] in bottom-to-top draw order. */
data class SatelliteDrawLayer(
    val idSuffix: String,
    val url: String,
    val minZoom: Int,
    val maxZoom: Int,
    val boundingBox: GeoBox? = null,
)

/** Minimum zoom at which national aerial orthophotos replace Sentinel-2 inside their coverage boxes. */
internal const val NATIONAL_AERIAL_MIN_ZOOM = 12

/** Sentinel-2's 10 m pixels have no sharper tiles left past zoom 14. */
internal const val SENTINEL_SHARP_LIMIT_ZOOM = 14.0

/** Shown past zoom 14 where only Sentinel-2 exists. */
const val NO_SHARPER_IMAGERY_TEXT = "No sharper imagery here"

/** Default global fallback imagery max zoom (Sentinel-2 cloudless 2016). */
internal const val SENTINEL_MAX_ZOOM = 15

/** Max zoom used for a user-added Satellite server without built-in bounds. */
internal const val CUSTOM_SATELLITE_MAX_ZOOM = 19

/** Solid border colour returned outside coverage by a regional aerial WMTS server. */
enum class AerialBorderColor {
    White,
    PnoaVoid,
}

/** Zoom range and coverage boxes of every built-in [Service.Satellite] source, keyed by template URL. */
private val BuiltInSatelliteSpecs: Map<String, AerialSourceSpec> =
    mapOf(
        ServerDefaults.SWISSTOPO_URL to
            AerialSourceSpec(
                minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                maxZoom = 20,
                boxes = listOf(GeoBox(west = 5.95, south = 45.81, east = 10.50, north = 47.81)),
            ),
        ServerDefaults.IGN_FRANCE_URL to
            AerialSourceSpec(
                minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                maxZoom = 19,
                // Metropolitan France + Corsica stepped along Belgium/Channel/Pyrenees/Alps/Swiss
                // borders (including Mulhouse, Annecy and Chamonix; excluding Brighton, Brussels,
                // Luxembourg, Turin, Aosta, Andorra, Pamplona and Irun).
                boxes =
                    listOf(
                        GeoBox(west = -5.20, south = 43.36, east = -1.78, north = 50.12),
                        GeoBox(west = -1.78, south = 42.85, east = 0.50, north = 50.12),
                        GeoBox(west = 0.50, south = 42.75, east = 1.40, north = 50.12),
                        GeoBox(west = 1.40, south = 42.62, east = 1.78, north = 51.10),
                        GeoBox(west = 1.78, south = 42.44, east = 3.70, north = 51.10),
                        GeoBox(west = 3.70, south = 42.95, east = 5.95, north = 50.32),
                        GeoBox(west = 5.95, south = 47.45, east = 8.24, north = 49.50),
                        GeoBox(west = 5.95, south = 44.30, east = 7.12, north = 47.45),
                        GeoBox(west = 5.95, south = 42.95, east = 7.65, north = 44.30),
                        GeoBox(west = 8.50, south = 41.30, east = 9.60, north = 43.05),
                    ),
            ),
        ServerDefaults.BASEMAP_AT_URL to
            AerialSourceSpec(
                minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                maxZoom = 19,
                // West Austria (Vorarlberg/Tyrol, excluding Munich/Rosenheim/Bolzano) and Central/East Austria.
                boxes =
                    listOf(
                        GeoBox(west = 9.52, south = 46.85, east = 12.75, north = 47.72),
                        GeoBox(west = 12.15, south = 46.37, east = 17.16, north = 49.02),
                    ),
            ),
        ServerDefaults.PDOK_NL_URL to
            AerialSourceSpec(
                minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                maxZoom = 19,
                // Main Netherlands + South Limburg (excluding Brussels, Antwerp and Ghent).
                boxes =
                    listOf(
                        GeoBox(west = 3.35, south = 51.25, east = 7.23, north = 53.56),
                        GeoBox(west = 5.55, south = 50.75, east = 6.12, north = 51.25),
                    ),
            ),
        ServerDefaults.PNOA_SPAIN_URL to
            AerialSourceSpec(
                minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                maxZoom = 19,
                // Mainland Spain stepped along Portugal and the Pyrenees (excluding Braganca,
                // Chaves, Lisbon, Porto, Portalegre, Elvas, Faro, Andorra and French border towns),
                // plus Balearics, Ceuta/Melilla and Canary Islands.
                boxes =
                    listOf(
                        GeoBox(west = -9.35, south = 41.88, east = -6.55, north = 43.82),
                        GeoBox(west = -6.55, south = 42.00, east = -1.75, north = 43.55),
                        GeoBox(west = -6.55, south = 40.80, east = -1.75, north = 42.00),
                        GeoBox(west = -6.85, south = 39.50, east = -1.75, north = 40.80),
                        GeoBox(west = -7.05, south = 37.80, east = -1.75, north = 39.50),
                        GeoBox(west = -7.45, south = 35.80, east = -1.75, north = 37.80),
                        GeoBox(west = -1.75, south = 35.80, east = 4.40, north = 42.45),
                        GeoBox(west = -1.75, south = 42.45, east = 1.35, north = 42.86),
                        GeoBox(west = -3.00, south = 35.25, east = -2.90, north = 35.33),
                        GeoBox(west = -18.20, south = 27.60, east = -13.30, north = 29.50),
                    ),
            ),
        ServerDefaults.USGS_URL to
            AerialSourceSpec(
                minZoom = NATIONAL_AERIAL_MIN_ZOOM,
                maxZoom = 16,
                // CONUS stepped along the 49th parallel, Great Lakes and St. Lawrence (excluding
                // Toronto, Ottawa, Montreal and Vancouver), plus Alaska, Hawaii and Puerto Rico / USVI.
                boxes =
                    listOf(
                        GeoBox(west = -125.0, south = 24.4, east = -95.2, north = 49.00),
                        GeoBox(west = -95.2, south = 24.4, east = -89.5, north = 49.00),
                        GeoBox(west = -89.5, south = 24.4, east = -82.4, north = 46.85),
                        GeoBox(west = -82.4, south = 24.4, east = -76.2, north = 43.35),
                        GeoBox(west = -76.2, south = 35.0, east = -70.5, north = 45.01),
                        GeoBox(west = -70.5, south = 41.2, east = -66.9, north = 47.46),
                        GeoBox(west = -179.9, south = 51.0, east = -129.9, north = 71.5),
                        GeoBox(west = -160.6, south = 18.8, east = -154.7, north = 22.4),
                        GeoBox(west = -67.4, south = 17.6, east = -64.5, north = 18.6),
                    ),
            ),
        ServerDefaults.SENTINEL2_URL to
            AerialSourceSpec(
                minZoom = 0,
                maxZoom = SENTINEL_MAX_ZOOM,
            ),
    )

/** Hosts of regional JPEG aerial services that return solid white border tiles instead of 404. */
private val WhiteBlankAerialUrlPrefixes: List<String> =
    listOf(
        "https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissimage/",
        "https://mapsneu.wien.gv.at/basemap/bmaporthofoto30cm/",
        "https://service.pdok.nl/hwh/luchtfotorgb/",
    )

/** The coverage and zoom range for [url]; custom global entries default to world-wide up to zoom [CUSTOM_SATELLITE_MAX_ZOOM]. */
fun satelliteSpecOf(url: String): AerialSourceSpec =
    BuiltInSatelliteSpecs[url] ?: AerialSourceSpec(minZoom = 0, maxZoom = CUSTOM_SATELLITE_MAX_ZOOM)

/** Whether [entry] is a bounded regional aerial source rather than a global imagery layer. */
fun isRegionalSatellite(entry: ServerEntry): Boolean = satelliteSpecOf(entry.url).isRegional

/** Whether [url] is the default global Sentinel-2 cloudless 2016 source. */
fun isSentinel2Url(url: String): Boolean = url == ServerDefaults.SENTINEL2_URL

/** Returns the solid border colour to strip from edge-connected void areas on [url], or null if none. */
fun aerialBorderColorOf(url: String): AerialBorderColor? =
    when {
        url.startsWith("https://www.ign.es/wmts/pnoa-ma?") -> AerialBorderColor.PnoaVoid

        WhiteBlankAerialUrlPrefixes.any { url.startsWith(it) } ||
            (url.startsWith("https://data.geopf.fr/wmts?") && "ORTHOIMAGERY.ORTHOPHOTOS" in url) -> AerialBorderColor.White

        else -> null
    }

/** Whether [url] belongs to a regional aerial WMTS whose border tiles may need blank-border filtering. */
fun isBlankAerialTileCandidate(url: String): Boolean = aerialBorderColorOf(url) != null

/**
 * The Satellite raster layers to draw in MapLibre from bottom to top for the user's [servers] list
 * and the [winner] selected by `TileLayers`. Entries earlier in [servers] sit higher on the map
 * (IGN France and basemap.at sit above swisstopo so their blank border tiles let swisstopo through
 * while sharp French/Austrian photos cover swisstopo's blurry out-of-country mosaic), so
 * higher-priority regional layers draw over lower-priority ones and over the global base layer
 * underneath.
 */
fun satelliteLayersToDraw(
    servers: List<ServerEntry>,
    winner: ServerEntry,
): List<SatelliteDrawLayer> {
    val layers = ArrayList<SatelliteDrawLayer>()
    for (index in servers.indices.reversed()) {
        val entry = servers[index]
        val spec = satelliteSpecOf(entry.url)
        if (spec.isRegional) {
            spec.boxes.forEachIndexed { boxIndex, box ->
                layers +=
                    SatelliteDrawLayer(
                        idSuffix = "satellite-$index-$boxIndex",
                        url = entry.url,
                        minZoom = spec.minZoom,
                        maxZoom = spec.maxZoom,
                        boundingBox = box,
                    )
            }
        } else if (entry.url == winner.url) {
            layers +=
                SatelliteDrawLayer(
                    idSuffix = "satellite",
                    url = entry.url,
                    minZoom = spec.minZoom,
                    maxZoom = spec.maxZoom,
                    boundingBox = null,
                )
        }
    }
    return layers
}

/**
 * Credits for the currently drawn Satellite layers at [center] and [zoom]: any regional source in
 * [servers] active at ([center], [zoom]) followed by the global [winner]'s credits (when drawn).
 */
fun satelliteCreditsOf(
    servers: List<ServerEntry>,
    winner: ServerEntry?,
    center: GeoPoint?,
    zoom: Double,
): List<AttributionLink> {
    if (winner == null) return emptyList()
    val regional =
        if (center != null) {
            servers
                .filter { entry ->
                    val spec = satelliteSpecOf(entry.url)
                    spec.isRegional && zoom >= spec.minZoom && spec.covers(center)
                }.flatMap { it.attribution }
        } else {
            emptyList()
        }
    val winnerSpec = satelliteSpecOf(winner.url)
    val base =
        if (!winnerSpec.isRegional || (center != null && zoom >= winnerSpec.minZoom && winnerSpec.covers(center))) {
            winner.attribution
        } else {
            emptyList()
        }
    return (regional + base).distinctBy { it.url }
}

/**
 * Whether to show [NO_SHARPER_IMAGERY_TEXT]: true while Satellite is actively drawing Sentinel-2
 * past zoom 14 and no regional aerial source in [servers] covers [center].
 */
fun showNoSharperImageryNote(
    satelliteActive: Boolean,
    servers: List<ServerEntry>,
    winner: ServerEntry?,
    center: GeoPoint?,
    zoom: Double,
): Boolean {
    if (!satelliteActive || winner == null || center == null) return false
    if (zoom <= SENTINEL_SHARP_LIMIT_ZOOM) return false
    if (!isSentinel2Url(winner.url)) return false
    return servers.none { entry ->
        val spec = satelliteSpecOf(entry.url)
        spec.isRegional && zoom >= spec.minZoom && spec.covers(center)
    }
}

/**
 * Returns `(z, x, y)` inside [entry]'s first coverage box at its `minZoom` when probing a list
 * that contains only regional Satellite sources (user removed Sentinel-2); null if [entry] has no box.
 */
fun regionalProbeTile(entry: ServerEntry): Triple<Int, Int, Int>? {
    val spec = satelliteSpecOf(entry.url)
    val box = spec.boxes.firstOrNull() ?: return null
    val z = spec.minZoom
    val lat = (box.south + box.north) / 2.0
    val lon = (box.west + box.east) / 2.0
    val n = 1 shl z
    val x = floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
    val latRad = lat * PI / 180.0
    val y = floor((1.0 - asinh(tan(latRad)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
    return Triple(z, x, y)
}
