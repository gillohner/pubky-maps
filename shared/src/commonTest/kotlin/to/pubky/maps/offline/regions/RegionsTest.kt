package to.pubky.maps.offline.regions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.net.NetworkKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** What the screens ask of the regions: when the list is fetched, Download all, and updates on Wi-Fi. */
@OptIn(ExperimentalCoroutinesApi::class)
class RegionsTest {
    private val fileSystem = FakeFileSystem()
    private val folder = "/app/regions".toPath()
    private val network = MutableStateFlow(NetworkKind.Unmetered)
    private val listUrl = "https://lists.example/regions.json"
    private val settings = MutableStateFlow(AppSettings(serverOverrides = mapOf(Service.Regions to listOf(ServerEntry("Test", listUrl)))))
    private val lists = mutableMapOf<String, ByteArray>()
    private val asked = mutableListOf<String>()
    private var free: Long? = null
    private val scopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun stop() = scopes.forEach { it.cancel() }

    /** Serves every file the list names with the bytes the list's sizes call for; the SHA-256 is never right. */
    private val noFiles = RegionFetch { _, _, _, _ -> FetchResult.Unavailable("gone", gone = true) }

    /** The boundaries file each address answers (null: unreachable), for the map's chip. */
    private val boundaryServers = mutableMapOf<String, ByteArray?>()
    private val boundaryAsks = mutableListOf<String>()
    private val boundariesText =
        """{"type":"FeatureCollection","features":[{"type":"Feature","id":"malta","geometry":{"type":"Polygon","coordinates":[[[14,35],[15,35],[15,36],[14,36],[14,35]]]}}]}"""
            .encodeToByteArray()

