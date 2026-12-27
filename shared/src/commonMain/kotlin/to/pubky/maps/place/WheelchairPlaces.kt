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

/** A place OpenStreetMap says how wheelchair users get on at (`wheelchair=yes/limited/no`). */
data class WheelchairPlace(
    val osm: OsmId,
    val lat: Double,
    val lon: Double,
    val name: String?,
    val access: Wheelchair,
    /** Public toilets, which the layer marks with or without a name (most have none). */
    val toilets: Boolean = false,
) {
    /** The place page of the place: its OpenStreetMap element, as a point of interest tapped on the map. */
    fun toPlaceRef(): PlaceRef =
        PlaceRef(
            uri = osm.url,
            name = name ?: if (toilets) TOILETS_NAME else null,
            point = geoPointOrNull(lat, lon),
            osm = osm,
            source = PlaceSource.Map,
        )
}

/** What an unnamed public toilet is called on its page, as the Outdoor essentials layer calls it. */
private const val TOILETS_NAME = "Toilets"

typealias WheelchairCell = GridCell

/**
 * The Overpass query for the wheelchair access of the places in [box], as tab-separated lines of
 * type, id, point (a way's or a relation's centre), name, amenity and `wheelchair`, then a line
 * [PROBE_LINE] with the number of streets and paths in the box in the name's cell (none: the server
 * holds no map there, as dresel.systems' holds Europe only), then a line [END_LINE]. Named nodes
 * (stop positions left out: a stop's platform says it), named ways that are no street, path or
 * platform (a way with `railway=platform` or `public_transport=platform`, a line or an area; a
 * station building stays), named multipolygons, and public toilets with or without a name; route relations
 * (a train line "Paris → Zürich") are left out, as their centre is far away. Answers stop at
 * [MAX_PLACES]; Zürich's busiest cell has some 1,850 (2026-12-16).
 */
internal fun overpassWheelchairQuery(box: GeoBox): String {
    val bbox =
        listOf(
            degrees(box.south, up = false),
            degrees(box.west, up = false),
            degrees(box.north, up = true),
            degrees(box.east, up = true),
        ).joinToString(",")
    val access = "[wheelchair~\"^(yes|limited|no)$\"]"
    return "[out:csv(::type,::id,::lat,::lon,name,amenity,wheelchair;false)][timeout:$QUERY_TIMEOUT_S][bbox:$bbox];" +
        "(node$access[name][public_transport!=stop_position];" +
        "way$access[name][!highway][railway!=platform][public_transport!=platform];" +
        "relation$access[name][type=multipolygon];" +
        "nwr[amenity=toilets]$access[!name];);" +
        "out center qt $MAX_PLACES;way[highway];make $PROBE_LINE name=count(ways);out;make $END_LINE;out;"
}

internal typealias WheelchairAnswer = OverpassCellAnswer<WheelchairPlace>

/**
 * The places of an answer to [overpassWheelchairQuery] whose point lies in [box] (west and south edge
 * in, east and north out, so a place on an edge belongs to one cell); null when the answer does not
 * end with the probe and the end line (cut off, or an error page). A record of another shape is left out.
 */
internal fun parseOverpassWheelchair(
    text: String,
    box: GeoBox,
): WheelchairAnswer? {
    val places = ArrayList<WheelchairPlace>()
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
        val access = OsmDetails.wheelchairOf(cells[6]) ?: continue
        places +=
            WheelchairPlace(OsmId(type, id), point.lat, point.lon, cells[4].trim().ifEmpty { null }, access, cells[5].trim() == "toilets")
    }
    val probed = roads ?: return null
    return WheelchairAnswer(places, mapped = probed > 0).takeIf { complete }
}

/**
 * Validates Overpass CSV coordinates against Earth bounds ([geoPointOrNull], rejecting `NaN` and
 * infinities) and [box] using a half-open range check.
 */
internal fun overpassPointInBox(
    lat: Double,
    lon: Double,
    box: GeoBox,
): GeoPoint? = geoPointOrNull(lat, lon)?.takeIf { it.lat in box.south..<box.north && it.lon in box.west..<box.east }

/**
 * Places with known wheelchair access held on the phone (downloaded regions and custom offline
 * areas), read without a connection. Calls may block on disk.
 */
fun interface KeptWheelchairPlaces {
    fun wheelchairIn(box: GeoBox): List<WheelchairPlace>
}

/**
 * An element's kept wheelchair access paired with when its details were fetched ([fetchedAt], epoch
 * ms). [place] is null when the newest details held for [osm] carry no `wheelchair` tag, so it
 * suppresses older sources' badges for that element too.
 */
data class TimedWheelchair(
    val osm: OsmId,
    val place: WheelchairPlace?,
    val fetchedAt: Long,
)

/**
 * [KeptWheelchairPlaces] that also names when each place's details were fetched, so custom areas
 * and downloaded regions can prefer whichever has newer data for the same element.
 */
interface TimedWheelchairPlaces : KeptWheelchairPlaces {
    fun timedWheelchairIn(box: GeoBox): List<TimedWheelchair>

    override fun wheelchairIn(box: GeoBox): List<WheelchairPlace> =
        timedWheelchairIn(box)
            .sortedByDescending { it.fetchedAt }
            .distinctBy { it.osm }
            .mapNotNull { it.place }
}

/**
 * Whether an offline place of OpenStreetMap tag ([key], [value], [line]) is drawn by the
 * wheelchair access layer: streets, paths, platforms, stop positions and routes are left out, while
 * bus stops and elevators stay, matching [overpassWheelchairQuery].
 */
