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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.GpxWriter
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.gpxFileName
import to.pubky.maps.tracks.trimGpxForShare
import to.pubky.maps.write.Kept
import to.pubky.maps.write.WriteController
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

    /** The pubky whose private routes [routes] holds, null while nobody is signed in (or not yet known). */
    val account: StateFlow<String?> get() = NO_ACCOUNT

    /** True when new saves should go privately to `/priv/maps/v1/posts/` instead of phone-only storage. */
    fun canSavePrivate(): Boolean

    /** Current signed-in pubky synchronously from account state, or null when signed out/ending. */
    fun liveAccount(): String? = account.value

    fun normalizeUri(uri: String): String = uri

    /**
     * Queues [draft] under [expectedAccount]. [onQueued] gets the queued row, or null when
     * refused or not queued.
     */
    fun save(
        draft: PrivateRouteDraft,
        expectedAccount: String,
        routeSignature: String? = null,
        gpxHash: String? = null,
        onQueued: (SavedRoute?) -> Unit = {},
    )

    /**
     * Like [save], for Undo of a delete: queued also while Experimental is off, as the switch only
     * decides where new routes go. The same as [save] for a bridge without that switch.
     */
    fun restore(
        draft: PrivateRouteDraft,
        expectedAccount: String,
        routeSignature: String?,
        gpxHash: String?,
        onQueued: (SavedRoute?) -> Unit,
    ) = save(draft, expectedAccount, routeSignature, gpxHash, onQueued)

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
 */
