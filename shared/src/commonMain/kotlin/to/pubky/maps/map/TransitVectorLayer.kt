package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.and
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.format
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.neq
import org.maplibre.compose.expressions.dsl.span
import org.maplibre.compose.expressions.dsl.textOffset
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.ColorValue
import org.maplibre.compose.expressions.value.FormattedValue
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.NumberValue
import org.maplibre.compose.expressions.value.StringValue
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.expressions.value.SymbolPlacement
import org.maplibre.compose.expressions.value.TextRotationAlignment
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.compose.sources.Source
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.VectorTileSourceHandle
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.sources.rememberVectorTileSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.MultiLineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerLists
import to.pubky.maps.config.Service
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.regions.CatalogState
import to.pubky.maps.offline.regions.REGIONS_ORIGIN
import to.pubky.maps.offline.regions.RegionBoundaries
import to.pubky.maps.offline.regions.RegionFileKind
import to.pubky.maps.offline.regions.RegionMapFiles
import to.pubky.maps.offline.regions.Regions
import to.pubky.maps.offline.regions.RegionsState
import to.pubky.maps.offline.regions.hasTransitPackForView
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.fallbackColor
import to.pubky.maps.routing.lightenForDarkSurface
import to.pubky.maps.routing.parseRgbHexColor
import to.pubky.maps.routing.toHexRgb
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.FERRY_GLYPH
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.TRAIN_GLYPH
import to.pubky.maps.ui.TRAM_GLYPH

const val TRANSIT_VECTOR_PREFIX = "transit-vector-"
const val TRANSIT_OVERPASS_PREFIX = "${TRANSIT_VECTOR_PREFIX}overpass-"
const val TRANSIT_VECTOR_BUS_CASING_ID = "${TRANSIT_VECTOR_PREFIX}bus-casing"
const val TRANSIT_VECTOR_BUS_ID = "${TRANSIT_VECTOR_PREFIX}bus"
const val TRANSIT_VECTOR_FERRY_CASING_ID = "${TRANSIT_VECTOR_PREFIX}ferry-casing"
const val TRANSIT_VECTOR_FERRY_ID = "${TRANSIT_VECTOR_PREFIX}ferry"
const val TRANSIT_VECTOR_CASING_ID = "${TRANSIT_VECTOR_PREFIX}casing"
const val TRANSIT_VECTOR_LINES_ID = "${TRANSIT_VECTOR_PREFIX}lines"
const val TRANSIT_VECTOR_REF_LABELS_ID = "${TRANSIT_VECTOR_PREFIX}ref-labels"
const val TRANSIT_VECTOR_STOPS_1_ID = "${TRANSIT_VECTOR_PREFIX}stops-1"
const val TRANSIT_VECTOR_STOPS_FERRY_ID = "${TRANSIT_VECTOR_PREFIX}stops-ferry"
const val TRANSIT_VECTOR_STOPS_2_ID = "${TRANSIT_VECTOR_PREFIX}stops-2"
const val TRANSIT_VECTOR_STOPS_3_ID = "${TRANSIT_VECTOR_PREFIX}stops-3"
const val TRANSIT_VECTOR_SELECTED_CASING_ID = "${TRANSIT_VECTOR_PREFIX}selected-casing"
const val TRANSIT_VECTOR_SELECTED_LINE_ID = "${TRANSIT_VECTOR_PREFIX}selected-line"
const val TRANSIT_VECTOR_SELECTED_STOPS_ID = "${TRANSIT_VECTOR_PREFIX}selected-stops"
const val TRANSIT_VECTOR_FOCUSED_STOP_ID = "${TRANSIT_VECTOR_PREFIX}focused-stop"

internal val TRANSIT_VECTOR_IDS = TransitLayerIds(TRANSIT_VECTOR_PREFIX)
internal val TRANSIT_OVERPASS_IDS = TransitLayerIds(TRANSIT_OVERPASS_PREFIX)

/** Layer IDs for a passenger transit layer instance (PMTiles vector tiles or Overpass GeoJSON). */
internal data class TransitLayerIds(
    val prefix: String,
    val busCasing: String = "${prefix}bus-casing",
    val bus: String = "${prefix}bus",
    val ferryCasing: String = "${prefix}ferry-casing",
    val ferry: String = "${prefix}ferry",
    val casing: String = "${prefix}casing",
    val lines: String = "${prefix}lines",
    val refLabels: String = "${prefix}ref-labels",
    val stops1: String = "${prefix}stops-1",
    val stopsFerry: String = "${prefix}stops-ferry",
    val stops2: String = "${prefix}stops-2",
    val stops3: String = "${prefix}stops-3",
    val selectedCasing: String = "${prefix}selected-casing",
    val selectedLine: String = "${prefix}selected-line",
    val selectedStops: String = "${prefix}selected-stops",
    val focusedStop: String = "${prefix}focused-stop",
)

internal const val TRANSIT_ROUTES_SOURCE_LAYER = "transit_routes"
internal const val TRANSIT_STOPS_SOURCE_LAYER = "transit_stops"
internal const val TRANSIT_TILE_URL_TEMPLATE = "${REGIONS_ORIGIN}transit/{z}/{x}/{y}"

private val StationBadgeSize = DpSize(18.dp, 18.dp)
private val TramBadgeSize = DpSize(14.dp, 14.dp)
private val BusDotSize = DpSize(12.dp, 12.dp)
private const val BUS_DOT_CIRCLE = "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z"
private const val STATION_NAME_MIN_ZOOM = 13
private const val TRAM_NAME_MIN_ZOOM = 14
private const val BUS_NAME_MIN_ZOOM = 15
private val STOP_TAP_SLOP = 12.dp
private val ROUTE_TAP_SLOP = 16.dp
private val TRANSIT_STOP_CLICK_PROPERTY = "osm_id"

private fun busStopDotIcon(): ImageVector =
    ImageVector
        .Builder(
            name = "TransitBusStop",
            defaultWidth = BusDotSize.width,
            defaultHeight = BusDotSize.height,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            PathParser().parsePathString(BUS_DOT_CIRCLE).toNodes(),
            fill = SolidColor(Color.White),
            stroke = SolidColor(MapColors.TransitBus),
            strokeLineWidth = 4f,
        ).build()

private val json = Json { ignoreUnknownKeys = true }

/** One line sharing a corridor segment in `transit_routes.routes` (`[rel_id, ref, from, to, colour]`). */
data class CorridorTransitRoute(
    val relId: Long,
    val ref: String,
    val from: String?,
    val to: String?,
    val colourHex: String?,
)

/** A transit line tapped on the vector Transit layer. */
data class TappedTransitRoute(
    val relId: Long,
    val modeRaw: String,
    val mode: TransitLegMode,
    val ref: String,
    val refs: List<String>,
    val colourHex: String?,
    val name: String?,
    val from: String?,
    val to: String?,
    val operatorName: String?,
    val corridorRoutes: List<CorridorTransitRoute>,
) {
    /** Switches the inspected route to another line [entry] sharing the tapped corridor. */
    fun selectCorridorRoute(entry: CorridorTransitRoute): TappedTransitRoute =
        copy(
            relId = entry.relId,
            ref = entry.ref,
            colourHex = entry.colourHex,
            from = entry.from,
            to = entry.to,
            name = null,
            operatorName = null,
        )
}

