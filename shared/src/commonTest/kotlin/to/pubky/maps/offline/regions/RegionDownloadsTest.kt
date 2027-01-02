package to.pubky.maps.offline.regions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.net.NetworkKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RegionDownloadsTest {
    private val fileSystem = FakeFileSystem()
    private val folder = "/app/regions".toPath()
    private val card = "/card/regions".toPath()
    private val network = MutableStateFlow(NetworkKind.Unmetered)
    private val wifiOnly = MutableStateFlow(true)
    private val server = FakeServer()
    private var free: Long? = null
    private var removable: Path? = null
    private var mirrors: List<String> = emptyList()

    /** A server in memory: files by address, and the ways a download can go wrong. */
    private class FakeServer : RegionFetch {
        val files = mutableMapOf<String, ByteArray>()

        /** Every request: its address and the byte it asked from. */
        val requests = mutableListOf<Pair<String, Long>>()
        var chunk = 100

        /** A request ends in an error once it sent this many bytes; one request only. */
        var breakAfter: Int? = null

        /** While set, a request waits here after each chunk. */
        var hold: CompletableDeferred<Unit>? = null

        /** Called after a chunk was written, with the bytes sent in this request. */
        var onChunk: (Int) -> Unit = {}
        var ignoresRanges = false

        override suspend fun fetch(
            url: String,
            offset: Long,
            size: Long,
            sink: PartSink,
        ): FetchResult {
            requests += url to offset
            val bytes = files[url] ?: return FetchResult.Unavailable("The file is no longer on the server.", gone = true)
            if (bytes.size.toLong() != size) return FetchResult.Unavailable("The server has another file.")
            var at = offset.toInt()
            if (ignoresRanges && offset > 0) {
                sink.restart()
                at = 0
            }
            var sent = 0
            while (at < bytes.size) {
                val count = minOf(chunk, bytes.size - at)
                sink.write(bytes.copyOfRange(at, at + count), count)
                at += count
                sent += count
                onChunk(sent)
                hold?.await()
                if (breakAfter?.let { sent >= it } == true) {
                    breakAfter = null
                    return FetchResult.Error("The connection was lost.")
                }
            }
            return FetchResult.Done
        }
    }

    private fun content(
        seed: Int,
        size: Int,
    ): ByteArray = ByteArray(size) { (it * 31 + seed).toByte() }

    private fun sha256(bytes: ByteArray): String = bytes.toByteString().sha256().hex()

    private val base = "https://packs.example/2026-12-13"

    /** A pack whose files the server has: a map of [size] bytes and land cover of a tenth. */
    private fun pack(
        id: String,
        size: Int = 1_000,
        seed: Int = 1,
        external: Boolean = false,
        serve: Boolean = true,
    ): RegionPack {
        val files =
            listOf("tiles" to content(seed, size), "landcover" to content(seed + 50, size / 10)).map { (kind, bytes) ->
                val name = "$id.$kind.pmtiles"
                if (serve) server.files["$base/$name"] = bytes
                PackFile(kind, name, "$base/$name", bytes.size.toLong(), sha256(bytes))
            }
        return RegionPack(
            id,
            id.replaceFirstChar {
                it.uppercase()
            },
            listOf("Europe"),
            9.0,
            47.0,
            10.0,
            48.0,
            files,
            built = 1_000,
            external = external,
        )
    }

    private fun world(seed: Int = 90): RegionPack {
        val bytes = content(seed, 500)
        server.files["$base/world.pmtiles"] = bytes
        val file = PackFile("tiles", "world.pmtiles", "$base/world.pmtiles", 500, sha256(bytes))
        return RegionPack(WORLD_ID, "World", emptyList(), -180.0, -90.0, 180.0, 90.0, listOf(file), built = 1_000)
    }

    /** The engines' scopes: not the test's background scope, whose timers `advanceUntilIdle` does not run. */
    private val scopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun stopEngines() = scopes.forEach { it.cancel() }

    private fun TestScope.engineScope(): CoroutineScope =
        CoroutineScope(StandardTestDispatcher(testScheduler) + Job()).also { scopes += it }

    private fun TestScope.engine(scope: CoroutineScope = engineScope()): RegionDownloads =
        RegionDownloads(
            fileSystem = fileSystem,
            internalFolder = { folder },
            external = { removable },
            scope = scope,
            fetch = server,
            network = network,
            wifiOnly = wifiOnly,
            freeSpace = { free },
            mirrors = { mirrors },
        ).also {
            it.start()
            runCurrent()
        }

    private fun exists(name: String): Boolean = fileSystem.exists(folder / name)

    private fun phase(
        downloads: RegionDownloads,
        id: String,
    ): DownloadPhase? =
        downloads.state.value
            .download(id)
            ?.phase

    @Test
    fun downloadsChecksAndPutsInPlace() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val bern = pack("bern")
            assertEquals(StartResult.Started, downloads.download(bern, world(), anyNetwork = false))
            advanceUntilIdle()
            val state = downloads.state.value
            assertEquals(listOf(bern), state.installed)
            assertEquals(WORLD_ID, state.world?.id)
            assertTrue(state.downloads.isEmpty())
            assertEquals(1_000 + 100 + 500, state.installedBytes)
            assertEquals(content(1, 1_000).toByteString(), fileSystem.read(folder / "bern.tiles.pmtiles") { readByteString() })
            assertTrue(exists("bern.landcover.pmtiles") && exists("world.pmtiles"))
            assertFalse(exists("bern.tiles.pmtiles.part"))
            assertEquals(folder / "bern.tiles.pmtiles", downloads.pathOf(bern, bern.files.first()))
            // Each file was asked for once, from its start.
            assertEquals(listOf(0L, 0L, 0L), server.requests.map { it.second })
            // The second region finds the world pack there.
            assertEquals(StartResult.Started, downloads.download(pack("chur", seed = 2), world(), anyNetwork = false))
            advanceUntilIdle()
            assertEquals(4, server.requests.count { it.second == 0L && "world" !in it.first })
            assertEquals(1, server.requests.count { "world" in it.first })
        }

    @Test
    fun aRegionOnThePhoneOrOnItsWayIsNotStartedAgain() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            server.hold = CompletableDeferred()
            assertEquals(StartResult.Started, downloads.download(pack("bern"), null, anyNetwork = false))
            runCurrent()
            assertEquals(StartResult.Nothing, downloads.download(pack("bern"), null, anyNetwork = false))
            server.hold?.complete(Unit)
            advanceUntilIdle()
            assertEquals(StartResult.Nothing, downloads.download(pack("bern"), null, anyNetwork = false))
            assertEquals(1, downloads.state.value.installed.size)
        }

    @Test
    fun goesOnFromTheBytesOnThePhoneAfterAFailedTry() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            server.breakAfter = 300
            downloads.download(pack("bern"), null, anyNetwork = false)
            runCurrent()
            // The try failed; the part stays while the download waits for its next try.
            assertEquals(300, fileSystem.metadata(folder / "bern.tiles.pmtiles.part").size)
            assertEquals(DownloadPhase.Downloading, phase(downloads, "bern"))
            assertEquals(
                300,
                downloads.state.value
                    .download("bern")
                    ?.doneBytes,
            )
            advanceUntilIdle()
            assertEquals(listOf("$base/bern.tiles.pmtiles" to 0L, "$base/bern.tiles.pmtiles" to 300L), server.requests.take(2))
            assertNotNull(downloads.state.value.installed("bern"))
        }

    @Test
    fun aServerThatIgnoresRangesStartsTheFileAgain() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            server.breakAfter = 300
            server.ignoresRanges = true
            downloads.download(pack("bern"), null, anyNetwork = false)
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
            assertEquals(content(1, 1_000).toByteString(), fileSystem.read(folder / "bern.tiles.pmtiles") { readByteString() })
        }

    @Test
    fun pauseKeepsWhatWasFetchedAndResumeGoesOn() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val hold = CompletableDeferred<Unit>()
            server.hold = hold
            downloads.download(pack("bern"), null, anyNetwork = false)
            runCurrent()
            assertEquals(DownloadPhase.Downloading, phase(downloads, "bern"))
            downloads.pause("bern")
            runCurrent()
            assertEquals(DownloadPhase.Paused, phase(downloads, "bern"))
            assertEquals(
                100,
                downloads.state.value
                    .download("bern")
                    ?.doneBytes,
            )
            assertFalse(downloads.state.value.transferring)
            server.hold = null
            advanceUntilIdle()
            // Paused: nothing more is asked for, however long it lasts.
            assertEquals(1, server.requests.size)
            downloads.resume("bern")
            advanceUntilIdle()
            assertEquals("$base/bern.tiles.pmtiles" to 100L, server.requests[1])
            assertNotNull(downloads.state.value.installed("bern"))
        }

    @Test
    fun goesOnAfterTheAppWasKilled() =
        runTest(StandardTestDispatcher()) {
            val first = engineScope()
            val downloads = engine(first)
            server.hold = CompletableDeferred()
            downloads.download(pack("bern"), world(), anyNetwork = false)
            runCurrent()
            // The process dies in the middle of the first file.
            first.cancel()
            runCurrent()
            server.hold = null
            server.requests.clear()
            val again = engine()
            advanceUntilIdle()
            assertEquals("$base/bern.tiles.pmtiles" to 100L, server.requests.first())
            assertEquals(
                listOf("bern"),
                again.state.value.installed
                    .map { it.id },
            )
            assertNotNull(again.state.value.world)
        }

    @Test
    fun aPausedDownloadStaysPausedAfterARestart() =
        runTest(StandardTestDispatcher()) {
            val first = engineScope()
            val downloads = engine(first)
            server.hold = CompletableDeferred()
            downloads.download(pack("bern"), null, anyNetwork = false)
            runCurrent()
            downloads.pause("bern")
            runCurrent()
            first.cancel()
            server.hold = null
            server.requests.clear()
            val again = engine()
            advanceUntilIdle()
            assertEquals(DownloadPhase.Paused, phase(again, "bern"))
            assertEquals(
                100,
                again.state.value
                    .download("bern")
                    ?.doneBytes,
            )
            assertTrue(server.requests.isEmpty())
        }

    @Test
    fun aFileWithAnotherSha256IsNotTakenAndFailsAfterThreeTries() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val bern = pack("bern")
            // The server's file has the right size and other bytes.
            server.files["$base/bern.tiles.pmtiles"] = content(77, 1_000)
            downloads.download(bern, null, anyNetwork = false)
            runCurrent()
            assertFalse(exists("bern.tiles.pmtiles"))
            assertFalse(exists("bern.tiles.pmtiles.part"))
            advanceUntilIdle()
            assertEquals(DownloadPhase.Failed("The downloaded file was damaged."), phase(downloads, "bern"))
            assertEquals(3, server.requests.size)
            assertEquals(
                0,
                downloads.state.value
                    .download("bern")
                    ?.doneBytes,
            )
            assertTrue(
                downloads.state.value.installed
                    .isEmpty(),
            )
            assertFalse(exists("bern.tiles.pmtiles"))
            // Try again, once the server has the file the list names.
            server.files["$base/bern.tiles.pmtiles"] = content(1, 1_000)
            downloads.resume("bern")
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
        }

    @Test
    fun aFileThatIsGoneFailsAfterThreeTries() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            downloads.download(pack("bern", serve = false), null, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(DownloadPhase.Failed("The file is no longer on the server."), phase(downloads, "bern"))
            assertEquals(3, server.requests.size)
        }

    @Test
    fun triesThatFetchSomethingAreNotCountedAsFailures() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            // Every request breaks after 200 bytes: five tries for the map, none of them fruitless.
            server.onChunk = { sent -> if (sent == 200) server.breakAfter = 200 }
            downloads.download(pack("bern"), null, anyNetwork = false)
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
        }

    @Test
    fun waitsForWifiUnlessToldToDownloadNow() =
        runTest(StandardTestDispatcher()) {
            network.value = NetworkKind.Metered
            val downloads = engine()
            downloads.download(pack("bern"), null, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(DownloadPhase.Waiting(WaitReason.WiFi), phase(downloads, "bern"))
            assertEquals(
                false,
                downloads.state.value
                    .download("bern")
                    ?.meteredAllowed,
            )
            assertTrue(server.requests.isEmpty())
            downloads.downloadNow("bern")
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
            // "Download now" at the start is the same.
            downloads.download(pack("chur", seed = 2), null, anyNetwork = true)
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("chur"))
        }

    @Test
    fun startsOnWifiAndStopsWhenThePhoneLeavesIt() =
        runTest(StandardTestDispatcher()) {
            network.value = NetworkKind.Metered
            val downloads = engine()
            downloads.download(pack("bern"), null, anyNetwork = false)
            advanceUntilIdle()
            assertTrue(server.requests.isEmpty())
            val hold = CompletableDeferred<Unit>()
            server.hold = hold
            network.value = NetworkKind.Unmetered
            runCurrent()
            assertEquals(DownloadPhase.Downloading, phase(downloads, "bern"))
            network.value = NetworkKind.Metered
            runCurrent()
            assertEquals(DownloadPhase.Waiting(WaitReason.WiFi), phase(downloads, "bern"))
            assertEquals(
                100,
                downloads.state.value
                    .download("bern")
                    ?.doneBytes,
            )
            server.hold = null
            network.value = NetworkKind.Unmetered
            advanceUntilIdle()
            assertEquals(100L, server.requests[1].second)
            assertNotNull(downloads.state.value.installed("bern"))
        }

    @Test
    fun withTheWifiSwitchOffMobileDataIsUsed() =
        runTest(StandardTestDispatcher()) {
            network.value = NetworkKind.Metered
            val downloads = engine()
            downloads.download(pack("bern"), null, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(DownloadPhase.Waiting(WaitReason.WiFi), phase(downloads, "bern"))
            wifiOnly.value = false
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
        }

    @Test
    fun withoutAConnectionItWaitsAndIsNotCountedAsFailed() =
        runTest(StandardTestDispatcher()) {
            network.value = NetworkKind.None
            val downloads = engine()
            downloads.download(pack("bern"), null, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(DownloadPhase.Waiting(WaitReason.Connection), phase(downloads, "bern"))
            assertTrue(server.requests.isEmpty())
            // The connection comes and goes in the middle of a request, again and again.
            repeat(5) {
                server.onChunk = { sent ->
                    if (sent == 100) {
                        server.breakAfter = 100
                        network.value = NetworkKind.None
                    }
                }
                network.value = NetworkKind.Unmetered
                advanceUntilIdle()
                assertEquals(DownloadPhase.Waiting(WaitReason.Connection), phase(downloads, "bern"), "round $it")
            }
            server.onChunk = {}
            network.value = NetworkKind.Unmetered
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
        }

    @Test
    fun aLostConnectionThatFetchedNothingIsNotAFailureEither() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val bern = pack("bern", serve = false)
            // Gone from the server, which would fail after three tries; but the phone loses its connection first.
            downloads.download(bern, null, anyNetwork = false)
            runCurrent()
            network.value = NetworkKind.None
            advanceUntilIdle()
            assertEquals(DownloadPhase.Waiting(WaitReason.Connection), phase(downloads, "bern"))
        }

    @Test
    fun refusesADownloadThePhoneHasNoRoomFor() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            free = 1_000
            val result = downloads.download(pack("bern"), world(), anyNetwork = false)
            assertEquals(StartResult.NoRoom("Bern", needed = 1_600, free = 1_000), result)
            assertTrue(
                downloads.state.value.downloads
                    .isEmpty(),
            )
            assertTrue(server.requests.isEmpty())
            assertEquals(
                "Bern needs 1.6\u00A0MB, and this phone has 1.0\u00A0MB free.",
                RegionDownloads.noRoomText("Bern", 1_600_000, 1_000_000),
            )
        }

    @Test
    fun failsAtOnceWhenTheRoomRunsOutLater() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            free = RegionDownloads.ROOM_MARGIN + 10_000
            server.breakAfter = 300
            server.onChunk = { free = 100 }
            downloads.download(pack("bern"), null, anyNetwork = false)
            advanceUntilIdle()
            val failed = assertIs<DownloadPhase.Failed>(phase(downloads, "bern"))
            assertTrue(failed.reason.startsWith("Bern needs "), failed.reason)
            // One request only: trying again cannot help.
            assertEquals(1, server.requests.size)
        }

    @Test
    fun oneRegionDownloadsAtATime() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val hold = CompletableDeferred<Unit>()
            server.hold = hold
            downloads.download(pack("bern"), null, anyNetwork = false)
            downloads.download(pack("chur", seed = 2), null, anyNetwork = false)
            runCurrent()
            assertEquals(DownloadPhase.Downloading, phase(downloads, "bern"))
            assertEquals(DownloadPhase.Waiting(WaitReason.Turn), phase(downloads, "chur"))
            // Pausing the first lets the second run.
            downloads.pause("bern")
            runCurrent()
            assertEquals(DownloadPhase.Downloading, phase(downloads, "chur"))
            server.hold = null
            hold.complete(Unit)
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("chur"))
            assertEquals(DownloadPhase.Paused, phase(downloads, "bern"))
        }

    @Test
    fun cancelRemovesWhatWasFetched() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            // The map is in place, the land cover half way.
            server.onChunk = { sent -> if (sent == 50) server.hold = CompletableDeferred() }
            server.chunk = 50
            downloads.download(pack("bern"), world(), anyNetwork = false)
            runCurrent()
            assertTrue(exists("bern.tiles.pmtiles") || exists("bern.tiles.pmtiles.part"))
            downloads.cancel("bern")
            runCurrent()
            server.hold = null
            advanceUntilIdle()
            assertTrue(
                downloads.state.value.downloads
                    .isEmpty(),
            )
            assertTrue(
                downloads.state.value.installed
                    .isEmpty(),
            )
            // The world pack goes too: no region is left for it to surround.
            assertNull(downloads.state.value.world)
            assertEquals(listOf(folder / RegionDownloads.STATE_FILE), fileSystem.list(folder))
        }

    @Test
    fun deleteRemovesTheFilesAndTheWorldPackWithTheLastRegion() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            downloads.download(pack("bern"), world(), anyNetwork = false)
            downloads.download(pack("chur", seed = 2), world(), anyNetwork = false)
            advanceUntilIdle()
            downloads.delete("bern")
            advanceUntilIdle()
            assertEquals(
                listOf("chur"),
                downloads.state.value.installed
                    .map { it.id },
            )
            assertFalse(exists("bern.tiles.pmtiles") || exists("bern.landcover.pmtiles"))
            assertTrue(exists("chur.tiles.pmtiles") && exists("world.pmtiles"))
            downloads.delete("chur")
            advanceUntilIdle()
            assertNull(downloads.state.value.world)
            assertEquals(listOf(folder / RegionDownloads.STATE_FILE), fileSystem.list(folder))
        }

    @Test
    fun aRegionsSearchFileDownloadsWithItsMapAndComesAsAnUpdateToARegionWithoutOne() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            // As a list with search files names a region: its map and its search file.
            val index = content(7, 300)
            server.files["$base/bern.search.db"] = index
            val search = PackFile("search", "bern.search.db", "$base/bern.search.db", 300, sha256(index))
            val map = pack("bern").files[0]
            val bern = pack("bern").copy(files = listOf(map, search))
            downloads.download(bern, null, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(listOf(bern), downloads.state.value.installed)
            assertEquals(index.toByteString(), fileSystem.read(folder / "bern.search.db") { readByteString() })
            assertEquals(downloads.pathOf(bern, search), folder / "bern.search.db")

            // A region downloaded from a list before search files gets its search file as an update, and only that.
            val before = pack("thun").copy(files = listOf(pack("thun").files[0]))
            downloads.download(before, null, anyNetwork = false)
            advanceUntilIdle()
            val thunIndex = content(8, 200)
            server.files["$base/thun.search.db"] = thunIndex
            val newer =
                before.copy(
                    files = before.files + PackFile("search", "thun.search.db", "$base/thun.search.db", 200, sha256(thunIndex)),
                    built = 2_000,
                )
            assertEquals(listOf(newer.files[1]), changedFiles(before, newer))
            server.requests.clear()
            downloads.checkUpdates(listOf(newer))
            advanceUntilIdle()
            assertEquals(listOf("$base/thun.search.db" to 0L), server.requests)
            assertEquals(thunIndex.toByteString(), fileSystem.read(folder / "thun.search.db") { readByteString() })

            // A search file that is not the list's is not put in place, and the region does not take the update.
            val wrong = newer.copy(files = listOf(newer.files[0], newer.files[1].copy(sha256 = sha(9))), built = 3_000)
            downloads.checkUpdates(listOf(wrong))
            advanceUntilIdle()
            assertEquals(thunIndex.toByteString(), fileSystem.read(folder / "thun.search.db") { readByteString() })
            assertEquals(
                2_000,
                downloads.state.value
                    .installed("thun")
                    ?.built,
            )

            // Deleting the region deletes its search file with its map.
            downloads.delete("bern")
            advanceUntilIdle()
            assertFalse(fileSystem.exists(folder / "bern.search.db"))
        }

    @Test
    fun onWifiARegionFetchesOnlyTheFilesANewerListChanged() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val old = pack("bern")
            downloads.download(old, null, anyNetwork = false)
            advanceUntilIdle()
            server.requests.clear()
            // A newer build: another map, the same land cover.
            val map = content(5, 1_200)
            server.files["$base/bern.tiles.pmtiles"] = map
            val newer = old.copy(files = listOf(old.files[0].copy(size = 1_200, sha256 = sha256(map)), old.files[1]), built = 2_000)
            assertEquals(listOf(newer.files[0]), changedFiles(old, newer))
            // On mobile data nothing starts by itself.
            network.value = NetworkKind.Metered
            downloads.checkUpdates(listOf(newer))
            advanceUntilIdle()
            assertTrue(
                downloads.state.value.downloads
                    .isEmpty(),
            )
            network.value = NetworkKind.Unmetered
            downloads.checkUpdates(listOf(newer))
            advanceUntilIdle()
            assertEquals(listOf("$base/bern.tiles.pmtiles" to 0L), server.requests)
            assertEquals(listOf(newer), downloads.state.value.installed)
            assertEquals(map.toByteString(), fileSystem.read(folder / "bern.tiles.pmtiles") { readByteString() })
            // The same list again changes nothing.
            downloads.checkUpdates(listOf(newer))
            advanceUntilIdle()
            assertEquals(1, server.requests.size)
        }

    @Test
    fun anUpdateTheAppBeganNeverUsesMobileDataUntilTheUserAsks() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val old = pack("bern")
            downloads.download(old, null, anyNetwork = false)
            advanceUntilIdle()
            server.requests.clear()
            val map = content(5, 1_000)
            server.files["$base/bern.tiles.pmtiles"] = map
            val newer = old.copy(files = listOf(old.files[0].copy(sha256 = sha256(map)), old.files[1]), built = 2_000)
            val hold = CompletableDeferred<Unit>()
            server.hold = hold
            downloads.checkUpdates(listOf(newer))
            runCurrent()
            assertTrue(
                downloads.state.value
                    .download("bern")!!
                    .auto,
            )
            // The phone leaves Wi-Fi, and the Wi-Fi switch is off: the app's own update still waits.
            wifiOnly.value = false
            network.value = NetworkKind.Metered
            runCurrent()
            server.hold = null
            advanceUntilIdle()
            assertEquals(DownloadPhase.Waiting(WaitReason.WiFi), phase(downloads, "bern"))
            // The region is still on the phone, with the files it had.
            assertEquals(listOf(old), downloads.state.value.installed)
            // The user taps Update.
            downloads.update(newer, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(listOf(newer), downloads.state.value.installed)
        }

    @Test
    fun cancellingAnUpdateKeepsTheRegion() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val old = pack("bern")
            downloads.download(old, null, anyNetwork = false)
            advanceUntilIdle()
            val map = content(5, 1_000)
            server.files["$base/bern.tiles.pmtiles"] = map
            val newer = old.copy(files = listOf(old.files[0].copy(sha256 = sha256(map)), old.files[1]), built = 2_000)
            server.hold = CompletableDeferred()
            downloads.update(newer, anyNetwork = false)
            runCurrent()
            downloads.cancel("bern")
            runCurrent()
            server.hold = null
            advanceUntilIdle()
            assertEquals(listOf(old), downloads.state.value.installed)
            assertTrue(exists("bern.tiles.pmtiles") && exists("bern.landcover.pmtiles"))
            assertFalse(exists("bern.tiles.pmtiles.part"))
        }

    @Test
    fun asksEachMirrorBesideItsListBeforeTheListsOwnAddress() =
        runTest(StandardTestDispatcher()) {
            mirrors = listOf("https://mirror.example/maps/regions.json", "https://other.example/regions.json")
            val downloads = engine()
            val bern = pack("bern")
            // The first mirror has another build's map (another size) and no land cover; the second has neither.
            server.files["https://mirror.example/maps/bern.tiles.pmtiles"] = content(1, 900)
            downloads.download(bern, null, anyNetwork = false)
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
            assertEquals(
                listOf(
                    "https://mirror.example/maps/bern.tiles.pmtiles",
                    "https://other.example/bern.tiles.pmtiles",
                    "$base/bern.tiles.pmtiles",
                ),
                server.requests.take(3).map { it.first },
            )
        }

    @Test
    fun aMirrorThatSentADamagedFileIsAskedLast() =
        runTest(StandardTestDispatcher()) {
            mirrors = listOf("https://mirror.example/regions.json")
            val downloads = engine()
            val bern = pack("bern")
            // Right size, wrong bytes.
            server.files["https://mirror.example/bern.tiles.pmtiles"] = content(66, 1_000)
            server.files["https://mirror.example/bern.landcover.pmtiles"] = content(51, 100)
            downloads.download(bern, null, anyNetwork = false)
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
            assertEquals(
                listOf(
                    "https://mirror.example/bern.tiles.pmtiles",
                    "$base/bern.tiles.pmtiles",
                    "https://mirror.example/bern.landcover.pmtiles",
                ),
                server.requests.map { it.first },
            )
        }

    @Test
    fun keepsARegionOnRemovableStorageWhenAsked() =
        runTest(StandardTestDispatcher()) {
            removable = card
            val downloads = engine()
            val bern = pack("bern", external = true)
            downloads.download(bern, world(), anyNetwork = false)
            advanceUntilIdle()
            assertTrue(fileSystem.exists(card / "bern.tiles.pmtiles"))
            assertEquals(card / "bern.tiles.pmtiles", downloads.pathOf(bern, bern.files.first()))
            // The world pack and the list stay in the app's own storage.
            assertTrue(exists("world.pmtiles") && exists(RegionDownloads.STATE_FILE))
            // The card is taken out: the region's files cannot be found, and it is still listed.
            removable = null
            assertNull(downloads.pathOf(bern, bern.files.first()))
            assertEquals(
                listOf("bern"),
                downloads.state.value.installed
                    .map { it.id },
            )
        }

    @Test
    fun aDownloadToStorageThatIsGoneFailsAtOnce() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            downloads.download(pack("bern", external = true), null, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(DownloadPhase.Failed("The storage Bern is kept on is not in the phone."), phase(downloads, "bern"))
        }

    @Test
    fun aFailedWorldMapStartsAgainWithTheNextRegionOrTryAgain() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val world = world()
            server.files.remove("$base/world.pmtiles")
            downloads.download(pack("bern"), world, anyNetwork = false)
            advanceUntilIdle()
            // The region is on the phone; the world map gave up out of sight.
            assertNotNull(downloads.state.value.installed("bern"))
            assertIs<DownloadPhase.Failed>(phase(downloads, WORLD_ID))
            // The next region the user downloads starts it again.
            world()
            downloads.download(pack("chur", seed = 2), world, anyNetwork = false)
            advanceUntilIdle()
            assertNotNull(downloads.state.value.world)
            assertTrue(
                downloads.state.value.downloads
                    .isEmpty(),
            )
        }

    @Test
    fun aKindOfFileTheNewerListDropsIsDeleted() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val old = pack("bern")
            downloads.download(old, null, anyNetwork = false)
            advanceUntilIdle()
            // A build in another schema: the map under another name, and no land cover.
            val map = content(9, 800)
            server.files["$base/bern.openmaptiles.pmtiles"] = map
            val newer =
                old.copy(
                    files = listOf(PackFile("tiles", "bern.openmaptiles.pmtiles", "$base/bern.openmaptiles.pmtiles", 800, sha256(map))),
                    built = 2_000,
                )
            downloads.update(newer, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(listOf(newer), downloads.state.value.installed)
            assertEquals(
                listOf(folder / "bern.openmaptiles.pmtiles", folder / RegionDownloads.STATE_FILE),
                fileSystem.list(folder).sorted(),
            )
        }

    @Test
    fun aFileInPlaceThatNoRecordNamesIsTakenWhenItChecksOut() =
        runTest(StandardTestDispatcher()) {
            val first = engineScope()
            val downloads = engine(first)
            server.hold = CompletableDeferred()
            downloads.download(pack("bern"), null, anyNetwork = false)
            runCurrent()
            first.cancel()
            runCurrent()
            server.hold = null
            // The app died right after moving the map into place.
            fileSystem.delete(folder / "bern.tiles.pmtiles.part")
            fileSystem.write(folder / "bern.tiles.pmtiles") { write(content(1, 1_000)) }
            server.requests.clear()
            val again = engine()
            advanceUntilIdle()
            assertNotNull(again.state.value.installed("bern"))
            assertEquals(listOf("$base/bern.landcover.pmtiles"), server.requests.map { it.first })
        }

    @Test
    fun aTryThatFetchedSomethingStartsTheCountAgain() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val bern = pack("bern")
            // The first try fetches 300 bytes and breaks; then the file is gone twice; then back.
            server.breakAfter = 300
            var calls = 0
            val real = server.files.getValue("$base/bern.tiles.pmtiles")
            server.onChunk = { }
            downloads.download(bern, null, anyNetwork = false)
            runCurrent()
            server.files.remove("$base/bern.tiles.pmtiles")
            advanceTimeBy(RegionDownloads.RETRY_DELAYS.sumOf { it.inWholeMilliseconds } + 10_000)
            runCurrent()
            calls = server.requests.size
            // Two fruitless tries after a fruitful one: not failed yet.
            assertEquals(3, calls)
            assertEquals(DownloadPhase.Downloading, phase(downloads, "bern"))
            server.files["$base/bern.tiles.pmtiles"] = real
            advanceUntilIdle()
            assertNotNull(downloads.state.value.installed("bern"))
        }

    @Test
    fun aNewerListReplacesAnUpdateQueuedFromAnOlderOne() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val old = pack("bern")
            downloads.download(old, null, anyNetwork = false)
            advanceUntilIdle()
            val december =
                old.copy(
                    files = listOf(old.files[0].copy(url = "$base/gone.pmtiles", sha256 = sha(70)), old.files[1]),
                    built = 2_000,
                )
            downloads.update(december, anyNetwork = false)
            advanceUntilIdle()
            assertIs<DownloadPhase.Failed>(phase(downloads, "bern"))
            val map = content(5, 1_000)
            server.files["$base/bern.tiles.pmtiles"] = map
            val january = old.copy(files = listOf(old.files[0].copy(sha256 = sha256(map)), old.files[1]), built = 3_000)
            downloads.update(january, anyNetwork = false)
            advanceUntilIdle()
            assertEquals(listOf(january), downloads.state.value.installed)
        }

    @Test
    fun anUpdateCountsOnlyTheFilesItFetches() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val old = pack("bern")
            downloads.download(old, null, anyNetwork = false)
            advanceUntilIdle()
            val cover = content(8, 100)
            server.files["$base/bern.landcover.pmtiles"] = cover
            val newer = old.copy(files = listOf(old.files[0], old.files[1].copy(sha256 = sha256(cover))), built = 2_000)
            server.hold = CompletableDeferred()
            downloads.update(newer, anyNetwork = false)
            runCurrent()
            val update = downloads.state.value.download("bern")!!
            assertEquals(100, update.fetchBytes)
            assertEquals(1_000, update.keptBytes)
            assertTrue(update.fetchedBytes in 0..100)
            server.hold = null
            advanceUntilIdle()
        }

    @Test
    fun aDownloadOnItsWayTakesTheFilesOfANewerList() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val old = pack("bern", serve = false)
            downloads.download(old, null, anyNetwork = false)
            advanceUntilIdle()
            // The release it was queued from is gone.
            assertEquals(DownloadPhase.Failed("The file is no longer on the server."), phase(downloads, "bern"))
            // A newer list: another map at another address, the same land cover (which the server has).
            val map = content(7, 900)
            server.files["$base/next/bern.tiles.pmtiles"] = map
            server.files[old.files[1].url] = content(51, 100)
            val newer =
                old.copy(
                    files =
                        listOf(
                            PackFile("tiles", "bern.tiles.pmtiles", "$base/next/bern.tiles.pmtiles", 900, sha256(map))
                                .also { assertEquals(900, it.size) },
                            old.files[1],
                        ),
                    built = 2_000,
                )
            downloads.followList(listOf(newer))
            advanceUntilIdle()
            assertEquals(listOf(newer), downloads.state.value.installed)
            // A region on the phone is not touched: its update goes through checkUpdates.
            downloads.followList(listOf(newer.copy(built = 3_000, files = emptyList())))
            advanceUntilIdle()
            assertEquals(listOf(newer), downloads.state.value.installed)
        }

    @Test
    fun aNewerListKeepsWhatWasFetchedOfAFileThatDidNotChange() =
        runTest(StandardTestDispatcher()) {
            val downloads = engine()
            val old = pack("bern")
            // The map is fetched and in place; the land cover stops half way (the app pauses there).
            server.chunk = 50
            server.onChunk = { sent -> if (server.requests.size == 2 && sent == 50) server.hold = CompletableDeferred() }
            downloads.download(old, null, anyNetwork = false)
            runCurrent()
            downloads.pause("bern")
            runCurrent()
            server.hold = null
            advanceUntilIdle()
            assertEquals(DownloadPhase.Paused, phase(downloads, "bern"))
            assertTrue(exists("bern.tiles.pmtiles"))
            assertTrue(fileSystem.metadata(folder / "bern.landcover.pmtiles.part").size!! > 0)
            server.onChunk = {}
            server.requests.clear()
            // A newer list changes only the land cover.
            val cover = content(8, 120)
            server.files["$base/next/bern.landcover.pmtiles"] = cover
            val nextCover = PackFile("landcover", "bern.landcover.pmtiles", "$base/next/bern.landcover.pmtiles", 120, sha256(cover))
            val newer = old.copy(files = listOf(old.files[0], nextCover), built = 2_000)
            downloads.followList(listOf(newer))
            downloads.resume("bern")
            advanceUntilIdle()
            assertEquals(listOf(newer), downloads.state.value.installed)
            // The map was not fetched again; the land cover's old part was dropped and fetched anew.
            assertEquals(listOf("$base/next/bern.landcover.pmtiles" to 0L), server.requests)
        }

    @Test
    fun mirrorsAreAddressesWithAPathOverHttps() {
        assertEquals("https://m.example/maps/bern.pmtiles", mirrorAddress("https://m.example/maps/regions.json", "bern.pmtiles"))
        assertNull(mirrorAddress("https://m.example", "bern.pmtiles"))
        assertNull(mirrorAddress("http://m.example/regions.json", "bern.pmtiles"))
        assertEquals("http://127.0.0.1:8765/bern.pmtiles", mirrorAddress("http://127.0.0.1:8765/regions.json", "bern.pmtiles"))
    }

    @Test
    fun regionFileAddressesSkipsOtherGitHubReleasesInTheSameRepoOnly() {
        val europeFile = "https://github.com/gillohner/pubky-maps-regions/releases/download/2026-12-27-europe/ch.pmtiles"
        val latestList = "https://github.com/gillohner/pubky-maps-regions/releases/latest/download/regions.json"
        val naList = "https://github.com/gillohner/pubky-maps-regions/releases/download/2027-01-03-north-america/regions.json"
        val sameTagList = "https://github.com/gillohner/pubky-maps-regions/releases/download/2026-12-27-europe/regions.json"
        val forkLatestList = "https://github.com/someone/pubky-maps-regions/releases/latest/download/regions.json"
        val customMirror = "https://mirror.example/maps/regions.json"

        // Same GitHub repo, different release (latest or another tag): go straight to the file's URL.
        assertEquals(listOf(europeFile), regionFileAddresses(listOf(latestList), europeFile, "ch.pmtiles"))
        assertEquals(listOf(europeFile), regionFileAddresses(listOf(naList), europeFile, "ch.pmtiles"))
        // Case-insensitive host/owner/repo still matches the same GitHub repository.
        assertEquals(
            listOf(europeFile),
            regionFileAddresses(
                listOf("https://GitHub.com/GilLohner/Pubky-Maps-Regions/releases/latest/download/regions.json"),
                europeFile,
                "ch.pmtiles",
            ),
        )
        // Same release tag (or both releases/latest): collapsed to the single URL.
        assertEquals(listOf(europeFile), regionFileAddresses(listOf(sameTagList), europeFile, "ch.pmtiles"))
        val latestFile = "https://github.com/gillohner/pubky-maps-regions/releases/latest/download/ch.pmtiles"
        assertEquals(listOf(latestFile), regionFileAddresses(listOf(latestList), latestFile, "ch.pmtiles"))
        // A different GitHub repo or a custom mirror is still tried first.
        assertEquals(
            listOf(
                "https://github.com/someone/pubky-maps-regions/releases/latest/download/ch.pmtiles",
                "https://mirror.example/maps/ch.pmtiles",
                europeFile,
            ),
            regionFileAddresses(listOf(forkLatestList, latestList, customMirror), europeFile, "ch.pmtiles"),
        )
        // A tag containing a slash and a malformed GitHub releases path without a tag.
        val slashTagFile = "https://github.com/gillohner/pubky-maps-regions/releases/download/v1/2026/ch.pmtiles"
        val otherSlashList = "https://github.com/gillohner/pubky-maps-regions/releases/download/v1/2027/regions.json"
        val noTagList = "https://github.com/gillohner/pubky-maps-regions/releases/download/regions.json"
        assertEquals(listOf(slashTagFile), regionFileAddresses(listOf(otherSlashList), slashTagFile, "ch.pmtiles"))
        assertEquals(
            listOf("https://github.com/gillohner/pubky-maps-regions/releases/download/ch.pmtiles", slashTagFile),
            regionFileAddresses(listOf(noTagList), slashTagFile, "ch.pmtiles"),
        )
    }

    @Test
    fun aDownloadCountsTheRoomOthersWaitFor() =
        runTest(StandardTestDispatcher()) {
            network.value = NetworkKind.None
            val downloads = engine()
            free = RegionDownloads.ROOM_MARGIN + 1_500
            assertEquals(StartResult.Started, downloads.download(pack("bern"), null, anyNetwork = false))
            // 1,100 bytes wait already: another 1,100 do not fit in 1,500.
            assertIs<StartResult.NoRoom>(downloads.download(pack("chur", seed = 2), null, anyNetwork = false))
        }

    @Test
    fun aFileThatCannotBeReadStartsEmpty() =
        runTest(StandardTestDispatcher()) {
            fileSystem.createDirectories(folder)
            fileSystem.write(folder / RegionDownloads.STATE_FILE) { writeUtf8("{ not json") }
            val downloads = engine()
            assertTrue(downloads.state.value.loaded)
            assertTrue(
                downloads.state.value.installed
                    .isEmpty(),
            )
        }
}
