package to.pubky.maps.offline.regions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.IOException
import okio.Path
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.LocalMapFile
import to.pubky.maps.offline.LocalMapFiles
import to.pubky.maps.place.GeoBox
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.pow
import kotlin.math.sinh

/** Where the regions' style, sprite, glyphs and tiles are: an address no server has, which the app answers itself. */
const val REGIONS_ORIGIN = "https://regions.pubky-maps.invalid/"

/** The regions' style for the light or the dark theme, as an entry of the map's style list. */
fun regionsStyle(dark: Boolean): ServerEntry =
    ServerEntry(
        name = "Downloaded regions",
        url = REGIONS_ORIGIN + "style/" + (if (dark) "dark" else "liberty") + ".json",
        attribution = ServerDefaults.regionsAttribution,
    )

/**
 * The map files of the downloaded regions, under [REGIONS_ORIGIN]:
 *
 * - `style/…`, `sprites/…`, `fonts/…`: the regions' style and what it names, bundled with the app
 *   ([asset] reads them); a glyph range the app does not bundle (Chinese, Japanese, Korean) is empty;
 * - `tiles/z/x/y`: the tile from the regions on the phone ([phone]) in the OpenMapTiles schema, the
 *   one the style draws. Where two regions hold the tile (a tile at their border, each with its own
 *   side), the region whose box holds the tile's centre answers, the smallest first; a tile no
 *   region holds is empty;
 * - `world/z/x/y`: the tile of the world pack (zoom 0 to 6), drawn under the regions;
 * - `transit/z/x/y`: the passenger transit vector tile (zoom 6 to 14) from the downloaded region's
 *   [RegionFileKind.Transit] archive when present on the phone, else streamed online via HTTP Range
 *   from the catalog's region archives when [canFetchOnline] is true.
 *
 * Packs are opened on first use ([open]) and closed when they leave the phone. [pathOf] finds a
 * pack's file and may read the disk; it is only called from [read], which MapLibre runs off the
 * main thread.
 */
