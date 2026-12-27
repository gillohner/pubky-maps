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
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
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
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.format
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.span
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.ColorValue
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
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
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.TRAIN_GLYPH
import to.pubky.maps.ui.TRAM_GLYPH
import kotlin.math.PI
import kotlin.math.cos

const val TRANSIT_VECTOR_PREFIX = "transit-vector-"
const val TRANSIT_VECTOR_BUS_CASING_ID = "${TRANSIT_VECTOR_PREFIX}bus-casing"
const val TRANSIT_VECTOR_BUS_ID = "${TRANSIT_VECTOR_PREFIX}bus"
const val TRANSIT_VECTOR_FERRY_CASING_ID = "${TRANSIT_VECTOR_PREFIX}ferry-casing"
const val TRANSIT_VECTOR_FERRY_ID = "${TRANSIT_VECTOR_PREFIX}ferry"
const val TRANSIT_VECTOR_CASING_ID = "${TRANSIT_VECTOR_PREFIX}casing"
const val TRANSIT_VECTOR_LINES_ID = "${TRANSIT_VECTOR_PREFIX}lines"
const val TRANSIT_VECTOR_REF_LABELS_ID = "${TRANSIT_VECTOR_PREFIX}ref-labels"
const val TRANSIT_VECTOR_STOPS_1_ID = "${TRANSIT_VECTOR_PREFIX}stops-1"
const val TRANSIT_VECTOR_STOPS_2_ID = "${TRANSIT_VECTOR_PREFIX}stops-2"
const val TRANSIT_VECTOR_STOPS_3_ID = "${TRANSIT_VECTOR_PREFIX}stops-3"
const val TRANSIT_VECTOR_SELECTED_CASING_ID = "${TRANSIT_VECTOR_PREFIX}selected-casing"
const val TRANSIT_VECTOR_SELECTED_LINE_ID = "${TRANSIT_VECTOR_PREFIX}selected-line"
const val TRANSIT_VECTOR_SELECTED_STOPS_ID = "${TRANSIT_VECTOR_PREFIX}selected-stops"
const val TRANSIT_VECTOR_FOCUSED_STOP_ID = "${TRANSIT_VECTOR_PREFIX}focused-stop"

internal const val TRANSIT_ROUTES_SOURCE_LAYER = "transit_routes"
internal const val TRANSIT_STOPS_SOURCE_LAYER = "transit_stops"
internal const val TRANSIT_TILE_URL_TEMPLATE = "${REGIONS_ORIGIN}transit/{z}/{x}/{y}"

private val StationBadgeSize = DpSize(18.dp, 18.dp)
private val TramBadgeSize = DpSize(14.dp, 14.dp)
private val STOP_TAP_SLOP = 12.dp
private val ROUTE_TAP_SLOP = 16.dp
private val TRANSIT_STOP_CLICK_PROPERTY = "osm_id"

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

