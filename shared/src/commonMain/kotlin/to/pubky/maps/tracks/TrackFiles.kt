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
import kotlin.time.Clock

/** What reading a file another app handed over gave. */
sealed interface TrackFile {
    /** The file's [text], and its [name] as the other app gave it ("Uetliberg.gpx"), when it gave one. */
    data class Read(
        val name: String?,
        val text: String,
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

    // Buffered, so a note sent before the map screen collects (it was behind Settings) still shows.
    private val _messages = Channel<String>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** One-off notes for the user ("no track in this file"); for one collector, the map screen. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var job: Job? = null

    /** The last opening's [OpenTrack.openedAt]: the clock's milliseconds then, or one more than the one before. */
    private var opened = OpenTrack.KEPT

    /** Files opened and tracks closed so far: a kept track read after one of them does not cover it. */
    private var asked = 0

    /** The kept track [showKept] is reading, while a file being opened may still fall back to it. */
    private var keptTrack: Deferred<OpenTrack?>? = null

    // Keeps the writes and deletes of the kept file in the order they were asked.
    private val keeping = Mutex()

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
        scope.launch {
            val track = reading.await() ?: return@launch
            if (asked == askedBefore && _state.value == null) _state.value = track
        }
    }

    /**
     * Reads the file at [uri] and shows its track, calling [onShown] first; says why when there is
     * none to show, and then leaves what is open as it is.
     */
    fun open(
        uri: String,
        onShown: () -> Unit = {},
    ) {
        job?.cancel()
        asked++
        job =
            scope.launch {
                val message =
                    when (val file = read(uri)) {
                        is TrackFile.Read -> {
                            val track = withContext(parsing) { Gpx.read(file.text) }
                            if (track == null) {
                                NO_TRACK
                            } else {
                                opened = maxOf(opened + 1, clock.now().toEpochMilliseconds())
                                onShown()
                                keptTrack = null
                                _state.value = OpenTrack(track, titleOf(track, file.name), opened)
                                keep(file)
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
            }
    }

    /** Closes the track: the map no longer draws it, and it is no longer kept on the phone. */
    fun close() {
        job?.cancel()
        asked++
        keptTrack = null
        _state.update { null }
        val store = kept ?: return
        scope.launch { keeping.withLock { ignoringFailure { store.forget() } } }
    }

    /**
     * Keeps [file] on the phone as the track shown; a file that cannot be written still shows, for
     * this run. Not part of the opening's job: a newer file cancels that, and must not take the write
     * of the one shown with it. The lock keeps writes and deletes in the order asked.
     */
    private fun keep(file: TrackFile.Read) {
        val store = kept ?: return
        scope.launch { keeping.withLock { ignoringFailure { store.keep(file) } } }
    }

    private suspend fun readKept(store: KeptTrackStore): OpenTrack? {
        val file = keeping.withLock { ignoringFailure { store.read() } } ?: return null
        val track = withContext(parsing) { Gpx.read(file.text) } ?: return null
        return OpenTrack(track, titleOf(track, file.name), OpenTrack.KEPT)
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

/** What the app needs for tracks: the opened track, and the files other apps sent (their uris), each to be opened once. */
class AppTracks(
    val files: TrackFiles,
    val incoming: Flow<String>,
)