class RegionMapFiles(
    private val phone: StateFlow<RegionsState>,
    private val pathOf: (RegionPack, PackFile) -> Path?,
    private val asset: (path: String) -> ByteArray?,
    private val open: (Path) -> PmtilesArchive,
    /** The regions' polygons, to tell which region a border tile belongs to; null until read. */
    private val boundaries: () -> RegionBoundaries? = { null },
    /** Optional catalog of downloadable regions, used for streaming `.transit.pmtiles` online. */
    private val catalog: StateFlow<CatalogState>? = null,
    /** Whether online HTTP Range reads may run (network available and Offline mode off). */
    private val canFetchOnline: () -> Boolean = { false },
    /** Reads an exact byte range from a remote [RegionFile] when streaming `.transit.pmtiles` online. */
    private val fetchRemoteRange: (suspend (RegionFile, offset: Long, length: Int) -> ByteArray)? = null,
    /** Reads an exact byte range from a remote [RegionFile] along with the serving URL for error attribution. */
    private val fetchRemoteRangeWithSource: (suspend (RegionFile, offset: Long, length: Int) -> Pair<ByteArray, String?>)? = null,
    /** Unpacks gzip-compressed PMTiles directories and tiles for [RemotePmtilesArchive]. */
    private val inflate: (bytes: ByteArray, limit: Int) -> ByteArray = { bytes, _ -> bytes },
    /** Clears remembered remote mirror/HTTP rejections when retrying transit failures. */
    private val onClearTransitFailures: (suspend () -> Unit)? = null,
    /** Demotes the mirror URL that served malformed PMTiles bytes for [RegionFile]. */
    private val onTransitFormatError: (suspend (RegionFile, String?) -> Unit)? = null,
) : LocalMapFiles {
    private class Opened(
        val pack: RegionPack,
        val archive: PmtilesArchive,
    )

    private class OpenedRemote(
        val sha256: String,
        val archive: RemotePmtilesArchive,
    )

    /** Each pack's map, by the pack's id; an update's new file replaces it. Changed only under [lock]. */
    private var opened: Map<String, Opened> = emptyMap()

    /** Each pack's local transit archive, by the pack's id. Changed only under [lock]. */
    private var openedTransit: Map<String, Opened> = emptyMap()

    /** Most recently used streamed remote transit archives, by region id (capped at [MAX_OPEN_REMOTE_TRANSIT]). Changed only under [lock]. */
    private val openedRemoteTransit = LinkedHashMap<String, OpenedRemote>()

    /** MapLibre reads many tiles at once: opening and closing packs happens one at a time. */
    private val lock = Mutex()

    private val failedTransitRegions = MutableStateFlow<Set<String>>(emptySet())
    private val _transitRemoteFailed = MutableStateFlow(false)

    /** True after an online Range read for a transit vector tile failed; cleared on a retry or next read success. */
    val transitRemoteFailed: StateFlow<Boolean> = _transitRemoteFailed.asStateFlow()

    private val _transitRetryToken = MutableStateFlow(0)

    /** Incremented when the app asks failing transit layers to retry via [ServiceHealth]. */
    val transitRetryToken: StateFlow<Int> = _transitRetryToken.asStateFlow()

    suspend fun clearTransitFailures() {
        failedTransitRegions.value = emptySet()
        _transitRemoteFailed.value = false
        onClearTransitFailures?.invoke()
    }

    fun requestTransitRetry() {
        failedTransitRegions.value = emptySet()
        _transitRemoteFailed.value = false
        _transitRetryToken.update { it + 1 }
    }

    override fun holds(url: String): Boolean = url.startsWith(REGIONS_ORIGIN)

    override suspend fun read(url: String): LocalMapFile {
        val path = url.removePrefix(REGIONS_ORIGIN).substringBefore('?')
        tilePath.matchEntire(path)?.destructured?.let { (set, z, x, y) ->
            val zi = z.toInt()
            val xi = x.toInt()
            val yi = y.toInt()
            return when (set) {
                "transit" -> transitTile(zi, xi, yi)
                else -> tile(set == "world", zi, xi, yi)
            }
        }
        if (!assetPath.matches(path)) return LocalMapFile.Missing
        val name = path.decodePercent()
        if (".." in name || '\\' in name) return LocalMapFile.Missing
        val bytes = asset(name)
        return when {
            bytes != null -> LocalMapFile.Bytes(bytes)

            // A glyph range the app does not bundle: the labels in that script are left out, the others draw.
            path.startsWith("fonts/") -> LocalMapFile.Empty

            else -> LocalMapFile.Missing
        }
    }

    private suspend fun tile(
        world: Boolean,
        z: Int,
        x: Int,
        y: Int,
    ): LocalMapFile {
        val state = phone.value
        val packs =
            if (world) {
                // The style draws the world's own layers for this schema only.
                listOfNotNull(state.world?.takeIf { it.schema == null || it.schema.startsWith(WORLD_SCHEMA) })
            } else {
                packsFor(state.installed.filter(::drawn), z, x, y, boundaries())
            }
        for (pack in packs) {
            val bytes =
                try {
                    archiveOf(state, pack, RegionFileKind.Tiles, { opened }) { updated -> opened = updated }?.tile(z, x, y)
                } catch (_: IOException) {
                    null
                } catch (_: PmtilesFormatException) {
                    null
                } catch (_: IllegalStateException) {
                    // Closed by an update or a delete while this read ran: the map asks again.
                    null
                }
            if (bytes != null) return LocalMapFile.Bytes(bytes)
        }
        return LocalMapFile.Empty
    }

    private suspend fun transitTile(
        z: Int,
        x: Int,
        y: Int,
    ): LocalMapFile {
        if (z !in TRANSIT_MIN_ZOOM..TRANSIT_MAX_ZOOM) return LocalMapFile.Empty
        val state = phone.value
        val regionBounds = boundaries()
        val localPacks = state.installed.filter { it.file(RegionFileKind.Transit) != null }
        val localCandidates = packsFor(localPacks, z, x, y, regionBounds)
        val online = canFetchOnline()
        // Only treat online catalog regions as border-tile owners when the phone may actually fetch them.
        val remoteCandidates =
            if (online) {
                catalog
                    ?.value
                    ?.tree
                    ?.manifest
                    ?.regions
                    ?.filter { RegionFileKind.Transit in it.files }
                    .orEmpty()
            } else {
                emptyList()
            }
        val localIds = localPacks.mapTo(HashSet()) { it.id }
        val allIds = (localIds + remoteCandidates.map { it.id }).distinct()
        val n = 2.0.pow(z)
        val centreLon = (x + 0.5) / n * 360 - 180
        val centreLat = latitudeOf(y, n, half = true)
        val ownerByPolygon = regionBounds?.smallestAt(centreLon, centreLat, allIds)
        val ownedLocally = ownerByPolygon != null && ownerByPolygon in localIds
        if (ownerByPolygon == null || ownedLocally) {
            for (pack in localCandidates) {
                val bytes =
                    try {
                        archiveOf(state, pack, RegionFileKind.Transit, { openedTransit }) { updated ->
                            openedTransit = updated
                        }?.tile(z, x, y)
                    } catch (_: IOException) {
                        null
                    } catch (_: PmtilesFormatException) {
                        null
                    } catch (_: IllegalStateException) {
                        null
                    }
                if (bytes != null) return LocalMapFile.Bytes(bytes)
            }
        }
        if (ownedLocally || !online) return LocalMapFile.Empty
        val rangeReader =
            fetchRemoteRangeWithSource
                ?: fetchRemoteRange?.let { plain ->
                    { file: RegionFile, offset: Long, length: Int -> plain(file, offset, length) to null }
                }
                ?: return LocalMapFile.Empty
        if (remoteCandidates.isEmpty()) return LocalMapFile.Empty
        val orderedRemote =
            orderRegionsForTile(
                remoteCandidates.filter { it.id !in localIds },
                z,
                x,
                y,
                regionBounds,
                idOf = { it.id },
                boundsOf = { it.bounds },
            )
        var failed = false
        for (region in orderedRemote) {
            val file = region.files[RegionFileKind.Transit] ?: continue
            when (val outcome = readRemoteTransitTile(region, file, z, x, y, rangeReader)) {
                is RemoteTileOutcome.Bytes -> {
                    failedTransitRegions.update { it - region.id }
                    _transitRemoteFailed.value = failedTransitRegions.value.isNotEmpty()
                    return LocalMapFile.Bytes(outcome.bytes)
                }

                RemoteTileOutcome.NotPresent -> {
                    failedTransitRegions.update { it - region.id }
                    _transitRemoteFailed.value = failedTransitRegions.value.isNotEmpty()
                    if (tileCentreInBox(region.bounds, z, x, y)) return LocalMapFile.Empty
                }

                RemoteTileOutcome.Failed -> {
                    failed = true
                    failedTransitRegions.update { it + region.id }
                    _transitRemoteFailed.value = true
                }
            }
        }
        if (failed) {
            _transitRemoteFailed.value = true
            return LocalMapFile.Missing
        }
        return LocalMapFile.Empty
    }

    private sealed interface RemoteTileOutcome {
        class Bytes(
            val bytes: ByteArray,
        ) : RemoteTileOutcome

        data object NotPresent : RemoteTileOutcome

        data object Failed : RemoteTileOutcome
    }

    private suspend fun readRemoteTransitTile(
        region: ManifestRegion,
        file: RegionFile,
        z: Int,
        x: Int,
        y: Int,
        fetchRange: suspend (RegionFile, offset: Long, length: Int) -> Pair<ByteArray, String?>,
    ): RemoteTileOutcome {
        val attempts = if (onTransitFormatError != null) 2 else 1
        repeat(attempts) { attempt ->
            try {
                val archive = remoteTransitArchiveOf(region.id, file, fetchRange)
                val bytes = archive.tile(z, x, y)
                return if (bytes != null) RemoteTileOutcome.Bytes(bytes) else RemoteTileOutcome.NotPresent
            } catch (e: CancellationException) {
                throw e
            } catch (e: PmtilesFormatException) {
                lock.withLock { openedRemoteTransit.remove(region.id) }
                onTransitFormatError?.invoke(file, e.sourceUrl)
                if (attempt == attempts - 1) return RemoteTileOutcome.Failed
            } catch (_: IOException) {
                return RemoteTileOutcome.Failed
            }
        }
        return RemoteTileOutcome.Failed
    }

    private suspend fun archiveOf(
        state: RegionsState,
        pack: RegionPack,
        kind: RegionFileKind,
        getOpened: () -> Map<String, Opened>,
        setOpened: (Map<String, Opened>) -> Unit,
    ): PmtilesArchive? =
        lock.withLock {
            val currentOpened = getOpened()
            val current = (state.installed + listOfNotNull(state.world)).associateBy { it.id }
            val gone = currentOpened.filter { (id, open) -> current[id]?.file(kind) != open.pack.file(kind) }
            val live =
                if (gone.isNotEmpty()) {
                    (currentOpened - gone.keys).also { next ->
                        setOpened(next)
                        gone.values.forEach { runCatching { it.archive.close() } }
                    }
                } else {
                    currentOpened
                }
            live[pack.id]
                ?.takeIf { it.pack.file(kind) == pack.file(kind) }
                ?.let { return@withLock it.archive }
            val file = pack.file(kind) ?: return@withLock null
            val path = pathOf(pack, file) ?: return@withLock null
            open(path).also { setOpened(live + (pack.id to Opened(pack, it))) }
        }

    private suspend fun remoteTransitArchiveOf(
        regionId: String,
        file: RegionFile,
        fetchRange: suspend (RegionFile, offset: Long, length: Int) -> Pair<ByteArray, String?>,
    ): RemotePmtilesArchive =
        lock.withLock {
            openedRemoteTransit[regionId]
                ?.takeIf { it.sha256 == file.sha256 }
                ?.let { hit ->
                    openedRemoteTransit.remove(regionId)
                    openedRemoteTransit[regionId] = hit
                    return@withLock hit.archive
                }
            val archive =
                RemotePmtilesArchive(
                    size = file.size,
                    readRange = { offset, length -> fetchRange(file, offset, length).first },
                    gunzip = inflate,
                    readRangeWithSource = { offset, length -> fetchRange(file, offset, length) },
                )
            openedRemoteTransit.remove(regionId)
            openedRemoteTransit[regionId] = OpenedRemote(file.sha256, archive)
            while (openedRemoteTransit.size > MAX_OPEN_REMOTE_TRANSIT) {
                val eldest = openedRemoteTransit.entries.firstOrNull()?.key ?: break
                openedRemoteTransit.remove(eldest)
            }
            archive
        }

    companion object {
        /** The schema the regions' style draws. */
        const val SCHEMA = "openmaptiles"

        /** The schema of the world map the style's world layers draw. */
        const val WORLD_SCHEMA = "shortbread"

        /** Zoom range stored inside `<region>.transit.pmtiles` (`pubky-maps-transit@1`). */
        const val TRANSIT_MIN_ZOOM = 6
        const val TRANSIT_MAX_ZOOM = 14

        /** Maximum number of streamed remote transit archives kept open per session. */
        internal const val MAX_OPEN_REMOTE_TRANSIT = 4

        /** Whether the regions' style draws [pack]: a pack in another schema is listed but not drawn. */
        fun drawn(pack: RegionPack): Boolean = pack.schema?.startsWith(SCHEMA) == true

        private val tilePath = Regex("(tiles|world|transit)/(\\d{1,2})/(\\d{1,9})/(\\d{1,9})")
        private val assetPath = Regex("(style|sprites|fonts)/[A-Za-z0-9._@%/ -]+")
    }
}