    private fun TestScope.regions(fetch: RegionFetch = noFiles): Regions {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job()).also { scopes += it }
        val catalog =
            RegionCatalog(
                fileSystem,
                { folder / "manifest.json" },
                { url ->
                    asked += url
                    lists[url] ?: throw IOException("unreachable")
                },
                { listOf(TestSignatures.key) },
                TestSignatures,
            )
        val downloads =
            RegionDownloads(fileSystem, { folder }, { null }, scope, fetch, network, MutableStateFlow(true), { free })
        val boundaries =
            Regions.BoundariesFile(
                fileSystem,
                { url ->
                    boundaryAsks += url
                    boundaryServers[url] ?: throw IOException("unreachable")
                },
                // The test's file is not packed.
                { it },
            )
        return Regions(
            catalog,
            downloads,
            scope,
            settings,
            network,
            { null },
            { free },
            { folder },
            startupDelay = 30.seconds,
            boundariesFile = boundaries,
        )
    }

    private fun boundariesList(): String {
        val sha =
            okio.ByteString
                .of(*boundariesText)
                .sha256()
                .hex()
        return manifestJson()
            .replace(
                Regex("\"boundaries\":\\{[^}]*\\}"),
                "\"boundaries\":${fileJson(
                    "boundaries-europe.geojson.gz",
                    boundariesText.size.toLong(),
                    sha,
                    "https://packs.example/rel",
                )}",
            )
    }

    @Test
    fun theBoundariesComeFromAMirrorWhenTheListsAddressFails() =
        runTest(StandardTestDispatcher()) {
            lists[listUrl] = signedFile(boundariesList())
            // The list's own address fails; the mirror beside the server list's address has the file.
            boundaryServers["https://lists.example/boundaries-europe.geojson.gz"] = boundariesText
            val regions = regions()
            regions.start()
            regions.opened()
            advanceUntilIdle()
            assertNotNull(regions.boundaries.value)
            assertEquals(listOf("https://lists.example/boundaries-europe.geojson.gz"), boundaryAsks)
            assertNotNull(regions.boundaries.value!!.smallestAt(14.5, 35.5, listOf("malta")))
        }

    @Test
    fun theBoundariesAreTriedAgainUntilAServerAnswers() =
        runTest(StandardTestDispatcher()) {
            lists[listUrl] = signedFile(boundariesList())
            val regions = regions()
            regions.start()
            regions.opened()
            advanceTimeBy(5.seconds)
            runCurrent()
            // Both addresses failed once; nothing yet.
            assertEquals(2, boundaryAsks.size)
            assertEquals(null, regions.boundaries.value)
            boundaryServers["https://packs.example/rel/boundaries-europe.geojson.gz"] = boundariesText
            advanceTimeBy(Regions.BOUNDARIES_RETRY_FIRST + 1.seconds)
            runCurrent()
            assertNotNull(regions.boundaries.value)
            assertEquals(4, boundaryAsks.size)
        }

    @Test
    fun theListIsFetchedWhenOfflineMapsOpensAndOnlyThen() =
        runTest(StandardTestDispatcher()) {
            lists[listUrl] = signedFile(manifestJson())
            val regions = regions()
            regions.start()
            advanceTimeBy(60.seconds)
            runCurrent()
            // No region on the phone: the start asks for nothing.
            assertTrue(asked.isEmpty())
            regions.opened()
            advanceUntilIdle()
            assertEquals(listOf(listUrl), asked)
            assertNotNull(regions.catalog.state.value.tree)
            // Opened again the same day: the kept list.
            regions.opened()
            advanceUntilIdle()
            assertEquals(1, asked.size)
            regions.refreshNow()
            advanceUntilIdle()
            assertEquals(2, asked.size)
        }

    @Test
    fun downloadAllChecksTheRoomForAllItsRegionsFirst() =
        runTest(StandardTestDispatcher()) {
            lists[listUrl] = signedFile(manifestJson())
            val regions = regions()
            regions.start()
            regions.opened()
            advanceUntilIdle()
            // Germany's parts: 550,000 + 66,000 bytes; the world map 34,000.
            free = RegionDownloads.ROOM_MARGIN + 600_000
            val messages = mutableListOf<String>()
            // Not backgroundScope: advanceUntilIdle leaves its work alone.
            scopes.first().launch { regions.messages.collect { messages += it } }
            runCurrent()
            regions.downloadAllUnder("germany", anyNetwork = false)
            advanceUntilIdle()
            assertEquals(listOf("Germany needs 0.6\u00A0MB, and this phone has 21\u00A0MB free."), messages)
            assertTrue(
                regions.downloads.state.value.downloads
                    .isEmpty(),
            )
            free = null
            regions.downloadAllUnder("germany", anyNetwork = false)
            runCurrent()
            assertEquals(
                setOf("bayern", "berlin", WORLD_ID),
                regions.downloads.state.value.downloads
                    .map { it.id }
                    .toSet(),
            )
        }

    @Test
    fun aNewerListMovesAFailedDownloadAndItsWorldMapToTheNewAddresses() =
        runTest(StandardTestDispatcher()) {
            fun zeros(size: Long) =
                okio.ByteString
                    .of(*ByteArray(size.toInt()))
                    .sha256()
                    .hex()
            val served = mutableMapOf<String, Long>()
            val fetched = mutableListOf<String>()
            val serving =
                RegionFetch { url, _, size, sink ->
                    fetched += url
                    if (served[url] != size) return@RegionFetch FetchResult.Unavailable("gone", gone = true)
                    sink.write(ByteArray(size.toInt()), size.toInt())
                    FetchResult.Done
                }

            fun list(
                built: String,
                base: String,
            ) = manifestJson(
                built = built,
                world = """{"maxzoom":6,"files":{"tiles":${fileJson("world.pmtiles", 30, zeros(30), base)}}}""",
                regions =
                    listOf(
                        regionJson("europe", "Europe", null, files = false),
                        """{"id":"malta","name":"Malta","parent":"europe","bbox":[14.1,35.7,14.6,36.1],"files":{""" +
                            """"tiles":${fileJson("malta.pmtiles", 100, zeros(100), base)}}}""",
                    ).joinToString(","),
            )
            // The first list's release is gone.
            lists[listUrl] = signedFile(list("2026-12-13T00:00:00Z", "https://packs.example/old"))
            val regions = regions(serving)
            regions.start()
            regions.opened()
            advanceUntilIdle()
            regions.download("malta", anyNetwork = false)
            advanceUntilIdle()
            assertIs<DownloadPhase.Failed>(
                regions.downloads.state.value
                    .download("malta")
                    ?.phase,
            )
            assertIs<DownloadPhase.Failed>(
                regions.downloads.state.value
                    .download(WORLD_ID)
                    ?.phase,
            )
            // A newer list names a release that has the files.
            served["https://packs.example/new/malta.pmtiles"] = 100
            served["https://packs.example/new/world.pmtiles"] = 30
            lists[listUrl] = signedFile(list("2027-01-13T00:00:00Z", "https://packs.example/new"))
            regions.refreshNow()
            advanceUntilIdle()
            regions.downloads.resume("malta")
            advanceUntilIdle()
            val phone = regions.downloads.state.value
            assertNotNull(phone.installed("malta"))
            assertNotNull(phone.world)
            assertTrue(fetched.takeLast(2).all { it.startsWith("https://packs.example/new/") }, fetched.toString())
        }

    @Test
    fun onWifiANewerListUpdatesTheRegionsOnThePhone() =
        runTest(StandardTestDispatcher()) {
            val fetched = mutableListOf<String>()
            val serving =
                RegionFetch { url, _, size, sink ->
                    fetched += url
                    val bytes = ByteArray(size.toInt())
                    sink.write(bytes, bytes.size)
                    FetchResult.Done
                }

            // A list whose files are zeros, with their real SHA-256.
            fun zeros(size: Long) =
                okio.ByteString
                    .of(*ByteArray(size.toInt()))
                    .sha256()
                    .hex()

            fun list(
                built: String,
                mapSize: Long,
            ) = manifestJson(
                built = built,
                world = null,
                regions =
                    listOf(
                        regionJson("europe", "Europe", null, files = false),
                        """{"id":"malta","name":"Malta","parent":"europe","bbox":[14.1,35.7,14.6,36.1],"files":{""" +
                            """"tiles":${fileJson("malta-$mapSize.pmtiles", mapSize, zeros(mapSize))},""" +
                            """"landcover":${fileJson("malta.lc.pmtiles", 10, zeros(10))}}}""",
                    ).joinToString(","),
            )
            lists[listUrl] = signedFile(list("2026-12-13T00:00:00Z", 100))
            val regions = regions(serving)
            regions.start()
            regions.opened()
            advanceUntilIdle()
            regions.download("malta", anyNetwork = false)
            advanceUntilIdle()
            assertNotNull(
                regions.downloads.state.value
                    .installed("malta"),
            )
            assertEquals(2, fetched.size)
            // A newer build changes the map; the phone is on mobile data.
            network.value = NetworkKind.Metered
            lists[listUrl] = signedFile(list("2027-01-13T00:00:00Z", 120))
            regions.refreshNow()
            advanceUntilIdle()
            assertEquals(2, fetched.size)
            val tree = regions.catalog.state.value.tree!!
            assertEquals(
                120L,
                updateBytes(
                    regions.downloads.state.value
                        .installed("malta")!!,
                    tree,
                ),
            )
            // On Wi-Fi it fetches the changed map, and only that.
            network.value = NetworkKind.Unmetered
            advanceUntilIdle()
            assertEquals(3, fetched.size)
            assertTrue(fetched.last().endsWith("malta-120.pmtiles"))
            assertEquals(
                null,
                updateBytes(
                    regions.downloads.state
                        .first { it.downloads.isEmpty() }
                        .installed("malta")!!,
                    tree,
                ),
            )
        }
}
