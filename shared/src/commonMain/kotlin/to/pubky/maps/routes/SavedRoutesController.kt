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

    private companion object {
        val NO_BOOLEAN: StateFlow<Boolean> = MutableStateFlow(false)
    }
}

/**
 * Manages routes and GPX tracks saved on this phone (and privately under `/priv/maps/v1/posts/`
 * when Experimental typed posts are on): loading at start, saving from planned directions or an
 * opened GPX track (with toggle/Undo and companion original GPX storage on the saving phone),
 * renaming, sharing as GPX (with optional 200 m end trimming), opening onto the map, and deleting
 * with Undo.
 */
class SavedRoutesController(
    private val store: SavedRoutesStore?,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
    private val processing: CoroutineDispatcher = Dispatchers.Default,
    private val privateRoutes: PrivateRoutesBridge? = null,
    private val decodePrivate: (PrivateRouteRecord, CompanionGpx?) -> DecodedPrivateGeometry = ::decodePrivateGeometry,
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
    private val companionsByUri = HashMap<String, CompanionGpx>()
    private val companionsByHash = HashMap<String, CompanionGpx>()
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
                privateRoutes.signedOut.collectLatest { signedOut ->
                    if (signedOut) {
                        loadJob?.join()
                        runCatchingExceptCancel { store?.clearCompanions() }
                        opMutex.withLock {
                            companionsByUri.clear()
                            companionsByHash.clear()
                            pendingPrivateSaves.clear()
                            pendingPrivateSaveUris.clear()
                            decodedByUri.clear()
                            publishLocked()
                        }
                    }
                }
            }
        }
    }

    /** Loads the saved routes list and companion GPX index from disk once; safe to call repeatedly. */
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
                val loadedCompanions = runCatchingExceptCancel { s.listCompanions() }.orEmpty()
                opMutex.withLock {
                    // Merge any routes saved before disk load finished so optimistic saves are never lost.
                    val existing = phoneRoutes
                    phoneRoutes =
                        (existing + disk.filter { d -> existing.none { it.id == d.id } })
                            .sortedByDescending { it.savedAt }
                    if (privateRoutes?.signedOut?.value != true) {
                        loadedCompanions.forEach { putCompanionLocked(it) }
                    }
                    phoneLoaded = true
                    publishLocked()
                }
                if (privateRoutes?.signedOut?.value == true && loadedCompanions.isNotEmpty()) {
                    runCatchingExceptCancel { s.clearCompanions() }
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
     * Saves an opened [track] (privately on homeserver when it has a line while keeping the original
     * GPX file beside it on this phone, else on phone), or removes it (with Undo).
     */
    fun toggleSaveTrack(
        track: OpenTrack,
        readKeptGpx: suspend () -> String?,
    ) {
        scope.launch {
            loadJob?.join()
            val initialKey = track.gpxHash?.let { "gpx:$it" } ?: "track:${track.openedAt}:${track.title}"
            var activeKey: String? = null
            var addedCompanionHash: String? = null
            var handedOffToBridge = false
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
                        privateRoutes?.takeIf { it.canSavePrivate() }
                    }
                val keptText = runCatchingExceptCancel { readKeptGpx() }
                val prepared =
                    withContext(processing) {
                        val text = keptText ?: fallbackGpxForTrack(track)
                        val hash = track.gpxHash ?: gpxSha256(text)
                        val now = clock.now().toEpochMilliseconds()
                        val draft =
                            bridge?.let { b ->
                                if (track.track.lines.any { it.size >= 2 }) {
                                    toPrivateRouteDraft(track, normalizeUri = b::normalizeUri)
                                } else {
                                    null
                                }
                            }
                        val companion =
                            if (draft != null) {
                                val t = track.track
                                CompanionGpx(
                                    gpxHash = hash,
                                    uri = null,
                                    name = normalizeSavedRouteName(track.title).ifEmpty { "Track" },
                                    waypointsCount = t.waypoints.size,
                                    canTrimEnds = t.canTrimEnds,
                                    previewLines = trackPreviewLines(t),
                                    previewWaypoints = downsamplePreviewPoints(t.waypoints.map { it.point }, MAX_PREVIEW_POINTS),
                                )
                            } else {
                                null
                            }
                        val phoneRoute =
                            if (draft == null) {
                                val id = nextId(now)
                                savedRouteFromTrack(id, track, text, now)
                            } else {
                                null
                            }
                        PreparedTrackSave(
                            text = text,
                            hash = hash,
                            draft = draft,
                            companion = companion,
                            phoneRoute = phoneRoute,
                        )
                    }
                val hashKey = "gpx:${prepared.hash}"
                var handoffPrivate: Triple<PrivateRoutesBridge, PrivateRouteDraft, CompanionGpx>? = null
                var handoffKey: String? = null
                var fallbackPhoneRoute: SavedRoute? = prepared.phoneRoute
                var needFallbackBuild = false
                opMutex.withLock {
                    val sameHash = _state.value.routes.firstOrNull { it.gpxHash == prepared.hash }
                    if (sameHash != null) {
                        removeWithUndoLocked(sameHash, _mapMessages)
                        return@launch
                    }
                    if (hashKey != initialKey && hashKey in pendingPrivateSaves) {
                        return@launch
                    }
                    val liveBridge = bridge?.takeIf { it.canSavePrivate() }
                    if (liveBridge != null && prepared.draft != null && prepared.companion != null) {
                        if (hashKey != initialKey) {
                            pendingPrivateSaves.remove(initialKey)
                            pendingPrivateSaves += hashKey
                            activeKey = hashKey
                        }
                        putCompanionLocked(prepared.companion)
                        addedCompanionHash = prepared.companion.gpxHash
                        handoffPrivate = Triple(liveBridge, prepared.draft, prepared.companion)
                        handoffKey = hashKey
                    } else if (fallbackPhoneRoute != null) {
                        if (!persistSavePhoneLocked(fallbackPhoneRoute, prepared.text)) {
                            _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                            return@launch
                        }
                        _mapMessages.trySend(SavedRouteMessage("Kept “${fallbackPhoneRoute.name}”"))
                        return@launch
                    } else {
                        needFallbackBuild = true
                    }
                }
                if (needFallbackBuild) {
                    val builtRoute =
                        withContext(processing) {
                            val now = clock.now().toEpochMilliseconds()
                            savedRouteFromTrack(nextId(now), track, prepared.text, now)
                        }
                    opMutex.withLock {
                        val sameHash = _state.value.routes.firstOrNull { it.gpxHash == prepared.hash }
                        if (sameHash != null) {
                            removeWithUndoLocked(sameHash, _mapMessages)
                            return@launch
                        }
                        if (!persistSavePhoneLocked(builtRoute, prepared.text)) {
                            _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                            return@launch
                        }
                        _mapMessages.trySend(SavedRouteMessage("Kept “${builtRoute.name}”"))
                    }
                    return@launch
                }
                val (targetBridge, draft, companion) = handoffPrivate ?: return@launch
                val saveKey = handoffKey ?: return@launch
                runCatchingExceptCancel { store?.saveCompanion(companion, prepared.text) }
                handedOffToBridge = true
                activeKey = null
                addedCompanionHash = null
                savePrivateWithKey(
                    bridge = targetBridge,
                    draft = draft,
                    routeSignature = null,
                    gpxHash = companion.gpxHash,
                    saveKey = saveKey,
                    messageChannel = _mapMessages,
                    onFailed = {
                        runCatchingExceptCancel { store?.deleteCompanion(null, companion.gpxHash) }
                        opMutex.withLock { removeCompanionLocked(null, companion.gpxHash) }
                    },
                    onQueuedSuccess = { queued ->
                        val uri = queued.uri ?: return@savePrivateWithKey
                        runCatchingExceptCancel { store?.linkCompanionUri(companion.gpxHash, uri) }
                        opMutex.withLock {
                            val currentComp = companionsByHash[companion.gpxHash]
                            if (currentComp != null) putCompanionLocked(currentComp.copy(uri = uri))
                        }
                    },
                )
            } finally {
                if (!handedOffToBridge) {
                    withContext(NonCancellable) {
                        addedCompanionHash?.let { hash ->
                            runCatchingExceptCancel { store?.deleteCompanion(null, hash) }
                        }
                        opMutex.withLock {
                            activeKey?.let { pendingPrivateSaves.remove(it) }
                            addedCompanionHash?.let { removeCompanionLocked(null, it) }
                        }
                    }
                }
            }
        }
    }

    /** Renames the saved route [id] to [rawName] (acting on both homeserver post and phone companion GPX). */
    fun rename(
        id: String,
        rawName: String,
    ) {
        val clean = normalizeSavedRouteName(rawName)
        if (clean.isEmpty()) return
        scope.launch {
            loadJob?.join()
            var privateTarget: Pair<String, String?>? = null
            opMutex.withLock {
                val current = _state.value.routes.firstOrNull { it.id == id } ?: return@withLock
                if (current.name == clean) return@withLock
                if (current.kept == Kept.Private && current.uri != null && privateRoutes != null) {
                    privateRoutes.rename(current.uri, clean)
                    val comp = companionsByUri[current.uri] ?: current.gpxHash?.let { companionsByHash[it] }
                    if (comp != null) putCompanionLocked(comp.copy(name = clean))
                    privateTarget = current.uri to (comp?.gpxHash ?: current.gpxHash)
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
            privateTarget?.let { (uri, hash) ->
                runCatchingExceptCancel { store?.renameCompanion(uri = uri, gpxHash = hash, name = clean) }
            }
        }
    }

    /** Deletes the saved route [id] (acting on both homeserver post and phone companion GPX) with Undo. */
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
     * Shares the saved route [id] as a GPX file via [to], using the original phone companion GPX
     * when present (otherwise reconstructing from the homeserver `route`), optionally cutting 200 m
     * from both ends ([trimEnds]), and ignoring rapid repeat taps.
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
                            val companionRaw =
                                store?.let { s ->
                                    runCatchingExceptCancel {
                                        s.readCompanionGpx(uri = target.record.uri, gpxHash = target.record.gpxHash)
                                    }
                                }
                            withContext(processing) {
                                if (companionRaw != null) {
                                    val gpxText =
                                        trimGpxForShare(companionRaw, target.record.draft.name, trimEnds) ?: return@withContext null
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
     * Reads the saved route [id] off the main thread (using the original companion GPX when kept on
     * this phone, otherwise reconstructing from the homeserver `route`) and hands it to [openTrack].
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
                        val companionRaw =
                            store?.let { s ->
                                runCatchingExceptCancel {
                                    s.readCompanionGpx(uri = source.record.uri, gpxHash = source.record.gpxHash)
                                }
                            }
                        companionRaw ?: withContext(processing) { privateRouteToGpx(source.record, trimEnds = false) }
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

    private suspend fun processRemoteRoutes(incoming: List<OwnPrivateRoute>) {
        val activeUris = incoming.mapTo(HashSet()) { it.record.uri }
        val linksToPersist = mutableListOf<Pair<String, String>>()
        val toDecode =
            opMutex.withLock {
                val incomingSigs = incoming.mapNotNullTo(HashSet()) { it.record.routeSignature }
                val incomingHashes = incoming.mapNotNullTo(HashSet()) { it.record.gpxHash }
                pendingPrivateSaveUris.entries.removeAll { (key, uri) ->
                    if (uri in activeUris) {
                        pendingPrivateSaves.remove(key)
                        true
                    } else {
                        false
                    }
                }
                pendingPrivateSaves.removeAll { key ->
                    when {
                        key.startsWith("sig:") -> key.removePrefix("sig:") in incomingSigs
                        key.startsWith("gpx:") -> key.removePrefix("gpx:") in incomingHashes
                        else -> false
                    }
                }
                for (own in incoming) {
                    val hash = own.record.gpxHash ?: continue
                    val comp = companionsByHash[hash]
                    if (comp != null && comp.uri != own.record.uri) {
                        putCompanionLocked(comp.copy(uri = own.record.uri))
                        linksToPersist += hash to own.record.uri
                    }
                }
                incoming.mapNotNull { own ->
                    val rec = own.record
                    val companion = findCompanionLocked(rec)
                    val cached = decodedByUri[rec.uri]
                    val matches =
                        cached != null &&
                            cached.line == rec.draft.line &&
                            cached.waypoints == rec.draft.waypoints &&
                            cached.companionHash == companion?.gpxHash
                    if (matches) null else rec to companion
                }
            }
        if (linksToPersist.isNotEmpty()) {
            linksToPersist.forEach { (hash, uri) ->
                runCatchingExceptCancel { store?.linkCompanionUri(hash, uri) }
            }
        }
        val newlyDecoded =
            if (toDecode.isEmpty()) {
                emptyMap()
            } else {
                withContext(processing) {
                    toDecode.associate { (rec, companion) ->
                        rec.uri to decodePrivate(rec, companion)
                    }
                }
            }
        opMutex.withLock {
            decodedByUri.keys.retainAll(activeUris)
            newlyDecoded.forEach { (uri, geom) -> decodedByUri[uri] = geom }
            remoteRoutes = incoming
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
        onFailed: suspend () -> Unit = {},
        onQueuedSuccess: suspend (SavedRoute) -> Unit = {},
    ) {
        try {
            bridge.save(draft, routeSignature = routeSignature, gpxHash = gpxHash) { queued ->
                scope.launch {
                    if (queued == null) {
                        onFailed()
                        opMutex.withLock {
                            pendingPrivateSaves.remove(saveKey)
                            pendingPrivateSaveUris.remove(saveKey)
                        }
                        messageChannel.trySend(SavedRouteMessage(SAVE_FAILED))
                    } else {
                        onQueuedSuccess(queued)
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

    private fun findCompanionLocked(rec: PrivateRouteRecord): CompanionGpx? =
        companionsByUri[rec.uri] ?: rec.gpxHash?.let { companionsByHash[it] }

    private fun putCompanionLocked(companion: CompanionGpx) {
        companionsByHash[companion.gpxHash] = companion
        companion.uri?.let { companionsByUri[it] = companion }
    }

    private fun removeCompanionLocked(
        uri: String?,
        gpxHash: String?,
    ) {
        val removedHash = gpxHash ?: uri?.let { companionsByUri[it]?.gpxHash }
        uri?.let { companionsByUri.remove(it) }
        removedHash?.let { companionsByHash.remove(it) }
        companionsByUri.entries.removeAll { it.value.gpxHash == removedHash || (uri != null && it.key == uri) }
    }

    private fun mergedRoutesLocked(): List<SavedRoute> {
        val remoteMapped =
            remoteRoutes.map { own ->
                val decoded = decodedByUri[own.record.uri]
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
            val companionBackup =
                companionsByUri[route.uri]
                    ?: (backup?.gpxHash ?: route.gpxHash)?.let { companionsByHash[it] }
                    ?: runCatchingExceptCancel { store?.readCompanion(route.uri, backup?.gpxHash ?: route.gpxHash) }
            val companionText =
                runCatchingExceptCancel { store?.readCompanionGpx(route.uri, backup?.gpxHash ?: route.gpxHash) }
            privateRoutes.delete(route.uri, route.name)
            val hashToDelete = companionBackup?.gpxHash ?: backup?.gpxHash ?: route.gpxHash
            removeCompanionLocked(route.uri, hashToDelete)
            runCatchingExceptCancel { store?.deleteCompanion(route.uri, hashToDelete) }
            val fallbackGpx = companionText ?: backup?.let { withContext(processing) { privateRouteToGpx(it, trimEnds = false) } }
            val undo: (() -> Unit)? =
                backup?.let { rec ->
                    {
                        scope.launch {
                            if (privateRoutes.canSavePrivate()) {
                                val restoreHash = companionBackup?.gpxHash ?: rec.gpxHash
                                val saveKey =
                                    rec.routeSignature?.let { "sig:$it" }
                                        ?: restoreHash?.let { "gpx:$it" }
                                        ?: "uri:${rec.uri}"
                                val restoredCompanion = companionBackup?.copy(uri = null, name = rec.draft.name)
                                if (restoredCompanion != null && companionText != null) {
                                    runCatchingExceptCancel { store?.saveCompanion(restoredCompanion, companionText) }
                                    opMutex.withLock { putCompanionLocked(restoredCompanion) }
                                }
                                opMutex.withLock { pendingPrivateSaves += saveKey }
                                savePrivateWithKey(
                                    bridge = privateRoutes,
                                    draft = rec.draft,
                                    routeSignature = rec.routeSignature,
                                    gpxHash = rec.gpxHash,
                                    saveKey = saveKey,
                                    messageChannel = channel,
                                    onFailed = {
                                        if (restoredCompanion != null) {
                                            runCatchingExceptCancel { store?.deleteCompanion(null, restoredCompanion.gpxHash) }
                                            opMutex.withLock { removeCompanionLocked(null, restoredCompanion.gpxHash) }
                                        }
                                    },
                                    onQueuedSuccess = { queued ->
                                        val newUri = queued.uri ?: return@savePrivateWithKey
                                        if (restoredCompanion != null) {
                                            runCatchingExceptCancel { store?.linkCompanionUri(restoredCompanion.gpxHash, newUri) }
                                            opMutex.withLock {
                                                val currentComp = companionsByHash[restoredCompanion.gpxHash]
                                                if (currentComp != null) putCompanionLocked(currentComp.copy(uri = newUri))
                                            }
                                        }
                                    },
                                )
                            } else if (fallbackGpx != null) {
                                restorePhone(
                                    route.copy(
                                        id = nextId(clock.now().toEpochMilliseconds()),
                                        uri = null,
                                        kept = Kept.Phone,
                                        pending = false,
                                    ),
                                    fallbackGpx,
                                    channel,
                                )
                            }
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

    private data class PreparedTrackSave(
        val text: String,
        val hash: String,
        val draft: PrivateRouteDraft?,
        val companion: CompanionGpx?,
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
