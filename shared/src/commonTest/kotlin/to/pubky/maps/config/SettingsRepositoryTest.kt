package to.pubky.maps.config

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.map.StyleFallback
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsRepositoryTest {
    private val fileSystem = FakeFileSystem()
    private val path = "/data/files/datastore/settings.json".toPath()

    @AfterTest
    fun noFileLeftOpen() {
        fileSystem.checkNoOpenFiles()
    }

    /** Runs [block] with a repository on the test file, then closes it (DataStore allows one per file). */
    private suspend fun TestScope.withRepository(
        codec: SettingsCodec = SettingsCodec(),
        files: FileSystem = fileSystem,
        block: suspend (SettingsRepository) -> Unit,
    ) {
        val job = Job()
        val repository = DataStoreSettingsRepository(files, path, CoroutineScope(coroutineContext + job), codec)
        try {
            block(repository)
        } finally {
            job.cancelAndJoin()
        }
    }

    private suspend fun SettingsRepository.loaded(): AppSettings = settings.filterNotNull().first()

    @Test
    fun withoutAFileTheDefaultsApply() =
        runTest {
            withRepository { assertEquals(AppSettings(), it.loaded()) }
            assertFalse(fileSystem.exists(path))
        }

    @Test
    fun editsAreStoredAndReadBackAfterARestart() =
        runTest {
            withRepository { repository ->
                repository.loaded()
                repository.update { it.withOpenIn(OpenInApp.Waze, false) }
                repository.update { it.withStorage(DataKind.Lists, StorageChoice.Public) }
                repository.update { it.withServerMoved(Service.MapStyleDark, "https://tiles.openfreemap.org/styles/dark", 1) }
                repository.update { it.copy(mushroomPickingBans = false) }.join()
                assertFalse(repository.settings.first { it?.mushroomPickingBans == false }!!.mushroomPickingBans)
            }
            assertTrue(fileSystem.exists(path))

            withRepository { repository ->
                val settings = repository.loaded()
                assertFalse(settings.isOpenInEnabled(OpenInApp.Waze))
                assertEquals(StorageChoice.Public, settings.storage(DataKind.Lists))
                assertEquals("VersaTiles Colorful Dark", settings.servers[Service.MapStyleDark].first().name)
                assertFalse(settings.mushroomPickingBans)
            }
        }

    @Test
    fun resetIsStoredToo() =
        runTest {
            withRepository { repository ->
                repository.update { it.withServerRemoved(Service.PkarrRelay, "https://pkarr.pubky.app") }.join()
            }
            withRepository { assertFalse(it.loaded().isDefaultServerList(Service.PkarrRelay)) }
            withRepository { repository -> repository.update { it.withServersReset(Service.PkarrRelay) }.join() }
            withRepository { assertTrue(it.loaded().isDefaultServerList(Service.PkarrRelay)) }
        }

    @Test
    fun anUnreadableFileIsReplacedByTheMostPrivateSettings() =
        runTest {
            fileSystem.createDirectories(path.parent!!)
            fileSystem.write(path) { writeUtf8("{ this is not json") }

            withRepository { repository ->
                assertEquals(AppSettings.afterLostFile(), repository.loaded())
                repository.update { it.withOpenIn(OpenInApp.HereWeGo, false) }.join()
            }
            withRepository { assertFalse(it.loaded().isOpenInEnabled(OpenInApp.HereWeGo)) }
        }

    @Test
    fun aChangeThatNoLongerAppliesIsDroppedWithoutStoppingTheStore() =
        runTest {
            withRepository { repository ->
                repository.update { it.withStorage(DataKind.Tags, StorageChoice.PhoneOnly) }.join()
                repository.update { it.withOpenIn(OpenInApp.OsmAnd, false) }.join()
                assertFalse(
                    repository.settings.first { it?.isOpenInEnabled(OpenInApp.OsmAnd) == false }!!.isOpenInEnabled(OpenInApp.OsmAnd),
                )
                assertEquals(StorageChoice.Public, repository.loaded().storage(DataKind.Tags))
            }
        }

    @Test
    fun version1FollowLocalRulesOffIsMigratedOnRead() =
        runTest {
            fileSystem.createDirectories(path.parent!!)
            fileSystem.write(path) { writeUtf8("""{ "schemaVersion": 1, "followLocalRules": false }""") }

            withRepository { repository ->
                assertFalse(repository.loaded().mushroomPickingBans)
                repository.update { it.withOpenIn(OpenInApp.Waze, false) }.join()
            }
            val stored = fileSystem.read(path) { readUtf8() }
            assertTrue("\"schemaVersion\": $SETTINGS_SCHEMA_VERSION" in stored, stored)
            assertTrue("\"mushroomPickingBans\": false" in stored, stored)
            assertFalse("followLocalRules" in stored, stored)
        }

    @Test
    fun anOlderFileIsMigratedWhenRead() =
        runTest {
            fileSystem.createDirectories(path.parent!!)
            fileSystem.write(path) { writeUtf8("""{ "schemaVersion": 1, "open_in": { "comaps": false } }""") }
            val v2 =
                SettingsCodec(
                    schemaVersion = 2,
                    migrations = mapOf(1 to SettingsMigration { JsonObject(it - "open_in" + ("openIn" to it.getValue("open_in"))) }),
                )

            withRepository(v2) { repository ->
                assertFalse(repository.loaded().isOpenInEnabled(OpenInApp.CoMaps))
                repository.update { it.withOpenIn(OpenInApp.Waze, false) }.join()
            }
            val stored = fileSystem.read(path) { readUtf8() }
            assertTrue("\"schemaVersion\": 2" in stored, stored)
            assertFalse("open_in" in stored, stored)
        }

    @Test
    fun theMapUsesTheStoredStyleListWithItsFallbacks() =
        runTest {
            val own = "https://tiles.example.org/style.json"
            withRepository { repository ->
                repository
                    .update {
                        (it.withServerAdded(Service.MapStyleLight, own, "Own") as AppSettings.AddServerResult.Added)
                            .settings
                            .withServerMoved(Service.MapStyleLight, own, -2)
                    }.join()
            }
            withRepository { repository ->
                val styles = repository.loaded().servers.mapStyles(darkTheme = false)
                val fallback = StyleFallback(styles)

                assertEquals(own, fallback.current?.url)
                val next = fallback.failed(own)
                assertEquals("https://tiles.openfreemap.org/styles/liberty", next.current?.url)
                assertEquals("https://tiles.versatiles.org/assets/styles/colorful/style.json", next.failed(next.current!!.url).current?.url)
                assertEquals(
                    ServerDefaults.lists[Service.MapStyleDark].first(),
                    StyleFallback(repository.loaded().servers.mapStyles(darkTheme = true)).current,
                )
            }
        }

    @Test
    fun theBuiltInListsUsedWhileTheFileCannotBeOpenedAreNeverTakenAsStored() =
        runTest {
            val own = "https://pinakes.example.org"
            withRepository { repository ->
                repository.update { (it.withServerAdded(Service.Pinakes, own, "Own") as AppSettings.AddServerResult.Added).settings }.join()
            }
            val ownList = ServerDefaults.lists[Service.Pinakes].map { it.url } + own
            val builtIn = AppSettings.afterLostFile().servers[Service.Pinakes].map { it.url }
            val files = UnopenableFiles(fileSystem)

            withRepository(files = files) { repository ->
                val used = mutableListOf<List<String>>()
                val stored = mutableListOf<List<String>>()
                backgroundScope.launch {
                    repository.settings
                        .filterNotNull()
                        .serverUrls(Service.Pinakes)
                        .toList(used)
                }
                backgroundScope.launch { repository.stored.serverUrls(Service.Pinakes).toList(stored) }
                // The app goes on with the built-in lists while the file cannot be opened...
                assertEquals(AppSettings.afterLostFile(), repository.loaded())
                assertNull(repository.storedState.value)
                runCurrent()
                assertEquals(listOf(builtIn), used)
                // ...but they are not what the user stored: nothing is read yet.
                assertEquals(emptyList(), stored)

                files.opens = true
                assertEquals(ownList, repository.stored.loadedServers(Service.Pinakes))
                val state = assertNotNull(repository.storedState.value)
                assertEquals(ownList, state.servers[Service.Pinakes].map { it.url })
                runCurrent()
                assertEquals(listOf(builtIn, ownList), used)
                // The user's own list is the first one stored: no change of theirs to answer.
                assertEquals(listOf(ownList), stored)
            }
        }

    /** Stores a Pkarr relay list with [own] added, as the user would in Settings; returns that list. */
    private suspend fun TestScope.ownPkarrRelays(own: String = "https://pkarr.example.org"): List<String> {
        withRepository { repository ->
            repository.update { (it.withServerAdded(Service.PkarrRelay, own, "Own") as AppSettings.AddServerResult.Added).settings }.join()
        }
        return ServerDefaults.lists[Service.PkarrRelay].map { it.url } + own
    }

    private fun AppSettings.pkarrRelays(): List<String> = servers[Service.PkarrRelay].map { it.url }

    @Test
    fun theSettingsForTheRunAreTheStoredOnesAtOnceWhenTheFileIsRead() =
        runTest {
            val own = ownPkarrRelays()
            withRepository { repository ->
                assertEquals(own, repository.settingsForTheRun().pkarrRelays())
                assertEquals(0L, currentTime)
            }
        }

    @Test
    fun theSettingsForTheRunWaitForAFileReadWhenItIsTriedAgain() =
        runTest {
            val own = ownPkarrRelays()
            val files = UnopenableFiles(fileSystem)
            withRepository(files = files) { repository ->
                // The file opens between the read tried again after 1 s and the one after 3 s.
                backgroundScope.launch {
                    delay(2_500)
                    files.opens = true
                }
                assertEquals(own, repository.settingsForTheRun().pkarrRelays())
                assertEquals(3_000L, currentTime)
            }
        }

    @Test
    fun theSettingsForTheRunAreTheBuiltInListsWhenTheFileStillCannotBeOpened() =
        runTest {
            // The file holds the user's own list, so the built-in lists show the wait ran out.
            ownPkarrRelays()
            withRepository(files = UnopenableFiles(fileSystem)) { repository ->
                assertEquals(AppSettings.afterLostFile(), repository.settingsForTheRun())
                assertEquals(RUN_SETTINGS_WAIT.inWholeMilliseconds, currentTime)
            }
        }

    @Test
    fun tryUpdateReportsWhetherTheSettingsWereStored() =
        runTest {
            withRepository { repository ->
                assertTrue(repository.tryUpdate { it.copy(theme = ThemeChoice.Dark) })
            }
            val readOnly =
                object : ForwardingFileSystem(fileSystem) {
                    var writable = false

                    override fun openReadWrite(
                        file: Path,
                        mustCreate: Boolean,
                        mustExist: Boolean,
                    ): FileHandle {
                        if (!writable) throw IOException("disk full")
                        return super.openReadWrite(file, mustCreate, mustExist)
                    }
                }
            withRepository(files = readOnly) { repository ->
                assertEquals(ThemeChoice.Dark, repository.loaded().theme)
                assertFalse(repository.tryUpdate { it.copy(theme = ThemeChoice.Light) })
                assertEquals(ThemeChoice.Dark, repository.loaded().theme)

                readOnly.writable = true
                assertTrue(repository.tryUpdate { it.copy(theme = ThemeChoice.Light) })
                assertEquals(ThemeChoice.Light, repository.loaded().theme)
            }
        }
}
