package to.pubky.maps.links

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.toPlaceRef
import to.pubky.maps.tracks.SharedFile
import kotlin.time.Clock

/** A multi-stop route carried by an opened map link. */
data class LinkedRoute(
    val origin: LinkStop?,
    val waypoints: List<LinkStop>,
    val destination: LinkStop,
    val mode: TravelMode?,
)

/** The place the map shows because a link was opened, and the links shared into the app. */
data class LinkedPlaceState(
    val place: PlaceRef? = null,
    /** The app the link came from. */
    val provider: LinkProvider? = null,
    /** A link is being read and there is nothing to show yet (a short link is being followed). */
    val opening: Boolean = false,
    /** Grows with every [LinkedPlaces.open], [LinkedPlaces.show] and [LinkedPlaces.close]; a result of an older one is dropped. */
    val generation: Int = 0,
    /**
     * Changes whenever [place] gets a new point to show, also from one run of the app to the next. The
     * map moves there once per value, so coming back from Settings does not move it again, the same link
     * opened twice does, and a place shown after the process was stopped is never taken for the one the
     * map moved to before (the activity keeps that one's value in saved state). The clock's milliseconds
     * when the point came, or one more than the value before when the clock went back.
     */
    val placedAt: Long = 0,
    /** Non-null when the opened link carries intermediate waypoints to open in route planning. */
    val route: LinkedRoute? = null,
)

/**
 * Opens the map links other apps hand to Pubky Maps, one at a time: a newer link replaces one still
 * being read. A link that names a point (or a search) shows at once from its text; then the core
 * follows a short link and asks Pinakes, and the result refines the place where it is. Lives as long
 * as the app process, so a place survives the activity being recreated. A saved point is shown
 * through [show] instead, read by no core. [onPinakesReachable] hears
 * whether the Pinakes servers answered, for the map's notice.
 */
