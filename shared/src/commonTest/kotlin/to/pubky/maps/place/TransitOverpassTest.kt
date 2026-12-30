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
import to.pubky.maps.map.TransitRouteStopsStatus
import to.pubky.maps.map.buildTransitOverpassCollections
import to.pubky.maps.map.computeTransitOverpassRouteDetails
import to.pubky.maps.map.isAppMapLayer
import to.pubky.maps.map.nearestTransitOverpassOutsideView
import to.pubky.maps.map.parseTransitRouteFeature
import to.pubky.maps.map.parseTransitStopFeature
import to.pubky.maps.map.transitOverpassDrawsInView
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.schedulerClock
import to.pubky.maps.search.ServerFallback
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
import kotlin.time.Duration.Companion.minutes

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
        assertTrue(
            "relation[\"route\"~\"^(train|light_rail|monorail|subway|tram|bus|trolleybus|ferry)$\"]" +
                "[\"disused\"!=\"yes\"][\"abandoned\"!=\"yes\"][\"access\"!~\"^(no|private)$\"]->.r;" in q,
        )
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

        // Two "渋谷" rank-1 stops within 15 m collapse into one canonical station with matched member relId.
        val shibuyaStations =
            collections.stopFeatures.features
                .mapNotNull { feat ->
                    val coords = feat.geometry.coordinates
                    parseTransitStopFeature(feat.properties, GeoPoint(coords.latitude, coords.longitude))
                }.filter { it.name == "渋谷" }
        assertEquals(1, shibuyaStations.size)
        val canonicalShibuya = shibuyaStations.single()
        assertTrue(101L in canonicalShibuya.relIds)
        assertFalse(102L in canonicalShibuya.relIds)

        // Route 101 details combine ways 501, 502, 504 across both cells without guessing stops.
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
        assertEquals("JR東日本", details.operatorName)
        assertTrue(details.allLineStops)
        assertEquals(TransitRouteStopsStatus.Loading, details.stopsStatus)
        assertTrue(details.stops.isEmpty())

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
    fun relationQueryPreservesOrderAgainstWayIdsDeduplicatesConsecutiveAndKeepsRingClosingStop() {
        val relId = 900L
        assertEquals("[out:json][timeout:20];relation(900);out body;node(r);out body;", overpassTransitRelationQuery(relId))
        // Way IDs 10, 20, 30 run opposite to travel direction, while relation members are ordered Start -> Mid -> End -> Start.
        val json =
            """{"elements":[
                {"type":"relation","id":900,"tags":{"route":"train","operator":"JR東日本"},"members":[
                    {"type":"node","ref":40,"role":"stop"},
                    {"type":"node","ref":30,"role":"stop_exit_only"},
                    {"type":"node","ref":31,"role":"stop"},
                    {"type":"node","ref":20,"role":"stop"},
                    {"type":"node","ref":10,"role":"stop"},
                    {"type":"node","ref":40,"role":"stop"},
                    {"type":"way","ref":10,"role":""},
                    {"type":"way","ref":20,"role":""},
                    {"type":"way","ref":30,"role":""}
                ]},
                {"type":"node","id":10,"lat":35.69,"lon":139.70,"tags":{"public_transport":"stop_position","name":"End"}},
                {"type":"node","id":20,"lat":35.67,"lon":139.70,"tags":{"public_transport":"stop_position","name":"Second"}},
                {"type":"node","id":30,"lat":35.66,"lon":139.70,"tags":{"public_transport":"stop_position","name":"First"}},
                {"type":"node","id":31,"lat":35.6601,"lon":139.7001,"tags":{"public_transport":"stop_position","name":"First"}},
                {"type":"node","id":40,"lat":35.65,"lon":139.70,"tags":{"public_transport":"stop_position","name":"Origin"}}
            ]}"""
        val parsed = assertNotNull(parseOverpassTransitRelation(relId, json))
        assertTrue(parsed.found)
        val stops = assertNotNull(parsed.stops)
        assertEquals("JR東日本", stops.operatorName)
        // Consecutive "First" nodes collapse to one row; closing ring stop "Origin" stays.
        assertEquals(listOf("Origin", "First", "Second", "End", "Origin"), stops.stops.map { it.name })
    }

    @Test
    fun relationQueryTakesOnlyMemberStopAmongFiveShibuyaNodes() {
        val relId = 1972920L
        val json =
            """{"elements":[
                {"type":"relation","id":1972920,"tags":{"route":"train","ref":"JY","operator":"JR東日本"},"members":[
                    {"type":"node","ref":2218777508,"role":"stop"},
                    {"type":"node","ref":1593485539,"role":"stop"},
                    {"type":"node","ref":1579675415,"role":"stop"}
                ]},
                {"type":"node","id":2218777508,"lat":35.6467,"lon":139.7101,"tags":{"public_transport":"stop_position","name":"恵比寿"}},
                {"type":"node","id":1593485539,"lat":35.6585,"lon":139.7013,"tags":{"public_transport":"stop_position","name":"渋谷"}},
                {"type":"node","id":1579675415,"lat":35.6702,"lon":139.7027,"tags":{"public_transport":"stop_position","name":"原宿"}},
                {"type":"node","id":9001,"lat":35.6584,"lon":139.7014,"tags":{"railway":"station","name":"渋谷"}},
                {"type":"node","id":9002,"lat":35.6586,"lon":139.7015,"tags":{"railway":"station","name":"渋谷"}},
                {"type":"node","id":9003,"lat":35.6583,"lon":139.7012,"tags":{"railway":"station","name":"渋谷"}},
                {"type":"node","id":9004,"lat":35.6587,"lon":139.7011,"tags":{"railway":"station","name":"渋谷"}}
            ]}"""
        val parsed = assertNotNull(parseOverpassTransitRelation(relId, json))
        val stops = assertNotNull(parsed.stops)
        assertEquals(listOf("恵比寿", "渋谷", "原宿"), stops.stops.map { it.name })
        assertEquals(1593485539L, stops.stops[1].osm.id)
    }

    @Test
    fun relationQueryFallsBackToNodePlatformsWhenFewerStopsAndSkipsWayAndRelationPlatforms() {
        // 1. Platforms only (way & relation platforms skipped; node platforms kept in order).
        val platformsOnly =
            """{"elements":[
                {"type":"relation","id":501,"tags":{"route":"bus"},"members":[
                    {"type":"way","ref":1001,"role":"platform"},
                    {"type":"relation","ref":1002,"role":"platform"},
                    {"type":"node","ref":201,"role":"platform"},
                    {"type":"node","ref":202,"role":"platform_entry_only"},
                    {"type":"node","ref":203,"role":"platform_exit_only"}
                ]},
                {"type":"node","id":201,"lat":47.05,"lon":8.30,"tags":{"public_transport":"platform","name":"Alpha"}},
                {"type":"node","id":202,"lat":47.06,"lon":8.31,"tags":{"highway":"bus_stop","name":"Beta"}},
                {"type":"node","id":203,"lat":47.07,"lon":8.32,"tags":{"highway":"bus_stop","name":"Gamma"}}
            ]}"""
        val parsedPlatformsOnly = assertNotNull(parseOverpassTransitRelation(501L, platformsOnly))
        assertEquals(listOf("Alpha", "Beta", "Gamma"), parsedPlatformsOnly.stops?.stops?.map { it.name })

        // 2. Coach line with 1 stop node and 4 platform nodes -> picks the 4 platform nodes.
        val coachJson =
            """{"elements":[
                {"type":"relation","id":502,"tags":{"route":"bus"},"members":[
                    {"type":"node","ref":300,"role":"stop"},
                    {"type":"node","ref":301,"role":"platform"},
                    {"type":"node","ref":302,"role":"platform"},
                    {"type":"node","ref":303,"role":"platform"},
                    {"type":"node","ref":304,"role":"platform"}
                ]},
                {"type":"node","id":300,"lat":47.05,"lon":8.30,"tags":{"name":"Only Stop"}},
                {"type":"node","id":301,"lat":47.05,"lon":8.30,"tags":{"name":"P1"}},
                {"type":"node","id":302,"lat":47.06,"lon":8.31,"tags":{"name":"P2"}},
                {"type":"node","id":303,"lat":47.07,"lon":8.32,"tags":{"name":"P3"}},
                {"type":"node","id":304,"lat":47.08,"lon":8.33,"tags":{"name":"P4"}}
            ]}"""
        val parsedCoach = assertNotNull(parseOverpassTransitRelation(502L, coachJson))
        assertEquals(listOf("P1", "P2", "P3", "P4"), parsedCoach.stops?.stops?.map { it.name })

        // 3. Equal count (2 stops, 2 platforms) -> prefers stops.
        val equalJson =
            """{"elements":[
                {"type":"relation","id":503,"tags":{"route":"tram"},"members":[
                    {"type":"node","ref":401,"role":"stop"},
                    {"type":"node","ref":402,"role":"stop"},
                    {"type":"node","ref":403,"role":"platform"},
                    {"type":"node","ref":404,"role":"platform"}
                ]},
                {"type":"node","id":401,"lat":47.05,"lon":8.30,"tags":{"name":"Stop 1"}},
                {"type":"node","id":402,"lat":47.06,"lon":8.31,"tags":{"name":"Stop 2"}},
                {"type":"node","id":403,"lat":47.05,"lon":8.30,"tags":{"name":"Plat 1"}},
                {"type":"node","id":404,"lat":47.06,"lon":8.31,"tags":{"name":"Plat 2"}}
            ]}"""
        val parsedEqual = assertNotNull(parseOverpassTransitRelation(503L, equalJson))
        assertEquals(listOf("Stop 1", "Stop 2"), parsedEqual.stops?.stops?.map { it.name })

        // Invalid HTML, truncated JSON or Overpass runtime remark returns null.
        assertNull(parseOverpassTransitRelation(501L, "<html>504</html>"))
        assertNull(parseOverpassTransitRelation(501L, """{"elements":[],"remark":"runtime error: Query timed out"}"""))
    }

    @Test
    fun loadRouteStopsEnforcesCache7DayExpiryOfflineCooldownMutexAndResponseSizeLimit() =
        runTest {
            val clock = schedulerClock()
            var requests = 0
            var failNext = false
            val relationJson =
                """{"elements":[
                    {"type":"relation","id":1972920,"tags":{"route":"train","operator":"JR東日本"},"members":[
                        {"type":"node","ref":10,"role":"stop"},
                        {"type":"node","ref":20,"role":"stop"}
                    ]},
                    {"type":"node","id":10,"lat":35.658,"lon":139.701,"tags":{"name":"渋谷"}},
                    {"type":"node","id":20,"lat":35.670,"lon":139.702,"tags":{"name":"原宿"}}
                ]}"""
            val engine =
                MockEngine { _ ->
                    requests++
                    if (failNext) {
                        respondError(HttpStatusCode.GatewayTimeout)
                    } else {
                        respond(relationJson, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                    }
                }
            val gate = Mutex()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fallback = ServerFallback(clock, backOffOnFailure = true)
            val layer =
                TransitOverpassLayer(
                    source = OverpassTransit(HttpClient(engine), clock = clock, fallback = fallback),
                    scope = backgroundScope,
                    clock = clock,
                    io = dispatcher,
                    requestMutex = gate,
                    onTryAgain = fallback::clearErrorCooldowns,
                )

            // 1. Offline before cache -> Offline, 0 requests.
            assertEquals(
                TransitRouteStopsResult.Offline,
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = false),
            )
            assertEquals(0, requests)

            // 2. Online failure -> Failed, cooldown blocks immediate auto-retry until backoff or forceRetry.
            failNext = true
            assertEquals(
                TransitRouteStopsResult.Failed,
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = true),
            )
            assertEquals(1, requests)
            assertEquals(
                TransitRouteStopsResult.Failed,
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = true),
            )
            assertEquals(1, requests)

            // 3. Explicit Try again (forceRetry = true) bypasses cooldown and succeeds.
            failNext = false
            val loaded =
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = true, forceRetry = true)
                    as TransitRouteStopsResult.Loaded
            assertEquals(2, requests)
            assertEquals(listOf("渋谷", "原宿"), loaded.stops.stops.map { it.name })

            // 4. Cached offline & online for 7 days; expires after 7 days.
            assertTrue(
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = false)
                    is TransitRouteStopsResult.Loaded,
            )
            assertEquals(2, requests)
            advanceTimeBy(7.days + 1.hours)
            failNext = true
            assertEquals(
                TransitRouteStopsResult.Failed,
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = true),
            )
            assertEquals(3, requests)

            // 5. Response exceeding ResponseLimits.SEARCH_AND_PLACE_BYTES is rejected.
            val oversizedEngine =
                MockEngine {
                    val oversized = ByteArray(ResponseLimits.SEARCH_AND_PLACE_BYTES.toInt() + 16) { ' '.code.toByte() }
                    respond(oversized, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            val oversizedSource = OverpassTransit(HttpClient(oversizedEngine), clock = clock)
            assertEquals(
                SourceAnswer.Unreachable,
                oversizedSource.routeStops(listOf("https://overpass.example"), 888L, shibuyaWest.box),
            )
            advanceTimeBy(2.minutes)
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

    @Test
    fun parseOverpassTransitSkipsStationTerminalAndBuildingMemberWays() {
        val response =
            """{"elements":[
                {"type":"relation","id":401,"tags":{"route":"ferry","name":"City Ferry"}},
                {"type":"m","id":1,"tags":{"id":"401","wids":"801;802;803;804;805;806","nids":""}},
                {"type":"way","id":801,"geometry":[{"lat":35.6580,"lon":139.7010},{"lat":35.6590,"lon":139.7020}]},
                {"type":"way","id":802,"geometry":[{"lat":35.6580,"lon":139.7010},{"lat":35.6581,"lon":139.7011}],"tags":{"amenity":"ferry_terminal","name":"Pier"}},
                {"type":"way","id":803,"geometry":[{"lat":35.6580,"lon":139.7010},{"lat":35.6581,"lon":139.7011}],"tags":{"railway":"station","name":"Hall"}},
                {"type":"way","id":804,"geometry":[{"lat":35.6580,"lon":139.7010},{"lat":35.6581,"lon":139.7011}],"tags":{"amenity":"bus_station","name":"Terminal"}},
                {"type":"way","id":805,"geometry":[{"lat":35.6580,"lon":139.7010},{"lat":35.6581,"lon":139.7011}],"tags":{"public_transport":"station","name":"Hub"}},
                {"type":"way","id":806,"geometry":[{"lat":35.6580,"lon":139.7010},{"lat":35.6581,"lon":139.7011}],"tags":{"building":"yes"}},
                {"type":"probe","id":1,"tags":{"name":"20"}},
                {"type":"end","id":2}
            ]}"""
        val parsed = assertNotNull(parseOverpassTransit(shibuyaWest, response))
        val cell = parsed.places.single()
        assertEquals(listOf(801L), cell.routes.single().wayIds)
        assertEquals(setOf(801L), cell.ways.keys)
    }

    @Test
    fun attachRoutesToStopsSkipsProximityWhenMembersMatchAndRequiresSameModeKind() {
        val shibuyaPt = GeoPoint(35.6581, 139.7015)
        val otherOperatorStation = GeoPoint(35.6581, 139.7017)
        val cell =
            TransitOverpassCell(
                cell = shibuyaWest,
                routes =
                    listOf(
                        // Route 101 matches member stop 701 explicitly, so nearby operator stop 702 ("Keio Shibuya") must stay clean.
                        TransitOverpassRoute(
                            relId = 101L,
                            mode = "train",
                            ref = "JY",
                            wayIds = listOf(501L),
                            nodeIds = listOf(701L),
                        ),
                        // Bus route 202 has no member stops in cell, so proximity must attach bus stop 703 but NEVER train station 701.
                        TransitOverpassRoute(
                            relId = 202L,
                            mode = "bus",
                            ref = "B1",
                            wayIds = listOf(501L),
                            nodeIds = emptyList(),
                        ),
                    ),
                ways = mapOf(501L to listOf(shibuyaPt, GeoPoint(35.6581, 139.7022))),
                stops =
                    listOf(
                        TransitOverpassStop(OsmId(OsmType.Node, 701L), "渋谷", shibuyaPt, "train", rank = 1),
                        TransitOverpassStop(OsmId(OsmType.Node, 702L), "京王渋谷", otherOperatorStation, "train", rank = 1),
                        TransitOverpassStop(OsmId(OsmType.Node, 703L), "渋谷バス停", shibuyaPt, "bus", rank = 3),
                    ),
            )
        val collections = buildTransitOverpassCollections(listOf(cell))
        val byId = collections.stops.associateBy { it.osmId.id }
        assertEquals("JY", byId.getValue(701L).refs)
        assertEquals(setOf(101L), byId.getValue(701L).relIds)
        assertNull(byId.getValue(702L).refs)
        assertTrue(byId.getValue(702L).relIds.isEmpty())
        assertEquals("B1", byId.getValue(703L).refs)
        assertEquals(setOf(202L), byId.getValue(703L).relIds)
    }

    @Test
    fun parseOverpassTransitAcceptsCompleteRemarkAndRelationRejectsMissingElementsOrUnknownLine() =
        runTest {
            // A complete Overpass response with probe + end markers must be accepted even when a benign remark is present.
            val completeWithRemark =
                """{"elements":[
                    {"type":"node","id":9002,"lat":35.658,"lon":139.701,"tags":{"railway":"station","name":"渋谷"}},
                    {"type":"probe","id":1,"tags":{"name":"250"}},
                    {"type":"end","id":2}
                ],"remark":"notice: query used cached geometry"}"""
            val acceptedCell = assertNotNull(parseOverpassTransit(shibuyaWest, completeWithRemark)).places.single()
            assertEquals(listOf("渋谷"), acceptedCell.stops.map { it.name })

            // A truncated response with a remark and no probe/end markers must still be refused as null.
            val truncatedWithRemark =
                """{"elements":[
                    {"type":"node","id":9002,"lat":35.658,"lon":139.701,"tags":{"railway":"station","name":"渋谷"}}
                ],"remark":"runtime error: Query timed out"}"""
            assertNull(parseOverpassTransit(shibuyaWest, truncatedWithRemark))

            // Tapped relation queries have no end marker and continue to refuse Overpass remark errors even with elements.
            assertNull(
                parseOverpassTransitRelation(
                    1972920L,
                    """{"elements":[{"type":"relation","id":1972920,"tags":{"route":"train"}}],"remark":"runtime error: Query timed out"}""",
                ),
            )

            // A public_transport=station node with ferry=yes (and no railway/bus_station tag) maps to mode="ferry".
            val ferryStationResponse =
                """{"elements":[
                    {"type":"node","id":9001,"lat":47.043,"lon":8.374,"tags":{"public_transport":"station","ferry":"yes","name":"Meggen"}},
                    {"type":"probe","id":1,"tags":{"name":"10"}},
                    {"type":"end","id":2}
                ]}"""
            val ferryCell = assertNotNull(parseOverpassTransit(shibuyaWest, ferryStationResponse)).places.single()
            assertEquals("ferry", ferryCell.stops.single().mode)
            assertEquals(1, ferryCell.stops.single().rank)

            // "{}" and HTTP 200 JSON without "elements" must be refused as null (not treated as empty/unmapped).
            assertNull(parseOverpassTransitRelation(1972920L, "{}"))
            assertNull(parseOverpassTransitRelation(1972920L, """{"error":"busy"}"""))

            // When servers return "{}" or "{"elements":[]}" (don't know the line), routeStops/loadRouteStops
            // must treat both as failed/unreachable and never cache for 7 days.
            var answerBody = "{}"
            var requests = 0
            val engine =
                MockEngine {
                    requests++
                    respond(answerBody, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = schedulerClock()
            val fallback = ServerFallback(clock, backOffOnFailure = true)
            val layer =
                TransitOverpassLayer(
                    source = OverpassTransit(HttpClient(engine), clock = clock, fallback = fallback),
                    scope = backgroundScope,
                    clock = clock,
                    io = dispatcher,
                    onTryAgain = fallback::clearErrorCooldowns,
                )

            assertEquals(
                TransitRouteStopsResult.Failed,
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = true),
            )
            assertEquals(1, requests)

            // Unknown relation ({"elements":[]}) on all servers must also be Failed (retryable), never Loaded([]).
            answerBody = """{"elements":[]}"""
            assertEquals(
                TransitRouteStopsResult.Failed,
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = true, forceRetry = true),
            )
            assertEquals(2, requests)

            // Explicit Try again still hits the server (was not cached for 7 days) and succeeds once answered.
            answerBody =
                """{"elements":[
                    {"type":"relation","id":1972920,"tags":{"route":"train"},"members":[{"type":"node","ref":10,"role":"stop"}]},
                    {"type":"node","id":10,"lat":35.658,"lon":139.701,"tags":{"name":"渋谷"}}
                ]}"""
            val recovered =
                layer.loadRouteStops(1972920L, shibuyaWest.box, listOf("https://overpass.example"), online = true, forceRetry = true)
            assertTrue(recovered is TransitRouteStopsResult.Loaded)
            assertEquals(listOf("渋谷"), (recovered as TransitRouteStopsResult.Loaded).stops.stops.map { it.name })
            assertEquals(3, requests)
        }

    @Test
    fun corridorOrdersDayBusesBeforeNightBusesWhileKeepingTrainN1First() {
        val box = gridCellOf(52.362, 4.892)
        val busWay = 1001L
        val railWay = 1002L
        val cell =
            TransitOverpassCell(
                cell = box,
                routes =
                    listOf(
                        TransitOverpassRoute(1L, "bus", ref = "N82", colourHex = "#112233", wayIds = listOf(busWay)),
                        TransitOverpassRoute(2L, "bus", ref = "X1", colourHex = null, wayIds = listOf(busWay)),
                        TransitOverpassRoute(3L, "train", ref = "N1", colourHex = "#0055AA", wayIds = listOf(railWay)),
                        TransitOverpassRoute(4L, "bus", ref = "82", colourHex = "#445566", wayIds = listOf(railWay)),
                    ),
                ways =
                    mapOf(
                        busWay to listOf(GeoPoint(52.360, 4.890), GeoPoint(52.364, 4.894)),
                        railWay to listOf(GeoPoint(52.360, 4.891), GeoPoint(52.364, 4.895)),
                    ),
                stops = emptyList(),
            )
        val collections = buildTransitOverpassCollections(listOf(cell))
        val byRel = collections.routeFeatures.features.mapNotNull { parseTransitRouteFeature(it.properties) }
        // On busWay, day bus X1 must beat night bus N82 even though N82 has a colour and sorts alphabetically earlier.
        val busCorridor = byRel.first { it.relId == 2L || it.relId == 1L }
        assertEquals("X1", busCorridor.ref)
        assertEquals(listOf("X1", "N82"), busCorridor.refs)

        // On railWay, train N1 and bus 82 keep their separate mode corridors and train N1 stays train mode.
        val trainCorridor = byRel.first { it.relId == 3L }
        assertEquals("N1", trainCorridor.ref)
        assertEquals("train", trainCorridor.modeRaw)
        val railWayBus = byRel.first { it.relId == 4L }
        assertEquals("82", railWayBus.ref)
        assertEquals("bus", railWayBus.modeRaw)
    }

    @Test
    fun corridorPrefersNumberedAndNamedRoutesOverUnlabelledRoutesOnSharedStreets() {
        val box = gridCellOf(52.362, 4.892)
        val nightBusWay = 2001L
        val ferryWay = 2002L
        val dayBusWay = 2003L
        val cell =
            TransitOverpassCell(
                cell = box,
                routes =
                    listOf(
                        TransitOverpassRoute(
                            10L,
                            "bus",
                            ref = null,
                            colourHex = "#FF0000",
                            name = "Shuttle",
                            wayIds = listOf(nightBusWay, dayBusWay),
                        ),
                        TransitOverpassRoute(11L, "bus", ref = "N82", colourHex = null, wayIds = listOf(nightBusWay)),
                        TransitOverpassRoute(12L, "ferry", ref = "F1", name = null, wayIds = listOf(ferryWay)),
                        TransitOverpassRoute(13L, "ferry", ref = null, name = "IJveer", wayIds = listOf(ferryWay)),
                        TransitOverpassRoute(14L, "bus", ref = "18", colourHex = null, wayIds = listOf(dayBusWay)),
                    ),
                ways =
                    mapOf(
                        nightBusWay to listOf(GeoPoint(52.360, 4.890), GeoPoint(52.364, 4.894)),
                        ferryWay to listOf(GeoPoint(52.378, 4.900), GeoPoint(52.382, 4.905)),
                        dayBusWay to listOf(GeoPoint(52.365, 4.895), GeoPoint(52.368, 4.898)),
                    ),
                stops = emptyList(),
            )
        val collections = buildTransitOverpassCollections(listOf(cell))
        val byRel = collections.routeFeatures.features.mapNotNull { parseTransitRouteFeature(it.properties) }

        // On nightBusWay, night bus N82 must beat unnumbered bus Shuttle so the corridor keeps a ref label.
        val busCorridor = byRel.first { it.relId == 10L || it.relId == 11L }
        assertEquals(11L, busCorridor.relId)
        assertEquals("N82", busCorridor.ref)
        assertEquals(listOf("N82"), busCorridor.refs)

        // On dayBusWay, day bus 18 must also beat unnumbered bus Shuttle despite Shuttle's colour.
        val dayCorridor = byRel.first { it.relId == 14L }
        assertEquals("18", dayCorridor.ref)
        assertEquals(listOf("18"), dayCorridor.refs)

        // On ferryWay, named ferry IJveer must beat unnamed ferry F1 because ferry labels display name.
        val ferryCorridor = byRel.first { it.relId == 12L || it.relId == 13L }
        assertEquals(13L, ferryCorridor.relId)
        assertEquals("IJveer", ferryCorridor.name)
    }

    @Test
    fun ferryPierAndTrainStationWithSameNameWithin150mStaySeparateStops() {
        val box = gridCellOf(47.050, 8.310)
        val cell =
            TransitOverpassCell(
                cell = box,
                routes = emptyList(),
                ways = emptyMap(),
                stops =
                    listOf(
                        TransitOverpassStop(OsmId(OsmType.Node, 100L), "Luzern", GeoPoint(47.0502, 8.3102), "train", rank = 1),
                        TransitOverpassStop(OsmId(OsmType.Node, 200L), "Luzern", GeoPoint(47.0505, 8.3108), "ferry", rank = 1),
                    ),
            )
        val collections = buildTransitOverpassCollections(listOf(cell))
        val parsedStops =
            collections.stopFeatures.features.mapNotNull { feat ->
                val coords = feat.geometry.coordinates
                parseTransitStopFeature(feat.properties, GeoPoint(coords.latitude, coords.longitude))
            }
        assertEquals(2, parsedStops.size)
        assertEquals(setOf("train", "ferry"), parsedStops.map { it.modeRaw }.toSet())
    }
}
