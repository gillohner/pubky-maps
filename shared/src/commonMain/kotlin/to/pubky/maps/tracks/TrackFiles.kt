package to.pubky.maps.tracks

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import to.pubky.maps.routes.SavedRoutesController
import to.pubky.maps.routing.TravelMode
import kotlin.time.Clock

/** What reading a file another app handed over gave. */
sealed interface TrackFile {
    /**
     * The file's [text], and its [name] as the other app gave it ("Uetliberg.gpx"), when it gave one,
     * plus optional [savedMode] and [reversed] state restored for kept tracks and saved routes.
     */
    data class Read(
        val name: String?,
        val text: String,
        val savedMode: TravelMode? = null,
        val reversed: Boolean = false,
    ) : TrackFile

    /** Larger than [TrackFiles.MAX_BYTES]: not read. */
    data object TooLarge : TrackFile

    /** The file could not be opened or read (moved, deleted, permission withdrawn). */
    data object Unreadable : TrackFile
}

/** Reads a file another app handed over by its [uri] (Android's `content://`), off the main thread. */
fun interface TrackReader {
    suspend fun read(uri: String): TrackFile
}

/** The track the map shows. */
data class OpenTrack(
    val track: Track,
    /** Its name, else the file's name without `.gpx`, else "Track" ("Waypoints" for a file of waypoints only). */
    val title: String,
    /**
     * Changes with every track opened, also from one run of the app to the next: the map fits each one
     * once, also the same file opened again, and a track opened after the process was stopped is never
     * taken for the one the map fitted before (the activity keeps that one's opening in saved state).
     * [KEPT] for a track shown again from the phone, which the map does not fit.
     */
    val openedAt: Long,
    /** SHA-256 hex digest of the GPX file text, used to detect whether this track is already saved in Routes. */
    val gpxHash: String? = null,
    /** Whether the map should fit to this track and close any open place when shown. */
    val fitOnOpen: Boolean = true,
    /** Travel mode saved with this route (or chosen once by the user for an external GPX track). */
    val mode: TravelMode? = null,
    /** True when the user flipped the track's direction via More -> Reverse direction. */
    val reversed: Boolean = false,
) {
    companion object {
        /** The [openedAt] of a track kept from an earlier run: shown where the user left the map. */
        const val KEPT = 0L
    }
}

/**
 * Opens the GPX files other apps hand to Pubky Maps, one at a time: the track shows on the map until
 * the user closes it or opens another. A newer file replaces one still being read. Lives as long as
 * the app process, so the track survives the activity being recreated; with [kept], the file of the
 * track shown is kept on the phone until it is closed, and [showKept] shows it again in a new run.
 * Call it from [scope]'s one thread, as the other functions.
 */
