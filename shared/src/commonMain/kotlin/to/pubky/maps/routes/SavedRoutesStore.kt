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

    /** Lists original-GPX companions kept on this phone beside private homeserver `route` posts. */
    suspend fun listCompanions(): List<CompanionGpx> = emptyList()

    /** Saves an original GPX [gpxText] and [companion] metadata beside a private homeserver `route`. */
    suspend fun saveCompanion(
        companion: CompanionGpx,
        gpxText: String,
    ) {}

    /** Returns the companion metadata matching [uri] or [gpxHash], or null if none exists on this phone. */
    suspend fun readCompanion(
        uri: String?,
        gpxHash: String?,
    ): CompanionGpx? = null

    /** Returns the original GPX text matching [uri] or [gpxHash], or null if none exists on this phone. */
    suspend fun readCompanionGpx(
        uri: String?,
        gpxHash: String?,
    ): String? = null

    /** Links a queued/confirmed homeserver [uri] onto the companion identified by [gpxHash]. */
    suspend fun linkCompanionUri(
        gpxHash: String,
        uri: String,
    ) {}

    /** Updates the companion display [name] when a private route is renamed. */
    suspend fun renameCompanion(
        uri: String?,
        gpxHash: String?,
        name: String,
    ) {}

    /** Deletes the companion metadata (and unreferenced GPX file) matching [uri] or [gpxHash]. */
    suspend fun deleteCompanion(
        uri: String?,
        gpxHash: String?,
    ) {}

    /** Removes all companion GPX metadata and files (used on sign-out). */
    suspend fun clearCompanions() {}
}

