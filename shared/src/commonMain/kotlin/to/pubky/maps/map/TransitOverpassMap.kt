package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.TransitOverpassCell
import to.pubky.maps.place.TransitOverpassLayer
import to.pubky.maps.place.TransitOverpassRoute
import to.pubky.maps.place.TransitOverpassStop
import to.pubky.maps.place.TransitRouteStopsResult
import to.pubky.maps.place.gridCellOf
import to.pubky.maps.search.distanceMeters
import kotlin.math.cos

/**
 * Merged corridor routes, ways, stops and GeoJSON sources derived from [TransitOverpassLayer]'s
 * active 1/64° cells.
 */
class TransitOverpassCollections internal constructor(
    val routeFeatures: FeatureCollection<LineString, JsonObject>,
    val stopFeatures: FeatureCollection<Point, JsonObject>,
    internal val routes: Map<Long, TransitOverpassRoute>,
    internal val ways: Map<Long, List<GeoPoint>>,
    internal val stops: List<TransitVectorStop>,
) {
    val isEmpty: Boolean
        get() = routeFeatures.features.isEmpty() && stopFeatures.features.isEmpty()

    val routeCount: Int
        get() = routeFeatures.features.size

    companion object {
        val Empty =
            TransitOverpassCollections(
                routeFeatures = FeatureCollection(emptyList()),
                stopFeatures = FeatureCollection(emptyList()),
                routes = emptyMap(),
                ways = emptyMap(),
                stops = emptyList(),
            )
    }
}

/** Merges [cells] into deduplicated stops and corridor-collapsed route GeoJSON layers. */
fun buildTransitOverpassCollections(cells: List<TransitOverpassCell>): TransitOverpassCollections {
    if (cells.isEmpty()) return TransitOverpassCollections.Empty

    val mergedWays = LinkedHashMap<Long, List<GeoPoint>>()
    val routeAcc = LinkedHashMap<Long, MutableRouteMerge>()
    val rawStops = LinkedHashMap<OsmId, TransitOverpassStop>()

    for (cell in cells) {
        for ((wayId, pts) in cell.ways) {
            if (pts.size >= 2) {
                val existing = mergedWays[wayId]
                if (existing == null || pts.size > existing.size) mergedWays[wayId] = pts
            }
        }
        for (route in cell.routes) {
            val validWays = route.wayIds.filter { it in mergedWays || it in cell.ways }
            if (validWays.isEmpty()) continue
            val acc = routeAcc.getOrPut(route.relId) { MutableRouteMerge(route) }
            acc.absorb(route, validWays)
        }
        for (stop in cell.stops) {
            if (stop.osm !in rawStops) rawStops[stop.osm] = stop
        }
    }

    val mergedRoutes = LinkedHashMap<Long, TransitOverpassRoute>(routeAcc.size)
    for ((relId, acc) in routeAcc) {
        val wids = acc.wayIds.filter { it in mergedWays }
        if (wids.isNotEmpty()) mergedRoutes[relId] = acc.build(wids)
    }

    val canonicalClusters = deduplicateStops(rawStops.values.toList())
    val nodeToClusters = HashMap<Long, MutableList<StopCluster>>()
    for (cluster in canonicalClusters) {
        for (osm in cluster.memberOsmIds) {
            if (osm.type == OsmType.Node) {
                nodeToClusters.getOrPut(osm.id) { ArrayList(2) }.add(cluster)
            }
        }
    }

    attachRoutesToStops(
        routes = mergedRoutes.values,
        ways = mergedWays,
        clusters = canonicalClusters,
        nodeToClusters = nodeToClusters,
    )

    val resolvedStops = canonicalClusters.map { it.toTransitVectorStop() }
    val stopFeatures =
        FeatureCollection(
            resolvedStops.map { stop ->
                Feature(
                    geometry = Point(Position(longitude = stop.point.lon, latitude = stop.point.lat)),
                    properties = buildStopProperties(stop),
                )
            },
        )
    val routeFeatures = FeatureCollection(buildCorridorRouteFeatures(mergedRoutes.values, mergedWays))

    return TransitOverpassCollections(
        routeFeatures = routeFeatures,
        stopFeatures = stopFeatures,
        routes = mergedRoutes,
        ways = mergedWays,
        stops = resolvedStops,
    )
}

