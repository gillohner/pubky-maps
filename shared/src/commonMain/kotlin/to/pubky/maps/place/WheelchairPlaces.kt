package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.degrees
import to.pubky.maps.offline.overpassRecords
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.floor
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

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
            point = GeoPoint(lat, lon),
            osm = osm,
            source = PlaceSource.Map,
        )
}

/** What an unnamed public toilet is called on its page, as the Outdoor essentials layer calls it. */
private const val TOILETS_NAME = "Toilets"

/**
 * A cell of the [STEP]-degree grid the layer asks Overpass by (about 1.2 km by 1.7 km in Zürich): a
 * request names a cell, never the view itself, and two views over the same streets ask the same query.
 */
data class WheelchairCell(
    val x: Int,
    val y: Int,
) {
    val box: GeoBox
        get() =
            GeoBox(
                west = (x * STEP).coerceAtLeast(-180.0),
                south = (y * STEP).coerceAtLeast(-90.0),
                east = ((x + 1) * STEP).coerceAtMost(180.0),
                north = ((y + 1) * STEP).coerceAtMost(90.0),
            )

    companion object {
        /** 1/64°: an exact binary fraction, so a cell's edges are written without rounding. */
        const val STEP = 1.0 / 64
    }
}

/** The grid cells [view] touches, the one nearest its centre first. */
internal fun cellsOf(view: GeoBox): List<WheelchairCell> {
    val step = WheelchairCell.STEP
    val west = floor(view.west / step).toInt()
    // An edge exactly on the grid touches no cell beyond it.
    val east = (kotlin.math.ceil(view.east / step).toInt() - 1).coerceAtLeast(west)
    val south = floor(view.south / step).toInt()
    val north = (kotlin.math.ceil(view.north / step).toInt() - 1).coerceAtLeast(south)
    val centreX = (view.west + view.east) / 2 / step
    val centreY = (view.south + view.north) / 2 / step
    return (west..east)
        .flatMap { x -> (south..north).map { y -> WheelchairCell(x, y) } }
        .sortedBy { cell ->
            val dx = cell.x + 0.5 - centreX
            val dy = cell.y + 0.5 - centreY
            dx * dx + dy * dy
        }
}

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

/** An answer to [overpassWheelchairQuery]: its places, and whether the server holds a map of the box at all. */
internal data class WheelchairAnswer(
    val places: List<WheelchairPlace>,
    /** The server has streets or paths in the box: an answer without places is the box's own. */
    val mapped: Boolean,
)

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
        if (lat < box.south || lat >= box.north || lon < box.west || lon >= box.east) continue
        val access =
            when (cells[6].trim()) {
                "yes" -> Wheelchair.Yes
                "limited" -> Wheelchair.Limited
                "no" -> Wheelchair.No
                else -> continue
            }
        places += WheelchairPlace(OsmId(type, id), lat, lon, cells[4].trim().ifEmpty { null }, access, cells[5].trim() == "toilets")
    }
    val probed = roads ?: return null
    return WheelchairAnswer(places, mapped = probed > 0).takeIf { complete }
}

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
): Boolean =
    !(
        (key == "highway" && (line || (value != "bus_stop" && value != "elevator"))) ||
            value == "platform" ||
            value == "stop_position" ||
            key == "route"
    )

/** The 1/64° grid cell that holds ([lat], [lon]), matching [cellsOf] and [parseOverpassWheelchair]. */
internal fun wheelchairCellOf(
    lat: Double,
    lon: Double,
): WheelchairCell = WheelchairCell(floor(lon / WheelchairCell.STEP).toInt(), floor(lat / WheelchairCell.STEP).toInt())

/** The smallest box that holds every cell in [cells] (non-empty). */
internal fun boxOf(cells: List<WheelchairCell>): GeoBox =
    GeoBox(
        west = cells.minOf { it.box.west },
        south = cells.minOf { it.box.south },
        east = cells.maxOf { it.box.east },
        north = cells.maxOf { it.box.north },
    )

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
) : WheelchairSource {
    private val fallback = ServerFallback(clock)

    override suspend fun placesIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<WheelchairPlace>> {
        var unmapped = 0
        val answer =
            fallback.first(servers) { server ->
                val response =
                    client.submitForm(server, parameters { append("data", overpassWheelchairQuery(box)) }) {
                        timeout { requestTimeoutMillis = (QUERY_TIMEOUT_S + 5) * 1_000L }
                    }
                if (!response.status.isSuccess()) {
                    val retryAfter =
                        response.headers[HttpHeaders.RetryAfter]
                            ?.trim()
                            ?.toLongOrNull()
                            ?.seconds
                    throw SearchHttpException(response.status.value, retryAfter)
                }
                val text = response.bodyAsText()
                val parsed = withContext(Dispatchers.Default) { parseOverpassWheelchair(text, box) } ?: throw OverpassCutOff()
                if (!parsed.mapped && parsed.places.isEmpty()) {
                    unmapped++
                    throw OverpassUnmapped()
                }
                parsed.places
            }
        // Every server answered, none with a map of the cell: open sea, or a desert with no path.
        if (answer == SourceAnswer.Unreachable && servers.isNotEmpty() &&
            unmapped == servers.size
        ) {
            return SourceAnswer.Answered(emptyList(), servers.last())
        }
        return answer
    }
}

