package to.pubky.maps.offline.regions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.FileSystem
import okio.IOException
import okio.Path
import to.pubky.maps.update.SignatureVerifier
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** What the phone knows of the regions that can be downloaded. */
data class CatalogState(
    /** False until the kept manifest was read from the phone ([RegionCatalog.load]). */
    val loaded: Boolean = false,
    /** The last manifest that was fetched and verified, with its tree; null while the phone has none. */
    val tree: RegionTree? = null,
    val refreshing: Boolean = false,
    /** Why the last [RegionCatalog.refresh] brought no manifest, in words for the user; null when it did. */
    val problem: String? = null,
)

/**
 * The list of regions: fetched from the "Offline regions" server list, taken only when signed with
 * one of [trustedKeys], and kept on the phone as fetched ([file], the signed file), so the list
 * shows without a connection and is checked again each time it is read.
 *
 * [refresh] asks every server of the list and takes the newest manifest any of them has, so a stale
 * mirror early in the list cannot hide a newer build; one older than the manifest kept is not taken
 * (a server cannot roll the list back). [fetch] gets one address' bytes and throws when it cannot.
 */
class RegionCatalog(
    private val fileSystem: FileSystem,
    /** Where the signed file is kept; asked for on the first use, off the main thread. */
    keptFile: () -> Path,
    private val fetch: suspend (url: String) -> ByteArray,
    /** The Ed25519 public keys a list may be signed with; asked for at each read, off the main thread. */
    private val trustedKeys: () -> List<ByteArray>,
    private val verifier: SignatureVerifier,
    private val clock: Clock = Clock.System,
    private val allowLocalHttp: Boolean = false,
) {
    private val _state = MutableStateFlow(CatalogState())
    val state: StateFlow<CatalogState> = _state.asStateFlow()

    private val file by lazy(keptFile)
    private val mutex = Mutex()
    private var checkedAt: Instant? = null

    /** Reads the kept manifest; a kept file that no longer verifies (a key that changed) is ignored. */
    suspend fun load() =
        mutex.withLock {
            if (_state.value.loaded) return@withLock
            val kept =
                try {
                    if (fileSystem.exists(file)) fileSystem.read(file) { readByteArray() } else null
                } catch (_: IOException) {
                    null
                }
            val manifest = kept?.let { read(it) as? ManifestReadResult.Valid }?.manifest
            checkedAt = readCheckedAt()
            _state.update { it.copy(loaded = true, tree = manifest?.let(::RegionTree)) }
        }

    /** Whether the list was last asked for more than [age] ago, or never. */
    suspend fun isOlderThan(age: Duration = REFRESH_AFTER): Boolean {
        load()
        val checked = checkedAt ?: return true
        val now = clock.now()
        // A check in the future means the clock was moved back: ask again.
        return checked > now || now - checked >= age
    }

    /**
     * Asks the servers at [urls] for the manifest and keeps the newest valid one, when it is newer
     * than the one kept. True when a server answered with a valid manifest (also an unchanged one).
     */
    suspend fun refresh(urls: List<String>): Boolean {
        load()
        return mutex.withLock {
            _state.update { it.copy(refreshing = true) }
            var newest: RegionManifest? = null
            var newestFile: ByteArray? = null
            var refusal: ManifestProblem? = null
            try {
                for (url in urls) {
                    val bytes =
                        try {
                            fetch(url)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            continue
                        }
                    when (val result = read(bytes)) {
                        is ManifestReadResult.Valid -> {
                            if (newest == null || result.manifest.built > newest.built) {
                                newest = result.manifest
                                newestFile = bytes
                            }
                        }

                        is ManifestReadResult.Invalid -> {
                            refusal = refusal ?: result.problem
                        }
                    }
                }
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
            val kept = _state.value.tree?.manifest
            if (newest != null && newestFile != null) {
                checkedAt = clock.now().also(::writeCheckedAt)
                if (kept == null || newest.built > kept.built) {
                    write(newestFile)
                    _state.update { it.copy(tree = RegionTree(newest), problem = null) }
                } else {
                    _state.update { it.copy(problem = null) }
                }
                true
            } else {
                val problem = refusal?.message ?: "The list of regions could not be fetched. Check your connection."
                _state.update { it.copy(problem = problem) }
                false
            }
        }
    }

    private fun read(bytes: ByteArray): ManifestReadResult = readSignedManifest(bytes, trustedKeys(), verifier, allowLocalHttp)

    /** Written beside the file and moved over it, so a write cut short never leaves half a manifest. */
    private fun write(bytes: ByteArray) {
        try {
            file.parent?.let(fileSystem::createDirectories)
            val temporary = file.resolveSibling(file.name + ".new")
            fileSystem.write(temporary) { write(bytes) }
            fileSystem.atomicMove(temporary, file)
        } catch (_: IOException) {
            // Not kept (a full disk): the list still shows for this run and is fetched again at the next.
        }
    }

    private val checkedFile: Path get() = file.resolveSibling(file.name + ".checked")

    private fun readCheckedAt(): Instant? =
        try {
            if (fileSystem.exists(checkedFile)) {
                fileSystem
                    .read(checkedFile) { readUtf8() }
                    .trim()
                    .toLongOrNull()
                    ?.let(Instant::fromEpochMilliseconds)
            } else {
                null
            }
        } catch (_: IOException) {
            null
        }

    private fun writeCheckedAt(at: Instant) {
        try {
            file.parent?.let(fileSystem::createDirectories)
            fileSystem.write(checkedFile) { writeUtf8(at.toEpochMilliseconds().toString()) }
        } catch (_: IOException) {
            // The list is then asked for again at the next start.
        }
    }

    companion object {
        /** The list is asked for by itself at most once a day. */
        val REFRESH_AFTER: Duration = 1.days
    }
}

private fun Path.resolveSibling(name: String): Path = parent?.resolve(name) ?: throw IllegalArgumentException("$this has no folder")

/**
 * A manifest as a tree: each region's parts by name, and its way up to its continent. A manifest
 * lists every parent before its parts ([readSignedManifest] refuses another), so the tree has no loop.
 */
class RegionTree(
    val manifest: RegionManifest,
) {
    private val byId = manifest.regions.associateBy { it.id }
    private val children = manifest.regions.groupBy { it.parent }.mapValues { (_, parts) -> parts.sortedBy { sortKey(it.name) } }

    /** The continents. */
    val roots: List<ManifestRegion> get() = partsOf(null)

    operator fun get(id: String): ManifestRegion? = byId[id]

    /** The parts of the region [id] (the continents for null), by name. */
    fun partsOf(id: String?): List<ManifestRegion> = children[id].orEmpty()

    /** Every region under [id] that can be downloaded, at any depth; the region itself when it can. */
    fun downloadableUnder(id: String): List<ManifestRegion> {
        val region = byId[id] ?: return emptyList()
        if (region.downloadable) return listOf(region)
        return partsOf(id).flatMap { downloadableUnder(it.id) }
    }

    /** The names of the regions [id] is a part of, the nearest first ("Baden-Württemberg", "Germany", "Europe"). */
    fun ancestors(id: String): List<String> {
        val names = mutableListOf<String>()
        var parent = byId[id]?.parent
        while (parent != null) {
            val region = byId[parent] ?: break
            names += region.name
            parent = region.parent
        }
        return names
    }

    /**
     * The regions with a word in their name that starts with each word of [query] ("ba wü" finds
     * Baden-Württemberg), those whose name starts with the first word first, then by name; headings
     * too, so "Germany" finds the country's page. Letters match without their accents and whatever
     * their case. A blank query finds nothing.
     */
    fun search(
        query: String,
        limit: Int = 50,
    ): List<ManifestRegion> {
        val words = wordsOf(query)
        if (words.isEmpty()) return emptyList()
        val first = words.first()
        return manifest.regions
            .asSequence()
            .map { it to sortKey(it.name) }
            .filter { (_, name) -> wordsOf(name).let { parts -> words.all { word -> parts.any { it.startsWith(word) } } } }
            .sortedWith(compareBy({ (_, name) -> if (name.startsWith(first)) 0 else 1 }, { (_, name) -> name }))
            .map { it.first }
            .take(limit)
            .toList()
    }

    companion object {
        /** The words of [text] as [sortKey] writes them: "Baden-Württemberg" is "baden" and "wurttemberg". */
        private fun wordsOf(text: String): List<String> = sortKey(text).split(NOT_LETTER).filter { it.isNotEmpty() }

        private val NOT_LETTER = Regex("[^\\p{L}\\p{N}]+")

        /** [text] in lower case without accents, as names are compared and ordered. */
        internal fun sortKey(text: String): String =
            buildString(text.length) {
                for (char in text.lowercase()) UNACCENTED[char]?.let(::append) ?: append(char)
            }.trim()

        /** The accented letters of the regions' names (Latin), each as the letters it is typed as. */
        private val UNACCENTED: Map<Char, String> =
            buildMap {
                fun put(
                    letters: String,
                    plain: String,
                ) = letters.forEach { put(it, plain) }
                put("àáâãäåāăą", "a")
                put("çćĉċč", "c")
                put("ďđ", "d")
                put("èéêëēĕėęě", "e")
                put("ĝğġģ", "g")
                put("ìíîïĩīĭįı", "i")
                put("ľĺļł", "l")
                put("ñńņň", "n")
                put("òóôõöōŏőø", "o")
                put("ŕŗř", "r")
                put("śŝşšș", "s")
                put("ţťț", "t")
                put("ùúûüũūŭůűų", "u")
                put("ýÿ", "y")
                put("źżž", "z")
                put("ß", "ss")
                put("æ", "ae")
                put("œ", "oe")
            }
    }
}