/** Whether any downloaded pack or online catalog region provides `.transit.pmtiles` for [view] (or at all if [view] is null). */
fun hasTransitPackForView(
    phone: RegionsState?,
    tree: RegionTree?,
    view: GeoBox?,
    online: Boolean,
    boundaries: RegionBoundaries? = null,
): Boolean {
    val localWithTransit = phone?.installed.orEmpty().filter { it.file(RegionFileKind.Transit) != null }
    val remoteWithTransit =
        if (online) {
            tree
                ?.manifest
                ?.regions
                .orEmpty()
                .filter { RegionFileKind.Transit in it.files }
        } else {
            emptyList()
        }
    val availableBounds =
        buildMap {
            for (pack in localWithTransit) put(pack.id, pack.bounds)
            for (region in remoteWithTransit) if (region.id !in this) put(region.id, region.bounds)
        }
    if (availableBounds.isEmpty()) return false
    if (view == null) return true
    if (boundaries != null) {
        val centreLon = (view.west + view.east) / 2.0
        val centreLat = (view.south + view.north) / 2.0
        val allKnownIds =
            (
                phone?.installed.orEmpty().map { it.id } +
                    tree
                        ?.manifest
                        ?.regions
                        .orEmpty()
                        .map { it.id }
            ).distinct()
        val owner = boundaries.smallestAt(centreLon, centreLat, allKnownIds)
        if (owner != null) return owner in availableBounds
        return availableBounds.any { (id, bounds) -> !boundaries.hasShape(id) && boundsOverlap(bounds, view) }
    }
    return availableBounds.values.any { boundsOverlap(it, view) }
}

