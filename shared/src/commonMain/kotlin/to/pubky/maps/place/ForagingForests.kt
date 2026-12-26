package to.pubky.maps.place

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.degrees
import to.pubky.maps.offline.overpassRecords
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** Woodland leaf composition from OpenStreetMap `leaf_type` on `landuse=forest` and `natural=wood`. */
enum class ForestType(
    val osmValue: String,
    val title: String,
    val shortLabel: String,
) {
    Broadleaved("broadleaved", "Broadleaf forest", "Broadleaf"),
    Needleleaved("needleleaved", "Conifer forest", "Conifer"),
    Mixed("mixed", "Mixed forest", "Mixed"),
    ;

    companion object {
        fun fromOsm(value: String?): ForestType? {
            val trimmed = value?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.osmValue == trimmed }
        }
    }
}

/** An OpenStreetMap forest or woodland area (`landuse=forest` or `natural=wood`) with a known [leafType]. */
data class ForagingForest(
    val osm: OsmId,
    val lat: Double,
    val lon: Double,
    val name: String?,
    val leafType: ForestType,
) {
    /** Opens this woodland on its OpenStreetMap place page. */
    fun toPlaceRef(): PlaceRef =
        PlaceRef(
            uri = osm.url,
            name = name ?: leafType.title,
            point = GeoPoint(lat, lon),
            osm = osm,
            source = PlaceSource.Map,
        )
}

/** Counts of tagged [ForestType] features loaded in an area. */
data class ForestSummary(
    val broadleaved: Int = 0,
    val needleleaved: Int = 0,
    val mixed: Int = 0,
) {
    val total: Int get() = broadleaved + needleleaved + mixed

    val types: Set<ForestType>
        get() =
            buildSet {
                if (broadleaved > 0) add(ForestType.Broadleaved)
                if (needleleaved > 0) add(ForestType.Needleleaved)
                if (mixed > 0) add(ForestType.Mixed)
            }

    fun matches(species: ForagingSpecies): Boolean = types.any { it in species.forestTypes }

    fun formatSummary(): String {
        val parts =
            listOfNotNull(
                broadleaved.takeIf { it > 0 }?.let { "$it broadleaf" },
                mixed.takeIf { it > 0 }?.let { "$it mixed" },
                needleleaved.takeIf { it > 0 }?.let { "$it conifer" },
            )
        return parts.joinToString(" · ")
    }
}

internal fun summarizeForests(forests: List<ForagingForest>): ForestSummary {
    var broad = 0
    var needle = 0
    var mixed = 0
    for (forest in forests) {
        when (forest.leafType) {
            ForestType.Broadleaved -> broad++
            ForestType.Needleleaved -> needle++
            ForestType.Mixed -> mixed++
        }
    }
    return ForestSummary(broadleaved = broad, needleleaved = needle, mixed = mixed)
}

/**
 * The Overpass query for tagged forests (`landuse=forest` / `natural=wood` with `leaf_type`) in
 * [box], as tab-separated lines of type, id, centre point, name and `leaf_type`, followed by
 * [PROBE_LINE] (`way[highway]` count, so unmapped regions hand over) and [END_LINE]. Both named
 * and unnamed forests stay, capped at [MAX_FORESTS].
 */
internal fun overpassForestQuery(box: GeoBox): String {
    val bbox =
        listOf(
            degrees(box.south, up = false),
            degrees(box.west, up = false),
            degrees(box.north, up = true),
            degrees(box.east, up = true),
        ).joinToString(",")
    val leaf = "[leaf_type~\"^(broadleaved|needleleaved|mixed)$\"]"
    return "[out:csv(::type,::id,::lat,::lon,name,leaf_type;false)][timeout:$QUERY_TIMEOUT_S][bbox:$bbox];" +
        "(way[landuse=forest]$leaf;" +
        "way[natural=wood]$leaf;" +
        "relation[landuse=forest]$leaf[type=multipolygon];" +
        "relation[natural=wood]$leaf[type=multipolygon];);" +
        "out center qt $MAX_FORESTS;way[highway];make $PROBE_LINE name=count(ways);out;make $END_LINE;out;"
}

/**
 * Parses an answer to [overpassForestQuery], keeping every valid forest touching the queried cell
 * (including large forests whose bounding-box centre lies outside it). Returns null when
 * [PROBE_LINE] or [END_LINE] is missing.
 */
