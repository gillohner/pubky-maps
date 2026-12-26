package to.pubky.maps.offline

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.UserAgent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceKind
import org.maplibre.compose.resource.MapResourceLoad
import to.pubky.maps.TestClock
import to.pubky.maps.config.ServerDefaults
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class OfflineMapResourcesTest {
    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val clock = TestClock(now)
    private val tile = "https://tiles.example.org/planet/14/8580/5738.pbf"
    private val style = "https://tiles.example.org/styles/liberty"

    private fun resources(
        downloading: Boolean = true,
        engine: MockEngine,
        onClientMade: () -> Unit = {},
        offlineStyles: Set<String> = setOf(style),
        local: LocalMapFiles? = null,
        fetchedNewData: () -> Unit = {},
    ) = OfflineMapResources(
        {
            onClientMade()
            HttpClient(engine) {
                expectSuccess = false
                install(UserAgent) { agent = "PubkyMaps/1.0" }
            }
        },
        downloading = { downloading },
        clock = clock,
        fetchedNewData = fetchedNewData,
        keepsCopy = { it in offlineStyles },
        local = local,
    )

    /** Map files on the phone under one address: a style, one tile, and an empty tile beside it. */
    private val onPhone =
        object : LocalMapFiles {
            val origin = "https://regions.example.invalid/"
            val read = ArrayList<String>()

            override fun holds(url: String): Boolean = url.startsWith(origin)

            override suspend fun read(url: String): LocalMapFile {
                read += url
                return when (url.removePrefix(origin)) {
                    "style/colorful.json" -> LocalMapFile.Bytes("{}".encodeToByteArray())
                    "tiles/14/8625/5753" -> LocalMapFile.Bytes(byteArrayOf(26, 2))
                    "tiles/14/8626/5753" -> LocalMapFile.Empty
                    else -> LocalMapFile.Missing
                }
            }
        }

    @Test
    fun mapFilesOnThePhoneAreAnsweredFromThemAndNeverFetched() =
        runTest {
            var made = 0
            val engine = MockEngine { respond("from the network") }
            // No download runs: the provider would leave a tile to MapLibre's own client.
            val resources = resources(downloading = false, engine = engine, onClientMade = { made++ }, local = onPhone)
            for (kind in listOf(MapResourceKind.Style, MapResourceKind.Tile, MapResourceKind.Glyphs, MapResourceKind.SpriteImage)) {
                assertTrue(resources.accepts("${onPhone.origin}anything", kind))
            }
            assertFalse(resources.accepts(tile, MapResourceKind.Tile))

            val tileLoad = assertIs<MapResourceLoad.Bytes>(resources.load(offline = false, url = "${onPhone.origin}tiles/14/8625/5753"))
            assertContentEquals(byteArrayOf(26, 2), tileLoad.bytes)
            // Expired at once and to be checked first: the map cache's copy never answers in a pack's place.
            assertEquals(now, tileLoad.expires)
            assertTrue(tileLoad.mustRevalidate)
            val empty = assertIs<MapResourceLoad.NoContent>(resources.load(offline = false, url = "${onPhone.origin}tiles/14/8626/5753"))
            assertEquals(now, empty.expires)
            val missing = assertIs<MapResourceLoad.Failed>(resources.load(offline = false, url = "${onPhone.origin}glyphs/none/0-255.pbf"))
            assertEquals(MapResourceError.NotFound, missing.reason)
            // An offline download's request for them too, and a copy MapLibre holds does not stand in.
            assertIs<MapResourceLoad.Bytes>(
                resources.load(offline = true, url = "${onPhone.origin}style/colorful.json", priorExpires = now + 1.hours),
            )
            assertEquals(4, onPhone.read.size)
            assertEquals(0, made)
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun withoutMapFilesOnThePhoneNothingChanges() {
        val idle = resources(downloading = false, engine = MockEngine { respond("") })
        assertFalse(idle.accepts("${onPhone.origin}tiles/14/8625/5753", MapResourceKind.Tile))
        assertTrue(idle.accepts("${onPhone.origin}style/colorful.json", MapResourceKind.Style))
    }

    @Test
    fun theClientIsMadeByTheFirstRequestNotAtStart() =
        runTest {
            var made = 0
            val resources = resources(engine = MockEngine { respond("") }, onClientMade = { made++ })
            // Set up at app start and asked about every request of the map: no client yet.
            assertTrue(resources.accepts(tile, MapResourceKind.Tile))
            assertTrue(resources.accepts(style, MapResourceKind.Style))
            assertEquals(0, made)
            resources.load(offline = true, url = tile)
            resources.load(offline = false, url = tile)
            assertEquals(1, made)
        }

    @Test
    fun aDownloadsRequestThatGetsDataSaysSo() =
        runTest {
            var fetched = 0
            val ok = resources(engine = MockEngine { respond(byteArrayOf(1)) }) { fetched++ }
            ok.load(offline = true, url = tile)
            assertEquals(1, fetched)
            // The map's own requests, an unchanged copy and a failure fetched no new map data.
            ok.load(offline = false, url = tile)
            resources(engine = MockEngine { respond("", HttpStatusCode.NotModified) }) { fetched++ }.load(offline = true, url = tile)
            resources(engine = MockEngine { respond("", HttpStatusCode.BadGateway) }) { fetched++ }.load(offline = true, url = tile)
            assertEquals(1, fetched)
        }

    @Test
    fun takesOverTheMapsStylesAlwaysAndEveryOtherRequestOnlyWhileADownloadRuns() {
        val engine = MockEngine { respond("") }
        val downloading = resources(downloading = true, engine = engine)
        val idle = resources(downloading = false, engine = engine)
        for (kind in listOf(MapResourceKind.Tile, MapResourceKind.Source, MapResourceKind.Glyphs, MapResourceKind.SpriteImage)) {
            assertTrue(downloading.accepts(tile, kind), "$kind while downloading")
            assertFalse(idle.accepts(tile, kind), "$kind without a download")
        }
        assertTrue(idle.accepts(style, MapResourceKind.Style))
        assertTrue(idle.accepts("http://127.0.0.1:18493/light.json", MapResourceKind.Style))
        // Only what comes from a server.
        assertFalse(downloading.accepts("asset://styles/local.json", MapResourceKind.Style))
        assertFalse(idle.accepts("asset://styles/local.json", MapResourceKind.Style))
    }

    /** A server that cannot answer, in each way: no connection to it, a server error, too busy. */
    private fun unreachable(asked: () -> Unit = {}): Map<String, MockEngine> =
        mapOf(
            "no connection" to
                MockEngine {
                    asked()
                    throw IOException("Failed to connect to tiles.example.org")
                },
            "502" to
                MockEngine {
                    asked()
                    respond("", HttpStatusCode.BadGateway)
                },
            "429" to
                MockEngine {
                    asked()
                    respond("", HttpStatusCode.TooManyRequests)
                },
        )

    @Test
    fun anOfflineAreasExpiredStyleWhoseServerCannotBeReachedKeepsTheCopyTheMapDrew() =
        runTest {
            // OpenFreeMap's style a day after it was fetched (max-age=86400); MapLibre gave the map
            // the expired copy and asks the server whether it changed.
            val modified = Instant.parse("2026-11-22T18:54:46Z")
            val expired = now - 1.hours
            var asked = 0
            for ((way, engine) in unreachable { asked++ }) {
                val load =
                    resources(downloading = false, engine = engine).load(
                        offline = false,
                        url = style,
                        priorModified = modified,
                        priorExpires = expired,
                    )
                // Unchanged with its own dates: still expired, so the next load asks again.
                val kept = assertIs<MapResourceLoad.NotModified>(load, way)
                assertEquals(modified, kept.modified)
                assertEquals(expired, kept.expires)
            }
            assertEquals(3, asked)
            // An etag alone says MapLibre has a copy too.
            for ((way, engine) in unreachable()) {
                val load = resources(engine = engine).load(offline = false, url = style, priorEtag = "W/\"abc\"")
                assertIs<MapResourceLoad.NotModified>(load, way)
            }
        }

    @Test
    fun anOfflineAreasStyleHeldBackToRevalidateIsGivenFromTheCacheWhenItsServerCannotBeReached() =
        runTest {
            // A style served must-revalidate: MapLibre gives the map no copy before the server said
            // it is unchanged, and hands it to the request instead.
            val cached = "{\"version\": 8}".encodeToByteArray()
            val modified = Instant.parse("2026-11-22T18:54:46Z")
            for ((way, engine) in unreachable()) {
                val load =
                    resources(downloading = false, engine = engine).load(
                        offline = false,
                        url = style,
                        priorEtag = "W/\"abc\"",
                        priorModified = modified,
                        priorData = cached,
                    )
                val copy = assertIs<MapResourceLoad.Bytes>(load, way)
                assertContentEquals(cached, copy.bytes)
                assertEquals("W/\"abc\"", copy.etag)
                assertTrue(copy.mustRevalidate)
                assertEquals(modified, copy.modified)
                assertEquals(null, copy.expires)
            }
        }

    @Test
    fun aServersAnswerAboutTheResourceAndARequestWithoutACopyStillFail() =
        runTest {
            val cached = "{\"version\": 8}".encodeToByteArray()

            suspend fun load(
                status: HttpStatusCode,
                offline: Boolean = false,
                withCopy: Boolean = true,
            ) = resources(engine = MockEngine { respond("", status) }).load(
                offline = offline,
                url = style,
                priorEtag = if (withCopy) "W/\"abc\"" else null,
                priorExpires = if (withCopy) now - 1.hours else null,
                priorData = if (withCopy) cached else null,
            )
            // The server says the style is gone or refused: the map hands over to the next server.
            assertEquals(MapResourceError.NotFound, assertIs<MapResourceLoad.Failed>(load(HttpStatusCode.NotFound)).reason)
            assertEquals(MapResourceError.Other, assertIs<MapResourceLoad.Failed>(load(HttpStatusCode.Forbidden)).reason)
            // Not an offline area's style: the map hands over to the next server, whose tiles it can fetch.
            val online =
                resources(engine = MockEngine { respond("", HttpStatusCode.BadGateway) }, offlineStyles = emptySet()).load(
                    offline = false,
                    url = style,
                    priorEtag = "W/\"abc\"",
                    priorExpires = now - 1.hours,
                    priorData = cached,
                )
            assertEquals(MapResourceError.Server, assertIs<MapResourceLoad.Failed>(online).reason)
            // Nothing cached to keep.
            assertEquals(
                MapResourceError.Server,
                assertIs<MapResourceLoad.Failed>(load(HttpStatusCode.BadGateway, withCopy = false)).reason,
            )
            val offline = MockEngine { throw IOException("Unable to resolve host") }
            val none = resources(engine = offline).load(offline = false, url = style)
            assertEquals(MapResourceError.Connection, assertIs<MapResourceLoad.Failed>(none).reason)
            // A download's request is not the map's: it fails as before.
            assertEquals(MapResourceError.Server, assertIs<MapResourceLoad.Failed>(load(HttpStatusCode.BadGateway, offline = true)).reason)
        }

    @Test
    fun aTileComesWithItsCacheHeadersAndTheAppsUserAgent() =
        runTest {
            var userAgent: String? = null
            val engine =
                MockEngine { request ->
                    userAgent = request.headers[HttpHeaders.UserAgent]
                    respond(
                        byteArrayOf(1, 2, 3),
                        HttpStatusCode.OK,
                        headersOf(
                            HttpHeaders.ETag to listOf("W/\"abc\""),
                            HttpHeaders.CacheControl to listOf("max-age=86400", "public"),
                            HttpHeaders.LastModified to listOf("Sun, 22 Nov 2026 18:54:46 GMT"),
                        ),
                    )
                }
            val load = assertIs<MapResourceLoad.Bytes>(resources(engine = engine).load(offline = true, url = tile))
            assertContentEquals(byteArrayOf(1, 2, 3), load.bytes)
            assertEquals("W/\"abc\"", load.etag)
            assertFalse(load.mustRevalidate)
            assertEquals(now.epochSeconds + 86_400, load.expires?.epochSeconds)
            assertEquals(Instant.parse("2026-11-22T18:54:46Z"), load.modified)
            assertEquals("PubkyMaps/1.0", userAgent)
        }

    @Test
    fun aCachedCopyIsRevalidated() =
        runTest {
            var ifNoneMatch: String? = null
            var ifModifiedSince: String? = null
            val engine =
                MockEngine { request ->
                    ifNoneMatch = request.headers[HttpHeaders.IfNoneMatch]
                    ifModifiedSince = request.headers[HttpHeaders.IfModifiedSince]
                    respond("", HttpStatusCode.NotModified, headersOf(HttpHeaders.Expires, "Fri, 21 Nov 2036 02:54:58 GMT"))
                }
            val load =
                resources(engine = engine).load(
                    offline = false,
                    url = tile,
                    priorEtag = "W/\"abc\"",
                    priorModified = Instant.parse("2026-11-22T18:54:46Z"),
                )
            assertEquals(Instant.parse("2036-11-21T02:54:58Z"), assertIs<MapResourceLoad.NotModified>(load).expires)
            assertEquals("W/\"abc\"", ifNoneMatch)
            assertEquals("Sun, 22 Nov 2026 18:54:46 GMT", ifModifiedSince)
        }

    @Test
    fun aCopyHeldBackToRevalidateIsTheDataWhenTheServerSaysItIsUnchanged() =
        runTest {
            val cached = "{\"version\": 8}".encodeToByteArray()
            val engine =
                MockEngine {
                    respond("", HttpStatusCode.NotModified, headersOf(HttpHeaders.CacheControl, "max-age=0, must-revalidate"))
                }
            val load =
                resources(engine = engine, offlineStyles = emptySet()).load(
                    offline = false,
                    url = style,
                    priorEtag = "W/\"abc\"",
                    priorModified = Instant.parse("2026-11-22T18:54:46Z"),
                    priorData = cached,
                )
            // MapLibre gave the map nothing yet: an answer without data would leave it without a style.
            val copy = assertIs<MapResourceLoad.Bytes>(load)
            assertContentEquals(cached, copy.bytes)
            assertEquals("W/\"abc\"", copy.etag)
            assertTrue(copy.mustRevalidate)
            assertEquals(Instant.parse("2026-11-22T18:54:46Z"), copy.modified)
            assertEquals(now, copy.expires)
            // A copy the map has already is only unchanged.
            assertIs<MapResourceLoad.NotModified>(
                resources(engine = engine).load(offline = false, url = style, priorEtag = "W/\"abc\"", priorExpires = now - 1.hours),
            )
        }

    @Test
    fun onlyMustRevalidateHoldsACopyBackAsMapLibreReadsCacheControl() =
        runTest {
            suspend fun mustRevalidate(cacheControl: String) =
                assertIs<MapResourceLoad.Bytes>(
                    resources(
                        engine = MockEngine { respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.CacheControl, cacheControl)) },
                    ).load(offline = false, url = style),
                ).mustRevalidate
            // VersaTiles serves its styles no-cache; MapLibre's own client keeps them as usable copies,
            // so the map draws one at once instead of waiting for the server at every load.
            assertFalse(mustRevalidate("no-cache"))
            assertTrue(mustRevalidate("max-age=0, must-revalidate"))
            assertFalse(mustRevalidate("max-age=86400, public"))
        }

    @Test
    fun aMapRequestWhoseCachedCopyIsFreshIsAnsweredUnchangedWithoutAskingTheServer() =
        runTest {
            // The map server is unreachable (killed with a connection open, as run 45865109025 saw).
            var asked = 0
            val unreachable =
                MockEngine {
                    asked++
                    throw IOException("unexpected end of stream")
                }
            val modified = Instant.parse("2026-11-22T18:54:46Z")
            val expires = now + 1.hours
            // The style of a map made while a download runs, which MapLibre already gave it from the cache.
            val load =
                assertIs<MapResourceLoad.NotModified>(
                    resources(engine = unreachable).load(
                        offline = false,
                        url = "https://tiles.example.org/styles/liberty",
                        priorEtag = "W/\"abc\"",
                        priorModified = modified,
                        priorExpires = expires,
                    ),
                )
            assertEquals(modified, load.modified)
            assertEquals(expires, load.expires)
            assertEquals(0, asked)
        }

    @Test
    fun aStaleCopyAndADownloadsRequestStillAskTheServer() =
        runTest {
            var asked = 0
            val engine =
                MockEngine {
                    asked++
                    respond("", HttpStatusCode.NotModified)
                }
            val resources = resources(engine = engine)
            // A map's copy that has expired is revalidated, as MapLibre's own client would.
            resources.load(offline = false, url = tile, priorEtag = "W/\"abc\"", priorExpires = now - 1.seconds)
            assertEquals(1, asked)
            // So is one with no expiry date.
            resources.load(offline = false, url = tile, priorEtag = "W/\"abc\"")
            assertEquals(2, asked)
            // A download's request always asks: it is how an update check finds new map data.
            resources.load(offline = true, url = tile, priorEtag = "W/\"abc\"", priorExpires = now + 1.hours)
            assertEquals(3, asked)
        }

    @Test
    fun failuresAreAnsweredAsMapLibreWouldTakeThem() =
        runTest {
            fun failure(
                status: HttpStatusCode,
                headers: Map<String, String> = emptyMap(),
            ) = MockEngine { respond("", status, headersOf(*headers.map { it.key to listOf(it.value) }.toTypedArray())) }

            suspend fun load(engine: MockEngine) = resources(engine = engine).load(offline = true, url = tile)

            assertIs<MapResourceLoad.NoContent>(load(failure(HttpStatusCode.NoContent)))
            assertEquals(MapResourceError.NotFound, assertIs<MapResourceLoad.Failed>(load(failure(HttpStatusCode.NotFound))).reason)
            val busy =
                assertIs<MapResourceLoad.Failed>(load(failure(HttpStatusCode.TooManyRequests, mapOf(HttpHeaders.RetryAfter to "30"))))
            assertEquals(MapResourceError.RateLimit, busy.reason)
            assertEquals(now.epochSeconds + 30, busy.retryAfter?.epochSeconds)
            assertEquals(MapResourceError.Server, assertIs<MapResourceLoad.Failed>(load(failure(HttpStatusCode.BadGateway))).reason)
            assertEquals(MapResourceError.Other, assertIs<MapResourceLoad.Failed>(load(failure(HttpStatusCode.Forbidden))).reason)
            val offline = MockEngine { throw IOException("Unable to resolve host") }
            val connection = assertIs<MapResourceLoad.Failed>(load(offline))
            assertEquals(MapResourceError.Connection, connection.reason)
            assertEquals("Unable to resolve host", connection.message)
        }

    @Test
    fun aDownloadSendsAtMostFourRequestsAtATimeTheMapAsManyAsItNeeds() =
        runTest {
            var running = 0
            var most = 0
            val release = CompletableDeferred<Unit>()
            // The engine runs on the test's thread, so the counts need no locking.
            val engine =
                MockEngine(
                    MockEngineConfig().apply {
                        dispatcher = UnconfinedTestDispatcher(testScheduler)
                        addHandler {
                            running++
                            most = maxOf(most, running)
                            release.await()
                            running--
                            respond("tile")
                        }
                    },
                )
            val resources = resources(engine = engine)
            val download = (1..12).map { async { resources.load(offline = true, url = "$tile?$it") } }
            runCurrent()
            assertEquals(OfflineLimits.PARALLEL_REQUESTS, most)
            val map = (1..6).map { async { resources.load(offline = false, url = "$tile?map$it") } }
            runCurrent()
            assertEquals(OfflineLimits.PARALLEL_REQUESTS + 6, most)
            release.complete(Unit)
            (download + map).awaitAll().forEach { assertIs<MapResourceLoad.Bytes>(it) }
        }

    @Test
    fun aMapsStyleWithAHeldBackCopyUsesShorterTimeouts() =
        runTest {
            val recorded = ArrayList<HttpTimeoutConfig?>()
            val engine =
                MockEngine { request ->
                    recorded += request.getCapabilityOrNull(HttpTimeoutCapability)
                    respond("", HttpStatusCode.NotModified)
                }
            val resources = resources(engine = engine)
            val cached = "{\"version\": 8}".encodeToByteArray()

            // A map's style request with priorData (must-revalidate) overrides the download timeouts.
            resources.load(offline = false, url = style, priorData = cached, style = true)
            val shortConfig = assertNotNull(recorded.single())
            assertEquals(2_000L, shortConfig.connectTimeoutMillis)
            assertEquals(3_000L, shortConfig.requestTimeoutMillis)
            assertEquals(3_000L, shortConfig.socketTimeoutMillis)

            // Without priorData, for non-style resources, or for a download, the client defaults stay.
            resources.load(offline = false, url = style, priorData = null, style = true)
            resources.load(offline = false, url = tile, priorData = cached, style = false)
            resources.load(offline = true, url = style, priorData = cached, style = true)
            assertEquals(listOf(null, null, null), recorded.drop(1))
        }

    @Test
    fun aHungMustRevalidateStyleTimesOutAtTheShortTimeoutAndDrawsItsCachedCopy() =
        runTest {
            val cached = "{\"version\": 8}".encodeToByteArray()
            val engine =
                MockEngine(
                    MockEngineConfig().apply {
                        dispatcher = StandardTestDispatcher(testScheduler)
                        addHandler {
                            // Server never answers within the 30 s client timeout.
                            delay(35_000)
                            respond("{}", HttpStatusCode.OK)
                        }
                    },
                )
            val resources =
                timeoutResources(engine = engine, keepsCopy = { it == style })
            val load =
                assertIs<MapResourceLoad.Bytes>(
                    resources.load(
                        offline = false,
                        url = style,
                        priorEtag = "W/\"abc\"",
                        priorData = cached,
                        style = true,
                    ),
                )
            assertContentEquals(cached, load.bytes)
            assertTrue(load.mustRevalidate)
            assertEquals(3_000L, testScheduler.currentTime)
        }

    @Test
    fun aSlowMustRevalidateStyleOutsideAnOfflineAreaRetriesOnceWithTheClientsTimeouts() =
        runTest {
            val cached = "{\"version\": 8}".encodeToByteArray()
            val fresh = "{\"version\": 8, \"name\": \"fresh\"}".encodeToByteArray()
            val recorded = ArrayList<HttpTimeoutConfig?>()
            var keepsCopyCallsBeforeFirstRequest = 0
            var keepsCopyCalls = 0
            val engine =
                MockEngine(
                    MockEngineConfig().apply {
                        dispatcher = StandardTestDispatcher(testScheduler)
                        addHandler { request ->
                            if (recorded.isEmpty()) keepsCopyCallsBeforeFirstRequest = keepsCopyCalls
                            recorded += request.getCapabilityOrNull(HttpTimeoutCapability)
                            delay(5_000)
                            respond(fresh, HttpStatusCode.OK)
                        }
                    },
                )
            val nonArea =
                timeoutResources(
                    engine = engine,
                    keepsCopy = {
                        keepsCopyCalls++
                        false
                    },
                )
            val freshLoad =
                assertIs<MapResourceLoad.Bytes>(
                    nonArea.load(
                        offline = false,
                        url = style,
                        priorEtag = "W/\"abc\"",
                        priorData = cached,
                        style = true,
                    ),
                )
            assertContentEquals(fresh, freshLoad.bytes)
            assertEquals(0, keepsCopyCallsBeforeFirstRequest)
            assertEquals(1, keepsCopyCalls)
            assertEquals(2, recorded.size)
            assertEquals(3_000L, assertNotNull(recorded[0]).requestTimeoutMillis)
            val clientTimeout = assertNotNull(recorded[1])
            assertEquals(10_000L, clientTimeout.connectTimeoutMillis)
            assertEquals(30_000L, clientTimeout.requestTimeoutMillis)

            // On the same 5 s server, an offline area's style keeps its cached copy at 3 s (1 request).
            val areaTime = testScheduler.currentTime
            val areaLoad =
                assertIs<MapResourceLoad.Bytes>(
                    timeoutResources(engine = engine, keepsCopy = { it == style }).load(
                        offline = false,
                        url = style,
                        priorEtag = "W/\"abc\"",
                        priorData = cached,
                        style = true,
                    ),
                )
            assertContentEquals(cached, areaLoad.bytes)
            assertTrue(areaLoad.mustRevalidate)
            assertEquals(3_000L, testScheduler.currentTime - areaTime)
            assertEquals(3, recorded.size)
        }

    @Test
    fun aMustRevalidateStyleOutsideAnOfflineAreaDoesNotRetryOn503OrRefusedConnection() =
        runTest {
            val cached = "{\"version\": 8}".encodeToByteArray()
            var requests = 0
            val engine503 =
                MockEngine {
                    requests++
                    respond("", HttpStatusCode.ServiceUnavailable)
                }
            val serverFailure =
                assertIs<MapResourceLoad.Failed>(
                    timeoutResources(engine = engine503, keepsCopy = { false }).load(
                        offline = false,
                        url = style,
                        priorEtag = "W/\"abc\"",
                        priorData = cached,
                        style = true,
                    ),
                )
            assertEquals(MapResourceError.Server, serverFailure.reason)
            assertEquals(1, requests)

            var refusedRequests = 0
            val engineRefused =
                MockEngine {
                    refusedRequests++
                    throw IOException("Connection refused")
                }
            val connectionFailure =
                assertIs<MapResourceLoad.Failed>(
                    timeoutResources(engine = engineRefused, keepsCopy = { false }).load(
                        offline = false,
                        url = style,
                        priorEtag = "W/\"abc\"",
                        priorData = cached,
                        style = true,
                    ),
                )
            assertEquals(MapResourceError.Connection, connectionFailure.reason)
            assertEquals(1, refusedRequests)
        }

    private fun timeoutResources(
        engine: MockEngine,
        keepsCopy: suspend (String) -> Boolean,
    ) = OfflineMapResources(
        {
            HttpClient(engine) {
                expectSuccess = false
                install(HttpTimeout) {
                    connectTimeoutMillis = 10_000
                    requestTimeoutMillis = 30_000
                }
            }
        },
        downloading = { false },
        clock = clock,
        keepsCopy = keepsCopy,
    )

    @Test
    fun blankAndPartlyBlankAerialTilesAreFilteredToNoContentOrTransparentPng() =
        runTest {
            val ignBlank =
                "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTHOIMAGERY.ORTHOPHOTOS" +
                    "&STYLE=normal&FORMAT=image/jpeg&TILEMATRIXSET=PM&TILEMATRIX=16&TILEROW=22900&TILECOL=34149"
            val ignPartlyBlank =
                "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTHOIMAGERY.ORTHOPHOTOS" +
                    "&STYLE=normal&FORMAT=image/jpeg&TILEMATRIXSET=PM&TILEMATRIX=13&TILEROW=2862&TILECOL=4268"
            val sentinelTile = "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/14/5738/8580.jpg"
            val blankBytes = byteArrayOf(1, 2, 3)
            val partialBytes = byteArrayOf(4, 5, 6)
            val pngBytes = byteArrayOf(-119, 80, 78, 71)
            val realBytes = byteArrayOf(7, 8, 9)
            val engine =
                MockEngine { request ->
                    when (request.url.toString()) {
                        ignBlank -> {
                            respond(
                                blankBytes,
                                HttpStatusCode.OK,
                                headersOf(
                                    HttpHeaders.ContentType to listOf("image/jpeg"),
                                    HttpHeaders.CacheControl to listOf("max-age=60"),
                                ),
                            )
                        }

                        ignPartlyBlank -> {
                            respond(
                                partialBytes,
                                HttpStatusCode.OK,
                                headersOf(
                                    HttpHeaders.ContentType to listOf("image/jpeg"),
                                    HttpHeaders.CacheControl to listOf("max-age=60"),
                                ),
                            )
                        }

                        else -> {
                            respond(realBytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType to listOf("image/jpeg")))
                        }
                    }
                }
            val provider =
                OfflineMapResources(
                    { HttpClient(engine) { expectSuccess = false } },
                    downloading = { false },
                    clock = clock,
                    offlineMode = { false },
                    aerialTileFilter = { _, bytes ->
                        when {
                            bytes.contentEquals(blankBytes) -> AerialTileFilter.Empty
                            bytes.contentEquals(partialBytes) -> AerialTileFilter.TransparentPng(pngBytes)
                            else -> AerialTileFilter.Keep
                        }
                    },
                )
            assertTrue(provider.accepts(ignBlank, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.SWISSTOPO_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.BASEMAP_AT_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.PDOK_NL_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.PNOA_SPAIN_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.USGS_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.POLAND_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.VENETO_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.FINLAND_MML_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.STOCKHOLM_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.ACT_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.MELBOURNE_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.SAO_PAULO_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.RIO_URL, MapResourceKind.Tile))
            // WMS endpoints without blank-border filtering are still accepted so HTTP 200 XML errors fail cleanly.
            assertTrue(provider.accepts(ServerDefaults.BERLIN_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.BAVARIA_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.SAXONY_ANHALT_URL, MapResourceKind.Tile))
            assertTrue(provider.accepts(ServerDefaults.QUEENSLAND_URL, MapResourceKind.Tile))
            assertFalse(provider.accepts(ServerDefaults.LOMBARDY_URL, MapResourceKind.Tile))
            assertFalse(provider.accepts(ServerDefaults.TORONTO_URL, MapResourceKind.Tile))
            assertFalse(provider.accepts(ServerDefaults.JAPAN_GSI_URL, MapResourceKind.Tile))
            assertFalse(provider.accepts(ServerDefaults.NSW_URL, MapResourceKind.Tile))
            assertFalse(provider.accepts("https://data.geopf.fr/wmts?LAYER=GEOGRAPHICALGRIDSYSTEMS", MapResourceKind.Tile))
            assertFalse(provider.accepts(sentinelTile, MapResourceKind.Tile))

            assertIs<MapResourceLoad.NoContent>(provider.load(offline = false, url = ignBlank, style = false))
            val partialLoad = assertIs<MapResourceLoad.Bytes>(provider.load(offline = false, url = ignPartlyBlank, style = false))
            assertContentEquals(pngBytes, partialLoad.bytes)
        }

    @Test
    fun wmsRasterTileReturningHttp200XmlErrorFailsAsServerInsteadOfCaching() =
        runTest {
            val saxonyTile =
                "https://www.geodatenportal.sachsen-anhalt.de/wss/service/ST_LVermGeo_DOP_WMS_Kachel/guest?" +
                    "LAYERS=DOP20&SERVICE=WMS&REQUEST=GetMap&FORMAT=image/png&BBOX=0,0,1,1"
            val customWms = "https://wms.example.org/ows?SERVICE=WMS&REQUEST=GetMap&LAYERS=ortho&BBOX=0,0,1,1"
            val xmlError =
                """
                <?xml version='1.0' encoding="ISO-8859-1" standalone="no" ?>
                <ServiceExceptionReport version="1.3.0">
                <ServiceException>msShapefileOpen(): Unable to access file.</ServiceException>
                </ServiceExceptionReport>
                """.trimIndent()
            val engine =
                MockEngine { request ->
                    when (request.url.toString()) {
                        saxonyTile -> {
                            respond(
                                xmlError,
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType to listOf("text/xml; charset=ISO-8859-1")),
                            )
                        }

                        customWms -> {
                            respond(
                                xmlError,
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType to listOf("application/vnd.ogc.se_xml")),
                            )
                        }

                        else -> {
                            respond(
                                byteArrayOf(1, 2, 3),
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType to listOf("application/octet-stream")),
                            )
                        }
                    }
                }
            val provider =
                OfflineMapResources(
                    { HttpClient(engine) { expectSuccess = false } },
                    downloading = { false },
                    clock = clock,
                    offlineMode = { false },
                )
            assertTrue(provider.accepts(saxonyTile, MapResourceKind.Tile))
            assertTrue(provider.accepts(customWms, MapResourceKind.Tile))

            val saxonyFailed = assertIs<MapResourceLoad.Failed>(provider.load(offline = false, url = saxonyTile, style = false))
            assertEquals(MapResourceError.Server, saxonyFailed.reason)
            val customFailed = assertIs<MapResourceLoad.Failed>(provider.load(offline = false, url = customWms, style = false))
            assertEquals(MapResourceError.Server, customFailed.reason)
            val octetStreamOk =
                assertIs<MapResourceLoad.Bytes>(
                    provider.load(
                        offline = false,
                        url = "https://wms.example.org/ows?SERVICE=WMS&REQUEST=GetMap&LAYERS=ok&BBOX=0,0,1,1",
                        style = false,
                    ),
                )
            assertContentEquals(byteArrayOf(1, 2, 3), octetStreamOk.bytes)

            // Vector tiles during a download (.mvt or extensionless VersaTiles) are never rejected as non-image.
            val vectorEngine =
                MockEngine {
                    respond(
                        byteArrayOf(9, 8, 7),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType to listOf("application/vnd.mapbox-vector-tile")),
                    )
                }
            val downloadingProvider =
                OfflineMapResources(
                    { HttpClient(vectorEngine) { expectSuccess = false } },
                    downloading = { true },
                    clock = clock,
                    offlineMode = { false },
                )
            for (vectorUrl in listOf(
                "https://tiles.example.org/14/8620/5738.mvt",
                "https://tiles.versatiles.org/tiles/osm/14/8620/5738",
            )) {
                val vectorLoad =
                    assertIs<MapResourceLoad.Bytes>(
                        downloadingProvider.load(offline = true, url = vectorUrl, style = false, tile = true),
                    )
                assertContentEquals(byteArrayOf(9, 8, 7), vectorLoad.bytes)
            }
        }

    @Test
    fun nonBlankAerialTileKeepsBytesAnd404FailsToSentinel2() =
        runTest {
            val pdokReal = "https://service.pdok.nl/hwh/luchtfotorgb/wmts/v1_0/Actueel_orthoHR/EPSG:3857/16/33660/21538.jpeg"
            val ignMissing = "https://data.geopf.fr/wmts?TILEMATRIX=14&TILEROW=1&TILECOL=1"
            val realBytes = byteArrayOf(10, 20, 30)
            val engine =
                MockEngine { request ->
                    if (request.url.toString() == pdokReal) {
                        respond(realBytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType to listOf("image/jpeg")))
                    } else {
                        respond("Not found", HttpStatusCode.NotFound)
                    }
                }
            val provider =
                OfflineMapResources(
                    { HttpClient(engine) { expectSuccess = false } },
                    downloading = { false },
                    clock = clock,
                    offlineMode = { false },
                    aerialTileFilter = { _, _ -> AerialTileFilter.Keep },
                )
            val ok = assertIs<MapResourceLoad.Bytes>(provider.load(offline = false, url = pdokReal, style = false))
            assertContentEquals(realBytes, ok.bytes)
            val notFound = assertIs<MapResourceLoad.Failed>(provider.load(offline = false, url = ignMissing, style = false))
            assertEquals(MapResourceError.NotFound, notFound.reason)
        }

    @Test
    fun rewriteUrlAcceptsAndFetchesFixtureWithoutTouchingRealServer() =
        runTest {
            val requested = ArrayList<String>()
            val sentinelUrl = "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2016_3857/default/g/15/11507/17142.jpg"
            val fixtureUrl = "http://127.0.0.1:18493/sat/sentinel/15/11507/17142"
            val engine =
                MockEngine { request ->
                    requested += request.url.toString()
                    respond(byteArrayOf(7, 8, 9), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType to listOf("image/jpeg")))
                }
            val withoutRewrite =
                OfflineMapResources(
                    { HttpClient(engine) { expectSuccess = false } },
                    downloading = { false },
                    clock = clock,
                    offlineMode = { false },
                )
            assertFalse(withoutRewrite.accepts(sentinelUrl, MapResourceKind.Tile))

            val withRewrite =
                OfflineMapResources(
                    { HttpClient(engine) { expectSuccess = false } },
                    downloading = { false },
                    clock = clock,
                    offlineMode = { false },
                    rewriteUrl = { url -> if (url == sentinelUrl) fixtureUrl else null },
                )
            assertTrue(withRewrite.accepts(sentinelUrl, MapResourceKind.Tile))
            assertFalse(withRewrite.accepts("http://127.0.0.1:18493/tiles/1/14/0/0.pbf", MapResourceKind.Tile))
            val loaded = assertIs<MapResourceLoad.Bytes>(withRewrite.load(offline = false, url = sentinelUrl, style = false))
            assertContentEquals(byteArrayOf(7, 8, 9), loaded.bytes)
            assertEquals(listOf(fixtureUrl), requested)
        }

    @Test
    fun queenslandHttp400CachesAsNoContentToFallThroughToSentinel2() =
        runTest {
            val outbackMissing =
                "https://spatial-img.information.qld.gov.au/arcgis/rest/services/Basemaps/LatestStateProgram_AllUsers/" +
                    "ImageServer/WMTS/tile/1.0.0/Basemaps_LatestStateProgram_AllUsers/default/GoogleMapsCompatible/16/37552/57980"
            val outbackZeroCache =
                "https://spatial-img.information.qld.gov.au/arcgis/rest/services/Basemaps/LatestStateProgram_AllUsers/" +
                    "ImageServer/WMTS/tile/1.0.0/Basemaps_LatestStateProgram_AllUsers/default/GoogleMapsCompatible/16/37552/57981"
            val qldOk =
                "https://spatial-img.information.qld.gov.au/arcgis/rest/services/Basemaps/LatestStateProgram_AllUsers/" +
                    "ImageServer/WMTS/tile/1.0.0/Basemaps_LatestStateProgram_AllUsers/default/GoogleMapsCompatible/16/37948/60634"
            val otherTile = "https://wms.example.org/ows?SERVICE=WMS&REQUEST=GetMap&LAYERS=ortho&BBOX=0,0,1,1"
            val requested = ArrayList<String>()
            val okBytes = byteArrayOf(1, 2, 3, 4)
            val engine =
                MockEngine { request ->
                    requested += request.url.toString()
                    when (request.url.toString()) {
                        outbackMissing -> {
                            respond(
                                "<html lang=\"en\"><title>Error: Invalid URL</title></html>",
                                HttpStatusCode.BadRequest,
                                headersOf(HttpHeaders.ContentType to listOf("text/html;charset=utf-8")),
                            )
                        }

                        outbackZeroCache -> {
                            respond(
                                "<html lang=\"en\"><title>Error: Invalid URL</title></html>",
                                HttpStatusCode.BadRequest,
                                headersOf(
                                    HttpHeaders.ContentType to listOf("text/html;charset=utf-8"),
                                    HttpHeaders.CacheControl to listOf("max-age=0"),
                                ),
                            )
                        }

                        qldOk -> {
                            respond(
                                okBytes,
                                HttpStatusCode.OK,
                                headersOf(
                                    HttpHeaders.ContentType to listOf("image/jpeg"),
                                    HttpHeaders.CacheControl to listOf("max-age=43200"),
                                ),
                            )
                        }

                        else -> {
                            respond(
                                "Bad request",
                                HttpStatusCode.BadRequest,
                                headersOf(HttpHeaders.ContentType to listOf("text/plain")),
                            )
                        }
                    }
                }
            val provider =
                OfflineMapResources(
                    { HttpClient(engine) { expectSuccess = false } },
                    downloading = { false },
                    clock = clock,
                    offlineMode = { false },
                )
            assertTrue(provider.accepts(outbackMissing, MapResourceKind.Tile))

            // HTTP 400 on a Queensland tile becomes NoContent with a 12 h expiry so Sentinel-2 shows and the cache stops repeats.
            val empty = assertIs<MapResourceLoad.NoContent>(provider.load(offline = false, url = outbackMissing, style = false))
            assertEquals(now + 12.hours, empty.expires)
            assertIs<MapResourceLoad.NotModified>(
                provider.load(offline = false, url = outbackMissing, priorExpires = empty.expires, style = false),
            )
            assertEquals(1, requested.count { it == outbackMissing })

            val zeroCacheEmpty = assertIs<MapResourceLoad.NoContent>(provider.load(offline = false, url = outbackZeroCache, style = false))
            assertEquals(now + 12.hours, zeroCacheEmpty.expires)

            val loaded = assertIs<MapResourceLoad.Bytes>(provider.load(offline = false, url = qldOk, style = false))
            assertContentEquals(okBytes, loaded.bytes)

            val otherFailed = assertIs<MapResourceLoad.Failed>(provider.load(offline = false, url = otherTile, style = false))
            assertEquals(MapResourceError.Other, otherFailed.reason)
        }
}
