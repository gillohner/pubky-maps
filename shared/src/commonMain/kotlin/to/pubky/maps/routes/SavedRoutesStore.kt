package to.pubky.maps.routes

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use
import okio.utf8Size
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.TrackFiles
import to.pubky.maps.tracks.canTrimGpxEnds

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

    /**
     * Keeps the original GPX [gpxText] of [account]'s private homeserver route [routeId] on this phone,
     * with what the list shows of it ([original]); throws when it cannot be kept.
     */
    suspend fun saveOriginal(
        account: String,
        routeId: String,
        original: OriginalGpx,
        gpxText: String,
    ): Unit = throw UnsupportedOperationException("This store keeps no original GPX files")

    /** What the list shows of the original GPX of [account]'s route [routeId], or null when this phone has none. */
    suspend fun readOriginal(
        account: String,
        routeId: String,
    ): OriginalGpx? = null

    /** The original GPX text of [account]'s route [routeId] (the one set aside by a delete when [removed]). */
    suspend fun readOriginalGpx(
        account: String,
        routeId: String,
        removed: Boolean = false,
    ): String? = null

    /**
     * Sets the original of [account]'s deleted route [routeId] aside, so that Undo can give it back;
     * false when this phone keeps none, and throws when it cannot be set aside.
     */
    suspend fun removeOriginal(
        account: String,
        routeId: String,
    ): Boolean = false

    /** Gives the original set aside for [removedId] to the route [routeId] that Undo queued; throws when it is gone. */
    suspend fun restoreOriginal(
        account: String,
        removedId: String,
        routeId: String,
    ): Unit = throw UnsupportedOperationException("This store keeps no original GPX files")

    /** Deletes the original of [account]'s route [routeId], kept or set aside. */
    suspend fun deleteOriginal(
        account: String,
        routeId: String,
    ) {}

    /**
     * Deletes the originals of every account but [account] (all of them when null) and those set aside
     * by deletes, whose Undo is over.
     */
    suspend fun keepOriginalsOnlyOf(account: String?) {}
}

