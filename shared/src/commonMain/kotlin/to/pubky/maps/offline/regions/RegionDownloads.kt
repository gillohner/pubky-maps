package to.pubky.maps.offline.regions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.BufferedSink
import okio.FileSystem
import okio.HashingSink
import okio.IOException
import okio.Path
import okio.blackholeSink
import okio.buffer
import okio.use
import to.pubky.maps.net.NetworkKind
import kotlin.concurrent.Volatile
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Why a download that is wanted does not run. */
enum class WaitReason {
    /** "Download on Wi-Fi only" holds it back on mobile data. */
    WiFi,

    /** The phone has no connection. */
    Connection,

    /** Another region downloads first: one at a time. */
    Turn,
}

sealed interface DownloadPhase {
    data class Waiting(
        val reason: WaitReason,
    ) : DownloadPhase

    data object Downloading : DownloadPhase

    data object Paused : DownloadPhase

    /** The file is on the phone and its SHA-256 is being compared with the manifest's. */
    data object Checking : DownloadPhase

    /** Gave up after [RegionDownloads.MAX_TRIES] tries, or at once where another try cannot help. */
    data class Failed(
        val reason: String,
    ) : DownloadPhase
}

/** A download as the list shows it. */
data class RegionDownload(
    val pack: RegionPack,
    val phase: DownloadPhase,
    /** The bytes of [pack] on the phone so far. */
    val doneBytes: Long,
    /** An update the app began by itself on Wi-Fi. */
    val auto: Boolean,
    /** Whether it may run on a network with a data cap, as the Wi-Fi switch and the user's "Download now" stand. */
    val meteredAllowed: Boolean = false,
    /** An update's files that were on the phone already: counted in [doneBytes], not fetched. */
    val keptBytes: Long = 0,
) {
    val id: String get() = pack.id

    /** What the download fetches in all, and what of it is on the phone: an update counts only its changed files. */
    val fetchBytes: Long get() = pack.bytes - keptBytes
    val fetchedBytes: Long get() = (doneBytes - keptBytes).coerceIn(0, fetchBytes)
}

data class RegionsState(
    /** False until what the phone kept was read. */
    val loaded: Boolean = false,
    /** The regions on the phone, by name. */
    val installed: List<RegionPack> = emptyList(),
    /** The world's map at the low zooms; null until it was downloaded with the first region. */
    val world: RegionPack? = null,
    /** The downloads in the order they run, the world pack's ([WORLD_ID]) among them. */
    val downloads: List<RegionDownload> = emptyList(),
) {
    /** What the regions and the world pack take on the phone. */
    val installedBytes: Long get() = installed.sumOf { it.bytes } + (world?.bytes ?: 0)

    fun download(id: String): RegionDownload? = downloads.firstOrNull { it.id == id }

    fun installed(id: String): RegionPack? = installed.firstOrNull { it.id == id }

    /** Whether a download fetches or checks a file right now. */
    val transferring: Boolean get() = downloads.any { it.phase is DownloadPhase.Downloading || it.phase is DownloadPhase.Checking }
}

/** How one request for a file ended. */
sealed interface FetchResult {
    /** The body was read to its end. */
    data object Done : FetchResult

    /**
     * This address does not have the file the manifest names: it is gone ([gone], a 404) or holds
     * another one (another size). The next address is tried.
     */
    data class Unavailable(
        val reason: String,
        val gone: Boolean = false,
    ) : FetchResult

    /** The server or the connection failed; what was read is kept, and the download goes on from there later. */
    data class Error(
        val reason: String,
    ) : FetchResult
}

/** Where a request's bytes go. */
interface PartSink {
    /** The server sent the file from its start although the request named an offset: what was kept is dropped. */
    suspend fun restart()

    suspend fun write(
        bytes: ByteArray,
        count: Int,
    )
}

/** Fetches a file of [size] bytes at [url] from byte [offset] on (an HTTP range request) into [sink]. */
fun interface RegionFetch {
    suspend fun fetch(
        url: String,
        offset: Long,
        size: Long,
        sink: PartSink,
    ): FetchResult
}

/** What [RegionDownloads.download] did. */
sealed interface StartResult {
    data object Started : StartResult

    /** The phone has less room than the download takes. */
    data class NoRoom(
        val name: String,
        val needed: Long,
        val free: Long,
    ) : StartResult

    /** No such region in the list, or it is on the phone or downloading already. */
    data object Nothing : StartResult
}

