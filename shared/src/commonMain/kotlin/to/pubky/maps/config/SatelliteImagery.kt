package to.pubky.maps.config

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.splitViewBoxes
import to.pubky.maps.place.wrapLongitude
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.tan

/** Zoom range, tile size, and coverage boxes of a Satellite imagery entry in [Service.Satellite]. */
typealias AerialSourceSpec = RasterTileSpec

/** One MapLibre raster source/layer entry produced for [MapType.Satellite] in bottom-to-top draw order. */
data class SatelliteDrawLayer(
    val idSuffix: String,
    val url: String,
    val tile: RasterTileSpec,
    val boundingBox: GeoBox? = null,
) {
    val minZoom: Int get() = tile.minZoom
    val maxZoom: Int get() = tile.maxZoom

    fun declaredTileSize(density: Float): Int = tile.declaredTileSize(density)
}

/** Minimum zoom at which national aerial orthophotos replace Sentinel-2 inside their coverage boxes. */
internal const val NATIONAL_AERIAL_MIN_ZOOM = 12

/** Zoom from which nearby regional aerial boxes are declared so tiles are ready at zoom 12. */
internal const val SATELLITE_REGIONAL_DECLARE_MIN_ZOOM = 10.5

/** Minimum geographic margin (degrees) added around a view box so normal panning never churns raster layers. */
internal const val SATELLITE_MIN_VIEW_PAD_DEG = 0.25

/**
 * Factor beyond which an existing window's buffered box is rebuilt smaller at rest. Larger than 2x
 * so a single zoom step in (halving the view span) keeps the same window without churn.
 */
private const val SATELLITE_WINDOW_SHRINK_FACTOR = 3.0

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
    Black,
}

/** Hosts of regional aerial services that can return solid white border tiles (at all zooms or z12 JPEG) instead of 404. */
private val WhiteBlankAerialUrlPrefixes: List<String> =
    listOf(
        "https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissimage/",
        "https://mapsneu.wien.gv.at/basemap/bmaporthofoto30cm/",
        "https://service.pdok.nl/hwh/luchtfotorgb/",
        "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/",
        "https://jounin-kartat.kapsi.fi/wmts/ortokuva/",
        "https://openmap.stockholm.se/bios/wms/app/baggis/web/WMS_STHLM_ORTOFOTO_2018",
        "https://au-vic-melbourne-imagery.openstreetmap.org/layer/melbourne-2020/",
        "https://raster.geosampa.prefeitura.sp.gov.br/geoserver/geoportal/wms",
        "https://pgeo3.rio.rj.gov.br/arcgis/services/Imagens/Mosaico_2024/ImageServer/WMSServer",
    )

/** The coverage and zoom range for [url]; custom global entries default to world-wide up to zoom [CUSTOM_SATELLITE_MAX_ZOOM]. */
fun satelliteSpecOf(url: String): AerialSourceSpec =
    ServerDefaults.lists[Service.Satellite].firstOrNull { it.url == url }?.tile ?: Service.Satellite.defaultTileSpec()

/** The coverage, zoom range, and tile spec for [entry], preferring its own [ServerEntry.tile]. */
fun satelliteSpecOf(entry: ServerEntry): AerialSourceSpec = effectiveTileSpec(Service.Satellite, entry)

/** Whether [entry] is a bounded regional aerial source rather than a global imagery layer. */
fun isRegionalSatellite(entry: ServerEntry): Boolean = satelliteSpecOf(entry).isRegional

/** Whether [url] is the default global Sentinel-2 cloudless 2016 source. */
fun isSentinel2Url(url: String): Boolean = url == ServerDefaults.SENTINEL2_URL

/** Returns the solid border colour to strip from edge-connected void areas on [url], or null if none. */
fun aerialBorderColorOf(url: String): AerialBorderColor? =
    when {
        url.startsWith("https://www.ign.es/wmts/pnoa-ma?") -> AerialBorderColor.PnoaVoid

        url.startsWith("https://mapy.geoportal.gov.pl/wss/service/PZGIK/ORTO/") ||
            url.startsWith("https://act-imagery.openstreetmap.org/layer/act_aerial_imagery_") ||
            (
                url.startsWith(
                    "https://idt2-geoserver.regione.veneto.it/geoserver/",
                ) && "ortofoto_agea_2024" in url
            ) -> AerialBorderColor.Black

        WhiteBlankAerialUrlPrefixes.any { url.startsWith(it) } ||
            (url.startsWith("https://data.geopf.fr/wmts?") && "ORTHOIMAGERY.ORTHOPHOTOS" in url) -> AerialBorderColor.White

        else -> null
    }