/**
 * Builds and retains [TransitOverpassCollections] off the main thread while [active] and [rawCells]
 * are present, keeping the last built collection on screen while incoming cells compute so layers
 * and open line sheets never drop out between cells. Clears immediately when inactive or empty.
 */
@Composable
fun rememberTransitOverpassCollections(
    rawCells: List<TransitOverpassCell>?,
    active: Boolean,
    workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
): State<TransitOverpassCollections?> {
    val isReady by rememberUpdatedState(active && rawCells != null)
    val computed = remember { mutableStateOf<TransitOverpassCollections?>(null) }
    LaunchedEffect(active, rawCells, workerDispatcher) {
        if (!active || rawCells == null) {
            computed.value = null
        } else {
            computed.value = withContext(workerDispatcher) { buildTransitOverpassCollections(rawCells) }
        }
    }
    return remember {
        derivedStateOf {
            if (!isReady) null else computed.value
        }
    }
}

/**
 * Coordinates tapped transit route details for both PMTiles vector packs and global Overpass
 * fallback lines, returning the Overpass stop retry callback when applicable.
 */
@Composable
internal fun rememberTappedTransitRouteRetry(
    tappedRoute: TappedTransitRoute?,
    mapState: MapState,
    transitVectorActive: Boolean,
    transitOn: Boolean,
    transitReloadToken: Int,
    restKey: Any?,
    transitVectorDrawn: Boolean?,
    overpassTransitCollections: TransitOverpassCollections?,
    transitOverpassLayer: TransitOverpassLayer?,
    restViewBox: GeoBox?,
    overpassServers: List<String>,
    online: Boolean,
    detailsState: MutableState<TransitVectorRouteDetails?>,
    workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
): (() -> Unit)? {
    val latestOverpassLayer by rememberUpdatedState(transitOverpassLayer)
    val latestRestView by rememberUpdatedState(restViewBox)
    val latestOverpassServers by rememberUpdatedState(overpassServers)
    val latestCollections by rememberUpdatedState(overpassTransitCollections)
    var retryToken by remember { mutableIntStateOf(0) }
    var forceRetryFlag by remember { mutableStateOf(false) }
    var loadedOverpassStops by remember { mutableStateOf<Pair<Long, TransitRouteStopsResult?>?>(null) }
    var loadedVectorRelId by remember { mutableStateOf<Long?>(null) }

    val tappedRelId = tappedRoute?.relId
    val overpassRouteMode = !transitVectorActive && transitOn
    LaunchedEffect(tappedRelId, overpassRouteMode, online, retryToken) {
        if (!overpassRouteMode || tappedRelId == null) {
            loadedOverpassStops = null
            forceRetryFlag = false
            return@LaunchedEffect
        }
        val force = forceRetryFlag
        forceRetryFlag = false
        val layer = latestOverpassLayer
        if (layer == null) {
            loadedOverpassStops = tappedRelId to TransitRouteStopsResult.Failed
            return@LaunchedEffect
        }
        loadedOverpassStops = tappedRelId to null
        val nearBox =
            latestRestView
                ?: latestCollections
                    ?.let { cols ->
                        cols.routes[tappedRelId]?.wayIds?.firstNotNullOfOrNull { wid -> cols.ways[wid]?.firstOrNull() }
                    }?.let { pt -> gridCellOf(pt.lat, pt.lon).box }
                ?: GeoBox(-180.0, -90.0, 180.0, 90.0)
        val result =
            layer.loadRouteStops(
                relId = tappedRelId,
                nearBox = nearBox,
                servers = latestOverpassServers,
                online = online,
                forceRetry = force,
            )
        loadedOverpassStops = tappedRelId to result
    }

    LaunchedEffect(
        tappedRoute,
        transitVectorActive,
        transitOn,
        transitReloadToken,
        restKey,
        transitVectorDrawn,
        overpassTransitCollections,
        loadedOverpassStops,
        workerDispatcher,
    ) {
        val route = tappedRoute
        if (route == null || !transitOn) {
            loadedVectorRelId = null
            detailsState.value = null
            return@LaunchedEffect
        }
        if (transitVectorActive) {
            if (route.relId != loadedVectorRelId) {
                detailsState.value = null
            }
            val details = mapState.loadTransitRouteDetails(route, workerDispatcher)
            loadedVectorRelId = route.relId
            detailsState.value = details
        } else if (overpassTransitCollections != null) {
            loadedVectorRelId = null
            val base =
                withContext(workerDispatcher) {
                    computeTransitOverpassRouteDetails(route, overpassTransitCollections)
                }
            val stopEntry = loadedOverpassStops?.takeIf { it.first == route.relId }?.second
            detailsState.value =
                when (stopEntry) {
                    null -> {
                        base.copy(stops = emptyList(), allLineStops = true, stopsStatus = TransitRouteStopsStatus.Loading)
                    }

                    is TransitRouteStopsResult.Loaded -> {
                        base.copy(
                            stops = stopEntry.stops.stops.map { it.toTransitVectorStop() },
                            operatorName = stopEntry.stops.operatorName ?: base.operatorName,
                            allLineStops = true,
                            stopsStatus = TransitRouteStopsStatus.Loaded,
                        )
                    }

                    TransitRouteStopsResult.Failed -> {
                        base.copy(stops = emptyList(), allLineStops = true, stopsStatus = TransitRouteStopsStatus.Failed)
                    }

                    TransitRouteStopsResult.Offline -> {
                        base.copy(stops = emptyList(), allLineStops = true, stopsStatus = TransitRouteStopsStatus.Offline)
                    }
                }
        }
    }

    return if (!transitVectorActive && tappedRoute != null) {
        {
            forceRetryFlag = true
            retryToken++
        }
    } else {
        null
    }
}

