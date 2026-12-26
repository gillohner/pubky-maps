package to.pubky.maps.routes

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.TrackFiles

/** Persistence for routes and GPX tracks kept on the phone. */
interface SavedRoutesStore {
    /** Reads the saved routes in newest-first order. */
    suspend fun list(): List<SavedRoute>

    /** Reads the GPX text of the route with [id], or null if missing/unreadable. */
    suspend fun readGpx(id: String): String?

    /** Persists [route] and its [gpxText]. */
    suspend fun save(
        route: SavedRoute,
        gpxText: String,
    )

    /** Renames the route with [id] to [name]. */
    suspend fun rename(
        id: String,
        name: String,
    )

    /** Deletes the route with [id] and its GPX file. */
    suspend fun delete(id: String)
}

/**
 * Keeps saved routes inside [directory] (`index.json` + `<id>.gpx` per route). All disk operations
 * run on [io] and serialize through a [Mutex], using write-beside-and-atomic-move so a killed
 * process never leaves half-written files.
 */
class FileSavedRoutesStore(
    private val fileSystem: FileSystem,
    private val directory: () -> Path,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SavedRoutesStore {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun list(): List<SavedRoute> =
        withContext(io) {
            mutex.withLock {
                readIndexLocked().map { it.toSavedRoute() }.sortedByDescending { it.savedAt }
            }
        }

    override suspend fun readGpx(id: String): String? =
        withContext(io) {
            if (!isSafeId(id)) return@withContext null
            mutex.withLock {
                val file = directory() / "$id.gpx"
                val size = fileSystem.metadataOrNull(file)?.size ?: return@withContext null
                if (size > MAX_GPX_BYTES) return@withContext null
                fileSystem.source(file).buffer().use { it.readUtf8() }
            }
        }

    override suspend fun save(
        route: SavedRoute,
        gpxText: String,
    ): Unit =
        withContext(io) {
            require(isSafeId(route.id)) { "Invalid saved route id" }
            mutex.withLock {
                val dir = directory()
                // Read and validate the index (and size of the next index) before touching <id>.gpx on disk.
                val current = readIndexLocked()
                val hadGpx = current.any { it.id == route.id } || fileSystem.exists(dir / "${route.id}.gpx")
                val next = (listOf(route.toRecord()) + current.filterNot { it.id == route.id }).sortedByDescending { it.savedAt }
                val encodedIndex = encodeIndexLocked(next)
                fileSystem.createDirectories(dir)
                val gpxFile = dir / "${route.id}.gpx"
                // Write the GPX file before updating index.json so the index never points to a missing file.
                writeAtomic(gpxFile, gpxText)
                try {
                    writeAtomic(dir / INDEX_NAME, encodedIndex)
                } catch (t: Throwable) {
                    if (!hadGpx) runCatching { fileSystem.delete(gpxFile, mustExist = false) }
                    throw t
                }
            }
        }

    override suspend fun rename(
        id: String,
        name: String,
    ): Unit =
        withContext(io) {
            if (!isSafeId(id)) return@withContext
            mutex.withLock {
                val dir = directory()
                val current = readIndexLocked()
                if (current.none { it.id == id }) return@withContext
                val next = current.map { if (it.id == id) it.copy(name = name) else it }
                writeIndexLocked(dir, next)
            }
        }

    override suspend fun delete(id: String): Unit =
        withContext(io) {
            if (!isSafeId(id)) return@withContext
            mutex.withLock {
                val dir = directory()
                val current = readIndexLocked()
                val next = current.filterNot { it.id == id }
                if (next.size != current.size) {
                    fileSystem.createDirectories(dir)
                    writeIndexLocked(dir, next)
                }
                fileSystem.delete(dir / "$id.gpx", mustExist = false)
                fileSystem.delete(dir / "$id.gpx.new", mustExist = false)
            }
        }

    private fun readIndexLocked(): List<SavedRouteRecord> {
        val indexFile = directory() / INDEX_NAME
        val size = fileSystem.metadataOrNull(indexFile)?.size ?: return emptyList()
        check(size <= MAX_INDEX_BYTES) { "Saved routes index exceeds $MAX_INDEX_BYTES bytes" }
        val text = fileSystem.source(indexFile).buffer().use { it.readUtf8() }
        return json.decodeFromString<SavedRouteIndex>(text).routes
    }

    private fun encodeIndexLocked(routes: List<SavedRouteRecord>): String {
        val text = json.encodeToString(SavedRouteIndex(version = 1, routes = routes))
        check(text.encodeUtf8().size <= MAX_INDEX_BYTES) {
            "Saved routes index exceeds $MAX_INDEX_BYTES bytes"
        }
        return text
    }

    private fun writeIndexLocked(
        dir: Path,
        routes: List<SavedRouteRecord>,
    ) {
        writeAtomic(dir / INDEX_NAME, encodeIndexLocked(routes))
    }

    private fun writeAtomic(
        target: Path,
        content: String,
    ) {
        val side = target.parent!! / "${target.name}.new"
        try {
            fileSystem.sink(side).buffer().use { it.writeUtf8(content) }
            fileSystem.atomicMove(side, target)
        } catch (t: Throwable) {
            runCatching { fileSystem.delete(side, mustExist = false) }
            throw t
        }
    }

    @Serializable
    private data class SavedRouteIndex(
        val version: Int = 1,
        val routes: List<SavedRouteRecord> = emptyList(),
    )

    @Serializable
    private data class SavedPoint(
        val lat: Double,
        val lon: Double,
    )

    @Serializable
    private data class SavedRouteRecord(
        val id: String,
        val name: String,
        val kind: String,
        val mode: String? = null,
        val meters: Double,
        val seconds: Double? = null,
        val climbUpMeters: Double? = null,
        val climbDownMeters: Double? = null,
        val waypointsCount: Int = 0,
        val previewLines: List<List<SavedPoint>> = emptyList(),
        val previewWaypoints: List<SavedPoint> = emptyList(),
        val savedAt: Long = 0L,
        val gpxHash: String? = null,
        val routeSignature: String? = null,
    ) {
        fun toSavedRoute(): SavedRoute =
            SavedRoute(
                id = id,
                name = name,
                kind = if (kind == SavedRouteKind.Planned.name) SavedRouteKind.Planned else SavedRouteKind.Track,
                mode = mode?.let { m -> TravelMode.entries.firstOrNull { it.name == m } },
                meters = meters,
                seconds = seconds,
                climbUpMeters = climbUpMeters,
                climbDownMeters = climbDownMeters,
                waypointsCount = waypointsCount,
                previewLines = previewLines.map { line -> line.map { GeoPoint(it.lat, it.lon) } },
                previewWaypoints = previewWaypoints.map { GeoPoint(it.lat, it.lon) },
                savedAt = savedAt,
                gpxHash = gpxHash,
                routeSignature = routeSignature,
            )
    }

    private fun SavedRoute.toRecord(): SavedRouteRecord =
        SavedRouteRecord(
            id = id,
            name = name,
            kind = kind.name,
            mode = mode?.name,
            meters = meters,
            seconds = seconds,
            climbUpMeters = climbUpMeters,
            climbDownMeters = climbDownMeters,
            waypointsCount = waypointsCount,
            previewLines = previewLines.map { line -> line.map { SavedPoint(it.lat, it.lon) } },
            previewWaypoints = previewWaypoints.map { SavedPoint(it.lat, it.lon) },
            savedAt = savedAt,
            gpxHash = gpxHash,
            routeSignature = routeSignature,
        )

    private companion object {
        const val INDEX_NAME = "index.json"
        const val MAX_INDEX_BYTES = 4L * 1024 * 1024
        const val MAX_GPX_BYTES = 3L * TrackFiles.MAX_BYTES + 4096L

        fun isSafeId(id: String): Boolean =
            id.length in 1..80 && id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }
    }
}