internal fun isWheelchairPlaceKind(
    key: String?,
    value: String?,
    line: Boolean = false,
): Boolean = isPoiDetailsKind(key, value, line)

/** Where the wheelchair access of the places in a cell comes from. */
fun interface WheelchairSource {
    suspend fun placesIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<WheelchairPlace>>
}

/**
 * Overpass over HTTP: asks the servers of the list in order; one that fails (no connection, timeout,
 * error status, an answer that was cut off or is an error page) hands over to the next, a 429 is
 * skipped until its Retry-After ([ServerFallback]). So does one that holds no map of the cell (no
 * street or path in it): a server may hold one region only. A cell is taken as empty when the server
 * has its streets and no place, or when every server of the list holds no map of it.
 */
class OverpassWheelchair(
    private val client: HttpClient,
    clock: Clock = Clock.System,
    private val fallback: ServerFallback = ServerFallback(clock, backOffOnFailure = true),
) : WheelchairSource {
    override suspend fun placesIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<WheelchairPlace>> =
        fetchOverpassCell(client, fallback, servers, box, overpassWheelchairQuery(box), QUERY_TIMEOUT_S) { text ->
            parseOverpassWheelchair(text, box)
        }
}

/** What the map draws of the wheelchair access layer. */
typealias WheelchairLayerState = CellLayerState<WheelchairPlace>

/**
 * Runs the map's wheelchair access layer. When the camera rests at [MIN_ZOOM] or closer with a
 * connection (`online`), the grid cells in view ([cellsOf]) that the phone does not hold are asked
 * of Overpass one at a time, the one nearest the centre first; each answer is drawn as it comes
 * (small dots from [MIN_ZOOM] and 20 dp badges from [BADGE_MIN_ZOOM]) and kept in memory (up to
 * [maxCells] cells, each for [maxAge]) and optional [diskCache], so panning back or restarting asks
 * nothing. Without a connection or in Offline mode, and while Overpass has not answered a cell yet,
 * the layer draws cached cells and the wheelchair places kept on the phone ([offline]: downloaded
 * regions and custom offline areas), asking no server and reporting no outage. A cell no server
 * answered online backs off exponentially starting at [retryAfter] (until Try again), and the layer
 * names the outage in [health] after two failed cells in a row while a cell in view has no answer.
 * The places kept also answer [detailsOf], so the page of a place tapped on the layer says its
 * wheelchair access when its card has no OpenStreetMap details. Call it on the main thread.
 */
class WheelchairLayer internal constructor(
    private val source: WheelchairSource,
    scope: CoroutineScope,
    health: ServiceHealth? = null,
    clock: Clock = Clock.System,
    maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
    retryAfter: Duration = 1.minutes,
    maxCells: Int = MAX_CELLS,
    private val offline: KeptWheelchairPlaces? = null,
    diskCache: OverpassCellCache<WheelchairPlace>? = null,
    io: CoroutineDispatcher = Dispatchers.IO,
    requestMutex: Mutex? = null,
    onTryAgain: (suspend () -> Unit)? = null,
) : KeptPlaceDetails {
    constructor(
        source: WheelchairSource,
        scope: CoroutineScope,
        health: ServiceHealth? = null,
        clock: Clock = Clock.System,
        maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
        retryAfter: Duration = 1.minutes,
        maxCells: Int = MAX_CELLS,
        offline: KeptWheelchairPlaces? = null,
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
            servicePart = ServicePart.Wheelchair,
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
            offline = offline?.let { kept -> { box -> kept.wheelchairIn(box) } },
            diskCache = diskCache,
            io = io,
            osmOf = WheelchairPlace::osm,
            latOf = WheelchairPlace::lat,
            lonOf = WheelchairPlace::lon,
            detailFactsOf = { mapOf("wheelchair" to it.access.tag) },
            requestMutex = requestMutex,
            onTryAgain = onTryAgain,
        )

    val state: StateFlow<WheelchairLayerState> get() = runner.state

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

        /** From this zoom the small dots switch to full 20 dp wheelchair badges. */
        const val BADGE_MIN_ZOOM = OverpassCellLayer.DEFAULT_MIN_ZOOM

        /** The cells kept while the app runs: some 40 km² of a city, a few MB. */
        const val MAX_CELLS = OverpassCellLayer.DEFAULT_MAX_CELLS

        /** The most cells one view asks for (keeps zoom 14 views bounded to nine centre cells). */
        const val MAX_VIEW_CELLS = OverpassCellLayer.DEFAULT_MAX_VIEW_CELLS
    }
}

/** The `wheelchair` value of an access, as OpenStreetMap writes it. */
private val Wheelchair.tag: String
    get() =
        when (this) {
            Wheelchair.Yes -> "yes"
            Wheelchair.Limited -> "limited"
            Wheelchair.No -> "no"
        }

/** The first cell of the line the query ends with: a complete answer has it last. */
private const val END_LINE = "end"

/** The first cell of the line with the number of streets and paths in the box. */
private const val PROBE_LINE = "probe"

/** The cells of a record: type, id, lat, lon, name, amenity, wheelchair. */
private const val COLUMNS = 7

/** The server-side limit of one query: a cell answers in one to five seconds (dresel.systems, 2026-12-16). */
private const val QUERY_TIMEOUT_S = 20

/** At most this many places a cell: far more than fit on the screen, a cap on the answer's size (about 60 B each). */
private const val MAX_PLACES = 3000
