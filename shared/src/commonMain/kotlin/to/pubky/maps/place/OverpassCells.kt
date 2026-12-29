package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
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
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.reaches
import to.pubky.maps.links.OsmId
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.submitFormLimited
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.UnmappedRegionException
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.readSearchTextOrThrow
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.floor
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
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
    val box: GeoBox get() = box(STEP)

    fun box(step: Double): GeoBox =
        GeoBox(
            west = (x * step).coerceAtLeast(-180.0),
            south = (y * step).coerceAtLeast(-90.0),
            east = ((x + 1) * step).coerceAtMost(180.0),
            north = ((y + 1) * step).coerceAtMost(90.0),
        )

    companion object {
        /** 1/64°: an exact binary fraction, so a cell's edges are written without rounding. */
        const val STEP = 1.0 / 64
    }
}

/** The grid cells [view] touches at [step]-degree spacing, the one nearest its centre first. */
internal fun cellsOf(
    view: GeoBox,
    step: Double = GridCell.STEP,
): List<GridCell> {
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

/** The [step]-degree grid cell that holds ([lat], [lon]), matching [cellsOf]. */
internal fun gridCellOf(
    lat: Double,
    lon: Double,
    step: Double = GridCell.STEP,
): GridCell = GridCell(floor(lon / step).toInt(), floor(lat / step).toInt())

/** The smallest box that holds every cell in [cells] at [step]-degree spacing (non-empty). */
internal fun boxOf(
    cells: List<GridCell>,
    step: Double = GridCell.STEP,
): GeoBox =
    GeoBox(
        west = cells.minOf { it.box(step).west },
        south = cells.minOf { it.box(step).south },
        east = cells.maxOf { it.box(step).east },
        north = cells.maxOf { it.box(step).north },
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
 * Posts [query] to the servers of [servers] resolved for [box] via [ServerDefaults.overpassServersForBox]
 * in order; one that fails (no connection, timeout, error status, an answer that was cut off or is
 * an error page) hands over to the next, and a 429 or error is backed off in [fallback]. So does
 * one that holds no map of the cell (no street or path in it) without triggering error backoff: a
 * server may hold one region only. A cell is taken as empty when the server has its streets and no
 * place, or when every server of the list holds no map of it.
 */
internal suspend fun <T> fetchOverpassCell(
    client: HttpClient,
    fallback: ServerFallback,
    servers: List<String>,
    box: GeoBox,
    query: String,
    timeoutSeconds: Int,
    parse: (String) -> OverpassCellAnswer<T>?,
): SourceAnswer<List<T>> =
    fetchOverpassWithFallback(
        client = client,
        fallback = fallback,
        servers = servers,
        box = box,
        query = query,
        timeoutSeconds = timeoutSeconds,
        onAllUnmapped = { emptyList() },
    ) { text ->
        val parsed = parse(text) ?: return@fetchOverpassWithFallback null
        if (!parsed.mapped && parsed.places.isEmpty()) throw OverpassCellUnmapped()
        parsed.places
    }

/**
 * Shared Overpass HTTP POST helper with continent server routing, [ResponseLimits.SEARCH_AND_PLACE_BYTES]
 * cap, [ServerFallback] cooldown/failover and [UnmappedRegionException] handover.
 */
internal suspend fun <T> fetchOverpassWithFallback(
    client: HttpClient,
    fallback: ServerFallback,
    servers: List<String>,
    box: GeoBox,
    query: String,
    timeoutSeconds: Int,
    onAllUnmapped: (() -> T)? = null,
    parseOrThrowUnmapped: (String) -> T?,
): SourceAnswer<T> {
    CountryLanguages.ensureLoaded()
    val orderedServers = ServerDefaults.overpassServersForBox(servers, box)
    var unmapped = 0
    val answer =
        fallback.first(orderedServers) { server ->
            val text =
                client.submitFormLimited(
                    server,
                    parameters { append("data", query) },
                    ResponseLimits.SEARCH_AND_PLACE_BYTES,
                    block = {
                        timeout {
                            connectTimeoutMillis = CONNECT_TIMEOUT_MS
                            socketTimeoutMillis = (timeoutSeconds + 10) * 1_000L
                            requestTimeoutMillis = (timeoutSeconds + 5) * 1_000L
                        }
                    },
                ) { response ->
                    response.readSearchTextOrThrow(ResponseLimits.SEARCH_AND_PLACE_BYTES)
                }
            val parsed =
                withContext(Dispatchers.Default) {
                    try {
                        parseOrThrowUnmapped(text)
                    } catch (e: UnmappedRegionException) {
                        unmapped++
                        throw e
                    }
                } ?: throw OverpassCellCutOff()
            parsed
        }
    if (onAllUnmapped != null && answer == SourceAnswer.Unreachable && orderedServers.isNotEmpty() && unmapped == orderedServers.size) {
        return SourceAnswer.Answered(onAllUnmapped(), orderedServers.last())
    }
    return answer
}

/** Exponential backoff shared across cell and route Overpass caches. */
internal fun exponentialBackoff(
    times: Int,
    base: Duration,
    max: Duration,
): Duration {
    val factor = 1 shl (times - 1).coerceIn(0, 4)
    return (base * factor).coerceAtMost(max)
}

private const val CONNECT_TIMEOUT_MS = 10_000L

/** An Overpass answer that ended before the query's end line. */
private class OverpassCellCutOff : Exception("The Overpass answer was cut off")

/** An Overpass answer with no street and no place in the cell: the next server may hold its map. */
internal class OverpassCellUnmapped : UnmappedRegionException("The Overpass server holds no map of the cell")

/** What the map draws of a cell-backed Overpass layer. */
data class CellLayerState<P>(
    /** The places of the cells in view that have answered. */
    val places: List<P> = emptyList(),
    /** Off, or further out than the layer's minimum zoom: nothing is drawn or asked. */
    val zoomedOut: Boolean = true,
    /** No server of the list answered for a cell in view. */
    val unreachable: Boolean = false,
    /** True while cells in view are still being read from disk/offline or asked online. */
    val loading: Boolean = false,
    /** True when at least one cell in view failed its last online fetch (even before [minFailuresForNotice]). */
    val hasFailedCellInView: Boolean = false,
)

/**
 * Runs a cell-backed Overpass map layer. When the camera rests at [minZoom] or closer with a
 * connection, the [GridCell]s in view ([cellsOf]) that the phone does not hold (in memory or in
 * [diskCache]) are asked one at a time, nearest the centre first; each answer is drawn as it comes
 * and kept while the app runs (up to [maxCells] cells, each for [maxAge]) and optionally on disk,
 * so panning back or restarting asks nothing. Without a connection or in Offline mode, and while
 * Overpass has not answered a cell yet, it draws the places kept on the phone ([offline]), asking
 * no server and reporting no outage. A cell no server answered online backs off exponentially from
 * [retryAfter] up to [maxRetryAfter] (or until Try again), and the layer names the outage in
 * [health] once at least [minFailuresForNotice] consecutive failed cells occur while a failed cell
 * remains in view. Call it on the main thread.
 */
internal class OverpassCellLayer<P : Any>(
    private val servicePart: ServicePart,
    private val fetch: suspend (List<String>, GeoBox) -> SourceAnswer<List<P>>,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
    private val clock: Clock = Clock.System,
    private val maxAge: Duration = DEFAULT_MAX_AGE,
    private val retryAfter: Duration = 1.minutes,
    private val maxRetryAfter: Duration = DEFAULT_MAX_RETRY_AFTER,
    private val maxCells: Int = DEFAULT_MAX_CELLS,
    private val minZoom: Double = DEFAULT_MIN_ZOOM,
    private val maxViewCells: Int = DEFAULT_MAX_VIEW_CELLS,
    private val cellStep: Double = GridCell.STEP,
    private val minFailuresForNotice: Int = 1,
    private val offline: (suspend (GeoBox) -> List<P>)? = null,
    private val diskCache: OverpassCellCache<P>? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val osmOf: (P) -> OsmId,
    private val latOf: (P) -> Double,
    private val lonOf: (P) -> Double,
    private val detailFactsOf: (P) -> Map<String, String>,
    private val requestMutex: Mutex? = null,
    private val onTryAgain: (suspend () -> Unit)? = null,
) : KeptPlaceDetails {
    private val mutableState = MutableStateFlow(CellLayerState<P>())
    val state: StateFlow<CellLayerState<P>> = mutableState.asStateFlow()

    private class Kept<P>(
        val places: List<P>,
        val byElement: Map<OsmId, P>,
        val at: Instant,
    )

    private class CellFailure(
        val times: Int,
        val at: Instant,
        val retryNow: Boolean = false,
    )

    // A flow for its value only: [detailsOf] reads it from another thread.
    private val kept = MutableStateFlow<Map<GridCell, Kept<P>>>(emptyMap())
    private val failedAt = HashMap<GridCell, CellFailure>()
    private var consecutiveFailures = 0

    private var job: Job? = null
    private var offlineJob: Job? = null
    private var offlineToken = 0L
    private var asking = false
    private var readingOffline = false
    private var pendingTryAgain = false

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
        // Keep each cell's failure count until a fetch succeeds so failed retries keep the outage notice up.
        for (cell in retried) {
            val prev = failedAt[cell] ?: continue
            failedAt[cell] = CellFailure(times = prev.times, at = prev.at, retryNow = true)
        }
        // Still missing until the answer: the notice stays and is told again by the answer.
        if (job?.isActive == true) {
            pendingTryAgain = true
        } else {
            pendingTryAgain = false
            asking = true
            job =
                scope.launch {
                    onTryAgain?.invoke()
                    loadAndAskMissing()
                }
            emitCurrentState()
        }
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
        if (!online) {
            failedAt.clear()
            consecutiveFailures = 0
        }
        if (!(zoom reaches minZoom)) {
            inView = emptyList()
            offlineInView = emptyMap()
            offlineToken++
            offlineJob?.cancel()
            readingOffline = false
            consecutiveFailures = 0
            mutableState.value =
                mutableState.value.copy(
                    places = emptyList(),
                    zoomedOut = true,
                    loading = false,
                    hasFailedCellInView = false,
                )
        } else {
            inView = cellsOf(view, cellStep).take(maxViewCells)
            val now = clock.now()
            val missing = inView.filter { freshKept(it, now) == null }
            if (inView.isNotEmpty() && missing.isEmpty()) consecutiveFailures = 0
            offlineInView = offlineInView.filterKeys { it in missing }
            refreshOffline(missing)
            if (online || diskCache != null) {
                asking = true
                if (job?.isActive != true) {
                    job = scope.launch { loadAndAskMissing() }
                }
            }
            emitCurrentState()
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
        asking = false
        readingOffline = false
        pendingTryAgain = false
        failedAt.clear()
        consecutiveFailures = 0
        inView = emptyList()
        offlineInView = emptyMap()
        offlineToken++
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
        val token = ++offlineToken
        offlineJob?.cancel()
        val keptOffline = offline
        if (keptOffline == null || missing.isEmpty()) {
            offlineInView = emptyMap()
            readingOffline = false
            return
        }
        val cells = missing.toSet()
        val box = boxOf(missing, cellStep)
        readingOffline = true
        offlineJob =
            scope.launch {
                try {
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
                    if (!shown || offlineToken != token) return@launch
                    offlineInView =
                        loaded
                            .filter { geoPointOrNull(latOf(it), lonOf(it)) != null }
                            .groupBy { gridCellOf(latOf(it), lonOf(it), cellStep) }
                            .filterKeys { it in cells }
                } finally {
                    if (offlineToken == token) {
                        readingOffline = false
                        if (shown && inView.isNotEmpty()) emitCurrentState()
                    }
                }
            }
    }

    private fun freshKept(
        cell: GridCell,
        now: Instant,
    ): Kept<P>? = kept.value[cell]?.takeIf { now - it.at < maxAge }

    private suspend fun loadFromDisk(checked: MutableSet<GridCell>) {
        val disk = diskCache ?: return
        var loadedAny = false
        for (cell in inView.toList()) {
            val now = clock.now()
            if (freshKept(cell, now) != null || !checked.add(cell)) continue
            val cached =
                withContext(io) {
                    try {
                        disk.read(cell)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            if (cached != null && now - cached.fetchedAt < maxAge) {
                keep(cell, cached.places, cached.fetchedAt)
                loadedAny = true
            }
        }
        if (loadedAny) {
            val now = clock.now()
            if (inView.isNotEmpty() && inView.all { freshKept(it, now) != null }) {
                consecutiveFailures = 0
                showFailures()
            }
            if (shown) emitCurrentState()
        }
    }

    private suspend fun loadAndAskMissing() {
        asking = true
        if (shown && inView.isNotEmpty()) emitCurrentState()
        try {
            val checkedDisk = HashSet<GridCell>()
            while (true) {
                loadFromDisk(checkedDisk)
                if (online) {
                    askMissing(checkedDisk)
                    return
                }
                val now = clock.now()
                val hasUnchecked =
                    diskCache != null &&
                        inView.any { freshKept(it, now) == null && it !in checkedDisk }
                if (!hasUnchecked) return
            }
        } finally {
            asking = false
            if (shown && inView.isNotEmpty()) emitCurrentState()
        }
    }

    /** The cells in view that need asking, one at a time, until none is left; the view may move meanwhile. */
    private suspend fun askMissing(checkedDisk: MutableSet<GridCell>) {
        while (online) {
            if (pendingTryAgain) {
                pendingTryAgain = false
                onTryAgain?.invoke()
            }
            loadFromDisk(checkedDisk)
            val now = clock.now()
            val cell =
                inView.firstOrNull { cell ->
                    val held = freshKept(cell, now)
                    val failed = failedAt[cell]
                    held == null && (failed == null || failed.retryNow || now - failed.at >= cellBackoff(failed))
                }
            if (cell == null) {
                showFailures()
                return
            }
            val answer =
                if (servers.isEmpty()) {
                    SourceAnswer.Unreachable
                } else {
                    try {
                        requestMutex?.withLock { fetch(servers, cell.box(cellStep)) } ?: fetch(servers, cell.box(cellStep))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SourceAnswer.Unreachable
                    }
                }
            when (answer) {
                is SourceAnswer.Answered -> {
                    failedAt.remove(cell)
                    consecutiveFailures = 0
                    val fetchedAt = clock.now()
                    keep(cell, answer.value, fetchedAt)
                    diskCache?.let { disk ->
                        withContext(io) {
                            try {
                                disk.write(cell, answer.value, fetchedAt, fetchedAt - maxAge)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                    }
                    if (shown) emitCurrentState()
                    showFailures()
                }

                SourceAnswer.Unreachable -> {
                    if (shown && online) {
                        val prev = failedAt[cell]
                        failedAt[cell] = CellFailure(times = (prev?.times ?: 0) + 1, at = clock.now(), retryNow = false)
                        consecutiveFailures++
                    }
                    showFailures(justFailed = true)
                    loadFromDisk(checkedDisk)
                    if (!pendingTryAgain) {
                        failedAt.entries.forEach { (k, v) ->
                            if (v.retryNow) failedAt[k] = CellFailure(times = v.times, at = v.at, retryNow = false)
                        }
                        return
                    }
                }
            }
        }
    }

    private fun cellBackoff(failure: CellFailure): Duration = exponentialBackoff(failure.times, retryAfter, maxRetryAfter)

    private fun showFailures(justFailed: Boolean = false) {
        val failing =
            online &&
                shown &&
                inView.any { it in failedAt } &&
                (
                    consecutiveFailures >= minFailuresForNotice ||
                        inView.any { (failedAt[it]?.times ?: 0) >= minFailuresForNotice }
                )
        mutableState.value =
            mutableState.value.copy(
                unreachable = failing,
                hasFailedCellInView = online && shown && inView.any { it in failedAt },
            )
        if (!failing) {
            recoverOutage()
        } else if (justFailed || !reportedOutage) {
            reportedOutage = true
            health?.failed(servicePart, reporter = this)
        }
    }

    private fun emitCurrentState() {
        if (!shown || inView.isEmpty()) return
        mutableState.value =
            mutableState.value.copy(
                places = placesInView(),
                zoomedOut = false,
                loading = asking || readingOffline,
                hasFailedCellInView = online && inView.any { it in failedAt },
            )
    }

    private fun keep(
        cell: GridCell,
        places: List<P>,
        at: Instant = clock.now(),
    ) {
        val all = kept.value - cell + (cell to Kept(places, places.associateBy(osmOf), at))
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
        const val DEFAULT_MAX_CELLS = 128
        const val DEFAULT_MAX_VIEW_CELLS = 9
        val DEFAULT_MAX_AGE = 7.days
        val DEFAULT_MAX_RETRY_AFTER = 16.minutes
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
    return if (merged.size == area.facts.size && !newerLayers.any { it.askedPlugs && !area.askedPlugs }) {
        area
    } else {
        KeptDetails(merged, area.fetchedAt, askedPlugs = area.askedPlugs || newerLayers.any { it.askedPlugs })
    }
}
