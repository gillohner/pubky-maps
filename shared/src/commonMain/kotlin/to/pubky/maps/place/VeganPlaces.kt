package to.pubky.maps.place

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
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

/** A place OpenStreetMap says caters for vegans (`diet:vegan=only/yes/limited`). */
data class VeganPlace(
    val osm: OsmId,
    val lat: Double,
    val lon: Double,
    val name: String?,
    val vegan: Vegan,
) {
    /** The place page of the place: its OpenStreetMap element, as a point of interest tapped on the map. */
    fun toPlaceRef(): PlaceRef =
        PlaceRef(
            uri = osm.url,
            name = name ?: vegan.text,
            point = geoPointOrNull(lat, lon),
            osm = osm,
            source = PlaceSource.Map,
        )
}

/**
 * The Overpass query for the vegan places in [box], as tab-separated lines of type, id, point (a
 * way's or a relation's centre), name and `diet:vegan`, then a line [PROBE_LINE] with the number of
 * streets and paths in the box in the name's cell (none: the server holds no map there), then a
 * line [END_LINE]. Named nodes, named ways that are no street, path or platform, and named
 * multipolygons; answers stop at [MAX_PLACES].
 */
internal fun overpassVeganQuery(box: GeoBox): String {
    val bbox =
        listOf(
            degrees(box.south, up = false),
            degrees(box.west, up = false),
            degrees(box.north, up = true),
            degrees(box.east, up = true),
        ).joinToString(",")
    val vegan = "[\"diet:vegan\"~\"^(only|yes|limited)$\"]"
    return "[out:csv(::type,::id,::lat,::lon,name,\"diet:vegan\";false)][timeout:$QUERY_TIMEOUT_S][bbox:$bbox];" +
        "(node$vegan[name];" +
        "way$vegan[name][!highway][railway!=platform][public_transport!=platform];" +
        "relation$vegan[name][type=multipolygon];);" +
        "out center qt $MAX_PLACES;way[highway];make $PROBE_LINE name=count(ways);out;make $END_LINE;out;"
}

/**
 * The places of an answer to [overpassVeganQuery] whose point lies in [box] (west and south edge
 * in, east and north out, so a place on an edge belongs to one cell); null when the answer does not
 * end with the probe and the end line (cut off, or an error page). A record of another shape is left out.
 */
internal fun parseOverpassVegan(
    text: String,
    box: GeoBox,
): OverpassCellAnswer<VeganPlace>? {
    val places = ArrayList<VeganPlace>()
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
                "node" -> OsmType.Node
                "way" -> OsmType.Way
                "relation" -> OsmType.Relation
                else -> continue
            }
        val id = cells[1].toLongOrNull()?.takeIf { it > 0 } ?: continue
        val lat = cells[2].toDoubleOrNull() ?: continue
        val lon = cells[3].toDoubleOrNull() ?: continue
        val point = overpassPointInBox(lat, lon, box) ?: continue
        val vegan = OsmDetails.veganOf(cells[5]) ?: continue
        places += VeganPlace(OsmId(type, id), point.lat, point.lon, cells[4].trim().ifEmpty { null }, vegan)
    }
    val probed = roads ?: return null
    return OverpassCellAnswer(places, mapped = probed > 0).takeIf { complete }
}

/**
 * Vegan places held on the phone (downloaded regions and custom offline areas), read without a
 * connection. Calls may block on disk.
 */
fun interface KeptVeganPlaces {
    fun veganIn(box: GeoBox): List<VeganPlace>
}

/**
 * An element's kept vegan tag paired with when its details were fetched ([fetchedAt], epoch ms).
 * [place] is null when the newest details held for [osm] carry no `diet:vegan` tag, so it
 * suppresses older sources' badges for that element too.
 */
data class TimedVegan(
    val osm: OsmId,
    val place: VeganPlace?,
    val fetchedAt: Long,
)

/**
 * [KeptVeganPlaces] that also names when each place's details were fetched, so custom areas and
 * downloaded regions can prefer whichever has newer data for the same element.
 */
interface TimedVeganPlaces : KeptVeganPlaces {
    fun timedVeganIn(box: GeoBox): List<TimedVegan>

