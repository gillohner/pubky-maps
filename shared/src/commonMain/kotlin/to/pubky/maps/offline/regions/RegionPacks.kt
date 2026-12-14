package to.pubky.maps.offline.regions

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.IOException
import okio.Path
import to.pubky.maps.offline.AreaBounds

/** One file of a region on the phone or on its way there. [kind] is a [RegionFileKind.key]. */
@Serializable
data class PackFile(
    val kind: String,
    /** The file's name on the phone and on a mirror. */
    val name: String,
    /** Where the manifest says the file is. */
    val url: String,
    val size: Long,
    val sha256: String,
)

/**
 * A region as the phone keeps it: what a download fetches and, once it is done, what is on the
 * phone. It carries everything the list and the map need, so a region stays usable when a later
 * manifest no longer names it.
 */
@Serializable
data class RegionPack(
    val id: String,
    val name: String,
    /** The names of the regions it is a part of, the nearest first. */
    val ancestors: List<String> = emptyList(),
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
    val files: List<PackFile>,
    /** When the manifest that named these files was written (epoch milliseconds). */
    val built: Long,
    /** The time of the OpenStreetMap data in the files (epoch milliseconds); null when the manifest named none. */
    val mapData: Long? = null,
    /** The tile schema of the map's tiles (`openmaptiles@3.16.0`, `shortbread@1.1`). */
    val schema: String? = null,
    /** The files are in the app's folder on the phone's removable storage, not in its internal one. */
    val external: Boolean = false,
) {
    val bytes: Long get() = files.sumOf { it.size }
    val bounds: AreaBounds get() = AreaBounds(west, south, east, north)

    fun file(kind: RegionFileKind): PackFile? = files.firstOrNull { it.kind == kind.key }
}

/** A download the phone keeps across restarts. */
@Serializable
internal data class StoredDownload(
    val pack: RegionPack,
    val paused: Boolean = false,
    /** The user chose to download on mobile data too ("Download now"). */
    val anyNetwork: Boolean = false,
    /** An update the app began by itself: it only ever runs on a network without a data cap. */
    val auto: Boolean = false,
    /** Why the download gave up, in words for the user; null while it has not. */
    val failed: String? = null,
    /** The names of the files already checked and moved into place. */
    val done: List<String> = emptyList(),
    /** An update's bytes the phone held already when it was queued: they are not part of what it fetches. */
    val kept: Long = 0,
)

@Serializable
internal data class StoredRegions(
    val version: Int = 1,
    /** The map of the whole world at the low zooms, drawn around the regions. */
    val world: RegionPack? = null,
    val installed: List<RegionPack> = emptyList(),
    val downloads: List<StoredDownload> = emptyList(),
)

/** The id of the world pack's download and pack. No region has it: Geofabrik's ids hold no `~`. */
const val WORLD_ID = "~world"

/** The pack a download of [region] fetches, as [tree]'s manifest names it. */
fun RegionTree.packOf(
    region: ManifestRegion,
    external: Boolean,
): RegionPack =
    RegionPack(
        id = region.id,
        name = region.name,
        ancestors = ancestors(region.id),
        west = region.bounds.west,
        south = region.bounds.south,
        east = region.bounds.east,
        north = region.bounds.north,
        files = region.files.packFiles(RegionFileKind.entries),
        built = manifest.built.toEpochMilliseconds(),
        mapData = (region.mapData ?: manifest.mapData)?.toEpochMilliseconds(),
        schema = manifest.schema,
        external = external,
    )

/**
 * The world pack of [tree]'s manifest, or null when it names none. Only the map: the world's land
 * cover is nearly as large (28 MB beside 34 MB) and only tints the far zooms. Its schema is the
 * world's own, which may differ from the regions'.
 */
fun RegionTree.worldPack(): RegionPack? {
    val world = manifest.world ?: return null
    return RegionPack(
        id = WORLD_ID,
        name = "World",
        west = -180.0,
        south = -90.0,
        east = 180.0,
        north = 90.0,
        files = world.files.packFiles(listOf(RegionFileKind.Tiles)),
        built = manifest.built.toEpochMilliseconds(),
        mapData = world.mapData?.toEpochMilliseconds(),
        schema = world.schema,
    )
}

private fun Map<RegionFileKind, RegionFile>.packFiles(kinds: List<RegionFileKind>): List<PackFile> =
    kinds.mapNotNull { kind -> this[kind]?.let { PackFile(kind.key, it.name, it.url, it.size, it.sha256) } }

/**
 * The files of [newer] that [installed] does not hold yet: a file changed when its SHA-256 did, and
 * a kind the pipeline added since is new.
 */
fun changedFiles(
    installed: RegionPack,
    newer: RegionPack,
): List<PackFile> = newer.files.filter { file -> installed.files.none { it.kind == file.kind && it.sha256 == file.sha256 } }

/** Reads and writes the phone's regions and downloads as one small JSON file, replaced atomically. */
internal class RegionsFile(
    private val fileSystem: FileSystem,
    private val file: Path,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    /** What was kept; nothing when there is no file yet or it cannot be read. */
    fun read(): StoredRegions =
        try {
            if (fileSystem.exists(file)) json.decodeFromString(fileSystem.read(file) { readUtf8() }) else StoredRegions()
        } catch (_: IOException) {
            StoredRegions()
        } catch (_: SerializationException) {
            StoredRegions()
        } catch (_: IllegalArgumentException) {
            StoredRegions()
        }

    /** False when the phone could not store it (a full disk). */
    fun write(stored: StoredRegions): Boolean =
        try {
            val folder = file.parent ?: throw IOException("$file has no folder")
            fileSystem.createDirectories(folder)
            val temporary = folder.resolve(file.name + ".new")
            fileSystem.write(temporary) { writeUtf8(json.encodeToString(StoredRegions.serializer(), stored)) }
            fileSystem.atomicMove(temporary, file)
            true
        } catch (_: IOException) {
            false
        }
}
