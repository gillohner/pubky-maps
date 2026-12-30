package to.pubky.maps.place

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.degrees
import to.pubky.maps.routing.normalizeHexColor
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** One OpenStreetMap public transport route relation overlapping a 1/64° Overpass grid cell. */
data class TransitOverpassRoute(
    val relId: Long,
    val mode: String,
    val ref: String? = null,
    val colourHex: String? = null,
    val name: String? = null,
    val from: String? = null,
    val to: String? = null,
    val operatorName: String? = null,
    val wayIds: List<Long> = emptyList(),
    val nodeIds: List<Long> = emptyList(),
)

/** One named public transport stop inside a 1/64° Overpass grid cell. */
data class TransitOverpassStop(
    val osm: OsmId,
    val name: String,
    val point: GeoPoint,
    val mode: String,
    val rank: Int,
)

/**
 * Passenger transit routes, member way geometries and named stops loaded from Overpass for one
 * 1/64° [GridCell] outside published `.transit.pmtiles` region packs.
 */
data class TransitOverpassCell(
    val cell: GridCell,
    val routes: List<TransitOverpassRoute>,
    val ways: Map<Long, List<GeoPoint>>,
    val stops: List<TransitOverpassStop>,
) {
    /** Stable synthetic [OsmId] identifying [cell] inside [OverpassCellLayer]. */
    val osm: OsmId get() = OsmId(OsmType.Relation, cellKey(cell))

    internal val centerLat: Double
        get() = (cell.box.south + cell.box.north) / 2.0

    internal val centerLon: Double
        get() = (cell.box.west + cell.box.east) / 2.0

    companion object {
        internal fun cellKey(cell: GridCell): Long = ((cell.x.toLong() + 32_768L) shl 17) or (cell.y.toLong() + 32_768L)
    }
}

/**
 * Overpass JSON `foreach.r` query for passenger transit routes, clipped in-box member ways/nodes,
 * named stations/stops (rail & ferry terminals fetched before bus stops so stations are never
 * truncated out), followed by a `way[highway]` probe and `end` marker.
 */
internal fun overpassTransitQuery(box: GeoBox): String {
    val bbox =
        listOf(
            degrees(box.south, up = false),
            degrees(box.west, up = false),
            degrees(box.north, up = true),
            degrees(box.east, up = true),
        ).joinToString(",")
    return "[out:json][timeout:$QUERY_TIMEOUT_S][bbox:$bbox];" +
        "relation[\"route\"~\"^($TRANSIT_ROUTE_MODES_REGEX)$\"]" +
        "[\"disused\"!=\"yes\"][\"abandoned\"!=\"yes\"][\"access\"!~\"^(no|private)$\"]->.r;" +
        ".r out tags qt $MAX_RELATIONS;" +
        "foreach.r->.ri(" +
        "way(r.ri)($bbox)->.rw;" +
        "node(r.ri)($bbox)->.rn;" +
        "make m id=ri.u(id()),wids=rw.set(id()),nids=rn.set(id());" +
        "out;" +
        ");" +
        "way(r.r)($bbox);" +
        "out geom qt $MAX_WAYS;" +
        "(" +
        "nwr[\"railway\"~\"^(station|halt|tram_stop)$\"];" +
        "nwr[\"amenity\"~\"^(bus_station|ferry_terminal)$\"];" +
        "nwr[\"public_transport\"=\"station\"];" +
        ");" +
        "out center qt $MAX_RAIL_STOPS;" +
        "node[\"highway\"=\"bus_stop\"];" +
        "out qt $MAX_BUS_STOPS;" +
        "way[highway];make $PROBE_TYPE name=count(ways);out;" +
        "make $END_TYPE;out;"
}

/**
 * Parses an Overpass JSON response to [overpassTransitQuery] for [cell], returning `null` if the
 * JSON is malformed or truncated before the [PROBE_TYPE] / [END_TYPE] markers. Complete responses
 * carrying a benign Overpass `remark` alongside both markers are accepted.
 */