/** An Overpass answer that ended before the query's end line. */
private class OverpassCutOff : Exception("The Overpass answer was cut off")

/** An Overpass answer with no street and no place in the cell: the next server may hold its map. */
private class OverpassUnmapped : Exception("The Overpass server holds no map of the cell")

/** What the map draws of the wheelchair access layer. */
data class WheelchairLayerState(
    /** The places of the cells in view that have answered. */
    val places: List<WheelchairPlace> = emptyList(),
    /** Off, or further out than [WheelchairLayer.MIN_ZOOM]: nothing is drawn or asked. */
    val zoomedOut: Boolean = true,
    /** No server of the list answered for a cell in view. */
    val unreachable: Boolean = false,
)

/**
 * Runs the map's wheelchair access layer. When the camera rests at [MIN_ZOOM] or closer with a
 * connection ([online]), the grid cells in view ([cellsOf]) that the phone does not hold are asked
 * of Overpass one at a time, the one nearest the centre first; each answer is drawn as it comes and
 * kept while the app runs (up to [maxCells] cells, each for [maxAge]), so panning back asks nothing.
 * Without a connection or in Offline mode, and while Overpass has not answered a cell yet, the
 * layer draws the wheelchair places kept on the phone ([offline]: downloaded regions and custom
 * offline areas), asking no server and reporting no outage. A cell no server answered online is not
 * asked again for [retryAfter] (or until Try again), and the layer names the outage in [health]
 * while a cell in view has no answer. The places kept also answer [detailsOf], so the page of a
 * place tapped on the layer says its wheelchair access when its card has no OpenStreetMap details.
 * Call it on the main thread.
 */
