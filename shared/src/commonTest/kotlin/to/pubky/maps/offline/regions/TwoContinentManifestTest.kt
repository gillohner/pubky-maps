package to.pubky.maps.offline.regions

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.net.NetworkKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Verifies a signed manifest carrying regions from two continents (Europe + North America) whose
 * files live in different GitHub releases (`2026-12-27-europe` and `2027-01-03-north-america`),
 * matching the pipeline's `carry` output.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TwoContinentManifestTest {
    private val fileSystem = FakeFileSystem()
    private val folder = "/app/regions".toPath()
    private val network = MutableStateFlow(NetworkKind.Unmetered)
    private val scopes = mutableListOf<CoroutineScope>()

    private val githubRepo = "https://github.com/gillohner/pubky-maps-regions"
    private val latestListUrl = "$githubRepo/releases/latest/download/regions.json"
    private val europeRelease = "$githubRepo/releases/download/2026-12-27-europe"
    private val northAmericaRelease = "$githubRepo/releases/download/2027-01-03-north-america"
    private val customMirrorUrl = "https://mirror.example/regions/regions.json"

    @AfterTest
    fun stop() = scopes.forEach { it.cancel() }

    private fun bytes(
        seed: Int,
        size: Int,
    ): ByteArray = ByteArray(size) { (it * 17 + seed).toByte() }

    private fun sha256(data: ByteArray): String = data.toByteString().sha256().hex()

    private val chTiles = bytes(1, 300)
    private val chSearch = bytes(2, 120)
    private val chTransit = bytes(3, 180)
    private val nyTiles = bytes(4, 400)
    private val nySearch = bytes(5, 160)
    private val worldTiles = bytes(6, 200)
    private val boundariesJson =
        """{"type":"FeatureCollection","features":[""" +
            """{"type":"Feature","id":"switzerland","geometry":{"type":"Polygon",""" +
            """"coordinates":[[[5.95,45.81],[10.49,45.81],[10.49,47.81],[5.95,47.81],[5.95,45.81]]]}},""" +
            """{"type":"Feature","id":"us-ny","geometry":{"type":"Polygon",""" +
            """"coordinates":[[[-79.76,40.49],[-71.85,40.49],[-71.85,45.01],[-79.76,45.01],[-79.76,40.49]]]}}""" +
            """]}"""
    private val boundariesBytes = boundariesJson.encodeToByteArray()

    private fun twoContinentManifest(): String {
        val boundariesFile =
            fileJson(
                "boundaries.geojson.gz",
                boundariesBytes.size.toLong(),
                sha256(boundariesBytes),
                northAmericaRelease,
            )
        val worldFile =
            fileJson(
                "world.osm-vector.pmtiles",
                worldTiles.size.toLong(),
                sha256(worldTiles),
                northAmericaRelease,
            )
        val regions =
            listOf(
                regionJson("europe", "Europe", null, files = false, bbox = "[-32.68,29.63,46.75,81.47]"),
                """{"id":"switzerland","name":"Switzerland","parent":"europe","bbox":[5.95,45.81,10.49,47.81],""" +
                    """"data":"2026-12-27T01:00:00Z","files":{""" +
                    """"tiles":${fileJson("switzerland.openmaptiles.pmtiles", chTiles.size.toLong(), sha256(chTiles), europeRelease)},""" +
                    """"search":${fileJson("switzerland.search.db", chSearch.size.toLong(), sha256(chSearch), europeRelease)},""" +
                    """"transit":${fileJson("switzerland.transit.pmtiles", chTransit.size.toLong(), sha256(chTransit), europeRelease)}}}""",
                regionJson("north-america", "North America", null, files = false, bbox = "[-179.0,5.0,-50.0,84.0]"),
                regionJson("canada", "Canada", "north-america", files = false, bbox = "[-141.0,41.6,-52.6,83.1]"),
                regionJson("us", "United States", "north-america", files = false, bbox = "[-125.0,24.0,-66.9,49.4]"),
                """{"id":"us-ny","name":"New York","parent":"us","bbox":[-79.76,40.49,-71.85,45.01],""" +
                    """"data":"2027-01-03T02:00:00Z","files":{""" +
                    """"tiles":${fileJson("us-ny.openmaptiles.pmtiles", nyTiles.size.toLong(), sha256(nyTiles), northAmericaRelease)},""" +
                    """"search":${fileJson("us-ny.search.db", nySearch.size.toLong(), sha256(nySearch), northAmericaRelease)}}}""",
            ).joinToString(",")
        val tilesMeta = """"tiles":{"schema":"openmaptiles@3.16.0","tool":"planetiler@0.11.2"}"""
        val searchMeta = """"search":{"schema":"pubky-maps-search@1"}"""
        return """{"format":1,"type":"$MANIFEST_TYPE","built":"2027-01-03T03:00:00Z",""" +
            """"sources":{$tilesMeta,$searchMeta},""" +
            """"boundaries":$boundariesFile,""" +
            """"world":{"maxzoom":6,"sources":{"tiles":{"schema":"shortbread@1.1"}},"files":{"tiles":$worldFile}},""" +
            """"regions":[$regions]}"""
    }

    private val signedManifest = signedFile(twoContinentManifest())

    private fun TestScope.buildRegions(
        serverList: List<String>,
        files: Map<String, ByteArray>,
        fileRequests: MutableList<String>,
        boundaryRequests: MutableList<String>,
    ): Regions {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job()).also { scopes += it }
        val settings =
            MutableStateFlow(
                AppSettings(
                    serverOverrides =
                        mapOf(
                            Service.Regions to serverList.mapIndexed { idx, url -> ServerEntry("S$idx", url) },
                        ),
                ),
            )
        val catalog =
            RegionCatalog(
                fileSystem = fileSystem,
                keptFile = { folder / "manifest.json" },
                fetch = { url -> files[url] ?: throw IOException("404: $url") },
                trustedKeys = { listOf(TestSignatures.key) },
                verifier = TestSignatures,
            )
        val downloads =
            RegionDownloads(
                fileSystem = fileSystem,
                internalFolder = { folder },
                external = { null },
                scope = scope,
                fetch =
                    RegionFetch { url, _, size, sink ->
                        fileRequests += url
                        val payload = files[url] ?: return@RegionFetch FetchResult.Unavailable("missing", gone = true)
                        if (payload.size.toLong() != size) return@RegionFetch FetchResult.Unavailable("wrong size")
                        sink.write(payload, payload.size)
                        FetchResult.Done
                    },
                network = network,
                wifiOnly = MutableStateFlow(true),
                mirrors = { settings.value.servers[Service.Regions].map { it.url } },
            )
        val boundaries =
            Regions.BoundariesFile(
                fileSystem = fileSystem,
                fetch = { url ->
                    boundaryRequests += url
                    files[url] ?: throw IOException("404: $url")
                },
                gunzip = { it },
            )
        return Regions(
            catalog = catalog,
            downloads = downloads,
            scope = scope,
            settings = settings,
            network = network,
            removable = { null },
            freeSpace = { null },
            internal = { folder },
            startupDelay = 30.seconds,
            boundariesFile = boundaries,
        )
    }

    @Test
    fun catalogNoticeAndDownloadsWorkAcrossTwoContinentsAndSkipCrossReleaseGitHubAsks() =
        runTest(StandardTestDispatcher()) {
            val files =
                mapOf(
                    latestListUrl to signedManifest,
                    "$northAmericaRelease/boundaries.geojson.gz" to boundariesBytes,
                    "$northAmericaRelease/world.osm-vector.pmtiles" to worldTiles,
                    "$europeRelease/switzerland.openmaptiles.pmtiles" to chTiles,
                    "$europeRelease/switzerland.search.db" to chSearch,
                    "$europeRelease/switzerland.transit.pmtiles" to chTransit,
                    "$northAmericaRelease/us-ny.openmaptiles.pmtiles" to nyTiles,
                    "$northAmericaRelease/us-ny.search.db" to nySearch,
                )
            val fileRequests = mutableListOf<String>()
            val boundaryRequests = mutableListOf<String>()
            val regions = buildRegions(listOf(latestListUrl), files, fileRequests, boundaryRequests)

            regions.start()
            regions.opened()
            advanceUntilIdle()

            val tree = assertNotNull(regions.catalog.state.value.tree)
            assertEquals(listOf("europe", "north-america"), tree.roots.map { it.id })
            assertEquals(listOf("canada", "us"), tree.partsOf("north-america").map { it.id })
            assertEquals(listOf("us-ny"), tree.partsOf("us").map { it.id })
            assertEquals(listOf("United States", "North America"), tree.ancestors("us-ny"))
            assertEquals(listOf("us-ny"), tree.search("new york").map { it.id })

            val boundaries = assertNotNull(regions.boundaries.value)
            // Boundaries file from the North America release did not waste a 404 beside releases/latest.
            assertEquals(listOf("$northAmericaRelease/boundaries.geojson.gz"), boundaryRequests)

            // Download chip finds New York in North America and Switzerland in Europe.
            val emptyPhone = regions.downloads.state.value
            val nyNotice = regionNotice(true, 10.0, -74.006, 40.7128, tree, boundaries, emptyPhone)
            assertEquals(RegionNotice.Download("us-ny", "New York", nyTiles.size.toLong() + nySearch.size), nyNotice)
            val zurichNotice = regionNotice(true, 10.0, 8.54, 47.37, tree, boundaries, emptyPhone)
            assertEquals(
                RegionNotice.Download("switzerland", "Switzerland", chTiles.size.toLong() + chSearch.size + chTransit.size),
                zurichNotice,
            )

            // Download carried Europe region + current North America region: no 404s beside releases/latest.
            regions.download("switzerland", anyNetwork = false)
            regions.download("us-ny", anyNetwork = false)
            advanceUntilIdle()

            val phone = regions.downloads.state.value
            assertNotNull(phone.installed("switzerland"))
            assertNotNull(phone.installed("us-ny"))
            assertNotNull(phone.world)
            assertTrue(fileRequests.none { it.contains("/releases/latest/download/") }, "unexpected latest asks: $fileRequests")
            assertEquals(
                listOf(
                    "$europeRelease/switzerland.openmaptiles.pmtiles",
                    "$europeRelease/switzerland.search.db",
                    "$europeRelease/switzerland.transit.pmtiles",
                    "$northAmericaRelease/world.osm-vector.pmtiles",
                    "$northAmericaRelease/us-ny.openmaptiles.pmtiles",
                    "$northAmericaRelease/us-ny.search.db",
                ),
                fileRequests,
            )
            assertNull(regionNotice(true, 10.0, -74.006, 40.7128, tree, boundaries, phone))
            assertNull(regionNotice(true, 10.0, 8.54, 47.37, tree, boundaries, phone))
        }

    @Test
    fun customMirrorStillTriesBesideTheListThenFallsBackToCarriedReleaseUrlAfter404() =
        runTest(StandardTestDispatcher()) {
            // Custom mirror serves the manifest only; boundaries and Switzerland's carried files are 404 there.
            val files =
                mapOf(
                    customMirrorUrl to signedManifest,
                    "$northAmericaRelease/boundaries.geojson.gz" to boundariesBytes,
                    "$northAmericaRelease/world.osm-vector.pmtiles" to worldTiles,
                    "$europeRelease/switzerland.openmaptiles.pmtiles" to chTiles,
                    "$europeRelease/switzerland.search.db" to chSearch,
                    "$europeRelease/switzerland.transit.pmtiles" to chTransit,
                )
            val fileRequests = mutableListOf<String>()
            val boundaryRequests = mutableListOf<String>()
            val regions = buildRegions(listOf(customMirrorUrl), files, fileRequests, boundaryRequests)

            regions.start()
            regions.opened()
            advanceUntilIdle()

            assertEquals(
                listOf(
                    "https://mirror.example/regions/boundaries.geojson.gz",
                    "$northAmericaRelease/boundaries.geojson.gz",
                ),
                boundaryRequests,
            )

            regions.download("switzerland", anyNetwork = false)
            advanceUntilIdle()

            val phone = regions.downloads.state.value
            assertNotNull(phone.installed("switzerland"))
            assertNotNull(phone.world)
            // Every file tried the mirror first (404), then succeeded from its carried GitHub release URL.
            assertEquals(
                listOf(
                    "https://mirror.example/regions/switzerland.openmaptiles.pmtiles",
                    "$europeRelease/switzerland.openmaptiles.pmtiles",
                    "https://mirror.example/regions/switzerland.search.db",
                    "$europeRelease/switzerland.search.db",
                    "https://mirror.example/regions/switzerland.transit.pmtiles",
                    "$europeRelease/switzerland.transit.pmtiles",
                    "https://mirror.example/regions/world.osm-vector.pmtiles",
                    "$northAmericaRelease/world.osm-vector.pmtiles",
                ),
                fileRequests,
            )
        }

    @Test
    fun remoteTransitRangeFetchSkipsOtherReleaseOnSameGitHubRepoWhileTryingCustomMirrorFirst() =
        runTest {
            val payload = ByteArray(120) { (it + 1).toByte() }
            val carriedTransit =
                RegionFile(
                    url = "$europeRelease/switzerland.transit.pmtiles",
                    size = payload.size.toLong(),
                    sha256 = sha256(payload),
                )
            val requests = mutableListOf<String>()
            val client =
                HttpClient(MockEngine) {
                    engine {
                        addHandler { req ->
                            val url = req.url.toString()
                            requests += url
                            if (url == carriedTransit.url) {
                                val bounds =
                                    req.headers[HttpHeaders.Range]!!
                                        .removePrefix("bytes=")
                                        .split('-')
                                        .map { it.toInt() }
                                respond(
                                    content = payload.copyOfRange(bounds[0], bounds[1] + 1),
                                    status = HttpStatusCode.PartialContent,
                                    headers = headersOf(HttpHeaders.ContentRange, "bytes ${bounds[0]}-${bounds[1]}/${payload.size}"),
                                )
                            } else {
                                respond(content = "", status = HttpStatusCode.NotFound)
                            }
                        }
                    }
                }
            val fetcher = HttpRegionRangeFetch { client }
            val slice =
                fetcher.readRange(
                    file = carriedTransit,
                    mirrors = listOf(customMirrorUrl, latestListUrl),
                    offset = 10,
                    length = 20,
                )
            assertContentEquals(payload.copyOfRange(10, 30), slice)
            assertEquals(
                listOf(
                    "https://mirror.example/regions/switzerland.transit.pmtiles",
                    "$europeRelease/switzerland.transit.pmtiles",
                ),
                requests,
            )
        }
}