private fun boundsOverlap(
    bounds: AreaBounds,
    view: GeoBox,
): Boolean = bounds.west <= view.east && bounds.east >= view.west && bounds.south <= view.north && bounds.north >= view.south

private fun tileCentreInBox(
    bounds: AreaBounds,
    z: Int,
    x: Int,
    y: Int,
): Boolean {
    val n = 2.0.pow(z)
    val lon = (x + 0.5) / n * 360 - 180
    val lat = latitudeOf(y, n, half = true)
    return lon in bounds.west..bounds.east && lat in bounds.south..bounds.north
}

/**
 * The packs that may hold the tile [z]/[x]/[y], in the order they are asked: the region whose
 * polygon ([boundaries]) holds the tile's centre, the smallest first; then those whose box holds
 * it, the smallest first; then the others whose box touches the tile. Without polygons, by the box.
 */
internal fun packsFor(
    packs: List<RegionPack>,
    z: Int,
    x: Int,
    y: Int,
    boundaries: RegionBoundaries? = null,
): List<RegionPack> = orderRegionsForTile(packs, z, x, y, boundaries, idOf = { it.id }, boundsOf = { it.bounds })

private fun <T> orderRegionsForTile(
    items: List<T>,
    z: Int,
    x: Int,
    y: Int,
    boundaries: RegionBoundaries?,
    idOf: (T) -> String,
    boundsOf: (T) -> AreaBounds,
): List<T> {
    val n = 2.0.pow(z)
    val west = x / n * 360 - 180
    val east = (x + 1) / n * 360 - 180
    val north = latitudeOf(y, n)
    val south = latitudeOf(y + 1, n)
    val lon = (west + east) / 2
    val lat = latitudeOf(y, n, half = true)
    val touching =
        items.filter { item ->
            val b = boundsOf(item)
            b.west <= east && b.east >= west && b.south <= north && b.north >= south
        }
    val shape = boundaries?.smallestAt(lon, lat, touching.map(idOf))
    val (holding, others) =
        touching.partition { item ->
            val b = boundsOf(item)
            lon in b.west..b.east && lat in b.south..b.north
        }
    val ordered =
        holding.sortedBy {
            val b = boundsOf(it)
            (b.east - b.west) * (b.north - b.south)
        } + others
    return ordered.filter { idOf(it) == shape } + ordered.filter { idOf(it) != shape }
}

private fun latitudeOf(
    y: Int,
    n: Double,
    half: Boolean = false,
): Double {
    val row = if (half) y + 0.5 else y.toDouble()
    return atan(sinh(PI * (1 - 2 * row / n))) * 180 / PI
}

/** `%20` and the like in an asset's path (a font stack's name has spaces). */
private fun String.decodePercent(): String =
    Regex("%([0-9A-Fa-f]{2})").replace(this) {
        it.groupValues[1]
            .toInt(16)
            .toChar()
            .toString()
    }

/** Answers from the first of [files] that holds an address. */
class AllLocalMapFiles(
    private val files: List<LocalMapFiles>,
) : LocalMapFiles {
    override fun holds(url: String): Boolean = files.any { it.holds(url) }

    override suspend fun read(url: String): LocalMapFile = files.firstOrNull { it.holds(url) }?.read(url) ?: LocalMapFile.Missing
}
