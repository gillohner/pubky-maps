package to.pubky.maps.routing

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.NO_SIGNAL_AFTER
import to.pubky.maps.map.PositionTrouble
import to.pubky.maps.map.guidanceArrival
import to.pubky.maps.map.guidanceRouteAgainPosition
import to.pubky.maps.map.positionTrouble
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class TunnelGuidanceTest {
    private val precise =
        org.maplibre.compose.location.LocationPermission
            .Granted(org.maplibre.compose.location.LocationAccuracyAuthorization.Precise)

    private fun straightNorthRoute(
        numPoints: Int = 51,
        stepMetersLat: Double = 0.0009, // ~100.08 m per vertex
        speedKmh: Double = 72.0, // 20 m/s
        steps: List<RouteStep>? = null,
    ): Route {
        val points = List(numPoints) { i -> GeoPoint(47.0 + i * stepMetersLat, 8.5) }
        val along = cumulativeMeters(points)
        val defaultSteps =
            steps ?: listOf(
                RouteStep(
                    "Drive north.",
                    Turn.Depart,
                    along.last(),
                    points.first(),
                    shapeIndex = 0,
                    seconds =
                        along.last() / (speedKmh / 3.6),
                ),
                RouteStep("Arrive.", Turn.Arrive, 0.0, points.last(), shapeIndex = points.lastIndex, seconds = 0.0),
            )
        return Route(
            points = points,
            seconds = along.last() / (speedKmh / 3.6),
            meters = along.last(),
            steps = defaultSteps,
        )
    }

    private fun traceJsonForEdges(edges: List<ValhallaTraceEdge>): String {
        val edgeJson =
            edges.joinToString(",") { e ->
                """{"tunnel":${e.tunnel},"toll":${e.toll},"length":${e.lengthKm},"speed":${e.speedKmh},""" +
                    """"begin_shape_index":${e.beginShapeIndex},"end_shape_index":${e.endShapeIndex}}"""
            }
        return """{"units":"kilometers","edges":[$edgeJson]}"""
    }

    private fun TestScope.controller(routing: Routing): DirectionsController =
        DirectionsController(
            routing,
            this,
            work = StandardTestDispatcher(testScheduler),
            timeSource = testScheduler.timeSource,
            camerasOnRoute = { _, _ -> null },
        )

    private fun TestScope.tickSeconds(
        controller: DirectionsController,
        seconds: Int,
    ) {
        repeat(seconds) {
            advanceTimeBy(1.seconds)
            controller.tickGuidance()
        }
    }

    @Test
    fun longTunnelAdvancesDotProgressArrivalAndTurnsNeverAboveRoadSpeed() =
        runTest {
            // 5 km route: tunnel from index 5 (~500 m) to index 35 (~3,500 m), road speed 64.8 km/h (18 m/s).
            val route = straightNorthRoute(numPoints = 51)
            val along = cumulativeMeters(route.points)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 0.5,
                            beginShapeIndex = 0,
                            endShapeIndex = 5,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 90.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 3.0,
                            beginShapeIndex = 5,
                            endShapeIndex = 35,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 64.8,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.5,
                            beginShapeIndex = 35,
                            endShapeIndex = 50,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 90.0,
                        ),
                    ),
                )
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            // Enter tunnel driving at 25 m/s (faster than tunnel's 18 m/s road speed).
            c.startGuidance(route.points[0], accuracyMeters = 5.0)
            advanceTimeBy(4.seconds)
            val p100 = pointAtAlong(route, 100.0)
            c.guide(p100, accuracyMeters = 5.0)
            advanceTimeBy(20.seconds)
            val p600 = pointAtAlong(route, 600.0) // inside tunnel (500..3500 m), speed = (600-100)/20 = 25 m/s
            c.guide(p600, accuracyMeters = 5.0)

            val initialLeft =
                c.directions.value!!
                    .progress!!
                    .metersLeft
            val initialArrival = guidanceArrival(c.directions.value!!, Instant.fromEpochSeconds(100))!!

            // 2 seconds without a fix: still not estimating.
            tickSeconds(c, 2)
            assertFalse(c.directions.value!!.positionEstimated)
            assertFalse(c.directions.value!!.tunnelEstimated)

            // At 3 seconds without a fix: tunnel estimation kicks in, capped to 18 m/s (never 25 m/s!).
            tickSeconds(c, 1)
            val d3 = c.directions.value!!
            assertTrue(d3.positionEstimated)
            assertTrue(d3.tunnelEstimated)
            assertEquals(600.0 + 3 * 18.0, d3.progress!!.along, 0.5)
            assertTrue(d3.progress.metersLeft < initialLeft)
            assertTrue(guidanceArrival(d3, Instant.fromEpochSeconds(100))!! < initialArrival)
            assertEquals(p600, d3.realPosition)
            assertNotEquals(p600, d3.position)
            assertEquals(
                PositionTrouble.TunnelEstimated,
                positionTrouble(
                    precise,
                    unavailable = false,
                    quietFor = d3.signalQuietFor,
                    tunnelEstimated = d3.tunnelEstimated,
                    waitingAtTunnelEnd = d3.waitingAtTunnelEnd,
                    estimatingOutside = d3.estimatingOutside,
                ),
            )

            // Continue 30 more seconds inside tunnel: still capped at 18 m/s, chip stays TunnelEstimated even past 15 s.
            tickSeconds(c, 30)
            val d33 = c.directions.value!!
            assertTrue(d33.tunnelEstimated)
            assertTrue(d33.signalQuietFor >= NO_SIGNAL_AFTER)
            assertEquals(600.0 + 33 * 18.0, d33.progress!!.along, 0.5)
            assertEquals(
                PositionTrouble.TunnelEstimated,
                positionTrouble(
                    precise,
                    unavailable = false,
                    quietFor = d33.signalQuietFor,
                    tunnelEstimated = d33.tunnelEstimated,
                    waitingAtTunnelEnd = d33.waitingAtTunnelEnd,
                    estimatingOutside = d33.estimatingOutside,
                ),
            )
            assertEquals(
                along[5],
                d33.routeTunnels.tunnels
                    .single()
                    .startAlong,
                0.5,
            )
        }

    @Test
    fun forkInsideTunnelAnnouncesWarningAndPreTurnWhileEstimated() =
        runTest {
            val pts = List(41) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) } // ~4,000 m
            val along = cumulativeMeters(pts)
            val steps =
                listOf(
                    RouteStep(
                        "Enter tunnel.",
                        Turn.Depart,
                        along[22],
                        pts[0],
                        shapeIndex = 0,
                        seconds = along[22] / 20.0,
                        spoken = SpokenStep(null, "Drive into the tunnel.", null),
                    ),
                    RouteStep(
                        "Keep right toward Gotthard.",
                        Turn.KeepRight,
                        along[40] - along[22],
                        pts[22],
                        shapeIndex = 22,
                        seconds = (along[40] - along[22]) / 20.0,
                        spoken = SpokenStep("Keep right toward Gotthard.", "Keep right toward Gotthard.", null),
                    ),
                    RouteStep("Arrive.", Turn.Arrive, 0.0, pts.last(), shapeIndex = 40, seconds = 0.0),
                )
            val route = Route(pts, seconds = along.last() / 20.0, meters = along.last(), steps = steps)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 4.0,
                            beginShapeIndex = 0,
                            endShapeIndex = 40,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", pts.last(), pts.first())
            advanceUntilIdle()

            val spoken = ArrayList<String>()
            val prompts = VoicePrompts()
            c.startGuidance(pts.first(), accuracyMeters = 5.0)
            prompts.next(c.directions.value!!)?.let(spoken::add)
            advanceTimeBy(5.seconds)
            c.guide(pointAtAlong(route, 100.0), accuracyMeters = 5.0) // 20 m/s
            prompts.next(c.directions.value!!)?.let(spoken::add)

            // GPS drops inside tunnel at 100 m; fork is at ~2,202 m.
            // Step warning should fire at ~500-600 m before 2,202 m (~1,600 m), and pre-turn ~140 m before (~2,060 m).
            var sawWarning = false
            var sawPreTurn = false
            repeat(105) {
                advanceTimeBy(1.seconds)
                c.tickGuidance()
                val text = prompts.next(c.directions.value!!)
                if (text != null) {
                    spoken += text
                    if ("keep right toward gotthard" in text.lowercase() && text.startsWith("In ")) sawWarning = true
                    if (text == "Keep right toward Gotthard.") sawPreTurn = true
                }
            }
            assertTrue(c.directions.value!!.tunnelEstimated)
            assertTrue(sawWarning, "Expected tunnel fork warning prompt in $spoken")
            assertTrue(sawPreTurn, "Expected tunnel fork pre-turn prompt in $spoken")
        }

    @Test
    fun exitWaitStopsAtTunnelEndAndShowsNoSignalWithoutDrivingPast() =
        runTest {
            val route = straightNorthRoute(numPoints = 31) // 3,000 m
            val along = cumulativeMeters(route.points)
            // Tunnel from 200 m (idx 2) to 600 m (idx 6) at 72 km/h (20 m/s).
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 0.2,
                            beginShapeIndex = 0,
                            endShapeIndex = 2,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 0.4,
                            beginShapeIndex = 2,
                            endShapeIndex = 6,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 2.4,
                            beginShapeIndex = 6,
                            endShapeIndex = 30,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(12.seconds)
            c.guide(pointAtAlong(route, 240.0), accuracyMeters = 5.0) // inside tunnel (200..600 m) at 20 m/s

            // 18 s takes us from 240 m to 600 m (tunnel end), then 5 more seconds wait there without moving past 600 m!
            tickSeconds(c, 23)
            val waiting = c.directions.value!!
            assertEquals(along[6], waiting.progress!!.along, 0.5)
            assertTrue(waiting.waitingAtTunnelEnd)
            assertFalse(waiting.tunnelEstimated)
            assertTrue(waiting.signalQuietFor >= NO_SIGNAL_AFTER)
            assertEquals(
                PositionTrouble.NoSignal,
                positionTrouble(
                    precise,
                    unavailable = false,
                    quietFor = waiting.signalQuietFor,
                    tunnelEstimated = waiting.tunnelEstimated,
                    waitingAtTunnelEnd = waiting.waitingAtTunnelEnd,
                    estimatingOutside = waiting.estimatingOutside,
                ),
            )
        }

    @Test
    fun twoTunnelsWithShortGapResetsInGapAndWaitsAtFirstTunnelIfNoFixArrives() =
        runTest {
            // Tunnel 1: 200..500 m; gap: 500..650 m (150 m); Tunnel 2: 650..1,200 m.
            val route = straightNorthRoute(numPoints = 31)
            val along = cumulativeMeters(route.points)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 0.2,
                            beginShapeIndex = 0,
                            endShapeIndex = 2,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 0.3,
                            beginShapeIndex = 2,
                            endShapeIndex = 5,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 0.15,
                            beginShapeIndex = 5,
                            endShapeIndex = 6,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 0.6,
                            beginShapeIndex = 6,
                            endShapeIndex = 12,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.8,
                            beginShapeIndex = 12,
                            endShapeIndex = 30,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(12.seconds)
            c.guide(pointAtAlong(route, 240.0), accuracyMeters = 5.0) // inside Tunnel 1 at 20 m/s

            // Estimate inside Tunnel 1 for 5 s -> 340 m.
            tickSeconds(c, 5)
            assertTrue(c.directions.value!!.tunnelEstimated)
            assertEquals(
                340.0,
                c.directions.value!!
                    .progress!!
                    .along,
                0.5,
            )

            // Real fix arrives in the open-air gap at 520 m, then 620 m (20 m/s -> 5 s later, right before Tunnel 2 at 600 m!).
            c.guide(pointAtAlong(route, 520.0), accuracyMeters = 6.0)
            assertFalse(c.directions.value!!.positionEstimated)
            advanceTimeBy(5.seconds)
            c.guide(pointAtAlong(route, 620.0), accuracyMeters = 6.0) // inside Tunnel 2 (starts at idx 6 ~600 m)!
            assertFalse(c.directions.value!!.tunnelEstimated)

            // GPS drops again in Tunnel 2: after 3 s it estimates cleanly through Tunnel 2!
            tickSeconds(c, 3)
            val inTunnel2 = c.directions.value!!
            assertTrue(inTunnel2.tunnelEstimated)
            assertEquals(620.0 + 3 * 20.0, inTunnel2.progress!!.along, 1.0)
            assertTrue(inTunnel2.progress.along < along[12])
        }

    @Test
    fun badFirstFixAndCoarseInTunnelFixNeverRerouteUntilThreeAgreeingFixes() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 2.0,
                            beginShapeIndex = 0,
                            endShapeIndex = 20,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.0,
                            beginShapeIndex = 20,
                            endShapeIndex = 30,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            var rerouteCalls = 0
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        rerouteCalls += 1
                        return RouteAnswer.Found(route, "https://v.test")
                    }

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()
            val initialRequests = rerouteCalls

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(10.seconds)
            c.guide(pointAtAlong(route, 200.0), accuracyMeters = 5.0)
            tickSeconds(c, 5)
            assertTrue(c.directions.value!!.tunnelEstimated)

            // Coarse cell-tower fix (500 m accuracy) inside tunnel is ignored completely!
            c.guide(GeoPoint(47.005, 8.600), accuracyMeters = 500.0)
            assertTrue(c.directions.value!!.tunnelEstimated)
            assertEquals(initialRequests, rerouteCalls)

            // Real fix at tunnel exit wins at once, even if first poor fix is 120 m off with 60 m accuracy -> NO reroute!
            val poorOffFix = GeoPoint(47.020, 8.502) // ~150 m east of route
            c.guide(poorOffFix, accuracyMeters = 60.0)
            advanceUntilIdle()
            assertFalse(c.directions.value!!.positionEstimated)
            assertEquals(poorOffFix, c.directions.value!!.position)
            assertEquals(initialRequests, rerouteCalls)

            // 1st and 2nd accurate off-route fixes: still no reroute (needs 3 agreeing fixes after tunnel).
            val off1 = GeoPoint(47.021, 8.502)
            val off2 = GeoPoint(47.022, 8.502)
            c.guide(off1, accuracyMeters = 10.0)
            advanceTimeBy(2.seconds)
            c.guide(off2, accuracyMeters = 10.0)
            advanceUntilIdle()
            assertEquals(initialRequests, rerouteCalls)

            // 3rd agreeing accurate off-route fix triggers reroute!
            val off3 = GeoPoint(47.023, 8.502)
            advanceTimeBy(2.seconds)
            c.guide(off3, accuracyMeters = 10.0)
            advanceUntilIdle()
            assertEquals(initialRequests + 1, rerouteCalls)
        }

    @Test
    fun shortGapOutsideTunnelAdvancesAtMostTenSecondsThenStands() =
        runTest {
            val route = straightNorthRoute(numPoints = 31) // no tunnels!
            val routing = Routing { _, _ -> RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(10.seconds)
            c.guide(pointAtAlong(route, 200.0), accuracyMeters = 5.0) // 20 m/s

            // At 5 s without GPS: advances 5 * 20 = 100 m (to 300 m), dot estimated, NO tunnel chip!
            tickSeconds(c, 5)
            val d5 = c.directions.value!!
            assertTrue(d5.positionEstimated)
            assertFalse(d5.tunnelEstimated)
            assertTrue(d5.estimatingOutside)
            assertEquals(300.0, d5.progress!!.along, 0.5)
            assertNull(
                positionTrouble(
                    precise,
                    unavailable = false,
                    quietFor = d5.signalQuietFor,
                    tunnelEstimated = d5.tunnelEstimated,
                    waitingAtTunnelEnd = d5.waitingAtTunnelEnd,
                    estimatingOutside = d5.estimatingOutside,
                ),
            )

            // At 20 s without GPS: capped at 10 s * 20 m/s = 200 m (400 m total), then stands and shows NoSignal at 15 s!
            tickSeconds(c, 15)
            val d20 = c.directions.value!!
            assertEquals(400.0, d20.progress!!.along, 0.5)
            assertFalse(d20.estimatingOutside)
            assertEquals(
                PositionTrouble.NoSignal,
                positionTrouble(
                    precise,
                    unavailable = false,
                    quietFor = d20.signalQuietFor,
                    tunnelEstimated = d20.tunnelEstimated,
                    waitingAtTunnelEnd = d20.waitingAtTunnelEnd,
                    estimatingOutside = d20.estimatingOutside,
                ),
            )
        }

    @Test
    fun stationaryUserDoesNotDriftWhenGpsStops() =
        runTest {
            val route = straightNorthRoute(numPoints = 21)
            val routing = Routing { _, _ -> RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(5.seconds)
            c.guide(route.points.first(), accuracyMeters = 5.0) // 0 m/s!
            tickSeconds(c, 8)
            assertFalse(c.directions.value!!.positionEstimated)
            assertEquals(
                0.0,
                c.directions.value!!
                    .progress!!
                    .along,
                0.5,
            )
        }

    @Test
    fun bikeAndWalkUseSameTunnelAndGapRulesWithoutCarTolls() =
        runTest {
            val route = straightNorthRoute(numPoints = 21, speedKmh = 18.0) // 5 m/s
            val seenModes = ArrayList<TravelMode>()
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = true,
                            lengthKm = 2.0,
                            beginShapeIndex = 0,
                            endShapeIndex = 20,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 18.0,
                        ),
                    ),
                )
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                        mode: TravelMode,
                    ): String {
                        seenModes += mode
                        return traceJson
                    }
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first(), mode = TravelMode.Walk)
            advanceUntilIdle()
            assertEquals(listOf(TravelMode.Walk), seenModes)
            assertNull(routeTollLine(c.directions.value!!, route))

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(4.seconds)
            c.guide(pointAtAlong(route, 6.0), accuracyMeters = 5.0) // 1.5 m/s walk
            tickSeconds(c, 4)
            assertTrue(c.directions.value!!.tunnelEstimated)
            assertEquals(
                6.0 + 4 * 1.5,
                c.directions.value!!
                    .progress!!
                    .along,
                0.5,
            )
        }

    @Test
    fun restartInsideTunnelWithSingleFixUsesRoadSpeedAndOfflineUsesFetchedTunnels() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 3.0,
                            beginShapeIndex = 0,
                            endShapeIndex = 30,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            var routingOnline = true
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = if (routingOnline) RouteAnswer.Found(route, "https://v.test") else RouteAnswer.Unreachable

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String? = if (routingOnline) traceJson else null
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()
            assertEquals(
                1,
                c.directions.value!!
                    .routeTunnels.tunnels.size,
            )

            // Network drops (e.g. entered tunnel / offline), and guidance restarts with 1 fix inside the tunnel.
            routingOnline = false
            val insidePoint = pointAtAlong(route, 500.0)
            c.startGuidance(insidePoint, accuracyMeters = 5.0)
            tickSeconds(c, 5)
            val d = c.directions.value!!
            assertTrue(d.tunnelEstimated)
            assertEquals(500.0 + 5 * 20.0, d.progress!!.along, 1.0)

            // Ending guidance restores realPosition so no estimate is ever left behind for GPX/Saved/OpenIn.
            c.endGuidance()
            val ended = c.directions.value!!
            assertFalse(ended.positionEstimated)
            assertEquals(insidePoint, ended.position)
            assertEquals(insidePoint, ended.realPosition)
            assertEquals(insidePoint, guidanceRouteAgainPosition(ended, null))
        }

    @Test
    fun gpsStopsRightBeforeTunnelPortalAdvancesIntoTunnelAndDrivesThrough() =
        runTest {
            val route = straightNorthRoute(numPoints = 31) // ~3000 m north at 20 m/s
            val along = cumulativeMeters(route.points)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 0.5,
                            beginShapeIndex = 0,
                            endShapeIndex = 5,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.5,
                            beginShapeIndex = 5,
                            endShapeIndex = 20,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.0,
                            beginShapeIndex = 20,
                            endShapeIndex = 30,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(20.seconds)
            c.guide(pointAtAlong(route, 400.0), accuracyMeters = 5.0) // 20 m/s
            advanceTimeBy(2.seconds + kotlin.time.Duration.parse("500ms"))
            c.guide(pointAtAlong(route, 450.0), accuracyMeters = 5.0) // 50 m before tunnel portal at ~500 m

            // GPS drops right before the portal: after 3 s it enters the tunnel and estimates through it (past 10 s!).
            tickSeconds(c, 3)
            val entering = c.directions.value!!
            assertTrue(entering.positionEstimated)
            assertTrue(entering.progress!!.along > along[5])
            assertTrue(entering.tunnelEstimated)
            assertEquals(
                PositionTrouble.TunnelEstimated,
                positionTrouble(
                    precise,
                    unavailable = false,
                    quietFor = entering.signalQuietFor,
                    tunnelEstimated = entering.tunnelEstimated,
                    waitingAtTunnelEnd = entering.waitingAtTunnelEnd,
                    estimatingOutside = entering.estimatingOutside,
                ),
            )

            tickSeconds(c, 15) // 18 s total without GPS: still advancing smoothly inside tunnel!
            val deeper = c.directions.value!!
            assertTrue(deeper.tunnelEstimated)
            assertEquals(450.0 + 18 * 20.0, deeper.progress!!.along, 2.0)
        }

    @Test
    fun postTunnelGoodFixesClearRecoveryAndResumeTwoFixRerouting() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.5,
                            beginShapeIndex = 0,
                            endShapeIndex = 15,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.5,
                            beginShapeIndex = 15,
                            endShapeIndex = 30,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            var rerouteCalls = 0
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        rerouteCalls += 1
                        return RouteAnswer.Found(route, "https://v.test")
                    }

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()
            val initialRequests = rerouteCalls

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(10.seconds)
            c.guide(pointAtAlong(route, 200.0), accuracyMeters = 5.0)
            tickSeconds(c, 4)
            assertTrue(c.directions.value!!.tunnelEstimated)

            // Three good on-route fixes at the exit settle recovery back to normal 2-fix rerouting.
            c.guide(pointAtAlong(route, 1550.0), accuracyMeters = 8.0)
            advanceTimeBy(2.seconds)
            c.guide(pointAtAlong(route, 1600.0), accuracyMeters = 8.0)
            advanceTimeBy(2.seconds)
            c.guide(pointAtAlong(route, 1650.0), accuracyMeters = 8.0)
            advanceUntilIdle()
            assertFalse(c.directions.value!!.positionEstimated)

            // Once recovery has cleared, two off-route fixes trigger a normal reroute immediately.
            c.guide(GeoPoint(47.015, 8.502), accuracyMeters = 8.0)
            advanceTimeBy(2.seconds)
            c.guide(GeoPoint(47.016, 8.502), accuracyMeters = 8.0)
            advanceUntilIdle()
            assertEquals(initialRequests + 1, rerouteCalls)
        }

    @Test
    fun jamBeforeStopInsideTunnelDoesNotCommitStopOrSpeakArrivalUntilRealFixArrives() =
        runTest {
            val points = List(21) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
            val along = cumulativeMeters(points)
            val stopPt = points[8]
            val route =
                Route(
                    points = points,
                    seconds = 100.0,
                    meters = along.last(),
                    steps =
                        listOf(
                            RouteStep("Drive north.", Turn.Depart, along[8], points.first(), shapeIndex = 0, seconds = 40.0),
                            RouteStep("Arrive at Stop 1.", Turn.Arrive, 0.0, stopPt, shapeIndex = 8, seconds = 0.0),
                            RouteStep("Continue north.", Turn.Depart, along.last() - along[8], stopPt, shapeIndex = 8, seconds = 60.0),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, points.last(), shapeIndex = 20, seconds = 0.0),
                        ),
                    legs =
                        listOf(
                            RouteLeg(seconds = 40.0, meters = along[8], stepRange = 0 until 2, endPointIndex = 8),
                            RouteLeg(seconds = 60.0, meters = along.last() - along[8], stepRange = 2 until 4, endPointIndex = 20),
                        ),
                )
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 2.0,
                            beginShapeIndex = 0,
                            endShapeIndex = 20,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val stop = RouteStop("osm:node/10", stopPt, "Rest Area")
            val c = controller(routing)
            c.start("osm:node/1", points.last(), points.first(), stops = listOf(stop))
            advanceUntilIdle()

            c.startGuidance(points.first(), accuracyMeters = 5.0)
            advanceTimeBy(15.seconds)
            c.guide(pointAtAlong(route, 300.0), accuracyMeters = 5.0) // 20 m/s, stop is at ~800 m

            val prompts = VoicePrompts()
            val cues = GuidanceCues()
            val spoken = mutableListOf<String>()
            val vibrated = mutableListOf<GuidanceCue>()
            prompts.next(c.directions.value!!)?.let(spoken::add)
            cues.next(c.directions.value!!)?.let(vibrated::add)

            // Driver hits a jam at 350 m while GPS drops; estimate overshoots past the 800 m stop to ~900 m.
            repeat(30) {
                advanceTimeBy(1.seconds)
                c.tickGuidance()
                val d = c.directions.value!!
                prompts.next(d)?.let(spoken::add)
                cues.next(d)?.let(vibrated::add)
            }
            val estimated = c.directions.value!!
            assertTrue(estimated.tunnelEstimated)
            assertTrue(estimated.progress!!.along > along[8])
            assertEquals(0, estimated.reachedStops)
            assertFalse(spoken.any { it.contains("arrived", ignoreCase = true) || it.contains("Arrive at Rest Area") })
            assertFalse(GuidanceCue.Arrival in vibrated)

            // Real fix arrives in the jam at 350 m (still before the 800 m stop).
            c.guide(pointAtAlong(route, 350.0), accuracyMeters = 5.0)
            val realBeforeStop = c.directions.value!!
            assertFalse(realBeforeStop.positionEstimated)
            assertEquals(0, realBeforeStop.reachedStops)
            assertEquals(1, realBeforeStop.stopsAhead.size)

            // Later real fix reaches the stop: now it commits, speaks, and vibrates once.
            advanceTimeBy(25.seconds)
            c.guide(stopPt, accuracyMeters = 5.0)
            val atStop = c.directions.value!!
            assertEquals(1, atStop.reachedStops)
            assertEquals("You have arrived at Rest Area.", prompts.next(atStop))
            assertEquals(GuidanceCue.Arrival, cues.next(atStop))
        }

    @Test
    fun addingStopWhileEstimatingRequestsFromRealPositionAndContinuesEstimatingAfterwards() =
        runTest {
            val route = straightNorthRoute(numPoints = 41) // ~4000 m tunnel
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 4.0,
                            beginShapeIndex = 0,
                            endShapeIndex = 40,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            val askedStarts = mutableListOf<GeoPoint>()
            val detourOrigins = mutableListOf<GeoPoint>()
            val routing =
                object : Routing, WaypointRouting, MatrixRouting, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        points.firstOrNull()?.let(askedStarts::add)
                        return RouteAnswer.Found(route, "https://v.test")
                    }

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: to.pubky.maps.config.VehicleProfile,
                    ): RouteAnswer {
                        waypoints.firstOrNull()?.point?.let(askedStarts::add)
                        return RouteAnswer.Found(route, "https://v.test")
                    }

                    override suspend fun detourSeconds(
                        origin: GeoPoint,
                        nextTarget: GeoPoint,
                        candidates: List<GeoPoint>,
                        mode: TravelMode,
                    ): List<Double?> {
                        detourOrigins += origin
                        return candidates.map { 60.0 }
                    }

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(10.seconds)
            val lastRealPos = pointAtAlong(route, 200.0)
            c.guide(lastRealPos, accuracyMeters = 5.0)
            tickSeconds(c, 10)
            val est = c.directions.value!!
            assertTrue(est.tunnelEstimated)
            assertTrue(est.progress!!.along > 350.0)

            // Detour calculation while estimating must originate from the last real fix, not the estimate.
            val candidate = GeoPoint(47.010, 8.501)
            c.detourSeconds(listOf(candidate))
            assertEquals(listOf(lastRealPos), detourOrigins)

            // Adding a stop while estimating must request the new route from realPosition and continue estimating.
            askedStarts.clear()
            c.addNextStop(RouteStop("osm:node/99", candidate, "Fuel Stop"))
            advanceUntilIdle()
            assertEquals(listOf(lastRealPos), askedStarts)

            tickSeconds(c, 2)
            val afterStop = c.directions.value!!
            assertTrue(afterStop.tunnelEstimated, "Estimation must continue in tunnel after stop reroute")
            assertTrue(afterStop.progress!!.along > 400.0)
        }

    @Test
    fun wrongExitWith50mAccuracyReroutesAfter20sRecoveryWindowWithin25s() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.5,
                            beginShapeIndex = 0,
                            endShapeIndex = 15,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 1.5,
                            beginShapeIndex = 15,
                            endShapeIndex = 30,
                            countryCode = "CH",
                            tunnel = false,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            var rerouteCalls = 0
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        rerouteCalls += 1
                        return RouteAnswer.Found(route, "https://v.test")
                    }

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()
            val initialRequests = rerouteCalls

            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(10.seconds)
            c.guide(pointAtAlong(route, 200.0), accuracyMeters = 5.0)
            tickSeconds(c, 4)
            assertTrue(c.directions.value!!.tunnelEstimated)

            // Exit onto a wrong ramp with 50 m accuracy fixes (> 35 m post-tunnel threshold, > 50 m off route).
            // During the 20 s recovery window, poor off-route fixes do not reroute; after 20 s, normal rules hold (~22-25 s).
            repeat(19) { i ->
                advanceTimeBy(1.seconds)
                c.guide(GeoPoint(47.015 + i * 0.0001, 8.503), accuracyMeters = 50.0)
                advanceUntilIdle()
            }
            assertEquals(initialRequests, rerouteCalls)

            // Past 20 s, three 50 m off-route fixes trigger a normal reroute (at t=22 s, well within 25 s).
            repeat(4) { i ->
                advanceTimeBy(1.seconds)
                c.guide(GeoPoint(47.017 + i * 0.0001, 8.503), accuracyMeters = 50.0)
                advanceUntilIdle()
            }
            assertEquals(initialRequests + 1, rerouteCalls)
        }

    @Test
    fun cachedOlderPositionDuringTunnelEstimationChangesNothing() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val traceJson =
                traceJsonForEdges(
                    listOf(
                        ValhallaTraceEdge(
                            toll = false,
                            lengthKm = 3.0,
                            beginShapeIndex = 0,
                            endShapeIndex = 30,
                            countryCode = "CH",
                            tunnel = true,
                            speedKmh = 72.0,
                        ),
                    ),
                )
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            c.startGuidance(route.points.first(), accuracyMeters = 5.0, measuredAt = t0, age = Duration.ZERO)
            advanceTimeBy(10.seconds)
            val p200 = pointAtAlong(route, 200.0)
            c.guide(p200, accuracyMeters = 5.0, measuredAt = t0 + 10.seconds, age = Duration.ZERO)
            tickSeconds(c, 5)
            val est = c.directions.value!!
            assertTrue(est.tunnelEstimated)
            val alongBeforeCached = est.progress!!.along

            // A 60 s old cached fix from before the tunnel is ignored, even with a newer wall clock.
            c.guide(pointAtAlong(route, 100.0), accuracyMeters = 8.0, measuredAt = t0 + 20.seconds, age = 60.seconds)
            c.guide(pointAtAlong(route, 150.0), accuracyMeters = 8.0, measuredAt = t0 + 30.seconds, age = 60.seconds)
            val afterCached = c.directions.value!!
            assertTrue(afterCached.tunnelEstimated)
            assertTrue(afterCached.positionEstimated)
            assertEquals(p200, afterCached.realPosition)
            assertEquals(alongBeforeCached, afterCached.progress!!.along, 0.01)
        }

    @Test
    fun tunnelEndingPastMaxNonArrivedAlongTransitionsToWaitingAtTunnelEnd() =
        runTest {
            // 1,000 m route where tunnel runs all the way to the destination (past maxNonArrivedAlong).
            val route = straightNorthRoute(numPoints = 11)
            val along = cumulativeMeters(route.points)
            val estimator = TunnelGuidanceEstimator()
            val tunnels =
                RouteTunnels(
                    tunnels = listOf(RouteTunnel(0.0, along.last())),
                    speedSpans = listOf(RouteSpeedSpan(0.0, along.last(), 20.0)),
                )
            val fakeTime = testScheduler.timeSource
            estimator.onRealFix(route, route.points.first(), 5.0, fakeTime.markNow(), fakeTime.markNow())
            advanceTimeBy(10.seconds)
            estimator.onRealFix(route, pointAtAlong(route, 200.0), 5.0, fakeTime.markNow(), fakeTime.markNow())

            var lastTick: TunnelEstimateTick? = null
            repeat(50) {
                advanceTimeBy(1.seconds)
                lastTick = estimator.tick(route, tunnels)
            }
            val settled = lastTick!!
            assertFalse(settled.tunnelEstimated, "Stopping at maxNonArrivedAlong must not stay tunnelEstimated forever")
            assertTrue(settled.waitingAtTunnelEnd, "Stopping at maxNonArrivedAlong must mark waitingAtTunnelEnd")
        }

    @Test
    fun backwardJumpClearsCarriedSpeedAndResetClearsStaleRecovery() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val tunnels =
                RouteTunnels(
                    tunnels = emptyList(),
                    speedSpans = listOf(RouteSpeedSpan(0.0, route.meters, 20.0)),
                )
            val fakeTime = testScheduler.timeSource
            val estimator = TunnelGuidanceEstimator()
            estimator.onRealFix(route, route.points.first(), 5.0, fakeTime.markNow(), fakeTime.markNow())
            advanceTimeBy(10.seconds)
            estimator.onRealFix(route, pointAtAlong(route, 200.0), 5.0, fakeTime.markNow(), fakeTime.markNow()) // carriedSpeed = 20 m/s
            advanceTimeBy(5.seconds)
            // Driver braked/stopped and gets a > 5 m backward GPS bounce right before losing signal outside tunnels.
            estimator.onRealFix(route, pointAtAlong(route, 190.0), 5.0, fakeTime.markNow(), fakeTime.markNow())
            advanceTimeBy(3.seconds)
            assertNull(estimator.tick(route, tunnels))

            // Post-tunnel recovery on route 1 must not survive reset(keepCarriedSpeed = true) onto route 2.
            val tunnelOnly = RouteTunnels(tunnels = listOf(RouteTunnel(0.0, 500.0)))
            estimator.onRealFix(route, pointAtAlong(route, 250.0), 5.0, fakeTime.markNow(), fakeTime.markNow())
            advanceTimeBy(3.seconds)
            estimator.tick(route, tunnelOnly)
            // Exit tunnel -> creates PostTunnelRecovery.
            estimator.onRealFix(route, pointAtAlong(route, 600.0), 5.0, fakeTime.markNow(), fakeTime.markNow())

            val route2 = straightNorthRoute(numPoints = 31)
            estimator.reset(keepCarriedSpeed = true)
            estimator.reanchorOnRoute(route2, routeProgress(route2, route2.points.first()))
            val offDecision =
                estimator.onRealFix(
                    route2,
                    GeoPoint(47.01, 8.505),
                    accuracyMeters = 50.0,
                    fixMark = fakeTime.markNow(),
                    nowMark = fakeTime.markNow(),
                )
            assertIs<TunnelFixDecision.AcceptOffRoute>(offDecision)
            assertTrue(offDecision.countForReroute)
            assertEquals(REROUTE_AFTER_FIXES, offDecision.requiredFixes)
        }

    @Test
    fun clockSetBackOneHourWhileDrivingKeepsAcceptingRealFixes() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val c = controller(Routing { _, _ -> RouteAnswer.Found(route, "https://v.test") })
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            c.startGuidance(route.points.first(), accuracyMeters = 5.0, measuredAt = t0)
            advanceTimeBy(5.seconds)
            val p100 = pointAtAlong(route, 100.0)
            c.guide(p100, accuracyMeters = 5.0, measuredAt = t0 + 5.seconds)
            assertEquals(p100, c.directions.value?.realPosition)

            // Wall clock jumps back 1 hour while the driver keeps moving along the road.
            advanceTimeBy(5.seconds)
            val p200 = pointAtAlong(route, 200.0)
            c.guide(p200, accuracyMeters = 5.0, measuredAt = t0 - 1.hours + 10.seconds)
            assertEquals(
                p200,
                c.directions.value?.realPosition,
                "Real position must advance when wall clock rolls back 1 hour",
            )
            assertTrue(
                (
                    c.directions.value
                        ?.progress
                        ?.along ?: 0.0
                ) >= 195.0,
            )
        }

    @Test
    fun networkPositionThirtySecondsAheadDoesNotBlockSubsequentGpsFixes() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJsonForEdges(listOf(ValhallaTraceEdge(false, 3.0, 0, 30, null, tunnel = true, speedKmh = 72.0)))
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            c.startGuidance(route.points.first(), accuracyMeters = 5.0, measuredAt = t0)
            advanceTimeBy(2.seconds)
            // Network fix arrives with a clock 30 s ahead of real UTC.
            val p40 = pointAtAlong(route, 40.0)
            c.guide(p40, accuracyMeters = 30.0, measuredAt = t0 + 32.seconds)
            assertEquals(p40, c.directions.value?.realPosition)

            // 2 s later a real GPS fix arrives with the real UTC clock (28 s behind the network fix's wall clock).
            advanceTimeBy(2.seconds)
            val p80 = pointAtAlong(route, 80.0)
            c.guide(p80, accuracyMeters = 5.0, measuredAt = t0 + 4.seconds)
            assertEquals(p80, c.directions.value?.realPosition, "GPS fix must not be dropped behind a 30 s ahead network clock")

            // Tunnel estimation speed must follow the real 20 m/s (40 m in 2 s), not wall-clock delta.
            tickSeconds(c, 5)
            val est = c.directions.value!!
            assertTrue(est.tunnelEstimated)
            assertTrue(
                (est.progress?.along ?: 0.0) in 160.0..200.0,
                "Expected ~180 m at 20 m/s after 5 s, got ${est.progress?.along}",
            )
        }

    @Test
    fun retryMissingRestoresRealProgressAlongsideRealPosition() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val rerouteGate = kotlinx.coroutines.CompletableDeferred<RouteAnswer>()
            var failReroute = true
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        if (points.first() == route.points.first()) return RouteAnswer.Found(route, "https://v.test")
                        return if (failReroute) RouteAnswer.Unreachable else rerouteGate.await()
                    }

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJsonForEdges(listOf(ValhallaTraceEdge(false, 3.0, 0, 30, null, tunnel = true, speedKmh = 72.0)))
                }
            val health =
                to.pubky.maps.status
                    .ServiceHealth()
            val c =
                DirectionsController(
                    routing,
                    this,
                    health = health,
                    work = StandardTestDispatcher(testScheduler),
                    timeSource = testScheduler.timeSource,
                    camerasOnRoute = { _, _ -> null },
                )
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()
            c.startGuidance(route.points.first(), accuracyMeters = 5.0)
            advanceTimeBy(10.seconds)
            val realPos = pointAtAlong(route, 400.0)
            c.guide(realPos, accuracyMeters = 5.0)
            val realAlong =
                c.directions.value
                    ?.realProgress
                    ?.along!!
            tickSeconds(c, 5)
            val duringEst = c.directions.value!!
            assertTrue(duringEst.tunnelEstimated)
            assertTrue(duringEst.progress!!.along > realAlong + 50.0)

            // Manual reroute fails Unreachable (routeAgainFrom clears realProgress while leaving estimated progress until retried).
            c.routeAgainFrom(realPos)
            advanceUntilIdle()
            assertEquals(RouteStatus.Unreachable, c.directions.value?.noNewRoute)

            // Retry routing while request stays in flight: progress must restore to realAlong!
            failReroute = false
            health.tryAgain()
            val retried = c.directions.value!!
            assertFalse(retried.positionEstimated)
            assertEquals(realPos, retried.position)
            assertEquals(
                realAlong,
                retried.progress!!.along,
                0.5,
                "retryMissing() must restore realProgress while retry is in flight",
            )
            rerouteGate.complete(RouteAnswer.Found(route, "https://v.test"))
            advanceUntilIdle()
        }

    @Test
    fun futureInitialPositionAndNormalFixesAfterAreEveryOneTaken() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val c = controller(Routing { _, _ -> RouteAnswer.Found(route, "https://v.test") })
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            // First position from the future (negative age clamped to 0), re-emitted, then normal 1 Hz fixes: every one is taken.
            c.startGuidance(route.points.first(), accuracyMeters = 5.0, measuredAt = t0, age = (-60).seconds)
            assertFalse(c.guide(route.points.first(), accuracyMeters = 5.0, measuredAt = t0, age = (-60).seconds))
            for (sec in 1..6) {
                advanceTimeBy(1.seconds)
                val pos = pointAtAlong(route, sec * 20.0)
                assertTrue(
                    c.guide(pos, accuracyMeters = 5.0, measuredAt = t0 + sec.seconds, age = Duration.ZERO),
                    "Normal fix #$sec after future initial fix must be accepted immediately",
                )
                assertEquals(pos, c.directions.value?.realPosition)
            }
        }

    @Test
    fun alternatingGpsAndNetworkFixesWithTwoSecondsDifferenceAreNeverRefused() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJsonForEdges(listOf(ValhallaTraceEdge(false, 3.0, 0, 30, null, tunnel = true, speedKmh = 72.0)))
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            val speedMps = 15.0
            c.startGuidance(route.points.first(), accuracyMeters = 5.0, measuredAt = t0, age = Duration.ZERO)
            for (sec in 1..6) {
                advanceTimeBy(1.seconds)
                val isNetwork = sec % 2 == 0
                val fixAge = if (isNetwork) 2.seconds else Duration.ZERO
                val fixSec = if (isNetwork) sec - 2 else sec
                val pos = pointAtAlong(route, fixSec * speedMps)
                val acc = if (isNetwork) 25.0 else 5.0
                assertTrue(
                    c.guide(pos, accuracyMeters = acc, measuredAt = t0 + fixSec.seconds, age = fixAge),
                    "Alternating fix #$sec (age=$fixAge) must not be refused",
                )
                assertEquals(pos, c.directions.value?.realPosition)
            }
            // Carried 15 m/s speed from GPS fixes still drives tunnel estimation (not the 20 m/s road limit) when signal drops.
            tickSeconds(c, 5)
            val est = c.directions.value!!
            assertTrue(est.tunnelEstimated)
            // Last fix was at t0 + 4 s (60 m); 5 ticks reach t0 + 11 s (quiet = 7 s): 60 + 7 * 15 = 165 m.
            assertEquals(165.0, est.progress?.along ?: 0.0, 2.0)
        }

    @Test
    fun olderFixBehindLastGpsKeepsMeasuredSpeedOutsideAndInsideTunnel() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            for (inTunnel in listOf(false, true)) {
                val routing =
                    object : Routing, TollTraceRouting {
                        override suspend fun route(
                            points: List<GeoPoint>,
                            mode: TravelMode,
                        ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                        override suspend fun traceAttributes(
                            server: String,
                            encodedPolyline: String,
                        ): String =
                            traceJsonForEdges(
                                listOf(
                                    ValhallaTraceEdge(false, 3.0, 0, 30, null, tunnel = inTunnel, speedKmh = 90.0),
                                ),
                            )
                    }
                val c = controller(routing)
                c.start("osm:node/1", route.points.last(), route.points.first())
                advanceUntilIdle()

                val t0 = Instant.parse("2026-12-30T10:00:00Z")
                c.startGuidance(route.points.first(), accuracyMeters = 5.0, measuredAt = t0, age = Duration.ZERO)
                for (sec in 1..4) {
                    advanceTimeBy(1.seconds)
                    val pos = pointAtAlong(route, sec * 15.0)
                    assertTrue(c.guide(pos, accuracyMeters = 5.0, measuredAt = t0 + sec.seconds, age = Duration.ZERO))
                }
                // Position 2 s older than the 4 s GPS fix and 30 m behind it (60 m -> 30 m), then silence.
                val behind = pointAtAlong(route, 30.0)
                assertTrue(c.guide(behind, accuracyMeters = 25.0, measuredAt = t0 + 2.seconds, age = 2.seconds))

                tickSeconds(c, 3)
                val est = c.directions.value!!
                assertTrue(est.positionEstimated, "inTunnel=$inTunnel should estimate after signal stops")
                if (inTunnel) {
                    assertTrue(est.tunnelEstimated)
                } else {
                    assertTrue(est.estimatingOutside)
                }
                // Quiet since t0 + 2 s is 5 s at t0 + 7 s: 30 m + 5 s * 15 m/s = 105 m (not 30 m outside or 155 m at 25 m/s limit).
                assertEquals(105.0, est.progress?.along ?: 0.0, 1.5)
            }
        }

    @Test
    fun sameOffRoutePositionTwiceCountsOnceWithOrWithoutBootTimeAndDoesNotRestartQuietTime() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            var reroutes = 0
            val routing =
                Routing { points, _ ->
                    if (points.first() != route.points.first()) reroutes += 1
                    RouteAnswer.Found(route, "https://v.test")
                }
            // Without boot time (age = 0) and with boot time (age = 2 s): duplicate (position, measuredAt) changes nothing.
            for (fixAge in listOf(Duration.ZERO, 2.seconds)) {
                reroutes = 0
                val c = controller(routing)
                c.start("osm:node/1", route.points.last(), route.points.first())
                advanceUntilIdle()
                val t0 = Instant.parse("2026-12-30T10:00:00Z")
                c.startGuidance(route.points.first(), accuracyMeters = 5.0, measuredAt = t0, age = Duration.ZERO)
                val off = GeoPoint(47.01, 8.505)
                val offAt = t0 + 5.seconds
                assertTrue(c.guide(off, accuracyMeters = 5.0, measuredAt = offAt, age = fixAge))
                assertFalse(c.guide(off, accuracyMeters = 5.0, measuredAt = offAt, age = fixAge))
                advanceUntilIdle()
                assertEquals(0, reroutes, "Duplicate off-route position (age=$fixAge) must count once and not reroute")
            }

            // Same on-route position twice during tunnel estimation must not reset quiet time or drop estimation.
            val tunnelRouting =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJsonForEdges(listOf(ValhallaTraceEdge(false, 3.0, 0, 30, null, tunnel = true, speedKmh = 72.0)))
                }
            val cEst = controller(tunnelRouting)
            cEst.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()
            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            cEst.startGuidance(route.points.first(), accuracyMeters = 5.0, measuredAt = t0, age = Duration.ZERO)
            advanceTimeBy(10.seconds)
            val p200 = pointAtAlong(route, 200.0)
            assertTrue(cEst.guide(p200, accuracyMeters = 5.0, measuredAt = t0 + 10.seconds, age = Duration.ZERO))
            tickSeconds(cEst, 4)
            assertTrue(cEst.directions.value!!.tunnelEstimated)
            val estAlong =
                cEst.directions.value!!
                    .progress!!
                    .along
            assertFalse(cEst.guide(p200, accuracyMeters = 5.0, measuredAt = t0 + 10.seconds, age = Duration.ZERO))
            assertTrue(cEst.directions.value!!.tunnelEstimated)
            assertEquals(
                estAlong,
                cEst.directions.value!!
                    .progress!!
                    .along,
                0.01,
            )
        }

    @Test
    fun startInsideTunnelWithHourOldPositionShowsPlaceWithoutEstimateUntilFreshFix() =
        runTest {
            val route = straightNorthRoute(numPoints = 31)
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJsonForEdges(listOf(ValhallaTraceEdge(false, 3.0, 0, 30, null, tunnel = true, speedKmh = 72.0)))
                }
            val c = controller(routing)
            c.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()

            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            val inside = pointAtAlong(route, 300.0)
            c.startGuidance(inside, accuracyMeters = 5.0, measuredAt = t0 - 1.hours, age = 1.hours)
            val started = c.directions.value!!
            assertEquals(inside, started.position)
            assertEquals(300.0, started.progress!!.along, 1.0)
            assertFalse(started.positionEstimated)

            // Ticking without a fresh fix must not start estimation from the hour-old start position.
            tickSeconds(c, 8)
            val waited = c.directions.value!!
            assertFalse(waited.positionEstimated)
            assertFalse(waited.tunnelEstimated)
            assertEquals(300.0, waited.progress!!.along, 1.0)

            // Once a fresh fix arrives, guide() accepts it and subsequent signal loss enters tunnel estimation.
            val fresh = pointAtAlong(route, 500.0)
            assertTrue(c.guide(fresh, accuracyMeters = 5.0, measuredAt = t0, age = Duration.ZERO))
            tickSeconds(c, 5)
            val estimated = c.directions.value!!
            assertTrue(estimated.tunnelEstimated)
            assertEquals(500.0 + 5 * 20.0, estimated.progress!!.along, 1.0)
        }
}