internal fun TransitOverpassStop.toTransitVectorStop(): TransitVectorStop =
    TransitVectorStop(
        osmId = osm,
        name = name,
        modeRaw = mode,
        mode = transitVectorModeOf(mode),
        point = point,
        rank = rank,
        refs = null,
        relIds = emptySet(),
    )

/**
 * Computes line highlight geometry segments and operator metadata for a tapped Overpass [route];
 * ordered stops come from [TransitOverpassLayer.loadRouteStops] on demand rather than guessing from
 * clipped cell data.
 */
fun computeTransitOverpassRouteDetails(
    route: TappedTransitRoute,
    collections: TransitOverpassCollections,
): TransitVectorRouteDetails {
    val merged = collections.routes[route.relId]
    val rawSegments =
        merged
            ?.wayIds
            .orEmpty()
            .mapNotNull { id -> collections.ways[id]?.takeIf { it.size >= 2 } }
    return TransitVectorRouteDetails(
        segments = rawSegments,
        stops = emptyList(),
        operatorName = merged?.operatorName ?: route.operatorName,
        allLineStops = true,
        stopsStatus = TransitRouteStopsStatus.Loading,
    )
}

/** Whether any route geometry or stop inside [cells] overlaps [view]. */
internal fun transitOverpassDrawsInView(
    cells: List<TransitOverpassCell>,
    view: GeoBox?,
): Boolean {
    if (cells.isEmpty()) return false
    if (view == null) return cells.any { it.routes.isNotEmpty() || it.stops.isNotEmpty() }
    for (cell in cells) {
        if (cell.stops.any { view.contains(it.point) }) return true
        for (pts in cell.ways.values) {
            if (polylineOverlapsBox(pts, view)) return true
        }
    }
    return false
}

/** Nearest stop or route midpoint outside [view] inside loaded [cells], for "No transit here" pans. */
internal fun nearestTransitOverpassOutsideView(
    cells: List<TransitOverpassCell>,
    view: GeoBox?,
): GeoPoint? {
    if (view == null || cells.isEmpty()) return null
    val centre = GeoPoint((view.south + view.north) / 2.0, (view.west + view.east) / 2.0)
    var bestPoint: GeoPoint? = null
    var bestDist = Double.POSITIVE_INFINITY
    for (cell in cells) {
        for (stop in cell.stops) {
            if (!view.contains(stop.point)) {
                val d = distanceMeters(centre, stop.point)
                if (d < bestDist) {
                    bestDist = d
                    bestPoint = stop.point
                }
            }
        }
        for (pts in cell.ways.values) {
            val mid = pts[pts.size / 2]
            if (!view.contains(mid)) {
                val d = distanceMeters(centre, mid)
                if (d < bestDist) {
                    bestDist = d
                    bestPoint = mid
                }
            }
        }
    }
    return bestPoint
}

