package to.pubky.maps.routes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.routing.Directions
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.gpxFileName
import to.pubky.maps.tracks.trimGpxForShare
import to.pubky.maps.write.Kept
import kotlin.time.Clock

/** One-off notice for the user after saving, renaming, deleting or opening a saved route. */
data class SavedRouteMessage(
    val text: String,
    val undo: (() -> Unit)? = null,
)

/** Current list of routes and GPX tracks kept on this phone or privately on the user's homeserver. */
data class SavedRoutesState(
    val routes: List<SavedRoute> = emptyList(),
    val loaded: Boolean = false,
)

/**
 * Optional homeserver backend for private `route` posts (`/priv/maps/v1/posts/`), supplied when
 * Settings → Experimental → Typed posts is wired.
 */
interface PrivateRoutesBridge {
    val routes: StateFlow<List<OwnPrivateRoute>>

    /** True when new saves should go privately to `/priv/maps/v1/posts/` instead of phone-only storage. */
    fun canSavePrivate(): Boolean

    fun normalizeUri(uri: String): String = uri

    fun save(
        draft: PrivateRouteDraft,
        routeSignature: String? = null,
        gpxHash: String? = null,
        onQueued: (SavedRoute?) -> Unit = {},
    )

    fun rename(
        uri: String,
        name: String,
    )

    fun delete(
        uri: String,
        name: String,
    )

    fun refresh()
}

/**
 * Manages routes and GPX tracks saved on this phone (and privately under `/priv/maps/v1/posts/`
 * when Experimental typed posts are on): loading at start, saving from planned directions or an
 * opened GPX track (with toggle/Undo), renaming, sharing as GPX (with optional 200 m end trimming),
 * opening onto the map, and deleting with Undo.
 */