/** Whether [url] belongs to a regional aerial WMTS whose border tiles may need blank-border filtering. */
fun isBlankAerialTileCandidate(url: String): Boolean = aerialBorderColorOf(url) != null

/**
 * Whether [url] is a regional aerial tile source (Queensland's ArcGIS WMTS) that answers
 * HTTP 400 without caching headers for missing tiles in sparse outback areas rather than 404/204.
 */
internal fun isMissingAs400AerialTileCandidate(url: String): Boolean =
    url.startsWith("https://spatial-img.information.qld.gov.au/arcgis/rest/services/Basemaps/LatestStateProgram_AllUsers/")

/** Whether [url] is a WMS `GetMap` tile request. */
internal fun isWmsTileUrl(url: String): Boolean {
    val lower = url.lowercase()
    return "service=wms" in lower && "request=getmap" in lower
}

private val RasterServicePrefixes: List<String> by lazy {
    listOf(Service.Satellite, Service.Terrain, Service.Transit, Service.Cycling, Service.Hiking)
        .flatMap { service -> ServerDefaults.lists[service] }
        .map { it.url.substringBefore('{') }
        .distinct()
}

/** Whether [url] requests a raster tile whose HTTP 200 payload must be an image rather than an XML/HTML error. */
internal fun isRasterTileUrl(url: String): Boolean {
    if (isBlankAerialTileCandidate(url) || isWmsTileUrl(url)) return true
    val lower = url.lowercase()
    if ("f=image" in lower && "format=png" in lower) return true
    val path = lower.substringBefore('?').substringBefore('#')
    if (path.endsWith(".pbf") || path.endsWith(".mvt")) return false
    if (path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".webp")) return true
    return RasterServicePrefixes.any { url.startsWith(it) }
}

/**
 * Rewrites a built-in Satellite tile [url] onto [fixtureOrigin] (for benchmark runs without
 * hitting real imagery servers); null when [url] is not a built-in Satellite tile address.
 */
fun rewriteBuiltInSatelliteUrl(
    url: String,
    fixtureOrigin: String,
): String? {
    val matched =
        ServerDefaults.lists[Service.Satellite].any { entry ->
            url.startsWith(entry.url.substringBefore('{'))
        }
    if (!matched) return null
    val origin = fixtureOrigin.trimEnd('/')
    val suffix = url.removePrefix("https://").removePrefix("http://")
    return "$origin/$suffix"
}

/** Viewport edge bounds used to decide which regional Satellite boxes are near the screen. */
data class SatelliteViewBounds(
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
)

/** Active regional box filter and zoom gate passed to MapLibre's Satellite raster layers. */
data class SatelliteLayerWindow(
    val boxes: List<GeoBox>,
    val includeRegional: Boolean,
)

/**
 * Expands [view] by at least its own span (and at least [SATELLITE_MIN_VIEW_PAD_DEG] on each side)
 * so panning across a city keeps the same Satellite layer declarations without churn.
 */
fun bufferedSatelliteBox(view: GeoBox): GeoBox {
    val padLon = maxOf(view.east - view.west, SATELLITE_MIN_VIEW_PAD_DEG)
    val padLat = maxOf(view.north - view.south, SATELLITE_MIN_VIEW_PAD_DEG)
    return GeoBox(
        west = (view.west - padLon).coerceAtLeast(-180.0),
        south = (view.south - padLat).coerceAtLeast(-90.0),
        east = (view.east + padLon).coerceAtMost(180.0),
        north = (view.north + padLat).coerceAtMost(90.0),
    )
}

/**
 * Fallback buffered Satellite box around ([centerLat], [centerLon]), wrapping longitudes past ±180°,
 * before the first map viewport bounds are known.
 */
fun fallbackSatelliteViewBox(
    centerLat: Double,
    centerLon: Double,
): GeoBox {
    val lon = wrapLongitude(centerLon)
    val lat = centerLat.coerceIn(-90.0, 90.0)
    return bufferedSatelliteBox(
        GeoBox(
            west = (lon - 0.15).coerceAtLeast(-180.0),
            south = (lat - 0.15).coerceAtLeast(-90.0),
            east = (lon + 0.15).coerceAtMost(180.0),
            north = (lat + 0.15).coerceAtMost(90.0),
        ),
    )
}

