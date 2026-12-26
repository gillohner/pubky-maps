package to.pubky.maps.place

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.degrees
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** An OpenStreetMap trail (`way["sac_scale"]`) with its geometry and difficulty details. */
data class TrailWay(
    val osm: OsmId,
    val points: List<GeoPoint>,
    val name: String?,
    val sacScale: SacScale,
    val trailVisibility: String? = null,
    val surface: String? = null,
) {
    /** A point on the trail (its middle vertex) used for cell caching and fallback place opening. */
    val center: GeoPoint get() = points[points.size / 2]

    /** Opens this trail on its OpenStreetMap place page, at [at] when tapped on a point of the line. */
    fun toPlaceRef(at: GeoPoint? = null): PlaceRef =
        PlaceRef(
            uri = osm.url,
            name = name ?: sacScale.title,
            point = at ?: center,
            osm = osm,
            category = sacScale.title,
            source = PlaceSource.Map,
        )

    /** OpenStreetMap tag map kept for [PlacePageController] Details when Pinakes has no facts. */
    fun toDetailFacts(): Map<String, String> =
        buildMap {
            put("sac_scale", sacScale.osmValue)
            trailVisibility?.let { put("trail_visibility", it) }
            surface?.let { put("surface", it) }
        }
}

/**
 * Overpass JSON query for `way["sac_scale"]` geometries in [box], followed by a `way[highway]`
 * probe (so regional endpoints without a map of the cell hand over) and an `end` marker.
 */
internal fun overpassTrailsQuery(box: GeoBox): String {
    val bbox =
        listOf(
            degrees(box.south, up = false),
            degrees(box.west, up = false),
            degrees(box.north, up = true),
            degrees(box.east, up = true),
        ).joinToString(",")
    return "[out:json][timeout:$QUERY_TIMEOUT_S][bbox:$bbox];" +
        "way[\"sac_scale\"];" +
        "out geom qt $MAX_TRAILS;" +
        "way[highway];make $PROBE_TYPE name=count(ways);out;make $END_TYPE;out;"
}

/**
 * Parses an Overpass JSON answer to [overpassTrailsQuery], keeping every valid `way` with a
 * known `sac_scale` and at least two valid geometry points, deduplicated by element. Returns null
 * when the JSON cannot be parsed or lacks the [PROBE_TYPE] or [END_TYPE] marker.
 */
