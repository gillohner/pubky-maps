package to.pubky.maps.tracks

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use
import to.pubky.maps.routing.TravelMode

/** Keeps the file of the track shown on the phone, so the track shows again after the app was closed. */
interface KeptTrackStore {
    /** The file kept, or null when there is none (or it cannot be read). */
    suspend fun read(): TrackFile.Read?

    /** Keeps [file] in place of the one kept before. */
    suspend fun keep(file: TrackFile.Read)

    /** Deletes the file kept. */
    suspend fun forget()
}

/**
 * The track shown, kept as one file at [path] (asked for on [io], since finding the app's folder can
 * touch the disk): a first line with the name the other app gave the file (empty when it gave none),
 * then the file's GPX as it came. Written beside it and moved over it, so a write cut short (the app
 * killed) leaves the one before.
 */
class KeptTrackFile(
    private val fileSystem: FileSystem,
    private val path: () -> Path,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : KeptTrackStore {
    override suspend fun read(): TrackFile.Read? =
        withContext(io) {
            val file = path()
            val size = fileSystem.metadataOrNull(file)?.size ?: return@withContext null
            // Not a file this store wrote: it keeps only what TrackFiles.MAX_BYTES lets in, which
            // grows at most threefold as UTF-8 (a byte that is not UTF-8 is read as U+FFFD).
            if (size > 3 * TrackFiles.MAX_BYTES + MAX_NAME_BYTES) return@withContext null
            fileSystem.source(file).buffer().use { source ->
                val header = source.readUtf8Line() ?: return@use null
                val (name, savedMode, reversed) = parseHeader(header)
                TrackFile.Read(name = name, text = source.readUtf8(), savedMode = savedMode, reversed = reversed)
            }
        }

    override suspend fun keep(file: TrackFile.Read) {
        withContext(io) {
            val target = path()
            val side = target.parent!! / "${target.name}.new"
            fileSystem.sink(side).buffer().use { sink ->
                sink.writeUtf8(encodeHeader(file)).writeUtf8("\n").writeUtf8(file.text)
            }
            fileSystem.atomicMove(side, target)
        }
    }

    override suspend fun forget() {
        withContext(io) {
            val target = path()
            fileSystem.delete(target, mustExist = false)
            fileSystem.delete(target.parent!! / "${target.name}.new", mustExist = false)
        }
    }

    private companion object {
        /** Room for the name's line; a name is cut to [MAX_NAME_CHARS]. */
        const val MAX_NAME_BYTES = 4L * 1024

        const val MAX_NAME_CHARS = 255
        const val META_SEPARATOR = '\u0000'

        /** The file's name on one line: line breaks (a name could hold one) become spaces. */
        fun oneLine(name: String?): String =
            name
                .orEmpty()
                .map { if (it == '\n' || it == '\r' || it == META_SEPARATOR) ' ' else it }
                .joinToString("")
                .take(MAX_NAME_CHARS)

        fun encodeHeader(file: TrackFile.Read): String {
            val base = oneLine(file.name)
            if (file.savedMode == null && !file.reversed) return base
            val modePart = file.savedMode?.name.orEmpty()
            val revPart = if (file.reversed) "1" else "0"
            return "$base$META_SEPARATOR$modePart,$revPart"
        }

        fun parseHeader(header: String): Triple<String?, TravelMode?, Boolean> {
            val sep = header.indexOf(META_SEPARATOR)
            if (sep < 0) return Triple(header.takeIf { it.isNotEmpty() }, null, false)
            val name = header.substring(0, sep).takeIf { it.isNotEmpty() }
            val meta = header.substring(sep + 1)
            val comma = meta.indexOf(',')
            val modeStr = if (comma >= 0) meta.substring(0, comma) else meta
            val revStr = if (comma >= 0) meta.substring(comma + 1) else ""
            val mode = TravelMode.entries.firstOrNull { it.name == modeStr }
            val reversed = revStr == "1"
            return Triple(name, mode, reversed)
        }
    }
}
