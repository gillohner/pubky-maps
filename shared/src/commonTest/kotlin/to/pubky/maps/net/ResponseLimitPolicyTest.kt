package to.pubky.maps.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.close
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.IOException
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceLoad
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.HttpTileProbe
import to.pubky.maps.map.PoiSource
import to.pubky.maps.map.StyleIcons
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OVERPASS_DETAIL_KEYS
import to.pubky.maps.offline.OfflineMapResources
import to.pubky.maps.offline.OverpassPlaceDetails
import to.pubky.maps.osm.HttpOsmAuthClient
import to.pubky.maps.osm.HttpOsmNotes
import to.pubky.maps.osm.NoteAnswer
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmTokenResult
import to.pubky.maps.osm.OsmUserResult
import to.pubky.maps.place.DeparturesAnswer
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.HttpBtcMap
import to.pubky.maps.place.HttpForagingFindSource
import to.pubky.maps.place.HttpForagingRegionSource
import to.pubky.maps.place.HttpMangrove
import to.pubky.maps.place.HttpOpenMeteo
import to.pubky.maps.place.HttpPanoramax
import to.pubky.maps.place.HttpPlaceData
import to.pubky.maps.place.HttpStreetPhotoTiles
import to.pubky.maps.place.HttpStreetWalk
import to.pubky.maps.place.HttpTransportApi
import to.pubky.maps.place.HttpWikipedia
import to.pubky.maps.place.OverpassWheelchair
import to.pubky.maps.place.StreetPhotosAnswer
import to.pubky.maps.place.TransitStop
import to.pubky.maps.place.wikipediaTargets
import to.pubky.maps.routing.HttpRouting
import to.pubky.maps.routing.HttpTransitRouting
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.TransitPlanAnswer
import to.pubky.maps.routing.TransitTimeChoice
import to.pubky.maps.routing.TransitTripRunAnswer
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.Fixtures
import to.pubky.maps.search.HttpPlaceSearch
import to.pubky.maps.search.PinakesInfoRead
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.readPinakesInfo
import to.pubky.maps.search.registerTestSearchAssets
import to.pubky.maps.typed.HttpTypedNexus
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies exact response byte limits on [readLimitedText], [readLimitedBytes], [ResponseSizeLimit],
 * and every Kotlin HTTP caller across search, places, Overpass, routing, Wikipedia, weather,
 * departures, street photos, BTC Map, map notes, typed nexus, style icons, and offline resources.
 */
class ResponseLimitPolicyTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    private fun declaredTooLargeHeaders(maxBytes: Long) =
        headersOf(
            HttpHeaders.ContentType to listOf("application/json"),
            HttpHeaders.ContentLength to listOf("${maxBytes + 1}"),
        )

    @Test
    fun readLimitedTextAndBytesAcceptExactCapAndRejectOneByteOver() =
        runTest {
            val client =
                HttpClient(
                    MockEngine { request ->
                        when (request.url.encodedPath) {
                            "/exact-declared" -> {
                                respond("abcd", HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "4"))
                            }

                            "/over-declared" -> {
                                respond("abcde", HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "5"))
                            }

                            "/exact-stream" -> {
                                respond(ByteReadChannel("abcd".encodeToByteArray()), HttpStatusCode.OK)
                            }

                            "/over-stream" -> {
                                respond(ByteReadChannel("abcde".encodeToByteArray()), HttpStatusCode.OK)
                            }

                            "/latin1" -> {
                                respond(
                                    ByteReadChannel(byteArrayOf('C'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte())),
                                    HttpStatusCode.OK,
                                    headersOf(HttpHeaders.ContentType, "text/plain; charset=ISO-8859-1"),
                                )
                            }

                            else -> {
                                respond("", HttpStatusCode.NotFound)
                            }
                        }
                    },
                )
            assertEquals("abcd", client.getLimited("https://test.example/exact-declared", 4) { it.readLimitedText(4) })
            assertContentEquals(
                "abcd".encodeToByteArray(),
                client.getLimited("https://test.example/exact-stream", 4) { it.readLimitedBytes(4) },
            )
            assertFailsWith<ResponseTooLargeException> {
                client.getLimited("https://test.example/over-declared", 4) { it.readLimitedText(4) }
            }
            assertFailsWith<ResponseTooLargeException> {
                client.getLimited("https://test.example/over-stream", 4) { it.readLimitedBytes(4) }
            }
            assertEquals("Café", client.getLimited("https://test.example/latin1", 16) { it.readLimitedText(16) })
        }

    @Test
    fun responseSizeLimitPluginRejectsDeclaredContentLengthOnPlainGet() =
        runTest {
            val client =
                HttpClient(
                    MockEngine {
                        respond("hello", HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "5"))
                    },
                ) {
                    install(ResponseSizeLimit) { maxBytes = 4 }
                }
            assertFailsWith<ResponseTooLargeException> {
                client.get("https://test.example/oversized")
            }
        }

    @Test
    fun responseSizeLimitChannelThrowsEvenAfterConsumerPauseAndCopyTo() =
        runTest {
            // Each request signals when the consumer is ready and when the second chunk is written.
            val readFirstChunkConsumed = CompletableDeferred<Unit>()
            val readSecondChunkWritten = CompletableDeferred<Unit>()
            val copyConsumerPaused = CompletableDeferred<Unit>()
            val copySecondChunkWritten = CompletableDeferred<Unit>()
            val incrementalClient =
                HttpClient(
                    MockEngine { request ->
                        val channel = ByteChannel(autoFlush = true)
                        when (request.url.encodedPath) {
                            "/read" -> {
                                launch {
                                    channel.writeFully("123456".encodeToByteArray())
                                    readFirstChunkConsumed.await()
                                    channel.writeFully("789abc".encodeToByteArray())
                                    channel.close()
                                    readSecondChunkWritten.complete(Unit)
                                }
                            }

                            else -> {
                                launch {
                                    channel.writeFully("123456".encodeToByteArray())
                                    copyConsumerPaused.await()
                                    channel.writeFully("789abc".encodeToByteArray())
                                    channel.close()
                                    copySecondChunkWritten.complete(Unit)
                                }
                            }
                        }
                        respond(channel, HttpStatusCode.OK)
                    },
                ) {
                    install(ResponseSizeLimit) { maxBytes = 8 }
                }

            var readBytes = 0
            val thrownRead =
                assertFailsWith<Throwable> {
                    incrementalClient.prepareGet("https://test.example/read").execute { response ->
                        val channel = response.bodyAsChannel()
                        val buf = ByteArray(16)
                        while (true) {
                            val n = channel.readAvailable(buf, 0, buf.size)
                            if (n < 0) break
                            readBytes += n
                            readFirstChunkConsumed.complete(Unit)
                            // Pause after reading the first 6-byte chunk until the second chunk overflows.
                            readSecondChunkWritten.await()
                        }
                    }
                }
            assertEquals(6, readBytes)
            assertTrue(thrownRead.isResponseTooLarge(), "Expected ResponseTooLargeException on readAvailable, got $thrownRead")

            val thrownCopy =
                assertFailsWith<Throwable> {
                    incrementalClient.prepareGet("https://test.example/copy").execute { response ->
                        val channel = response.bodyAsChannel()
                        copyConsumerPaused.complete(Unit)
                        copySecondChunkWritten.await()
                        channel.copyTo(ByteChannel())
                    }
                }
            assertTrue(thrownCopy.isResponseTooLarge(), "Expected ResponseTooLargeException on copyTo, got $thrownCopy")
        }

    @Test
    fun readLimitedTextThrowsSourceClosedCauseInsteadOfTruncatedText() =
        runTest {
            val emptyFailed =
                ByteChannel(autoFlush = true).apply {
                    close(IOException("connection reset mid-stream"))
                }
            val partialStream = ByteChannel(autoFlush = true)
            val partialChunkDrained = CompletableDeferred<Unit>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        when (request.url.encodedPath) {
                            "/empty-reset" -> {
                                respond(emptyFailed, HttpStatusCode.OK)
                            }

                            else -> {
                                launch {
                                    partialStream.writeFully("{\"partial\":".encodeToByteArray())
                                    partialChunkDrained.await()
                                    partialStream.close(IOException("connection reset mid-stream"))
                                }
                                respond(SignallingReadChannel(partialStream, partialChunkDrained), HttpStatusCode.OK)
                            }
                        }
                    },
                )
            for (path in listOf("/empty-reset", "/partial-reset")) {
                val thrown =
                    assertFailsWith<Throwable> {
                        client.getLimited("https://test.example$path", 1024) { it.readLimitedText(1024) }
                    }
                assertTrue(
                    generateSequence(thrown) { it.cause }.any { it is IOException && it.message?.contains("reset") == true },
                    "Expected mid-stream IOException on $path rather than truncated body, got $thrown",
                )
            }
            assertTrue(partialChunkDrained.isCompleted, "Expected partial chunk to be read before stream reset")
        }

    @Test
    fun searchPlaceTypedAndNotesServicesRejectStreamedBodiesAboveTheirCap() =
        runTest {
            val smallOver = ByteArray(ResponseLimits.SMALL_JSON_BYTES.toInt() + 1) { ' '.code.toByte() }
            val apiOver = ByteArray(ResponseLimits.SMALL_API_BYTES.toInt() + 1) { ' '.code.toByte() }
            val searchOver = ByteArray(ResponseLimits.SEARCH_AND_PLACE_BYTES.toInt() + 1) { ' '.code.toByte() }

            val infoClient = HttpClient(MockEngine { respond(ByteReadChannel(smallOver), HttpStatusCode.OK, jsonHeaders) })
            assertEquals(PinakesInfoRead.NotPinakes, readPinakesInfo(infoClient, "https://oversized.example"))

            val noteClient = HttpClient(MockEngine { respond(ByteReadChannel(smallOver), HttpStatusCode.OK, jsonHeaders) })
            val noteResult =
                HttpOsmNotes(
                    noteClient,
                ) { listOf("https://oversized.example") }.create(NoteTarget(GeoPoint(47.37, 8.54)), "Note")
            assertEquals(NoteAnswer.Failed, noteResult)

            val nexusClient = HttpClient(MockEngine { respond(ByteReadChannel(apiOver), HttpStatusCode.OK, jsonHeaders) })
            val nexus = HttpTypedNexus(nexusClient) { listOf("https://oversized.example") }
            assertEquals(SourceAnswer.Unreachable, nexus.posts("https://place.example", 10))
            assertEquals(SourceAnswer.Unreachable, nexus.counts("https://place.example"))

            val searchClient =
                HttpClient(
                    MockEngine { request ->
                        if (request.url.host == "oversized.example") {
                            respond(ByteReadChannel(searchOver), HttpStatusCode.OK, jsonHeaders)
                        } else {
                            respond(Fixtures.read("kunsthaus.photon.json"), HttpStatusCode.OK, jsonHeaders)
                        }
                    },
                )
            val search =
                HttpPlaceSearch(
                    client = searchClient,
                    photonServers = { listOf("https://oversized.example", "https://ok.example") },
                    pinakesServers = { emptyList() },
                    language = { "en" },
                )
            val found =
                assertIs<SourceAnswer.Answered<*>>(
                    search.photon("kunsthaus", SearchArea(GeoPoint(47.3769, 8.5417), zoom = 14.0, halfDiagonalMeters = 1_500.0)),
                )
            assertEquals("https://ok.example", found.server)
        }

    @Test
    fun allRemainingHttpServicesRespectTheirDeclaredCapsAndFallBack() =
        runTest {
            val point = GeoPoint(47.3769, 8.5417)
            val box = GeoBox(8.53, 47.37, 8.55, 47.38)

            // PlaceData
            val placeClient =
                HttpClient(
                    MockEngine {
                        respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SEARCH_AND_PLACE_BYTES))
                    },
                )
            val placeData = HttpPlaceData(placeClient, { listOf("https://bad.example") }, { listOf("https://bad.example") })
            assertEquals(SourceAnswer.Unreachable, placeData.card(listOf("https://place.example")))
            assertEquals(SourceAnswer.Unreachable, placeData.cards(listOf("https://place.example")))
            assertEquals(SourceAnswer.Unreachable, placeData.resolve("https://place.example"))
            assertEquals(SourceAnswer.Unreachable, placeData.views(listOf("https://place.example"), viewer = null))
            assertEquals(SourceAnswer.Unreachable, placeData.posts("id", embeds = false, skip = 0, limit = 10))
            assertEquals(SourceAnswer.Unreachable, placeData.people(listOf("user"), viewer = null))

            // Routing (both 2xx > ROUTE_BYTES and 400 > SMALL_JSON_BYTES)
            val routeClient =
                HttpClient(
                    MockEngine { request ->
                        if (request.url.host == "huge200.example") {
                            respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.ROUTE_BYTES))
                        } else {
                            respond("", HttpStatusCode.BadRequest, declaredTooLargeHeaders(ResponseLimits.SMALL_JSON_BYTES))
                        }
                    },
                )
            val routing = HttpRouting(routeClient, servers = { listOf("https://huge200.example", "https://huge400.example") })
            assertEquals(RouteAnswer.Unreachable, routing.route(listOf(point, GeoPoint(47.38, 8.55)), TravelMode.Walk))
            val matrixRouting = HttpRouting(routeClient, servers = { listOf("https://huge200.example") })
            assertEquals(
                listOf<Double?>(null),
                matrixRouting.detourSeconds(point, GeoPoint(47.38, 8.55), listOf(GeoPoint(47.378, 8.545)), TravelMode.Car),
            )
            assertNull(routing.traceAttributes("https://huge200.example", "_p~iF~ps|U_ulLnnqC"))

            // Transit routing (plan & trip > ROUTE_BYTES, and Swiss connections > SMALL_API_BYTES ignored)
            val transitClient =
                HttpClient(
                    MockEngine { request ->
                        if (request.url.encodedPath.endsWith("/connections")) {
                            respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_API_BYTES))
                        } else {
                            respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.ROUTE_BYTES))
                        }
                    },
                )
            val transit =
                HttpTransitRouting(
                    transitClient,
                    servers = { listOf("https://transit.example") },
                    swissServers = { listOf("https://swiss.example") },
                )
            assertEquals(
                TransitPlanAnswer.Unreachable,
                transit.plan(point, GeoPoint(47.38, 8.55), TransitTimeChoice(), pageCursor = null),
            )
            assertEquals(TransitTripRunAnswer.Unreachable, transit.trip("trip-1"))
            var swissCalled = false
            val swissOverClient =
                HttpClient(
                    MockEngine { request ->
                        if (request.url.encodedPath.endsWith("/connections")) {
                            swissCalled = true
                            respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_API_BYTES))
                        } else {
                            respond(
                                """{"itineraries":[{"startTime":"2026-12-25T20:00:00Z","endTime":"2026-12-25T20:10:00Z","duration":600,"transfers":0,"legs":[{"mode":"RAIL","from":{"name":"Luzern","lat":47.05,"lon":8.31,"departure":"2026-12-25T20:00:00Z"},"to":{"name":"Zürich","lat":47.37,"lon":8.54,"arrival":"2026-12-25T20:10:00Z"},"duration":600,"legGeometry":{"points":"_p~iF~ps|U_ulLnnqC"}}]}]}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                    },
                )
            val swissTransit =
                HttpTransitRouting(
                    swissOverClient,
                    servers = { listOf("https://transit.example") },
                    swissServers = { listOf("https://swiss.example") },
                )
            val swissPlan =
                assertIs<TransitPlanAnswer.Found>(
                    swissTransit.plan(GeoPoint(47.05, 8.31), GeoPoint(47.37, 8.54), TransitTimeChoice(), pageCursor = null),
                )
            assertTrue(swissCalled)
            assertEquals(1, swissPlan.plan.itineraries.size)
            assertEquals(false, swissPlan.plan.enrichedBySwiss)

            // Wikipedia
            val wikiClient =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_API_BYTES)) })
            val wikiTargets =
                wikipediaTargets(
                    card = null,
                    facts = mapOf("wikipedia" to "en:Zurich"),
                    language = "en",
                )
            assertEquals(
                SourceAnswer.Unreachable,
                HttpWikipedia(wikiClient, { listOf("https://wikipedia.org") }).summary(wikiTargets, "en"),
            )

            // Mangrove
            val mangroveClient =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_API_BYTES)) })
            assertEquals(
                SourceAnswer.Unreachable,
                HttpMangrove(mangroveClient) { listOf("https://mangrove.example") }.reviews("geo:47.37,8.54", null),
            )

            // StreetPhotos, StreetPhotoLayer, StreetWalk
            val panoClient =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_API_BYTES)) })
            assertEquals(StreetPhotosAnswer.Unreachable, HttpPanoramax(panoClient) { listOf("https://pano.example") }.near(point))
            assertEquals(SourceAnswer.Unreachable, HttpStreetPhotoTiles(panoClient).tiles(listOf("https://pano.example")))
            assertEquals(SourceAnswer.Unreachable, HttpStreetWalk(panoClient) { listOf("https://pano.example") }.around(point, 20.0, null))

            // Departures
            val departuresClient =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_API_BYTES)) })
            val stop = TransitStop("HB", point)
            assertEquals(
                DeparturesAnswer.Unreachable,
                HttpTransportApi(departuresClient) { listOf("https://dep.example") }.from(stop),
            )

            // Foraging forecast, rules, finds
            val apiOverClient =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_API_BYTES)) })
            assertEquals(
                SourceAnswer.Unreachable,
                HttpOpenMeteo(apiOverClient).weatherIn(listOf("https://meteo.example"), listOf(ForagingCell(473, 85))),
            )
            val smallJsonOverClient =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_JSON_BYTES)) })
            assertEquals(
                SourceAnswer.Unreachable,
                HttpForagingRegionSource(smallJsonOverClient).regionOf(listOf("https://photon.example"), ForagingCell(473, 85)),
            )
            assertEquals(
                SourceAnswer.Unreachable,
                HttpForagingFindSource(placeClient, { listOf("https://pinakes.example") }).findsIn(box, cursor = null),
            )

            // BTC Map (allows >4.3 MB up to 16 MiB, rejects 16 MiB + 1)
            val btcOverClient =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.BULK_FEED_BYTES)) })
            assertEquals(SourceAnswer.Unreachable, HttpBtcMap(btcOverClient).changes(listOf("https://btcmap.example"), since = null))

            // Overpass cells & area details
            assertEquals(32L * 1024 * 1024, ResponseLimits.OVERPASS_AREA_BYTES)
            assertEquals(
                SourceAnswer.Unreachable,
                OverpassWheelchair(placeClient).placesIn(listOf("https://overpass.example"), box),
            )
            val areaOverClient =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.OVERPASS_AREA_BYTES)) })
            assertEquals(
                SourceAnswer.Unreachable,
                OverpassPlaceDetails(areaOverClient, { listOf("https://overpass.example") }).detailsIn(
                    AreaBounds(south = 47.3, west = 8.5, north = 47.4, east = 8.6),
                ),
            )
            val seventeenMibBody = seventeenMibOverpassDetailsBody()
            val area17MibClient =
                HttpClient(
                    MockEngine {
                        respond(
                            ByteReadChannel(seventeenMibBody.encodeToByteArray()),
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentLength, seventeenMibBody.length.toString()),
                        )
                    },
                ) {
                    install(ResponseSizeLimit) { maxBytes = ResponseLimits.OVERPASS_AREA_BYTES }
                }
            val areaAnswer =
                assertIs<SourceAnswer.Answered<List<*>>>(
                    OverpassPlaceDetails(area17MibClient, { listOf("https://overpass.example") }).detailsIn(
                        AreaBounds(south = 47.3, west = 8.5, north = 47.4, east = 8.6),
                    ),
                )
            assertEquals(1, areaAnswer.value.size)

            // StyleIcons
            assertNull(
                StyleIcons(placeClient).of(
                    "https://tiles.example/style.json",
                    listOf(PoiSource("poi", "openmaptiles")),
                ),
            )

            // HttpTileProbe with ResponseSizeLimit plugin
            val tileProbeClient =
                HttpClient(
                    MockEngine {
                        respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.MAP_RESOURCE_BYTES))
                    },
                ) {
                    install(ResponseSizeLimit) { maxBytes = ResponseLimits.MAP_RESOURCE_BYTES }
                }
            assertFailsWith<ResponseTooLargeException> {
                HttpTileProbe(tileProbeClient).probe("https://tiles.example/{z}/{x}/{y}.pbf")
            }

            // OfflineMapResources
            val offlineClient =
                HttpClient(
                    MockEngine {
                        respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.MAP_RESOURCE_BYTES))
                    },
                ) {
                    expectSuccess = false
                }
            val loaded =
                OfflineMapResources(
                    { offlineClient },
                    downloading = { false },
                ).load(offline = false, url = "https://tiles.example/style.json")
            val failed = assertIs<MapResourceLoad.Failed>(loaded)
            assertEquals(MapResourceError.Connection, failed.reason)
            assertTrue(failed.message.isNotEmpty())

            // HttpOsmAuthClient
            val osmAuthOverClient =
                HttpClient(
                    MockEngine {
                        respond("", HttpStatusCode.OK, declaredTooLargeHeaders(ResponseLimits.SMALL_JSON_BYTES))
                    },
                )
            assertEquals(
                OsmTokenResult.Unreachable,
                HttpOsmAuthClient(osmAuthOverClient).exchangeCode("https://osm.example", "cid", "code", "verifier"),
            )
            assertEquals(
                OsmUserResult.Unreachable,
                HttpOsmAuthClient(osmAuthOverClient).fetchUser("https://osm.example", "tok"),
            )
        }
}

@OptIn(InternalAPI::class)
internal class SignallingReadChannel(
    private val delegate: ByteReadChannel,
    private val onFirstChunkDrained: CompletableDeferred<Unit>,
) : ByteReadChannel {
    private var sawBytes = false

    override val closedCause: Throwable?
        get() = delegate.closedCause

    override val isClosedForRead: Boolean
        get() = delegate.isClosedForRead

    override val readBuffer: kotlinx.io.Source
        get() {
            val buf = delegate.readBuffer
            if (!buf.exhausted()) sawBytes = true
            return buf
        }

    override suspend fun awaitContent(min: Int): Boolean {
        if (sawBytes && delegate.readBuffer.exhausted()) {
            onFirstChunkDrained.complete(Unit)
        }
        val ready = delegate.awaitContent(min)
        if (ready && !delegate.readBuffer.exhausted()) {
            sawBytes = true
        }
        return ready
    }

    override fun cancel(cause: Throwable?) = delegate.cancel(cause)
}

internal fun seventeenMibOverpassDetailsBody(): String {
    val cols = 2 + OVERPASS_DETAIL_KEYS.size
    val validRow = (listOf("node", "1", "yes") + List(cols - 3) { "" }).joinToString("\t")
    val endRow = (listOf("end") + List(cols - 1) { "" }).joinToString("\t")
    return "$validRow\n${" ".repeat(17 * 1024 * 1024)}\n$endRow\n"
}
