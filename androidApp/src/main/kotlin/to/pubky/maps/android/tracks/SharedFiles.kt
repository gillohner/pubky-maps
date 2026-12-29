package to.pubky.maps.android.tracks

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import to.pubky.maps.tracks.SharedFile
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import kotlin.time.Duration.Companion.days

/** Lends other apps the files the app shares (a route's GPX): the cache's shared/ folder (res/xml/shared_files.xml). */
class SharedFileProvider : FileProvider()

/** The folder of the cache that [SharedFileProvider] lends. */
private const val SHARED_DIR = "shared"

/** The authority of [SharedFileProvider] (AndroidManifest.xml). */
fun sharedFilesAuthority(context: Context): String = "${context.packageName}.files"

/** A shared file older than this was taken long ago: the app that took it read it as it came. */
private val KEPT_FOR = 1.days

private val shareTokenRandom = SecureRandom()

private fun nextShareFolder(): String {
    val bytes = ByteArray(16)
    shareTokenRandom.nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
}

/**
 * Shares [file] through the system share sheet: written off the main thread into the cache's
 * shared/ folder (files shared over a day ago are deleted), then handed as a `content://` uri that
 * the app picked may read. A file that cannot be written says so; a phone with nothing to share to
 * does nothing, as [to.pubky.maps.android.links.shareText].
 */
suspend fun Context.shareFile(file: SharedFile) {
    // The provider's uri too: it reads the folders' canonical paths from the disk.
    val uri =
        withContext(Dispatchers.IO) {
            writeSharedFile(File(cacheDir, SHARED_DIR), file, System.currentTimeMillis())?.let { written ->
                FileProvider.getUriForFile(this@shareFile, sharedFilesAuthority(this@shareFile), written)
            }
        }
    if (uri == null) {
        Toast.makeText(this, "The file could not be written to share it. Is the phone's storage full?", Toast.LENGTH_LONG).show()
        return
    }
    val send =
        Intent(Intent.ACTION_SEND)
            .setType(file.mimeType)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The chooser hands the clip's read grant on to the app picked.
            .apply { clipData = ClipData.newRawUri(file.name, uri) }
    val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        startActivity(chooser)
    } catch (e: ActivityNotFoundException) {
        // Nothing can take a shared file.
    }
}

/**
 * Writes [file] under its own random subfolder of [dir] and returns it, after deleting files or
 * subfolders there older than [KEPT_FOR] at [nowMillis]; null when it cannot be written (no space
 * left, no cache).
 */
internal fun writeSharedFile(
    dir: File,
    file: SharedFile,
    nowMillis: Long,
): File? =
    try {
        dir.listFiles()?.filter { nowMillis - it.lastModified() > KEPT_FOR.inWholeMilliseconds }?.forEach { it.deleteRecursively() }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("No folder $dir")
        val shareDir = File(dir, nextShareFolder())
        if (!shareDir.mkdirs()) throw IOException("No folder $shareDir")
        val safeName = File(file.name).name.ifEmpty { "shared" }
        File(shareDir, safeName).also { it.writeText(file.text) }
    } catch (e: IOException) {
        null
    }