/**
 * The regions on the phone and their downloads.
 *
 * A download fetches a region's files one after the other into `<name>.part` beside their place,
 * going on from the bytes already there (an HTTP range request), so a pause, a lost connection or a
 * killed app costs nothing fetched. A complete file is taken only with the manifest's size and
 * SHA-256, then moved into place; the pack is on the phone once every file is. One region downloads
 * at a time. What waits is kept in [file]'s folder and goes on at the next start ([start]).
 *
 * A download runs when the phone has a connection and, while [wifiOnly] is on, only on a network
 * without a data cap, unless the user chose "Download now" for it. An update the app began by
 * itself ([checkUpdates]) only ever runs without a data cap. A try that fails is tried again after
 * [RETRY_DELAYS]; after [MAX_TRIES] tries in a row that fetched nothing the download shows as
 * failed. A try that ends because the connection went is not counted. Not enough room fails at
 * once, as trying again cannot help.
 *
 * A file is asked from each mirror first ([mirrors]: the manifest addresses of the server list, the
 * file beside each, skipping another release of the same GitHub repository) and then at the
 * manifest's own address; an address with another file (another size) or none is skipped.
 */
class RegionDownloads(
    private val fileSystem: FileSystem,
    /**
     * The folder for the regions in the app's own storage; the list of them is kept here. Asked for
     * on the first use, off the main thread (finding the folder reads the disk).
     */
    internalFolder: () -> Path,
    /** The app's folder on removable storage, or null when the phone has none (now). */
    private val external: () -> Path?,
    private val scope: CoroutineScope,
    private val fetch: RegionFetch,
    private val network: StateFlow<NetworkKind>,
    private val wifiOnly: StateFlow<Boolean>,
    /** The bytes free for the app in a folder's volume; null when the phone cannot say. */
    private val freeSpace: suspend (Path) -> Long? = { null },
    private val mirrors: () -> List<String> = { emptyList() },
) {
    private val internal by lazy(internalFolder)
    private val file by lazy { RegionsFile(fileSystem, internal.resolve(STATE_FILE)) }
    private val lock = Mutex()
    private val transfers = Mutex()

    private var world: RegionPack? = null
    private var installed: List<RegionPack> = emptyList()
    private var jobs: List<StoredDownload> = emptyList()

    /** The bytes on the phone of each download's files, the ones in place and the one coming in. */
    private val progress = mutableMapOf<String, Long>()
    private var active: Active? = null
    private var checking: String? = null

    /** The same for the download that runs, which its transfer writes while the others hold [lock]. */
    @Volatile
    private var liveBytes = 0L

    /** Addresses that sent a file whose SHA-256 was wrong, in this run: asked last from then on. */
    private val suspect = mutableSetOf<String>()

    /** The addresses each file's bytes came from, in this run. */
    private val sources = mutableMapOf<String, MutableSet<String>>()

    private class Active(
        val id: String,
        val job: Job,
    )

    private val _state = MutableStateFlow(RegionsState())
    val state: StateFlow<RegionsState> = _state.asStateFlow()

    private var started: Job? = null

    /**
     * Reads what the phone kept and goes on with the downloads that wait; then follows the network
     * and the Wi-Fi switch. Safe to call more than once.
     */
    fun start(): Job =
        started ?: scope
            .launch {
                lock.withLock {
                    val stored = file.read()
                    world = stored.world
                    installed = stored.installed
                    jobs = stored.downloads
                    for (job in jobs) progress[job.pack.id] = bytesOnPhone(job)
                    reconcile(loaded = true)
                }
                combine(network, wifiOnly) { _, _ -> }.collect { lock.withLock { reconcile() } }
            }.also { started = it }

    /** Waits until what the phone kept was read. */
    suspend fun awaitLoaded() {
        start()
        state.first { it.loaded }
    }

    /**
     * Starts downloading [pack], with the world pack [worldPack] behind it when the phone has none
     * yet. [anyNetwork]: also on mobile data while "Download on Wi-Fi only" is on. Refused with
     * [StartResult.NoRoom] when the phone has less room than the files take.
     */
    suspend fun download(
        pack: RegionPack,
        worldPack: RegionPack?,
        anyNetwork: Boolean,
    ): StartResult {
        awaitLoaded()
        val regionFolder = folder(pack.external)
        val free = regionFolder?.let { freeSpace(it) }
        val freeInternal = if (regionFolder == internal) free else freeSpace(internal)
        return lock.withLock {
            if (jobs.any { it.pack.id == pack.id } || installed.any { it.id == pack.id }) return@withLock StartResult.Nothing
            val newWorld = worldPack?.takeIf { world == null && jobs.none { job -> job.pack.id == it.id } }

            // What waits to be fetched to the same storage counts too: two downloads must not count the same room.
            fun waiting(onExternal: Boolean) =
                jobs
                    .filter { it.pack.external == onExternal && it.failed == null }
                    .sumOf { (it.pack.bytes - bytesOnPhone(it)).coerceAtLeast(0) }
            val needed = pack.bytes + waiting(pack.external) + if (pack.external) 0 else newWorld?.bytes ?: 0
            if (free != null && free < needed + ROOM_MARGIN) return@withLock StartResult.NoRoom(pack.name, needed, free)
            if (pack.external && newWorld != null && freeInternal != null) {
                val world = newWorld.bytes + waiting(false)
                if (freeInternal < world + ROOM_MARGIN) return@withLock StartResult.NoRoom(pack.name, world, freeInternal)
            }
            for (new in listOfNotNull(pack, newWorld)) {
                jobs = jobs + StoredDownload(new, anyNetwork = anyNetwork)
                progress[new.id] = 0
            }
            reviveWorld(anyNetwork)
            save()
            reconcile()
            StartResult.Started
        }
    }

    /**
     * Fetches the newer files of the region [pack] names (its row's Update): [pack] is what the
     * manifest names now. The files the phone already holds are not fetched again.
     */
    suspend fun update(
        pack: RegionPack,
        anyNetwork: Boolean,
    ) = queueUpdate(pack, auto = false, anyNetwork = anyNetwork)

    /**
     * The manifest changed or the network did: on a network without a data cap, begins the update
     * of every region on the phone whose files [newer] names with another SHA-256 (and of the world
     * pack). On another network nothing starts; the list shows "Update" for them.
     */
    suspend fun checkUpdates(newer: List<RegionPack>) {
        awaitLoaded()
        if (network.value != NetworkKind.Unmetered) return
        for (pack in newer) queueUpdate(pack, auto = true, anyNetwork = false)
    }

    private suspend fun queueUpdate(
        pack: RegionPack,
        auto: Boolean,
        anyNetwork: Boolean,
    ) {
        awaitLoaded()
        lock.withLock {
            val current = (if (pack.id == WORLD_ID) world else installed.firstOrNull { it.id == pack.id }) ?: return@withLock
            var waiting = jobs.firstOrNull { it.pack.id == pack.id }
            // An update queued from an older list fetches files that list named: a newer one takes its place.
            if (waiting != null && pack.built > waiting.pack.built) {
                stopActive(pack.id)
                jobs = jobs - waiting
                removeParts(waiting, alsoDone = false)
                waiting = null
            }
            // An update the app began and the user now asks for runs as the user's own.
            if (waiting != null) {
                if (!auto) {
                    jobs =
                        jobs.map {
                            if (it.pack.id == pack.id) it.copy(auto = false, anyNetwork = anyNetwork, paused = false, failed = null) else it
                        }
                }
            } else {
                val changed = changedFiles(current, pack)
                if (changed.isEmpty()) return@withLock
                val kept = pack.files.filter { it !in changed }
                val update = pack.copy(external = current.external)
                jobs =
                    jobs +
                    StoredDownload(update, anyNetwork = anyNetwork, auto = auto, done = kept.map { it.name }, kept = kept.sumOf { it.size })
                progress[pack.id] = kept.sumOf { it.size }
            }
            if (pack.id != WORLD_ID && !auto) reviveWorld(anyNetwork)
            save()
            reconcile()
        }
    }

    /**
     * A newer list names other files for regions still on their way to the phone (not installed):
     * their downloads take the newer files, keeping what was fetched of a file the newer list names
     * the same (name and SHA-256), so Try again fetches what is on the server now.
     */
    suspend fun followList(newer: List<RegionPack>) {
        awaitLoaded()
        lock.withLock {
            var changed = false
            for (pack in newer) {
                val job = jobs.firstOrNull { it.pack.id == pack.id } ?: continue
                val onPhone = installed.any { it.id == pack.id } || (pack.id == WORLD_ID && world != null)
                if (onPhone || pack.built <= job.pack.built) continue
                stopActive(pack.id)
                val same =
                    pack.files
                        .filter { file ->
                            job.pack.files.any { it.name == file.name && it.sha256 == file.sha256 }
                        }.map { it.name }
                val gone = job.pack.files.filter { it.name !in same }
                folder(job.pack.external)?.let { folder ->
                    for (file in gone) {
                        delete(folder.resolve(file.name + PART))
                        if (file.name in job.done) delete(folder.resolve(file.name))
                    }
                }
                val replaced =
                    job.copy(
                        pack = pack.copy(external = job.pack.external),
                        failed = null,
                        done = job.done.filter { it in same },
                    )
                jobs = jobs.map { if (it.pack.id == pack.id) replaced else it }
                progress[pack.id] = bytesOnPhone(replaced)
                changed = true
            }
            if (changed) {
                save()
                reconcile()
            }
        }
    }

    fun pause(id: String) = change(id) { it.copy(paused = true) }

    /** Goes on with a paused download; one that failed starts its tries again, and so does a failed world map. */
    fun resume(id: String) = change(id, reviveWorld = true) { it.copy(paused = false, failed = null) }

    /** "Download now": the download no longer waits for Wi-Fi. */
    fun downloadNow(id: String) = change(id, reviveWorld = true) { it.copy(anyNetwork = true, auto = false, paused = false, failed = null) }

    private fun change(
        id: String,
        reviveWorld: Boolean = false,
        change: (StoredDownload) -> StoredDownload,
    ) = scope.launch {
        lock.withLock {
            if (jobs.none { it.pack.id == id }) return@withLock
            jobs = jobs.map { if (it.pack.id == id) change(it) else it }
            if (reviveWorld) reviveWorld(jobs.first { it.pack.id == id }.anyNetwork)
            save()
            reconcile()
        }
    }

    /**
     * The world map downloads out of sight, so it has no Try again of its own: whatever the user does
     * to a region (download, resume, update) starts a failed or paused world map's tries again too.
     */
    private fun reviveWorld(anyNetwork: Boolean) {
        jobs =
            jobs.map {
                if (it.pack.id == WORLD_ID && (it.failed != null || it.paused)) {
                    it.copy(failed = null, paused = false, anyNetwork = it.anyNetwork || anyNetwork)
                } else {
                    it
                }
            }
    }

    /**
     * Stops the download of [id] and removes what it fetched. An update's files already in place
     * stay: they are the region's newer files.
     */
    fun cancel(id: String) =
        scope.launch {
            lock.withLock {
                val job = jobs.firstOrNull { it.pack.id == id } ?: return@withLock
                stopActive(id)
                jobs = jobs - job
                progress.remove(id)
                removeParts(job, alsoDone = installed.none { it.id == id } && id != WORLD_ID)
                dropLonelyWorld()
                save()
                reconcile()
            }
        }

    /** Deletes the region [id] from the phone, and its update if one runs. */
    fun delete(id: String) =
        scope.launch {
            lock.withLock {
                val pack = installed.firstOrNull { it.id == id } ?: return@withLock
                jobs.firstOrNull { it.pack.id == id }?.let { job ->
                    stopActive(id)
                    jobs = jobs - job
                    progress.remove(id)
                    removeParts(job, alsoDone = true)
                }
                installed = installed - pack
                removeFiles(pack)
                dropLonelyWorld()
                save()
                reconcile()
            }
        }

    /** The world pack is the map around the regions: with no region on the phone or on its way, it goes too. */
    private suspend fun dropLonelyWorld() {
        if (installed.isNotEmpty() || jobs.any { it.pack.id != WORLD_ID }) return
        jobs.firstOrNull { it.pack.id == WORLD_ID }?.let { job ->
            stopActive(WORLD_ID)
            jobs = jobs - job
            progress.remove(WORLD_ID)
            removeParts(job, alsoDone = true)
        }
        world?.let(::removeFiles)
        world = null
    }

    private fun removeFiles(pack: RegionPack) {
        val folder = folder(pack.external) ?: return
        for (file in pack.files) delete(folder.resolve(file.name))
    }

    private fun removeParts(
        job: StoredDownload,
        alsoDone: Boolean,
    ) {
        val folder = folder(job.pack.external) ?: return
        for (file in job.pack.files) {
            delete(folder.resolve(file.name + PART))
            if (alsoDone && file.name in job.done) delete(folder.resolve(file.name))
        }
    }

    private fun delete(path: Path) {
        try {
            fileSystem.delete(path, mustExist = false)
        } catch (_: IOException) {
            // Still there (removable storage that is gone): nothing more to do about it.
        }
    }

    /**
     * The path of [file] of [pack] on the phone, for whoever reads the packs; null while the
     * removable storage the pack is on is not in the phone. Reads the disk (finding the app's folders
     * does): call it off the main thread.
     */
    fun pathOf(
        pack: RegionPack,
        file: PackFile,
    ): Path? = folder(pack.external)?.resolve(file.name)

    /** The folder of the packs kept in the app's own storage, or on removable storage (null while it is out). */
    private fun folder(onExternal: Boolean): Path? = if (onExternal) external() else internal

    private fun allowed(job: StoredDownload): Boolean =
        when (network.value) {
            NetworkKind.None -> false
            NetworkKind.Unmetered -> true
            NetworkKind.Metered -> job.anyNetwork || (!job.auto && !wifiOnly.value)
        }

    private fun runnable(job: StoredDownload): Boolean = !job.paused && job.failed == null && allowed(job)

    /**
     * Makes the download that should run the one that runs, and publishes the state. Called with
     * [lock] held after every change.
     */
    private suspend fun reconcile(loaded: Boolean = true) {
        val next = jobs.firstOrNull(::runnable)
        val running = active
        if (running != null && running.id != next?.pack?.id) stopActive(running.id)
        if (active == null && next != null) {
            val id = next.pack.id
            liveBytes = progress[id] ?: 0
            active = Active(id, scope.launch { transfer(id) })
        }
        publish(loaded)
    }

    /** Stops the running transfer when it is [id]'s and waits until it has let go of its file. */
    private suspend fun stopActive(id: String) {
        val running = active?.takeIf { it.id == id } ?: return
        active = null
        if (checking == id) checking = null
        running.job.cancel()
        // The transfer holds [transfers] while it writes: taking it once means the file is closed.
        transfers.withLock { }
        jobs.firstOrNull { it.pack.id == id }?.let { progress[id] = bytesOnPhone(it) }
    }

    private fun publish(loaded: Boolean = true) {
        _state.value =
            RegionsState(
                loaded = loaded,
                installed = installed.sortedBy { RegionTree.sortKey(it.name) },
                world = world,
                downloads =
                    jobs.map {
                        val bytes = if (active?.id == it.pack.id) liveBytes else progress[it.pack.id] ?: 0
                        RegionDownload(it.pack, phaseOf(it), bytes, it.auto, it.anyNetwork || (!it.auto && !wifiOnly.value), it.kept)
                    },
            )
    }

    private fun phaseOf(job: StoredDownload): DownloadPhase =
        when {
            job.failed != null -> DownloadPhase.Failed(job.failed)
            job.paused -> DownloadPhase.Paused
            !allowed(job) -> DownloadPhase.Waiting(if (network.value == NetworkKind.None) WaitReason.Connection else WaitReason.WiFi)
            active?.id != job.pack.id -> DownloadPhase.Waiting(WaitReason.Turn)
            checking == job.pack.id -> DownloadPhase.Checking
            else -> DownloadPhase.Downloading
        }

    private fun save() {
        file.write(StoredRegions(world = world, installed = installed, downloads = jobs))
    }

    private fun bytesOnPhone(job: StoredDownload): Long {
        val folder = folder(job.pack.external) ?: return 0
        return job.pack.files.sumOf { file ->
            if (file.name in job.done) file.size else sizeOf(folder.resolve(file.name + PART)).coerceAtMost(file.size)
        }
    }

    private fun sizeOf(path: Path): Long =
        try {
            fileSystem.metadataOrNull(path)?.size ?: 0
        } catch (_: IOException) {
            0
        }

    private class TransferFailed(
        val reason: String,
        /** Another try cannot help. */
        val final: Boolean = false,
    ) : Exception(reason)

    /** The tries of one download, until it is on the phone, fails for good or is stopped. */
    private suspend fun transfer(id: String) {
        val mine = coroutineContext.job
        try {
            transfers.withLock {
                var failures = 0
                while (true) {
                    val before = liveBytes
                    val failure = attempt(id) ?: break
                    // What the failed try fetched shows while the download waits for its next one.
                    lock.withLock { if (active?.id == id) publish() }
                    // The network's state can arrive a moment after the request that it failed.
                    delay(SETTLE)
                    if (network.value == NetworkKind.None && !failure.final) break
                    // Only tries in a row that fetched nothing count.
                    failures = if (liveBytes > before) 0 else failures + 1
                    if (failure.final || failures >= MAX_TRIES) {
                        lock.withLock {
                            jobs = jobs.map { if (it.pack.id == id) it.copy(failed = failure.reason) else it }
                            save()
                        }
                        break
                    }
                    delay(RETRY_DELAYS[(failures - 1).coerceIn(0, RETRY_DELAYS.lastIndex)])
                }
            }
        } finally {
            // Not when it was stopped: whoever stopped it has already set what runs next.
            withContext(NonCancellable) {
                lock.withLock {
                    if (active?.job === mine) {
                        active = null
                        if (checking == id) checking = null
                        jobs.firstOrNull { it.pack.id == id }?.let { progress[id] = bytesOnPhone(it) }
                        reconcile()
                    }
                }
            }
        }
    }

    /** One try of [id]'s download; why it failed, or null when the pack is on the phone. */
    private suspend fun attempt(id: String): TransferFailed? =
        try {
            fetchFiles(id)
            null
        } catch (e: TransferFailed) {
            e
        } catch (e: IOException) {
            TransferFailed(storageText(e))
        } catch (e: PartWriteException) {
            TransferFailed(storageText(e.cause))
        }

    private fun storageText(e: Throwable?): String = "The phone could not store the download: ${e?.message ?: "unknown error"}"

    /** One try: fetches, checks and puts in place every file [id]'s download still lacks, then the pack. */
    private suspend fun fetchFiles(id: String) {
        val job = lock.withLock { jobs.firstOrNull { it.pack.id == id } } ?: return
        val pack = job.pack
        val folder =
            folder(pack.external)
                ?: throw TransferFailed("The storage ${pack.name} is kept on is not in the phone.", final = true)
        fileSystem.createDirectories(folder)
        val missing = pack.files.filter { it.name !in job.done }
        val lacking = missing.sumOf { (it.size - sizeOf(folder.resolve(it.name + PART))).coerceAtLeast(0) }
        val free = freeSpace(folder)
        if (free != null && free < lacking + ROOM_MARGIN) {
            throw TransferFailed(noRoomText(pack.name, lacking, free), final = true)
        }
        var done = pack.files.filter { it.name in job.done }.sumOf { it.size }
        for (packFile in missing) {
            val part = folder.resolve(packFile.name + PART)
            val target = folder.resolve(packFile.name)
            // Moved into place just before the app died, but not recorded: taken once it checks out.
            if (sizeOf(part) == 0L && sizeOf(target) == packFile.size && sha256Of(target) == packFile.sha256) {
                done += packFile.size
                record(id, packFile, folder, done)
                continue
            }
            if (sizeOf(part) > packFile.size) fileSystem.delete(part, mustExist = false)
            if (sizeOf(part) < packFile.size) fetchFile(id, packFile, part, done)
            setChecking(id, true)
            val sha256 = sha256Of(part)
            setChecking(id, false)
            if (sha256 != packFile.sha256) {
                fileSystem.delete(part, mustExist = false)
                liveBytes = done
                sources.remove(packFile.name)?.let(suspect::addAll)
                throw TransferFailed("The downloaded file was damaged.")
            }
            sources.remove(packFile.name)
            done += packFile.size
            // The move and its record go together: a pause or cancel between them would leave a file
            // in place that no record names. [lock] first, while a stop can still cancel the wait: a
            // stop holds it while it waits for this try to end, so waiting for it in NonCancellable
            // would wait for each other. Once it is held no stop can begin.
            lock.withLock {
                withContext(NonCancellable) {
                    fileSystem.atomicMove(part, target)
                    recordLocked(id, packFile, folder, done)
                }
            }
        }
        lock.withLock {
            val finished = jobs.firstOrNull { it.pack.id == id } ?: return@withLock
            jobs = jobs - finished
            progress.remove(id)
            val before = if (id == WORLD_ID) world else installed.firstOrNull { it.id == id }
            // A kind of file the newer list no longer has (land cover, after the switch to another schema) goes.
            before?.files?.filter { old -> pack.files.none { it.name == old.name } }?.forEach { delete(folder.resolve(it.name)) }
            if (id == WORLD_ID) world = pack else installed = installed.filterNot { it.id == id } + pack
            save()
            publish()
        }
    }

    /** [packFile] of [id]'s download is in place: the download and, for an update, the region's record name it. */
    private suspend fun record(
        id: String,
        packFile: PackFile,
        folder: Path,
        done: Long,
    ) = lock.withLock { recordLocked(id, packFile, folder, done) }

    /** [record] with [lock] held by the caller. */
    private fun recordLocked(
        id: String,
        packFile: PackFile,
        folder: Path,
        done: Long,
    ) {
        jobs = jobs.map { if (it.pack.id == id) it.copy(done = it.done + packFile.name) else it }
        // An update's file replaces the one on the phone right away: the region's record names it.
        val current = if (id == WORLD_ID) world else installed.firstOrNull { it.id == id }
        val replaced = current?.files?.firstOrNull { it.kind == packFile.kind }
        if (replaced != null && replaced.name != packFile.name) delete(folder.resolve(replaced.name))
        installed = installed.map { if (it.id == id) it.withFile(packFile) else it }
        if (id == WORLD_ID) world = world?.withFile(packFile)
        liveBytes = done
        save()
        publish()
    }

    /** Fetches the rest of [packFile] into [part], from the first address that has it. */
    private suspend fun fetchFile(
        id: String,
        packFile: PackFile,
        part: Path,
        doneBefore: Long,
    ) {
        val all = regionFileAddresses(mirrors(), packFile.url, packFile.name)
        // An address that sent a damaged file is asked only after the others.
        val addresses = all.filterNot { it in suspect } + all.filter { it in suspect }
        var last: FetchResult = FetchResult.Unavailable("No server has the file.", gone = true)
        var allGone = true
        for (address in addresses) {
            val sink = FilePartSink(part) { size -> report(id, doneBefore + size) }
            val had = sizeOf(part)
            val result =
                try {
                    fetch.fetch(address, had, packFile.size, sink)
                } finally {
                    sink.close()
                }
            val has = sizeOf(part)
            if (has != had) sources.getOrPut(packFile.name) { mutableSetOf() } += address
            liveBytes = doneBefore + has.coerceAtMost(packFile.size)
            when (result) {
                FetchResult.Done -> {
                    if (sizeOf(part) == packFile.size) return
                    throw TransferFailed("The connection was lost.")
                }

                is FetchResult.Unavailable -> {
                    allGone = allGone && result.gone
                }

                is FetchResult.Error -> {
                    allGone = false
                }
            }
            last = result
        }
        when (last) {
            is FetchResult.Unavailable -> throw TransferFailed(if (allGone) "The file is no longer on the server." else last.reason)
            is FetchResult.Error -> throw TransferFailed(last.reason)
            FetchResult.Done -> Unit
        }
    }

    private var reported = 0L

    /** Publishes a download's progress every [REPORT_EVERY] bytes. */
    private fun report(
        id: String,
        bytes: Long,
    ) {
        liveBytes = bytes
        if (bytes - reported in 0 until REPORT_EVERY) return
        reported = bytes
        scope.launch { lock.withLock { if (active?.id == id) publish() } }
    }

    private suspend fun setChecking(
        id: String,
        on: Boolean,
    ) = lock.withLock {
        if (active?.id != id) return@withLock
        checking = if (on) id else null
        publish()
    }

    private suspend fun sha256Of(path: Path): String {
        val hashing = HashingSink.sha256(blackholeSink())
        fileSystem.source(path).use { source ->
            val buffer = okio.Buffer()
            while (true) {
                coroutineContext.ensureActive()
                val read = source.read(buffer, HASH_CHUNK)
                if (read < 0) break
                hashing.write(buffer, read)
            }
        }
        return hashing.hash.hex()
    }

    /** Appends to a part file; [onSize] hears the file's size after each write. */
    private inner class FilePartSink(
        private val part: Path,
        private val onSize: (Long) -> Unit,
    ) : PartSink {
        private var sink: BufferedSink? = null
        private var size = sizeOf(part)

        override suspend fun restart() {
            close()
            fileSystem.delete(part, mustExist = false)
            size = 0
            onSize(0)
        }

        override suspend fun write(
            bytes: ByteArray,
            count: Int,
        ) {
            coroutineContext.ensureActive()
            try {
                val out = sink ?: fileSystem.appendingSink(part).buffer().also { sink = it }
                out.write(bytes, 0, count)
            } catch (e: IOException) {
                throw PartWriteException(e)
            }
            size += count
            onSize(size)
        }

        fun close() {
            try {
                sink?.close()
            } finally {
                sink = null
            }
        }
    }

    companion object {
        const val MAX_TRIES = 3
        internal const val STATE_FILE = "regions.json"
        internal const val PART = ".part"

        /** Room left on the phone beyond a download, so it does not fill the phone to the last byte. */
        const val ROOM_MARGIN: Long = 20_000_000
        private const val REPORT_EVERY: Long = 512 * 1024
        private const val HASH_CHUNK: Long = 256 * 1024

        /** The waits before the second and the third try. */
        val RETRY_DELAYS: List<Duration> = listOf(5.seconds, 20.seconds)
        private val SETTLE: Duration = 2.seconds

        fun noRoomText(
            name: String,
            needed: Long,
            free: Long,
        ): String = "$name needs ${formatRegionSize(needed)}, and this phone has ${formatRegionSize(free)} free."
    }
}

