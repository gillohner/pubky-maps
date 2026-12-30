package to.pubky.maps.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.RouteEndChoice
import to.pubky.maps.map.plannedAlongSearchStaysOpen
import to.pubky.maps.map.shouldOfferOvernightNearEvening
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.MAX_ROUTE_STOPS
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.routing.cumulativeMeters
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EveningWindowTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private val zurich = TimeZone.of("Europe/Zurich")
    private val london = TimeZone.of("Europe/London")

    // About 445 km due north along 8° E, four hours by the routing server's time.
    private val south = GeoPoint(46.0, 8.0)
    private val middle = GeoPoint(48.0, 8.0)
    private val north = GeoPoint(50.0, 8.0)
    private val route = Route(listOf(south, middle, north), seconds = 14_400.0, meters = 444_800.0)
    private val total = cumulativeMeters(route.points).last()

    private fun zurichAt(
        hour: Int,
        minute: Int = 0,
    ) = LocalDateTime(2026, 12, 29, hour, minute).toInstant(zurich)

    private fun near(
        expected: Double,
        actual: Double,
        tolerance: Double = 50.0,
    ) = assertTrue(abs(expected - actual) <= tolerance, "expected $expected, was $actual")

    @Test
    fun windowIsAroundWhereTheRouteIsAtEightInTheEvening() {
        val window = assertNotNull(eveningWindow(route, 0.0, 14_400.0, zurichAt(17), { zurich }))

        // 20:00 is three of the four hours ahead: three quarters of the way.
        near(total * 0.75, window.targetAlong)
        near(total * 0.75, window.aheadMeters)
        near(window.targetAlong - EVENING_WINDOW_HALF_METERS, window.startAlong, 1.0)
        near(window.targetAlong + EVENING_WINDOW_HALF_METERS, window.endAlong, 1.0)
        assertEquals("Near 20:00", window.label)
        assertEquals("20:00", window.clock)
        val points = eveningWindowPoints(route, window)
        assertTrue(points.size >= 2)
        assertTrue(points.all { it.lat > 48.0 }, "the window lies in the route's northern half: $points")
    }

    @Test
    fun noWindowWhenTheRouteEndsBeforeEightOrEightIsBehindOrJustAhead() {
        // Arrives at 19:00.
        assertNull(eveningWindow(route, 0.0, 7_200.0, zurichAt(17), { zurich }))
        // Arrives at 20:00 sharp: there is no evening on the way.
        assertNull(eveningWindow(route, 0.0, 10_800.0, zurichAt(17), { zurich }))
        // Already past 20:00: the next one is tomorrow, after the route's end.
        assertNull(eveningWindow(route, 0.0, 14_400.0, zurichAt(21), { zurich }))
        // 20:00 is five minutes ahead, inside the corridor the search already covers.
        assertNull(eveningWindow(route, 0.0, 14_400.0, zurichAt(19, 55), { zurich }))
        // Arrived, or a route with no time left.
        assertNull(eveningWindow(route, total, 14_400.0, zurichAt(17), { zurich }))
        assertNull(eveningWindow(route, 0.0, 0.0, zurichAt(17), { zurich }))
    }

    @Test
    fun followsTheTimeLeftGuidanceShowsAndTheStepsOwnTimes() {
        // Traffic: guidance says eight hours are left on a route the server planned for four.
        val slow = assertNotNull(eveningWindow(route, 0.0, 28_800.0, zurichAt(17), { zurich }))
        near(total * 3.0 / 8.0, slow.targetAlong)

        // The first half takes three hours (towns), the second one (motorway): 20:00 is at the middle.
        val stepped =
            route.copy(
                steps =
                    listOf(
                        RouteStep("Head north.", Turn.Depart, 222_000.0, south, shapeIndex = 0, seconds = 10_800.0),
                        RouteStep("Take the motorway.", Turn.Straight, 222_000.0, middle, shapeIndex = 1, seconds = 3_600.0),
                        RouteStep("Arrive.", Turn.Straight, 0.0, north, shapeIndex = 2, seconds = 0.0),
                    ),
            )
        val window = assertNotNull(eveningWindow(stepped, 0.0, 14_400.0, zurichAt(17), { zurich }))
        near(cumulativeMeters(stepped.points)[1], window.targetAlong)
    }

    @Test
    fun eightIsToldByTheClockWhereTheDriverWillBe() {
        // North of 48° the clock is London's, an hour behind: 20:00 there is 21:00 in Zurich.
        val zones = { point: GeoPoint? -> if ((point?.lat ?: 0.0) < 48.0) zurich else london }
        val window = assertNotNull(eveningWindow(route.copy(seconds = 18_000.0), 0.0, 18_000.0, zurichAt(17), zones))

        // Four of the five hours ahead.
        near(total * 0.8, window.targetAlong)
    }

    @Test
    fun nearEightChipMovesTheOvernightSearchToThatStretchAndBack() =
        runTest {
            fun site(
                id: Long,
                name: String,
                point: GeoPoint,
            ) = OfflinePlace(
                name = name,
                osm = OsmId(OsmType.Node, id),
                key = "tourism",
                value = "caravan_site",
                category = null,
                point = point,
            )
            val nearby = site(1, "Stellplatz Süd", GeoPoint(46.05, 8.001))
            // Where the route is at 20:00: three quarters of the way, at about 49° N.
            val evening = site(2, "Aire du Nord", GeoPoint(49.0, 8.002))
            val askedBands = mutableListOf<List<GeoPoint>>()
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> {
                        askedBands += bands.flatMap { it.points }
                        return SourceAnswer.Answered(
                            listOf(nearby, evening).filter { place ->
                                bands.any { band ->
                                    band.points.any { pt ->
                                        abs(pt.lat - place.point.lat) < 0.3 && abs(pt.lon - place.point.lon) < 0.3
                                    }
                                }
                            },
                            "overpass",
                        )
                    }
                }
            val fromDriver = mutableListOf<Int>()
            val fromRoute = mutableListOf<Double>()
            val directions =
                Directions(
                    placeUri = "osm:node/9",
                    place = north,
                    mode = TravelMode.Car,
                    position = south,
                    status = RouteStatus.Found(route, "https://valhalla.test"),
                    guiding = true,
                    progress =
                        RouteProgress(
                            segment = 0,
                            along = 0.0,
                            offBy = 0.0,
                            offRoute = false,
                            arrived = false,
                            nextStep = null,
                            toNextStep = total,
                            metersLeft = total,
                            secondsLeft = 14_400.0,
                            ahead = 0.0,
                        ),
                )
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            clock = { PlaceClock(zurichAt(17), zurich) },
                        ),
                    detourSeconds = { points ->
                        fromDriver += points.size
                        points.map { 120.0 }
                    },
                    scope = this,
                    detourSecondsFrom = { points, from ->
                        fromRoute += from
                        points.map { 300.0 }
                    },
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            val ahead = controller.state.value
            assertEquals(listOf("Stellplatz Süd"), ahead.results.map { it.result.place.title })
            assertFalse(ahead.nearEvening)
            val window = assertNotNull(ahead.eveningWindow)
            assertEquals("Near 20:00", window.label)
            assertTrue(askedBands.last().all { it.lat < 46.4 }, "first search covers the 30 km ahead")
            assertEquals(listOf(1), fromDriver)

            controller.toggleNearEvening(directions)
            advanceUntilIdle()
            val tonight = controller.state.value
            assertTrue(tonight.nearEvening)
            assertTrue(askedBands.last().all { it.lat > 48.0 }, "evening search covers the stretch around 20:00")
            assertEquals(listOf("Aire du Nord"), tonight.results.map { it.result.place.title })
            // Its distance is told from the driver, not from where the stretch starts.
            near(cumulativeMeters(listOf(south, GeoPoint(49.0, 8.0))).last(), tonight.results.single().alongMeters, 200.0)
            // Its extra minutes are measured from the stretch's start, which the server's matrix reaches.
            assertEquals(listOf(window.startAlong), fromRoute)
            assertEquals(300.0, tonight.results.single().detourSeconds)
            assertEquals(listOf(1), fromDriver)

            controller.toggleNearEvening(directions)
            advanceUntilIdle()
            val back = controller.state.value
            assertFalse(back.nearEvening)
            assertEquals(listOf("Stellplatz Süd"), back.results.map { it.result.place.title })
            assertEquals(listOf(1, 1), fromDriver)
        }

    @Test
    fun overnightFiltersAndTheEveningStretchSurviveTogether() =
        runTest {
            val free =
                OfflinePlace(
                    name = "Aire Gratuite",
                    osm = OsmId(OsmType.Node, 7),
                    key = "tourism",
                    value = "caravan_site",
                    category = null,
                    point = GeoPoint(49.0, 8.002),
                    facts = mapOf("fee" to "no"),
                )
            val paid =
                free.copy(
                    name = "Aire Payante",
                    osm = OsmId(OsmType.Node, 8),
                    point = GeoPoint(48.98, 8.002),
                    facts =
                        mapOf("fee" to "yes"),
                )
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(listOf(free, paid), "overpass")
                }
            val directions =
                Directions(
                    placeUri = "osm:node/9",
                    place = north,
                    mode = TravelMode.Car,
                    position = south,
                    status = RouteStatus.Found(route, "https://valhalla.test"),
                    guiding = true,
                    progress =
                        RouteProgress(
                            segment = 0,
                            along = 0.0,
                            offBy = 0.0,
                            offRoute = false,
                            arrived = false,
                            nextStep = null,
                            toNextStep = total,
                            metersLeft = total,
                            secondsLeft = 14_400.0,
                            ahead = 0.0,
                        ),
                )
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            clock = { PlaceClock(zurichAt(17), zurich) },
                        ),
                    detourSeconds = { points -> points.map { null } },
                    scope = this,
                )
            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            controller.toggleOvernightFilter(OvernightFilter.Free)
            controller.toggleNearEvening(directions)
            advanceUntilIdle()
            assertTrue(controller.state.value.overnightFilters.free)
            assertEquals(
                listOf("Aire Gratuite"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            // A new route (a re-plan) searches again with both kept, as guidance does.
            controller.pickTile(AlongRouteTile.Overnight, directions, preserveFuelFilter = true)
            advanceUntilIdle()
            assertTrue(controller.state.value.nearEvening)
            assertTrue(controller.state.value.overnightFilters.free)
            assertEquals(
                listOf("Aire Gratuite"),
                controller.state.value.results
                    .map { it.result.place.title },
            )

            // A fresh pick of the tile starts again on the road ahead.
            controller.pickTile(AlongRouteTile.Overnight, directions)
            advanceUntilIdle()
            assertFalse(controller.state.value.nearEvening)
        }

    @Test
    fun theChipStaysWhileNearEightFindsNoOvernightPlace() =
        runTest {
            // A search that is not an overnight category offers the chip because a campsite came up
            // ahead; around 20:00 nothing does, and the way back must stay on screen.
            val campsite =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 11),
                    name = "Camping Süd",
                    point = GeoPoint(46.05, 8.001),
                    osmKey = "tourism",
                    osmValue = "camp_site",
                    type = "camp_site",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = null,
                    state = null,
                    country = null,
                    rank = 0,
                )
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(if (area.centre.lat < 47.0) listOf(campsite) else emptyList(), "photon")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                }
            val directions =
                Directions(
                    placeUri = "osm:node/9",
                    place = north,
                    mode = TravelMode.Car,
                    position = south,
                    status = RouteStatus.Found(route, "https://valhalla.test"),
                    guiding = true,
                    progress =
                        RouteProgress(
                            segment = 0,
                            along = 0.0,
                            offBy = 0.0,
                            offRoute = false,
                            arrived = false,
                            nextStep = null,
                            toNextStep = total,
                            metersLeft = total,
                            secondsLeft = 14_400.0,
                            ahead = 0.0,
                        ),
                )
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            clock = { PlaceClock(zurichAt(17), zurich) },
                        ),
                    detourSeconds = { points -> points.map { null } },
                    scope = this,
                )
            controller.searchText("Camping Süd", directions)
            advanceUntilIdle()
            assertTrue(controller.state.value.offersOvernightFilter)

            controller.toggleNearEvening(directions)
            advanceUntilIdle()
            val tonight = controller.state.value
            assertTrue(tonight.nearEvening)
            assertTrue(tonight.results.isEmpty())
            assertTrue(tonight.offersOvernightFilter, "Near 20:00 stays offered so it can be turned off")
        }

    @Test
    fun spainAfterEightIntoPortugalFindsEightInPortugal() {
        val madrid = TimeZone.of("Europe/Madrid")
        val lisbon = TimeZone.of("Europe/Lisbon")
        // Start 20:05 in Madrid (19:05 UTC / 19:05 in Lisbon). Border is 30 min (1/6 of 3 h) in:
        // 55 min into the drive (55/180 of the route) the clock in Portugal reaches 20:00 WET.
        val now = LocalDateTime(2026, 12, 29, 20, 5).toInstant(madrid)
        val zones = { point: GeoPoint? -> if ((point?.lat ?: 0.0) < 46.0 + 4.0 / 6.0) madrid else lisbon }
        val window = assertNotNull(eveningWindow(route.copy(seconds = 10_800.0), 0.0, 10_800.0, now, zones))
        near(total * (55.0 / 180.0), window.targetAlong, 250.0)
    }

    @Test
    fun englandBeforeEightIntoFranceFindsEightInFrance() {
        val paris = TimeZone.of("Europe/Paris")
        // 17:00 UTC in London -> 18:00 CET in France, 2.5 h drive arriving 20:30 CET (19:30 UTC).
        val now = LocalDateTime(2026, 12, 29, 17, 0).toInstant(london)
        // Border 1 h into the 2.5 h drive: reaches 20:00 CET at t = 2.0 h (80 % of route).
        val zonesAfter1h = { point: GeoPoint? -> if ((point?.lat ?: 0.0) < 47.6) london else paris }
        val window = assertNotNull(eveningWindow(route.copy(seconds = 9_000.0), 0.0, 9_000.0, now, zonesAfter1h))
        near(total * 0.8, window.targetAlong, 250.0)

        // Border 2 h 05 min into the 2.5 h drive: crosses from 19:05 UTC straight to 20:05 CET at the border.
        val borderLat = 46.0 + 4.0 * (125.0 / 150.0)
        val zonesAtBorder = { point: GeoPoint? -> if ((point?.lat ?: 0.0) < borderLat) london else paris }
        val borderWindow = assertNotNull(eveningWindow(route.copy(seconds = 9_000.0), 0.0, 9_000.0, now, zonesAtBorder))
        near(total * (125.0 / 150.0), borderWindow.targetAlong, 250.0)
    }

    @Test
    fun routeThroughThreeTimeZonesFindsFirstEightAlongTheWay() {
        val athens = TimeZone.of("Europe/Athens")
        val lisbon = TimeZone.of("Europe/Lisbon")
        // Start at 20:30 EET in Athens (18:30 UTC), cross into CET (19:30..19:45) after 1 h, then into WET after 1.25 h,
        // reaching 20:00 WET at t = 1.5 h (halfway along the 3 h drive).
        val now = LocalDateTime(2026, 12, 29, 20, 30).toInstant(athens)
        val border1 = 46.0 + 4.0 * (1.0 / 3.0)
        val border2 = 46.0 + 4.0 * (1.25 / 3.0)
        val threeZones = { point: GeoPoint? ->
            val lat = point?.lat ?: 0.0
            when {
                lat < border1 -> athens
                lat < border2 -> zurich
                else -> lisbon
            }
        }
        val window = assertNotNull(eveningWindow(route.copy(seconds = 10_800.0), 0.0, 10_800.0, now, threeZones))
        near(total * 0.5, window.targetAlong, 250.0)
    }

    @Test
    fun westwardMidnightBorderDoesNotFalselyMatchEvening() {
        // 00:10 CET on Dec 30 driving west into London (23:10 WET on Dec 29): never reaches 20:00.
        val now = LocalDateTime(2026, 12, 30, 0, 10).toInstant(zurich)
        val zones = { point: GeoPoint? -> if ((point?.lat ?: 0.0) < 47.0) zurich else london }
        assertNull(eveningWindow(route.copy(seconds = 7_200.0), 0.0, 7_200.0, now, zones))
    }

    @Test
    fun loadsTimeZonesBeforeComputingEveningAndClearsExpiredWithoutRequery() =
        runTest {
            val nyZone = TimeZone.of("America/New_York")
            val nyStart = GeoPoint(40.70, -74.00)
            val nyEnd = GeoPoint(44.70, -74.00)
            val nyRoute = Route(listOf(nyStart, nyEnd), seconds = 14_400.0, meters = 444_800.0)
            val nyTotal = cumulativeMeters(nyRoute.points).last()
            val nySite =
                OfflinePlace(
                    name = "Hudson RV Park",
                    osm = OsmId(OsmType.Node, 91),
                    key = "tourism",
                    value = "caravan_site",
                    category = null,
                    point = GeoPoint(40.75, -74.001),
                )
            var overpassCalls = 0
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassCalls += 1
                        return SourceAnswer.Answered(listOf(nySite), "overpass")
                    }
                }
            val fakeZonesVersion = MutableStateFlow(0)
            val zoneGate = CompletableDeferred<Unit>()
            // 18:00 New York = 23:00 Zurich: fallback (Zurich) misses 20:00, real NY zone finds 20:00!
            var currentNow = LocalDateTime(2026, 12, 29, 18, 0).toInstant(nyZone)
            val directions =
                Directions(
                    placeUri = "osm:node/99",
                    place = nyEnd,
                    mode = TravelMode.Car,
                    position = nyStart,
                    status = RouteStatus.Found(nyRoute, "https://valhalla.test"),
                    guiding = true,
                    progress =
                        RouteProgress(
                            segment = 0,
                            along = 0.0,
                            offBy = 0.0,
                            offRoute = false,
                            arrived = false,
                            nextStep = null,
                            toNextStep = nyTotal,
                            metersLeft = nyTotal,
                            secondsLeft = 14_400.0,
                            ahead = 0.0,
                        ),
                )
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            clock = {
                                PlaceClock(currentNow, zurich, zonesVersion = fakeZonesVersion.value).apply {
                                    zoneLookup = { if (fakeZonesVersion.value == 0) null else nyZone }
                                }
                            },
                            zonesVersion = fakeZonesVersion,
                            ensureTimeZonesLoaded = {
                                zoneGate.await()
                                fakeZonesVersion.value = 1
                            },
                        ),
                    detourSeconds = { points -> points.map { 60.0 } },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            runCurrent()
            zoneGate.complete(Unit)
            advanceUntilIdle()
            val first = controller.state.value
            assertNotNull(first.eveningWindow, "eveningWindow should be computed after timezones finish loading")
            assertEquals(1, overpassCalls)

            // Advance clock past 20:00 NY so the evening window has just expired, then tap Near 20:00.
            currentNow = LocalDateTime(2026, 12, 29, 20, 5).toInstant(nyZone)
            controller.toggleNearEvening(directions)
            advanceUntilIdle()
            val afterExpired = controller.state.value
            assertFalse(afterExpired.nearEvening)
            assertNull(afterExpired.eveningWindow)
            assertEquals(listOf("Hudson RV Park"), afterExpired.results.map { it.result.place.title })
            assertEquals(1, overpassCalls, "expired Near 20:00 must clear in place without re-querying")
        }

    @Test
    fun clearsComputingDetoursWhenExpiredNearEveningCancelsPendingDetours() =
        runTest {
            val nyZone = TimeZone.of("America/New_York")
            val madridZone = TimeZone.of("Europe/Madrid")
            val nyStart = GeoPoint(40.70, -74.00)
            val nyEnd = GeoPoint(44.70, -74.00)
            val nyRoute = Route(listOf(nyStart, nyEnd), seconds = 14_400.0, meters = 444_800.0)
            val nyTotal = cumulativeMeters(nyRoute.points).last()
            val nySite =
                OfflinePlace(
                    name = "Hudson RV Park",
                    osm = OsmId(OsmType.Node, 20),
                    key = "tourism",
                    value = "caravan_site",
                    category = null,
                    point = GeoPoint(40.75, -74.001),
                )
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ) = SourceAnswer.Answered(listOf(nySite), "overpass")
                }
            val fakeZonesVersion = MutableStateFlow(0)
            // First search succeeds at 18:00 NY; then Near 20:00 starts at 18:00 NY before time zones load,
            // and flips to 24:00 (expired) once they load.
            var useLoadedZone = false
            val currentNow = LocalDateTime(2026, 12, 29, 18, 0).toInstant(nyZone)
            val detourGate = CompletableDeferred<Unit>()
            val directions =
                Directions(
                    placeUri = "osm:node/99",
                    place = nyEnd,
                    mode = TravelMode.Car,
                    position = nyStart,
                    status = RouteStatus.Found(nyRoute, "https://valhalla.test"),
                    guiding = true,
                    progress =
                        RouteProgress(
                            segment = 0,
                            along = 0.0,
                            offBy = 0.0,
                            offRoute = false,
                            arrived = false,
                            nextStep = null,
                            toNextStep = nyTotal,
                            metersLeft = nyTotal,
                            secondsLeft = 14_400.0,
                            ahead = 0.0,
                        ),
                )
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            clock = {
                                PlaceClock(currentNow, nyZone, zonesVersion = fakeZonesVersion.value).apply {
                                    zoneLookup = { if (useLoadedZone) madridZone else nyZone }
                                }
                            },
                            zonesVersion = fakeZonesVersion,
                            ensureTimeZonesLoaded = {
                                if (fakeZonesVersion.value == 0) {
                                    fakeZonesVersion.value = 1
                                } else {
                                    useLoadedZone = true
                                }
                            },
                        ),
                    detourSeconds = { points ->
                        detourGate.await()
                        points.map { 60.0 }
                    },
                    scope = this,
                )

            controller.pickTile(AlongRouteTile.Overnight, directions)
            runCurrent()
            assertTrue(controller.state.value.computingDetours)
            assertNotNull(controller.state.value.eveningWindow)

            controller.toggleNearEvening(directions)
            runCurrent()
            detourGate.complete(Unit)
            advanceUntilIdle()

            val afterExpired = controller.state.value
            assertFalse(afterExpired.nearEvening)
            assertNull(afterExpired.eveningWindow)
            assertFalse(afterExpired.computingDetours)
        }

    @Test
    fun plannedRouteOvernightNearEveningSearchesFromStartAndMeasuresDetoursFromStretchStart() =
        runTest {
            val nearby =
                OfflinePlace(
                    name = "Stellplatz Süd",
                    osm = OsmId(OsmType.Node, 101),
                    key = "tourism",
                    value = "caravan_site",
                    category = null,
                    point = GeoPoint(46.05, 8.001),
                )
            val evening =
                OfflinePlace(
                    name = "Aire du Nord",
                    osm = OsmId(OsmType.Node, 102),
                    key = "tourism",
                    value = "caravan_site",
                    category = null,
                    point = GeoPoint(49.0, 8.002),
                )
            val askedBands = mutableListOf<List<GeoPoint>>()
            val fakeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCorridor(
                        category: SearchCategory,
                        bands: List<CorridorBand>,
                        box: GeoBox,
                        centre: GeoPoint,
                    ): SourceAnswer<List<OfflinePlace>> {
                        askedBands += bands.flatMap { it.points }
                        return SourceAnswer.Answered(
                            listOf(nearby, evening).filter { place ->
                                bands.any { band ->
                                    band.points.any { pt ->
                                        abs(pt.lat - place.point.lat) < 0.3 && abs(pt.lon - place.point.lon) < 0.3
                                    }
                                }
                            },
                            "overpass",
                        )
                    }
                }
            val fromStart = mutableListOf<Int>()
            val fromRoute = mutableListOf<Double>()
            // Planned route from a chosen start (guiding = false, no GPS progress; stale position elsewhere).
            val plannedDirections =
                Directions(
                    placeUri = "osm:node/9",
                    place = north,
                    from =
                        to.pubky.maps.routing
                            .RouteStart("osm:node/1", south, "Luzern"),
                    mode = TravelMode.Car,
                    position = GeoPoint(46.5, 8.5),
                    status = RouteStatus.Found(route, "https://valhalla.test"),
                    guiding = false,
                )
            val controller =
                AlongRouteController(
                    sources =
                        AlongRouteSearch(
                            fakeSearch,
                            io = StandardTestDispatcher(testScheduler),
                            clock = { PlaceClock(zurichAt(17), zurich) },
                        ),
                    detourSeconds = { points ->
                        fromStart += points.size
                        points.map { 120.0 }
                    },
                    scope = this,
                    detourSecondsFrom = { points, from ->
                        fromRoute += from
                        points.map { 240.0 }
                    },
                )

            val expectedWindow = assertNotNull(plannedEveningWindow(route, PlaceClock(zurichAt(17), zurich)))
            assertNull(plannedEveningWindow(null, PlaceClock(zurichAt(17), zurich)))
            assertNull(plannedEveningWindow(route.copy(seconds = 3_600.0), PlaceClock(zurichAt(17), zurich)))

            controller.pickTile(AlongRouteTile.Overnight, plannedDirections, nearEvening = true)
            advanceUntilIdle()
            val tonight = controller.state.value
            assertTrue(tonight.nearEvening)
            assertTrue(tonight.forPlannedRoute)
            assertTrue(askedBands.last().all { it.lat > 48.0 }, "planned evening search covers the 20:00 stretch")
            assertEquals(listOf("Aire du Nord"), tonight.results.map { it.result.place.title })
            near(cumulativeMeters(listOf(south, GeoPoint(49.0, 8.0))).last(), tonight.results.single().alongMeters, 200.0)
            assertEquals(listOf(expectedWindow.startAlong), fromRoute)
            assertEquals(240.0, tonight.results.single().detourSeconds)
            assertTrue(fromStart.isEmpty())

            // Toggling Near 20:00 off while planning searches the planned route start, and toggling back restores 20:00.
            controller.toggleNearEvening(plannedDirections)
            advanceUntilIdle()
            val startCorridor = controller.state.value
            assertFalse(startCorridor.nearEvening)
            assertTrue(askedBands.last().all { it.lat < 46.4 }, "un-toggling searches from the planned route start")
            assertEquals(listOf("Stellplatz Süd"), startCorridor.results.map { it.result.place.title })
            assertEquals(listOf(1), fromStart)

            controller.toggleNearEvening(plannedDirections)
            advanceUntilIdle()
            assertTrue(controller.state.value.nearEvening)
            assertEquals(
                listOf("Aire du Nord"),
                controller.state.value.results
                    .map { it.result.place.title },
            )
        }

    @Test
    fun addStopAndPlannedAlongSearchGuardsFollowModeAndEveningWindow() {
        val clock = PlaceClock(zurichAt(17), zurich)
        val shortRoute = Route(listOf(south, GeoPoint(46.5, 8.0)), seconds = 3_600.0, meters = 55_600.0)
        val longDirections =
            Directions(
                placeUri = "osm:node/9",
                place = north,
                mode = TravelMode.Car,
                position = south,
                status = RouteStatus.Found(route, "https://valhalla.test"),
            )

        assertTrue(shouldOfferOvernightNearEvening(RouteEndChoice.AddStop, longDirections, clock))
        assertFalse(shouldOfferOvernightNearEvening(RouteEndChoice.Other, longDirections, clock))
        assertFalse(shouldOfferOvernightNearEvening(RouteEndChoice.Place, longDirections, clock))
        assertFalse(shouldOfferOvernightNearEvening(RouteEndChoice.ReplaceStop(0), longDirections, clock))
        assertFalse(
            shouldOfferOvernightNearEvening(
                RouteEndChoice.AddStop,
                longDirections.copy(mode = TravelMode.Transit),
                clock,
            ),
        )
        assertFalse(
            shouldOfferOvernightNearEvening(
                RouteEndChoice.AddStop,
                longDirections.copy(guiding = true),
                clock,
            ),
        )
        assertFalse(
            shouldOfferOvernightNearEvening(
                RouteEndChoice.AddStop,
                longDirections.copy(stops = List(MAX_ROUTE_STOPS) { RouteStop("osm:node/$it", middle, "S$it") }),
                clock,
            ),
        )
        assertFalse(
            shouldOfferOvernightNearEvening(
                RouteEndChoice.AddStop,
                longDirections.copy(status = RouteStatus.Found(shortRoute, "https://valhalla.test")),
                clock,
            ),
        )

        assertTrue(plannedAlongSearchStaysOpen(longDirections, "osm:node/9", choosingEnd = null, pickingMapEnd = null))
        assertFalse(plannedAlongSearchStaysOpen(null, "osm:node/9", choosingEnd = null, pickingMapEnd = null))
        assertFalse(
            plannedAlongSearchStaysOpen(
                longDirections,
                "osm:node/other",
                choosingEnd = null,
                pickingMapEnd = null,
            ),
        )
        assertFalse(
            plannedAlongSearchStaysOpen(
                longDirections,
                "osm:node/9",
                choosingEnd = RouteEndChoice.AddStop,
                pickingMapEnd = null,
            ),
        )
        assertFalse(
            plannedAlongSearchStaysOpen(
                longDirections,
                "osm:node/9",
                choosingEnd = null,
                pickingMapEnd = RouteEndChoice.Other,
            ),
        )
        assertFalse(
            plannedAlongSearchStaysOpen(
                longDirections.copy(guiding = true),
                "osm:node/9",
                choosingEnd = null,
                pickingMapEnd = null,
            ),
        )
        assertFalse(
            plannedAlongSearchStaysOpen(
                longDirections.copy(mode = TravelMode.Transit),
                "osm:node/9",
                choosingEnd = null,
                pickingMapEnd = null,
            ),
        )
        assertFalse(
            plannedAlongSearchStaysOpen(
                longDirections.copy(stops = List(MAX_ROUTE_STOPS) { RouteStop("osm:node/$it", middle, "S$it") }),
                "osm:node/9",
                choosingEnd = null,
                pickingMapEnd = null,
            ),
        )
    }
}