internal fun parseOverpassTrails(text: String): OverpassCellAnswer<TrailWay>? {
    val dto =
        try {
            SearchJson.decodeFromString(OverpassTrailsEnvelopeDto.serializer(), text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val trails = ArrayList<TrailWay>()
    val seen = HashSet<OsmId>()
    var roads: Long? = null
    var complete = false
    for (element in dto.elements) {
        when (element.type) {
            END_TYPE -> {
                complete = true
            }

            PROBE_TYPE -> {
                roads = element.tags["name"]?.trim()?.toLongOrNull()
            }

            "way" -> {
                val id = element.id?.takeIf { it > 0 } ?: continue
                val sacScale = OsmDetails.sacScaleOf(element.tags["sac_scale"]) ?: continue
                val points =
                    element.geometry.mapNotNull { point ->
                        val lat = point.lat ?: return@mapNotNull null
                        val lon = point.lon ?: return@mapNotNull null
                        geoPointOrNull(lat, lon)
                    }
                if (points.size < 2) continue
                val osm = OsmId(OsmType.Way, id)
                if (seen.add(osm)) {
                    trails +=
                        TrailWay(
                            osm = osm,
                            points = points,
                            name = element.tags["name"]?.trim()?.ifEmpty { null },
                            sacScale = sacScale,
                            trailVisibility = element.tags["trail_visibility"]?.trim()?.ifEmpty { null },
                            surface = element.tags["surface"]?.trim()?.ifEmpty { null },
                        )
                }
            }
        }
    }
    val probed = roads ?: return null
    return OverpassCellAnswer(trails, mapped = probed > 0).takeIf { complete }
}

/** Where trail conditions (`sac_scale` ways) in a 1/64° cell come from. */
fun interface TrailConditionsSource {
    suspend fun trailsIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<TrailWay>>
}

/** Overpass over HTTP for trail conditions: asks [servers] in order per 1/64° grid cell. */
class OverpassTrailConditions(
    private val client: HttpClient,
    clock: Clock = Clock.System,
    private val fallback: ServerFallback = ServerFallback(clock, backOffOnFailure = true),
) : TrailConditionsSource {
    override suspend fun trailsIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<TrailWay>> =
        fetchOverpassCell(client, fallback, servers, box, overpassTrailsQuery(box), QUERY_TIMEOUT_S) { text ->
            parseOverpassTrails(text)
        }
}

/** What the map draws of the trail conditions layer. */
typealias TrailConditionsLayerState = CellLayerState<TrailWay>

/**
 * Runs the map's trail conditions layer: asks Overpass per 1/64° cell at [MIN_ZOOM] or closer
 * online and caches up to [MAX_CELLS] cells for [maxAge] in memory and optional [diskCache]. Kept
 * trails also supply [detailsOf] when a tapped trail's card lacks OpenStreetMap details. Call it on
 * the main thread.
 */
class TrailConditionsLayer internal constructor(
    private val source: TrailConditionsSource,
    scope: CoroutineScope,
    health: ServiceHealth? = null,
    clock: Clock = Clock.System,
    maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
    retryAfter: Duration = 1.minutes,
    maxCells: Int = MAX_CELLS,
    diskCache: OverpassCellCache<TrailWay>? = null,
    io: CoroutineDispatcher = Dispatchers.IO,
    requestMutex: Mutex? = null,
    onTryAgain: (suspend () -> Unit)? = null,
) : KeptPlaceDetails {
    constructor(
        source: TrailConditionsSource,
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
        io = io,
        requestMutex = requestMutex,
        onTryAgain = onTryAgain,
    )

    private val runner =
        OverpassCellLayer(
            servicePart = ServicePart.TrailConditions,
            fetch = source::trailsIn,
            scope = scope,
            health = health,
            clock = clock,
            maxAge = maxAge,
            retryAfter = retryAfter,
            maxCells = maxCells,
            minZoom = MIN_ZOOM,
            maxViewCells = MAX_VIEW_CELLS,
            diskCache = diskCache,
            io = io,
            osmOf = TrailWay::osm,
            latOf = { it.center.lat },
            lonOf = { it.center.lon },
            detailFactsOf = TrailWay::toDetailFacts,
            requestMutex = requestMutex,
            onTryAgain = onTryAgain,
        )

    val state: StateFlow<TrailConditionsLayerState> get() = runner.state

    fun tryAgain(): Boolean = runner.tryAgain()

    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        servers: List<String>,
        online: Boolean = true,
    ) = runner.onCameraIdle(view, zoom, servers, online)

    fun hide() = runner.hide()

    override fun detailsOf(osm: OsmId): KeptDetails? = runner.detailsOf(osm)

    companion object {
        const val MIN_ZOOM = 14.0
        const val MAX_CELLS = OverpassCellLayer.DEFAULT_MAX_CELLS
        const val MAX_VIEW_CELLS = OverpassCellLayer.DEFAULT_MAX_VIEW_CELLS
    }
}

@Serializable
private data class OverpassTrailsEnvelopeDto(
    val elements: List<OverpassTrailElementDto> = emptyList(),
)

@Serializable
private data class OverpassTrailElementDto(
    val type: String? = null,
    val id: Long? = null,
    val geometry: List<OverpassTrailPointDto> = emptyList(),
    val tags: Map<String, String> = emptyMap(),
)

@Serializable
private data class OverpassTrailPointDto(
    val lat: Double? = null,
    val lon: Double? = null,
)

private const val QUERY_TIMEOUT_S = 20
private const val MAX_TRAILS = 1000
private const val PROBE_TYPE = "probe"
private const val END_TYPE = "end"
