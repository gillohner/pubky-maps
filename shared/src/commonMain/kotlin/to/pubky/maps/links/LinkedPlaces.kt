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
    /** An open short link that is still unfollowed: asked again when a connection comes. */
    private data class PendingShortLink(
        val text: String,
        val fromText: OpenedLink,
        val generation: Int,
        /** [signals] when the last answer for it was asked; another count means a connection came since. */
        val askedAt: Int,
    )

    private val _state = MutableStateFlow(LinkedPlaceState())
    val state: StateFlow<LinkedPlaceState> = _state.asStateFlow()

    // Buffered, so a note sent before the map screen collects (it was behind Settings) still shows.
    private val _messages = Channel<String>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** One-off notes for the user ("no place in this link"); for one collector, the map screen. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    /** Reads a link or asks a short link again; one at a time, on the main thread. */
    private var job: Job? = null
    private var pending: PendingShortLink? = null

    /** Grows with every [retryUnfollowed]: a request that ends unfollowed asks again when it grew meanwhile. */
    private var signals = 0

    /** The Pinakes servers last given to [open] or [retryUnfollowed], for the next retry. */
    private var servers: List<String> = emptyList()

    /** Opens the map link in [text] with the user's Pinakes servers (in order), returning its [LinkedPlaceState.generation]. */
    fun open(
        text: String,
        list: List<String>,
    ): Int {
        job?.cancel()
        val askedAt = signals
        servers = list
        val generation = _state.updateAndGet { it.copy(opening = true, generation = it.generation + 1) }.generation
        job =
            scope.launch {
                val fromText = attempt { if (io != null) withContext(io) { links.read(text) } else links.read(text) }
                if (fromText == null) {
                    val current = write(generation) { it.copy(opening = false) }
                    if (current.generation == generation) {
                        _messages.trySend(NOT_A_MAP_LINK)
                        // The sheet stays as it was, and so does its short link (also a request this open stopped).
                        val kept = pending
                        if (kept != null && current.unfollowed()) followUp(kept.copy(generation = generation))
                    }
                    return@launch
                }
                // Shown at once when the text names a point, a search, or route stops; a short link
                // waits for its redirect (its text holds no place).
                val shownNow =
                    fromText.point != null ||
                        fromText.query != null ||
                        fromText.origin != null ||
                        fromText.waypoints.isNotEmpty()
                if (shownNow) {
                    write(generation) { placed(fromText, generation, placedAt = nextPlacedAt(it)) }
                    // The new place replaces the sheet; until then a short link shown there stays armed.
                    pending = null
                }
                val offline = offlineMode()
                val refined = resolveLink(text, fromText, readablePinakes(list), offline)
                val updated =
                    write(generation) {
                        val moved = !shownNow || refined.point != fromText.point
                        placed(refined, generation, placedAt = if (moved) nextPlacedAt(it) else it.placedAt)
                    }
                if (updated.generation != generation) return@launch
                pending = null
                if (updated.unfollowed()) followUp(PendingShortLink(text, fromText, generation, askedAt))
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
        pending = null
        return _state
            .updateAndGet { LinkedPlaceState(place = place, generation = it.generation + 1, placedAt = nextPlacedAt(it)) }
            .generation
    }

    /** Closes the place card. */
    fun close() {
        job?.cancel()
        pending = null
        _state.update { LinkedPlaceState(generation = it.generation + 1, placedAt = it.placedAt) }
    }

    /**
     * Says a connection came back or Offline mode went off: an open short link that is still
     * unfollowed is asked again with [list] (else the last servers), its sheet staying as it is. A
     * request running now asks once more when it ends unfollowed, however many signals came.
     */
    fun retryUnfollowed(list: List<String>? = null) {
        signals++
        if (list != null) servers = list
        val kept = pending ?: return
        if (job?.isActive == true) return
        if (_state.value.let { it.generation != kept.generation || !it.unfollowed() }) {
            pending = null
            return
        }
        job = scope.launch { followUp(pending ?: return@launch) }
    }

    /**
     * Keeps [start] armed, and asks it again while a signal came since its last request, there is a
     * connection and Offline mode is off (both checked at each request).
     */
    private suspend fun followUp(start: PendingShortLink) {
        val generation = start.generation
        pending = start
        while (true) {
            val link = pending?.takeIf { it.generation == generation } ?: return
            if (link.askedAt == signals || offlineMode() || !connected()) return
            val asking = signals
            val refined =
                resolveLink(link.text, link.fromText, readablePinakes(servers), offline = false, keepUnfollowed = true)
            val updated =
                write(generation) { state ->
                    val next = placed(refined, generation, placedAt = state.placedAt)
                    val moved =
                        next.route != null || next.place?.point != state.place?.point || next.place?.query != state.place?.query
                    if (moved) next.copy(placedAt = nextPlacedAt(state)) else next
                }
            if (updated.generation != generation) return
            pending = if (updated.unfollowed()) pending?.copy(askedAt = asking) else null
        }
    }

    private fun LinkedPlaceState.unfollowed(): Boolean = place?.shortLinkUnfollowed == true && route == null

    private suspend fun resolveLink(
        text: String,
        fromText: OpenedLink,
        pinakesServers: List<String>,
        offline: Boolean,
        keepUnfollowed: Boolean = false,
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
                    shortLinkUnfollowed = keepUnfollowed,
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