/**
 * Fallback buffered Satellite box around [center] before the first map viewport bounds are known.
 */
fun fallbackSatelliteViewBox(center: GeoPoint): GeoBox = fallbackSatelliteViewBox(center.lat, center.lon)

/**
 * Wraps [bounds] onto `[-180, 180]` via [splitViewBoxes] (whole width when `>= 360°`, else one box
 * or two boxes split across the antimeridian when wrapped `west > east`).
 */
fun satelliteViewBoxes(bounds: SatelliteViewBounds): List<GeoBox> = splitViewBoxes(bounds.west, bounds.south, bounds.east, bounds.north)

/**
 * Computes the next [SatelliteLayerWindow] from the previous [current] window, camera motion
 * [moving], [zoom], optional viewport [bounds] (bounds with a `NaN` edge count as none), and
 * [center]. When [current] is null (initial frame or switch to Satellite), seeds immediately
 * even if the camera is still moving; when
 * zooming past [SATELLITE_REGIONAL_DECLARE_MIN_ZOOM] turns regional layers on, rebuilds boxes
 * from the current view immediately as well. Thereafter updates boxes only at rest when the
 * view escapes [current] or [current] is more than [SATELLITE_WINDOW_SHRINK_FACTOR] times as
 * wide or tall as the current buffered box.
 */
fun nextSatelliteLayerWindow(
    current: SatelliteLayerWindow?,
    moving: Boolean,
    zoom: Double,
    bounds: SatelliteViewBounds?,
    center: GeoPoint,
): SatelliteLayerWindow {
    val nowRegional = zoom reaches SATELLITE_REGIONAL_DECLARE_MIN_ZOOM
    val nextRegional =
        if (current == null || (nowRegional != current.includeRegional && (!moving || nowRegional))) {
            nowRegional
        } else {
            current.includeRegional
        }
    val regionalTurnedOn = nextRegional && current?.includeRegional == false
    // Bounds that are no place on the globe (a NaN edge) count as not known yet.
    val viewParts = bounds?.let(::satelliteViewBoxes)?.ifEmpty { null }
    val nextBoxes =
        if (viewParts == null) {
            if (current == null || regionalTurnedOn) {
                listOf(fallbackSatelliteViewBox(center))
            } else {
                current.boxes
            }
        } else {
            val allContained = current != null && viewParts.all { part -> current.boxes.any { it.contains(part) } }
            if (current == null || regionalTurnedOn) {
                viewParts.map(::bufferedSatelliteBox)
            } else if (moving) {
                current.boxes
            } else {
                val newBoxes = viewParts.map(::bufferedSatelliteBox)
                if (!allContained || isMuchLargerSatelliteWindow(current.boxes, newBoxes)) {
                    newBoxes
                } else {
                    current.boxes
                }
            }
        }
    return SatelliteLayerWindow(boxes = nextBoxes, includeRegional = nextRegional)
}

private fun isMuchLargerSatelliteWindow(
    current: List<GeoBox>,
    target: List<GeoBox>,
): Boolean {
    if (current.isEmpty() || target.isEmpty()) return true
    val currentLon = current.sumOf { it.east - it.west }
    val targetLon = target.sumOf { it.east - it.west }
    val currentLat = current.maxOf { it.north - it.south }
    val targetLat = target.maxOf { it.north - it.south }
    return currentLon > targetLon * SATELLITE_WINDOW_SHRINK_FACTOR ||
        currentLat > targetLat * SATELLITE_WINDOW_SHRINK_FACTOR
}

/**
 * The Satellite raster layers to draw in MapLibre from bottom to top for the user's [servers] list
 * and the [winner] selected by `TileLayers`. Entries earlier in [servers] sit higher on the map
 * (IGN France and basemap.at sit above swisstopo so their blank border tiles let swisstopo through
 * while sharp French/Austrian photos cover swisstopo's blurry out-of-country mosaic), so
 * higher-priority regional layers draw over lower-priority ones and over the global base layer
 * underneath. When [viewBoxes] is given, only regional boxes overlapping any box in [viewBoxes]
 * (and only when [includeRegional] is true) are included, avoiding declaring all regional
 * raster layers when viewing a single area.
 */
