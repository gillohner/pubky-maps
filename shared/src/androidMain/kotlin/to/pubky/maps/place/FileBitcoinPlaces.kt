package to.pubky.maps.place

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Bitcoin layer's places in one file (in the no-backup folder: BTC Map serves them again), read
 * and written off the main thread. A write goes to a file beside it first, so a copy is whole or old.
 */
class FileBitcoinPlaces(
    private val file: File,
) : BitcoinPlacesFile {
    override suspend fun read(): String? = withContext(Dispatchers.IO) { file.takeIf { it.isFile }?.readText() }

    override suspend fun write(text: String) =
        withContext(Dispatchers.IO) {
            val partial = File(file.parentFile, "${file.name}.partial")
            partial.writeText(text)
            if (!partial.renameTo(file)) {
                partial.delete()
                error("Could not keep ${file.name}")
            }
        }
}