/**
 * Keeps saved routes inside [directory] (`index.json` + `<id>.gpx` per route, plus
 * `originals/<account>/<route id>.gpx` and `.json` for the original GPX files of private homeserver
 * routes, with `removed/` beside them for those of deleted routes while Undo lasts).
 * All disk operations run on [io] and serialize through a [Mutex], using
 * write-beside-and-atomic-move so a killed process never leaves half-written files.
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
                val dir = directory()
                val records = readIndexLocked()
                var backfilled = false
                val updatedRecords =
                    records.map { rec ->
                        val base = rec.toSavedRouteOrNull()
                        if (base != null && rec.canTrimEnds == null) {
                            val raw = readGpxUnlocked(dir, rec.id)
                            val computed =
                                if (raw != null) {
                                    Gpx.read(raw)?.canTrimEnds ?: false
                                } else {
                                    canTrimGpxEnds(base.previewLines)
                                }
                            backfilled = true
                            rec.copy(canTrimEnds = computed)
                        } else {
                            rec
                        }
                    }
                if (backfilled) {
                    val validUpdated = updatedRecords.filter { it.toSavedRouteOrNull() != null }
                    runCatching { writeIndexLocked(dir, validUpdated) }
                }
                updatedRecords.mapNotNull { it.toSavedRouteOrNull() }.sortedByDescending { it.savedAt }
            }
        }

    override suspend fun readGpx(id: String): String? =
        withContext(io) {
            if (!isSafeId(id)) return@withContext null
            mutex.withLock {
                readGpxUnlocked(directory(), id)
            }
        }

    private fun readGpxUnlocked(
        dir: Path,
        id: String,
    ): String? {
        if (!isSafeId(id)) return null
        val file = dir / "$id.gpx"
        val size = fileSystem.metadataOrNull(file)?.size ?: return null
        if (size > MAX_GPX_BYTES) return null
        return fileSystem.source(file).buffer().use { it.readUtf8() }
    }

    override suspend fun save(
        route: SavedRoute,
        gpxText: String,
    ): Unit =
        withContext(io) {
            require(isSafeId(route.id)) { "Invalid saved route id" }
            require(route.name.isNotBlank()) { "Saved route name is blank" }
            require(route.meters.isFinite() && route.meters >= 0.0) { "Invalid saved route distance" }
            require(route.seconds == null || (route.seconds.isFinite() && route.seconds >= 0.0)) {
                "Invalid saved route duration"
            }
            require(route.climbUpMeters == null || (route.climbUpMeters.isFinite() && route.climbUpMeters >= 0.0)) {
                "Invalid saved route climb up"
            }
            require(route.climbDownMeters == null || (route.climbDownMeters.isFinite() && route.climbDownMeters >= 0.0)) {
                "Invalid saved route climb down"
            }
            require(route.waypointsCount >= 0) { "Invalid saved route waypoint count" }
            require(gpxText.utf8Size() <= MAX_GPX_BYTES) { "Saved route GPX exceeds $MAX_GPX_BYTES bytes" }
            mutex.withLock {
                val dir = directory()
                // Read and validate the index (and size of the next index) before touching <id>.gpx on disk.
                val current = readValidIndexLocked()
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
            require(name.isNotBlank()) { "Saved route name is blank" }
            if (!isSafeId(id)) return@withContext
            mutex.withLock {
                val dir = directory()
                val current = readValidIndexLocked()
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
                val current = readValidIndexLocked()
                val next = current.filterNot { it.id == id }
                if (next.size != current.size) {
                    fileSystem.createDirectories(dir)
                    writeIndexLocked(dir, next)
                }
                fileSystem.delete(dir / "$id.gpx", mustExist = false)
                fileSystem.delete(dir / "$id.gpx.new", mustExist = false)
            }
        }

    override suspend fun saveOriginal(
        account: String,
        routeId: String,
        original: OriginalGpx,
        gpxText: String,
    ): Unit =
        withContext(io) {
            require(isSafeId(account) && isSafeId(routeId)) { "Invalid original GPX name" }
            require(isSafeHash(original.gpxHash)) { "Invalid original GPX hash" }
            require(gpxText.utf8Size() <= MAX_GPX_BYTES) { "Original GPX exceeds $MAX_GPX_BYTES bytes" }
            val info = json.encodeToString(original.toOriginalRecord())
            mutex.withLock {
                val folder = originalsDir(account)
                fileSystem.createDirectories(folder)
                // The GPX first: the info file says the original is complete.
                writeAtomic(folder / "$routeId.gpx", gpxText)
                try {
                    writeAtomic(folder / "$routeId.json", info)
                } catch (t: Throwable) {
                    runCatching { fileSystem.delete(folder / "$routeId.gpx", mustExist = false) }
                    throw t
                }
            }
        }

    override suspend fun readOriginal(
        account: String,
        routeId: String,
    ): OriginalGpx? =
        withContext(io) {
            if (!isSafeId(account) || !isSafeId(routeId)) return@withContext null
            mutex.withLock {
                val folder = originalsDir(account)
                if (!fileSystem.exists(folder / "$routeId.gpx")) return@withLock null
                val info = folder / "$routeId.json"
                val size = fileSystem.metadataOrNull(info)?.size ?: return@withLock null
                if (size > MAX_INDEX_BYTES) return@withLock null
                runCatching {
                    json.decodeFromString<OriginalRecord>(fileSystem.source(info).buffer().use { it.readUtf8() })
                }.getOrNull()?.toOriginalOrNull()
            }
        }

    override suspend fun readOriginalGpx(
        account: String,
        routeId: String,
        removed: Boolean,
    ): String? =
        withContext(io) {
            if (!isSafeId(account) || !isSafeId(routeId)) return@withContext null
            mutex.withLock {
                val folder = originalsDir(account).let { if (removed) it / REMOVED_DIR else it }
                if (!fileSystem.exists(folder / "$routeId.json")) return@withLock null
                val file = folder / "$routeId.gpx"
                val size = fileSystem.metadataOrNull(file)?.size ?: return@withLock null
                if (size > MAX_GPX_BYTES) return@withLock null
                fileSystem.source(file).buffer().use { it.readUtf8() }
            }
        }

    override suspend fun removeOriginal(
        account: String,
        routeId: String,
    ): Boolean =
        withContext(io) {
            if (!isSafeId(account) || !isSafeId(routeId)) return@withContext false
            mutex.withLock {
                val folder = originalsDir(account)
                if (!fileSystem.exists(folder / "$routeId.json")) {
                    // A GPX without its info file is not an original: it goes.
                    fileSystem.delete(folder / "$routeId.gpx", mustExist = false)
                    return@withLock false
                }
                fileSystem.createDirectories(folder / REMOVED_DIR)
                // The info file first: without it the GPX left behind counts as gone.
                fileSystem.atomicMove(folder / "$routeId.json", folder / REMOVED_DIR / "$routeId.json")
                fileSystem.atomicMove(folder / "$routeId.gpx", folder / REMOVED_DIR / "$routeId.gpx")
                true
            }
        }

    override suspend fun restoreOriginal(
        account: String,
        removedId: String,
        routeId: String,
    ): Unit =
        withContext(io) {
            require(isSafeId(account) && isSafeId(removedId) && isSafeId(routeId)) { "Invalid original GPX name" }
            mutex.withLock {
                val folder = originalsDir(account)
                val removed = folder / REMOVED_DIR
                check(fileSystem.exists(removed / "$removedId.json") && fileSystem.exists(removed / "$removedId.gpx")) {
                    "The original GPX is no longer on this phone"
                }
                fileSystem.atomicMove(removed / "$removedId.gpx", folder / "$routeId.gpx")
                fileSystem.atomicMove(removed / "$removedId.json", folder / "$routeId.json")
            }
        }

    override suspend fun deleteOriginal(
        account: String,
        routeId: String,
    ): Unit =
        withContext(io) {
            if (!isSafeId(account) || !isSafeId(routeId)) return@withContext
            mutex.withLock {
                val folder = originalsDir(account)
                for (dir in listOf(folder, folder / REMOVED_DIR)) {
                    for (suffix in listOf(".json", ".gpx", ".json.new", ".gpx.new")) {
                        fileSystem.delete(dir / "$routeId$suffix", mustExist = false)
                    }
                }
            }
        }

    override suspend fun keepOriginalsOnlyOf(account: String?): Unit =
        withContext(io) {
            mutex.withLock {
                val root = directory() / ORIGINALS_DIR
                fileSystem.listOrNull(root).orEmpty().forEach { folder ->
                    if (account != null && folder.name == account) {
                        fileSystem.deleteRecursively(folder / REMOVED_DIR, mustExist = false)
                    } else {
                        fileSystem.deleteRecursively(folder, mustExist = false)
                    }
                }
            }
        }

    private fun originalsDir(account: String): Path = directory() / ORIGINALS_DIR / account

    private fun readValidIndexLocked(): List<SavedRouteRecord> = readIndexLocked().filter { it.toSavedRouteOrNull() != null }

    private fun readIndexLocked(): List<SavedRouteRecord> {
        val indexFile = directory() / INDEX_NAME
        val size = fileSystem.metadataOrNull(indexFile)?.size ?: return emptyList()
        check(size <= MAX_INDEX_BYTES) { "Saved routes index exceeds $MAX_INDEX_BYTES bytes" }
        val text = fileSystem.source(indexFile).buffer().use { it.readUtf8() }
        val root =
            json.parseToJsonElement(text) as? JsonObject
                ?: throw SerializationException("Saved routes index root must be an object")
        val routesElement = root["routes"] ?: return emptyList()
        val routesArray =
            routesElement as? JsonArray
                ?: throw SerializationException("Saved routes index routes must be an array")
        return routesArray.mapNotNull { element ->
            try {
                json.decodeFromJsonElement<SavedRouteRecord>(element)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    private fun encodeIndexLocked(routes: List<SavedRouteRecord>): String {
        val text = json.encodeToString(SavedRouteIndex(version = 1, routes = routes))
        check(text.utf8Size() <= MAX_INDEX_BYTES) {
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
    ) {
        fun toGeoPointOrNull(): GeoPoint? =
            if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                GeoPoint(lat, lon)
            } else {
                null
            }
    }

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
        val canTrimEnds: Boolean? = null,
    ) {
        fun toSavedRouteOrNull(): SavedRoute? {
            if (!isSafeId(id) || name.isBlank()) return null
            if (!meters.isFinite() || meters < 0.0) return null
            return SavedRoute(
                id = id,
                name = name,
                kind = if (kind == SavedRouteKind.Planned.name) SavedRouteKind.Planned else SavedRouteKind.Track,
                mode = mode?.let { m -> TravelMode.entries.firstOrNull { it.name == m } },
                meters = meters,
                seconds = seconds?.takeIf { it.isFinite() && it > 0.0 },
                climbUpMeters = climbUpMeters?.takeIf { it.isFinite() && it >= 0.0 },
                climbDownMeters = climbDownMeters?.takeIf { it.isFinite() && it >= 0.0 },
                waypointsCount = waypointsCount.coerceAtLeast(0),
                previewLines = previewLines.map { line -> line.mapNotNull { it.toGeoPointOrNull() } }.filter { it.size >= 2 },
                previewWaypoints = previewWaypoints.mapNotNull { it.toGeoPointOrNull() },
                savedAt = savedAt,
                gpxHash = gpxHash,
                routeSignature = routeSignature,
                canTrimEnds = canTrimEnds,
            )
        }
    }

    @Serializable
    private data class OriginalRecord(
        val gpxHash: String,
        val waypointsCount: Int = 0,
        val canTrimEnds: Boolean = false,
        val previewLines: List<List<SavedPoint>> = emptyList(),
        val previewWaypoints: List<SavedPoint> = emptyList(),
    ) {
        fun toOriginalOrNull(): OriginalGpx? {
            if (!isSafeHash(gpxHash)) return null
            return OriginalGpx(
                gpxHash = gpxHash,
                waypointsCount = waypointsCount.coerceAtLeast(0),
                canTrimEnds = canTrimEnds,
                previewLines = previewLines.map { line -> line.mapNotNull { it.toGeoPointOrNull() } }.filter { it.size >= 2 },
                previewWaypoints = previewWaypoints.mapNotNull { it.toGeoPointOrNull() },
            )
        }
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
            canTrimEnds = canTrimEnds,
        )

    private fun OriginalGpx.toOriginalRecord(): OriginalRecord =
        OriginalRecord(
            gpxHash = gpxHash,
            waypointsCount = waypointsCount,
            canTrimEnds = canTrimEnds,
            previewLines = previewLines.map { line -> line.map { SavedPoint(it.lat, it.lon) } },
            previewWaypoints = previewWaypoints.map { SavedPoint(it.lat, it.lon) },
        )

    private companion object {
        const val INDEX_NAME = "index.json"
        const val ORIGINALS_DIR = "originals"
        const val REMOVED_DIR = "removed"
        const val MAX_INDEX_BYTES = 4L * 1024 * 1024
        const val MAX_GPX_BYTES = 3L * TrackFiles.MAX_BYTES + 4096L

        fun isSafeId(id: String): Boolean =
            id.length in 1..80 && id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }

        fun isSafeHash(hash: String): Boolean = hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' }
    }
}
