@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.config

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.SwissCantons
import to.pubky.maps.routing.EmissionZoneStore
import to.pubky.maps.search.CategoryPresets
import to.pubky.maps.search.CountryLanguages
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private fun readHostTestAsset(path: String): ByteArray? {
    val file =
        listOf(
            "../androidApp/src/main/assets/$path".toPath(),
            "androidApp/src/main/assets/$path".toPath(),
            "src/main/assets/$path".toPath(),
        ).firstOrNull { FileSystem.SYSTEM.exists(it) } ?: return null
    return FileSystem.SYSTEM.read(file) { readByteArray() }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BundledAssetLoaderTest {
    private fun verifyAbandonedDispatcherNeverDeadlocks(
        assetPath: String,
        clear: () -> Unit,
        isLoaded: () -> Boolean,
        version: StateFlow<Int>,
        ensureLoaded: suspend (CoroutineDispatcher) -> Unit,
    ) {
        assertNotNull(readHostTestAsset(assetPath), "Missing test asset: $assetPath")
        clear()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failFirst = AtomicBoolean(true)
        registerBundledAssets { path ->
            if (path == assetPath && failFirst.get()) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                return@registerBundledAssets null
            }
            readHostTestAsset(path)
        }
        try {
            val abandoned = TestScope(StandardTestDispatcher())
            abandoned.launch { ensureLoaded(Dispatchers.Default) }
            abandoned.runCurrent()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            abandoned.cancel(CancellationException("test finished"))
            // Keep the same mutex/generation (no clear()) so recovery proves withLock lives inside withContext(io).
            failFirst.set(false)
            val versionBeforeRecovery = version.value
            release.countDown()

            runBlocking {
                withTimeout(5_000) {
                    ensureLoaded(Dispatchers.Default)
                }
            }
            assertTrue(isLoaded())
            assertEquals(versionBeforeRecovery + 1, version.value)
        } finally {
            release.countDown()
            clear()
            registerBundledAssets(::readHostTestAsset)
        }
    }

    @Test
    fun cancelledCallerWithAbandonedDispatcherNeverDeadlocksCategoryPresets() {
        verifyAbandonedDispatcherNeverDeadlocks(
            assetPath = "search/id-presets.tsv.gz",
            clear = CategoryPresets::clearLoadedForTest,
            isLoaded = CategoryPresets::isLoaded,
            version = CategoryPresets.version,
            ensureLoaded = CategoryPresets::ensureLoaded,
        )
    }

    @Test
    fun cancelledCallerWithAbandonedDispatcherNeverDeadlocksCountryLanguages() {
        verifyAbandonedDispatcherNeverDeadlocks(
            assetPath = "search/countries.tsv.gz",
            clear = CountryLanguages::clearLoadedForTest,
            isLoaded = CountryLanguages::isLoaded,
            version = CountryLanguages.version,
            ensureLoaded = CountryLanguages::ensureLoaded,
        )
    }

    @Test
    fun cancelledCallerWithAbandonedDispatcherNeverDeadlocksPlaceTimeZones() {
        verifyAbandonedDispatcherNeverDeadlocks(
            assetPath = "place/timezones.tsv.gz",
            clear = PlaceTimeZones::clearLoadedForTest,
            isLoaded = { PlaceTimeZones.version.value > 0 },
            version = PlaceTimeZones.version,
            ensureLoaded = PlaceTimeZones::ensureLoaded,
        )
    }

    @Test
    fun cancelledCallerWithAbandonedDispatcherNeverDeadlocksSwissCantons() {
        verifyAbandonedDispatcherNeverDeadlocks(
            assetPath = "place/ch-cantons.tsv.gz",
            clear = SwissCantons::clearLoadedForTest,
            isLoaded = SwissCantons::isLoaded,
            version = SwissCantons.version,
            ensureLoaded = SwissCantons::ensureLoaded,
        )
    }

    @Test
    fun cancelledCallerWithAbandonedDispatcherNeverDeadlocksEmissionZoneStore() {
        verifyAbandonedDispatcherNeverDeadlocks(
            assetPath = "routing/lez.tsv.gz",
            clear = EmissionZoneStore::clearLoadedForTest,
            isLoaded = EmissionZoneStore::isLoaded,
            version = EmissionZoneStore.version,
            ensureLoaded = EmissionZoneStore::ensureLoaded,
        )
    }

    @Test
    fun clearForTestDiscardsInFlightResultAndPreReadCancelledWaiterSkipsOpener() {
        val reads = AtomicInteger(0)
        val firstEntered = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val queuedSuspendedAtMutex = CountDownLatch(1)
        val queuedIo =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    Dispatchers.Default.dispatch(context) {
                        block.run()
                        queuedSuspendedAtMutex.countDown()
                    }
                }
            }
        val loader = BundledAssetLoader("test/sample.tsv") { it }
        registerBundledAssets { path ->
            val call = reads.incrementAndGet()
            if (path == "test/sample.tsv" && call == 1) {
                firstEntered.countDown()
                firstRelease.await(5, TimeUnit.SECONDS)
            }
            "ok".encodeToByteArray()
        }
        try {
            runBlocking {
                val firstJob = launch(Dispatchers.Default) { loader.ensureLoaded(Dispatchers.Default) }
                assertTrue(firstEntered.await(5, TimeUnit.SECONDS))

                val queuedJob = launch(Dispatchers.Default) { loader.ensureLoaded(queuedIo) }
                assertTrue(queuedSuspendedAtMutex.await(5, TimeUnit.SECONDS))
                queuedJob.cancel(CancellationException("cancelled while waiting on lock"))

                loader.clearForTest()
                val versionAfterClear = loader.version.value
                firstRelease.countDown()
                firstJob.join()
                queuedJob.join()

                assertFalse(loader.isLoaded)
                assertEquals(versionAfterClear, loader.version.value)
                assertEquals(1, reads.get())

                loader.ensureLoaded(Dispatchers.Default)
                assertTrue(loader.isLoaded)
                assertEquals("ok", loader.current())
                assertEquals(versionAfterClear + 1, loader.version.value)
                assertEquals(2, reads.get())
            }
        } finally {
            firstRelease.countDown()
            loader.clearForTest()
            registerBundledAssets(::readHostTestAsset)
        }
    }

    @Test
    fun clearLoadedForTestGivesFreshLockAfterDroppedIoDispatcher() {
        assertNotNull(readHostTestAsset("search/id-presets.tsv.gz"))
        CategoryPresets.clearLoadedForTest()
        val firstEntered = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val droppedIoScheduler = StandardTestDispatcher()
        val queuedOnMutex = CountDownLatch(1)
        val droppedIo =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    val alreadyQueued = queuedOnMutex.count == 0L
                    droppedIoScheduler.dispatch(context, block)
                    if (!alreadyQueued) queuedOnMutex.countDown()
                }
            }
        registerBundledAssets { path ->
            if (path == "search/id-presets.tsv.gz") {
                firstEntered.countDown()
                firstRelease.await(5, TimeUnit.SECONDS)
            }
            readHostTestAsset(path)
        }
        try {
            runBlocking {
                val firstJob = launch(Dispatchers.Default) { CategoryPresets.ensureLoaded(Dispatchers.Default) }
                assertTrue(firstEntered.await(5, TimeUnit.SECONDS))

                val abandonedScope = TestScope(droppedIoScheduler)
                abandonedScope.launch { CategoryPresets.ensureLoaded(droppedIo) }
                // Pump only the initial entry into droppedIo so it suspends at loadMutex.
                droppedIoScheduler.scheduler.runCurrent()
                assertTrue(queuedOnMutex.await(5, TimeUnit.SECONDS))

                // First caller finishes and hands lock ownership to the abandoned droppedIo dispatcher,
                // which is never pumped again.
                firstRelease.countDown()
                firstJob.join()

                CategoryPresets.clearLoadedForTest()
                val versionAfterClear = CategoryPresets.version.value
                withTimeout(2_000) {
                    CategoryPresets.ensureLoaded(Dispatchers.Default)
                }
                assertTrue(CategoryPresets.isLoaded())
                assertTrue(CategoryPresets.version.value > versionAfterClear)
            }
        } finally {
            firstRelease.countDown()
            CategoryPresets.clearLoadedForTest()
            registerBundledAssets(::readHostTestAsset)
        }
    }

    @Test
    fun concurrentCallersShareOneParseAndIncrementVersionOnce() {
        val reads = AtomicInteger(0)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val waitersAtLock = CountDownLatch(5)
        val waiterIo =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    Dispatchers.Default.dispatch(context) {
                        block.run()
                        waitersAtLock.countDown()
                    }
                }
            }
        val loader = BundledAssetLoader("test/concurrent.tsv") { "parsed:$it" }
        registerBundledAssets { path ->
            if (path == "test/concurrent.tsv") {
                reads.incrementAndGet()
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                "payload".encodeToByteArray()
            } else {
                readHostTestAsset(path)
            }
        }
        try {
            val versionBefore = loader.version.value
            runBlocking {
                val first = launch(Dispatchers.Default) { loader.ensureLoaded(Dispatchers.Default) }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                val waiters =
                    List(5) {
                        launch(Dispatchers.Default) { loader.ensureLoaded(waiterIo) }
                    }
                assertTrue(waitersAtLock.await(5, TimeUnit.SECONDS))
                release.countDown()
                first.join()
                waiters.forEach { it.join() }
            }
            assertTrue(loader.isLoaded)
            assertEquals("parsed:payload", loader.current())
            assertEquals(1, reads.get())
            assertEquals(versionBefore + 1, loader.version.value)
        } finally {
            release.countDown()
            loader.clearForTest()
            registerBundledAssets(::readHostTestAsset)
        }
    }
}
