package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.TRANSIT_OVERPASS_PREFIX
import to.pubky.maps.map.TappedTransitRoute
import to.pubky.maps.map.TransitOverpassCollections
import to.pubky.maps.map.buildTransitOverpassCollections
import to.pubky.maps.map.computeTransitOverpassRouteDetails
import to.pubky.maps.map.isAppMapLayer
import to.pubky.maps.map.nearestTransitOverpassOutsideView
import to.pubky.maps.map.parseTransitRouteFeature
import to.pubky.maps.map.parseTransitStopFeature
import to.pubky.maps.map.transitOverpassDrawsInView
import to.pubky.maps.schedulerClock
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * Verifies Overpass `foreach.r` passenger transit queries, CSS/hex colour normalization, coach and
 * unmapped-server handling, 7-day caching, corridor collapsing and route-stop ordering across cells.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransitOverpassTest {
    private val shibuyaWest = gridCellOf(35.6581, 139.7017)
    private val shibuyaEast = GridCell(shibuyaWest.x + 1, shibuyaWest.y)

    private val shibuyaResponse =
        """{"elements":[
            {"type":"relation","id":101,"tags":{"route":"train","ref":"JY","colour":"red","name":"山手線","from":"品川","to":"新宿","operator":"JR東日本"}},
            {"type":"relation","id":102,"tags":{"route":"subway","ref":"DT","colour":"#0a4","name":"田園都市線","from":"渋谷","to":"二子玉川","operator":"東急電鉄"}},
            {"type":"relation","id":103,"tags":{"route":"bus","ref":"渋88","colour":"#1E88E5"}},
            {"type":"relation","id":104,"tags":{"route":"bus","ref":"C1","bus":"coach"}},
            {"type":"relation","id":105,"tags":{"route":"train","ref":"OLD","disused":"yes"}},
            {"type":"relation","id":106,"tags":{"route":"bus","ref":"LONG"}},
            {"type":"m","id":1,"tags":{"id":"101","wids":"501;502;599","nids":"701;702"}},
            {"type":"m","id":2,"tags":{"id":"102","wids":"501","nids":""}},
            {"type":"m","id":3,"tags":{"id":"103","wids":"503","nids":"703"}},
            {"type":"m","id":4,"tags":{"id":"104","wids":"503","nids":""}},
            {"type":"m","id":5,"tags":{"id":"105","wids":"501","nids":""}},
            {"type":"m","id":6,"tags":{"id":"106","wids":"","nids":""}},
            {"type":"way","id":501,"geometry":[{"lat":35.6580,"lon":139.7010},{"lat":35.6595,"lon":139.7025}]},
            {"type":"way","id":502,"geometry":[{"lat":35.6595,"lon":139.7025},{"lat":35.6610,"lon":139.7040}]},
            {"type":"way","id":503,"geometry":[{"lat":35.6575,"lon":139.7000},{"lat":35.6590,"lon":139.7010}]},
            {"type":"way","id":599,"geometry":[{"lat":35.6581,"lon":139.7013},{"lat":35.6583,"lon":139.7016}],"tags":{"public_transport":"platform"}},
            {"type":"way","id":601,"center":{"lat":35.6582,"lon":139.7014},"tags":{"railway":"station","name":"渋谷"}},
            {"type":"node","id":701,"lat":35.6581,"lon":139.7015,"tags":{"railway":"station","name":"渋谷"}},
            {"type":"node","id":702,"lat":35.6609,"lon":139.7039,"tags":{"railway":"station","name":"原宿"}},
            {"type":"node","id":703,"lat":35.6576,"lon":139.7001,"tags":{"highway":"bus_stop","name":"渋谷駅西口"}},
            {"type":"node","id":704,"lat":35.6578,"lon":139.7005,"tags":{"highway":"bus_stop"}},
            {"type":"probe","id":1,"tags":{"name":"250"}},
            {"type":"end","id":2}
        ]}"""

    @Test
    fun overpassTransitQueryAsksClampedRelationsWaysAndStopsBeforeBusStops() {
        val box = GeoBox(west = 139.6875, south = 35.65625, east = 139.703125, north = 35.671875)
        val q = overpassTransitQuery(box)
        assertTrue(q.startsWith("[out:json][timeout:20][bbox:35.656250,139.687500,35.671875,139.703125];"))
        assertTrue("foreach.r->.ri(way(r.ri)(35.656250,139.687500,35.671875,139.703125)->.rw;" in q)
        assertTrue("out center qt 300;" in q)
        assertTrue("node[\"highway\"=\"bus_stop\"];out qt 500;" in q)
        assertTrue(q.indexOf("out center qt 300;") < q.indexOf("node[\"highway\"=\"bus_stop\"];"))
        assertTrue(q.endsWith("way[highway];make probe name=count(ways);out;make end;out;"))
    }

    @Test
    fun parsesNonLatinRoutesNormalizesCssColoursFiltersCoachesAndValidatesInput() {
        val parsed = assertNotNull(parseOverpassTransit(shibuyaWest, shibuyaResponse))
        assertTrue(parsed.mapped)
        val cell = parsed.places.single()
        assertEquals(listOf(101L, 102L, 103L), cell.routes.map { it.relId })
        val yamanote = cell.routes.first { it.relId == 101L }
        assertEquals("#ff0000", yamanote.colourHex)
        assertEquals("山手線", yamanote.name)
        assertEquals("品川", yamanote.from)
        assertEquals("新宿", yamanote.to)
        assertEquals("JR東日本", yamanote.operatorName)
        // Way 599 is a platform polygon and must not be added to transit route geometries.
        assertFalse(599L in cell.ways)
        assertFalse(599L in yamanote.wayIds)
        val denentoshi = cell.routes.first { it.relId == 102L }
        assertEquals("#00aa44", denentoshi.colourHex)

        // Way station, node stations and named bus stop kept; unnamed node 704 skipped.
        assertEquals(
            setOf(
                OsmId(OsmType.Way, 601L),
                OsmId(OsmType.Node, 701L),
                OsmId(OsmType.Node, 702L),
                OsmId(OsmType.Node, 703L),
            ),
            cell.stops.map { it.osm }.toSet(),
        )
        assertEquals(1, cell.stops.first { it.osm == OsmId(OsmType.Node, 701L) }.rank)
        assertEquals(3, cell.stops.first { it.osm == OsmId(OsmType.Node, 703L) }.rank)

        // Truncated / missing probe / invalid coordinates rejected.
        assertNull(parseOverpassTransit(shibuyaWest, "<html>504 Gateway Timeout</html>"))
        assertNull(parseOverpassTransit(shibuyaWest, """{"elements":[{"type":"probe","id":1,"tags":{"name":"5"}}]}"""))
        assertNull(parseOverpassTransit(shibuyaWest, """{"elements":[{"type":"end","id":2}]}"""))
        val badCoords =
            parseOverpassTransit(
                shibuyaWest,
                """{"elements":[
                    {"type":"node","id":9,"lat":999.0,"lon":139.7,"tags":{"highway":"bus_stop","name":"Bad"}},
                    {"type":"probe","id":1,"tags":{"name":"0"}},
                    {"type":"end","id":2}
                ]}""",
            )!!
        assertFalse(badCoords.mapped)
        assertTrue(badCoords.places.isEmpty())
    }

    @Test
    fun normalizeOsmColourHexHandlesCssNamesShortHexAndInvalidTags() {
        assertEquals("#ff0000", normalizeOsmColourHex("Red"))
        assertEquals("#00008b", normalizeOsmColourHex(" darkblue ; #111111"))
        assertEquals("#11aa33", normalizeOsmColourHex("#1a3"))
        assertEquals("#1e88e5", normalizeOsmColourHex("1E88E5"))
        assertNull(normalizeOsmColourHex("none"))
        assertNull(normalizeOsmColourHex(""))
        assertNull(normalizeOsmColourHex(null))
    }

    @Test
    fun overpassTransitHandsOverAcross429AndUnmappedServers() =
        runTest {
            val askedQueries = mutableListOf<String?>()
            val engine =
                MockEngine { req ->
                    askedQueries += (req.body as? FormDataContent)?.formData?.get("data")
                    when (req.url.host) {
                        "busy.example" -> {
                            respondError(HttpStatusCode.TooManyRequests, headers = headersOf(HttpHeaders.RetryAfter, "30"))
                        }

                        "europe-only.example" -> {
                            respond(
                                """{"elements":[{"type":"probe","id":1,"tags":{"name":"0"}},{"type":"end","id":2}]}""",
                                HttpStatusCode.OK,
                            )
                        }

                        else -> {
                            respond(
                                shibuyaResponse,
                                HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                    }
                }
            val source = OverpassTransit(HttpClient(engine))
            val result =
                source.transitIn(
                    listOf("https://busy.example", "https://europe-only.example", "https://global.example"),
                    shibuyaWest.box,
                )
            val answered = result as SourceAnswer.Answered
            assertEquals("https://global.example", answered.server)
            assertEquals(1, answered.value.size)
            val decodedQuery = askedQueries.first()?.replace('+', ' ')?.decodeURLQueryComponent()
            assertEquals(overpassTransitQuery(shibuyaWest.box), decodedQuery)
        }

    @Test
    fun layerQueriesFromZoom14CachesFor7DaysHandlesOfflineAndReportsMapLayersHealth() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = schedulerClock()
            var requests = 0
            var failNext = false
            val health = ServiceHealth()
            val parsedCell = parseOverpassTransit(shibuyaWest, shibuyaResponse)!!.places.single()
            val view =
                GeoBox(
                    west = shibuyaWest.box.west + 0.002,
                    south = shibuyaWest.box.south + 0.002,
                    east = shibuyaWest.box.east - 0.002,
                    north = shibuyaWest.box.north - 0.002,
                )
            val layer =
                TransitOverpassLayer(
                    source =
                        TransitOverpassSource { servers, _ ->
                            requests++
                            if (failNext) SourceAnswer.Unreachable else SourceAnswer.Answered(listOf(parsedCell), servers.first())
                        },
                    scope = backgroundScope,
                    health = health,
                    clock = clock,
                    io = dispatcher,
                )

            // Below z14 asks nothing and marks zoomedOut.
            layer.onCameraIdle(view, 13.5, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(0, requests)
            assertTrue(layer.state.value.zoomedOut)

            // Online at z14 fetches once and holds cached routes/stops.
            layer.onCameraIdle(view, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(1, requests)
            assertFalse(layer.state.value.zoomedOut)
            assertEquals(1, layer.state.value.places.size)

            // Offline reads previously cached cell with zero new requests and no outage.
            layer.onCameraIdle(view, 15.0, listOf("https://overpass.example"), online = false)
            runCurrent()
            assertEquals(1, requests)
            assertEquals(1, layer.state.value.places.size)
            assertFalse(layer.state.value.unreachable)

            // Past 7 days, failed fetch reports ServicePart.MapLayers and Try again recovers.
            advanceTimeBy(7.days + 1.hours)
            failNext = true
            layer.onCameraIdle(view, 14.5, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(2, requests)
            assertTrue(layer.state.value.unreachable)
            assertTrue(ServicePart.MapLayers in health.missing.value)

            failNext = false
            assertTrue(layer.tryAgain())
            runCurrent()
            assertFalse(layer.state.value.unreachable)
            assertFalse(ServicePart.MapLayers in health.missing.value)

            layer.hide()
            assertTrue(
                layer.state.value.places
                    .isEmpty(),
            )
            assertTrue(layer.state.value.zoomedOut)
        }

    @Test
    fun buildsCorridorsDeduplicatesNearbyStopsLinksModesAndOrdersStopsAlongRoute() {
        val cellA = parseOverpassTransit(shibuyaWest, shibuyaResponse)!!.places.single()
        val cellB =
            TransitOverpassCell(
                cell = shibuyaEast,
                routes =
                    listOf(
                        TransitOverpassRoute(
                            relId = 101L,
                            mode = "train",
                            ref = "JY",
                            colourHex = "#ff0000",
                            wayIds = listOf(504L),
                            nodeIds = listOf(705L),
                        ),
                    ),
                ways =
                    mapOf(
                        504L to listOf(GeoPoint(35.6610, 139.7040), GeoPoint(35.6625, 139.7055)),
                    ),
                stops =
                    listOf(
                        TransitOverpassStop(OsmId(OsmType.Node, 705L), "代々木", GeoPoint(35.6624, 139.7054), "train", rank = 1),
                    ),
            )
        val collections: TransitOverpassCollections = buildTransitOverpassCollections(listOf(cellA, cellB))

        // Way 501 has both JY (rail bucket) and DT (subway bucket) -> two corridor features on 501 + way 502/503/504.
        assertEquals(5, collections.routeFeatures.features.size)
        val parsedRoutes =
            collections.routeFeatures.features.mapNotNull { parseTransitRouteFeature(it.properties) }
        val jyFeature = parsedRoutes.first { it.relId == 101L }
        assertEquals("#ff0000", jyFeature.colourHex)
        val dtFeature = parsedRoutes.first { it.relId == 102L }
        assertEquals("#00aa44", dtFeature.colourHex)

        // Two "渋谷" rank-1 stops within 15 m collapse into one canonical station whose node alias merges relIds.
        val shibuyaStations =
            collections.stopFeatures.features
                .mapNotNull { feat ->
                    val coords = feat.geometry.coordinates
                    parseTransitStopFeature(feat.properties, GeoPoint(coords.latitude, coords.longitude))
                }.filter { it.name == "渋谷" }
        assertEquals(1, shibuyaStations.size)
        val canonicalShibuya = shibuyaStations.single()
        assertTrue(101L in canonicalShibuya.relIds)
        assertTrue(102L in canonicalShibuya.relIds)

        // Route 101 details combine ways 501, 502, 504 across both cells and order渋谷 -> 原宿 -> 代々木.
        val details =
            computeTransitOverpassRouteDetails(
                TappedTransitRoute(
                    relId = 101L,
                    modeRaw = "train",
                    mode = jyFeature.mode,
                    ref = "JY",
                    refs = listOf("JY"),
                    colourHex = "#ff0000",
                    name = "山手線",
                    from = "品川",
                    to = "新宿",
                    operatorName = "JR東日本",
                    corridorRoutes = emptyList(),
                ),
                collections,
            )
        assertEquals(3, details.segments.size)
        assertEquals(listOf("渋谷", "原宿", "代々木"), details.stops.map { it.name })

        // Route 102 (empty nids in mock) still discovers 渋谷 by segment proximity along way 501.
        val dtDetails = computeTransitOverpassRouteDetails(dtFeature, collections)
        assertEquals(listOf("渋谷"), dtDetails.stops.map { it.name })

        // Overpass layer prefix integrates with StyleOverlay app-layer filtering.
        assertTrue(isAppMapLayer("${TRANSIT_OVERPASS_PREFIX}lines"))

        // View overlap and nearest-outside-view helpers distinguish drawn views from empty crops.
        val insideView = GeoBox(west = 139.7005, south = 35.6578, east = 139.7020, north = 35.6590)
        val emptyView = GeoBox(west = 139.7050, south = 35.6640, east = 139.7060, north = 35.6650)
        assertTrue(transitOverpassDrawsInView(listOf(cellA), insideView))
        assertFalse(transitOverpassDrawsInView(listOf(cellA), emptyView))
        assertNotNull(nearestTransitOverpassOutsideView(listOf(cellA), emptyView))
    }

    @Test
    fun corridorCollapsesMultipleLinesOnSameWayBucketIntoRoutesJson() {
        val box = gridCellOf(40.7528, -73.9772)
        val way = 9001L
        val cell =
            TransitOverpassCell(
                cell = box,
                routes =
                    listOf(
                        TransitOverpassRoute(
                            201L,
                            "subway",
                            ref = "4",
                            colourHex = "#00933c",
                            from = "Woodlawn",
                            to = "Crown Heights",
                            wayIds = listOf(way),
                        ),
                        TransitOverpassRoute(
                            202L,
                            "subway",
                            ref = "5",
                            colourHex = "#00933c",
                            from = "Eastchester",
                            to = "Flatbush",
                            wayIds = listOf(way),
                        ),
                        TransitOverpassRoute(
                            203L,
                            "subway",
                            ref = "6",
                            colourHex = "#00933c",
                            from = "Pelham",
                            to = "Brooklyn Bridge",
                            wayIds = listOf(way),
                        ),
                    ),
                ways = mapOf(way to listOf(GeoPoint(40.7520, -73.9770), GeoPoint(40.7540, -73.9765))),
                stops = emptyList(),
            )
        val collections = buildTransitOverpassCollections(listOf(cell))
        assertEquals(1, collections.routeFeatures.features.size)
        val parsed =
            assertNotNull(
                parseTransitRouteFeature(
                    collections.routeFeatures.features
                        .single()
                        .properties,
                ),
            )
        assertEquals("4", parsed.ref)
        assertEquals(listOf("4", "5", "6"), parsed.refs)
        assertEquals(listOf(201L, 202L, 203L), parsed.corridorRoutes.map { it.relId })
    }

    @Test
    fun stopsOrderGeometricallyAlongRouteEvenWhenOverpassNidsAreSortedAscendingById() {
        // Assign middle stop a lower node ID than the first stop so ascending Overpass nids order is wrong.
        val west = GeoPoint(35.6580, 139.7010)
        val middle = GeoPoint(35.6595, 139.7025)
        val east = GeoPoint(35.6610, 139.7040)
        val box = gridCellOf(west.lat, west.lon)
        val cell =
            TransitOverpassCell(
                cell = box,
                routes =
                    listOf(
                        TransitOverpassRoute(
                            relId = 301L,
                            mode = "train",
                            ref = "JY",
                            wayIds = listOf(501L),
                            // Overpass `rn.set(id())` emits IDs ascending: 10 (middle), 20 (west), 30 (east).
                            nodeIds = listOf(10L, 20L, 30L),
                        ),
                    ),
                ways = mapOf(501L to listOf(west, middle, east)),
                stops =
                    listOf(
                        TransitOverpassStop(OsmId(OsmType.Node, 10L), "Middle Stop", middle, "train", rank = 1),
                        TransitOverpassStop(OsmId(OsmType.Node, 20L), "First Stop", west, "train", rank = 1),
                        TransitOverpassStop(OsmId(OsmType.Node, 30L), "Last Stop", east, "train", rank = 1),
                    ),
            )
        val collections = buildTransitOverpassCollections(listOf(cell))
        val details =
            computeTransitOverpassRouteDetails(
                TappedTransitRoute(
                    301L,
                    "train",
                    to.pubky.maps.routing.TransitLegMode.Rail,
                    "JY",
                    listOf("JY"),
                    null,
                    null,
                    null,
                    null,
                    null,
                    emptyList(),
                ),
                collections,
            )
        assertEquals(listOf("First Stop", "Middle Stop", "Last Stop"), details.stops.map { it.name })
    }

    @Test
    fun sharedOverpassMutexSerializesTransitAndWheelchair() =
        runTest {
            val gate = Mutex()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var concurrent = 0
            var maxConcurrent = 0
            val transit =
                TransitOverpassLayer(
                    source =
                        TransitOverpassSource { servers, _ ->
                            concurrent++
                            maxConcurrent = maxOf(maxConcurrent, concurrent)
                            started.complete(Unit)
                            release.await()
                            concurrent--
                            SourceAnswer.Answered(emptyList(), servers.first())
                        },
                    scope = backgroundScope,
                    requestMutex = gate,
                )
            val wheelchair =
                WheelchairLayer(
                    source =
                        WheelchairSource { servers, _ ->
                            concurrent++
                            maxConcurrent = maxOf(maxConcurrent, concurrent)
                            concurrent--
                            SourceAnswer.Answered(emptyList(), servers.first())
                        },
                    scope = backgroundScope,
                    requestMutex = gate,
                )
            val view =
                GeoBox(
                    west = shibuyaWest.box.west + 0.002,
                    south = shibuyaWest.box.south + 0.002,
                    east = shibuyaWest.box.east - 0.002,
                    north = shibuyaWest.box.north - 0.002,
                )
            val jobA = launch { transit.onCameraIdle(view, 15.0, listOf("https://overpass.example")) }
            started.await()
            val jobB = launch { wheelchair.onCameraIdle(view, 16.0, listOf("https://overpass.example")) }
            runCurrent()
            assertEquals(1, maxConcurrent)
            release.complete(Unit)
            jobA.join()
            jobB.join()
            runCurrent()
            assertEquals(1, maxConcurrent)
        }
}