class TrackFiles(
    private val reader: TrackReader,
    private val scope: CoroutineScope,
    private val parsing: CoroutineDispatcher = Dispatchers.Default,
    private val kept: KeptTrackStore? = null,
    private val clock: Clock = Clock.System,
) {
    private val _state = MutableStateFlow<OpenTrack?>(null)

    /** The track shown, or null. */
    val state: StateFlow<OpenTrack?> = _state.asStateFlow()

    private val _opening = MutableStateFlow(false)

    /** Whether a GPX file (incoming or kept from a previous run) is currently being read. */
    val opening: StateFlow<Boolean> = _opening.asStateFlow()

    // Buffered, so a note sent before the map screen collects (it was behind Settings) still shows.
    private val _messages = Channel<String>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** One-off notes for the user ("no track in this file"); for one collector, the map screen. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var job: Job? = null
    private var openToken = 0L
    private var activeOpenToken = 0L
    private var activeKeptToken = 0L
    private var fitPendingToken = 0L

    private fun updateOpening() {
        _opening.value = activeOpenToken != 0L || activeKeptToken != 0L
    }

    /** The last opening's [OpenTrack.openedAt]: the clock's milliseconds then, or one more than the one before. */
    private var opened = OpenTrack.KEPT

    /** Files opened and tracks closed so far: a kept track read after one of them does not cover it. */
    private var asked = 0

    /** The kept track [showKept] is reading, while a file being opened may still fall back to it. */
    private var keptTrack: Deferred<OpenTrack?>? = null

    // Keeps the writes and deletes of the kept file in the order they were asked.
    private val keeping = Mutex()

    /** The [OpenTrack.openedAt] of the track whose file the phone keeps; null when it keeps none written in this run or read back. */
    private var keptFor: Long? = null

    /** The kept file last read or written for [keptFor], so mode/reversal updates re-write metadata cleanly. */
    private var keptRead: TrackFile.Read? = null

    /** The file being read to share; a second tap while it is read opens no second share sheet. */
    private var sharing: Job? = null

    /**
     * Whether the card offers Share: the file of a track shown is kept on the phone, as it came. A
     * copy whose write failed is found out only when shared ([share] then says so).
     */
    val canShare: Boolean get() = kept != null

    /**
     * Shows the track kept on the phone from an earlier run, with its card but without moving the map,
     * unless a file was opened or the track closed in the meantime. A file opened meanwhile that shows
     * nothing leaves the kept track to show.
     */
    fun showKept() {
        val store = kept ?: return
        val askedBefore = asked
        val reading = scope.async { readKept(store) }
        keptTrack = reading
        val token = ++openToken
        activeKeptToken = token
        updateOpening()
        scope.launch {
            try {
                val track = reading.await() ?: return@launch
                if (asked == askedBefore && _state.value == null) _state.value = track
            } finally {
                if (activeKeptToken == token) activeKeptToken = 0L
                updateOpening()
            }
        }
    }

    /**
     * Reads the file at [uri] and shows its track; says why when there is none to show, and then
     * leaves what is open as it is.
     */
    fun open(uri: String) {
        job?.cancel()
        asked++
        val token = ++openToken
        activeOpenToken = token
        fitPendingToken = token
        updateOpening()
        job =
            scope.launch {
                try {
                    val message =
                        when (val file = read(uri)) {
                            is TrackFile.Read -> {
                                val parsed =
                                    withContext(parsing) {
                                        Gpx.read(file.text)?.let {
                                            it to
                                                file.text
                                                    .encodeUtf8()
                                                    .sha256()
                                                    .hex()
                                        }
                                    }
                                if (parsed == null) {
                                    NO_TRACK
                                } else {
                                    val (track, hash) = parsed
                                    opened = maxOf(opened + 1, clock.now().toEpochMilliseconds())
                                    keptTrack = null
                                    _state.value =
                                        OpenTrack(
                                            track = if (file.reversed) track.reversed() else track,
                                            title = titleOf(track, file.name),
                                            openedAt = opened,
                                            gpxHash = hash,
                                            fitOnOpen = fitPendingToken == token,
                                            mode = file.savedMode,
                                            reversed = file.reversed,
                                        )
                                    keep(file, opened)
                                    null
                                }
                            }

                            TrackFile.TooLarge -> {
                                TOO_LARGE
                            }

                            TrackFile.Unreadable -> {
                                UNREADABLE
                            }
                        }
                    // The track shown before stays: the file the user picked shows nothing new. At the
                    // start of a run, that is the kept one.
                    message?.let(_messages::trySend)
                    if (message != null && _state.value == null) keptTrack?.await()?.let { _state.value = it }
                } finally {
                    if (activeOpenToken == token) activeOpenToken = 0L
                    updateOpening()
                }
            }
    }

    /**
     * Opens an in-memory GPX [text] (e.g. a saved route from You → Routes) on the map, keeping it
     * in [kept] so rotation, restart and Share work as with an opened file.
     */
    fun openText(
        name: String?,
        text: String,
        preferName: Boolean = false,
        mode: TravelMode? = null,
    ) {
        job?.cancel()
        asked++
        val token = ++openToken
        activeOpenToken = token
        fitPendingToken = token
        updateOpening()
        job =
            scope.launch {
                try {
                    val parsed =
                        withContext(parsing) {
                            Gpx.read(text)?.let { it to text.encodeUtf8().sha256().hex() }
                        }
                    if (parsed == null) {
                        _messages.trySend(NO_TRACK)
                        return@launch
                    }
                    val (track, hash) = parsed
                    val title =
                        if (preferName) {
                            name?.trim()?.takeIf { it.isNotEmpty() } ?: titleOf(track, name)
                        } else {
                            titleOf(track, name)
                        }
                    opened = maxOf(opened + 1, clock.now().toEpochMilliseconds())
                    keptTrack = null
                    _state.value =
                        OpenTrack(
                            track,
                            title,
                            opened,
                            gpxHash = hash,
                            fitOnOpen = fitPendingToken == token,
                            mode = mode,
                        )
                    keep(TrackFile.Read(name = title, text = text, savedMode = mode), opened)
                } finally {
                    if (activeOpenToken == token) activeOpenToken = 0L
                    updateOpening()
                }
            }
    }

    /** Records the user's chosen travel [mode] on the currently open track and persists it. */
    fun setMode(mode: TravelMode) {
        val current = _state.value ?: return
        if (current.mode == mode) return
        _state.value = current.copy(mode = mode)
        updateKeptMetadata(current.openedAt, savedMode = mode, reversed = current.reversed)
    }

    /** Reverses the direction of the currently open track (keeping [OpenTrack.openedAt] and [OpenTrack.gpxHash]) and persists it. */
    fun reverse() {
        val current = _state.value ?: return
        if (current.track.lines.isEmpty()) return
        val nextReversed = !current.reversed
        _state.value = current.copy(track = current.track.reversed(), reversed = nextReversed)
        updateKeptMetadata(current.openedAt, savedMode = current.mode, reversed = nextReversed)
    }

    private fun updateKeptMetadata(
        openedAt: Long,
        savedMode: TravelMode?,
        reversed: Boolean,
    ) {
        val store = kept ?: return
        scope.launch {
            keeping.withLock {
                if (keptFor != openedAt) return@withLock
                val existing = keptRead ?: ignoringFailure { store.read() } ?: return@withLock
                val updated = existing.copy(savedMode = savedMode, reversed = reversed)
                if (ignoringFailure { store.keep(updated) } != null) keptRead = updated
            }
        }
    }

    /** Returns the kept GPX file text for [openedAt], or null if unavailable or superseded. */
    suspend fun currentKeptGpx(openedAt: Long): String? {
        val store = kept ?: return null
        return keeping.withLock {
            if (keptFor == openedAt) ignoringFailure { store.read() }?.text else null
        }
    }

    /** Stops a pending or newly opened track from fitting over a newer map link. */
    fun suppressAutoFit() {
        fitPendingToken = 0L
        _state.update { current -> if (current != null && current.fitOnOpen) current.copy(fitOnOpen = false) else current }
    }

    /** Closes the track: the map no longer draws it, and it is no longer kept on the phone. */
    fun close() {
        job?.cancel()
        asked++
        keptTrack = null
        activeOpenToken = 0L
        activeKeptToken = 0L
        fitPendingToken = 0L
        _state.update { null }
        updateOpening()
        val store = kept ?: return
        scope.launch {
            keeping.withLock {
                keptFor = null
                keptRead = null
                ignoringFailure { store.forget() }
            }
        }
    }

    /**
     * Hands the file of the track shown to [to] (the system share sheet) as it came (adding
     * `<name>` from the card's title when the GPX has none, while keeping times, extensions and
     * more than [Gpx.MAX_WAYPOINTS] waypoints) or trimmed when [trimEnds] is true, named after the
     * card's title. Read from the copy kept on the phone, after the writes asked before it; when that
     * copy is not the track shown (its write failed) or cannot be read, says so; a track closed or
     * replaced meanwhile is not shared. A call while the copy is being read does nothing; [to]
     * writes the file for the share sheet on its own, as for a route's GPX. Keeps ignoring further
     * taps for [SHARE_COOLDOWN_MS] after [to] starts the share sheet.
     */
    fun share(
        trimEnds: Boolean = false,
        to: (SharedFile) -> Unit,
    ) {
        val store = kept ?: return
        val shown = _state.value ?: return
        if (sharing?.isActive == true) return
        sharing =
            scope.launch {
                val text =
                    keeping.withLock {
                        if (keptFor == shown.openedAt) ignoringFailure { store.read() }?.text else null
                    }
                // Closed or another file opened while it was read: that one was not asked for.
                // By its opening: comparing the tracks would walk all their points.
                if (_state.value?.openedAt != shown.openedAt) return@launch
                if (text == null) {
                    _messages.trySend(NOT_SHARED)
                } else {
                    val outgoing =
                        if (trimEnds || shown.track.name == null) {
                            withContext(parsing) { trimGpxForShare(text, shown.title, trimEnds = trimEnds) }
                        } else {
                            text
                        }
                    // Closed or another file opened while it was parsed: that one was not asked for.
                    if (_state.value?.openedAt != shown.openedAt) return@launch
                    if (outgoing == null) {
                        _messages.trySend(TOO_SHORT_TO_TRIM)
                    } else {
                        to(SharedFile(gpxFileName(shown.title, fallback = "Track"), GPX_MIME_TYPE, outgoing))
                        delay(SHARE_COOLDOWN_MS)
                    }
                }
            }
    }

    /**
     * Keeps [file] on the phone as the track shown; a file that cannot be written still shows, for
     * this run. Not part of the opening's job: a newer file cancels that, and must not take the write
     * of the one shown with it. The lock keeps writes and deletes in the order asked.
     */
    private fun keep(
        file: TrackFile.Read,
        openedAt: Long,
    ) {
        val store = kept ?: return
        scope.launch {
            keeping.withLock {
                // Whatever the phone held before is gone or half replaced once a write is tried.
                keptFor = null
                keptRead = null
                if (ignoringFailure { store.keep(file) } != null) {
                    keptFor = openedAt
                    keptRead = file
                }
            }
        }
    }

    private suspend fun readKept(store: KeptTrackStore): OpenTrack? {
        val file =
            keeping.withLock {
                ignoringFailure { store.read() }?.also {
                    if (keptFor == null) {
                        keptFor = OpenTrack.KEPT
                        keptRead = it
                    }
                }
            } ?: return null
        val parsed =
            withContext(parsing) {
                Gpx.read(file.text)?.let {
                    it to
                        file.text
                            .encodeUtf8()
                            .sha256()
                            .hex()
                }
            } ?: return null
        val (track, hash) = parsed
        val shownTrack = if (file.reversed) track.reversed() else track
        return OpenTrack(
            track = shownTrack,
            title = titleOf(shownTrack, file.name),
            openedAt = OpenTrack.KEPT,
            gpxHash = hash,
            mode = file.savedMode,
            reversed = file.reversed,
        )
    }

    /** [block]'s answer, or null when it failed: the phone's storage must never crash the app. */
    private suspend fun <T> ignoringFailure(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private suspend fun read(uri: String): TrackFile =
        try {
            reader.read(uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A file from another app must never crash the app.
            TrackFile.Unreadable
        }

    companion object {
        /** About 100,000 points of a recorded track: a day's ride at one point a second. */
        const val MAX_BYTES = 10L * 1024 * 1024

        const val NO_TRACK = "This file has no track or waypoint Pubky Maps can show."
        const val TOO_LARGE = "This file is too large to open (over 10 MB)."
        const val UNREADABLE = "This file could not be read."
        const val NOT_SHARED = "This track could not be shared: the phone could not keep its file."
        const val TOO_SHORT_TO_TRIM = "Too short to cut 200 m from both ends."

        /** The track's own name, else the file's name without its `.gpx`, else "Track", or "Waypoints" for a file of only those. */
        internal fun titleOf(
            track: Track,
            fileName: String?,
        ): String =
            track.name
                ?: fileName
                    ?.trim()
                    ?.let { if (it.endsWith(".gpx", ignoreCase = true)) it.dropLast(4) else it }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                ?: if (track.lines.isEmpty()) "Waypoints" else "Track"
    }
}

/** What the app needs for tracks: the opened track and saved routes on this phone. */
class AppTracks(
    val files: TrackFiles,
    val saved: SavedRoutesController? = null,
)
