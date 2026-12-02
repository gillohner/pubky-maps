package to.pubky.maps.tracks

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** Changes with every track opened: the map fits each one once, also the same file opened again. */
    val openedAt: Int,
)

/**
 * Opens the GPX files other apps hand to Pubky Maps, one at a time: the track shows on the map until
 * the user closes it or opens another. A newer file replaces one still being read. Lives as long as
 * the app process, so the track survives the activity being recreated; it is not kept on the phone.
 */
class TrackFiles(
    private val reader: TrackReader,
    private val scope: CoroutineScope,
    private val parsing: CoroutineDispatcher = Dispatchers.Default,
) {
    private val _state = MutableStateFlow<OpenTrack?>(null)

    /** The track shown, or null. */
    val state: StateFlow<OpenTrack?> = _state.asStateFlow()

    // Buffered, so a note sent before the map screen collects (it was behind Settings) still shows.
    private val _messages = Channel<String>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** One-off notes for the user ("no track in this file"); for one collector, the map screen. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var job: Job? = null
    private var opened = 0

    /**
     * Reads the file at [uri] and shows its track, calling [onShown] first; says why when there is
     * none to show, and then leaves what is open as it is.
     */
    fun open(
        uri: String,
        onShown: () -> Unit = {},
    ) {
        job?.cancel()
        job =
            scope.launch {
                val message =
                    when (val file = read(uri)) {
                        is TrackFile.Read -> {
                            val track = withContext(parsing) { Gpx.read(file.text) }
                            if (track == null) {
                                NO_TRACK
                            } else {
                                opened++
                                onShown()
                                _state.value = OpenTrack(track, titleOf(track, file.name), opened)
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
                // The track shown before stays: the file the user picked shows nothing new.
                message?.let(_messages::trySend)
            }
    }

    /** Closes the track: the map no longer draws it. */
    fun close() {
        job?.cancel()
        _state.update { null }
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
