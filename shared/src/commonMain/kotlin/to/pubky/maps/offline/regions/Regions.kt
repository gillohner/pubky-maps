package to.pubky.maps.offline.regions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.net.NetworkKind
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The offline regions of the app: the list of regions ([catalog]) and what is on the phone or on
 * its way ([downloads]), with what the screens ask of them.
 *
 * The list is fetched when Offline maps opens ([opened]) and it is a day old or missing. By itself
 * the app asks for it only while regions are on the phone, [STARTUP_DELAY] after the start and at
 * most once a day, on a network without a data cap: that is how regions find their updates, and a
 * phone with no region sends nothing the user did not ask for.
 */
class Regions(
    val catalog: RegionCatalog,
    val downloads: RegionDownloads,
    private val scope: CoroutineScope,
    /** The user's settings as stored ([to.pubky.maps.config.SettingsRepository.stored]). */
    private val settings: Flow<AppSettings>,
    val network: StateFlow<NetworkKind>,
    /** The app's folder on removable storage, or null when the phone has none (now). Reads the disk. */
    private val removable: () -> Path?,
    private val freeSpace: suspend (Path) -> Long?,
    /** The folder of the regions in the app's own storage. Reads the disk. */
    private val internal: () -> Path,
    private val startupDelay: Duration = STARTUP_DELAY,
    /** The regions' map files (style, sprite, glyphs, tiles) the map's resource provider answers from; null in tests. */
    val mapFiles: RegionMapFiles? = null,
    /** Fetches the boundaries file (the regions' polygons) and unpacks it; null where the map needs none (tests). */
    private val boundariesFile: BoundariesFile? = null,
) {
    /** How the boundaries file is fetched, kept and unpacked. */
    class BoundariesFile(
        val fileSystem: FileSystem,
        val fetch: suspend (url: String) -> ByteArray,
        val gunzip: (ByteArray) -> ByteArray,
    )

    private val _boundaries = MutableStateFlow<RegionBoundaries?>(null)

    /**
     * The regions' polygons of the list kept on the phone, to find the region of the map's centre;
     * null until they are read (or while the phone has none and no connection to fetch them).
     */
    val boundaries: StateFlow<RegionBoundaries?> = _boundaries.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** What the page says in a snackbar: a download that does not fit on the phone. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _hasRemovable = MutableStateFlow(false)

    /** Whether the phone has removable storage with a folder for the app, as last looked ([start], [opened]). */
    val hasRemovable: StateFlow<Boolean> = _hasRemovable.asStateFlow()

    private var started: Job? = null

    /** Reads what the phone kept, goes on with waiting downloads and keeps the regions up to date. */
    fun start() {
        if (started != null) return
        downloads.start()
        started =
            scope.launch {
                _hasRemovable.value = removable() != null
                catalog.load()
                launch { followUpdates() }
                launch { followPending() }
                launch { followBoundaries() }
                delay(startupDelay)
                downloads.awaitLoaded()
                if (downloads.state.value.installed
                        .isNotEmpty() && network.value == NetworkKind.Unmetered && catalog.isOlderThan()
                ) {
                    refresh()
                }
            }
    }

    /** Downloads still on their way take the files a newer list names, on any network (nothing is fetched by this). */
    private suspend fun followPending() {
        catalog.state.map { it.tree }.distinctUntilChanged().collect { tree ->
            if (tree == null) return@collect
            val waiting =
                downloads.state
                    .first { it.loaded }
                    .downloads
                    .map { it.id }
            downloads.followList(
                waiting.mapNotNull { id ->
                    tree[id]?.takeIf { it.downloadable }?.let { tree.packOf(it, external = false) }
                        ?: if (id == WORLD_ID) tree.worldPack() else null
                },
            )
        }
    }

    /** On a network without a data cap, the regions on the phone fetch the files a newer list names. */
    private suspend fun followUpdates() {
        combine(catalog.state.map { it.tree }.distinctUntilChanged(), network) { tree, kind -> tree to kind }.collect { (tree, kind) ->
            if (tree == null || kind != NetworkKind.Unmetered) return@collect
            val onPhone = downloads.state.first { it.loaded }
            val newer =
                onPhone.installed.mapNotNull { pack -> tree[pack.id]?.takeIf { it.downloadable }?.let { tree.packOf(it, pack.external) } } +
                    listOfNotNull(tree.worldPack()?.takeIf { onPhone.world != null })
            downloads.checkUpdates(newer)
        }
    }

    /**
     * Reads the boundaries file the list names, fetching it first when the phone does not have it
     * (any network: 0.6 MB for Europe, and the map's download chip needs it). Kept as
     * `boundaries-<sha256>.geojson.gz`, so a list with a new file fetches it once; the older one goes.
     */
    private suspend fun followBoundaries() {
        val io = boundariesFile ?: return
        combine(catalog.state.map { it.tree?.manifest?.boundaries }.distinctUntilChanged(), network, boundariesAgain) { file, kind, _ ->
            file to kind
        }.collectLatest { (file, kind) ->
            if (file == null || _boundaries.value?.let { boundariesSha == file.sha256 } == true) return@collectLatest
            var wait = BOUNDARIES_RETRY_FIRST
            repeat(BOUNDARIES_TRIES) {
                val parsed = readBoundaries(io, file, fetch = kind != NetworkKind.None)
                if (parsed != null) {
                    boundariesSha = file.sha256
                    _boundaries.value = parsed
                    return@collectLatest
                }
                // Without a network nothing is tried: the network's return starts this again.
                if (kind == NetworkKind.None) return@collectLatest
                delay(wait)
                wait = (wait * 2).coerceAtMost(BOUNDARIES_RETRY_MOST)
            }
            // Given up for now: the network's return, a new list or Offline maps opening tries again.
        }
    }

    /**
     * The boundaries [file] as kept on the phone, else fetched ([fetch]) from beside each address of
     * the Offline regions server list (a mirror, skipping another release of the same GitHub
     * repository), then from the address the list names, and kept; null when no copy checks out
     * (size and SHA-256).
     */
    private suspend fun readBoundaries(
        io: BoundariesFile,
        file: RegionFile,
        fetch: Boolean,
    ): RegionBoundaries? {
        val folder = internal()
        val kept = folder / "boundaries-${file.sha256}.geojson.gz"

        fun good(bytes: ByteArray) =
            bytes.size.toLong() == file.size && okio.ByteString
                .of(*bytes)
                .sha256()
                .hex() == file.sha256
        val onPhone =
            try {
                if (io.fileSystem.exists(kept)) io.fileSystem.read(kept) { readByteArray() }.takeIf(::good) else null
            } catch (_: okio.IOException) {
                null
            }
        val bytes =
            onPhone ?: if (!fetch) {
                null
            } else {
                val addresses = regionFileAddresses(settings.first().servers[Service.Regions].map { it.url }, file.url, file.name)
                addresses
                    .firstNotNullOfOrNull { url ->
                        try {
                            io.fetch(url).takeIf(::good)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }?.also { fetched -> keep(io, folder, kept, fetched) }
            }
        return bytes?.let { runCatching { RegionBoundaries.parse(io.gunzip(it).decodeToString()) }.getOrNull() }
    }

    /** Written beside it and moved: a write cut short never leaves a damaged file in its place; older copies go. */
    private fun keep(
        io: BoundariesFile,
        folder: Path,
        kept: Path,
        bytes: ByteArray,
    ) {
        try {
            io.fileSystem.createDirectories(folder)
            io.fileSystem
                .list(folder)
                .filter { it.name.startsWith("boundaries-") }
                .forEach { io.fileSystem.delete(it) }
            val part = folder / (kept.name + ".new")
            io.fileSystem.write(part) { write(bytes) }
            io.fileSystem.atomicMove(part, kept)
        } catch (_: okio.IOException) {
            // Not kept (a full disk): it is used for this run and fetched again at the next.
        }
    }

    private var boundariesSha: String? = null

    /** Counts up to make [followBoundaries] try again (Offline maps opened while the phone has no boundaries). */
    private val boundariesAgain = MutableStateFlow(0)

    private val _dismissedNotices = MutableStateFlow<Set<String>>(emptySet())

    /** The regions whose download chip the user swiped away: it stays away until the app starts again. */
    val dismissedNotices: StateFlow<Set<String>> = _dismissedNotices.asStateFlow()

    fun dismissNotice(id: String) {
        _dismissedNotices.value += id
    }

    /** Offline maps opened: the list is fetched when the phone has none or it is a day old. */
    fun opened() {
        scope.launch {
            _hasRemovable.value = removable() != null
            catalog.load()
            if (_boundaries.value == null) boundariesAgain.value++
            if (catalog.state.value.tree == null || catalog.isOlderThan()) refresh()
        }
    }

    /** Asks the servers of the "Offline regions" list for the list now. */
    fun refreshNow() {
        scope.launch { refresh() }
    }

    /** Loads or fetches the region catalog when the Transit layer turns on online so `.transit.pmtiles` can stream. */
    fun ensureCatalogForTransit() {
        scope.launch {
            catalog.load()
            if (network.value != NetworkKind.None && (catalog.state.value.tree == null || catalog.isOlderThan())) {
                refresh()
            }
        }
    }

    private suspend fun refresh() {
        if (network.value == NetworkKind.None && catalog.state.value.tree != null) return
        catalog.refresh(settings.first().servers[Service.Regions].map { it.url })
    }

    /** Downloads the region [id]; [anyNetwork]: also on mobile data while "Download on Wi-Fi only" is on. */
    fun download(
        id: String,
        anyNetwork: Boolean,
    ) {
        scope.launch { downloadAll(listOf(id), anyNetwork, name = null) }
    }

    /** Downloads every region under the heading [id] that is not on the phone or on its way. */
    fun downloadAllUnder(
        id: String,
        anyNetwork: Boolean,
    ) {
        scope.launch {
            val tree = catalog.state.value.tree ?: return@launch
            downloadAll(tree.downloadableUnder(id).map { it.id }, anyNetwork, name = tree[id]?.name)
        }
    }

    private suspend fun downloadAll(
        ids: List<String>,
        anyNetwork: Boolean,
        name: String?,
    ) {
        val tree = catalog.state.value.tree ?: return
        downloads.awaitLoaded()
        val state = downloads.state.value
        val onRemovable = settings.first().regionsOnRemovable && removable() != null
        val packs =
            ids
                .filter { state.installed(it) == null && state.download(it) == null }
                .mapNotNull { tree[it]?.takeIf { region -> region.downloadable } }
                .map { tree.packOf(it, onRemovable) }
        if (packs.isEmpty()) return
        // Several regions are checked together: starting some of them and then refusing the rest
        // would leave a country half downloaded without saying so.
        if (packs.size > 1) {
            val folder = (if (onRemovable) removable() else null) ?: internal()
            val needed = packs.sumOf { it.bytes }
            val free = freeSpace(folder)
            if (free != null && free < needed + RegionDownloads.ROOM_MARGIN) {
                _messages.emit(RegionDownloads.noRoomText(name ?: "This download", needed, free))
                return
            }
        }
        for (pack in packs) {
            val result = downloads.download(pack, tree.worldPack(), anyNetwork)
            if (result is StartResult.NoRoom) {
                _messages.emit(RegionDownloads.noRoomText(result.name, result.needed, result.free))
                return
            }
        }
    }

    /** Fetches the newer files of the region [id] that the list names (its row's Update). */
    fun update(
        id: String,
        anyNetwork: Boolean,
    ) {
        scope.launch {
            val tree = catalog.state.value.tree ?: return@launch
            val installed = downloads.state.value.installed(id) ?: return@launch
            val region = tree[id]?.takeIf { it.downloadable } ?: return@launch
            downloads.update(tree.packOf(region, installed.external), anyNetwork)
        }
    }

    /** [update] for every region on the phone that has one. */
    fun updateAll(anyNetwork: Boolean) {
        val tree = catalog.state.value.tree ?: return
        for (pack in downloads.state.value.installed) {
            if (updateBytes(pack, tree) != null) update(pack.id, anyNetwork)
        }
    }

    companion object {
        /**
         * The boundaries file is tried [BOUNDARIES_TRIES] times while the phone has a network, the
         * second after [BOUNDARIES_RETRY_FIRST], the wait doubling up to [BOUNDARIES_RETRY_MOST].
         */
        const val BOUNDARIES_TRIES = 6
        val BOUNDARIES_RETRY_FIRST: Duration = 30.seconds
        val BOUNDARIES_RETRY_MOST: Duration = 10.minutes

        /** After the map has started: the list of regions is nothing the first screen needs. */
        val STARTUP_DELAY: Duration = 30.seconds
    }
}

/** What an update of [pack] would fetch as [tree] names its region now; null when nothing changed or the region is gone. */
fun updateBytes(
    pack: RegionPack,
    tree: RegionTree,
): Long? {
    val region = tree[pack.id]?.takeIf { it.downloadable } ?: return null
    return changedFiles(pack, tree.packOf(region, pack.external)).sumOf { it.size }.takeIf { it > 0 }
}
