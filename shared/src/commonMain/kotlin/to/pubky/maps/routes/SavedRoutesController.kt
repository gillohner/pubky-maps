package to.pubky.maps.routes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.routing.Directions
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.gpxFileName
import to.pubky.maps.tracks.trimGpxForShare
import to.pubky.maps.write.Kept
import to.pubky.maps.write.WriteController
import kotlin.time.Clock

/**
 * One-off notice for the user after saving, renaming, deleting or opening a saved route; [expired]
 * runs when a notice with [undo] goes away without it (shown with [showSavedRouteMessage]).
 */
data class SavedRouteMessage(
    val text: String,
    val expired: (() -> Unit)? = null,
    val undo: (() -> Unit)? = null,
)

/** Current list of routes and GPX tracks kept on this phone or privately on the user's homeserver. */
data class SavedRoutesState(
    val routes: List<SavedRoute> = emptyList(),
    val loaded: Boolean = false,
    val privateRoutesHidden: Boolean = false,
)

/**
 * Optional homeserver backend for private `route` posts (`/priv/maps/v1/posts/`), supplied when
 * Settings → Experimental → Typed posts is wired.
 */
interface PrivateRoutesBridge {
    val routes: StateFlow<List<OwnPrivateRoute>>

    /** True when the user is signed in, Experimental is off, and the homeserver has hidden private routes. */
    val privateRoutesHidden: StateFlow<Boolean> get() = NO_BOOLEAN

    /** True when the account controller saw an explicit sign-out state (false while loading). */
    val signedOut: StateFlow<Boolean> get() = NO_BOOLEAN

    /** The pubky whose private routes [routes] holds, null while nobody is signed in (or not yet known). */
    val account: StateFlow<String?> get() = NO_ACCOUNT

    /** True when new saves should go privately to `/priv/maps/v1/posts/` instead of phone-only storage. */
    fun canSavePrivate(): Boolean

    fun normalizeUri(uri: String): String = uri

