package to.pubky.maps.config

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Reads a bundled text asset under `assets/` (decompressing `.gz` if needed); null when
 * unavailable on the current platform or test environment.
 */
internal expect fun readBundledAssetText(path: String): String?

/**
 * Streams a bundled text asset under `assets/` line by line (decompressing `.gz` if needed) and
 * returns true once the whole file has been read. Returns false when unavailable or corrupt.
 */
internal expect fun readBundledAssetLines(
    path: String,
    onLine: (String) -> Unit,
): Boolean

/** Whether any bundled asset opener has been registered for this process. */
internal expect fun hasBundledAssets(): Boolean

/** Registers the platform asset opener (`context.assets.open` on Android, fixture lookup in tests). */
expect fun registerBundledAssets(opener: (String) -> ByteArray?)

/**
 * Single-flight loader for bundled read-only lookup tables. Acquires the current entry's [Mutex]
 * strictly inside [withContext] on [io] so cancelling a caller or abandoning a test dispatcher while
 * a load runs on [io] still unlocks it on [io] instead of deadlocking future callers, and
 * [clearForTest] swaps in a fresh [Mutex] in case a dropped test dispatcher itself holds [io].
 */
internal class BundledAssetLoader<T : Any>(
    private val assetPath: String,
    private val parse: (String) -> T?,
) {
    private class Entry<T>(
        val generation: Int = 0,
        val value: T? = null,
        val loadMutex: Mutex = Mutex(),
    )

    private val state = MutableStateFlow(Entry<T>())
    private val _version = MutableStateFlow(0)

    val version: StateFlow<Int> = _version.asStateFlow()

    val isLoaded: Boolean get() = state.value.value != null

    fun current(): T? = state.value.value

    private fun publish(
        expectedGen: Int,
        parsed: T,
    ) {
        while (true) {
            val cur = state.value
            if (cur.generation != expectedGen || cur.value != null) return
            if (state.compareAndSet(cur, Entry(expectedGen, parsed, cur.loadMutex))) {
                _version.update { it + 1 }
                return
            }
        }
    }

    fun getOrLoadSync(): T? {
        state.value.value?.let { return it }
        val expectedGen = state.value.generation
        val parsed = readBundledAssetText(assetPath)?.let(parse) ?: return null
        publish(expectedGen, parsed)
        return state.value.value ?: parsed
    }

    suspend fun ensureLoaded(io: CoroutineDispatcher = Dispatchers.IO) {
        if (state.value.value != null) return
        withContext(io) {
            while (true) {
                val cur = state.value
                if (cur.value != null) return@withContext
                cur.loadMutex.withLock {
                    val latest = state.value
                    if (latest.value != null) return@withContext
                    if (latest.generation != cur.generation) return@withLock
                    currentCoroutineContext().ensureActive()
                    val parsed = readBundledAssetText(assetPath)?.let(parse) ?: return@withContext
                    publish(latest.generation, parsed)
                    return@withContext
                }
            }
        }
    }

    @TestOnlyReset
    fun clearForTest() {
        state.update { Entry(generation = it.generation + 1, value = null, loadMutex = Mutex()) }
    }
}
