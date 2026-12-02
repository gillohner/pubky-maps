package to.pubky.maps.android.tracks

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import to.pubky.maps.tracks.TrackFile
import to.pubky.maps.tracks.TrackFiles
import to.pubky.maps.tracks.TrackReader
import java.io.ByteArrayOutputStream

/**
 * Reads a GPX file another app handed over through [resolver], off the main thread: its name and
 * size from the provider, then at most [TrackFiles.MAX_BYTES] of it as UTF-8 (GPX files are, nearly
 * always). A file the provider says is larger is not opened; one that turns out larger is not kept.
 */
class AndroidTrackReader(
    private val resolver: ContentResolver,
    private val maxBytes: Long = TrackFiles.MAX_BYTES,
) : TrackReader {
    override suspend fun read(uri: String): TrackFile =
        withContext(Dispatchers.IO) {
            val file = Uri.parse(uri)
            val (name, size) = nameAndSize(file)
            if (size != null && size > maxBytes) return@withContext TrackFile.TooLarge
            val stream = resolver.openInputStream(file) ?: return@withContext TrackFile.Unreadable
            val bytes =
                stream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(BUFFER_BYTES)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) return@withContext TrackFile.TooLarge
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
            TrackFile.Read(name = name, text = bytes.decodeToString())
        }

    /**
     * The file's display name and size as its provider knows them; nulls where it says nothing or
     * cannot be asked (the file is read anyway).
     */
    private fun nameAndSize(file: Uri): Pair<String?, Long?> =
        try {
            queryNameAndSize(file)
        } catch (e: Exception) {
            null to null
        }

    private fun queryNameAndSize(file: Uri): Pair<String?, Long?> =
        resolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val nameAt = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeAt = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameAt >= 0 && !cursor.isNull(nameAt)) cursor.getString(nameAt) else null
            val size = if (sizeAt >= 0 && !cursor.isNull(sizeAt)) cursor.getLong(sizeAt) else null
            name to size
        } ?: (null to null)

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}