class SavedRoutesController(
    private val store: SavedRoutesStore?,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
    private val processing: CoroutineDispatcher = Dispatchers.Default,
    private val privateRoutes: PrivateRoutesBridge? = null,
    private val decodePrivate: (PrivateRouteRecord) -> DecodedPrivateGeometry = ::decodePrivateGeometry,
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
    private val suppressedDeleteUris = HashSet<String>()
    private val remoteSyncSignal = MutableStateFlow(0L)
    private var syncedRemoteAccount: String? = null
    private var syncedRemoteIncoming: List<OwnPrivateRoute>? = null
    private var currentAccount: String? = null
    private var accountGen = 0L
    private var privateHidden = false
    private var phoneLoaded = false
    private var loadJob: Job? = null
    private var shareJob: Job? = null
    private var nextSeq = 0L

    init {
        if (privateRoutes != null) {
            scope.launch {
                // Every change of account clears in-memory remote state under opMutex BEFORE any
                // disk cleanup, so no route of the previous account can ever appear in published state.
                var lastEvent: Pair<String?, Boolean>? = null
                combine(privateRoutes.account, privateRoutes.signedOut) { account, signedOut -> account to signedOut }
                    .distinctUntilChanged()
                    .collectLatest { event ->
                        val (rawAccount, signedOut) = event
                        if (rawAccount == null && !signedOut && lastEvent == null) return@collectLatest
                        lastEvent = event
                        val account = if (signedOut) null else rawAccount
                        opMutex.withLock {
                            if (account != currentAccount || signedOut) {
                                resetAccountStateLocked(account)
                            }
                        }
                    }
            }
            scope.launch {
                combine(
                    privateRoutes.routes,
                    privateRoutes.account,
                    privateRoutes.signedOut,
                ) { incoming, rawAccount, signedOut ->
                    Triple(incoming, if (signedOut) null else rawAccount, signedOut)
                }.distinctUntilChanged().collectLatest { (incoming, _, _) ->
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

    /** True if the opened [track] matches a kept route on phone or homeserver. */
    fun isTrackSaved(track: OpenTrack?): Boolean = keptRouteForTrack(_state.value.routes, track) != null

    /** Saves [directions] to [placeName] (privately on homeserver or on phone), or removes it (with Undo). */
    fun toggleSavePlannedRoute(
        placeName: String,
        directions: Directions,
    ) {
        val sig = plannedRouteSignature(placeName, directions) ?: return
        val saveKey = "sig:$sig"
        // Decided at the tap: a route shown as kept is removed, else one is saved for who is signed in now.
        val shown = _state.value.routes.firstOrNull { it.routeSignature == sig }
        val tap = KeepSave(private = privateRoutes?.canSavePrivate() == true, owner = privateRoutes?.liveAccount())
        scope.launch {
            if (shown != null) {
                removeShown(shown)
                return@launch
            }
            var reservedKey: String? = null
            var startGen = 0L
            try {
                val ready =
                    awaitKeepSave(
                        tap = tap,
                        initialKey = saveKey,
                        findExisting = { _state.value.routes.firstOrNull { it.routeSignature == sig } },
                    ) ?: return@launch
                reservedKey = saveKey
                startGen = ready.startGen
                val bridgeOrNull = ready.bridge
                val stamp = ready.stamp
                if (bridgeOrNull != null && stamp != null) {
                    val expectedAccount = stamp.account ?: return@launch
                    val draft = withContext(processing) { toPrivateRouteDraft(placeName, directions, bridgeOrNull::normalizeUri) }
                    val (readyDraft, handoffKey) =
                        awaitPostPreparePrivateSave(
                            bridge = bridgeOrNull,
                            stamp = stamp,
                            expectedAccount = expectedAccount,
                            draft = draft,
                            findExisting = { _state.value.routes.firstOrNull { it.routeSignature == sig } },
                            initialKey = saveKey,
                            targetKey = saveKey,
                            onHandedOff = { reservedKey = null },
                        ) ?: return@launch
                    savePrivateWithKey(bridgeOrNull, readyDraft, expectedAccount, stamp, sig, null, handoffKey, _mapMessages)
                    return@launch
                }
                val built =
                    withContext(processing) {
                        val file = savedRouteGpxForDirections(placeName, directions) ?: return@withContext null
                        savedRouteFromDirections("", placeName, directions, file.text, clock.now().toEpochMilliseconds())?.to(file.text)
                    } ?: run {
                        _mapMessages.trySend(SavedRouteMessage(SAVE_FAILED))
                        return@launch
                    }
                val (builtRoute, gpxText) = built
                opMutex.withLock {
                    syncAccountLocked()
                    reservedKey?.let {
                        if (accountGen == startGen) pendingPrivateSaves.remove(it)
                        reservedKey = null
                    }
                    savePhoneRouteLocked(builtRoute.copy(id = nextId(builtRoute.savedAt)), gpxText)
                }
            } finally {
                reservedKey?.let { key ->
                    withContext(NonCancellable) {
                        opMutex.withLock {
                            syncAccountLocked()
                            if (accountGen == startGen) pendingPrivateSaves.remove(key)
                        }
                    }
                }
            }
        }
    }

    /**
     * Saves an opened [track] (privately on homeserver when it has a line, else on phone), or
     * removes it (with Undo).
     */
    fun toggleSaveTrack(
        track: OpenTrack,
        readKeptGpx: suspend () -> String?,
    ) {
        val shown = keptRouteForTrack(_state.value.routes, track)
        val hasLine = track.track.lines.any { line -> line.size >= 2 }
        val tap = KeepSave(private = hasLine && privateRoutes?.canSavePrivate() == true, owner = privateRoutes?.liveAccount())
        scope.launch {
            if (shown != null) {
                removeShown(shown)
                return@launch
            }
            val initialKey = track.gpxHash?.let { "gpx:$it" } ?: "track:${track.openedAt}:${track.title}"
            var activeKey: String? = null
            var startGen = 0L
            try {
                val ready =
                    awaitKeepSave(
                        tap = tap,
                        initialKey = initialKey,
                        findExisting = { keptRouteForTrack(_state.value.routes, track) },
                    ) ?: return@launch
                activeKey = initialKey
                startGen = ready.startGen
                val bridge = ready.bridge
                val initialStamp = ready.stamp
                val keptText = if (bridge == null || track.gpxHash == null) runCatchingExceptCancel { readKeptGpx() } else null
                val prepared =
                    withContext(processing) {
                        val text = if (bridge == null || track.gpxHash == null) keptText ?: fallbackGpxForTrack(track) else ""
                        val hash = track.gpxHash ?: gpxSha256(text)
                        val now = clock.now().toEpochMilliseconds()
                        val draft = bridge?.let { toPrivateRouteDraft(track, normalizeUri = it::normalizeUri) }
                        val phoneRoute = if (bridge == null) savedRouteFromTrack("", track, text, now) else null
                        PreparedTrackSave(text = text, hash = hash, draft = draft, phoneRoute = phoneRoute)
                    }
                val hashKey = "gpx:${prepared.hash}"
                if (bridge != null && initialStamp != null) {
                    val expectedAccount = initialStamp.account ?: return@launch
                    val (readyDraft, handoffKey) =
                        awaitPostPreparePrivateSave(
                            bridge = bridge,
                            stamp = initialStamp,
                            expectedAccount = expectedAccount,
                            draft = prepared.draft,
                            findExisting = { _state.value.routes.firstOrNull { it.hasGpxHash(prepared.hash) } },
                            initialKey = initialKey,
                            targetKey = hashKey,
                            onHandedOff = { activeKey = null },
                        ) ?: return@launch
                    savePrivateWithKey(
                        bridge,
                        readyDraft,
                        expectedAccount,
                        initialStamp,
                        null,
                        prepared.hash,
                        handoffKey,
                        _mapMessages,
                    )
                    return@launch
                }
                val template = prepared.phoneRoute ?: return@launch
                opMutex.withLock {
                    syncAccountLocked()
                    activeKey?.let {
                        if (accountGen == startGen) pendingPrivateSaves.remove(it)
                        activeKey = null
                    }
                    if (hashKey != initialKey && hashKey in pendingPrivateSaves) return@launch
                    savePhoneRouteLocked(template.copy(id = nextId(template.savedAt)), prepared.text)
                }
            } finally {
                activeKey?.let { key ->
                    withContext(NonCancellable) {
                        opMutex.withLock {
                            syncAccountLocked()
                            if (accountGen == startGen) pendingPrivateSaves.remove(key)
                        }
                    }
                }
            }
        }
    }

    /** Renames the saved route [id] to [rawName] (on the homeserver for a private route). */
    fun rename(
        id: String,
        rawName: String,
    ) {
        val clean = normalizeSavedRouteName(rawName)
        if (clean.isEmpty()) return
        scope.launch {
            loadJob?.join()
            opMutex.withLock {
                syncAccountLocked()
                val current = _state.value.routes.firstOrNull { it.id == id } ?: return@withLock
                if (current.name == clean) return@withLock
                if (current.kept == Kept.Private && current.uri != null && privateRoutes != null) {
                    val account = activePrivateAccountLocked()
                    if (account != null && privateRouteOwner(current.uri) == account) privateRoutes.rename(current.uri, clean)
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

    /** Deletes the saved route [id] (on the homeserver for a private route) with Undo. */
    fun delete(id: String) {
        scope.launch {
            loadJob?.join()
            opMutex.withLock {
                syncAccountLocked()
                val existing = _state.value.routes.firstOrNull { it.id == id } ?: return@withLock
                removeWithUndoLocked(existing, _screenMessages)
            }
        }
    }

    private suspend fun restorePhoneSuspended(
        route: SavedRoute,
        gpxText: String,
        channel: Channel<SavedRouteMessage>,
    ) {
        loadJob?.join()
        opMutex.withLock {
            syncAccountLocked()
            if (_state.value.routes.any { it.id == route.id }) return@withLock
            if (!persistSavePhoneLocked(route, gpxText)) {
                channel.trySend(SavedRouteMessage(SAVE_FAILED))
            }
        }
    }

    /**
     * Shares the saved route [id] as a GPX file via [to], reconstructing from the homeserver `route`
     * when private, optionally cutting 200 m from both ends ([trimEnds]), and ignoring rapid repeat
     * taps.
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
                val loaded = opMutex.withLock { loadRouteSourceLocked(id) } ?: return@launch
                val remote = loaded.remote
                val file =
                    if (remote != null) {
                        withContext(processing) { privateRouteShareFile(remote.record, trimEnds) }
                    } else {
                        loaded.phoneGpx?.let { raw ->
                            withContext(processing) {
                                val copyright =
                                    if (loaded.route.kind == SavedRouteKind.Planned) GpxWriter.OpenStreetMap else null
                                val gpxText =
                                    trimGpxForShare(raw, loaded.route.name, trimEnds, copyright = copyright)
                                        ?: return@withContext null
                                SharedFile(gpxFileName(loaded.route.name), GPX_MIME_TYPE, gpxText)
                            }
                        }
                    }
                val shared =
                    runIfSameAccount(loaded.stamp) {
                        if (file == null) {
                            _screenMessages.trySend(SavedRouteMessage(if (trimEnds) TOO_SHORT_TO_TRIM else READ_FAILED))
                            false
                        } else {
                            to(file)
                            true
                        }
                    } == true
                if (shared) delay(SHARE_COOLDOWN_MS)
            }
    }

    /**
     * Reads the saved route [id] off the main thread (reconstructing from the homeserver `route`
     * when private) and hands it to [openTrack].
     */
    fun open(
        id: String,
        openTrack: (name: String, gpxText: String) -> Unit,
    ) = openRoute(id) { name, gpxText, _ -> openTrack(name, gpxText) }

    /**
     * Reads the saved route [id] off the main thread (reconstructing from the homeserver `route`
     * when private) and hands its title, GPX text and saved [TravelMode] to [openTrack].
     */
    fun openRoute(
        id: String,
        openTrack: (name: String, gpxText: String, mode: TravelMode?) -> Unit,
    ) {
        scope.launch {
            loadJob?.join()
            val loaded = opMutex.withLock { loadRouteSourceLocked(id) } ?: return@launch
            val remote = loaded.remote
            val text =
                if (remote != null) {
                    withContext(processing) { privateRouteOpenedGpx(remote.record) }
                } else {
                    loaded.phoneGpx
                }
            runIfSameAccount(loaded.stamp) {
                if (text == null) {
                    _screenMessages.trySend(SavedRouteMessage(READ_FAILED))
                } else {
                    val mode = loaded.route.mode?.takeIf { it != TravelMode.Transit }
                    openTrack(remote?.record?.draft?.name ?: loaded.route.name, text, mode)
                }
            }
        }
    }

    private suspend fun loadRouteSourceLocked(id: String): LoadedRouteSource? {
        syncAccountLocked()
        val route = _state.value.routes.firstOrNull { it.id == id } ?: return null
        if (route.kept == Kept.Private) {
            val activeAccount = activePrivateAccountLocked() ?: return null
            val stamp = captureAccountStampLocked()
            val remote =
                remoteRoutes.firstOrNull {
                    PRIVATE_ROUTE_ID_PREFIX + it.record.id == id && privateRouteOwner(it.record.uri) == activeAccount
                } ?: return null
            return LoadedRouteSource(stamp, route, remote, null)
        }
        return LoadedRouteSource(null, route, null, store?.let { runCatchingExceptCancel { it.readGpx(id) } })
    }

    private fun resetAccountStateLocked(account: String?) {
        currentAccount = account
        accountGen++
        remoteRoutes = emptyList()
        decodedByUri.clear()
        pendingPrivateSaves.clear()
        pendingPrivateSaveUris.clear()
        suppressedDeleteUris.clear()
        syncedRemoteAccount = null
        syncedRemoteIncoming = null
        publishLocked()
        remoteSyncSignal.value += 1L
    }

    /**
     * A Keep tap on a route shown as kept removes that route and never saves it: gone by now (a second
     * tap, another phone) ends quietly, which keeps the first removal's Undo on screen. A private route
     * goes only while its owner is still the one signed in, whatever Experimental says.
     */
    private suspend fun removeShown(shown: SavedRoute) {
        opMutex.withLock {
            syncAccountLocked()
            val owner = shown.uri?.takeIf { shown.kept == Kept.Private && privateRoutes != null }?.let { privateRouteOwner(it) ?: "" }
            if (owner != null && (activePrivateAccountLocked() != owner || privateRoutes?.liveAccount() != owner)) {
                failIfSameAccountLocked(owner, DELETE_FAILED)
                return@withLock
            }
            _state.value.routes
                .firstOrNull { it.id == shown.id && it.uri == shown.uri }
                ?.let { removeWithUndoLocked(it, _mapMessages) }
        }
    }

    /**
     * Waits until phone routes are loaded and the private routes decoded (and, for a private save,
     * the account known), then reserves [initialKey]. A private save goes on only while [KeepSave.owner]
     * is still signed in with private saves on; an end without a save says so once to that account.
     */
    private suspend fun awaitKeepSave(
        tap: KeepSave,
        initialKey: String,
        findExisting: () -> SavedRoute?,
    ): KeepReadyResult? {
        while (true) {
            loadJob?.join()
            awaitRemoteDecoded(needAccount = tap.private && tap.owner != null)
            var retry = false
            val result =
                opMutex.withLock {
                    syncAccountLocked()
                    val remote = privateRoutes
                    if (remote != null && !isRemoteSyncedLocked(remote, needAccount = tap.private && tap.owner != null)) {
                        retry = true
                        return@withLock null
                    }
                    val ownerSignedIn =
                        remote != null && tap.owner != null && activePrivateAccountLocked() == tap.owner &&
                            remote.liveAccount() == tap.owner
                    if (tap.private && (!ownerSignedIn || !remote.canSavePrivate())) {
                        failIfSameAccountLocked(tap.owner)
                        return@withLock null
                    }
                    findExisting()?.let { existing ->
                        _mapMessages.trySend(SavedRouteMessage("Kept “${existing.name}”"))
                        return@withLock null
                    }
                    if (initialKey in pendingPrivateSaves) return@withLock null
                    if (_state.value.routes.size + pendingPrivateSaves.size >= MAX_SAVED_ROUTES) {
                        _mapMessages.trySend(SavedRouteMessage(LIMIT_REACHED))
                        return@withLock null
                    }
                    pendingPrivateSaves += initialKey
                    if (tap.private) {
                        KeepReadyResult(remote, captureAccountStampLocked(), accountGen)
                    } else {
                        KeepReadyResult(null, null, accountGen)
                    }
                }
            if (!retry) return result
        }
    }

    private fun isRemoteSyncedLocked(
        bridge: PrivateRoutesBridge,
        needAccount: Boolean = false,
    ): Boolean {
        val expectedAccount = if (bridge.signedOut.value) null else bridge.account.value
        if (expectedAccount == null) return !needAccount || bridge.signedOut.value
        val expectedRoutes = bridge.routes.value
        if (remoteRoutes.isEmpty() && expectedRoutes.none { privateRouteOwner(it.record.uri) == expectedAccount }) return true
        return currentAccount == expectedAccount &&
            syncedRemoteAccount == expectedAccount &&
            syncedRemoteIncoming == expectedRoutes
    }

    private suspend fun awaitRemoteDecoded(needAccount: Boolean = false) {
        val bridge = privateRoutes ?: return
        remoteSyncSignal.first {
            opMutex.withLock {
                syncAccountLocked()
                isRemoteSyncedLocked(bridge, needAccount)
            }
        }
    }

    private suspend fun awaitPostPreparePrivateSave(
        bridge: PrivateRoutesBridge,
        stamp: AccountStamp,
        expectedAccount: String,
        draft: PrivateRouteDraft?,
        findExisting: () -> SavedRoute?,
        initialKey: String,
        targetKey: String,
        onHandedOff: () -> Unit,
    ): Pair<PrivateRouteDraft, String>? {
        while (true) {
            awaitRemoteDecoded()
            var retry = false
            val ready =
                opMutex.withLock {
                    syncAccountLocked()
                    if (!isRemoteSyncedLocked(bridge)) {
                        retry = true
                        return@withLock null
                    }
                    if (draft == null || !accountMatchesStampLocked(stamp) || !bridge.canSavePrivate()) {
                        failIfSameAccountLocked(expectedAccount)
                        return@withLock null
                    }
                    val existing = findExisting()
                    if (existing != null) {
                        _mapMessages.trySend(SavedRouteMessage("Kept “${existing.name}”"))
                        return@withLock null
                    }
                    if (targetKey != initialKey && targetKey in pendingPrivateSaves) return@withLock null
                    if (targetKey != initialKey) {
                        pendingPrivateSaves.remove(initialKey)
                        pendingPrivateSaves += targetKey
                    }
                    onHandedOff()
                    draft to targetKey
                }
            if (!retry) return ready
        }
    }

    private fun syncAccountLocked() {
        val bridge = privateRoutes ?: return
        val liveAccount = if (bridge.signedOut.value) null else bridge.account.value
        if (liveAccount != currentAccount) resetAccountStateLocked(liveAccount)
    }

    private fun captureAccountStampLocked(): AccountStamp =
        AccountStamp(activePrivateAccountLocked(), privateRoutes?.liveAccount(), accountGen)

    private fun accountMatchesStampLocked(stamp: AccountStamp): Boolean =
        accountGen == stamp.gen && activePrivateAccountLocked() == stamp.account && privateRoutes?.liveAccount() == stamp.live

    /** Says a Keep tap ended without a save or removal, unless another account is signed in by now (not its tap). */
    private fun failIfSameAccountLocked(
        owner: String?,
        text: String = SAVE_FAILED,
    ) {
        if (privateRoutes?.liveAccount() == owner) _mapMessages.trySend(SavedRouteMessage(text))
    }

    private suspend fun savePhoneRouteLocked(
        route: SavedRoute,
        gpxText: String,
    ) {
        val duplicate =
            phoneRoutes.any { existing ->
                (route.gpxHash != null && existing.gpxHash == route.gpxHash) ||
                    (route.routeSignature != null && existing.routeSignature == route.routeSignature)
            }
        if (duplicate) return
        val ok = persistSavePhoneLocked(route, gpxText)
        _mapMessages.trySend(SavedRouteMessage(if (ok) "Kept “${route.name}”" else SAVE_FAILED))
    }

    private suspend inline fun <R> runIfSameAccount(
        stamp: AccountStamp?,
        crossinline block: suspend () -> R,
    ): R? =
        if (stamp == null) {
            block()
        } else {
            opMutex.withLock {
                syncAccountLocked()
                if (!accountMatchesStampLocked(stamp)) null else block()
            }
        }

    private suspend fun processRemoteRoutes(incoming: List<OwnPrivateRoute>) {
        val snapshot =
            opMutex.withLock {
                syncAccountLocked()
                val activeAccount = currentAccount
                val startedGen = accountGen
                val owned =
                    if (activeAccount == null) {
                        emptyList()
                    } else {
                        incoming.filter { privateRouteOwner(it.record.uri) == activeAccount }
                    }
                val ownedUris = owned.mapTo(HashSet()) { it.record.uri }
                suppressedDeleteUris.retainAll(ownedUris)
                val visible = owned.filterNot { it.record.uri in suppressedDeleteUris }
                val decodeList =
                    visible.mapNotNull { own ->
                        val rec = own.record
                        if (decodedByUri[rec.uri]?.isFor(rec.draft) == true) null else rec
                    }
                RemoteDecodeSnapshot(activeAccount, startedGen, visible, decodeList)
            }
        val newlyDecoded =
            if (snapshot.toDecode.isEmpty()) {
                emptyMap()
            } else {
                withContext(processing) {
                    snapshot.toDecode.associate { rec -> rec.uri to decodePrivate(rec) }
                }
            }
        opMutex.withLock {
            val bridge = privateRoutes ?: return@withLock
            val liveAccount = if (bridge.signedOut.value) null else bridge.account.value
            if (accountGen != snapshot.startedGen || currentAccount != snapshot.account || liveAccount != snapshot.account) {
                return@withLock
            }
            val visible = snapshot.visible.filterNot { it.record.uri in suppressedDeleteUris }
            val activeUris = visible.mapTo(HashSet()) { it.record.uri }
            decodedByUri.keys.retainAll(activeUris)
            newlyDecoded.forEach { (uri, geom) ->
                if (uri in activeUris) decodedByUri[uri] = geom
            }
            remoteRoutes = visible
            // A save stays reserved until its route is on the list, so a second tap in between keeps it once.
            val incomingSigs = visible.mapNotNullTo(HashSet()) { it.record.routeSignature }
            val incomingHashes = visible.mapNotNullTo(HashSet()) { it.record.gpxHash }
            // A save whose write the outbox dropped before its route was decoded is let go too, so Keep works again.
            pendingPrivateSaveUris.entries.removeAll { (key, uri) ->
                (uri in activeUris || !bridge.lists(uri)).also { if (it) pendingPrivateSaves.remove(key) }
            }
            pendingPrivateSaves.removeAll { key ->
                when {
                    key.startsWith("sig:") -> key.removePrefix("sig:") in incomingSigs
                    key.startsWith("gpx:") -> key.removePrefix("gpx:") in incomingHashes
                    else -> false
                }
            }
            syncedRemoteAccount = snapshot.account
            syncedRemoteIncoming = incoming
            publishLocked()
            remoteSyncSignal.value += 1L
        }
    }

    private suspend fun savePrivateWithKey(
        bridge: PrivateRoutesBridge,
        draft: PrivateRouteDraft,
        expectedAccount: String,
        stamp: AccountStamp,
        routeSignature: String?,
        gpxHash: String?,
        saveKey: String,
        messageChannel: Channel<SavedRouteMessage>,
        restore: Boolean = false,
    ) {
        try {
            val onQueued: (SavedRoute?) -> Unit = { queued ->
                scope.launch {
                    var message: String? = null
                    opMutex.withLock {
                        syncAccountLocked()
                        if (accountMatchesStampLocked(stamp)) {
                            // Kept until the decoded list has it; a write the outbox already dropped is no longer listed.
                            val uri = queued?.uri?.takeIf { uri -> remoteRoutes.none { it.record.uri == uri } && bridge.lists(uri) }
                            if (uri != null) {
                                pendingPrivateSaveUris[saveKey] = uri
                            } else {
                                pendingPrivateSaves.remove(saveKey)
                                pendingPrivateSaveUris.remove(saveKey)
                            }
                            message = if (queued == null) SAVE_FAILED else "Kept “${queued.name}”"
                        }
                    }
                    message?.let { messageChannel.trySend(SavedRouteMessage(it)) }
                }
            }
            if (restore) {
                bridge.restore(draft, expectedAccount, routeSignature, gpxHash, onQueued)
            } else {
                bridge.save(draft, expectedAccount, routeSignature, gpxHash, onQueued)
            }
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                opMutex.withLock {
                    syncAccountLocked()
                    if (accountMatchesStampLocked(stamp)) {
                        pendingPrivateSaves.remove(saveKey)
                        pendingPrivateSaveUris.remove(saveKey)
                    }
                }
            }
            throw t
        }
    }

    private fun PrivateRoutesBridge.lists(uri: String): Boolean = routes.value.any { it.record.uri == uri }

    private fun activePrivateAccountLocked(): String? =
        when {
            privateRoutes == null -> currentAccount
            privateRoutes.signedOut.value -> null
            else -> privateRoutes.account.value?.takeIf { it == currentAccount && privateRoutes.liveAccount() == currentAccount }
        }

    private fun mergedRoutesLocked(): List<SavedRoute> {
        val activeAccount = activePrivateAccountLocked()
        val remoteMapped =
            if (activeAccount == null) {
                emptyList()
            } else {
                remoteRoutes
                    .filter { privateRouteOwner(it.record.uri) == activeAccount }
                    .map { own ->
                        // Never decoded here (on the caller's thread): a route not decoded yet shows without its line.
                        val decoded = decodedByUri[own.record.uri] ?: undecodedPrivateGeometry(own.record)
                        privateRouteToSavedRoute(own.record, own.pending, decoded)
                    }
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
            val account = privateRouteOwner(route.uri)
            if (account == null || activePrivateAccountLocked() != account) return
            val backup = remoteRoutes.firstOrNull { it.record.uri == route.uri }?.record
            suppressedDeleteUris += route.uri
            remoteRoutes = remoteRoutes.filterNot { it.record.uri == route.uri }
            decodedByUri.remove(route.uri)
            publishLocked()
            privateRoutes.delete(route.uri, route.name)
            val undo: (() -> Unit)? =
                backup?.let { rec ->
                    { scope.launch { undoPrivateDelete(rec, channel) } }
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
        val undo: (() -> Unit)? = backupText?.let { text -> { scope.launch { restorePhoneSuspended(route, text, channel) } } }
        channel.trySend(SavedRouteMessage("Removed “${route.name}”", undo = undo))
    }

    /**
     * Undo of a private route's delete: writes the `route` post again from the backup in memory while
     * the same account is signed in, also with Experimental off (it never becomes a phone route, which
     * every account on this phone would see).
     */
    private suspend fun undoPrivateDelete(
        rec: PrivateRouteRecord,
        channel: Channel<SavedRouteMessage>,
    ) {
        val bridge = privateRoutes ?: return
        val account = privateRouteOwner(rec.uri) ?: return
        val saveKey = "uri:${rec.uri}"
        val stamp =
            opMutex.withLock {
                syncAccountLocked()
                val stamp = captureAccountStampLocked().takeIf { it.account == account } ?: return@withLock null
                val alreadyPresent = _state.value.routes.any { it.uri == rec.uri }
                if (saveKey in pendingPrivateSaves || alreadyPresent) return@withLock null
                pendingPrivateSaves += saveKey
                stamp
            } ?: return
        savePrivateWithKey(bridge, rec.draft, account, stamp, rec.routeSignature, rec.gpxHash, saveKey, channel, restore = true)
    }

    private fun keptRouteForTrack(
        routes: List<SavedRoute>,
        track: OpenTrack?,
    ): SavedRoute? {
        val hash = track?.gpxHash ?: return null
        routes.firstOrNull { it.gpxHash == hash }?.let { return it }
        val byOpened = routes.filter { it.openedGpxHash == hash }
        return when (byOpened.size) {
            0 -> null
            1 -> byOpened.single()
            else -> byOpened.singleOrNull { it.name == track.title }
        }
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

    /** A Keep tap that saves: privately for [owner] (the pubky signed in at the tap) when [private], else on the phone. */
    private data class KeepSave(
        val private: Boolean,
        val owner: String?,
    )

    private data class KeepReadyResult(
        val bridge: PrivateRoutesBridge?,
        val stamp: AccountStamp?,
        val startGen: Long,
    )

    private data class AccountStamp(
        val account: String?,
        val live: String?,
        val gen: Long,
    )

    private data class LoadedRouteSource(
        val stamp: AccountStamp?,
        val route: SavedRoute,
        val remote: OwnPrivateRoute?,
        val phoneGpx: String?,
    )

    private data class PreparedTrackSave(
        val text: String,
        val hash: String,
        val draft: PrivateRouteDraft?,
        val phoneRoute: SavedRoute?,
    )

    private data class RemoteDecodeSnapshot(
        val account: String?,
        val startedGen: Long,
        val visible: List<OwnPrivateRoute>,
        val toDecode: List<PrivateRouteRecord>,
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

        override fun liveAccount(): String? = (accountState() as? AccountState.SignedIn)?.takeUnless { it.signingOut }?.user?.publicKey

        override fun normalizeUri(uri: String): String = writes().normalize(uri)

        override fun save(
            draft: PrivateRouteDraft,
            expectedAccount: String,
            routeSignature: String?,
            gpxHash: String?,
            onQueued: (SavedRoute?) -> Unit,
        ) = writes().savePrivateRoute(draft, expectedAccount, routeSignature, gpxHash, onQueued = onQueued)

        override fun restore(
            draft: PrivateRouteDraft,
            expectedAccount: String,
            routeSignature: String?,
            gpxHash: String?,
            onQueued: (SavedRoute?) -> Unit,
        ) = writes().savePrivateRoute(draft, expectedAccount, routeSignature, gpxHash, undoDelete = true, onQueued = onQueued)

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