class WheelchairLayer(
    private val source: WheelchairSource,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
    private val clock: Clock = Clock.System,
    private val maxAge: Duration = 1.days,
    private val retryAfter: Duration = 1.minutes,
    private val maxCells: Int = MAX_CELLS,
    private val offline: KeptWheelchairPlaces? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : KeptPlaceDetails {
    private val mutableState = MutableStateFlow(WheelchairLayerState())
    val state: StateFlow<WheelchairLayerState> = mutableState.asStateFlow()

    private class Kept(
        val places: List<WheelchairPlace>,
        val byElement: Map<OsmId, WheelchairPlace>,
        val at: Instant,
    )

    // A flow for its value only: [detailsOf] reads it from another thread.
    private val kept = MutableStateFlow<Map<WheelchairCell, Kept>>(emptyMap())
    private val failedAt = HashMap<WheelchairCell, Instant>()

    private var job: Job? = null
    private var offlineJob: Job? = null

    /** The cells of the view the camera last rested on, nearest the centre first. */
    private var inView: List<WheelchairCell> = emptyList()

    /** Offline places for cells in [inView] without a fresh Overpass answer in [kept]. */
    private var offlineInView: Map<WheelchairCell, List<WheelchairPlace>> = emptyMap()
    private var servers: List<String> = emptyList()
    private var online = true

    /** The layer is on: [hide] was not called since the last [onCameraIdle]. */
    private var shown = false
    private var reportedOutage = false

    init {
        health?.whenTriedAgain(ServicePart.Wheelchair) { tryAgain() }
    }

    /**
     * Asks the cells of the view that failed again now (Try again); false when offline, none in view
     * failed, or the layer is off or zoomed out: nothing is missing then, and the outage it named is
     * taken back.
     */
    fun tryAgain(): Boolean {
        if (!online) {
            showFailures()
            return false
        }
        val retried = inView.filter { it in failedAt }
        if (retried.isEmpty()) {
            showFailures()
            return false
        }
        retried.forEach(failedAt::remove)
        // Still missing until the answer: the notice stays and is told again by the answer.
        if (job?.isActive != true) job = scope.launch { askMissing() }
        return true
    }

    /** The camera rested on [view] at [zoom] with the layer on; [servers] is the Overpass list. */
    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        servers: List<String>,
        online: Boolean = true,
    ) {
        shown = true
        this.servers = servers
        this.online = online
        if (!online) failedAt.clear()
        if (zoom < MIN_ZOOM) {
            inView = emptyList()
            offlineInView = emptyMap()
            offlineJob?.cancel()
            mutableState.value = mutableState.value.copy(places = emptyList(), zoomedOut = true)
        } else {
            inView = cellsOf(view).take(MAX_VIEW_CELLS)
            val now = clock.now()
            val missing = inView.filter { freshKept(it, now) == null }
            offlineInView = offlineInView.filterKeys { it in missing }
            mutableState.value = mutableState.value.copy(places = placesInView(), zoomedOut = false)
            refreshOffline(missing)
            if (online && job?.isActive != true) job = scope.launch { askMissing() }
        }
        showFailures()
    }

    /**
     * Stops drawing and asking; the places kept stay for the next time the layer is on, and a cell that
     * failed is asked at once then (the user turning the layer on asks, as Try again does). A cell being
     * asked is let finish and kept: asked again at once, Overpass would refuse the same query as a duplicate.
     */
    fun hide() {
        shown = false
        failedAt.clear()
        inView = emptyList()
        offlineInView = emptyMap()
        offlineJob?.cancel()
        mutableState.value = WheelchairLayerState()
        recoverOutage()
    }

    override fun detailsOf(osm: OsmId): KeptDetails? =
        kept.value.values.firstNotNullOfOrNull { cell ->
            cell.byElement[osm]?.let { place -> KeptDetails(mapOf("wheelchair" to place.access.tag), cell.at.toEpochMilliseconds()) }
        }

    private fun refreshOffline(missing: List<WheelchairCell>) {
        offlineJob?.cancel()
        val keptOffline = offline
        if (keptOffline == null || missing.isEmpty()) {
            offlineInView = emptyMap()
            return
        }
        val cells = missing.toSet()
        val box = boxOf(missing)
        offlineJob =
            scope.launch {
                val loaded =
                    withContext(io) {
                        try {
                            keptOffline.wheelchairIn(box)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emptyList()
                        }
                    }
                if (!shown) return@launch
                offlineInView = loaded.groupBy { wheelchairCellOf(it.lat, it.lon) }.filterKeys { it in cells }
                mutableState.value = mutableState.value.copy(places = placesInView())
            }
    }

    private fun freshKept(
        cell: WheelchairCell,
        now: Instant,
    ): Kept? = kept.value[cell]?.takeIf { now - it.at < maxAge }

    /** The cells in view that need asking, one at a time, until none is left; the view may move meanwhile. */
    private suspend fun askMissing() {
        while (online) {
            val now = clock.now()
            val cell =
                inView.firstOrNull { cell ->
                    val held = freshKept(cell, now)
                    val failed = failedAt[cell]
                    held == null && (failed == null || now - failed >= retryAfter)
                } ?: return
            val answer =
                if (servers.isEmpty()) {
                    SourceAnswer.Unreachable
                } else {
                    try {
                        source.placesIn(servers, cell.box)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SourceAnswer.Unreachable
                    }
                }
            when (answer) {
                is SourceAnswer.Answered -> {
                    failedAt.remove(cell)
                    keep(cell, answer.value)
                    if (shown) mutableState.value = mutableState.value.copy(places = placesInView())
                    showFailures()
                }

                SourceAnswer.Unreachable -> {
                    // Turned off meanwhile: turned on again, the cell is asked at once.
                    if (shown && online) failedAt[cell] = clock.now()
                    showFailures(justFailed = true)
                    // The other cells would most likely fail alike: asked at the next rest or Try again.
                    return
                }
            }
        }
    }

    /**
     * Whether a cell in view has no answer because no server gave one: said in [state] and in [health]
     * when it starts and each time a cell fails ([justFailed], also after Try again, which waits for
     * that word); taken back once none in view has or the phone goes offline.
     */
    private fun showFailures(justFailed: Boolean = false) {
        val failing = online && shown && inView.any { it in failedAt }
        mutableState.value = mutableState.value.copy(unreachable = failing)
        if (!failing) {
            recoverOutage()
        } else if (justFailed || !reportedOutage) {
            reportedOutage = true
            health?.failed(ServicePart.Wheelchair)
        }
    }

    private fun keep(
        cell: WheelchairCell,
        places: List<WheelchairPlace>,
    ) {
        val all = kept.value - cell + (cell to Kept(places, places.associateBy { it.osm }, clock.now()))
        // The oldest cells out of view go first.
        val over = all.size - maxCells
        kept.value =
            if (over <= 0) {
                all
            } else {
                all -
                    all.entries
                        .filter { it.key !in inView }
                        .sortedBy { it.value.at }
                        .take(over)
                        .map { it.key }
                        .toSet()
            }
    }

    private fun placesInView(): List<WheelchairPlace> {
        val now = clock.now()
        return inView.flatMap { cell -> freshKept(cell, now)?.places ?: offlineInView[cell].orEmpty() }
    }

    private fun recoverOutage() {
        if (!reportedOutage) return
        reportedOutage = false
        health?.recovered(ServicePart.Wheelchair)
    }

    companion object {
        /** From this zoom the layer asks and draws: a phone's view then covers one to four cells. */
        const val MIN_ZOOM = 16.0

        /** The cells kept while the app runs: some 40 km² of a city, a few MB. */
        const val MAX_CELLS = 32

        /** The most cells one view asks for (a tablet at [MIN_ZOOM] covers six). */
        const val MAX_VIEW_CELLS = 9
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