internal fun parseOverpassForests(text: String): OverpassCellAnswer<ForagingForest>? {
    val forests = ArrayList<ForagingForest>()
    val seen = HashSet<OsmId>()
    var roads: Long? = null
    var complete = false
    for (cells in overpassRecords(text)) {
        if (cells.size == 1 && cells[0].isBlank()) continue
        complete = cells.size == COLUMNS && cells[0] == END_LINE
        if (complete || cells.size != COLUMNS) continue
        if (cells[0] == PROBE_LINE) {
            roads = cells[4].trim().toLongOrNull()
            continue
        }
        val type =
            when (cells[0]) {
                "way" -> OsmType.Way
                "relation" -> OsmType.Relation
                else -> continue
            }
        val id = cells[1].toLongOrNull()?.takeIf { it > 0 } ?: continue
        val lat = cells[2].toDoubleOrNull() ?: continue
        val lon = cells[3].toDoubleOrNull() ?: continue
        val point = geoPointOrNull(lat, lon) ?: continue
        val leafType = ForestType.fromOsm(cells[5]) ?: continue
        val osm = OsmId(type, id)
        if (seen.add(osm)) {
            forests += ForagingForest(osm, point.lat, point.lon, cells[4].trim().ifEmpty { null }, leafType)
        }
    }
    val probed = roads ?: return null
    return OverpassCellAnswer(forests, mapped = probed > 0).takeIf { complete }
}

/** Where forest leaf types in a 1/64° cell come from. */
fun interface ForagingForestSource {
    suspend fun forestsIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<ForagingForest>>
}

/** Overpass over HTTP for forest leaf types: asks [servers] in order per 1/64° grid cell. */
class OverpassForagingForests(
    private val client: HttpClient,
    clock: Clock = Clock.System,
    private val fallback: ServerFallback = ServerFallback(clock, backOffOnFailure = true),
) : ForagingForestSource {
    override suspend fun forestsIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<ForagingForest>> =
        fetchOverpassCell(client, fallback, servers, box, overpassForestQuery(box), QUERY_TIMEOUT_S) { text ->
            parseOverpassForests(text)
        }
}

typealias ForagingForestLayerState = CellLayerState<ForagingForest>

/**
 * Runs the Foraging layer's woodland detail overlay: asks Overpass per 1/64° cell at [MIN_ZOOM] or
 * closer online (where the 0.1° heat tint has faded out) and caches up to [MAX_CELLS] cells for
 * [maxAge] in memory and optional [diskCache]. Call it on the main thread.
 */
class ForagingForestLayer internal constructor(
    private val source: ForagingForestSource,
    scope: CoroutineScope,
    health: ServiceHealth? = null,
    clock: Clock = Clock.System,
    maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
    retryAfter: Duration = 1.minutes,
    maxCells: Int = MAX_CELLS,
    diskCache: OverpassCellCache<ForagingForest>? = null,
    io: CoroutineDispatcher = Dispatchers.IO,
    requestMutex: Mutex? = null,
    onTryAgain: (suspend () -> Unit)? = null,
) {
    constructor(
        source: ForagingForestSource,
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
            servicePart = ServicePart.Foraging,
            fetch = source::forestsIn,
            scope = scope,
            health = health,
            clock = clock,
            maxAge = maxAge,
            retryAfter = retryAfter,
            maxCells = maxCells,
            minZoom = MIN_ZOOM,
            maxViewCells = MAX_VIEW_CELLS,
            minFailuresForNotice = 2,
            diskCache = diskCache,
            io = io,
            osmOf = ForagingForest::osm,
            latOf = ForagingForest::lat,
            lonOf = ForagingForest::lon,
            detailFactsOf = { mapOf("leaf_type" to it.leafType.osmValue) },
            requestMutex = requestMutex,
            onTryAgain = onTryAgain,
        )

    val state: StateFlow<ForagingForestLayerState> get() = runner.state

    fun tryAgain(): Boolean = runner.tryAgain()

    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        servers: List<String>,
        online: Boolean = true,
    ) = runner.onCameraIdle(view, zoom, servers, online)

    fun hide() = runner.hide()

    /** Freshly cached forests whose centre lies inside [cell] or that were loaded for a grid cell overlapping [cell]. */
    fun forestsInCell(cell: ForagingCell): List<ForagingForest> =
        buildList {
            addAll(runner.cachedPlacesWhere { foragingCellOf(it.lat, it.lon) == cell })
            addAll(runner.cachedPlacesInCells { it.box.overlaps(cell.box) })
        }.distinctBy { it.osm }

    companion object {
        /** Woodland zoom where the 0.1° weather heat tint has faded out (`HEAT_MAX_ZOOM = 13`). */
        const val MIN_ZOOM = 14.0
        const val MAX_CELLS = OverpassCellLayer.DEFAULT_MAX_CELLS
        const val MAX_VIEW_CELLS = OverpassCellLayer.DEFAULT_MAX_VIEW_CELLS
    }
}

private const val QUERY_TIMEOUT_S = 20
private const val MAX_FORESTS = 500
private const val COLUMNS = 6
private const val PROBE_LINE = "probe"
private const val END_LINE = "end"