/** Loaded line segments and ordered stops for a [TappedTransitRoute]. */
data class TransitVectorRouteDetails(
    val segments: List<List<GeoPoint>>,
    val stops: List<TransitVectorStop>,
    val operatorName: String? = null,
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
    val osmType = if (osmTypeNum == 1) OsmType.Way else OsmType.Node
    val name = (props["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val modeRaw = (props["mode"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "bus"
    val rank = (props["rank"] as? JsonPrimitive)?.intOrNull ?: 3
    val refs = (props["refs"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val relIdsRaw = (props["rel_ids"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val relIds = relIdsRaw.split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()
    return TransitVectorStop(
        osmId = OsmId(osmType, osmIdNum),
        name = name,
        modeRaw = modeRaw,
        mode = transitVectorModeOf(modeRaw),
        point = point,
        rank = rank,
        refs = refs,
        relIds = relIds,
    )
}

/** Builds a [PlaceRef] opening the place page (with Departures) for a tapped `transit_stops` feature. */
internal fun transitStopPlaceOf(
    properties: JsonObject?,
    point: GeoPoint,
): PlaceRef? = parseTransitStopFeature(properties, point)?.toPlaceRef()

/**
 * Orders [stops] along the line [segments] of a tapped route by projecting each stop onto its
 * nearest segment along a greedily chained path, reversing when [fromName]/[toName] indicate the
 * opposite direction. Deduplicates stops with identical [OsmId].
 */
internal fun orderStopsAlongSegments(
    stops: List<TransitVectorStop>,
    segments: List<List<GeoPoint>>,
    fromName: String? = null,
    toName: String? = null,
): List<TransitVectorStop> {
    val unique = stops.distinctBy { it.osmId }
    if (unique.size <= 1 || segments.isEmpty()) return unique
    val chained = chainSegments(segments)
    if (chained.size < 2) return unique
    val cumulative = DoubleArray(chained.size)
    for (i in 1 until chained.size) {
        cumulative[i] = cumulative[i - 1] + distanceMeters(chained[i - 1], chained[i])
    }
    val ordered =
        unique
            .map { stop ->
                val cosLat = cos(stop.point.lat * PI / 180.0).coerceAtLeast(0.01)
                val cosLatSq = cosLat * cosLat
                var bestPos = 0.0
                var bestDistSq = Double.MAX_VALUE
                for (i in 0 until chained.size - 1) {
                    val a = chained[i]
                    val b = chained[i + 1]
                    val dx = b.lon - a.lon
                    val dy = b.lat - a.lat
                    val lenSq = dx * dx + dy * dy
                    val t =
                        if (lenSq > 0.0) {
                            (((stop.point.lon - a.lon) * dx + (stop.point.lat - a.lat) * dy) / lenSq).coerceIn(0.0, 1.0)
                        } else {
                            0.0
                        }
                    val dLat = stop.point.lat - (a.lat + t * dy)
                    val dLon = stop.point.lon - (a.lon + t * dx)
                    val distSq = dLat * dLat + dLon * dLon * cosLatSq
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq
                        bestPos = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
                    }
                }
                stop to bestPos
            }.sortedBy { it.second }
            .map { it.first }
    val first = ordered.firstOrNull()?.name
    val last = ordered.lastOrNull()?.name
    if (first != null && last != null && !fromName.isNullOrBlank() && !toName.isNullOrBlank()) {
        val matchesReversed =
            (first.equals(toName, ignoreCase = true) || last.equals(fromName, ignoreCase = true)) &&
                !(first.equals(fromName, ignoreCase = true) || last.equals(toName, ignoreCase = true))
        if (matchesReversed) return ordered.reversed()
    }
    return ordered
}

private fun approxSquaredDegrees(
    a: GeoPoint,
    b: GeoPoint,
    cosLatSq: Double,
): Double {
    val dLat = a.lat - b.lat
    val dLon = a.lon - b.lon
    return dLat * dLat + dLon * dLon * cosLatSq
}

private fun chainSegments(segments: List<List<GeoPoint>>): List<GeoPoint> {
    val nonEmpty = segments.filter { it.size >= 2 }.toMutableList()
    if (nonEmpty.isEmpty()) return emptyList()
    val result = nonEmpty.removeAt(0).toMutableList()
    val cosLat = cos(result.first().lat * PI / 180.0).coerceAtLeast(0.01)
    val cosLatSq = cosLat * cosLat
    while (nonEmpty.isNotEmpty()) {
        val tail = result.last()
        var bestIdx = 0
        var reverse = false
        var bestDistSq = Double.MAX_VALUE
        for (i in nonEmpty.indices) {
            val seg = nonEmpty[i]
            val dStart = approxSquaredDegrees(tail, seg.first(), cosLatSq)
            if (dStart < bestDistSq) {
                bestDistSq = dStart
                bestIdx = i
                reverse = false
            }
            val dEnd = approxSquaredDegrees(tail, seg.last(), cosLatSq)
            if (dEnd < bestDistSq) {
                bestDistSq = dEnd
                bestIdx = i
                reverse = true
            }
        }
        val next = nonEmpty.removeAt(bestIdx)
        val oriented = if (reverse) next.asReversed() else next
        if (distanceMeters(tail, oriented.first()) < 1.0) {
            result.addAll(oriented.drop(1))
        } else {
            result.addAll(oriented)
        }
    }
    return result
}

private val TRANSIT_VECTOR_HEALTH_REPORTER = Any()

/** Vector Transit availability, outage status and retry coordination extracted from `MapRoute`. */
@Stable
class TransitVectorMapState(
    val active: Boolean,
    val remoteFailed: Boolean,
    val reloadToken: Int,
    val onRetry: () -> Unit,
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
    val transitOn = MapDetail.Transit in layerChoice.shownDetails
    val transitRetryToken =
        regions
            ?.mapFiles
            ?.transitRetryToken
            ?.collectAsStateWithLifecycle()
            ?.value ?: 0
    var appliedRetryToken by remember { mutableIntStateOf(transitRetryToken) }
    LaunchedEffect(regions, transitOn, hasCustomTransitServer, layerChoice.usable) {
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
    val darkOrSatellite = dark || satellite
    val casingColor = if (darkOrSatellite) MapColors.TransitCasingDark else MapColors.TransitCasingLight
    val lineColor = remember(darkOrSatellite) { expressionOf<ColorValue>(transitLineColorExpr(darkOrSatellite)) }
    val busFilter =
        remember {
            expressionOf<BooleanValue>(
                expr("match", expr("get", "mode"), JsonArray(listOf("bus", "trolleybus").map(::JsonPrimitive)), true, false),
            )
        }
    val ferryFilter = remember { feature["mode"].asString() eq const("ferry") }
    val railFilter =
        remember {
            expressionOf<BooleanValue>(
                expr(
                    "!",
                    expr("match", expr("get", "mode"), JsonArray(listOf("bus", "trolleybus", "ferry").map(::JsonPrimitive)), true, false),
                ),
            )
        }
    val stationPainter =
        rememberVectorPainter(
            remember {
                circleGlyphBadge("TransitStation", MapColors.TransitLayer, Color.White, TRAIN_GLYPH, size = StationBadgeSize.width)
            },
        )
    val tramPainter =
        rememberVectorPainter(
            remember {
                circleGlyphBadge("TransitTramStop", MapColors.TransitSubway, Color.White, TRAM_GLYPH, size = TramBadgeSize.width)
            },
        )

    key(transitReloadToken) {
        val source =
            rememberVectorTileSource(listOf(TRANSIT_TILE_URL_TEMPLATE)) {
                minZoom = RegionMapFiles.TRANSIT_MIN_ZOOM
                maxZoom = RegionMapFiles.TRANSIT_MAX_ZOOM
            }

        TransitAnchor(overlayAnchor) {
            // Buses and trolleybuses (z13+, thinner).
            LineLayer(
                id = TRANSIT_VECTOR_BUS_CASING_ID,
                source = source,
                sourceLayer = TRANSIT_ROUTES_SOURCE_LAYER,
                minZoom = 13f,
                filter = busFilter,
                color = const(casingColor),
                opacity = const(0.85f),
                width = interpolate(linear(), zoom(), 13 to const(3.dp), 16 to const(5.dp)),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
            LineLayer(
                id = TRANSIT_VECTOR_BUS_ID,
                source = source,
                sourceLayer = TRANSIT_ROUTES_SOURCE_LAYER,
                minZoom = 13f,
                filter = busFilter,
                color = lineColor,
                opacity = const(0.88f),
                width = interpolate(linear(), zoom(), 13 to const(1.75.dp), 16 to const(3.25.dp)),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
            // Ferries (z6+, dashed).
            LineLayer(
                id = TRANSIT_VECTOR_FERRY_CASING_ID,
                source = source,
                sourceLayer = TRANSIT_ROUTES_SOURCE_LAYER,
                minZoom = 6f,
                filter = ferryFilter,
                color = const(casingColor),
                opacity = const(0.8f),
                width = interpolate(linear(), zoom(), 6 to const(2.dp), 12 to const(3.5.dp), 15 to const(4.5.dp)),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
            LineLayer(
                id = TRANSIT_VECTOR_FERRY_ID,
                source = source,
                sourceLayer = TRANSIT_ROUTES_SOURCE_LAYER,
                minZoom = 6f,
                filter = ferryFilter,
                color = lineColor,
                dasharray = const(listOf(2f, 2f)),
                width = interpolate(linear(), zoom(), 6 to const(1.25.dp), 12 to const(2.dp), 15 to const(3.dp)),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
            // Trains, subways, light rail, monorails and trams (z6+ per tile minzoom).
            LineLayer(
                id = TRANSIT_VECTOR_CASING_ID,
                source = source,
                sourceLayer = TRANSIT_ROUTES_SOURCE_LAYER,
                minZoom = 6f,
                filter = railFilter,
                color = const(casingColor),
                opacity = const(0.9f),
                width = interpolate(linear(), zoom(), 6 to const(2.5.dp), 10 to const(3.5.dp), 13 to const(5.dp), 16 to const(7.dp)),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
            LineLayer(
                id = TRANSIT_VECTOR_LINES_ID,
                source = source,
                sourceLayer = TRANSIT_ROUTES_SOURCE_LAYER,
                minZoom = 6f,
                filter = railFilter,
                color = lineColor,
                width = interpolate(linear(), zoom(), 6 to const(1.5.dp), 10 to const(2.25.dp), 13 to const(3.25.dp), 16 to const(5.dp)),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
            // Upright line numbers along corridors (never rotated upside down when turning the map).
            SymbolLayer(
                id = TRANSIT_VECTOR_REF_LABELS_ID,
                source = source,
                sourceLayer = TRANSIT_ROUTES_SOURCE_LAYER,
                minZoom = 12f,
                filter = feature.has("ref"),
                textField = format(span(if (font != null) feature["ref"].asString(const("")) else const(""))),
                textFont = const(font ?: listOf("Noto Sans Regular")),
                textSize = interpolate(linear(), zoom(), 12 to const(10.sp), 15 to const(12.sp)),
                textRotationAlignment = const(TextRotationAlignment.Viewport),
                placement = const(SymbolPlacement.Line),
                spacing = const(220.dp),
                textColor = const(if (darkOrSatellite) Color.White else MapColors.TransitBadgeDarkText),
                textHaloColor = const(if (darkOrSatellite) MapColors.SatelliteLabelHalo else MapColors.NameHaloLight),
                textHaloWidth = const(2.dp),
                textAllowOverlap = const(false),
                textIgnorePlacement = const(false),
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
            CircleLayer(
                id = TRANSIT_VECTOR_STOPS_3_ID,
                source = source,
                sourceLayer = TRANSIT_STOPS_SOURCE_LAYER,
                minZoom = 13f,
                filter = feature["rank"].asNumber() eq const(3),
                radius = interpolate(linear(), zoom(), 13 to const(3.5.dp), 16 to const(5.dp)),
                color = const(Color.White),
                strokeColor = const(MapColors.TransitBus),
                strokeWidth = const(2.dp),
                hitPadding = 8.dp,
                onClick = stopClick,
            )
            SymbolLayer(
                id = TRANSIT_VECTOR_STOPS_2_ID,
                source = source,
                sourceLayer = TRANSIT_STOPS_SOURCE_LAYER,
                minZoom = 12f,
                filter = feature["rank"].asNumber() eq const(2),
                iconImage = image(tramPainter, TramBadgeSize),
                sortKey = feature["rank"].asNumber(),
                iconAllowOverlap = const(false),
                iconIgnorePlacement = const(false),
                onClick = stopClick,
            )
            SymbolLayer(
                id = TRANSIT_VECTOR_STOPS_1_ID,
                source = source,
                sourceLayer = TRANSIT_STOPS_SOURCE_LAYER,
                minZoom = 10f,
                filter = feature["rank"].asNumber() eq const(1),
                iconImage = image(stationPainter, StationBadgeSize),
                sortKey = feature["rank"].asNumber(),
                iconAllowOverlap = const(false),
                iconIgnorePlacement = const(false),
                onClick = stopClick,
            )
        }
    }

    // Highlight the tapped route's segments and stops over the vector layer (reusing TransitRouteLine styling).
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
        val activeColor = transitVectorColor(selectedRoute.mode, selectedRoute.colourHex, dark = darkOrSatellite)
        LineLayer(
            id = TRANSIT_VECTOR_SELECTED_CASING_ID,
            source = segSource,
            color = const(casingColor),
            width = const(9.dp),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
        )
        LineLayer(
            id = TRANSIT_VECTOR_SELECTED_LINE_ID,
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
                id = TRANSIT_VECTOR_SELECTED_STOPS_ID,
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
                id = TRANSIT_VECTOR_FOCUSED_STOP_ID,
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

/** Returns the tapped transit stop place under [offset], matching the base map's OSM element when present. */
internal suspend fun MapState.transitStopAt(offset: DpOffset): PlaceRef? {
    val area = DpRect(offset.x - STOP_TAP_SLOP, offset.y - STOP_TAP_SLOP, offset.x + STOP_TAP_SLOP, offset.y + STOP_TAP_SLOP)
    val stopLayers =
        setOf(TRANSIT_VECTOR_STOPS_1_ID, TRANSIT_VECTOR_STOPS_2_ID, TRANSIT_VECTOR_STOPS_3_ID)
            .filter { id -> style.layers.any { it.id == id } }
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
    val stop =
        features.firstNotNullOfOrNull { feat ->
            val pt = (feat.geometry as? Point)?.coordinates?.let { GeoPoint(it.latitude, it.longitude) } ?: return@firstNotNullOfOrNull null
            parseTransitStopFeature(feat.properties, pt)
        } ?: return null
    return resolveTransitStopPlace(stop)
}

/**
 * Resolves [stop] to the OSM element used by the base map's POI layers (`poi` / `pois` /
 * `public_transport`) when a matching transit POI sits within 200 m, so tags, posts and bookmarks
 * land on the same place whether opened from the transit layer, base map or search.
 */
internal suspend fun MapState.resolveTransitStopPlace(
    stop: TransitVectorStop,
    workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
): PlaceRef {
    val poiSources =
        style.layers
            .filter { isTappablePoiLayer(it.id, it.sourceLayer) }
            .mapNotNull { it.source }
            .distinct()
    if (poiSources.isEmpty()) return stop.toPlaceRef()
    val baseFeatures =
        poiSources.flatMap { sourceId ->
            val handle = style.sources[sourceId] as? VectorTileSourceHandle ?: return@flatMap emptyList()
            try {
                handle.querySourceFeatures(PoiSourceLayers)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
    if (baseFeatures.isEmpty()) return stop.toPlaceRef()
    return withContext(workerDispatcher) {
        resolveBaseTransitStop(stop, baseFeatures)
    }
}

private const val BASE_STOP_MATCH_METERS = 200.0
private val TRANSIT_BASE_CLASSES = setOf("railway", "bus", "ferry", "public_transport", "entrance")
private val TRANSIT_BASE_SUBCLASSES =
    setOf("station", "halt", "tram_stop", "bus_stop", "bus_station", "subway", "ferry_terminal", "platform")

internal fun isTransitBasePoi(props: JsonObject?): Boolean {
    if (props == null) return false
    val cls = (props["class"] as? JsonPrimitive)?.contentOrNull?.lowercase()
    val sub = ((props["subclass"] ?: props["kind"]) as? JsonPrimitive)?.contentOrNull?.lowercase()
    if (cls in TRANSIT_BASE_CLASSES || sub in TRANSIT_BASE_SUBCLASSES) return true
    return props.containsKey("railway") || props.containsKey("public_transport") ||
        (props["highway"] as? JsonPrimitive)?.contentOrNull?.equals("bus_stop", ignoreCase = true) == true
}

private fun isModeCompatibleBasePoi(
    stopMode: TransitLegMode,
    props: JsonObject?,
): Boolean {
    if (props == null) return false
    val cls = (props["class"] as? JsonPrimitive)?.contentOrNull?.lowercase()
    val sub = ((props["subclass"] ?: props["kind"]) as? JsonPrimitive)?.contentOrNull?.lowercase()
    val railwayTag = (props["railway"] as? JsonPrimitive)?.contentOrNull?.lowercase()
    val stationTag = (props["station"] as? JsonPrimitive)?.contentOrNull?.lowercase()
    return when (stopMode) {
        TransitLegMode.Bus -> {
            cls == "bus" || sub == "bus_stop" || sub == "bus_station" ||
                (props["highway"] as? JsonPrimitive)?.contentOrNull == "bus_stop"
        }

        TransitLegMode.Tram -> {
            sub == "tram_stop" || railwayTag == "tram_stop"
        }

        TransitLegMode.Ferry -> {
            cls == "ferry" || sub == "ferry_terminal" ||
                (props["amenity"] as? JsonPrimitive)?.contentOrNull == "ferry_terminal"
        }

        TransitLegMode.Subway -> {
            sub == "subway" || stationTag == "subway" ||
                (props["subway"] as? JsonPrimitive)?.contentOrNull.equals("yes", ignoreCase = true)
        }

        else -> {
            sub == "station" || sub == "halt" ||
                (cls == "railway" && sub != "subway" && sub != "tram_stop") ||
                (railwayTag in setOf("station", "halt") && stationTag != "subway")
        }
    }
}

internal fun resolveBaseTransitStop(
    stop: TransitVectorStop,
    baseFeatures: List<Feature<Geometry, JsonObject?>>,
    maxDistanceMeters: Double = BASE_STOP_MATCH_METERS,
): PlaceRef {
    val targetName = normalizeForMatch(stop.name)
    if (targetName.isEmpty()) return stop.toPlaceRef()
    var bestOsmId: OsmId? = null
    var bestTier = Int.MAX_VALUE
    var bestRank = Int.MAX_VALUE
    var bestExact = Int.MAX_VALUE
    var bestDist = Double.MAX_VALUE
    for (feat in baseFeatures) {
        val pt = (feat.geometry as? Point)?.coordinates?.let { GeoPoint(it.latitude, it.longitude) } ?: continue
        val props = feat.properties ?: continue
        if (!isTransitBasePoi(props)) continue
        val name =
            ((props["name"] as? JsonPrimitive)?.contentOrNull ?: (props["name_int"] as? JsonPrimitive)?.contentOrNull)
                ?.trim()
                ?.ifEmpty { null }
                ?: continue
        if (normalizeForMatch(name) != targetName) continue
        val dist = distanceMeters(stop.point, pt)
        if (dist > maxDistanceMeters) continue
        val tileId = feat.id?.contentOrNull?.toLongOrNull() ?: continue
        val osmId = osmIdOfTileFeature(tileId) ?: continue
        val tier = if (isModeCompatibleBasePoi(stop.mode, props)) 0 else 1
        val rank = (props["rank"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE
        val exact = if (osmId == stop.osmId) 0 else 1
        val better =
            tier < bestTier ||
                (tier == bestTier && rank < bestRank) ||
                (tier == bestTier && rank == bestRank && exact < bestExact) ||
                (tier == bestTier && rank == bestRank && exact == bestExact && dist < bestDist)
        if (better) {
            bestOsmId = osmId
            bestTier = tier
            bestRank = rank
            bestExact = exact
            bestDist = dist
        }
    }
    val chosen = bestOsmId ?: return stop.toPlaceRef()
    return stop.toPlaceRef().copy(uri = chosen.url, osm = chosen)
}

/** Returns the tapped transit line under [offset], if any. */
internal suspend fun MapState.transitRouteAt(offset: DpOffset): TappedTransitRoute? {
    val area = DpRect(offset.x - ROUTE_TAP_SLOP, offset.y - ROUTE_TAP_SLOP, offset.x + ROUTE_TAP_SLOP, offset.y + ROUTE_TAP_SLOP)
    val lineLayers =
        setOf(
            TRANSIT_VECTOR_LINES_ID,
            TRANSIT_VECTOR_BUS_ID,
            TRANSIT_VECTOR_FERRY_ID,
            TRANSIT_VECTOR_REF_LABELS_ID,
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
        stopFeatures.mapNotNull { feat ->
            val props = feat.properties ?: return@mapNotNull null
            val relIdsRaw = (props["rel_ids"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            if (relToken !in relIdsRaw) return@mapNotNull null
            val pt = (feat.geometry as? Point)?.coordinates?.let { GeoPoint(it.latitude, it.longitude) } ?: return@mapNotNull null
            val stop = parseTransitStopFeature(props, pt) ?: return@mapNotNull null
            stop.takeIf { route.relId in it.relIds }
        }
    return TransitVectorRouteDetails(
        segments = segments,
        stops = orderStopsAlongSegments(stops, segments, route.from, route.to),
        operatorName = resolvedOperator,
    )
}