/** A stop from the vector `transit_stops` layer. */
data class TransitVectorStop(
    val osmId: OsmId,
    val name: String,
    val modeRaw: String,
    val mode: TransitLegMode,
    val point: GeoPoint,
    val rank: Int,
    val refs: String?,
    val relIds: Set<Long>,
    val routeSeqs: Map<Long, Int> = emptyMap(),
) {
    fun toPlaceRef(): PlaceRef =
        PlaceRef(
            uri = osmId.url,
            name = name,
            point = point,
            osm = osmId,
            source = PlaceSource.Map,
            category = transitStopCategory(modeRaw),
        )
}

/** Status of a tapped transit route's ordered stop list. */
enum class TransitRouteStopsStatus {
    Loading,
    Loaded,
    Failed,
    Offline,
}

/** Loaded line segments and ordered stops for a [TappedTransitRoute]. */
data class TransitVectorRouteDetails(
    val segments: List<List<GeoPoint>>,
    val stops: List<TransitVectorStop>,
    val operatorName: String? = null,
    val allLineStops: Boolean = false,
    val stopsStatus: TransitRouteStopsStatus = TransitRouteStopsStatus.Loaded,
)

/** Maps a vector tile `mode` value to [TransitLegMode]. */
internal fun transitVectorModeOf(modeRaw: String?): TransitLegMode =
    when (modeRaw?.trim()?.lowercase()) {
        "train", "rail" -> TransitLegMode.Rail
        "light_rail" -> TransitLegMode.RegionalRail
        "monorail" -> TransitLegMode.Rail
        "subway" -> TransitLegMode.Subway
        "tram" -> TransitLegMode.Tram
        "bus", "trolleybus" -> TransitLegMode.Bus
        "ferry" -> TransitLegMode.Ferry
        else -> TransitLegMode.Rail
    }

/** Human-readable mode title used when a line has no `name`. */
internal fun transitModeTitle(modeRaw: String?): String =
    when (modeRaw?.trim()?.lowercase()) {
        "train", "rail" -> "Train"
        "light_rail" -> "Light rail"
        "monorail" -> "Monorail"
        "subway" -> "Subway"
        "tram" -> "Tram"
        "trolleybus" -> "Trolleybus"
        "bus" -> "Bus"
        "ferry" -> "Ferry"
        else -> "Transit"
    }

private fun transitStopCategory(modeRaw: String?): String =
    when (modeRaw?.trim()?.lowercase()) {
        "bus", "trolleybus" -> "Bus stop"
        "tram" -> "Tram stop"
        "subway" -> "Subway station"
        "ferry" -> "Ferry terminal"
        else -> "Station"
    }

/** Display colour for [colourHex] or [mode] fallback, lightened on dark/Satellite maps. */
internal fun transitVectorColor(
    mode: TransitLegMode,
    colourHex: String?,
    dark: Boolean,
): Color {
    val base = colourHex?.let(::parseRgbHexColor) ?: mode.fallbackColor()
    return if (dark) lightenForDarkSurface(base, minRatio = 3.5) else base
}

/** Hex string of [mode]'s fallback colour for MapLibre expressions. */
internal fun transitModeFallbackHex(
    mode: TransitLegMode,
    dark: Boolean,
): String {
    val base = mode.fallbackColor()
    return (if (dark) lightenForDarkSurface(base, minRatio = 3.5) else base).toHexRgb()
}

private fun transitLineColorExpr(dark: Boolean): JsonArray {
    val base =
        expr(
            "to-color",
            expr("get", "colour"),
            expr(
                "match",
                expr("get", "mode"),
                "train",
                transitModeFallbackHex(TransitLegMode.Rail, dark),
                "rail",
                transitModeFallbackHex(TransitLegMode.Rail, dark),
                "light_rail",
                transitModeFallbackHex(TransitLegMode.RegionalRail, dark),
                "monorail",
                transitModeFallbackHex(TransitLegMode.Rail, dark),
                "subway",
                transitModeFallbackHex(TransitLegMode.Subway, dark),
                "tram",
                transitModeFallbackHex(TransitLegMode.Tram, dark),
                "bus",
                transitModeFallbackHex(TransitLegMode.Bus, dark),
                "trolleybus",
                transitModeFallbackHex(TransitLegMode.Bus, dark),
                "ferry",
                transitModeFallbackHex(TransitLegMode.Ferry, dark),
                transitModeFallbackHex(TransitLegMode.Rail, dark),
            ),
        )
    if (!dark) return base
    return lightenColorExprForDarkSurface(base)
}

/**
 * Lifts low-luminance OSM `colour` lines toward white in dark mode and on Satellite so black or
 * dark-blue lines (e.g. Northern line, Piccadilly, NYC A/C/E) stay readable against `#263238`
 * casings and `#0C0C0C` backgrounds.
 */
internal fun lightenColorExprForDarkSurface(base: JsonArray): JsonArray {
    val rgba = expr("to-rgba", expr("var", "base"))
    val r = expr("at", 0, expr("var", "rgba"))
    val g = expr("at", 1, expr("var", "rgba"))
    val b = expr("at", 2, expr("var", "rgba"))
    val lum =
        expr(
            "/",
            expr(
                "+",
                expr("*", 0.2126, expr("*", r, r)),
                expr("*", 0.7152, expr("*", g, g)),
                expr("*", 0.0722, expr("*", b, b)),
            ),
            65025.0,
        )
    val s = expr("sqrt", expr("var", "lum"))
    val t = expr("/", expr("-", 0.48, s), expr("-", 1.0, s))

    fun lift(channel: JsonArray): JsonArray = expr("+", channel, expr("*", expr("-", 255.0, channel), expr("var", "t")))

    return expr(
        "let",
        "base",
        base,
        expr(
            "let",
            "rgba",
            rgba,
            expr(
                "let",
                "lum",
                lum,
                expr(
                    "case",
                    expr(">=", expr("var", "lum"), 0.2304),
                    expr("var", "base"),
                    expr(
                        "let",
                        "t",
                        t,
                        expr("rgb", lift(r), lift(g), lift(b)),
                    ),
                ),
            ),
        ),
    )
}

