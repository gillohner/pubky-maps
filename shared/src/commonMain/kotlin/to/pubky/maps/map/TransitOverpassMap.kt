package to.pubky.maps.map

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.TransitOverpassCell
import to.pubky.maps.place.TransitOverpassLayer
import to.pubky.maps.place.TransitOverpassRoute
import to.pubky.maps.place.TransitOverpassStop
import to.pubky.maps.search.distanceMeters
import kotlin.math.abs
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
 * Computes geometry segments and route-ordered stops in view for a tapped Overpass [route] off
 * the main thread.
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
    if (rawSegments.isEmpty()) {
        return TransitVectorRouteDetails(
            segments = emptyList(),
            stops = emptyList(),
            operatorName = merged?.operatorName ?: route.operatorName,
        )
    }
    val chainedSegments = chainRouteSegments(rawSegments)
    val directStops = collections.stops.filter { route.relId in it.relIds }
    val matchedStops =
        if (directStops.isNotEmpty()) {
            directStops
        } else {
            collections.stops.filter { stop ->
                isStopCompatible(stop.rank, stop.modeRaw, route.modeRaw) &&
                    rawSegments.any { seg -> minDistanceMetersToPolyline(stop.point, seg) <= STOP_ATTACH_RADIUS_M }
            }
        }
    val orderedStops = orderStopsAlongPolylines(matchedStops, chainedSegments)
    return TransitVectorRouteDetails(
        segments = rawSegments,
        stops = orderedStops,
        operatorName = merged?.operatorName ?: route.operatorName,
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
    val minZoom = TransitOverpassLayer.MIN_ZOOM.toFloat()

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
    val byNameAndRank = HashMap<Pair<String, Int>, MutableList<StopCluster>>()
    for (stop in sorted) {
        val key = stop.name.trim().lowercase() to stop.rank
        val match =
            byNameAndRank[key]?.firstOrNull { cluster ->
                distanceMeters(cluster.lead.point, stop.point) <= STOP_DEDUP_RADIUS_M
            }
        if (match != null) {
            match.memberOsmIds.add(stop.osm)
        } else {
            val cluster = StopCluster(stop)
            clusters += cluster
            byNameAndRank.getOrPut(key) { ArrayList(2) }.add(cluster)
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
        // Overpass `set(id())` returns node IDs sorted numerically, not relation member order,
        // so record membership only and order stops geometrically along route polylines.
        for (nodeId in route.nodeIds) {
            nodeToClusters[nodeId]?.forEach { cluster ->
                cluster.addRoute(route.relId, route.ref, Int.MAX_VALUE)
                matched += cluster
            }
        }
        val segs = route.wayIds.mapNotNull { ways[it]?.takeIf { pts -> pts.size >= 2 } }
        if (segs.isEmpty()) continue
        val nearby = collectNearbyStops(segs, stopGrid)
        for (cluster in nearby) {
            if (cluster in matched) continue
            if (!isStopCompatible(cluster.lead.rank, cluster.lead.mode, route.mode)) continue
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
    stopRank: Int,
    stopMode: String,
    routeMode: String,
): Boolean {
    val routeBucket = modeBucketOf(routeMode)
    val stopBucket = modeBucketOf(stopMode)
    if (stopBucket == routeBucket) return true
    // Multi-modal station complexes (`rank == 1`) may hold trains, subways, light rail, or coach/bus bays.
    return stopRank == 1 && stopMode != "ferry" && routeBucket != "ferry"
}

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

private val CORRIDOR_ROUTE_ORDER =
    Comparator<TransitOverpassRoute> { a, b ->
        val m = modePriority(a.mode).compareTo(modePriority(b.mode))
        if (m != 0) return@Comparator m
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

private fun chainRouteSegments(raw: List<List<GeoPoint>>): List<List<GeoPoint>> {
    val remaining = raw.map { it.toMutableList() }.toMutableList()
    val chains = ArrayList<List<GeoPoint>>()
    while (remaining.isNotEmpty()) {
        val current = remaining.removeAt(0)
        var extended = true
        while (extended && remaining.isNotEmpty()) {
            extended = false
            val curEnd = current.last()
            val curStart = current.first()
            for (i in remaining.indices) {
                val cand = remaining[i]
                when {
                    sameVertex(curEnd, cand.first()) -> {
                        current.addAll(cand.drop(1))
                        remaining.removeAt(i)
                        extended = true
                        break
                    }

                    sameVertex(curEnd, cand.last()) -> {
                        current.addAll(cand.asReversed().drop(1))
                        remaining.removeAt(i)
                        extended = true
                        break
                    }

                    sameVertex(curStart, cand.last()) -> {
                        current.addAll(0, cand.dropLast(1))
                        remaining.removeAt(i)
                        extended = true
                        break
                    }

                    sameVertex(curStart, cand.first()) -> {
                        current.addAll(0, cand.asReversed().dropLast(1))
                        remaining.removeAt(i)
                        extended = true
                        break
                    }
                }
            }
        }
        chains += current
    }
    return chains
}

private fun sameVertex(
    a: GeoPoint,
    b: GeoPoint,
): Boolean = abs(a.lat - b.lat) < 1e-6 && abs(a.lon - b.lon) < 1e-6

private fun orderStopsAlongPolylines(
    stops: List<TransitVectorStop>,
    chains: List<List<GeoPoint>>,
): List<TransitVectorStop> {
    if (stops.size <= 1) return stops
    if (chains.isEmpty()) {
        return stops.sortedWith(compareBy<TransitVectorStop> { it.name }.thenBy { it.osmId.id })
    }
    val chainCumulative =
        chains.map { poly ->
            DoubleArray(poly.size).also { acc ->
                for (i in 1 until poly.size) {
                    acc[i] = acc[i - 1] + distanceMeters(poly[i - 1], poly[i])
                }
            }
        }
    val positions =
        stops.associateWith { stop -> projectOntoPolylines(stop.point, chains, chainCumulative) }
    return stops.sortedWith(
        compareBy<TransitVectorStop> { positions.getValue(it).first }
            .thenBy { positions.getValue(it).second }
            .thenBy { it.name }
            .thenBy { it.osmId.id },
    )
}

private fun projectOntoPolylines(
    point: GeoPoint,
    chains: List<List<GeoPoint>>,
    cumulative: List<DoubleArray>,
): Pair<Int, Double> {
    var bestChain = 0
    var bestAlong = 0.0
    var bestDist = Double.POSITIVE_INFINITY
    val cosLat = cos(point.lat * kotlin.math.PI / 180.0).coerceAtLeast(0.1)
    for (cIdx in chains.indices) {
        val poly = chains[cIdx]
        val acc = cumulative[cIdx]
        for (i in 0 until poly.lastIndex) {
            val a = poly[i]
            val b = poly[i + 1]
            val ax = a.lon * cosLat
            val ay = a.lat
            val bx = b.lon * cosLat
            val by = b.lat
            val px = point.lon * cosLat
            val py = point.lat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq <= 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
            val projLon = a.lon + (b.lon - a.lon) * t
            val projLat = a.lat + (b.lat - a.lat) * t
            val d = distanceMeters(point, GeoPoint(projLat, projLon))
            if (d < bestDist) {
                bestDist = d
                bestChain = cIdx
                val segLen = acc[i + 1] - acc[i]
                bestAlong = acc[i] + segLen * t
            }
        }
    }
    return bestChain to bestAlong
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