/**
 * Keeps saved routes inside [directory] (`index.json` + `<id>.gpx` per route, plus
 * `companions/` and `companion.json` for original GPX files next to homeserver private routes).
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

    override suspend fun listCompanions(): List<CompanionGpx> =
        withContext(io) {
            mutex.withLock {
                readCompanionIndexLocked().mapNotNull { it.toCompanionOrNull() }
            }
        }

    override suspend fun saveCompanion(
        companion: CompanionGpx,
        gpxText: String,
    ): Unit =
        withContext(io) {
            require(isSafeHash(companion.gpxHash)) { "Invalid companion GPX hash" }
            require(companion.name.isNotBlank()) { "Companion route name is blank" }
            require(gpxText.utf8Size() <= MAX_GPX_BYTES) { "Companion GPX exceeds $MAX_GPX_BYTES bytes" }
            mutex.withLock {
                val dir = directory()
                val companionsDir = dir / COMPANIONS_DIR
                val current = readCompanionIndexLocked().filter { it.toCompanionOrNull() != null }
                val rec = companion.toCompanionRecord()
                val next =
                    listOf(rec) +
                        current.filterNot { existing ->
                            existing.gpxHash == companion.gpxHash ||
                                (companion.uri != null && existing.uri == companion.uri)
                        }
                val encoded = encodeCompanionIndexLocked(next)
                fileSystem.createDirectories(companionsDir)
                val gpxFile = companionsDir / "${companion.gpxHash}.gpx"
                val hadGpx = fileSystem.exists(gpxFile)
                writeAtomic(gpxFile, gpxText)
                try {
                    writeAtomic(dir / COMPANION_INDEX_NAME, encoded)
                } catch (t: Throwable) {
                    if (!hadGpx) runCatching { fileSystem.delete(gpxFile, mustExist = false) }
                    throw t
                }
            }
        }

    override suspend fun readCompanion(
        uri: String?,
        gpxHash: String?,
    ): CompanionGpx? =
        withContext(io) {
            mutex.withLock {
                findCompanionRecordLocked(uri, gpxHash)?.toCompanionOrNull()
            }
        }

    override suspend fun readCompanionGpx(
        uri: String?,
        gpxHash: String?,
    ): String? =
        withContext(io) {
            mutex.withLock {
                val hash =
                    findCompanionRecordLocked(uri, gpxHash)?.gpxHash
                        ?: gpxHash?.takeIf(::isSafeHash)
                        ?: return@withContext null
                val file = directory() / COMPANIONS_DIR / "$hash.gpx"
                val size = fileSystem.metadataOrNull(file)?.size ?: return@withContext null
                if (size > MAX_GPX_BYTES) return@withContext null
                fileSystem.source(file).buffer().use { it.readUtf8() }
            }
        }

    override suspend fun linkCompanionUri(
        gpxHash: String,
        uri: String,
    ): Unit =
        withContext(io) {
            if (!isSafeHash(gpxHash) || uri.isBlank()) return@withContext
            mutex.withLock {
                val dir = directory()
                val current = readCompanionIndexLocked().filter { it.toCompanionOrNull() != null }
                var changed = false
                val next =
                    current.map { rec ->
                        if (rec.gpxHash == gpxHash && rec.uri != uri) {
                            changed = true
                            rec.copy(uri = uri)
                        } else {
                            rec
                        }
                    }
                if (changed) writeCompanionIndexLocked(dir, next)
            }
        }

    override suspend fun renameCompanion(
        uri: String?,
        gpxHash: String?,
        name: String,
    ): Unit =
        withContext(io) {
            if (name.isBlank()) return@withContext
            mutex.withLock {
                val dir = directory()
                val current = readCompanionIndexLocked().filter { it.toCompanionOrNull() != null }
                var changed = false
                val next =
                    current.map { rec ->
                        if (matchesCompanion(rec, uri, gpxHash) && rec.name != name) {
                            changed = true
                            rec.copy(name = name)
                        } else {
                            rec
                        }
                    }
                if (changed) writeCompanionIndexLocked(dir, next)
            }
        }

    override suspend fun deleteCompanion(
        uri: String?,
        gpxHash: String?,
    ): Unit =
        withContext(io) {
            mutex.withLock {
                val dir = directory()
                val current = readCompanionIndexLocked().filter { it.toCompanionOrNull() != null }
                val removed = current.filter { matchesCompanion(it, uri, gpxHash) }
                if (removed.isEmpty() && (gpxHash == null || !isSafeHash(gpxHash))) return@withContext
                val next = current.filterNot { matchesCompanion(it, uri, gpxHash) }
                if (next.size != current.size) {
                    fileSystem.createDirectories(dir)
                    writeCompanionIndexLocked(dir, next)
                }
                val hashesToDelete =
                    (removed.map { it.gpxHash } + listOfNotNull(gpxHash?.takeIf(::isSafeHash)))
                        .filter { h -> next.none { it.gpxHash == h } }
                hashesToDelete.forEach { hash ->
                    fileSystem.delete(dir / COMPANIONS_DIR / "$hash.gpx", mustExist = false)
                    fileSystem.delete(dir / COMPANIONS_DIR / "$hash.gpx.new", mustExist = false)
                }
            }
        }

    override suspend fun clearCompanions(): Unit =
        withContext(io) {
            mutex.withLock {
                val dir = directory()
                fileSystem.delete(dir / COMPANION_INDEX_NAME, mustExist = false)
                fileSystem.delete(dir / "$COMPANION_INDEX_NAME.new", mustExist = false)
                val companionsDir = dir / COMPANIONS_DIR
                fileSystem.listOrNull(companionsDir).orEmpty().forEach { path ->
                    fileSystem.delete(path, mustExist = false)
                }
                runCatching { fileSystem.delete(companionsDir, mustExist = false) }
            }
        }

    private fun findCompanionRecordLocked(
        uri: String?,
        gpxHash: String?,
    ): CompanionRecord? {
        val current = readCompanionIndexLocked()
        if (uri != null) {
            current.firstOrNull { it.uri == uri && it.toCompanionOrNull() != null }?.let { return it }
        }
        if (gpxHash != null) {
            current.firstOrNull { it.gpxHash == gpxHash && it.toCompanionOrNull() != null }?.let { return it }
        }
        return null
    }

    private fun matchesCompanion(
        rec: CompanionRecord,
        uri: String?,
        gpxHash: String?,
    ): Boolean = (uri != null && rec.uri == uri) || (gpxHash != null && rec.gpxHash == gpxHash)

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

    private fun readCompanionIndexLocked(): List<CompanionRecord> {
        val indexFile = directory() / COMPANION_INDEX_NAME
        val size = fileSystem.metadataOrNull(indexFile)?.size ?: return emptyList()
        if (size > MAX_INDEX_BYTES) return emptyList()
        val text = runCatching { fileSystem.source(indexFile).buffer().use { it.readUtf8() } }.getOrNull() ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return emptyList()
        val entriesArray = root["entries"] as? JsonArray ?: return emptyList()
        return entriesArray.mapNotNull { element ->
            runCatching { json.decodeFromJsonElement<CompanionRecord>(element) }.getOrNull()
        }
    }

    private fun encodeIndexLocked(routes: List<SavedRouteRecord>): String {
        val text = json.encodeToString(SavedRouteIndex(version = 1, routes = routes))
        check(text.utf8Size() <= MAX_INDEX_BYTES) {
            "Saved routes index exceeds $MAX_INDEX_BYTES bytes"
        }
        return text
    }

    private fun encodeCompanionIndexLocked(entries: List<CompanionRecord>): String {
        val text = json.encodeToString(CompanionIndex(version = 1, entries = entries))
        check(text.utf8Size() <= MAX_INDEX_BYTES) {
            "Companion routes index exceeds $MAX_INDEX_BYTES bytes"
        }
        return text
    }

    private fun writeIndexLocked(
        dir: Path,
        routes: List<SavedRouteRecord>,
    ) {
        writeAtomic(dir / INDEX_NAME, encodeIndexLocked(routes))
    }

    private fun writeCompanionIndexLocked(
        dir: Path,
        entries: List<CompanionRecord>,
    ) {
        writeAtomic(dir / COMPANION_INDEX_NAME, encodeCompanionIndexLocked(entries))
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
    private data class CompanionIndex(
        val version: Int = 1,
        val entries: List<CompanionRecord> = emptyList(),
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
    private data class CompanionRecord(
        val gpxHash: String,
        val uri: String? = null,
        val name: String,
        val waypointsCount: Int = 0,
        val canTrimEnds: Boolean = false,
        val previewLines: List<List<SavedPoint>> = emptyList(),
        val previewWaypoints: List<SavedPoint> = emptyList(),
    ) {
        fun toCompanionOrNull(): CompanionGpx? {
            if (!isSafeHash(gpxHash) || name.isBlank()) return null
            return CompanionGpx(
                gpxHash = gpxHash,
                uri = uri,
                name = name,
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

    private fun CompanionGpx.toCompanionRecord(): CompanionRecord =
        CompanionRecord(
            gpxHash = gpxHash,
            uri = uri,
            name = name,
            waypointsCount = waypointsCount,
            canTrimEnds = canTrimEnds,
            previewLines = previewLines.map { line -> line.map { SavedPoint(it.lat, it.lon) } },
            previewWaypoints = previewWaypoints.map { SavedPoint(it.lat, it.lon) },
        )

    private companion object {
        const val INDEX_NAME = "index.json"
        const val COMPANION_INDEX_NAME = "companion.json"
        const val COMPANIONS_DIR = "companions"
        const val MAX_INDEX_BYTES = 4L * 1024 * 1024
        const val MAX_GPX_BYTES = 3L * TrackFiles.MAX_BYTES + 4096L

        fun isSafeId(id: String): Boolean =
            id.length in 1..80 && id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }

        fun isSafeHash(hash: String): Boolean = hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' }
    }
}