internal fun parseOverpassTransit(
    cell: GridCell,
    text: String,
): OverpassCellAnswer<TransitOverpassCell>? {
    val dto =
        try {
            SearchJson.decodeFromString(OverpassTransitEnvelopeDto.serializer(), text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val elements = dto.elements ?: return null
    val rawRoutes = LinkedHashMap<Long, RawTransitRoute>()
    val memberWays = HashMap<Long, MutableList<Long>>()
    val memberNodes = HashMap<Long, MutableList<Long>>()
    val waysById = HashMap<Long, List<GeoPoint>>()
    val stopsById = LinkedHashMap<OsmId, TransitOverpassStop>()
    var roads: Long? = null
    var complete = false

    for (element in elements) {
        when (element.type) {
            END_TYPE -> {
                complete = true
            }

            PROBE_TYPE -> {
                roads = element.tags["name"]?.trim()?.toLongOrNull()
            }

            "m" -> {
                val relId =
                    element.tags["id"]
                        ?.trim()
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L } ?: continue
                parsePositiveIdList(element.tags["wids"]).takeIf { it.isNotEmpty() }?.let { ids ->
                    memberWays.getOrPut(relId) { ArrayList(ids.size) }.addAll(ids)
                }
                parsePositiveIdList(element.tags["nids"]).takeIf { it.isNotEmpty() }?.let { ids ->
                    memberNodes.getOrPut(relId) { ArrayList(ids.size) }.addAll(ids)
                }
            }

            "relation" -> {
                val id = element.id?.takeIf { it > 0L } ?: continue
                val mode = normalizedTransitRouteMode(element.tags["route"])
                if (mode != null && !isExcludedTransitRoute(element.tags, mode) && id !in rawRoutes) {
                    rawRoutes[id] =
                        RawTransitRoute(
                            relId = id,
                            mode = mode,
                            ref = cleanTransitTag(element.tags["ref"], MAX_TRANSIT_REF_LEN),
                            colourHex = normalizeOsmColourHex(element.tags["colour"] ?: element.tags["color"]),
                            name = cleanTransitTag(element.tags["name"], MAX_TRANSIT_TAG_LEN),
                            from = cleanTransitTag(element.tags["from"], MAX_TRANSIT_TAG_LEN),
                            to = cleanTransitTag(element.tags["to"], MAX_TRANSIT_TAG_LEN),
                            operatorName = cleanTransitTag(element.tags["operator"], MAX_TRANSIT_TAG_LEN),
                        )
                }
                parseTransitStopElement(OsmType.Relation, id, element)?.let { stop ->
                    if (stop.osm !in stopsById) stopsById[stop.osm] = stop
                }
            }

            "way" -> {
                val id = element.id?.takeIf { it > 0L } ?: continue
                if (!isNonRouteWay(element.tags) && element.geometry.size >= 2 && id !in waysById) {
                    val pts =
                        element.geometry.mapNotNull { pt ->
                            val lat = pt.lat ?: return@mapNotNull null
                            val lon = pt.lon ?: return@mapNotNull null
                            geoPointOrNull(lat, lon)
                        }
                    if (pts.size >= 2) waysById[id] = pts
                }
                parseTransitStopElement(OsmType.Way, id, element)?.let { stop ->
                    if (stop.osm !in stopsById) stopsById[stop.osm] = stop
                }
            }

            "node" -> {
                val id = element.id?.takeIf { it > 0L } ?: continue
                parseTransitStopElement(OsmType.Node, id, element)?.let { stop ->
                    if (stop.osm !in stopsById) stopsById[stop.osm] = stop
                }
            }
        }
    }
    val probed = roads ?: return null
    if (!complete) return null

    val routes = ArrayList<TransitOverpassRoute>(rawRoutes.size)
    val usedWays = LinkedHashMap<Long, List<GeoPoint>>()
    for (raw in rawRoutes.values) {
        val wids = memberWays[raw.relId].orEmpty().distinct().filter { it in waysById }
        if (wids.isEmpty()) continue
        for (wid in wids) {
            if (wid !in usedWays) {
                waysById[wid]?.let { pts -> usedWays[wid] = pts }
            }
        }
        val nids = memberNodes[raw.relId].orEmpty().distinct()
        routes +=
            TransitOverpassRoute(
                relId = raw.relId,
                mode = raw.mode,
                ref = raw.ref,
                colourHex = raw.colourHex,
                name = raw.name,
                from = raw.from,
                to = raw.to,
                operatorName = raw.operatorName,
                wayIds = wids,
                nodeIds = nids,
            )
    }
    val stops = stopsById.values.toList()
    val cells = if (routes.isEmpty() && stops.isEmpty()) emptyList() else listOf(TransitOverpassCell(cell, routes, usedWays, stops))
    return OverpassCellAnswer(cells, mapped = probed > 0L)
}

/** Ordered stop list fetched on demand from Overpass for one tapped route relation. */
data class TransitOverpassRouteStops(
    val relId: Long,
    val operatorName: String? = null,
    val stops: List<TransitOverpassStop> = emptyList(),
)

/** Result of loading a tapped Overpass route's own ordered stop list. */
sealed interface TransitRouteStopsResult {
    data class Loaded(
        val stops: TransitOverpassRouteStops,
    ) : TransitRouteStopsResult

    data object Failed : TransitRouteStopsResult

    data object Offline : TransitRouteStopsResult
}

internal data class OverpassRelationAnswer(
    val found: Boolean,
    val stops: TransitOverpassRouteStops?,
)

/** Overpass query for one tapped route relation and its node members in exact relation order. */
internal fun overpassTransitRelationQuery(relId: Long): String =
    "[out:json][timeout:$QUERY_TIMEOUT_S];relation($relId);out body;node(r);out body;"

/**
 * Parses an Overpass response to [overpassTransitRelationQuery]: keeps node members with role
 * `stop*` in relation order, or node members with role `platform*` when a line has none or fewer
 * `stop*` nodes than `platform*` nodes (skipping way/relation platforms), and collapses
 * consecutive duplicate stop names into one row while allowing ring lines to end with their first
 * stop. Returns `null` on invalid JSON or Overpass `remark` errors.
 */
internal fun parseOverpassTransitRelation(
    relId: Long,
    text: String,
): OverpassRelationAnswer? {
    val dto =
        try {
            SearchJson.decodeFromString(OverpassTransitEnvelopeDto.serializer(), text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    if (!dto.remark.isNullOrBlank()) return null
    val elements = dto.elements ?: return null

    var relation: OverpassTransitElementDto? = null
    val nodesById = HashMap<Long, OverpassTransitElementDto>()
    for (element in elements) {
        when (element.type) {
            "relation" -> if (element.id == relId && relation == null) relation = element
            "node" -> element.id?.takeIf { it > 0L }?.let { id -> if (id !in nodesById) nodesById[id] = element }
        }
    }
    val rel = relation ?: return OverpassRelationAnswer(found = false, stops = null)
    val routeMode = normalizedTransitRouteMode(rel.tags["route"]) ?: "train"
    val operatorName = cleanTransitTag(rel.tags["operator"], MAX_TRANSIT_TAG_LEN)

    val stopNodes = ArrayList<TransitOverpassStop>()
    val platformNodes = ArrayList<TransitOverpassStop>()
    for (member in rel.members) {
        if (member.type != "node") continue
        val nodeId = member.ref?.takeIf { it > 0L } ?: continue
        val role = member.role.trim().lowercase()
        val isStop = role.startsWith("stop")
        val isPlatform = role.startsWith("platform")
        if (!isStop && !isPlatform) continue

        val node = nodesById[nodeId] ?: continue
        val stop = parseRelationMemberStop(nodeId, node, routeMode) ?: continue
        if (isStop) stopNodes += stop else platformNodes += stop
    }

    val picked = if (stopNodes.isEmpty() || stopNodes.size < platformNodes.size) platformNodes else stopNodes
    val deduped = ArrayList<TransitOverpassStop>(picked.size)
    for (stop in picked) {
        val prev = deduped.lastOrNull()
        if (prev != null && prev.name.equals(stop.name, ignoreCase = true)) continue
        deduped += stop
    }
    return OverpassRelationAnswer(
        found = true,
        stops = TransitOverpassRouteStops(relId = relId, operatorName = operatorName, stops = deduped),
    )
}

/** Where passenger transit data for a 1/64° Overpass cell comes from. */
fun interface TransitOverpassSource {
    suspend fun transitIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<TransitOverpassCell>>
}

/** Where the ordered stop list of one tapped Overpass transit relation comes from. */
fun interface TransitOverpassRelationSource {
    suspend fun routeStops(
        servers: List<String>,
        relId: Long,
        nearBox: GeoBox,
    ): SourceAnswer<TransitOverpassRouteStops>
}

/** Overpass over HTTP for transit fallback: asks [servers] in order per 1/64° grid cell and tapped relation. */
class OverpassTransit(
    private val client: HttpClient,
    clock: Clock = Clock.System,
    private val fallback: ServerFallback = ServerFallback(clock, backOffOnFailure = true),
) : TransitOverpassSource,
    TransitOverpassRelationSource {
    override suspend fun transitIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<TransitOverpassCell>> {
        val cell = gridCellOf((box.south + box.north) / 2.0, (box.west + box.east) / 2.0)
        return fetchOverpassCell(client, fallback, servers, box, overpassTransitQuery(box), QUERY_TIMEOUT_S) { text ->
            parseOverpassTransit(cell, text)
        }
    }

    override suspend fun routeStops(
        servers: List<String>,
        relId: Long,
        nearBox: GeoBox,
    ): SourceAnswer<TransitOverpassRouteStops> {
        if (relId <= 0L) return SourceAnswer.Answered(TransitOverpassRouteStops(relId), "")
        return fetchOverpassWithFallback(
            client = client,
            fallback = fallback,
            servers = servers,
            box = nearBox,
            query = overpassTransitRelationQuery(relId),
            timeoutSeconds = QUERY_TIMEOUT_S,
            onAllUnmapped = null,
        ) { text ->
            val parsed = parseOverpassTransitRelation(relId, text) ?: return@fetchOverpassWithFallback null
            if (!parsed.found) throw OverpassCellUnmapped()
            parsed.stops ?: TransitOverpassRouteStops(relId)
        }
    }
}

/** What the map draws of the Overpass fallback transit layer. */
typealias TransitOverpassLayerState = CellLayerState<TransitOverpassCell>

/**
 * Runs the map's `z14+` Overpass passenger transit fallback outside published `.transit.pmtiles`
 * region packs: asks Overpass per 1/64° cell online and caches up to [MAX_CELLS] cells (and
 * on-demand tapped relation stop lists) for [maxAge] in memory and optional disk caches. Call it on
 * the main thread.
 */
class TransitOverpassLayer internal constructor(
    private val source: TransitOverpassSource,
    scope: CoroutineScope,
    health: ServiceHealth? = null,
    private val clock: Clock = Clock.System,
    private val maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
    private val retryAfter: Duration = 1.minutes,
    private val maxCells: Int = MAX_CELLS,
    diskCache: OverpassCellCache<TransitOverpassCell>? = null,
    private val routeDiskCache: OverpassEntryCache<Long, TransitOverpassRouteStops>? = null,
    private val relationSource: TransitOverpassRelationSource? = source as? TransitOverpassRelationSource,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val requestMutex: Mutex? = null,
    private val onTryAgain: (suspend () -> Unit)? = null,
) {
    constructor(
        source: TransitOverpassSource,
        scope: CoroutineScope,
        health: ServiceHealth? = null,
        clock: Clock = Clock.System,
        maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
        retryAfter: Duration = 1.minutes,
        maxCells: Int = MAX_CELLS,
        io: CoroutineDispatcher = Dispatchers.IO,
        requestMutex: Mutex? = null,
        onTryAgain: (suspend () -> Unit)? = null,
    ) : this(
        source = source,
        scope = scope,
        health = health,
        clock = clock,
        maxAge = maxAge,
        retryAfter = retryAfter,
        maxCells = maxCells,
        diskCache = null,
        routeDiskCache = null,
        relationSource = source as? TransitOverpassRelationSource,
        io = io,
        requestMutex = requestMutex,
        onTryAgain = onTryAgain,
    )

    private class KeptRouteStops(
        val value: TransitOverpassRouteStops,
        val at: Instant,
    )

    private class RouteFailure(
        val times: Int,
        val at: Instant,
    )

    private val keptRoutes = LinkedHashMap<Long, KeptRouteStops>()
    private val failedRoutes = HashMap<Long, RouteFailure>()

    private val delegate =
        OverpassCellLayer(
            servicePart = ServicePart.MapLayers,
            fetch = { servers, box -> source.transitIn(servers, box) },
            scope = scope,
            health = health,
            clock = clock,
            maxAge = maxAge,
            retryAfter = retryAfter,
            maxCells = maxCells,
            minZoom = MIN_ZOOM,
            diskCache = diskCache,
            io = io,
            osmOf = { it.osm },
            latOf = { it.centerLat },
            lonOf = { it.centerLon },
            detailFactsOf = { emptyMap() },
            requestMutex = requestMutex,
            onTryAgain = onTryAgain,
        )

    val state: StateFlow<TransitOverpassLayerState> get() = delegate.state

    /** Retries any failed cells in the current view; returns false when offline or none failed. */
    fun tryAgain(): Boolean = delegate.tryAgain()

    /** The camera rested on [view] at [zoom] with Overpass transit active; [servers] is Overpass. */
    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        servers: List<String>,
        online: Boolean = true,
    ) = delegate.onCameraIdle(view, zoom, servers, online)

    /** Stops drawing and asking; cached cells and route stops stay in memory and on disk. */
    fun hide() {
        failedRoutes.clear()
        delegate.hide()
    }

    /**
     * Loads the ordered stop list of tapped Overpass route [relId] from memory, 7-day disk cache,
     * or online via Overpass under [requestMutex], respecting backoff cooldowns and Offline mode.
     */
    suspend fun loadRouteStops(
        relId: Long,
        nearBox: GeoBox,
        servers: List<String>,
        online: Boolean = true,
        forceRetry: Boolean = false,
    ): TransitRouteStopsResult {
        if (relId <= 0L) return TransitRouteStopsResult.Loaded(TransitOverpassRouteStops(relId))
        val now = clock.now()
        keptRoutes[relId]?.takeIf { now - it.at < maxAge }?.let { hit ->
            keptRoutes.remove(relId)
            keptRoutes[relId] = hit
            return TransitRouteStopsResult.Loaded(hit.value)
        }
        val disk = routeDiskCache
        if (disk != null) {
            val cached =
                withContext(io) {
                    try {
                        disk.read(relId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            if (cached != null && now - cached.fetchedAt < maxAge) {
                keepRouteStops(relId, cached.value, cached.fetchedAt)
                return TransitRouteStopsResult.Loaded(cached.value)
            }
        }
        if (!online) return TransitRouteStopsResult.Offline
        if (!forceRetry) {
            val failed = failedRoutes[relId]
            if (failed != null) {
                val backoff = exponentialBackoff(failed.times, retryAfter, OverpassCellLayer.DEFAULT_MAX_RETRY_AFTER)
                if (now - failed.at < backoff) return TransitRouteStopsResult.Failed
            }
        } else {
            failedRoutes.remove(relId)
            onTryAgain?.invoke()
        }
        val relSource = relationSource
        if (relSource == null || servers.isEmpty()) {
            recordRouteFailure(relId)
            return TransitRouteStopsResult.Failed
        }
        val answer =
            try {
                requestMutex?.withLock { relSource.routeStops(servers, relId, nearBox) }
                    ?: relSource.routeStops(servers, relId, nearBox)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                SourceAnswer.Unreachable
            }
        return when (answer) {
            is SourceAnswer.Answered -> {
                failedRoutes.remove(relId)
                val fetchedAt = clock.now()
                keepRouteStops(relId, answer.value, fetchedAt)
                if (disk != null) {
                    withContext(io) {
                        try {
                            disk.write(relId, answer.value, fetchedAt, fetchedAt - maxAge)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                        }
                    }
                }
                TransitRouteStopsResult.Loaded(answer.value)
            }

            SourceAnswer.Unreachable -> {
                recordRouteFailure(relId)
                TransitRouteStopsResult.Failed
            }
        }
    }

    private fun keepRouteStops(
        relId: Long,
        stops: TransitOverpassRouteStops,
        at: Instant,
    ) {
        keptRoutes.remove(relId)
        keptRoutes[relId] = KeptRouteStops(stops, at)
        while (keptRoutes.size > maxCells) {
            val eldest = keptRoutes.keys.firstOrNull() ?: break
            keptRoutes.remove(eldest)
        }
    }

    private fun recordRouteFailure(relId: Long) {
        val prev = failedRoutes[relId]
        failedRoutes[relId] = RouteFailure(times = (prev?.times ?: 0) + 1, at = clock.now())
    }

    companion object {
        const val MIN_ZOOM = 14.0
        const val MAX_CELLS = OverpassCellLayer.DEFAULT_MAX_CELLS
    }
}

/** Normalizes OSM `colour` strings (`#RGB`, `#RRGGBB`, or standard CSS colour names) to `#rrggbb`. */
internal fun normalizeOsmColourHex(raw: String?): String? {
    val token =
        raw
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() } ?: return null
    normalizeHexColor(token)?.let { return "#$it" }
    val bare = token.removePrefix("#")
    if (bare.length == 3 && bare.all { it in '0'..'9' || it in 'a'..'f' }) {
        return buildString(7) {
            append('#')
            for (c in bare) {
                append(c)
                append(c)
            }
        }
    }
    return CSS_COLORS[token]
}

private data class RawTransitRoute(
    val relId: Long,
    val mode: String,
    val ref: String?,
    val colourHex: String?,
    val name: String?,
    val from: String?,
    val to: String?,
    val operatorName: String?,
)

internal fun normalizedTransitRouteMode(raw: String?): String? =
    when (raw?.trim()?.lowercase()) {
        "train", "light_rail", "monorail", "subway", "tram", "bus", "trolleybus", "ferry" -> raw.trim().lowercase()
        else -> null
    }

private fun isExcludedTransitRoute(
    tags: Map<String, String>,
    mode: String,
): Boolean {
    if (tags["disused"] == "yes" || tags["abandoned"] == "yes") return true
    val access = tags["access"]?.trim()?.lowercase()
    if (access == "no" || access == "private") return true
    if (mode == "bus" || mode == "trolleybus") {
        val bus = tags["bus"]?.trim()?.lowercase()
        val coach = tags["coach"]?.trim()?.lowercase()
        val service = tags["service"]?.trim()?.lowercase()
        if (bus == "coach" || coach == "yes" || service == "coach") return true
    }
    return false
}

private fun parseTransitStopElement(
    osmType: OsmType,
    id: Long,
    element: OverpassTransitElementDto,
): TransitOverpassStop? {
    val tags = element.tags
    if (isDisusedTransitTags(tags)) return null
    val name = cleanTransitTag(tags["name"], MAX_TRANSIT_TAG_LEN) ?: return null
    val lat = (if (osmType == OsmType.Node) element.lat else element.center?.lat) ?: return null
    val lon = (if (osmType == OsmType.Node) element.lon else element.center?.lon) ?: return null
    val point = geoPointOrNull(lat, lon) ?: return null
    val railway = tags["railway"]?.trim()?.lowercase()
    val amenity = tags["amenity"]?.trim()?.lowercase()
    val publicTransport = tags["public_transport"]?.trim()?.lowercase()
    val highway = tags["highway"]?.trim()?.lowercase()
    val station = tags["station"]?.trim()?.lowercase()

    val (rank, mode) =
        when {
            railway == "station" ||
                railway == "halt" ||
                publicTransport == "station" ||
                amenity == "ferry_terminal" ||
                amenity == "bus_station" -> {
                val m =
                    when {
                        amenity == "ferry_terminal" || (tags["ferry"] == "yes" && railway == null && amenity != "bus_station") -> "ferry"
                        station == "subway" || tags["subway"] == "yes" -> "subway"
                        station == "tram" || tags["tram"] == "yes" -> "tram"
                        amenity == "bus_station" -> "bus"
                        else -> "train"
                    }
                1 to m
            }

            railway == "tram_stop" -> {
                2 to "tram"
            }

            highway == "bus_stop" -> {
                3 to "bus"
            }

            else -> {
                return null
            }
        }
    return TransitOverpassStop(
        osm = OsmId(osmType, id),
        name = name,
        point = point,
        mode = mode,
        rank = rank,
    )
}

private fun parseRelationMemberStop(
    nodeId: Long,
    node: OverpassTransitElementDto,
    routeMode: String,
): TransitOverpassStop? {
    parseTransitStopElement(OsmType.Node, nodeId, node)?.let { return it }
    val tags = node.tags
    if (isDisusedTransitTags(tags)) return null
    val name = cleanTransitTag(tags["name"], MAX_TRANSIT_TAG_LEN) ?: return null
    val lat = node.lat ?: return null
    val lon = node.lon ?: return null
    val point = geoPointOrNull(lat, lon) ?: return null
    val mode = inferredRelationStopMode(tags, routeMode)
    val rank = defaultStopRankForMode(mode)
    return TransitOverpassStop(
        osm = OsmId(OsmType.Node, nodeId),
        name = name,
        point = point,
        mode = mode,
        rank = rank,
    )
}

private fun isDisusedTransitTags(tags: Map<String, String>): Boolean {
    if (tags["disused"] == "yes" || tags["abandoned"] == "yes") return true
    val station = tags["station"]?.trim()?.lowercase()
    return station == "disused" || station == "abandoned"
}

private fun inferredRelationStopMode(
    tags: Map<String, String>,
    fallbackMode: String,
): String {
    val amenity = tags["amenity"]?.trim()?.lowercase()
    val station = tags["station"]?.trim()?.lowercase()
    return when {
        amenity == "ferry_terminal" || tags["ferry"] == "yes" -> "ferry"
        station == "subway" || tags["subway"] == "yes" -> "subway"
        station == "tram" || tags["tram"] == "yes" -> "tram"
        amenity == "bus_station" || tags["bus"] == "yes" || tags["trolleybus"] == "yes" -> "bus"
        tags["train"] == "yes" || tags["light_rail"] == "yes" || tags["monorail"] == "yes" -> "train"
        else -> fallbackMode
    }
}

private fun defaultStopRankForMode(mode: String): Int =
    when (mode.lowercase()) {
        "tram" -> 2
        "bus", "trolleybus" -> 3
        else -> 1
    }

private fun isNonRouteWay(tags: Map<String, String>): Boolean {
    val pt = tags["public_transport"]?.trim()?.lowercase()
    if (pt == "platform" || pt == "station") return true
    val railway = tags["railway"]?.trim()?.lowercase()
    if (railway == "platform" || railway == "station" || railway == "halt") return true
    val highway = tags["highway"]?.trim()?.lowercase()
    if (highway == "platform") return true
    val amenity = tags["amenity"]?.trim()?.lowercase()
    if (amenity == "bus_station" || amenity == "ferry_terminal") return true
    val building = tags["building"]?.trim()?.lowercase()
    val isTrackOrRoad = railway in TRACK_RAILWAY_VALUES || (!highway.isNullOrEmpty() && highway != "platform")
    return !building.isNullOrEmpty() && building != "no" && !isTrackOrRoad
}

private val TRACK_RAILWAY_VALUES =
    setOf("rail", "light_rail", "monorail", "subway", "tram", "narrow_gauge", "funicular", "miniature")

private fun parsePositiveIdList(raw: String?): List<Long> {
    if (raw.isNullOrBlank()) return emptyList()
    return raw.split(';').mapNotNull { token -> token.trim().toLongOrNull()?.takeIf { it > 0L } }
}

internal fun cleanTransitTag(
    raw: String?,
    maxLen: Int = MAX_TRANSIT_TAG_LEN,
): String? = raw?.trim()?.takeIf { it.isNotEmpty() }?.take(maxLen)

internal const val MAX_TRANSIT_REF_LEN = 32
internal const val MAX_TRANSIT_TAG_LEN = 160

@Serializable
private data class OverpassTransitEnvelopeDto(
    val elements: List<OverpassTransitElementDto>? = null,
    val remark: String? = null,
)

@Serializable
private data class OverpassTransitElementDto(
    val type: String = "",
    val id: Long? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val center: OverpassTransitPointDto? = null,
    val geometry: List<OverpassTransitPointDto> = emptyList(),
    val members: List<OverpassRelationMemberDto> = emptyList(),
    val tags: Map<String, String> = emptyMap(),
)

@Serializable
private data class OverpassRelationMemberDto(
    val type: String = "",
    val ref: Long? = null,
    val role: String = "",
)

@Serializable
private data class OverpassTransitPointDto(
    val lat: Double? = null,
    val lon: Double? = null,
)

private const val TRANSIT_ROUTE_MODES_REGEX = "train|light_rail|monorail|subway|tram|bus|trolleybus|ferry"
private const val QUERY_TIMEOUT_S = 20
private const val MAX_RELATIONS = 500
private const val MAX_WAYS = 1500
private const val MAX_RAIL_STOPS = 300
private const val MAX_BUS_STOPS = 500
private const val PROBE_TYPE = "probe"
private const val END_TYPE = "end"

// CSS Color Module Level 4 named colours so OSM colour="red", "darkblue", etc. keep their hue.
private val CSS_COLORS =
    mapOf(
        "aliceblue" to "#f0f8ff",
        "antiquewhite" to "#faebd7",
        "aqua" to "#00ffff",
        "aquamarine" to "#7fffd4",
        "azure" to "#f0ffff",
        "beige" to "#f5f5dc",
        "bisque" to "#ffe4c4",
        "black" to "#000000",
        "blanchedalmond" to "#ffebcd",
        "blue" to "#0000ff",
        "blueviolet" to "#8a2be2",
        "brown" to "#a52a2a",
        "burlywood" to "#deb887",
        "cadetblue" to "#5f9ea0",
        "chartreuse" to "#7fff00",
        "chocolate" to "#d2691e",
        "coral" to "#ff7f50",
        "cornflowerblue" to "#6495ed",
        "cornsilk" to "#fff8dc",
        "crimson" to "#dc143c",
        "cyan" to "#00ffff",
        "darkblue" to "#00008b",
        "darkcyan" to "#008b8b",
        "darkgoldenrod" to "#b8860b",
        "darkgray" to "#a9a9a9",
        "darkgreen" to "#006400",
        "darkgrey" to "#a9a9a9",
        "darkkhaki" to "#bdb76b",
        "darkmagenta" to "#8b008b",
        "darkolivegreen" to "#556b2f",
        "darkorange" to "#ff8c00",
        "darkorchid" to "#9932cc",
        "darkred" to "#8b0000",
        "darksalmon" to "#e9967a",
        "darkseagreen" to "#8fbc8f",
        "darkslateblue" to "#483d8b",
        "darkslategray" to "#2f4f4f",
        "darkslategrey" to "#2f4f4f",
        "darkturquoise" to "#00ced1",
        "darkviolet" to "#9400d3",
        "deeppink" to "#ff1493",
        "deepskyblue" to "#00bfff",
        "dimgray" to "#696969",
        "dimgrey" to "#696969",
        "dodgerblue" to "#1e90ff",
        "firebrick" to "#b22222",
        "floralwhite" to "#fffaf0",
        "forestgreen" to "#228b22",
        "fuchsia" to "#ff00ff",
        "gainsboro" to "#dcdcdc",
        "ghostwhite" to "#f8f8ff",
        "gold" to "#ffd700",
        "goldenrod" to "#daa520",
        "gray" to "#808080",
        "green" to "#008000",
        "greenyellow" to "#adff2f",
        "grey" to "#808080",
        "honeydew" to "#f0fff0",
        "hotpink" to "#ff69b4",
        "indianred" to "#cd5c5c",
        "indigo" to "#4b0082",
        "ivory" to "#fffff0",
        "khaki" to "#f0e68c",
        "lavender" to "#e6e6fa",
        "lavenderblush" to "#fff0f5",
        "lawngreen" to "#7cfc00",
        "lemonchiffon" to "#fffacd",
        "lightblue" to "#add8e6",
        "lightcoral" to "#f08080",
        "lightcyan" to "#e0ffff",
        "lightgoldenrodyellow" to "#fafad2",
        "lightgray" to "#d3d3d3",
        "lightgreen" to "#90ee90",
        "lightgrey" to "#d3d3d3",
        "lightpink" to "#ffb6c1",
        "lightsalmon" to "#ffa07a",
        "lightseagreen" to "#20b2aa",
        "lightskyblue" to "#87cefa",
        "lightslategray" to "#778899",
        "lightslategrey" to "#778899",
        "lightsteelblue" to "#b0c4de",
        "lightyellow" to "#ffffe0",
        "lime" to "#00ff00",
        "limegreen" to "#32cd32",
        "linen" to "#faf0e6",
        "magenta" to "#ff00ff",
        "maroon" to "#800000",
        "mediumaquamarine" to "#66cdaa",
        "mediumblue" to "#0000cd",
        "mediumorchid" to "#ba55d3",
        "mediumpurple" to "#9370db",
        "mediumseagreen" to "#3cb371",
        "mediumslateblue" to "#7b68ee",
        "mediumspringgreen" to "#00fa9a",
        "mediumturquoise" to "#48d1cc",
        "mediumvioletred" to "#c71585",
        "midnightblue" to "#191970",
        "mintcream" to "#f5fffa",
        "mistyrose" to "#ffe4e1",
        "moccasin" to "#ffe4b5",
        "navajowhite" to "#ffdead",
        "navy" to "#000080",
        "oldlace" to "#fdf5e6",
        "olive" to "#808000",
        "olivedrab" to "#6b8e23",
        "orange" to "#ffa500",
        "orangered" to "#ff4500",
        "orchid" to "#da70d6",
        "palegoldenrod" to "#eee8aa",
        "palegreen" to "#98fb98",
        "paleturquoise" to "#afeeee",
        "palevioletred" to "#db7093",
        "papayawhip" to "#ffefd5",
        "peachpuff" to "#ffdab9",
        "peru" to "#cd853f",
        "pink" to "#ffc0cb",
        "plum" to "#dda0dd",
        "powderblue" to "#b0e0e6",
        "purple" to "#800080",
        "rebeccapurple" to "#663399",
        "red" to "#ff0000",
        "rosybrown" to "#bc8f8f",
        "royalblue" to "#4169e1",
        "saddlebrown" to "#8b4513",
        "salmon" to "#fa8072",
        "sandybrown" to "#f4a460",
        "seagreen" to "#2e8b57",
        "seashell" to "#fff5ee",
        "sienna" to "#a0522d",
        "silver" to "#c0c0c0",
        "skyblue" to "#87ceeb",
        "slateblue" to "#6a5acd",
        "slategray" to "#708090",
        "slategrey" to "#708090",
        "snow" to "#fffafa",
        "springgreen" to "#00ff7f",
        "steelblue" to "#4682b4",
        "tan" to "#d2b48c",
        "teal" to "#008080",
        "thistle" to "#d8bfd8",
        "tomato" to "#ff6347",
        "turquoise" to "#40e0d0",
        "violet" to "#ee82ee",
        "wheat" to "#f5deb3",
        "white" to "#ffffff",
        "whitesmoke" to "#f5f5f5",
        "yellow" to "#ffff00",
        "yellowgreen" to "#9acd32",
    )