/**
 * Draws cached/fetched `z14+` Overpass passenger transit routes and stops outside published region
 * packs using the exact same symbols, colours, dark/Satellite lifts and tap sheets as
 * [TransitVectorMapLayers].
 */
@Composable
fun TransitOverpassMapLayers(
    collections: TransitOverpassCollections,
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
    val routesSource = rememberGeoJsonSource(GeoJsonData.Features(collections.routeFeatures))
    val stopsSource = rememberGeoJsonSource(GeoJsonData.Features(collections.stopFeatures))
    val minZoom = layerMinZoom(TransitOverpassLayer.MIN_ZOOM)

    TransitCorridorAndStopLayers(
        ids = TRANSIT_OVERPASS_IDS,
        routesSource = routesSource,
        stopsSource = stopsSource,
        overlayAnchor = overlayAnchor,
        stopsAnchor = stopsAnchor,
        style = style,
        railMinZoom = minZoom,
        ferryMinZoom = minZoom,
        busMinZoom = minZoom,
        refLabelsMinZoom = minZoom,
        stops1MinZoom = minZoom,
        stops2MinZoom = minZoom,
        stops3MinZoom = minZoom,
        onSelectStop = onSelectStop,
    )

    TransitSelectedRouteLayers(
        ids = TRANSIT_OVERPASS_IDS,
        style = style,
        selectedRoute = selectedRoute,
        routeDetails = routeDetails,
        focusedStop = focusedStop,
        onSelectStop = onSelectStop,
    )
}

private class MutableRouteMerge(
    initial: TransitOverpassRoute,
) {
    private val relId = initial.relId
    private val mode = initial.mode
    private var ref = initial.ref
    private var colourHex = initial.colourHex
    private var name = initial.name
    private var from = initial.from
    private var to = initial.to
    private var operatorName = initial.operatorName
    val wayIds = LinkedHashSet<Long>()
    val nodeIds = LinkedHashSet<Long>()

    fun absorb(
        route: TransitOverpassRoute,
        validWayIds: List<Long>,
    ) {
        if (ref == null) ref = route.ref
        if (colourHex == null) colourHex = route.colourHex
        if (name == null) name = route.name
        if (from == null) from = route.from
        if (to == null) to = route.to
        if (operatorName == null) operatorName = route.operatorName
        wayIds.addAll(validWayIds)
        nodeIds.addAll(route.nodeIds)
    }

    fun build(filteredWays: List<Long>): TransitOverpassRoute =
        TransitOverpassRoute(
            relId = relId,
            mode = mode,
            ref = ref,
            colourHex = colourHex,
            name = name,
            from = from,
            to = to,
            operatorName = operatorName,
            wayIds = filteredWays,
            nodeIds = nodeIds.toList(),
        )
}

private class StopCluster(
    val lead: TransitOverpassStop,
) {
    val memberOsmIds = LinkedHashSet<OsmId>().apply { add(lead.osm) }
    val relIds = LinkedHashMap<Long, Int>()
    val refs = LinkedHashSet<String>()

    fun addRoute(
        relId: Long,
        ref: String?,
        seq: Int,
    ) {
        val prev = relIds[relId]
        if (prev == null || seq < prev) relIds[relId] = seq
        if (!ref.isNullOrBlank()) refs += ref
    }

    fun toTransitVectorStop(): TransitVectorStop =
        TransitVectorStop(
            osmId = lead.osm,
            name = lead.name,
            modeRaw = lead.mode,
            mode = transitVectorModeOf(lead.mode),
            point = lead.point,
            rank = lead.rank,
            refs = refs.takeIf { it.isNotEmpty() }?.joinToString(", "),
            relIds = relIds.keys.toSet(),
            routeSeqs = relIds.toMap(),
        )
}

