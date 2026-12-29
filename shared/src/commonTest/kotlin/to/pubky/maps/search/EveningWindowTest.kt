package to.pubky.maps.search

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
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
    fun nextLocalHourIsTodaysWhileStillToComeElseTomorrows() {
        assertEquals(zurichAt(20), nextLocalHour(zurichAt(17), zurich, 20))
        assertEquals(
            LocalDateTime(2026, 12, 30, 20, 0).toInstant(zurich),
            nextLocalHour(zurichAt(20), zurich, 20),
        )
        assertEquals(
            LocalDateTime(2026, 12, 30, 20, 0).toInstant(zurich),
            nextLocalHour(zurichAt(21, 30), zurich, 20),
        )
    }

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
                        return SourceAnswer.Answered(listOf(nearby, evening), "overpass")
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
                OfflinePlace(
                    name = "Camping Süd",
                    osm = OsmId(OsmType.Node, 11),
                    key = "tourism",
                    value = "camp_site",
                    category = null,
                    point = GeoPoint(46.05, 8.001),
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
                    ): SourceAnswer<List<OfflinePlace>> =
                        SourceAnswer.Answered(if (centre.lat < 47.0) listOf(campsite) else emptyList(), "overpass")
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
            controller.pickTile(AlongRouteTile.Parking, directions)
            advanceUntilIdle()
            assertTrue(controller.state.value.offersOvernightFilter)

            controller.toggleNearEvening(directions)
            advanceUntilIdle()
            val tonight = controller.state.value
            assertTrue(tonight.nearEvening)
            assertTrue(tonight.results.isEmpty())
            assertTrue(tonight.offersOvernightFilter, "Near 20:00 stays offered so it can be turned off")
        }
}