    override fun veganIn(box: GeoBox): List<VeganPlace> =
        timedVeganIn(box)
            .sortedByDescending { it.fetchedAt }
            .distinctBy { it.osm }
            .mapNotNull { it.place }
}

/** Where the vegan places in a cell come from. */
fun interface VeganSource {
    suspend fun placesIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<VeganPlace>>
}

/** Overpass over HTTP for the vegan layer: asks [servers] in order per 1/64° grid cell. */
class OverpassVegan(
    private val client: HttpClient,
    clock: Clock = Clock.System,
    private val fallback: ServerFallback = ServerFallback(clock, backOffOnFailure = true),
) : VeganSource {
    override suspend fun placesIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<VeganPlace>> =
        fetchOverpassCell(client, fallback, servers, box, overpassVeganQuery(box), QUERY_TIMEOUT_S) { text ->
            parseOverpassVegan(text, box)
        }
}

/** What the map draws of the vegan layer. */
typealias VeganLayerState = CellLayerState<VeganPlace>

/**
 * Runs the map's vegan layer: asks Overpass per 1/64° cell at [MIN_ZOOM] or closer online (drawing
 * small dots from [MIN_ZOOM] and 20 dp badges from [BADGE_MIN_ZOOM]), and draws kept regions and
 * custom offline areas offline or while cells load/fail. The places kept also answer [detailsOf], so
 * the page of a place tapped on the layer says its vegan options when its card has no OpenStreetMap
 * details. Call it on the main thread.
 */
class VeganLayer internal constructor(
    private val source: VeganSource,
    scope: CoroutineScope,
    health: ServiceHealth? = null,
    clock: Clock = Clock.System,
    maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
    retryAfter: Duration = 1.minutes,
    maxCells: Int = MAX_CELLS,
    private val offline: KeptVeganPlaces? = null,
    diskCache: OverpassCellCache<VeganPlace>? = null,
    io: CoroutineDispatcher = Dispatchers.IO,
    requestMutex: Mutex? = null,
    onTryAgain: (suspend () -> Unit)? = null,
) : KeptPlaceDetails {
    constructor(
        source: VeganSource,
        scope: CoroutineScope,
        health: ServiceHealth? = null,
        clock: Clock = Clock.System,
        maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
        retryAfter: Duration = 1.minutes,
        maxCells: Int = MAX_CELLS,
        offline: KeptVeganPlaces? = null,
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
        offline = offline,
        diskCache = null,
        io = io,
        requestMutex = requestMutex,
        onTryAgain = onTryAgain,
    )

    private val runner =
        OverpassCellLayer(
            servicePart = ServicePart.Vegan,
            fetch = source::placesIn,
            scope = scope,
            health = health,
            clock = clock,
            maxAge = maxAge,
            retryAfter = retryAfter,
            maxCells = maxCells,
            minZoom = MIN_ZOOM,
            maxViewCells = MAX_VIEW_CELLS,
            minFailuresForNotice = 2,
            offline = offline?.let { kept -> { box -> kept.veganIn(box) } },
            diskCache = diskCache,
            io = io,
            osmOf = VeganPlace::osm,
            latOf = VeganPlace::lat,
            lonOf = VeganPlace::lon,
            detailFactsOf = { mapOf("diet:vegan" to it.vegan.tag) },
            requestMutex = requestMutex,
            onTryAgain = onTryAgain,
        )

    val state: StateFlow<VeganLayerState> get() = runner.state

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
        /** From this zoom the layer asks Overpass and draws small coloured dots. */
        const val MIN_ZOOM = 14.0

        /** From this zoom the small dots switch to full 20 dp vegan badges. */
        const val BADGE_MIN_ZOOM = OverpassCellLayer.DEFAULT_MIN_ZOOM
        const val MAX_CELLS = OverpassCellLayer.DEFAULT_MAX_CELLS
        const val MAX_VIEW_CELLS = OverpassCellLayer.DEFAULT_MAX_VIEW_CELLS
    }
}

private val Vegan.tag: String
    get() =
        when (this) {
            Vegan.Only -> "only"
            Vegan.Yes -> "yes"
            Vegan.Limited -> "limited"
        }

private const val END_LINE = "end"
private const val PROBE_LINE = "probe"
private const val COLUMNS = 6
private const val QUERY_TIMEOUT_S = 20
private const val MAX_PLACES = 3000