private fun deduplicateStops(stops: List<TransitOverpassStop>): List<StopCluster> {
    if (stops.isEmpty()) return emptyList()
    val sorted =
        stops.sortedWith(
            compareBy<TransitOverpassStop> { it.rank }
                .thenBy { it.osm.type.ordinal }
                .thenBy { it.osm.id },
        )
    val clusters = ArrayList<StopCluster>(sorted.size)
    val byNameRankAndBucket = HashMap<Triple<String, Int, String>, MutableList<StopCluster>>()
    for (stop in sorted) {
        val key = Triple(stop.name.trim().lowercase(), stop.rank, modeBucketOf(stop.mode))
        val match =
            byNameRankAndBucket[key]?.firstOrNull { cluster ->
                distanceMeters(cluster.lead.point, stop.point) <= STOP_DEDUP_RADIUS_M
            }
        if (match != null) {
            match.memberOsmIds.add(stop.osm)
        } else {
            val cluster = StopCluster(stop)
            clusters += cluster
            byNameRankAndBucket.getOrPut(key) { ArrayList(2) }.add(cluster)
        }
    }
    return clusters
}

private fun attachRoutesToStops(
    routes: Collection<TransitOverpassRoute>,
    ways: Map<Long, List<GeoPoint>>,
    clusters: List<StopCluster>,
    nodeToClusters: Map<Long, List<StopCluster>>,
) {
    if (routes.isEmpty() || clusters.isEmpty()) return
    val stopGrid = buildStopGrid(clusters)
    for (route in routes) {
        val matched = LinkedHashSet<StopCluster>()
        for (nodeId in route.nodeIds) {
            nodeToClusters[nodeId]?.forEach { cluster ->
                cluster.addRoute(route.relId, route.ref, Int.MAX_VALUE)
                matched += cluster
            }
        }
        if (matched.isNotEmpty()) continue
        val segs = route.wayIds.mapNotNull { ways[it]?.takeIf { pts -> pts.size >= 2 } }
        if (segs.isEmpty()) continue
        val nearby = collectNearbyStops(segs, stopGrid)
        for (cluster in nearby) {
            if (!isStopCompatible(cluster.lead.mode, route.mode)) continue
            if (segs.any { seg -> minDistanceMetersToPolyline(cluster.lead.point, seg) <= STOP_ATTACH_RADIUS_M }) {
                cluster.addRoute(route.relId, route.ref, Int.MAX_VALUE)
            }
        }
    }
}

private fun buildStopGrid(clusters: List<StopCluster>): Map<Pair<Int, Int>, List<StopCluster>> {
    val grid = HashMap<Pair<Int, Int>, MutableList<StopCluster>>(clusters.size)
    for (c in clusters) {
        val gx = kotlin.math.floor(c.lead.point.lon / STOP_BUCKET_DEG).toInt()
        val gy = kotlin.math.floor(c.lead.point.lat / STOP_BUCKET_DEG).toInt()
        grid.getOrPut(gx to gy) { ArrayList(4) }.add(c)
    }
    return grid
}

private fun collectNearbyStops(
    segments: List<List<GeoPoint>>,
    grid: Map<Pair<Int, Int>, List<StopCluster>>,
): Set<StopCluster> {
    var south = Double.POSITIVE_INFINITY
    var north = Double.NEGATIVE_INFINITY
    var west = Double.POSITIVE_INFINITY
    var east = Double.NEGATIVE_INFINITY
    for (seg in segments) {
        for (pt in seg) {
            if (pt.lat < south) south = pt.lat
            if (pt.lat > north) north = pt.lat
            if (pt.lon < west) west = pt.lon
            if (pt.lon > east) east = pt.lon
        }
    }
    val x0 = kotlin.math.floor((west - STOP_BUCKET_PAD_DEG) / STOP_BUCKET_DEG).toInt()
    val x1 = kotlin.math.floor((east + STOP_BUCKET_PAD_DEG) / STOP_BUCKET_DEG).toInt()
    val y0 = kotlin.math.floor((south - STOP_BUCKET_PAD_DEG) / STOP_BUCKET_DEG).toInt()
    val y1 = kotlin.math.floor((north + STOP_BUCKET_PAD_DEG) / STOP_BUCKET_DEG).toInt()
    val out = LinkedHashSet<StopCluster>()
    for (gx in x0..x1) {
        for (gy in y0..y1) {
            grid[gx to gy]?.let { out.addAll(it) }
        }
    }
    return out
}

private fun isStopCompatible(
    stopMode: String,
    routeMode: String,
): Boolean = modeBucketOf(stopMode) == modeBucketOf(routeMode)