fun satelliteLayersToDraw(
    servers: List<ServerEntry>,
    winner: ServerEntry,
    viewBoxes: List<GeoBox>? = null,
    includeRegional: Boolean = true,
): List<SatelliteDrawLayer> {
    val layers = ArrayList<SatelliteDrawLayer>()
    for (index in servers.indices.reversed()) {
        val entry = servers[index]
        val spec = satelliteSpecOf(entry)
        if (spec.isRegional) {
            if (!includeRegional) continue
            spec.boxes.forEachIndexed { boxIndex, box ->
                if (viewBoxes == null || viewBoxes.any { it.overlaps(box) }) {
                    layers +=
                        SatelliteDrawLayer(
                            idSuffix = "satellite-$index-$boxIndex",
                            url = entry.url,
                            tile = spec,
                            boundingBox = box,
                        )
                }
            }
        } else if (entry.url == winner.url) {
            layers +=
                SatelliteDrawLayer(
                    idSuffix = "satellite",
                    url = entry.url,
                    tile = spec,
                    boundingBox = null,
                )
        }
    }
    return layers
}

/** MapLibre's base tile zoom assumes 512 dp; 256 dp asks zoom + 1 and 128 dp asks zoom + 2. */
internal fun tileZoomOffsetFor(tileSizeDp: Int): Int =
    when {
        tileSizeDp <= 128 -> 2
        tileSizeDp <= 256 -> 1
        else -> 0
    }

/**
 * Whether a regional aerial [spec] is declared and requested by MapLibre at map [zoom] on a screen
 * of [density]: regional layers are declared from [SATELLITE_REGIONAL_DECLARE_MIN_ZOOM] and
 * MapLibre asks tile zoom `round(zoom + tileZoomOffsetFor(spec.declaredTileSize(density)))`.
 */
internal fun isRegionalSatelliteDrawnAt(
    spec: AerialSourceSpec,
    zoom: Double,
    density: Float = 1f,
): Boolean {
    if (!spec.isRegional || !(zoom reaches SATELLITE_REGIONAL_DECLARE_MIN_ZOOM)) return false
    val tileZoom = round(zoom + tileZoomOffsetFor(spec.declaredTileSize(density))).toInt()
    return tileZoom >= spec.minZoom
}

/**
 * Credits for the currently drawn Satellite layers at [center], map [zoom], and screen [density]:
 * any regional source in [servers] active at ([center], [zoom], [density]) followed by the global
 * [winner]'s credits (when drawn).
 */
fun satelliteCreditsOf(
    servers: List<ServerEntry>,
    winner: ServerEntry?,
    center: GeoPoint?,
    zoom: Double,
    density: Float = 1f,
): List<AttributionLink> {
    if (winner == null) return emptyList()
    val regional =
        if (center != null) {
            servers
                .filter { entry ->
                    val spec = satelliteSpecOf(entry)
                    isRegionalSatelliteDrawnAt(spec, zoom, density) && spec.covers(center)
                }.flatMap { it.attribution }
        } else {
            emptyList()
        }
    val winnerSpec = satelliteSpecOf(winner)
    val base =
        if (!winnerSpec.isRegional ||
            (center != null && isRegionalSatelliteDrawnAt(winnerSpec, zoom, density) && winnerSpec.covers(center))
        ) {
            winner.attribution
        } else {
            emptyList()
        }
    return (regional + base).distinctBy { it.url }
}

/**
 * Whether to show [NO_SHARPER_IMAGERY_TEXT]: true while Satellite is actively drawing Sentinel-2
 * past zoom 14 and no regional aerial source in [servers] covers [center] at [zoom] and [density].
 */
fun showNoSharperImageryNote(
    satelliteActive: Boolean,
    servers: List<ServerEntry>,
    winner: ServerEntry?,
    center: GeoPoint?,
    zoom: Double,
    density: Float = 1f,
): Boolean {
    if (!satelliteActive || winner == null || center == null) return false
    if (!(zoom isPast SENTINEL_SHARP_LIMIT_ZOOM)) return false
    if (!isSentinel2Url(winner.url)) return false
    return servers.none { entry ->
        val spec = satelliteSpecOf(entry)
        isRegionalSatelliteDrawnAt(spec, zoom, density) && spec.covers(center)
    }
}

/**
 * Returns `(z, x, y)` inside [entry]'s first coverage box at its `minZoom` when probing a list
 * that contains only regional Satellite sources (user removed Sentinel-2); null if [entry] has no box.
 */
fun regionalProbeTile(entry: ServerEntry): Triple<Int, Int, Int>? {
    val spec = satelliteSpecOf(entry)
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
