package to.pubky.maps.routes

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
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
     * Keeps the original GPX [gpxText] of [account]'s private homeserver route [routeId] on this phone;
     * throws when it cannot be kept.
     */
    suspend fun saveOriginal(
        account: String,
        routeId: String,
        gpxText: String,
    ): Unit = throw UnsupportedOperationException("This store keeps no original GPX files")

    /** True when this phone keeps an original GPX file for [account]'s route [routeId]. */
    suspend fun hasOriginal(
        account: String,
        routeId: String,
    ): Boolean = false

    /** The original GPX text of [account]'s route [routeId], or null when this phone has none. */
    suspend fun readOriginalGpx(
        account: String,
        routeId: String,
    ): String? = null

    /**
     * Copies the original GPX file of [account]'s route [fromRouteId] to [toRouteId] atomically
     * (leaving [fromRouteId] untouched); throws when it is missing or cannot be copied.
     */
    suspend fun copyOriginal(
        account: String,
        fromRouteId: String,
        toRouteId: String,
    ): Unit = throw UnsupportedOperationException("This store keeps no original GPX files")

    /** Marks [account]'s original GPX file for [routeId] as deleted on this phone if present. */
    suspend fun markOriginalDeleted(
        account: String,
        routeId: String,
    ) {}

    /**
     * Updates delete marks for [account]: keeps [waitingIds], drops marks in [listedIds], and if
     * [deleteUnlisted] is true deletes both GPX and mark for the rest; returns remaining marks.
     */
    suspend fun settleOriginalDeleteMarks(
        account: String,
        listedIds: Set<String>,
        waitingIds: Set<String>,
        deleteUnlisted: Boolean,
    ): Set<String> = emptySet()

    /** Deletes the originals of every account but [account] (all of them when null). */
    suspend fun keepOriginalsOnlyOf(account: String?) {}
}

/**
 * Keeps saved routes inside [directory] (`index.json` + `<id>.gpx` per route, plus one file
 * `originals/<account>/<route id>.gpx` per original GPX of a private homeserver route).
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
            mutex.withLock { readGpxUnlocked(directory(), id) }
        }

    private fun readGpxUnlocked(
        dir: Path,
        id: String,
    ): String? = if (!isSafeId(id)) null else readBoundedGpxLocked(dir / "$id.gpx")

    private fun readBoundedGpxLocked(file: Path): String? {
        val size = fileSystem.metadataOrNull(file)?.size ?: return null
        return if (size > MAX_GPX_BYTES) null else fileSystem.source(file).buffer().use { it.readUtf8() }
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
        gpxText: String,
    ): Unit =
        withContext(io) {
            require(isSafeId(account) && isSafeId(routeId)) { "Invalid original GPX name" }
            require(gpxText.utf8Size() <= MAX_GPX_BYTES) { "Original GPX exceeds $MAX_GPX_BYTES bytes" }
            mutex.withLock {
                val folder = originalsDir(account)
                fileSystem.createDirectories(folder)
                writeAtomic(folder / "$routeId.gpx", gpxText)
            }
        }

    override suspend fun hasOriginal(
        account: String,
        routeId: String,
    ): Boolean =
        withContext(io) {
            if (!isSafeId(account) || !isSafeId(routeId)) return@withContext false
            mutex.withLock {
                val size = fileSystem.metadataOrNull(originalsDir(account) / "$routeId.gpx")?.size ?: return@withLock false
                size <= MAX_GPX_BYTES
            }
        }

    override suspend fun readOriginalGpx(
        account: String,
        routeId: String,
    ): String? =
        withContext(io) {
            if (!isSafeId(account) || !isSafeId(routeId)) return@withContext null
            mutex.withLock { readBoundedGpxLocked(originalsDir(account) / "$routeId.gpx") }
        }

    override suspend fun copyOriginal(
        account: String,
        fromRouteId: String,
        toRouteId: String,
    ): Unit =
        withContext(io) {
            require(isSafeId(account) && isSafeId(fromRouteId) && isSafeId(toRouteId)) { "Invalid original GPX name" }
            mutex.withLock {
                val folder = originalsDir(account)
                val src = folder / "$fromRouteId.gpx"
                val size = fileSystem.metadataOrNull(src)?.size
                check(size != null && size <= MAX_GPX_BYTES) { "The original GPX is no longer on this phone" }
                if (fromRouteId == toRouteId) return@withLock
                val dst = folder / "$toRouteId.gpx"
                val side = folder / "$toRouteId.gpx.new"
                try {
                    fileSystem.source(src).use { input ->
                        fileSystem.sink(side).buffer().use { output ->
                            output.writeAll(input)
                        }
                    }
                    fileSystem.atomicMove(side, dst)
                } catch (t: Throwable) {
                    runCatching { fileSystem.delete(side, mustExist = false) }
                    throw t
                }
            }
        }

    override suspend fun markOriginalDeleted(
        account: String,
        routeId: String,
    ): Unit =
        withContext(io) {
            if (!isSafeId(account) || !isSafeId(routeId)) return@withContext
            mutex.withLock {
                val folder = originalsDir(account)
                if (fileSystem.exists(folder / "$routeId.gpx")) writeAtomic(folder / "$routeId$DELETE_MARK_SUFFIX", "")
            }
        }

    override suspend fun settleOriginalDeleteMarks(
        account: String,
        listedIds: Set<String>,
        waitingIds: Set<String>,
        deleteUnlisted: Boolean,
    ): Set<String> =
        withContext(io) {
            if (!isSafeId(account)) return@withContext emptySet()
            mutex.withLock {
                val folder = originalsDir(account)
                val remaining = HashSet<String>()
                for (entry in fileSystem.listOrNull(folder).orEmpty()) {
                    val id =
                        entry.name.removeSuffix(DELETE_MARK_SUFFIX).takeIf { it.length < entry.name.length && isSafeId(it) } ?: continue
                    if (id in waitingIds || (!deleteUnlisted && id !in listedIds)) {
                        remaining += id
                    } else {
                        // Delete the GPX file before its mark so an interrupted delete retries at next start.
                        if (id !in listedIds) fileSystem.delete(folder / "$id.gpx", mustExist = false)
                        fileSystem.delete(entry, mustExist = false)
                    }
                }
                remaining
            }
        }

    override suspend fun keepOriginalsOnlyOf(account: String?): Unit =
        withContext(io) {
            mutex.withLock {
                val root = directory() / ORIGINALS_DIR
                fileSystem.listOrNull(root).orEmpty().forEach { folder ->
                    if (account == null || folder.name != account) {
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

    private companion object {
        const val INDEX_NAME = "index.json"
        const val ORIGINALS_DIR = "originals"
        const val DELETE_MARK_SUFFIX = ".del"
        const val MAX_INDEX_BYTES = 4L * 1024 * 1024
        const val MAX_GPX_BYTES = 3L * TrackFiles.MAX_BYTES + 4096L

        fun isSafeId(id: String): Boolean =
            id.length in 1..80 && id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }
    }
}