class SavedRoutesController(
    private val store: SavedRoutesStore?,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
    private val processing: CoroutineDispatcher = Dispatchers.Default,
    private val privateRoutes: PrivateRoutesBridge? = null,
) {
    private val _state = MutableStateFlow(SavedRoutesState())
    val state: StateFlow<SavedRoutesState> = _state.asStateFlow()

    private val _mapMessages = Channel<SavedRouteMessage>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val mapMessages: Flow<SavedRouteMessage> = _mapMessages.receiveAsFlow()

    private val _screenMessages = Channel<SavedRouteMessage>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val screenMessages: Flow<SavedRouteMessage> = _screenMessages.receiveAsFlow()

    private val opMutex = Mutex()
    private var phoneRoutes: List<SavedRoute> = emptyList()
    private var remoteRoutes: List<OwnPrivateRoute> = emptyList()
    private var phoneLoaded = false
    private var loadJob: Job? = null
    private var shareJob: Job? = null
    private var nextSeq = 0L

    init {
        if (privateRoutes != null) {
            scope.launch {
                privateRoutes.routes.collectLatest { incoming ->
                    opMutex.withLock {
                        remoteRoutes = incoming
                        publishLocked()
                    }
                }
            }
        }
    }

    /** Loads the saved routes list from disk once; safe to call repeatedly. */
    fun load() {
        if (loadJob != null) return
        val s = store
        if (s == null) {
            phoneRoutes = emptyList()
            phoneLoaded = true
            _state.value = SavedRoutesState(routes = mergedRoutesLocked(), loaded = true)
            return
        }
        loadJob =
            scope.launch {
                val disk = runCatchingExceptCancel { s.list() }.orEmpty()
                opMutex.withLock {
                    // Merge any routes saved before disk load finished so optimistic saves are never lost.
                    val existing = phoneRoutes
                    phoneRoutes =
                        (existing + disk.filter { d -> existing.none { it.id == d.id } })
                            .sortedByDescending { it.savedAt }
                    phoneLoaded = true
                    publishLocked()
                }
            }
    }

    /** Refreshes private `route` posts from the homeserver when Experimental typed posts are on. */
    fun refreshPrivate() {
        privateRoutes?.refresh()
    }

    /** True if the found planned [directions] to [placeName] matches a saved route on phone or homeserver. */
    fun isPlannedRouteSaved(
        placeName: String,
        directions: Directions,
    ): Boolean {
        val sig = plannedRouteSignature(placeName, directions) ?: return false
        return _state.value.routes.any { it.routeSignature == sig }
    }

    /** True if the opened [track] (by its GPX SHA-256 hash) is already saved on phone or homeserver. */
    fun isTrackSaved(track: OpenTrack?): Boolean {
        val hash = track?.gpxHash ?: return false
        return _state.value.routes.any { it.gpxHash == hash }
    }

    /** Saves [directions] to [placeName] (privately on homeserver or on phone), or removes it (with Undo). */
    fun toggleSavePlannedRoute(
        placeName: String,
        directions: Directions,
    ) {
        val sig = plannedRouteSignature(placeName, directions) ?: return
        scope.launch {
            loadJob?.join()
            opMutex.withLock {
                val existing = _state.value.routes.firstOrNull { it.routeSignature == sig }
                if (existing != null) {
                    removeWithUndoLocked(existing, _mapMessages)
                    return@withLock
                }
                if (_state.value.routes.size >= MAX_SAVED_ROUTES) {
                    _mapMessages.trySend(SavedRouteMessage(LIMIT_REACHED))
                    return@withLock
                }
                val bridge = privateRoutes?.takeIf { it.canSavePrivate() }
                if (bridge != null) {
                    val draft =
                        withContext(processing) {
                            toPrivateRouteDraft(placeName, directions, bridge::normalizeUri)
                        }
                    if (draft != null) {
                        bridge.save(draft, routeSignature = sig) { queued ->
                            if (queued == null) {
                                _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                            } else {
                                _mapMessages.trySend(SavedRouteMessage("Kept “${queued.name}”"))
                            }
                        }
                        return@withLock
                    }
                }
                val built =
                    withContext(processing) {
                        val file = savedRouteGpxForDirections(placeName, directions) ?: return@withContext null
                        val now = clock.now().toEpochMilliseconds()
                        val id = nextId(now)
                        val route = savedRouteFromDirections(id, placeName, directions, file.text, now) ?: return@withContext null
                        route to file.text
                    } ?: return@withLock
                val (route, gpxText) = built
                val sameHash = route.gpxHash?.let { h -> _state.value.routes.firstOrNull { it.gpxHash == h } }
                if (sameHash != null) {
                    removeWithUndoLocked(sameHash, _mapMessages)
                    return@withLock
                }
                if (!persistSavePhoneLocked(route, gpxText)) {
                    _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                    return@withLock
                }
                _mapMessages.trySend(SavedRouteMessage("Kept “${route.name}”"))
            }
        }
    }

    /** Saves an opened [track] (privately on homeserver when it has a line, else on phone), or removes it (with Undo). */
    fun toggleSaveTrack(
        track: OpenTrack,
        readKeptGpx: suspend () -> String?,
    ) {
        scope.launch {
            loadJob?.join()
            opMutex.withLock {
                val existingByHash = track.gpxHash?.let { h -> _state.value.routes.firstOrNull { it.gpxHash == h } }
                if (existingByHash != null) {
                    removeWithUndoLocked(existingByHash, _mapMessages)
                    return@withLock
                }
                if (_state.value.routes.size >= MAX_SAVED_ROUTES) {
                    _mapMessages.trySend(SavedRouteMessage(LIMIT_REACHED))
                    return@withLock
                }
                val bridge = privateRoutes?.takeIf { it.canSavePrivate() }
                if (bridge != null && track.track.lines.any { it.size >= 2 }) {
                    val draft =
                        withContext(processing) {
                            toPrivateRouteDraft(track, normalizeUri = bridge::normalizeUri)
                        }
                    if (draft != null) {
                        bridge.save(draft, gpxHash = track.gpxHash) { queued ->
                            if (queued == null) {
                                _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                            } else {
                                _mapMessages.trySend(SavedRouteMessage("Kept “${queued.name}”"))
                            }
                        }
                        return@withLock
                    }
                }
                val keptText = runCatchingExceptCancel { readKeptGpx() }
                val built =
                    withContext(processing) {
                        val text = keptText ?: fallbackGpxForTrack(track)
                        val now = clock.now().toEpochMilliseconds()
                        val id = nextId(now)
                        savedRouteFromTrack(id, track, text, now) to text
                    }
                val (route, gpxText) = built
                val sameHash = route.gpxHash?.let { h -> _state.value.routes.firstOrNull { it.gpxHash == h } }
                if (sameHash != null) {
                    removeWithUndoLocked(sameHash, _mapMessages)
                    return@withLock
                }
                if (!persistSavePhoneLocked(route, gpxText)) {
                    _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                    return@withLock
                }
                _mapMessages.trySend(SavedRouteMessage("Kept “${route.name}”"))
            }
        }
    }

    /** Renames the saved route [id] to [rawName] (ignored when blank after normalization). */
    fun rename(
        id: String,
        rawName: String,
    ) {
        val clean = normalizeSavedRouteName(rawName)
        if (clean.isEmpty()) return
        scope.launch {
            loadJob?.join()
            opMutex.withLock {
                val current = _state.value.routes.firstOrNull { it.id == id } ?: return@withLock
                if (current.name == clean) return@withLock
                if (current.kept == Kept.Private && current.uri != null && privateRoutes != null) {
                    privateRoutes.rename(current.uri, clean)
                    return@withLock
                }
                val renamed = current.copy(name = clean)
                val ok =
                    store == null ||
                        runCatchingExceptCancel {
                            store.rename(id, clean)
                            true
                        } == true
                if (!ok) {
                    _screenMessages.trySend(SavedRouteMessage(RENAME_FAILED))
                    return@withLock
                }
                phoneRoutes = phoneRoutes.map { if (it.id == id) renamed else it }
                publishLocked()
            }
        }
    }

    /** Deletes the saved route [id] and posts a snackbar with Undo on [screenMessages]. */
    fun delete(id: String) {
        scope.launch {
            loadJob?.join()
            opMutex.withLock {
                val existing = _state.value.routes.firstOrNull { it.id == id } ?: return@withLock
                removeWithUndoLocked(existing, _screenMessages)
            }
        }
    }

    /** Restores a previously deleted phone [route] and its [gpxText], reporting failures on [channel]. */
    private fun restorePhone(
        route: SavedRoute,
        gpxText: String,
        channel: Channel<SavedRouteMessage>,
    ) {
        scope.launch {
            loadJob?.join()
            opMutex.withLock {
                if (_state.value.routes.any { it.id == route.id }) return@withLock
                if (!persistSavePhoneLocked(route, gpxText)) {
                    channel.trySend(SavedRouteMessage(SAVE_FAILED))
                }
            }
        }
    }

    /**
     * Shares the saved route [id] as a GPX file via [to], optionally cutting 200 m from both ends
     * ([trimEnds]), and ignoring rapid repeat taps.
     */
    fun share(
        id: String,
        trimEnds: Boolean = false,
        to: (SharedFile) -> Unit,
    ) {
        if (shareJob?.isActive == true) return
        shareJob =
            scope.launch {
                loadJob?.join()
                val loaded =
                    opMutex.withLock {
                        val route = _state.value.routes.firstOrNull { it.id == id } ?: return@withLock null
                        if (route.kept == Kept.Private) {
                            val remote = remoteRoutes.firstOrNull { PRIVATE_ROUTE_ID_PREFIX + it.record.id == id }
                            remote to null
                        } else {
                            val text = store?.let { runCatchingExceptCancel { it.readGpx(id) } }
                            route to text
                        }
                    } ?: return@launch
                val (target, rawPhoneGpx) = loaded
                val file =
                    when (target) {
                        is OwnPrivateRoute -> {
                            withContext(processing) { privateRouteShareFile(target.record, trimEnds) }
                        }

                        is SavedRoute -> {
                            if (rawPhoneGpx == null) {
                                null
                            } else {
                                withContext(processing) {
                                    val gpxText = trimGpxForShare(rawPhoneGpx, target.name, trimEnds) ?: return@withContext null
                                    SharedFile(gpxFileName(target.name), GPX_MIME_TYPE, gpxText)
                                }
                            }
                        }

                        else -> {
                            null
                        }
                    }
                if (file == null) {
                    _screenMessages.trySend(SavedRouteMessage(if (trimEnds) TOO_SHORT_TO_TRIM else READ_FAILED))
                    return@launch
                }
                to(file)
                delay(SHARE_COOLDOWN_MS)
            }
    }

    /** Reads the saved route [id] off the main thread and passes its name and GPX text to [openTrack]. */
    fun open(
        id: String,
        openTrack: (name: String, gpxText: String) -> Unit,
    ) {
        scope.launch {
            loadJob?.join()
            val loaded =
                opMutex.withLock {
                    val route = _state.value.routes.firstOrNull { it.id == id } ?: return@withLock null
                    if (route.kept == Kept.Private) {
                        val remote = remoteRoutes.firstOrNull { PRIVATE_ROUTE_ID_PREFIX + it.record.id == id }
                        remote?.let { it.record.draft.name to it }
                    } else {
                        val text = store?.let { runCatchingExceptCancel { it.readGpx(id) } }
                        route.name to text
                    }
                } ?: return@launch
            val (name, source) = loaded
            val text =
                when (source) {
                    is OwnPrivateRoute -> withContext(processing) { privateRouteToGpx(source.record, trimEnds = false) }
                    is String -> source
                    else -> null
                }
            if (text == null) {
                _screenMessages.trySend(SavedRouteMessage(READ_FAILED))
                return@launch
            }
            openTrack(name, text)
        }
    }

    private fun mergedRoutesLocked(): List<SavedRoute> {
        val remoteMapped = remoteRoutes.map { privateRouteToSavedRoute(it.record, it.pending) }
        return (remoteMapped + phoneRoutes).sortedByDescending { it.savedAt }
    }

    private fun publishLocked() {
        _state.value = SavedRoutesState(routes = mergedRoutesLocked(), loaded = phoneLoaded)
    }

    private suspend fun persistSavePhoneLocked(
        route: SavedRoute,
        gpxText: String,
    ): Boolean {
        val ok =
            store == null ||
                runCatchingExceptCancel {
                    store.save(route, gpxText)
                    true
                } == true
        if (!ok) return false
        phoneRoutes = (listOf(route) + phoneRoutes.filterNot { it.id == route.id }).sortedByDescending { it.savedAt }
        publishLocked()
        return true
    }

    private suspend fun removeWithUndoLocked(
        route: SavedRoute,
        channel: Channel<SavedRouteMessage>,
    ) {
        if (route.kept == Kept.Private && route.uri != null && privateRoutes != null) {
            val backup = remoteRoutes.firstOrNull { it.record.uri == route.uri }?.record
            privateRoutes.delete(route.uri, route.name)
            val fallbackGpx = backup?.let { privateRouteToGpx(it, trimEnds = false) }
            val undo: (() -> Unit)? =
                backup?.let { rec ->
                    {
                        if (privateRoutes.canSavePrivate()) {
                            privateRoutes.save(rec.draft, rec.routeSignature, rec.gpxHash) { restored ->
                                if (restored == null) channel.trySend(SavedRouteMessage(SAVE_FAILED))
                            }
                        } else if (fallbackGpx != null) {
                            restorePhone(
                                route.copy(id = "r-${clock.now().toEpochMilliseconds()}", uri = null, kept = Kept.Phone, pending = false),
                                fallbackGpx,
                                channel,
                            )
                        }
                    }
                }
            channel.trySend(SavedRouteMessage("Removed “${route.name}”", undo = undo))
            return
        }
        val backupText = store?.let { runCatchingExceptCancel { it.readGpx(route.id) } }
        val ok =
            store == null ||
                runCatchingExceptCancel {
                    store.delete(route.id)
                    true
                } == true
        if (!ok) {
            channel.trySend(SavedRouteMessage(DELETE_FAILED))
            return
        }
        phoneRoutes = phoneRoutes.filterNot { it.id == route.id }
        publishLocked()
        val undo: (() -> Unit)? = backupText?.let { text -> { restorePhone(route, text, channel) } }
        channel.trySend(SavedRouteMessage("Removed “${route.name}”", undo = undo))
    }

    private fun nextId(nowMillis: Long): String {
        val existing = _state.value.routes.mapTo(HashSet()) { it.id }
        while (true) {
            nextSeq += 1L
            val candidate = "r-${nowMillis}_$nextSeq"
            if (candidate !in existing) return candidate
        }
    }

    private suspend fun <T> runCatchingExceptCancel(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    companion object {
        private const val SHARE_COOLDOWN_MS = 1_000L
        const val LIMIT_REACHED = "You can keep up to 500 routes on this phone."
        const val SAVE_FAILED = "Could not keep this route on this phone."
        const val RENAME_FAILED = "Could not rename this route on this phone."
        const val DELETE_FAILED = "Could not remove this route from this phone."
        const val READ_FAILED = "Could not read this route."
        const val TOO_SHORT_TO_TRIM = "Too short to cut 200 m from both ends."
    }
}