private fun buildStopProperties(stop: TransitVectorStop): JsonObject {
    val osmTypeNum =
        when (stop.osmId.type) {
            OsmType.Node -> 0
            OsmType.Way -> 1
            OsmType.Relation -> 2
        }
    val relEntries = stop.routeSeqs.entries.toList()
    return JsonObject(
        buildMap {
            put("osm_id", JsonPrimitive(stop.osmId.id))
            put("osm_type", JsonPrimitive(osmTypeNum))
            put("name", JsonPrimitive(stop.name))
            put("mode", JsonPrimitive(stop.modeRaw))
            put("rank", JsonPrimitive(stop.rank))
            stop.refs?.let { put("refs", JsonPrimitive(it)) }
            if (relEntries.isNotEmpty()) {
                put("rel_ids", JsonPrimitive(relEntries.joinToString(",") { it.key.toString() }))
                put(
                    "seqs",
                    JsonPrimitive(
                        relEntries.joinToString(",") { (_, seq) ->
                            if (seq == Int.MAX_VALUE) "" else seq.toString()
                        },
                    ),
                )
            }
        },
    )
}

private fun buildCorridorRouteFeatures(
    routes: Collection<TransitOverpassRoute>,
    ways: Map<Long, List<GeoPoint>>,
): List<Feature<LineString, JsonObject>> {
    if (routes.isEmpty()) return emptyList()
    val corridors = LinkedHashMap<Pair<Long, String>, MutableList<TransitOverpassRoute>>()
    for (route in routes) {
        val bucket = modeBucketOf(route.mode)
        for (wayId in route.wayIds) {
            if (wayId in ways) {
                corridors.getOrPut(wayId to bucket) { ArrayList(4) }.add(route)
            }
        }
    }
    val features = ArrayList<Feature<LineString, JsonObject>>(corridors.size)
    for ((key, list) in corridors) {
        val pts = ways[key.first] ?: continue
        val sorted = list.distinctBy { it.relId }.sortedWith(CORRIDOR_ROUTE_ORDER)
        if (sorted.isEmpty()) continue
        val primary = sorted.first()
        val distinctRefs = sorted.mapNotNull { it.ref?.takeIf(String::isNotBlank) }.distinct().take(MAX_CORRIDOR_REFS)
        val corridorJson = encodeCorridorRoutesJson(sorted, primary.mode)
        val props =
            JsonObject(
                buildMap {
                    put("rel_id", JsonPrimitive(primary.relId))
                    put("mode", JsonPrimitive(primary.mode))
                    primary.ref?.let { put("ref", JsonPrimitive(it)) }
                    // Avoid emitting sibling `refs` when the primary route itself has no `ref` so
                    // `parseTransitRouteFeature` preserves `primary.name` instead of picking a sibling `ref`.
                    if (primary.ref != null && distinctRefs.isNotEmpty()) {
                        put("refs", JsonPrimitive(distinctRefs.joinToString(", ")))
                    }
                    primary.colourHex?.let { put("colour", JsonPrimitive(it)) }
                    primary.name?.let { put("name", JsonPrimitive(it)) }
                    primary.from?.let { put("from", JsonPrimitive(it)) }
                    primary.to?.let { put("to", JsonPrimitive(it)) }
                    primary.operatorName?.let { put("operator", JsonPrimitive(it)) }
                    corridorJson?.let { put("routes", JsonPrimitive(it)) }
                },
            )
        features +=
            Feature(
                geometry = LineString(pts.map { Position(longitude = it.lon, latitude = it.lat) }),
                properties = props,
            )
    }
    return features
}

private fun encodeCorridorRoutesJson(
    routes: List<TransitOverpassRoute>,
    primaryMode: String,
): String? {
    if (routes.size < 2) return null
    val rows =
        routes
            .mapNotNull { r ->
                val label = r.ref ?: r.name ?: transitModeTitle(r.mode).takeIf { primaryMode == r.mode } ?: return@mapNotNull null
                JsonArray(
                    listOf(
                        JsonPrimitive(r.relId),
                        JsonPrimitive(label),
                        JsonPrimitive(r.from.orEmpty()),
                        JsonPrimitive(r.to.orEmpty()),
                        JsonPrimitive(r.colourHex.orEmpty()),
                    ),
                )
            }.take(MAX_CORRIDOR_ROUTES)
    return if (rows.size >= 2) JsonArray(rows).toString() else null
}