/**
 * The phone could not write a downloaded file (a full disk, storage that went): not the server's
 * fault, so a fetch passes it on instead of calling it a lost connection.
 */
class PartWriteException(
    override val cause: IOException,
) : Exception(cause.message, cause)

/**
 * Where a mirror at [listUrl] (an address of the Offline regions list) keeps the file [name]: beside
 * the list. Null for an address with no path to put the name beside, or not over https (or http to
 * the phone itself, which the server list allows).
 */
internal fun mirrorAddress(
    listUrl: String,
    name: String,
): String? {
    val secure = listUrl.startsWith("https://") || listUrl.startsWith("http://127.0.0.1") || listUrl.startsWith("http://localhost")
    val path = listUrl.substringAfter("://", "")
    if (!secure || '/' !in path) return null
    return listUrl.substringBeforeLast('/') + "/" + name
}

/**
 * Addresses to try for a region file ([fileUrl], named [fileName]): beside each mirror in [mirrors]
 * first (skipping a mirror in another release of the same GitHub repository as [fileUrl], which
 * cannot hold a carried release's asset), then [fileUrl] itself.
 */
internal fun regionFileAddresses(
    mirrors: List<String>,
    fileUrl: String,
    fileName: String,
): List<String> = (mirrors.mapNotNull { mirror -> mirrorAddressFor(mirror, fileUrl, fileName) } + fileUrl).distinct()

