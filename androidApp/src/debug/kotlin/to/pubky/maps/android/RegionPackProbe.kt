package to.pubky.maps.android

import android.content.Context
import android.util.Log
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import to.pubky.maps.offline.LocalMapFile
import to.pubky.maps.offline.LocalMapFiles
import to.pubky.maps.offline.inflateZlibOrGzip
import to.pubky.maps.offline.regions.PmtilesArchive
import to.pubky.maps.offline.regions.PmtilesFormatException
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Debug builds only: the region-pack emulator test (scripts/ci/emulator-region-pack.sh) puts a
 * region pack and a map style's files into `files/region-probe/` with `run-as` and sets the map
 * style lists to an address under [REGION_PROBE_ORIGIN]. Requests to that address are answered
 * from the folder and never leave the phone:
 *
 * - `tiles/<pack>/<z>/<x>/<y>`: the tile from `<pack>.pmtiles`, read by [PmtilesArchive]; a tile
 *   the pack does not hold is empty.
 * - any other path (`style/…json`, `glyphs/<font>/<range>.pbf`, `sprites/…`): the file of that name.
 *
 * No folder, no requests: nothing asks for that address unless the test set it.
 */
internal fun regionPackProbe(context: Context): LocalMapFiles? = RegionPackProbe { File(context.filesDir, "region-probe") }

internal const val REGION_PROBE_ORIGIN = "https://region-probe.invalid/"
private const val TAG = "PubkyMapsRegionProbe"

internal class RegionPackProbe(
    directory: () -> File,
) : LocalMapFiles {
    /** Found on the first read, off the main thread. */
    private val directory by lazy(directory)
    private val packs = ConcurrentHashMap<String, PmtilesArchive>()

    override fun holds(url: String): Boolean = url.startsWith(REGION_PROBE_ORIGIN)

    override suspend fun read(url: String): LocalMapFile {
        val path = url.removePrefix(REGION_PROBE_ORIGIN).substringBefore('?')
        if (!safePath.matches(path) || ".." in path) return LocalMapFile.Missing
        return try {
            tilePath.matchEntire(path)?.destructured?.let { (pack, z, x, y) -> tile(pack, z.toInt(), x.toInt(), y.toInt()) }
                ?: File(directory, path).takeIf { it.isFile }?.let { LocalMapFile.Bytes(it.readBytes()) }
                ?: LocalMapFile.Missing
        } catch (e: IOException) {
            Log.w(TAG, "could not read $path", e)
            LocalMapFile.Missing
        } catch (e: PmtilesFormatException) {
            Log.w(TAG, "could not read $path", e)
            LocalMapFile.Missing
        }
    }

    private fun tile(
        pack: String,
        z: Int,
        x: Int,
        y: Int,
    ): LocalMapFile {
        // Opened once: the first tiles of a start are asked for at the same time.
        val archive =
            packs.computeIfAbsent(pack) {
                PmtilesArchive.open(FileSystem.SYSTEM, File(directory, "$pack.pmtiles").toOkioPath(), ::inflateZlibOrGzip)
            }
        val bytes = archive.tile(z, x, y)
        // The test counts these lines: the tiles on screen came from the pack, through this reader.
        Log.i(TAG, "tile $pack/$z/$x/$y: ${bytes?.size ?: "not in the pack"}")
        return bytes?.let { LocalMapFile.Bytes(it) } ?: LocalMapFile.Empty
    }

    private companion object {
        val safePath = Regex("[A-Za-z0-9._@/-]+")
        val tilePath = Regex("tiles/([A-Za-z0-9._-]+)/(\\d{1,2})/(\\d{1,9})/(\\d{1,9})")
    }
}