/** Parses compact `transit_routes.routes` JSON (`[[rel_id, ref, from, to, colour], ...]`). */
internal fun parseCorridorRoutes(raw: String?): List<CorridorTransitRoute> {
    if (raw.isNullOrBlank()) return emptyList()
    val array =
        runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return emptyList()
    return array.mapNotNull { elem ->
        val row = runCatching { elem.jsonArray }.getOrNull() ?: return@mapNotNull null
        if (row.size < 2) return@mapNotNull null
        val relId = row[0].jsonPrimitive.longOrNull ?: return@mapNotNull null
        val ref =
            row[1]
                .jsonPrimitive.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val from = row.getOrNull(2)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }?.takeIf { it.isNotBlank() }
        val to = row.getOrNull(3)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }?.takeIf { it.isNotBlank() }
        val colour =
            row
                .getOrNull(4)
                ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
        CorridorTransitRoute(relId = relId, ref = ref, from = from, to = to, colourHex = colour)
    }
}

/** Parses a `transit_routes` vector tile feature's properties into a [TappedTransitRoute]. */
internal fun parseTransitRouteFeature(properties: JsonObject?): TappedTransitRoute? {
    val props = properties ?: return null
    val relId = (props["rel_id"] as? JsonPrimitive)?.longOrNull ?: return null
    val modeRaw = (props["mode"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "train"
    val mode = transitVectorModeOf(modeRaw)
    val ref = (props["ref"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val refsRaw = (props["refs"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val refs = refsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val name = (props["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val primaryRef = ref ?: refs.firstOrNull() ?: name ?: transitModeTitle(modeRaw)
    val colourHex = (props["colour"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val from = (props["from"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val to = (props["to"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val operatorName = (props["operator"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val corridor = parseCorridorRoutes((props["routes"] as? JsonPrimitive)?.contentOrNull)
    return TappedTransitRoute(
        relId = relId,
        modeRaw = modeRaw,
        mode = mode,
        ref = primaryRef,
        refs = refs.ifEmpty { listOf(primaryRef) },
        colourHex = colourHex,
        name = name,
        from = from,
        to = to,
        operatorName = operatorName,
        corridorRoutes = corridor,
    )
}

/** Parses a `transit_stops` vector tile feature into [TransitVectorStop]. */
internal fun parseTransitStopFeature(
    properties: JsonObject?,
    point: GeoPoint,
): TransitVectorStop? {
    val props = properties ?: return null
    val osmIdNum = (props[TRANSIT_STOP_CLICK_PROPERTY] as? JsonPrimitive)?.longOrNull ?: return null
    val osmTypeNum = (props["osm_type"] as? JsonPrimitive)?.intOrNull ?: 0
    val osmType =
        when (osmTypeNum) {
            1 -> OsmType.Way
            2 -> OsmType.Relation
            else -> OsmType.Node
        }
    val name = (props["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val modeRaw = (props["mode"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "bus"
    val rank = (props["rank"] as? JsonPrimitive)?.intOrNull ?: 3
    val refs = (props["refs"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val relIdsRaw = (props["rel_ids"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val seqsRaw = (props["seqs"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val rawRelIds = relIdsRaw.split(',')
    val rawSeqs = seqsRaw.split(',')
    val routeSeqs = linkedMapOf<Long, Int>()
    for (i in rawRelIds.indices) {
        val relId = rawRelIds[i].trim().toLongOrNull() ?: continue
        val seq = rawSeqs.getOrNull(i)?.trim()?.toIntOrNull() ?: Int.MAX_VALUE
        routeSeqs[relId] = minOf(routeSeqs[relId] ?: Int.MAX_VALUE, seq)
    }
    return TransitVectorStop(
        osmId = OsmId(osmType, osmIdNum),
        name = name,
        modeRaw = modeRaw,
        mode = transitVectorModeOf(modeRaw),
        point = point,
        rank = rank,
        refs = refs,
        relIds = routeSeqs.keys.toSet(),
        routeSeqs = routeSeqs,
    )
}

/** Builds a [PlaceRef] opening the place page (with Departures) for a tapped `transit_stops` feature. */
internal fun transitStopPlaceOf(
    properties: JsonObject?,
    point: GeoPoint,
): PlaceRef? = parseTransitStopFeature(properties, point)?.toPlaceRef()

private val TRANSIT_VECTOR_HEALTH_REPORTER = Any()

/** Vector Transit availability, outage status and retry coordination extracted from `MapRoute`. */
@Stable
class TransitVectorMapState(
    val active: Boolean,
    val remoteFailed: Boolean,
    val reloadToken: Int,
    val onRetry: () -> Unit,
    val customTransitServer: Boolean = false,
    val catalogPending: Boolean = false,
)

/**
 * Tracks whether the vector Transit layer covers the current viewport, coordinates outage reporting
 * on [ServicePart.MapLayers], and awaits failure cleanup before advancing [reloadToken].
 */
@Composable
fun rememberTransitVectorMapState(
    regions: Regions?,
    phone: RegionsState?,
    catalog: CatalogState?,
    boundaries: RegionBoundaries?,
    restView: GeoBox?,
    startView: MapView?,
    servers: ServerLists,
    layerChoice: MapLayerChoice,
    health: ServiceHealth?,
    transitReloadTokenState: MutableIntState,
): TransitVectorMapState {
    val scope = rememberCoroutineScope()
    val regionNetwork = regions?.network?.collectAsStateWithLifecycle()?.value
    val transitOn = MapDetail.Transit in layerChoice.shownDetails
    val hasCustomTransitServer = servers[Service.Transit] != ServerDefaults.lists[Service.Transit]
    val restViewBox =
        restView
            ?: startView?.let { viewBox(it.lon - 0.05, it.lat - 0.05, it.lon + 0.05, it.lat + 0.05) }
    val transitVectorAvailable =
        !hasCustomTransitServer &&
            hasTransitPackForView(
                phone = phone,
                tree = catalog?.tree,
                view = restViewBox,
                online = layerChoice.usable,
                boundaries = boundaries,
            )
    val waitingForCatalog =
        layerChoice.usable &&
            catalog != null &&
            (
                !catalog.loaded ||
                    (
                        catalog.tree == null &&
                            (
                                catalog.refreshing ||
                                    (transitOn && regionNetwork != NetworkKind.None && catalog.problem == null)
                            )
                    )
            )
    val transitCatalogPending =
        regions != null &&
            !hasCustomTransitServer &&
            !transitVectorAvailable &&
            (phone?.loaded == false || waitingForCatalog)
    val transitRetryToken =
        regions
            ?.mapFiles
            ?.transitRetryToken
            ?.collectAsStateWithLifecycle()
            ?.value ?: 0
    var appliedRetryToken by remember { mutableIntStateOf(transitRetryToken) }
    LaunchedEffect(regions, transitOn, hasCustomTransitServer, layerChoice.usable, regionNetwork) {
        if (!layerChoice.usable) {
            regions?.mapFiles?.clearTransitFailures()
        } else if (transitOn && !hasCustomTransitServer) {
            regions?.ensureCatalogForTransit()
        }
    }
    LaunchedEffect(regions, transitRetryToken, transitOn, hasCustomTransitServer, layerChoice.usable) {
        if (transitRetryToken == 0) {
            appliedRetryToken = 0
            return@LaunchedEffect
        }
        if (layerChoice.usable) {
            regions?.mapFiles?.clearTransitFailures()
            if (transitOn && !hasCustomTransitServer) regions?.ensureCatalogForTransit()
            appliedRetryToken = transitRetryToken
        }
    }
    val transitRemoteFailed =
        regions
            ?.mapFiles
            ?.transitRemoteFailed
            ?.collectAsStateWithLifecycle()
            ?.value == true
    val transitRemoteOutage = transitVectorAvailable && transitOn && transitRemoteFailed && layerChoice.usable
    LaunchedEffect(health, transitRemoteOutage) {
        val target = health ?: return@LaunchedEffect
        if (transitRemoteOutage) {
            target.failed(ServicePart.MapLayers, reporter = TRANSIT_VECTOR_HEALTH_REPORTER)
        } else {
            target.recovered(ServicePart.MapLayers, reporter = TRANSIT_VECTOR_HEALTH_REPORTER)
        }
    }
    DisposableEffect(health) {
        onDispose {
            health?.recovered(ServicePart.MapLayers, reporter = TRANSIT_VECTOR_HEALTH_REPORTER)
        }
    }
    val transitInstalledKey =
        phone
            ?.installed
            ?.mapNotNull { it.file(RegionFileKind.Transit)?.sha256 }
            .orEmpty()
    val effectiveTransitReloadToken =
        remember(transitReloadTokenState.intValue, appliedRetryToken, transitInstalledKey, layerChoice.usable) {
            (transitReloadTokenState.intValue + appliedRetryToken) * 31 +
                transitInstalledKey.hashCode() +
                if (layerChoice.usable) 1 else 0
        }
    return TransitVectorMapState(
        active = transitVectorAvailable,
        remoteFailed = transitRemoteFailed && layerChoice.usable,
        reloadToken = effectiveTransitReloadToken,
        onRetry = {
            scope.launch {
                regions?.mapFiles?.clearTransitFailures()
                if (transitOn && !hasCustomTransitServer && layerChoice.usable) {
                    regions?.ensureCatalogForTransit()
                }
                transitReloadTokenState.intValue++
            }
        },
        customTransitServer = hasCustomTransitServer,
        catalogPending = transitCatalogPending,
    )
}

internal class TransitLayerStyle(
    val darkOrSatellite: Boolean,
    val casingColor: Color,
    val lineColor: Expression<ColorValue>,
    val busFilter: Expression<BooleanValue>,
    val ferryFilter: Expression<BooleanValue>,
    val railFilter: Expression<BooleanValue>,
    val refLabelFilter: Expression<BooleanValue>,
    val refLabelTextField: Expression<FormattedValue>,
    val refLabelSortKey: Expression<NumberValue<Number>>,
    val hasFont: Boolean,
    val fontStack: List<String>,
    val stationPainter: androidx.compose.ui.graphics.painter.Painter,
    val ferryPainter: androidx.compose.ui.graphics.painter.Painter,
    val tramPainter: androidx.compose.ui.graphics.painter.Painter,
    val busDotPainter: androidx.compose.ui.graphics.painter.Painter,
    val stopNameColor: Color,
    val stopHaloColor: Color,
    val stopHaloWidth: androidx.compose.ui.unit.Dp,
    val stationTextField: Expression<FormattedValue>,
    val tramTextField: Expression<FormattedValue>,
    val busTextField: Expression<FormattedValue>,
)

@Composable
internal fun rememberTransitLayerStyle(
    font: List<String>?,
    dark: Boolean,
    satellite: Boolean,
): TransitLayerStyle {
    val darkOrSatellite = dark || satellite
    val casingColor = if (darkOrSatellite) MapColors.TransitCasingDark else MapColors.TransitCasingLight
    val lineColor = remember(darkOrSatellite) { expressionOf<ColorValue>(transitLineColorExpr(darkOrSatellite)) }
    val busFilter =
        remember {
            expressionOf<BooleanValue>(
                expr("match", expr("get", "mode"), JsonArray(listOf("bus", "trolleybus").map(::JsonPrimitive)), true, false),
            )
        }
    val ferryFilter =
        remember {
            expressionOf<BooleanValue>(expr("==", expr("get", "mode"), "ferry"))
        }
    val railFilter =
        remember {
            expressionOf<BooleanValue>(
                expr(
                    "!",
                    expr("match", expr("get", "mode"), JsonArray(listOf("bus", "trolleybus", "ferry").map(::JsonPrimitive)), true, false),
                ),
            )
        }
    val refLabelFilter =
        remember {
            expressionOf<BooleanValue>(
                expr(
                    "case",
                    expr("==", expr("get", "mode"), "ferry"),
                    expr("all", expr("has", "name"), expr("!=", expr("get", "name"), "")),
                    expr("has", "ref"),
                ),
            )
        }
    val refLabelText =
        remember {
            expressionOf<StringValue>(
                expr(
                    "case",
                    expr("==", expr("get", "mode"), "ferry"),
                    expr("coalesce", expr("get", "name"), ""),
                    expr("coalesce", expr("get", "ref"), ""),
                ),
            )
        }
    val stationPainter =
        rememberVectorPainter(
            remember {
                circleGlyphBadge("TransitStation", MapColors.TransitLayer, Color.White, TRAIN_GLYPH, size = StationBadgeSize.width)
            },
        )
    val ferryPainter =
        rememberVectorPainter(
            remember {
                circleGlyphBadge(
                    "TransitFerryStop",
                    MapColors.TransitFerry,
                    Color.White,
                    FERRY_GLYPH,
                    size = StationBadgeSize.width,
                    glyphScale = 0.64f,
                )
            },
        )
    val tramPainter =
        rememberVectorPainter(
            remember {
                circleGlyphBadge("TransitTramStop", MapColors.TransitSubway, Color.White, TRAM_GLYPH, size = TramBadgeSize.width)
            },
        )
    val busDotPainter = rememberVectorPainter(remember { busStopDotIcon() })
    val stopNameColor =
        when {
            satellite -> MapColors.SatelliteLabel
            dark -> MapColors.StationNameDark
            else -> MapColors.StationNameLight
        }
    val stopHaloColor =
        when {
            satellite -> MapColors.SatelliteLabelHalo
            dark -> MapColors.PoiNameHaloDark
            else -> MapColors.NameHaloLight
        }
    val stopHaloWidth = if (satellite) 1.5.dp else 1.dp
    val fontStack = font ?: listOf("Noto Sans Regular")
    val hasFont = font != null
    val refLabelTextField =
        remember(hasFont) {
            format(span(if (hasFont) refLabelText else const("")))
        }
    val refLabelSortKey = remember { expressionOf<NumberValue<Number>>(refLabelSortKeyExpr()) }
    val stationTextField = remember(hasFont) { stopNameTextField(STATION_NAME_MIN_ZOOM, hasFont) }
    val tramTextField = remember(hasFont) { stopNameTextField(TRAM_NAME_MIN_ZOOM, hasFont) }
    val busTextField = remember(hasFont) { stopNameTextField(BUS_NAME_MIN_ZOOM, hasFont) }
    return TransitLayerStyle(
        darkOrSatellite = darkOrSatellite,
        casingColor = casingColor,
        lineColor = lineColor,
        busFilter = busFilter,
        ferryFilter = ferryFilter,
        railFilter = railFilter,
        refLabelFilter = refLabelFilter,
        refLabelTextField = refLabelTextField,
        refLabelSortKey = refLabelSortKey,
        hasFont = hasFont,
        fontStack = fontStack,
        stationPainter = stationPainter,
        ferryPainter = ferryPainter,
        tramPainter = tramPainter,
        busDotPainter = busDotPainter,
        stopNameColor = stopNameColor,
        stopHaloColor = stopHaloColor,
        stopHaloWidth = stopHaloWidth,
        stationTextField = stationTextField,
        tramTextField = tramTextField,
        busTextField = busTextField,
    )
}

/**
 * Draws the passenger Transit vector layer from `<region>.transit.pmtiles` (`transit_routes` lines,
 * upright `ref` labels, and tappable `transit_stops` badges) plus the selected route highlight.
 */
@Composable
fun TransitVectorMapLayers(
    transitReloadToken: Int = 0,
    overlayAnchor: String?,
    stopsAnchor: String?,
    font: List<String>?,
    dark: Boolean,
    satellite: Boolean,
    selectedRoute: TappedTransitRoute? = null,
    routeDetails: TransitVectorRouteDetails? = null,
    focusedStop: GeoPoint? = null,
    onSelectStop: (TransitVectorStop) -> Boolean = { false },
) {
    val style = rememberTransitLayerStyle(font = font, dark = dark, satellite = satellite)

    key(transitReloadToken) {
        val source =
            rememberVectorTileSource(listOf(TRANSIT_TILE_URL_TEMPLATE)) {
                // VectorTileSource uses integer minZoom 6 (packs hold z6..z14), matched by transitStatus
                // and observeRenderedLayerDrawn(..., wholeMinZoom = true).
                minZoom = RegionMapFiles.TRANSIT_MIN_ZOOM
                maxZoom = RegionMapFiles.TRANSIT_MAX_ZOOM
            }
        TransitCorridorAndStopLayers(
            ids = TRANSIT_VECTOR_IDS,
            routesSource = source,
            stopsSource = source,
            routesSourceLayer = TRANSIT_ROUTES_SOURCE_LAYER,
            stopsSourceLayer = TRANSIT_STOPS_SOURCE_LAYER,
            overlayAnchor = overlayAnchor,
            stopsAnchor = stopsAnchor,
            style = style,
            railMinZoom = layerMinZoom(6),
            ferryMinZoom = layerMinZoom(6),
            busMinZoom = layerMinZoom(13),
            refLabelsMinZoom = layerMinZoom(12),
            stops1MinZoom = layerMinZoom(10),
            stops2MinZoom = layerMinZoom(12),
            stops3MinZoom = layerMinZoom(13),
            onSelectStop = onSelectStop,
        )
    }

    TransitSelectedRouteLayers(
        ids = TRANSIT_VECTOR_IDS,
        style = style,
        selectedRoute = selectedRoute,
        routeDetails = routeDetails,
        focusedStop = focusedStop,
        onSelectStop = onSelectStop,
    )
}

@Composable
internal fun TransitCorridorAndStopLayers(
    ids: TransitLayerIds,
    routesSource: Source,
    stopsSource: Source,
    routesSourceLayer: String = "",
    stopsSourceLayer: String = "",
    overlayAnchor: String?,
    stopsAnchor: String?,
    style: TransitLayerStyle,
    railMinZoom: Float,
    ferryMinZoom: Float,
    busMinZoom: Float,
    refLabelsMinZoom: Float,
    stops1MinZoom: Float,
    stops2MinZoom: Float,
    stops3MinZoom: Float,
    onSelectStop: (TransitVectorStop) -> Boolean,
) {
    TransitAnchor(overlayAnchor) {
        // Buses and trolleybuses (thinner).
        TransitLine(
            id = ids.busCasing,
            source = routesSource,
            sourceLayer = routesSourceLayer,
            minZoom = busMinZoom,
            filter = style.busFilter,
            color = const(style.casingColor),
            opacity = const(0.85f),
            width = interpolate(linear(), zoom(), 13 to const(3.dp), 16 to const(5.dp)),
        )
        TransitLine(
            id = ids.bus,
            source = routesSource,
            sourceLayer = routesSourceLayer,
            minZoom = busMinZoom,
            filter = style.busFilter,
            color = style.lineColor,
            opacity = const(0.88f),
            width = interpolate(linear(), zoom(), 13 to const(1.75.dp), 16 to const(3.25.dp)),
        )
        // Ferries (dashed).
        TransitLine(
            id = ids.ferryCasing,
            source = routesSource,
            sourceLayer = routesSourceLayer,
            minZoom = ferryMinZoom,
            filter = style.ferryFilter,
            color = const(style.casingColor),
            opacity = const(0.8f),
            width = interpolate(linear(), zoom(), 6 to const(2.dp), 12 to const(3.5.dp), 15 to const(4.5.dp)),
        )
        TransitLine(
            id = ids.ferry,
            source = routesSource,
            sourceLayer = routesSourceLayer,
            minZoom = ferryMinZoom,
            filter = style.ferryFilter,
            color = style.lineColor,
            dasharray = const(listOf(2f, 2f)),
            width = interpolate(linear(), zoom(), 6 to const(1.25.dp), 12 to const(2.dp), 15 to const(3.dp)),
        )
        // Trains, subways, light rail, monorails and trams.
        TransitLine(
            id = ids.casing,
            source = routesSource,
            sourceLayer = routesSourceLayer,
            minZoom = railMinZoom,
            filter = style.railFilter,
            color = const(style.casingColor),
            opacity = const(0.9f),
            width = interpolate(linear(), zoom(), 6 to const(2.5.dp), 10 to const(3.5.dp), 13 to const(5.dp), 16 to const(7.dp)),
        )
        TransitLine(
            id = ids.lines,
            source = routesSource,
            sourceLayer = routesSourceLayer,
            minZoom = railMinZoom,
            filter = style.railFilter,
            color = style.lineColor,
            width = interpolate(linear(), zoom(), 6 to const(1.5.dp), 10 to const(2.25.dp), 13 to const(3.25.dp), 16 to const(5.dp)),
        )
        // Upright line numbers along corridors (never rotated upside down when turning the map);
        // ferry lines show their name (if any) instead of timetable numbers.
        TransitRefSymbol(
            id = ids.refLabels,
            source = routesSource,
            sourceLayer = routesSourceLayer,
            minZoom = refLabelsMinZoom,
            filter = style.refLabelFilter,
            sortKey = style.refLabelSortKey,
            textField = style.refLabelTextField,
            textFont = const(style.fontStack),
            textColor = const(if (style.darkOrSatellite) Color.White else MapColors.TransitBadgeDarkText),
            textHaloColor = const(if (style.darkOrSatellite) MapColors.SatelliteLabelHalo else MapColors.NameHaloLight),
        )
    }

    // Stop layers: under base street names when known, else under overlayAnchor so stops remain clear and tappable.
    TransitAnchor(stopsAnchor ?: overlayAnchor) {
        val stopClick: ClickEvent.(List<Feature<Geometry, JsonObject?>>) -> ClickResult = { clicked ->
            val hit =
                clicked.firstNotNullOfOrNull { feat ->
                    val pt =
                        (feat.geometry as? Point)?.coordinates?.let { GeoPoint(it.latitude, it.longitude) }
                            ?: return@firstNotNullOfOrNull null
                    parseTransitStopFeature(feat.properties, pt)
                }
            if (hit != null && onSelectStop(hit)) {
                ClickResult.Consume
            } else {
                ClickResult.Pass
            }
        }
        val notFerry = feature["mode"].asString(const("")) neq const("ferry")
        TransitStopSymbol(
            id = ids.stops3,
            source = stopsSource,
            sourceLayer = stopsSourceLayer,
            minZoom = stops3MinZoom,
            filter = (feature["rank"].asNumber() eq const(3)) and notFerry,
            iconImage = image(style.busDotPainter, BusDotSize),
            textField = style.busTextField,
            textFont = const(style.fontStack),
            textSize = const(11.sp),
            textColor = const(style.stopNameColor),
            textHaloColor = const(style.stopHaloColor),
            textHaloWidth = const(style.stopHaloWidth),
            textAnchor = const(SymbolAnchor.Top),
            textOffset = textOffset(0.em, 0.65.em),
            onClick = stopClick,
        )
        TransitStopSymbol(
            id = ids.stops2,
            source = stopsSource,
            sourceLayer = stopsSourceLayer,
            minZoom = stops2MinZoom,
            filter = (feature["rank"].asNumber() eq const(2)) and notFerry,
            iconImage = image(style.tramPainter, TramBadgeSize),
            textField = style.tramTextField,
            textFont = const(style.fontStack),
            textSize = const(11.sp),
            textColor = const(style.stopNameColor),
            textHaloColor = const(style.stopHaloColor),
            textHaloWidth = const(style.stopHaloWidth),
            textAnchor = const(SymbolAnchor.Top),
            textOffset = textOffset(0.em, 0.75.em),
            onClick = stopClick,
        )
        TransitStopSymbol(
            id = ids.stopsFerry,
            source = stopsSource,
            sourceLayer = stopsSourceLayer,
            minZoom = stops1MinZoom,
            filter = feature["mode"].asString(const("")) eq const("ferry"),
            iconImage = image(style.ferryPainter, StationBadgeSize),
            textField = style.stationTextField,
            textFont = const(style.fontStack),
            textSize = const(12.sp),
            textColor = const(style.stopNameColor),
            textHaloColor = const(style.stopHaloColor),
            textHaloWidth = const(style.stopHaloWidth),
            textAnchor = const(SymbolAnchor.Left),
            textOffset = textOffset(0.9.em, 0.em),
            onClick = stopClick,
        )
        TransitStopSymbol(
            id = ids.stops1,
            source = stopsSource,
            sourceLayer = stopsSourceLayer,
            minZoom = stops1MinZoom,
            filter = (feature["rank"].asNumber() eq const(1)) and notFerry,
            iconImage = image(style.stationPainter, StationBadgeSize),
            textField = style.stationTextField,
            textFont = const(style.fontStack),
            textSize = const(12.sp),
            textColor = const(style.stopNameColor),
            textHaloColor = const(style.stopHaloColor),
            textHaloWidth = const(style.stopHaloWidth),
            textAnchor = const(SymbolAnchor.Left),
            textOffset = textOffset(0.9.em, 0.em),
            onClick = stopClick,
        )
    }
}

@Composable
private fun TransitLine(
    id: String,
    source: Source,
    sourceLayer: String,
    minZoom: Float,
    filter: Expression<BooleanValue>,
    color: Expression<ColorValue>,
    opacity: Expression<org.maplibre.compose.expressions.value.FloatValue> = const(1f),
    width: Expression<org.maplibre.compose.expressions.value.DpValue>,
    dasharray: Expression<org.maplibre.compose.expressions.value.VectorValue<Number>>? = null,
) {
    when {
        source is VectorSource && dasharray != null -> {
            LineLayer(
                id = id,
                source = source,
                sourceLayer = sourceLayer,
                minZoom = minZoom,
                filter = filter,
                color = color,
                opacity = opacity,
                dasharray = dasharray,
                width = width,
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
        }

        source is VectorSource -> {
            LineLayer(
                id = id,
                source = source,
                sourceLayer = sourceLayer,
                minZoom = minZoom,
                filter = filter,
                color = color,
                opacity = opacity,
                width = width,
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
        }

        source is GeoJsonSource && dasharray != null -> {
            LineLayer(
                id = id,
                source = source,
                minZoom = minZoom,
                filter = filter,
                color = color,
                opacity = opacity,
                dasharray = dasharray,
                width = width,
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
        }

        source is GeoJsonSource -> {
            LineLayer(
                id = id,
                source = source,
                minZoom = minZoom,
                filter = filter,
                color = color,
                opacity = opacity,
                width = width,
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
        }
    }
}

@Composable
private fun TransitRefSymbol(
    id: String,
    source: Source,
    sourceLayer: String,
    minZoom: Float,
    filter: Expression<BooleanValue>,
    sortKey: Expression<NumberValue<Number>>,
    textField: Expression<FormattedValue>,
    textFont: Expression<org.maplibre.compose.expressions.value.ListValue<StringValue>>,
    textColor: Expression<ColorValue>,
    textHaloColor: Expression<ColorValue>,
) {
    val size = interpolate(linear(), zoom(), 12 to const(10.sp), 15 to const(12.sp))
    when (source) {
        is VectorSource -> {
            SymbolLayer(
                id = id,
                source = source,
                sourceLayer = sourceLayer,
                minZoom = minZoom,
                filter = filter,
                sortKey = sortKey,
                textField = textField,
                textFont = textFont,
                textSize = size,
                textRotationAlignment = const(TextRotationAlignment.Viewport),
                placement = const(SymbolPlacement.Line),
                spacing = const(220.dp),
                textColor = textColor,
                textHaloColor = textHaloColor,
                textHaloWidth = const(2.dp),
                textAllowOverlap = const(false),
                textIgnorePlacement = const(false),
            )
        }

        is GeoJsonSource -> {
            SymbolLayer(
                id = id,
                source = source,
                minZoom = minZoom,
                filter = filter,
                sortKey = sortKey,
                textField = textField,
                textFont = textFont,
                textSize = size,
                textRotationAlignment = const(TextRotationAlignment.Viewport),
                placement = const(SymbolPlacement.Line),
                spacing = const(220.dp),
                textColor = textColor,
                textHaloColor = textHaloColor,
                textHaloWidth = const(2.dp),
                textAllowOverlap = const(false),
                textIgnorePlacement = const(false),
            )
        }

        else -> {}
    }
}

@Composable
private fun TransitStopSymbol(
    id: String,
    source: Source,
    sourceLayer: String,
    minZoom: Float,
    filter: Expression<BooleanValue>,
    iconImage: Expression<org.maplibre.compose.expressions.value.ImageValue>,
    textField: Expression<FormattedValue>,
    textFont: Expression<org.maplibre.compose.expressions.value.ListValue<StringValue>>,
    textSize: Expression<org.maplibre.compose.expressions.value.TextUnitValue>,
    textColor: Expression<ColorValue>,
    textHaloColor: Expression<ColorValue>,
    textHaloWidth: Expression<org.maplibre.compose.expressions.value.DpValue>,
    textAnchor: Expression<SymbolAnchor>,
    textOffset: Expression<org.maplibre.compose.expressions.value.OffsetValue<androidx.compose.ui.unit.TextUnit>>,
    onClick: ClickEvent.(List<Feature<Geometry, JsonObject?>>) -> ClickResult,
) {
    val sortKey = feature["rank"].asNumber()
    when (source) {
        is VectorSource -> {
            SymbolLayer(
                id = id,
                source = source,
                sourceLayer = sourceLayer,
                minZoom = minZoom,
                filter = filter,
                iconImage = iconImage,
                sortKey = sortKey,
                iconAllowOverlap = const(false),
                iconIgnorePlacement = const(false),
                textField = textField,
                textFont = textFont,
                textSize = textSize,
                textMaxWidth = const(9.em),
                textColor = textColor,
                textHaloColor = textHaloColor,
                textHaloWidth = textHaloWidth,
                textHaloBlur = const(0.5.dp),
                textAnchor = textAnchor,
                textOffset = textOffset,
                textOptional = const(true),
                textAllowOverlap = const(false),
                textIgnorePlacement = const(false),
                onClick = onClick,
            )
        }

        is GeoJsonSource -> {
            SymbolLayer(
                id = id,
                source = source,
                minZoom = minZoom,
                filter = filter,
                iconImage = iconImage,
                sortKey = sortKey,
                iconAllowOverlap = const(false),
                iconIgnorePlacement = const(false),
                textField = textField,
                textFont = textFont,
                textSize = textSize,
                textMaxWidth = const(9.em),
                textColor = textColor,
                textHaloColor = textHaloColor,
                textHaloWidth = textHaloWidth,
                textHaloBlur = const(0.5.dp),
                textAnchor = textAnchor,
                textOffset = textOffset,
                textOptional = const(true),
                textAllowOverlap = const(false),
                textIgnorePlacement = const(false),
                onClick = onClick,
            )
        }

        else -> {}
    }
}

@Composable
internal fun TransitSelectedRouteLayers(
    ids: TransitLayerIds,
    style: TransitLayerStyle,
    selectedRoute: TappedTransitRoute?,
    routeDetails: TransitVectorRouteDetails?,
    focusedStop: GeoPoint?,
    onSelectStop: (TransitVectorStop) -> Boolean,
) {
    // Highlight the tapped route's segments and stops over the transit layer (reusing TransitRouteLine styling).
    if (selectedRoute != null && routeDetails != null && routeDetails.segments.isNotEmpty()) {
        val segFeatures =
            remember(routeDetails.segments) {
                FeatureCollection(
                    routeDetails.segments.map { seg ->
                        Feature(
                            geometry = LineString(seg.map { Position(longitude = it.lon, latitude = it.lat) }),
                            properties = JsonObject(emptyMap()),
                        )
                    },
                )
            }
        val segSource = rememberGeoJsonSource(GeoJsonData.Features(segFeatures))
        val activeColor = transitVectorColor(selectedRoute.mode, selectedRoute.colourHex, dark = style.darkOrSatellite)
        LineLayer(
            id = ids.selectedCasing,
            source = segSource,
            color = const(style.casingColor),
            width = const(9.dp),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
        )
        LineLayer(
            id = ids.selectedLine,
            source = segSource,
            color = const(activeColor),
            width = const(6.dp),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
        )
        if (routeDetails.stops.isNotEmpty()) {
            val stopFeatures =
                remember(routeDetails.stops) {
                    FeatureCollection(
                        routeDetails.stops.mapIndexed { idx, stop ->
                            Feature(
                                geometry = Point(Position(longitude = stop.point.lon, latitude = stop.point.lat)),
                                properties = JsonObject(mapOf("stopIdx" to JsonPrimitive(idx))),
                            )
                        },
                    )
                }
            val stopSource = rememberGeoJsonSource(GeoJsonData.Features(stopFeatures))
            CircleLayer(
                id = ids.selectedStops,
                source = stopSource,
                radius = const(5.dp),
                color = const(Color.White),
                strokeColor = const(MapColors.TransitStopStroke),
                strokeWidth = const(2.5.dp),
                onClick = { clicked ->
                    val idx = clicked.firstNotNullOfOrNull { (it.properties?.get("stopIdx") as? JsonPrimitive)?.intOrNull }
                    val stop = idx?.let(routeDetails.stops::getOrNull)
                    if (stop != null && onSelectStop(stop)) {
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
        if (focusedStop != null) {
            val focusedFeatures = remember(focusedStop) { transitFocusedStopFeature(focusedStop) }
            val focusedSource = rememberGeoJsonSource(GeoJsonData.Features(focusedFeatures))
            CircleLayer(
                id = ids.focusedStop,
                source = focusedSource,
                radius = const(9.dp),
                color = const(Color.White),
                strokeColor = const(MapColors.TransitLayer),
                strokeWidth = const(4.dp),
            )
        }
    }
}

@Composable
private fun TransitAnchor(
    anchor: String?,
    content: @Composable () -> Unit,
) {
    key(anchor) {
        if (anchor != null) Anchor.Below(anchor) { content() } else content()
    }
}

internal fun isNightBusRef(ref: String?): Boolean {
    val trimmed = ref?.trim() ?: return false
    if (trimmed.length < 2) return false
    if (trimmed[0] != 'N' && trimmed[0] != 'n') return false
    return trimmed
        .substring(1)
        .trimStart()
        .firstOrNull()
        ?.isDigit() == true
}

/**
 * Orders corridor line labels so rail, subway, light rail, ferry and tram lines win placement over
 * buses on shared corridors, and day buses place before night buses (`N` + digit).
 */
internal fun refLabelSortKeyExpr(): JsonArray {
    val ref = expr("coalesce", expr("to-string", expr("get", "ref")), "")
    val upRef = expr("upcase", ref)
    val isNightBus =
        expr(
            "all",
            expr(">=", expr("length", upRef), 2),
            expr("==", expr("slice", upRef, 0, 1), "N"),
            expr(
                "any",
                expr("in", expr("slice", upRef, 1, 2), "0123456789"),
                expr(
                    "all",
                    expr(">=", expr("length", upRef), 3),
                    expr("==", expr("slice", upRef, 1, 2), " "),
                    expr("in", expr("slice", upRef, 2, 3), "0123456789"),
                ),
            ),
        )
    return expr(
        "match",
        expr("get", "mode"),
        "train",
        0,
        "rail",
        0,
        "subway",
        1,
        "light_rail",
        2,
        "monorail",
        2,
        "ferry",
        3,
        "tram",
        4,
        "trolleybus",
        expr("case", isNightBus, 6, 5),
        "bus",
        expr("case", isNightBus, 6, 5),
        7,
    )
}

internal fun stopNameTextFieldExpr(minLabelZoom: Int): JsonArray =
    expr(
        "step",
        expr("zoom"),
        "",
        minLabelZoom,
        expr("coalesce", expr("get", "name"), ""),
    )

internal fun stopNameTextField(
    minLabelZoom: Int,
    hasFont: Boolean,
): Expression<FormattedValue> =
    if (!hasFont) {
        format(span(const("")))
    } else {
        expressionOf(stopNameTextFieldExpr(minLabelZoom))
    }

/** Returns the tapped transit stop place under [offset], opening directly as the file's OSM element. */
internal suspend fun MapState.transitStopAt(offset: DpOffset): PlaceRef? {
    val area = DpRect(offset.x - STOP_TAP_SLOP, offset.y - STOP_TAP_SLOP, offset.x + STOP_TAP_SLOP, offset.y + STOP_TAP_SLOP)
    val stopLayers =
        setOf(
            TRANSIT_VECTOR_IDS.stops1,
            TRANSIT_VECTOR_IDS.stopsFerry,
            TRANSIT_VECTOR_IDS.stops2,
            TRANSIT_VECTOR_IDS.stops3,
            TRANSIT_OVERPASS_IDS.stops1,
            TRANSIT_OVERPASS_IDS.stopsFerry,
            TRANSIT_OVERPASS_IDS.stops2,
            TRANSIT_OVERPASS_IDS.stops3,
        ).filter { id -> style.layers.any { it.id == id } }
            .toSet()
    if (stopLayers.isEmpty()) return null
    val features =
        try {
            queryRenderedFeatures(area, stopLayers)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
    return features.firstNotNullOfOrNull { feat ->
        val pt = (feat.geometry as? Point)?.coordinates?.let { GeoPoint(it.latitude, it.longitude) } ?: return@firstNotNullOfOrNull null
        transitStopPlaceOf(feat.properties, pt)
    }
}

/** Returns the tapped transit line under [offset], if any. */
internal suspend fun MapState.transitRouteAt(offset: DpOffset): TappedTransitRoute? {
    val area = DpRect(offset.x - ROUTE_TAP_SLOP, offset.y - ROUTE_TAP_SLOP, offset.x + ROUTE_TAP_SLOP, offset.y + ROUTE_TAP_SLOP)
    val lineLayers =
        setOf(
            TRANSIT_VECTOR_IDS.lines,
            TRANSIT_VECTOR_IDS.bus,
            TRANSIT_VECTOR_IDS.ferry,
            TRANSIT_VECTOR_IDS.refLabels,
            TRANSIT_OVERPASS_IDS.lines,
            TRANSIT_OVERPASS_IDS.bus,
            TRANSIT_OVERPASS_IDS.ferry,
            TRANSIT_OVERPASS_IDS.refLabels,
        ).filter { id -> style.layers.any { it.id == id } }
            .toSet()
    if (lineLayers.isEmpty()) return null
    val features =
        try {
            queryRenderedFeatures(area, lineLayers)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
    return features.firstNotNullOfOrNull { feat -> parseTransitRouteFeature(feat.properties) }
}

/** Reads loaded vector tile segments and stops belonging to [route] (`relId`), chaining off the main thread. */
internal suspend fun MapState.loadTransitRouteDetails(
    route: TappedTransitRoute,
    workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
): TransitVectorRouteDetails {
    val sourceId = style.layers.firstOrNull { it.id == TRANSIT_VECTOR_LINES_ID }?.source
    val handle =
        sourceId?.let { style.sources[it] as? VectorTileSourceHandle } ?: return TransitVectorRouteDetails(emptyList(), emptyList())
    val routeFeatures =
        try {
            handle.querySourceFeatures(setOf(TRANSIT_ROUTES_SOURCE_LAYER))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    val stopFeatures =
        try {
            handle.querySourceFeatures(setOf(TRANSIT_STOPS_SOURCE_LAYER))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    return withContext(workerDispatcher) {
        computeTransitRouteDetails(route, routeFeatures, stopFeatures)
    }
}

internal fun computeTransitRouteDetails(
    route: TappedTransitRoute,
    routeFeatures: List<Feature<Geometry, JsonObject?>>,
    stopFeatures: List<Feature<Geometry, JsonObject?>>,
): TransitVectorRouteDetails {
    val relToken = route.relId.toString()
    val segments = mutableListOf<List<GeoPoint>>()
    var resolvedOperator: String? = null
    for (feat in routeFeatures) {
        val props = feat.properties ?: continue
        val featRelId = (props["rel_id"] as? JsonPrimitive)?.longOrNull
        if (featRelId == route.relId && resolvedOperator == null) {
            resolvedOperator = (props["operator"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
        val matches =
            featRelId == route.relId ||
                (props["routes"] as? JsonPrimitive)
                    ?.contentOrNull
                    ?.takeIf { relToken in it }
                    ?.let { raw -> parseCorridorRoutes(raw).any { it.relId == route.relId } } == true
        if (!matches) continue
        when (val geom = feat.geometry) {
            is LineString -> {
                val pts = geom.coordinates.map { GeoPoint(it.latitude, it.longitude) }
                if (pts.size >= 2) segments += pts
            }

            is MultiLineString -> {
                for (line in geom.coordinates) {
                    val pts = line.map { GeoPoint(it.latitude, it.longitude) }
                    if (pts.size >= 2) segments += pts
                }
            }

            else -> {}
        }
    }
    val stops =
        stopFeatures
            .mapNotNull { feat ->
                val props = feat.properties ?: return@mapNotNull null
                val relIdsRaw = (props["rel_ids"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                if (relToken !in relIdsRaw) return@mapNotNull null
                val pt = (feat.geometry as? Point)?.coordinates?.let { GeoPoint(it.latitude, it.longitude) } ?: return@mapNotNull null
                val stop = parseTransitStopFeature(props, pt) ?: return@mapNotNull null
                stop.takeIf { route.relId in it.relIds }
            }.distinctBy { it.osmId }
            .sortedWith(
                compareBy<TransitVectorStop> { it.routeSeqs[route.relId] ?: Int.MAX_VALUE }
                    .thenBy { it.osmId.type.ordinal }
                    .thenBy { it.osmId.id },
            )
    return TransitVectorRouteDetails(
        segments = segments,
        stops = stops,
        operatorName = resolvedOperator,
    )
}