private fun modeBucketOf(mode: String): String =
    when (mode.lowercase()) {
        "train", "light_rail", "monorail" -> "rail"
        "subway" -> "subway"
        "tram" -> "tram"
        "bus", "trolleybus" -> "bus"
        "ferry" -> "ferry"
        else -> "rail"
    }

private fun modePriority(mode: String): Int =
    when (mode.lowercase()) {
        "train" -> 0
        "subway" -> 1
        "light_rail", "monorail" -> 2
        "ferry" -> 3
        "tram" -> 4
        "trolleybus", "bus" -> 5
        else -> 6
    }

private fun isNightBusRoute(route: TransitOverpassRoute): Boolean =
    (route.mode.equals("bus", ignoreCase = true) || route.mode.equals("trolleybus", ignoreCase = true)) &&
        isNightBusRef(route.ref)

private fun hasMissingCorridorLabel(route: TransitOverpassRoute): Boolean =
    if (route.mode.equals("ferry", ignoreCase = true)) {
        route.name.isNullOrBlank()
    } else {
        route.ref.isNullOrBlank()
    }

private val CORRIDOR_ROUTE_ORDER =
    Comparator<TransitOverpassRoute> { a, b ->
        val m = modePriority(a.mode).compareTo(modePriority(b.mode))
        if (m != 0) return@Comparator m
        val l = hasMissingCorridorLabel(a).compareTo(hasMissingCorridorLabel(b))
        if (l != 0) return@Comparator l
        val n = isNightBusRoute(a).compareTo(isNightBusRoute(b))
        if (n != 0) return@Comparator n
        val c = (a.colourHex == null).compareTo(b.colourHex == null)
        if (c != 0) return@Comparator c
        val r = compareNaturalRefs(a.ref ?: a.name.orEmpty(), b.ref ?: b.name.orEmpty())
        if (r != 0) return@Comparator r
        a.relId.compareTo(b.relId)
    }

private fun compareNaturalRefs(
    a: String,
    b: String,
): Int {
    val numA = a.takeWhile(Char::isDigit).toIntOrNull()
    val numB = b.takeWhile(Char::isDigit).toIntOrNull()
    if (numA != null && numB != null && numA != numB) return numA.compareTo(numB)
    return a.compareTo(b, ignoreCase = true)
}

private fun minDistanceMetersToPolyline(
    point: GeoPoint,
    poly: List<GeoPoint>,
): Double {
    if (poly.isEmpty()) return Double.POSITIVE_INFINITY
    if (poly.size == 1) return distanceMeters(point, poly.first())
    val cosLat = cos(point.lat * kotlin.math.PI / 180.0).coerceAtLeast(0.1)
    var best = Double.POSITIVE_INFINITY
    for (i in 0 until poly.lastIndex) {
        val a = poly[i]
        val b = poly[i + 1]
        val dx = (b.lon - a.lon) * cosLat
        val dy = b.lat - a.lat
        val lenSq = dx * dx + dy * dy
        val t =
            if (lenSq <= 0.0) {
                0.0
            } else {
                (((point.lon - a.lon) * cosLat * dx + (point.lat - a.lat) * dy) / lenSq).coerceIn(0.0, 1.0)
            }
        val d = distanceMeters(point, GeoPoint(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t))
        if (d < best) best = d
    }
    return best
}

private fun polylineOverlapsBox(
    pts: List<GeoPoint>,
    view: GeoBox,
): Boolean {
    if (pts.isEmpty()) return false
    var south = Double.POSITIVE_INFINITY
    var north = Double.NEGATIVE_INFINITY
    var west = Double.POSITIVE_INFINITY
    var east = Double.NEGATIVE_INFINITY
    for (pt in pts) {
        if (pt.lat < south) south = pt.lat
        if (pt.lat > north) north = pt.lat
        if (pt.lon < west) west = pt.lon
        if (pt.lon > east) east = pt.lon
    }
    return west <= view.east && east >= view.west && south <= view.north && north >= view.south
}

private const val STOP_DEDUP_RADIUS_M = 150.0
private const val STOP_ATTACH_RADIUS_M = 75.0
private const val STOP_BUCKET_DEG = 0.002
private const val STOP_BUCKET_PAD_DEG = 0.001
private const val MAX_CORRIDOR_REFS = 6
private const val MAX_CORRIDOR_ROUTES = 16
