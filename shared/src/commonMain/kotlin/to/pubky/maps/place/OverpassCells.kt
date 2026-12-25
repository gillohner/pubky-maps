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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.links.OsmId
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

/**
 * A cell of the [STEP]-degree grid an Overpass map layer asks by (about 1.2 km by 1.7 km in
 * Zürich): a request names a cell, never the view itself, and two views over the same streets ask
 * the same query.
 */
data class GridCell(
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
internal fun cellsOf(view: GeoBox): List<GridCell> {
    val step = GridCell.STEP
    val west = floor(view.west / step).toInt()
    // An edge exactly on the grid touches no cell beyond it.
    val east = (kotlin.math.ceil(view.east / step).toInt() - 1).coerceAtLeast(west)
    val south = floor(view.south / step).toInt()
    val north = (kotlin.math.ceil(view.north / step).toInt() - 1).coerceAtLeast(south)
    val centreX = (view.west + view.east) / 2 / step
    val centreY = (view.south + view.north) / 2 / step
    return (west..east)
        .flatMap { x -> (south..north).map { y -> GridCell(x, y) } }
        .sortedBy { cell ->
            val dx = cell.x + 0.5 - centreX
            val dy = cell.y + 0.5 - centreY
            dx * dx + dy * dy
        }
}

/** The 1/64° grid cell that holds ([lat], [lon]), matching [cellsOf]. */
internal fun gridCellOf(
    lat: Double,
    lon: Double,
): GridCell = GridCell(floor(lon / GridCell.STEP).toInt(), floor(lat / GridCell.STEP).toInt())

/** The smallest box that holds every cell in [cells] (non-empty). */
internal fun boxOf(cells: List<GridCell>): GeoBox =
    GeoBox(
        west = cells.minOf { it.box.west },
        south = cells.minOf { it.box.south },
        east = cells.maxOf { it.box.east },
        north = cells.maxOf { it.box.north },
    )

/**
 * Whether an offline place of OpenStreetMap tag ([key], [value], [line]) is a place badge on an
 * Overpass map layer: streets, paths, platforms, stop positions and routes are left out, while bus
 * stops and elevators stay.
 */
internal fun isPoiDetailsKind(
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

/** An answer to a grid-cell Overpass query: its places, and whether the server holds a map of the cell. */
internal data class OverpassCellAnswer<T>(
    val places: List<T>,
    /** The server has streets or paths in the cell: an answer without places is the cell's own. */
    val mapped: Boolean,
)

/**
 * Posts [query] to the servers of [servers] in order; one that fails (no connection, timeout,
 * error status, an answer that was cut off or is an error page) hands over to the next, and a 429
 * is skipped until its Retry-After ([fallback]). So does one that holds no map of the cell (no
 * street or path in it): a server may hold one region only. A cell is taken as empty when the
 * server has its streets and no place, or when every server of the list holds no map of it.
 */
internal suspend fun <T> fetchOverpassCell(
    client: HttpClient,
    fallback: ServerFallback,
    servers: List<String>,
    query: String,
    timeoutSeconds: Int,
    parse: (String) -> OverpassCellAnswer<T>?,
): SourceAnswer<List<T>> {
    var unmapped = 0
    val answer =
        fallback.first(servers) { server ->
            val response =
                client.submitForm(server, parameters { append("data", query) }) {
                    timeout { requestTimeoutMillis = (timeoutSeconds + 5) * 1_000L }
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
            val parsed = withContext(Dispatchers.Default) { parse(text) } ?: throw OverpassCellCutOff()
            if (!parsed.mapped && parsed.places.isEmpty()) {
                unmapped++
                throw OverpassCellUnmapped()
            }
            parsed.places
        }
    if (answer == SourceAnswer.Unreachable && servers.isNotEmpty() && unmapped == servers.size) {
        return SourceAnswer.Answered(emptyList(), servers.last())
    }
    return answer
}

/** An Overpass answer that ended before the query's end line. */
private class OverpassCellCutOff : Exception("The Overpass answer was cut off")

/** An Overpass answer with no street and no place in the cell: the next server may hold its map. */
private class OverpassCellUnmapped : Exception("The Overpass server holds no map of the cell")

/** What the map draws of a cell-backed Overpass layer. */
data class CellLayerState<P>(
    /** The places of the cells in view that have answered. */
    val places: List<P> = emptyList(),
    /** Off, or further out than the layer's minimum zoom: nothing is drawn or asked. */
    val zoomedOut: Boolean = true,
    /** No server of the list answered for a cell in view. */
    val unreachable: Boolean = false,
)

/**
 * Runs a cell-backed Overpass map layer. When the camera rests at [minZoom] or closer with a
 * connection, the [GridCell]s in view ([cellsOf]) that the phone does not hold are asked one at a
 * time, nearest the centre first; each answer is drawn as it comes and kept while the app runs (up
 * to [maxCells] cells, each for [maxAge]), so panning back asks nothing. Without a connection or in
 * Offline mode, and while Overpass has not answered a cell yet, it draws the places kept on the
 * phone ([offline]), asking no server and reporting no outage. A cell no server answered online is
 * not asked again for [retryAfter] (or until Try again), and the layer names the outage in [health]
 * while a cell in view has no answer. Call it on the main thread.
 */
internal class OverpassCellLayer<P : Any>(
    private val servicePart: ServicePart,
    private val fetch: suspend (List<String>, GeoBox) -> SourceAnswer<List<P>>,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
    private val clock: Clock = Clock.System,
    private val maxAge: Duration = 1.days,
    private val retryAfter: Duration = 1.minutes,
    private val maxCells: Int = DEFAULT_MAX_CELLS,
    private val minZoom: Double = DEFAULT_MIN_ZOOM,
    private val maxViewCells: Int = DEFAULT_MAX_VIEW_CELLS,
    private val offline: (suspend (GeoBox) -> List<P>)? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val osmOf: (P) -> OsmId,
    private val latOf: (P) -> Double,
    private val lonOf: (P) -> Double,
    private val detailFactsOf: (P) -> Map<String, String>,
    private val requestMutex: Mutex? = null,
) : KeptPlaceDetails {
    private val mutableState = MutableStateFlow(CellLayerState<P>())
    val state: StateFlow<CellLayerState<P>> = mutableState.asStateFlow()

    private class Kept<P>(
        val places: List<P>,
        val byElement: Map<OsmId, P>,
        val at: Instant,
    )

    // A flow for its value only: [detailsOf] reads it from another thread.
    private val kept = MutableStateFlow<Map<GridCell, Kept<P>>>(emptyMap())
    private val failedAt = HashMap<GridCell, Instant>()

    private var job: Job? = null
    private var offlineJob: Job? = null

    /** The cells of the view the camera last rested on, nearest the centre first. */
    private var inView: List<GridCell> = emptyList()

    /** Offline places for cells in [inView] without a fresh Overpass answer in [kept]. */
    private var offlineInView: Map<GridCell, List<P>> = emptyMap()
    private var servers: List<String> = emptyList()
    private var online = true

    /** The layer is on: [hide] was not called since the last [onCameraIdle]. */
    private var shown = false
    private var reportedOutage = false

    init {
        health?.whenTriedAgain(servicePart) { tryAgain() }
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
        if (zoom < minZoom) {
            inView = emptyList()
            offlineInView = emptyMap()
            offlineJob?.cancel()
            mutableState.value = mutableState.value.copy(places = emptyList(), zoomedOut = true)
        } else {
            inView = cellsOf(view).take(maxViewCells)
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
     * Stops drawing and asking; the places kept stay for the next time the layer is on, and a cell
     * that failed is asked at once then (the user turning the layer on asks, as Try again does). A
     * cell being asked is let finish and kept: asked again at once, Overpass would refuse the same
     * query as a duplicate.
     */
    fun hide() {
        shown = false
        failedAt.clear()
        inView = emptyList()
        offlineInView = emptyMap()
        offlineJob?.cancel()
        mutableState.value = CellLayerState()
        recoverOutage()
    }

    override fun detailsOf(osm: OsmId): KeptDetails? =
        kept.value.values.firstNotNullOfOrNull { cell ->
            cell.byElement[osm]?.let { place -> KeptDetails(detailFactsOf(place), cell.at.toEpochMilliseconds()) }
        }

    /** Freshly cached places from any loaded cells matching [predicate]. */
    internal fun cachedPlacesWhere(predicate: (P) -> Boolean): List<P> {
        val now = clock.now()
        return kept.value.values
            .filter { now - it.at < maxAge }
            .flatMap { it.places }
            .filter(predicate)
    }

    /** Freshly cached places from any loaded cells whose grid cell matches [cellMatches]. */
    internal fun cachedPlacesInCells(cellMatches: (GridCell) -> Boolean): List<P> {
        val now = clock.now()
        return kept.value.entries
            .filter { (cell, entry) -> now - entry.at < maxAge && cellMatches(cell) }
            .flatMap { it.value.places }
    }

    private fun refreshOffline(missing: List<GridCell>) {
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
                            keptOffline(box)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emptyList()
                        }
                    }
                if (!shown) return@launch
                offlineInView = loaded.groupBy { gridCellOf(latOf(it), lonOf(it)) }.filterKeys { it in cells }
                mutableState.value = mutableState.value.copy(places = placesInView())
            }
    }

    private fun freshKept(
        cell: GridCell,
        now: Instant,
    ): Kept<P>? = kept.value[cell]?.takeIf { now - it.at < maxAge }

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
                        requestMutex?.withLock { fetch(servers, cell.box) } ?: fetch(servers, cell.box)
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
                    if (shown && online) failedAt[cell] = clock.now()
                    showFailures(justFailed = true)
                    return
                }
            }
        }
    }

    private fun showFailures(justFailed: Boolean = false) {
        val failing = online && shown && inView.any { it in failedAt }
        mutableState.value = mutableState.value.copy(unreachable = failing)
        if (!failing) {
            recoverOutage()
        } else if (justFailed || !reportedOutage) {
            reportedOutage = true
            health?.failed(servicePart, reporter = this)
        }
    }

    private fun keep(
        cell: GridCell,
        places: List<P>,
    ) {
        val all = kept.value - cell + (cell to Kept(places, places.associateBy(osmOf), clock.now()))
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

    private fun placesInView(): List<P> {
        val now = clock.now()
        return inView
            .flatMap { cell -> freshKept(cell, now)?.places ?: offlineInView[cell].orEmpty() }
            .distinctBy(osmOf)
    }

    private fun recoverOutage() {
        if (!reportedOutage) return
        reportedOutage = false
        health?.recovered(servicePart, reporter = this)
    }

    companion object {
        const val DEFAULT_MIN_ZOOM = 16.0
        const val DEFAULT_MAX_CELLS = 32
        const val DEFAULT_MAX_VIEW_CELLS = 9
    }
}

/**
 * Combines kept OpenStreetMap details from a region or custom offline area ([area]) with live
 * Overpass layer details ([layers]): [area] wins for every tag it holds, and a live layer newer
 * than [area] fills in tags [area] lacks (for example `diet:vegan` from an older region pack).
 */
internal fun mergeKeptDetails(
    area: KeptDetails?,
    vararg layers: KeptDetails?,
): KeptDetails? {
    val newerLayers = layers.filterNotNull().filter { area == null || it.fetchedAt > area.fetchedAt }
    if (area == null) {
        if (newerLayers.isEmpty()) return null
        return KeptDetails(buildMap { newerLayers.forEach { putAll(it.facts) } }, newerLayers.minOf { it.fetchedAt })
    }
    if (newerLayers.isEmpty()) return area
    val merged =
        buildMap {
            putAll(area.facts)
            for (layer in newerLayers) {
                for ((key, value) in layer.facts) {
                    if (key !in this) put(key, value)
                }
            }
        }
    return if (merged.size == area.facts.size) area else KeptDetails(merged, area.fetchedAt)
}