private fun mirrorAddressFor(
    listUrl: String,
    fileUrl: String,
    fileName: String,
): String? {
    val beside = mirrorAddress(listUrl, fileName) ?: return null
    val listRelease = githubReleaseOf(listUrl)
    val fileRelease = githubReleaseOf(fileUrl)
    if (listRelease != null && fileRelease != null && listRelease.repo == fileRelease.repo && listRelease.release != fileRelease.release) {
        return null
    }
    return beside
}

private data class GitHubRelease(
    val repo: String,
    val release: String,
)

private fun githubReleaseOf(url: String): GitHubRelease? {
    if (!url.startsWith("https://", ignoreCase = true)) return null
    val withoutQuery = url.substring("https://".length).substringBefore('?').substringBefore('#')
    val segments = withoutQuery.split('/')
    if (segments.size < 7 || !segments[0].equals("github.com", ignoreCase = true)) return null
    val owner = segments[1]
    val repo = segments[2]
    if (owner.isEmpty() || repo.isEmpty() || segments[3] != "releases") return null
    val release =
        when {
            segments.size == 7 && segments[4] == "latest" && segments[5] == "download" -> {
                "latest"
            }

            segments[4] == "download" -> {
                val tag = segments.subList(5, segments.size - 1).joinToString("/")
                if (tag.isEmpty()) return null
                "tag:$tag"
            }

            else -> {
                return null
            }
        }
    return GitHubRelease(repo = "${owner.lowercase()}/${repo.lowercase()}", release = release)
}

private fun RegionPack.withFile(file: PackFile): RegionPack = copy(files = files.filterNot { it.kind == file.kind } + file)

/** "4.6 MB", "312 MB", "1.2 GB": decimal units as Android's storage screens, never broken between number and unit. */
fun formatRegionSize(bytes: Long): String {
    val megabytes = bytes / 1_000_000.0
    return when {
        bytes >= 999_500_000 -> {
            val tenths = (bytes + 50_000_000) / 100_000_000
            "${tenths / 10}.${tenths % 10}\u00A0GB"
        }

        megabytes >= 9.95 -> {
            "${(bytes + 500_000) / 1_000_000}\u00A0MB"
        }

        else -> {
            val tenths = (bytes + 50_000) / 100_000
            "${tenths / 10}.${tenths % 10}\u00A0MB"
        }
    }
}