class LinkedPlaces(
    private val links: MapLinks,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
    /** The Pinakes servers of a list the app can read (see [to.pubky.maps.search.PinakesCardShapes]). */
    private val readablePinakes: (List<String>) -> List<String> = { it },
    private val offlineMode: () -> Boolean = { OfflineMode.on },
    private val connected: () -> Boolean = { true },
    private val io: CoroutineDispatcher? = null,
    private val onPinakesReachable: (Boolean) -> Unit = {},
) {
    private data class PendingShortLink(
        val text: String,
        val fromText: OpenedLink,
        val list: List<String>,
        val generation: Int,
    )

    private data class PendingRetryRequest(
        val list: List<String>?,
        val hasNetwork: Boolean,
    )

    private data class SuspendedPending(
        val pending: PendingShortLink,
        val retry: PendingRetryRequest?,
        val generation: Int,
    )

    private val _state = MutableStateFlow(LinkedPlaceState())
    val state: StateFlow<LinkedPlaceState> = _state.asStateFlow()

    private val pendingShortLink = MutableStateFlow<PendingShortLink?>(null)

    // Buffered, so a note sent before the map screen collects (it was behind Settings) still shows.
    private val _messages = Channel<String>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** One-off notes for the user ("no place in this link"); for one collector, the map screen. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var job: Job? = null
    private var retryJob: Job? = null
    private var activeRetryRequest: PendingRetryRequest? = null
    private var queuedRetry: PendingRetryRequest? = null
    private var suspendedPending: SuspendedPending? = null

    /** Opens the map link in [text] with the user's Pinakes servers (in order), returning its [LinkedPlaceState.generation]. */
    fun open(
        text: String,
        list: List<String>,
    ): Int {
        job?.cancel()
        val wasRetrying = retryJob?.isActive == true
        val activeRetry = activeRetryRequest
        val pendingQueued = queuedRetry
        retryJob?.cancel()
        retryJob = null
        activeRetryRequest = null
        queuedRetry = null
        val takenPending = pendingShortLink.getAndUpdate { null }
        val previousSuspended = suspendedPending
        suspendedPending = null
        val pinakesServers = readablePinakes(list)
        val generation = _state.updateAndGet { it.copy(opening = true, generation = it.generation + 1) }.generation
        val carriedPending = takenPending ?: previousSuspended?.pending
        val carriedRetry =
            if (takenPending != null) {
                pendingQueued ?: if (wasRetrying) activeRetry ?: PendingRetryRequest(null, hasNetwork = connected()) else null
            } else {
                previousSuspended?.retry
            }
        if (carriedPending != null) {
            suspendedPending = SuspendedPending(carriedPending, carriedRetry, generation)
        }
        job =
            scope.launch {
                val fromText =
                    attempt {
                        val dispatcher = io
                        if (dispatcher != null) withContext(dispatcher) { links.read(text) } else links.read(text)
                    }
                if (fromText == null) {
                    val current = write(generation) { it.copy(opening = false) }
                    if (current.generation == generation) {
                        val restore = suspendedPending?.takeIf { it.generation == generation }
                        suspendedPending = null
                        if (restore != null && current.place?.shortLinkUnfollowed == true && current.route == null) {
                            val restoredPending = restore.pending.copy(generation = generation)
                            pendingShortLink.compareAndSet(null, restoredPending)
                            val missedRetry = restore.retry
                            if (missedRetry != null) {
                                retryUnfollowed(missedRetry.list, hasNetwork = missedRetry.hasNetwork)
                            }
                        }
                        _messages.trySend(NOT_A_MAP_LINK)
                    }
                    return@launch
                }
                if (suspendedPending?.generation == generation) suspendedPending = null
                // Shown at once when the text names a point, a search, or route stops; a short link
                // waits for its redirect (its text holds no place).
                val shownNow =
                    fromText.point != null ||
                        fromText.query != null ||
                        fromText.origin != null ||
                        fromText.waypoints.isNotEmpty()
                if (shownNow) write(generation) { placed(fromText, generation, placedAt = nextPlacedAt(it)) }
                val offline = offlineMode()
                val refined = resolveLink(text, fromText, pinakesServers, offline)
                val updated =
                    write(generation) {
                        val moved = !shownNow || refined.point != fromText.point
                        placed(refined, generation, placedAt = if (moved) nextPlacedAt(it) else it.placedAt)
                    }
                if (updated.generation == generation && updated.place?.shortLinkUnfollowed == true && updated.route == null) {
                    val nextPending = PendingShortLink(text = text, fromText = fromText, list = list, generation = generation)
                    pendingShortLink.value = nextPending
                    if (_state.value.generation != generation) pendingShortLink.compareAndSet(nextPending, null)
                }
            }
        return generation
    }

    /**
     * Shows [place] as it is, read by no core and asked of no server: a saved point (a dropped pin,
     * typed coordinates) that stays on the phone, returning its [LinkedPlaceState.generation].
     * Replaces a link still being read.
     */
    fun show(place: PlaceRef): Int {
        job?.cancel()
        retryJob?.cancel()
        retryJob = null
        activeRetryRequest = null
        queuedRetry = null
        suspendedPending = null
        pendingShortLink.value = null
        return _state
            .updateAndGet { LinkedPlaceState(place = place, generation = it.generation + 1, placedAt = nextPlacedAt(it)) }
            .generation
    }

    /** Closes the place card. */
    fun close() {
        job?.cancel()
        retryJob?.cancel()
        retryJob = null
        activeRetryRequest = null
        queuedRetry = null
        suspendedPending = null
        pendingShortLink.value = null
        _state.update { LinkedPlaceState(generation = it.generation + 1, placedAt = it.placedAt) }
    }

    /**
     * Re-asks an open unfollowed short map link once more when a connection returns or Offline mode
     * goes off, keeping the open place sheet visible until the answer arrives. Does nothing after
     * the sheet has been closed or replaced, while Offline mode or no-network persists, or queues
     * one follow-up check if a retry for the same opening is already running.
     */
    fun retryUnfollowed(
        list: List<String>? = null,
        hasNetwork: Boolean = connected(),
    ) {
        val pending = pendingShortLink.value
        if (pending == null) {
            val suspended = suspendedPending ?: return
            if (!offlineMode() && hasNetwork) {
                suspendedPending = suspended.copy(retry = PendingRetryRequest(list, hasNetwork))
            }
            return
        }
        val current = _state.value
        if (current.generation != pending.generation ||
            current.opening ||
            current.place?.shortLinkUnfollowed != true ||
            current.route != null
        ) {
            pendingShortLink.compareAndSet(pending, null)
            return
        }
        if (offlineMode() || !hasNetwork) return
        if (retryJob?.isActive == true) {
            queuedRetry = PendingRetryRequest(list, hasNetwork)
            return
        }
        val servers = list ?: pending.list
        val pinakesServers = readablePinakes(servers)
        val generation = pending.generation
        val request = PendingRetryRequest(servers, hasNetwork)
        activeRetryRequest = request
        retryJob =
            scope.launch {
                val thisJob = coroutineContext[Job]
                if (offlineMode()) {
                    if (activeRetryRequest == request) activeRetryRequest = null
                    queuedRetry = null
                    if (retryJob === thisJob) retryJob = null
                    return@launch
                }
                val refined =
                    resolveLink(
                        pending.text,
                        pending.fromText,
                        pinakesServers,
                        offline = false,
                        preserveUnfollowedOnError = true,
                    )
                val updated =
                    write(generation) { state ->
                        val currentPlace = state.place
                        val nextPlace = refined.toPlaceRef()
                        val isRoute = refined.origin != null || refined.waypoints.isNotEmpty()
                        val moved =
                            isRoute ||
                                currentPlace == null ||
                                nextPlace.point != currentPlace.point ||
                                nextPlace.query != currentPlace.query
                        placed(
                            refined,
                            generation,
                            placedAt = if (moved) nextPlacedAt(state) else state.placedAt,
                        )
                    }
                if (activeRetryRequest == request) activeRetryRequest = null
                val queued = queuedRetry
                queuedRetry = null
                if (retryJob === thisJob) retryJob = null
                if (updated.generation == generation) {
                    if (updated.place?.shortLinkUnfollowed == true && updated.route == null) {
                        val refreshed = pending.copy(list = servers)
                        pendingShortLink.compareAndSet(pending, refreshed)
                        if (_state.value.generation != generation) {
                            pendingShortLink.compareAndSet(refreshed, null)
                        } else if (queued != null) {
                            retryUnfollowed(queued.list ?: servers, hasNetwork = queued.hasNetwork)
                        }
                    } else {
                        pendingShortLink.compareAndSet(pending, null)
                    }
                }
            }
    }

    private suspend fun resolveLink(
        text: String,
        fromText: OpenedLink,
        pinakesServers: List<String>,
        offline: Boolean,
        preserveUnfollowedOnError: Boolean = false,
    ): OpenedLink {
        val refined =
            try {
                links.open(text, if (offline) emptyList() else pinakesServers) ?: fromText
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // No core (it could not be built): the link text is all there is. Keep an already
                // unfollowed short link flagged during a retry so a later connection change can try again.
                fromText.copy(
                    shortLinkUnfollowed = preserveUnfollowedOnError,
                    coreUnavailable = true,
                )
            }
        if (!offline && !offlineMode() && pinakesServers.isNotEmpty() && !refined.coreUnavailable) {
            onPinakesReachable(!refined.pinakesUnreachable)
        }
        return refined
    }

    /**
     * Applies [change] only while no newer open or close came (a cancel does not stop a job that already
     * got its result); returns the state after.
     */
    private fun write(
        generation: Int,
        change: (LinkedPlaceState) -> LinkedPlaceState,
    ): LinkedPlaceState = _state.updateAndGet { if (it.generation == generation) change(it) else it }

    /**
     * A [LinkedPlaceState.placedAt] for a new point after [current]: worked out from [current], not
     * from a count kept aside, so a state update that runs its change again still lands above the state
     * it changes.
     */
    private fun nextPlacedAt(current: LinkedPlaceState): Long = maxOf(current.placedAt + 1, clock.now().toEpochMilliseconds())

    private fun placed(
        link: OpenedLink,
        generation: Int,
        placedAt: Long,
    ): LinkedPlaceState {
        val route =
            if (link.origin != null || link.waypoints.isNotEmpty()) {
                LinkedRoute(
                    origin = link.origin,
                    waypoints = link.waypoints,
                    destination = LinkStop(link.point.takeUnless { link.pointIsView }, link.name, link.query),
                    mode = link.travelMode,
                )
            } else {
                null
            }
        return LinkedPlaceState(
            place = link.toPlaceRef(),
            provider = link.provider,
            generation = generation,
            placedAt = placedAt,
            route = route,
        )
    }

    /** [block]'s result, or null when it throws (a shared link must never crash the app). */
    private inline fun <T> attempt(block: () -> T?): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    companion object {
        const val NOT_A_MAP_LINK = "This link has no place Pubky Maps can show."
    }
}

/** What the app needs for map links: the core's reader, the opened place, and the platform's share sheet. */
class AppLinks(
    val mapLinks: MapLinks,
    val linkedPlaces: LinkedPlaces,
    /** Texts of links other apps sent (`VIEW`/`SEND` intents), each to be opened once. */
    val incoming: Flow<String>,
    /** Shares text through the system share sheet. */
    val share: (String) -> Unit,
    /** Which map apps are on the phone, for "Open in". */
    val installedApps: InstalledApps,
    /** Opens an "Open in" entry in its app (or the browser, or the `geo:` chooser). */
    val openApp: (OpenInAction) -> Unit,
    /** Shares a file (a route's GPX) through the system share sheet; null where the platform cannot. */
    val shareFile: ((SharedFile) -> Unit)? = null,
)