    /**
     * Queues [draft]; [keepOriginal] runs with the post's account and route id before it is queued, and
     * nothing is queued when it returns false. [onQueued] gets the queued row, or null when nothing was.
     */
    fun save(
        draft: PrivateRouteDraft,
        routeSignature: String? = null,
        gpxHash: String? = null,
        keepOriginal: (suspend (account: String, routeId: String) -> Boolean)? = null,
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

    private companion object {
        val NO_BOOLEAN: StateFlow<Boolean> = MutableStateFlow(false)
        val NO_ACCOUNT: StateFlow<String?> = MutableStateFlow(null)
    }
}

/**
 * Manages routes and GPX tracks saved on this phone (and privately under `/priv/maps/v1/posts/`
 * when Experimental typed posts are on): loading at start, saving from planned directions or an
 * opened GPX track (with toggle/Undo), renaming, sharing as GPX (with optional 200 m end trimming),
 * opening onto the map, and deleting with Undo.
 *
 * The original GPX file of a track kept privately stays on the saving phone, in a folder of the
 * account named by the route's id (which a rename keeps): that id is its only link to the route.
 */
class SavedRoutesController(
    private val store: SavedRoutesStore?,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
    private val processing: CoroutineDispatcher = Dispatchers.Default,
    private val privateRoutes: PrivateRoutesBridge? = null,
    private val decodePrivate: (PrivateRouteRecord, OriginalGpx?) -> DecodedPrivateGeometry = ::decodePrivateGeometry,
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
    private val decodedByUri = HashMap<String, DecodedPrivateGeometry>()
    private val pendingPrivateSaves = HashSet<String>()
    private val pendingPrivateSaveUris = HashMap<String, String>()
    private var privateHidden = false
    private var phoneLoaded = false
    private var loadJob: Job? = null
    private var shareJob: Job? = null
    private var nextSeq = 0L

    init {
        if (privateRoutes != null) {
            scope.launch {
                privateRoutes.routes.collectLatest { incoming ->
                    loadJob?.join()
                    processRemoteRoutes(incoming)
                }
            }
            scope.launch {
                privateRoutes.privateRoutesHidden.collectLatest { hidden ->
                    opMutex.withLock {
                        privateHidden = hidden
                        publishLocked()
                    }
                }
            }
            scope.launch {
                // Every change of account leaves only the new account's originals on this phone (none
                // when signed out), and nothing of a deleted route's Undo.
                combine(privateRoutes.account, privateRoutes.signedOut) { account, signedOut -> account to signedOut }
                    .distinctUntilChanged()
                    .collectLatest { (account, signedOut) ->
                        if (account == null && !signedOut) return@collectLatest
                        runCatchingExceptCancel { store?.keepOriginalsOnlyOf(account) }
                        opMutex.withLock {
                            pendingPrivateSaves.clear()
                            pendingPrivateSaveUris.clear()
                            if (account == null) {
                                remoteRoutes = emptyList()
                                decodedByUri.clear()
                            }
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
            _state.value = SavedRoutesState(routes = mergedRoutesLocked(), loaded = true, privateRoutesHidden = privateHidden)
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
        val saveKey = "sig:$sig"
        scope.launch {
            loadJob?.join()
            var reservedKey: String? = null
            try {
                val bridgeOrNull =
                    opMutex.withLock {
                        val existing = _state.value.routes.firstOrNull { it.routeSignature == sig }
                        if (existing != null) {
                            removeWithUndoLocked(existing, _mapMessages)
                            return@launch
                        }
                        if (saveKey in pendingPrivateSaves) return@launch
                        if (_state.value.routes.size + pendingPrivateSaves.size >= MAX_SAVED_ROUTES) {
                            _mapMessages.trySend(SavedRouteMessage(LIMIT_REACHED))
                            return@launch
                        }
                        pendingPrivateSaves += saveKey
                        reservedKey = saveKey
                        privateRoutes?.takeIf { it.canSavePrivate() }
                    }
                if (bridgeOrNull != null && bridgeOrNull.canSavePrivate()) {
                    val draft =
                        withContext(processing) {
                            toPrivateRouteDraft(placeName, directions, bridgeOrNull::normalizeUri)
                        }
                    if (draft != null && bridgeOrNull.canSavePrivate()) {
                        val handoffKey = reservedKey
                        reservedKey = null
                        if (handoffKey != null) {
                            savePrivateWithKey(
                                bridge = bridgeOrNull,
                                draft = draft,
                                routeSignature = sig,
                                gpxHash = null,
                                saveKey = handoffKey,
                                messageChannel = _mapMessages,
                            )
                        }
                        return@launch
                    }
                }
                val built =
                    withContext(processing) {
                        val file = savedRouteGpxForDirections(placeName, directions) ?: return@withContext null
                        val now = clock.now().toEpochMilliseconds()
                        val id = nextId(now)
                        val route = savedRouteFromDirections(id, placeName, directions, file.text, now) ?: return@withContext null
                        route to file.text
                    } ?: return@launch
                val (route, gpxText) = built
                opMutex.withLock {
                    reservedKey?.let {
                        pendingPrivateSaves.remove(it)
                        reservedKey = null
                    }
                    val sameHash = route.gpxHash?.let { h -> _state.value.routes.firstOrNull { it.gpxHash == h } }
                    if (sameHash != null) {
                        removeWithUndoLocked(sameHash, _mapMessages)
                        return@launch
                    }
                    if (!persistSavePhoneLocked(route, gpxText)) {
                        _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                        return@launch
                    }
                    _mapMessages.trySend(SavedRouteMessage("Kept “${route.name}”"))
                }
            } finally {
                reservedKey?.let { key ->
                    withContext(NonCancellable) {
                        opMutex.withLock { pendingPrivateSaves.remove(key) }
                    }
                }
            }
        }
    }

    /**
     * Saves an opened [track] (privately on homeserver when it has a line, keeping its original GPX
     * file on this phone, else on phone), or removes it (with Undo). A private save whose original
     * cannot be read or kept says so and queues nothing.
     */
    fun toggleSaveTrack(
        track: OpenTrack,
        readKeptGpx: suspend () -> String?,
    ) {
        scope.launch {
            loadJob?.join()
            val initialKey = track.gpxHash?.let { "gpx:$it" } ?: "track:${track.openedAt}:${track.title}"
            var activeKey: String? = null
            try {
                val bridge =
                    opMutex.withLock {
                        val existingByHash = track.gpxHash?.let { h -> _state.value.routes.firstOrNull { it.gpxHash == h } }
                        if (existingByHash != null) {
                            removeWithUndoLocked(existingByHash, _mapMessages)
                            return@launch
                        }
                        if (initialKey in pendingPrivateSaves) return@launch
                        if (_state.value.routes.size + pendingPrivateSaves.size >= MAX_SAVED_ROUTES) {
                            _mapMessages.trySend(SavedRouteMessage(LIMIT_REACHED))
                            return@launch
                        }
                        pendingPrivateSaves += initialKey
                        activeKey = initialKey
                        privateRoutes?.takeIf { it.canSavePrivate() && track.track.lines.any { line -> line.size >= 2 } }
                    }
                val keptText = runCatchingExceptCancel { readKeptGpx() }
                if (bridge != null && keptText == null) {
                    _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                    return@launch
                }
                val prepared =
                    withContext(processing) {
                        val text = keptText ?: fallbackGpxForTrack(track)
                        val hash = track.gpxHash ?: gpxSha256(text)
                        val now = clock.now().toEpochMilliseconds()
                        val draft = bridge?.let { b -> toPrivateRouteDraft(track, normalizeUri = b::normalizeUri) }
                        val original =
                            draft?.let {
                                val t = track.track
                                OriginalGpx(
                                    gpxHash = hash,
                                    waypointsCount = t.waypoints.size,
                                    canTrimEnds = t.canTrimEnds,
                                    previewLines = trackPreviewLines(t),
                                    previewWaypoints = downsamplePreviewPoints(t.waypoints.map { it.point }, MAX_PREVIEW_POINTS),
                                )
                            }
                        val phoneRoute = if (draft == null) savedRouteFromTrack(nextId(now), track, text, now) else null
                        PreparedTrackSave(text = text, hash = hash, draft = draft, original = original, phoneRoute = phoneRoute)
                    }
                val hashKey = "gpx:${prepared.hash}"
                val handoff =
                    opMutex.withLock {
                        val sameHash = _state.value.routes.firstOrNull { it.gpxHash == prepared.hash }
                        if (sameHash != null) {
                            removeWithUndoLocked(sameHash, _mapMessages)
                            return@launch
                        }
                        if (hashKey != initialKey && hashKey in pendingPrivateSaves) return@launch
                        val liveBridge = bridge?.takeIf { it.canSavePrivate() }
                        if (liveBridge != null && prepared.draft != null && prepared.original != null) {
                            if (hashKey != initialKey) {
                                pendingPrivateSaves.remove(initialKey)
                                pendingPrivateSaves += hashKey
                            }
                            activeKey = null
                            return@withLock liveBridge
                        }
                        // Not private (any more): kept on this phone, from the file it was opened from.
                        val phoneRoute =
                            prepared.phoneRoute
                                ?: withContext(processing) {
                                    val now = clock.now().toEpochMilliseconds()
                                    savedRouteFromTrack(nextId(now), track, prepared.text, now)
                                }
                        if (!persistSavePhoneLocked(phoneRoute, prepared.text)) {
                            _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                        } else {
                            _mapMessages.trySend(SavedRouteMessage("Kept “${phoneRoute.name}”"))
                        }
                        return@launch
                    }
                val original = prepared.original ?: return@launch
                val draft = prepared.draft ?: return@launch
                var keptAt: Pair<String, String>? = null
                savePrivateWithKey(
                    bridge = handoff,
                    draft = draft,
                    routeSignature = null,
                    gpxHash = original.gpxHash,
                    saveKey = hashKey,
                    messageChannel = _mapMessages,
                    keepOriginal = { account, routeId ->
                        val s = store
                        s != null &&
                            runCatchingExceptCancel {
                                s.saveOriginal(account, routeId, original, prepared.text)
                                keptAt = account to routeId
                                true
                            } == true
                    },
                    onFailed = {
                        keptAt?.let { (account, routeId) -> runCatchingExceptCancel { store?.deleteOriginal(account, routeId) } }
                    },
                )
            } finally {
                activeKey?.let { key ->
                    withContext(NonCancellable) {
                        opMutex.withLock { pendingPrivateSaves.remove(key) }
                    }
                }
            }
        }
    }

    /** Renames the saved route [id] to [rawName] (on the homeserver for a private route; its original keeps its id). */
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

    /** Deletes the saved route [id] (on the homeserver for a private route, its original set aside) with Undo. */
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
     * Shares the saved route [id] as a GPX file via [to], using the original GPX file when this phone
     * keeps it (otherwise reconstructing from the homeserver `route`), optionally cutting 200 m from
     * both ends ([trimEnds]), and ignoring rapid repeat taps.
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
                            val originalRaw = readOriginalGpx(target.record)
                            withContext(processing) {
                                if (originalRaw != null) {
                                    val gpxText =
                                        trimGpxForShare(originalRaw, target.record.draft.name, trimEnds) ?: return@withContext null
                                    val fallback = if (target.record.draft.recorded == true) "Track" else "Route"
                                    SharedFile(gpxFileName(target.record.draft.name, fallback = fallback), GPX_MIME_TYPE, gpxText)
                                } else {
                                    privateRouteShareFile(target.record, trimEnds)
                                }
                            }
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

    /**
     * Reads the saved route [id] off the main thread (using the original GPX file when this phone keeps
     * it, otherwise reconstructing from the homeserver `route`) and hands it to [openTrack].
     */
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
                    is OwnPrivateRoute -> {
                        readOriginalGpx(source.record) ?: withContext(processing) { privateRouteToGpx(source.record, trimEnds = false) }
                    }

                    is String -> {
                        source
                    }

                    else -> {
                        null
                    }
                }
            if (text == null) {
                _screenMessages.trySend(SavedRouteMessage(READ_FAILED))
                return@launch
            }
            openTrack(name, text)
        }
    }

    /** The original GPX text of [record] when this phone keeps it, from the folder of the account that owns it. */
    private suspend fun readOriginalGpx(record: PrivateRouteRecord): String? {
        val account = privateRouteOwner(record.uri) ?: return null
        return runCatchingExceptCancel { store?.readOriginalGpx(account, record.id) }
    }

    private suspend fun processRemoteRoutes(incoming: List<OwnPrivateRoute>) {
        val toDecode =
            opMutex.withLock {
                incoming.mapNotNull { own ->
                    val rec = own.record
                    val cached = decodedByUri[rec.uri]
                    val matches = cached != null && cached.line == rec.draft.line && cached.waypoints == rec.draft.waypoints
                    if (matches) null else rec
                }
            }
        val newlyDecoded =
            if (toDecode.isEmpty()) {
                emptyMap()
            } else {
                withContext(processing) {
                    toDecode.associate { rec ->
                        // The original of a route lies under its stable id, so a rename (here or on another
                        // phone) or a cleared route cache keeps it.
                        val original =
                            privateRouteOwner(rec.uri)?.let { account ->
                                runCatchingExceptCancel { store?.readOriginal(account, rec.id) }
                            }
                        rec.uri to decodePrivate(rec, original)
                    }
                }
            }
        opMutex.withLock {
            val activeUris = incoming.mapTo(HashSet()) { it.record.uri }
            decodedByUri.keys.retainAll(activeUris)
            newlyDecoded.forEach { (uri, geom) -> decodedByUri[uri] = geom }
            remoteRoutes = incoming
            // A save stays reserved until its route is on the list, so a second tap in between keeps it once.
            val incomingSigs = incoming.mapNotNullTo(HashSet()) { it.record.routeSignature }
            val incomingHashes = incoming.mapNotNullTo(HashSet()) { it.record.gpxHash }
            pendingPrivateSaveUris.entries.removeAll { (key, uri) ->
                (uri in activeUris).also { if (it) pendingPrivateSaves.remove(key) }
            }
            pendingPrivateSaves.removeAll { key ->
                when {
                    key.startsWith("sig:") -> key.removePrefix("sig:") in incomingSigs
                    key.startsWith("gpx:") -> key.removePrefix("gpx:") in incomingHashes
                    else -> false
                }
            }
            publishLocked()
        }
    }

    private suspend fun savePrivateWithKey(
        bridge: PrivateRoutesBridge,
        draft: PrivateRouteDraft,
        routeSignature: String?,
        gpxHash: String?,
        saveKey: String,
        messageChannel: Channel<SavedRouteMessage>,
        keepOriginal: (suspend (account: String, routeId: String) -> Boolean)? = null,
        onFailed: suspend () -> Unit = {},
    ) {
        try {
            bridge.save(draft, routeSignature = routeSignature, gpxHash = gpxHash, keepOriginal = keepOriginal) { queued ->
                scope.launch {
                    if (queued == null) {
                        onFailed()
                        opMutex.withLock {
                            pendingPrivateSaves.remove(saveKey)
                            pendingPrivateSaveUris.remove(saveKey)
                        }
                        messageChannel.trySend(SavedRouteMessage(SAVE_FAILED))
                    } else {
                        opMutex.withLock {
                            val queuedUri = queued.uri
                            val alreadyInState = queuedUri != null && remoteRoutes.any { it.record.uri == queuedUri }
                            if (queuedUri == null || alreadyInState) {
                                pendingPrivateSaves.remove(saveKey)
                                pendingPrivateSaveUris.remove(saveKey)
                            } else {
                                pendingPrivateSaveUris[saveKey] = queuedUri
                            }
                        }
                        messageChannel.trySend(SavedRouteMessage("Kept “${queued.name}”"))
                    }
                }
            }
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                onFailed()
                opMutex.withLock {
                    pendingPrivateSaves.remove(saveKey)
                    pendingPrivateSaveUris.remove(saveKey)
                }
            }
            throw t
        }
    }

    private fun mergedRoutesLocked(): List<SavedRoute> {
        val remoteMapped =
            remoteRoutes.map { own ->
                // Never decoded here (on the caller's thread): a route not decoded yet shows without its line.
                val decoded = decodedByUri[own.record.uri] ?: undecodedPrivateGeometry(own.record)
                privateRouteToSavedRoute(own.record, own.pending, decoded)
            }
        return (remoteMapped + phoneRoutes).sortedByDescending { it.savedAt }
    }

    private fun publishLocked() {
        _state.value =
            SavedRoutesState(
                routes = mergedRoutesLocked(),
                loaded = phoneLoaded,
                privateRoutesHidden = privateHidden,
            )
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
            val account = privateRouteOwner(route.uri)
            // The original is only set aside: Undo gives it back to the route it queues, and it is deleted
            // once Undo has run out ([SavedRouteMessage.expired], or the next start). Asked of the disk,
            // never of the decoded list, which may not know of the original yet.
            val s = store
            val setAside =
                if (account != null && backup != null && s != null) {
                    runCatchingExceptCancel { s.removeOriginal(account, backup.id) }
                        ?: run {
                            // Never delete a route whose original would stay behind without a link to it.
                            channel.trySend(SavedRouteMessage(DELETE_FAILED))
                            return
                        }
                } else {
                    false
                }
            val originalHash = if (setAside) decodedByUri[route.uri]?.originalHash ?: route.gpxHash else null
            privateRoutes.delete(route.uri, route.name)
            val dropOriginal: (() -> Unit)? =
                if (setAside && account != null && backup != null && s != null) {
                    { scope.launch { runCatchingExceptCancel { s.deleteOriginal(account, backup.id) } } }
                } else {
                    null
                }
            val undo: (() -> Unit)? =
                backup?.let { rec ->
                    { scope.launch { undoPrivateDelete(rec, route, setAside, originalHash, channel) } }
                }
            channel.trySend(SavedRouteMessage("Removed “${route.name}”", undo = undo, expired = dropOriginal))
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

    /**
     * Undo of a private route's delete: queues [rec] again, giving the new route the original set aside
     * under the old id when [setAside] (saying it could not be kept, and queuing nothing, when that
     * fails). With private routes off, keeps [route] on this phone instead.
     */
    private suspend fun undoPrivateDelete(
        rec: PrivateRouteRecord,
        route: SavedRoute,
        setAside: Boolean,
        originalHash: String?,
        channel: Channel<SavedRouteMessage>,
    ) {
        val bridge = privateRoutes ?: return
        val account = privateRouteOwner(rec.uri)
        val s = store
        if (bridge.canSavePrivate()) {
            val restoreHash = originalHash ?: rec.gpxHash
            val saveKey = rec.routeSignature?.let { "sig:$it" } ?: restoreHash?.let { "gpx:$it" } ?: "uri:${rec.uri}"
            opMutex.withLock { pendingPrivateSaves += saveKey }
            var restoredAs: String? = null
            savePrivateWithKey(
                bridge = bridge,
                draft = rec.draft,
                routeSignature = rec.routeSignature,
                gpxHash = restoreHash,
                saveKey = saveKey,
                messageChannel = channel,
                keepOriginal =
                    if (setAside) {
                        { owner, routeId ->
                            owner == account &&
                                s != null &&
                                runCatchingExceptCancel {
                                    s.restoreOriginal(owner, rec.id, routeId)
                                    restoredAs = routeId
                                    true
                                } == true
                        }
                    } else {
                        null
                    },
                onFailed = {
                    val id = restoredAs
                    if (id != null && account != null) runCatchingExceptCancel { s?.deleteOriginal(account, id) }
                },
            )
            return
        }
        val kept =
            if (setAside && account != null) {
                runCatchingExceptCancel { s?.readOriginalGpx(account, rec.id, removed = true) }
            } else {
                null
            }
        val text = kept ?: withContext(processing) { privateRouteToGpx(rec, trimEnds = false) }
        if (text != null) {
            restorePhone(
                route.copy(id = nextId(clock.now().toEpochMilliseconds()), uri = null, kept = Kept.Phone, pending = false),
                text,
                channel,
            )
        }
        if (setAside && account != null) runCatchingExceptCancel { s?.deleteOriginal(account, rec.id) }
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

    private data class PreparedTrackSave(
        val text: String,
        val hash: String,
        val draft: PrivateRouteDraft?,
        val original: OriginalGpx?,
        val phoneRoute: SavedRoute?,
    )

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

/** Connects [SavedRoutesController] to [writes]'s private-route outbox and homeserver sync. */
fun writeControllerPrivateRoutesBridge(
    writes: () -> WriteController,
    accountState: () -> AccountState,
    settings: () -> AppSettings,
): PrivateRoutesBridge =
    object : PrivateRoutesBridge {
        override val routes: StateFlow<List<OwnPrivateRoute>> get() = writes().privateRoutes

        override val privateRoutesHidden: StateFlow<Boolean> get() = writes().privateRoutesHidden

        override val signedOut: StateFlow<Boolean> get() = writes().accountSignedOut

        override val account: StateFlow<String?> get() = writes().privateRoutesAccount

        override fun canSavePrivate(): Boolean {
            if (!settings().typedPosts) return false
            val signedIn = (accountState() as? AccountState.SignedIn)?.takeUnless { it.signingOut } ?: return false
            return signedIn.privateRoutesGranted == true
        }

        override fun normalizeUri(uri: String): String = writes().normalize(uri)

        override fun save(
            draft: PrivateRouteDraft,
            routeSignature: String?,
            gpxHash: String?,
            keepOriginal: (suspend (account: String, routeId: String) -> Boolean)?,
            onQueued: (SavedRoute?) -> Unit,
        ) = writes().savePrivateRoute(draft, routeSignature, gpxHash, keepOriginal, onQueued)

        override fun rename(
            uri: String,
            name: String,
        ) = writes().renamePrivateRoute(uri, name)

        override fun delete(
            uri: String,
            name: String,
        ) = writes().deletePrivateRoute(uri, name)

        override fun refresh() = writes().refreshPrivateRoutes()
    }
