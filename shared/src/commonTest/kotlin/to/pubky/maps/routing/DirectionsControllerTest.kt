package to.pubky.maps.routing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.search.VehicleSize
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class DirectionsControllerTest {
    private val here = GeoPoint(47.3779, 8.5403)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val route = Route(listOf(here, kunsthaus), seconds = 290.0, meters = 1401.0)

    private class FakeRouting(
        var answer: (TravelMode) -> RouteAnswer,
    ) : Routing,
        OptimizedRouting {
        var optimizeAnswer: ((List<GeoPoint>, TravelMode) -> OptimizedRouteAnswer)? = null
        val asked = ArrayList<Triple<GeoPoint, GeoPoint, TravelMode>>()
        val askedPoints = ArrayList<Pair<List<GeoPoint>, TravelMode>>()
        val askedOptimize = ArrayList<Pair<List<GeoPoint>, TravelMode>>()
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun route(
            points: List<GeoPoint>,
            mode: TravelMode,
        ): RouteAnswer {
            askedPoints += points to mode
            asked += Triple(points.first(), points.last(), mode)
            gate?.await()
            return answer(mode)
        }

        override suspend fun optimizeRoute(
            points: List<GeoPoint>,
            mode: TravelMode,
        ): OptimizedRouteAnswer {
            askedOptimize += points to mode
            gate?.await()
            return optimizeAnswer?.invoke(points, mode) ?: OptimizedRouteAnswer.Unreachable
        }
    }

    private fun TestScope.controller(
        routing: Routing,
        health: ServiceHealth? = null,
    ) = DirectionsController(
        routing,
        this,
        health,
        timeSource = testScheduler.timeSource,
        camerasOnRoute = { _, _ -> null },
    )

    private class FakeMatrixRouting(
        private val found: Route,
    ) : Routing,
        MatrixRouting {
        val origins = ArrayList<GeoPoint>()
        val targets = ArrayList<GeoPoint>()
        val askedCandidates = ArrayList<List<GeoPoint>>()

        override suspend fun route(
            points: List<GeoPoint>,
            mode: TravelMode,
        ): RouteAnswer = RouteAnswer.Found(found, "https://v.test")

        override suspend fun detourSeconds(
            origin: GeoPoint,
            nextTarget: GeoPoint,
            candidates: List<GeoPoint>,
            mode: TravelMode,
        ): List<Double?> {
            origins += origin
            targets += nextTarget
            askedCandidates += candidates
            return candidates.map { 60.0 }
        }
    }

    @Test
    fun aLongTripsDetoursAreMeasuredToTheRouteAheadNotToItsFarDestination() =
        runTest {
            // Kriens to Milan, 140 km north to south: the server's matrix measures no path that long.
            val milan = GeoPoint(here.lat - 1.26, here.lon)
            val line = (0..28).map { GeoPoint(here.lat - it * 0.045, here.lon) }
            val routing = FakeMatrixRouting(Route(line, seconds = 5_400.0, meters = 140_000.0))
            val c = controller(routing)
            c.start("osm:node/1", milan, here)
            advanceUntilIdle()
            c.startGuidance(here)
            val station = GeoPoint(here.lat - 0.09, here.lon + 0.01)
            assertEquals(listOf<Double?>(60.0), c.detourSeconds(listOf(station)))
            val target = routing.targets.single()
            val along = projectOnLine(line, target).alongMeters
            val stationAlong = projectOnLine(line, station).alongMeters
            assertEquals(stationAlong + DETOUR_REJOIN_METERS, along, 5.0)
            assertTrue(projectOnLine(line, target).offMeters < 1.0)
        }

    @Test
    fun aShortTripsDetoursAreStillMeasuredToItsDestination() =
        runTest {
            val routing = FakeMatrixRouting(route)
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.startGuidance(here)
            c.detourSeconds(listOf(GeoPoint(47.374, 8.544)))
            assertEquals(listOf(kunsthaus), routing.targets)
        }

    @Test
    fun detoursWithMismatchedRouteLegsOrLegEndAtZeroKeepTheNextWaypoint() =
        runTest {
            val milan = GeoPoint(here.lat - 1.26, here.lon)
            val line = (0..28).map { GeoPoint(here.lat - it * 0.045, here.lon) }
            val stopAt10Km = RouteStop("osm:node/10", line[2], "Stop 10 km")
            val stationAt5Km = line[1]

            // 1 stop but only 1 leg in the route: legs do not match stops, so detours target the stop directly.
            val singleLegRouting =
                FakeMatrixRouting(
                    Route(
                        line,
                        seconds = 5_400.0,
                        meters = 140_000.0,
                        legs = listOf(RouteLeg(5_400.0, 140_000.0, endPointIndex = line.lastIndex)),
                    ),
                )
            val singleLegController = controller(singleLegRouting)
            singleLegController.start("osm:node/1", milan, here)
            advanceUntilIdle()
            singleLegController.addStop(stopAt10Km)
            advanceUntilIdle()
            singleLegController.startGuidance(here)
            singleLegController.detourSeconds(listOf(stationAt5Km))
            assertEquals(listOf(stopAt10Km.point), singleLegRouting.targets)

            // 1 stop with 0 legs in the route: legs do not match stops, so detours target the stop directly.
            val emptyLegsRouting = FakeMatrixRouting(Route(line, seconds = 5_400.0, meters = 140_000.0))
            val emptyLegsController = controller(emptyLegsRouting)
            emptyLegsController.start("osm:node/1", milan, here)
            advanceUntilIdle()
            emptyLegsController.addStop(stopAt10Km)
            advanceUntilIdle()
            emptyLegsController.startGuidance(here)
            emptyLegsController.detourSeconds(listOf(stationAt5Km))
            assertEquals(listOf(stopAt10Km.point), emptyLegsRouting.targets)

            // 0 stops but 2 legs in the route: legs do not match stops, so detours target the destination directly.
            val twoLegRouting =
                FakeMatrixRouting(
                    Route(
                        line,
                        seconds = 5_400.0,
                        meters = 140_000.0,
                        legs =
                            listOf(
                                RouteLeg(2_700.0, 70_000.0, endPointIndex = 14),
                                RouteLeg(2_700.0, 70_000.0, endPointIndex = line.lastIndex),
                            ),
                    ),
                )
            val twoLegController = controller(twoLegRouting)
            twoLegController.start("osm:node/1", milan, here)
            advanceUntilIdle()
            twoLegController.startGuidance(here)
            twoLegController.detourSeconds(listOf(stationAt5Km))
            assertEquals(listOf(milan), twoLegRouting.targets)

            // Matching 2 legs where leg 0 ends at point 0: detours target stop 0 directly instead of skipping to leg 1.
            // Keep stop 0 > 50 m from `here` so guidance does not mark it reached at startGuidance(here).
            val stopAtStart = RouteStop("osm:node/11", GeoPoint(here.lat, here.lon + 0.003), "Stop at start")
            val zeroLegEndRouting =
                FakeMatrixRouting(
                    Route(
                        line,
                        seconds = 5_400.0,
                        meters = 140_000.0,
                        legs = listOf(RouteLeg(0.0, 0.0, endPointIndex = 0), RouteLeg(5_400.0, 140_000.0, endPointIndex = line.lastIndex)),
                    ),
                )
            val zeroLegEndController = controller(zeroLegEndRouting)
            zeroLegEndController.start("osm:node/1", milan, here)
            advanceUntilIdle()
            zeroLegEndController.addStop(stopAtStart)
            advanceUntilIdle()
            zeroLegEndController.startGuidance(here)
            assertEquals(0, zeroLegEndController.directions.value?.reachedStops)
            zeroLegEndController.detourSeconds(listOf(stationAt5Km))
            assertEquals(listOf(stopAtStart.point), zeroLegEndRouting.targets)
        }

    @Test
    fun aKnownPositionAsksForTheRouteByCarAtOnce() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "https://v.test") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            assertEquals(RouteStatus.Finding, c.directions.value?.status)
            advanceUntilIdle()
            assertEquals(RouteStatus.Found(route, "https://v.test", listOf(here, kunsthaus)), c.directions.value?.status)
            assertEquals(listOf(Triple(here, kunsthaus, TravelMode.Car)), routing.asked)
        }

    @Test
    fun withoutAPositionTheDirectionsWaitForIt() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "https://v.test") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, null)
            assertEquals(RouteStatus.Locating, c.directions.value?.status)
            c.located(here)
            advanceUntilIdle()
            assertTrue(c.directions.value?.status is RouteStatus.Found)
            // A later fix does not ask again: directions start where the user was.
            c.located(GeoPoint(47.0, 8.0))
            advanceUntilIdle()
            assertEquals(1, routing.asked.size)
        }

    @Test
    fun aMissingPositionSaysSoAndOnlyWhileWaiting() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Found(route, "s") })
            c.start("osm:node/1", kunsthaus, null)
            c.locationMissing(NoLocationReason.AccessOff)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.AccessOff), c.directions.value?.status)
            c.start("osm:node/1", kunsthaus, here)
            c.locationMissing(NoLocationReason.NoFix)
            assertEquals(RouteStatus.Finding, c.directions.value?.status)
        }

    @Test
    fun thePhonesLocationOffIsToldApartAndItsFirstFixStillStartsTheRoute() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, null)
            c.locationMissing(NoLocationReason.LocationOff)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.LocationOff), c.directions.value?.status)
            // Location turned on in the phone's settings: its first fix starts the route.
            c.located(here)
            advanceUntilIdle()
            assertEquals(1, routing.asked.size)
            assertTrue(c.directions.value?.status is RouteStatus.Found)
        }

    @Test
    fun aPositionThatDoesNotComeIsMissingForTheReasonAskedWhenTheWaitEnds() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Found(route, "s") })
            var reason = NoLocationReason.NoFix
            c.start("osm:node/1", kunsthaus, null, whyMissing = { reason })
            // The permission dialog refused meanwhile, with no change the app was told of.
            advanceTimeBy(10_000)
            reason = NoLocationReason.AccessNotAllowed
            advanceTimeBy(21_000)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.AccessNotAllowed), c.directions.value?.status)
        }

    @Test
    fun aPositionThatDoesNotComeIsMissingAndOneThatComesLaterStillStartsTheRoute() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            // A permission dialog dismissed without an answer, or no fix indoors.
            c.start("osm:node/1", kunsthaus, null)
            advanceTimeBy(29_000)
            assertEquals(RouteStatus.Locating, c.directions.value?.status)
            advanceTimeBy(2_000)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.NoFix), c.directions.value?.status)
            // Location access turned on in Settings: its first fix starts the route.
            c.located(here)
            advanceUntilIdle()
            assertTrue(c.directions.value?.status is RouteStatus.Found)
            assertEquals(1, routing.asked.size)
        }

    @Test
    fun aPositionInTimeEndsTheWaitAndAClosedWaitTimesNothingOut() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Found(route, "s") })
            c.start("osm:node/1", kunsthaus, null)
            c.selectMode(TravelMode.Bike)
            c.located(here)
            advanceUntilIdle()
            assertTrue(c.directions.value?.status is RouteStatus.Found)
            c.close()
            c.start("osm:node/2", kunsthaus, null)
            c.close()
            advanceUntilIdle()
            assertNull(c.directions.value)
        }

    @Test
    fun anotherModeAsksAgainAndIsKeptForTheNextPlace() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.selectMode(TravelMode.Walk)
            advanceUntilIdle()
            assertEquals(TravelMode.Walk, c.directions.value?.mode)
            c.close()
            c.start("osm:node/2", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(listOf(TravelMode.Car, TravelMode.Walk, TravelMode.Walk), routing.asked.map { it.third })
        }

    private fun DirectionsController.toFit() = directions.value?.routeToFit?.route

    @Test
    fun theMapFitsEachFoundRouteOnceAndANewRequestAgain() =
        runTest {
            val routing = FakeRouting { mode -> RouteAnswer.Found(route.copy(seconds = mode.ordinal.toDouble()), "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            assertNull(c.directions.value?.routeToFit, "nothing found yet")
            advanceUntilIdle()
            val car = assertNotNull(c.directions.value?.routeToFit).route
            c.routeFitted(car)
            // Back from Settings the same route is not fitted again over the user's pan.
            assertNull(c.directions.value?.routeToFit)
            assertEquals(RouteStatus.Found(car, "s", listOf(here, kunsthaus)), c.directions.value?.status)

            // Another mode's route is fitted once more; a fit reported late for the car's route does not count for it.
            c.selectMode(TravelMode.Walk)
            assertNull(c.directions.value?.routeToFit, "the walk is still being asked")
            advanceUntilIdle()
            c.routeFitted(car)
            val walk = assertNotNull(c.directions.value?.routeToFit).route
            assertEquals(TravelMode.Walk.ordinal.toDouble(), walk.seconds)
            c.routeFitted(walk)
            assertNull(c.directions.value?.routeToFit)

            // Asking again (Retry) and the next place's directions are new routes too.
            c.retry()
            advanceUntilIdle()
            assertEquals(walk, c.toFit())
            c.close()
            c.start("osm:node/2", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(walk, c.toFit())
        }

    @Test
    fun aHeightOnlyChangeInMyVehicleIsAVehicleSizeChangeForTheResultsAlongTheRoute() =
        runTest {
            val c = DirectionsController(FakeRouting { RouteAnswer.Found(route, "s") }, TestScope(StandardTestDispatcher(testScheduler)))
            assertNull(c.vehicleSize.value)
            c.onVehicleChanged(VehicleProfile(lengthMeters = 7.0))
            assertEquals(VehicleSize(7.0, null), c.vehicleSize.value)
            c.onVehicleChanged(VehicleProfile(lengthMeters = 7.0, heightMeters = 3.2))
            assertEquals(VehicleSize(7.0, 3.2), c.vehicleSize.value)
        }

    @Test
    fun aNewerRequestReplacesOneStillRunning() =
        runTest {
            val routing = FakeRouting { mode -> RouteAnswer.Found(route.copy(seconds = mode.ordinal.toDouble()), "s") }
            routing.gate = CompletableDeferred()
            val c = DirectionsController(routing, TestScope(StandardTestDispatcher(testScheduler)))
            c.start("osm:node/1", kunsthaus, here)
            runCurrent()
            c.selectMode(TravelMode.Bike)
            runCurrent()
            routing.gate!!.complete(Unit)
            advanceUntilIdle()
            val directions = c.directions.value!!
            assertEquals(TravelMode.Bike, directions.mode)
            assertEquals(TravelMode.Bike.ordinal.toDouble(), (directions.status as RouteStatus.Found).route.seconds)
        }

    @Test
    fun closingEndsTheRequest() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            routing.gate = CompletableDeferred()
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            runCurrent()
            c.close()
            routing.gate!!.complete(Unit)
            advanceUntilIdle()
            assertNull(c.directions.value)
        }

    @Test
    fun noServerAnsweringNamesRoutingUntilOneAnswersAndRetryAsksAgain() =
        runTest {
            val health = ServiceHealth()
            val routing = FakeRouting { RouteAnswer.Unreachable }
            val c = controller(routing, health)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(RouteStatus.Unreachable, c.directions.value?.status)
            assertEquals(setOf(ServicePart.Routing), health.missing.value)
            routing.answer = { RouteAnswer.NoRoute(NoRouteReason.NotConnected) }
            c.retry()
            advanceUntilIdle()
            assertEquals(RouteStatus.NoRoute(NoRouteReason.NotConnected), c.directions.value?.status)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun closingDirectionsAndResettingOrEndingGuidanceClearRoutingOutage() =
        runTest {
            val health = ServiceHealth()
            val routing = FakeRouting { RouteAnswer.Unreachable }
            val c = controller(routing, health)

            // Closing directions clears Routing outage.
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(setOf(ServicePart.Routing), health.missing.value)
            c.close()
            assertNull(c.directions.value)
            assertEquals(emptySet(), health.missing.value)

            // Opening directions without a position clears any prior Routing outage.
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(setOf(ServicePart.Routing), health.missing.value)
            c.start("osm:node/2", kunsthaus, position = null)
            assertEquals(emptySet(), health.missing.value)
            c.close()

            // ServiceHealth.tryAgain() retries an unreachable route and clears Routing once answered.
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(setOf(ServicePart.Routing), health.missing.value)
            routing.answer = { RouteAnswer.Found(route, "https://v.test") }
            health.tryAgain()
            advanceUntilIdle()
            assertIs<RouteStatus.Found>(c.directions.value?.status)
            assertEquals(emptySet(), health.missing.value)

            // Ending guidance after a failed reroute clears Routing outage.
            c.startGuidance(here)
            routing.answer = { RouteAnswer.Unreachable }
            c.routeAgainFrom(off)
            advanceUntilIdle()
            assertEquals(RouteStatus.Unreachable, c.directions.value?.noNewRoute)
            assertTrue(ServicePart.Routing in health.missing.value)
            c.endGuidance()
            assertEquals(emptySet(), health.missing.value)

            // Returning back onto the route clears a failed reroute's Routing outage.
            c.startGuidance(here)
            c.routeAgainFrom(off)
            advanceUntilIdle()
            assertTrue(ServicePart.Routing in health.missing.value)
            c.guide(here)
            assertEquals(emptySet(), health.missing.value)

            // And when a second reroute is suspended mid-flight on the same controller, returning on-route cancels it and clears Routing.
            val health2 = ServiceHealth()
            var blockSecond = false
            val gate2 = CompletableDeferred<Unit>()
            var nextAnswer2: RouteAnswer = RouteAnswer.Found(route, "s")
            val gatedRouting =
                object : Routing {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        if (blockSecond) gate2.await()
                        return nextAnswer2
                    }
                }
            val c2 = controller(gatedRouting, health2)
            c2.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c2.startGuidance(here)
            nextAnswer2 = RouteAnswer.Unreachable
            c2.routeAgainFrom(off)
            advanceUntilIdle()
            assertTrue(ServicePart.Routing in health2.missing.value)
            blockSecond = true
            c2.routeAgainFrom(off)
            runCurrent()
            c2.guide(here)
            assertEquals(emptySet(), health2.missing.value)
            gate2.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptySet(), health2.missing.value)

            // A stale Unreachable response arriving after close() does not re-mark Routing unhealthy.
            blockSecond = true
            val gate3 = CompletableDeferred<Unit>()
            val c3 =
                controller(
                    object : Routing {
                        override suspend fun route(
                            points: List<GeoPoint>,
                            mode: TravelMode,
                        ): RouteAnswer {
                            gate3.await()
                            return RouteAnswer.Unreachable
                        }
                    },
                    health2,
                )
            c3.start("osm:node/1", kunsthaus, here)
            runCurrent()
            c3.close()
            gate3.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptySet(), health2.missing.value)

            // ServiceHealth.tryAgain() retries a failed reroute and clears Routing once answered.
            nextAnswer2 = RouteAnswer.Found(route, "s")
            blockSecond = false
            c2.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c2.startGuidance(here)
            nextAnswer2 = RouteAnswer.Unreachable
            c2.routeAgainFrom(off)
            advanceUntilIdle()
            assertEquals(setOf(ServicePart.Routing), health2.missing.value)
            nextAnswer2 = RouteAnswer.Found(route, "s")
            health2.tryAgain()
            advanceUntilIdle()
            assertNull(c2.directions.value?.noNewRoute)
            assertEquals(emptySet(), health2.missing.value)

            // A guided stop-edit Unreachable failure shows stopNotice without stranding ServicePart.Routing.
            nextAnswer2 = RouteAnswer.Unreachable
            c2.addNextStop(RouteStop("osm:node/99", GeoPoint(47.373, 8.544), "Cafe"))
            advanceUntilIdle()
            assertNotNull(c2.directions.value?.stopNotice)
            assertEquals(emptySet(), health2.missing.value)
        }

    @Test
    fun theSheetListsTheFoundRoutesSteps() =
        runTest {
            val steps = listOf(RouteStep("Drive north.", Turn.Depart, 35.0, here), RouteStep("You have arrived.", Turn.Arrive, 0.0, here))
            val routing = FakeRouting { RouteAnswer.Found(route.copy(steps = steps), "s") }
            routing.gate = CompletableDeferred()
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            runCurrent()
            // No route yet.
            assertEquals(emptyList(), c.directions.value?.steps)
            routing.gate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(steps, c.directions.value?.steps)
            // Another mode's route lists its own.
            c.selectMode(TravelMode.Walk)
            assertEquals(emptyList(), c.directions.value?.steps)
            advanceUntilIdle()
            assertEquals(steps, c.directions.value?.steps)
        }

    @Test
    fun guidanceKeepsTheTimeTheUserFirstArrivedUntilItEnds() =
        runTest {
            var time = Instant.parse("2026-11-25T12:04:30Z")
            val clock =
                object : Clock {
                    override fun now() = time
                }
            val c = DirectionsController(FakeRouting { RouteAnswer.Found(route, "s") }, this, clock = clock)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.startGuidance(here)
            assertNull(c.directions.value?.arrivedAt)
            val first = time
            c.guide(kunsthaus)
            assertTrue(
                c.directions.value!!
                    .progress!!
                    .arrived,
            )
            assertEquals(first, c.directions.value?.arrivedAt)
            // A fix back past 25 m and the end again later: the first arrival stays.
            time = Instant.parse("2026-11-25T12:09:00Z")
            c.guide(GeoPoint(47.3712, 8.5475))
            assertEquals(
                false,
                c.directions.value!!
                    .progress!!
                    .arrived,
            )
            assertEquals(first, c.directions.value?.arrivedAt)
            c.guide(kunsthaus)
            assertEquals(first, c.directions.value?.arrivedAt)
            // Guidance ended and started again: a new arrival.
            c.endGuidance()
            assertNull(c.directions.value?.arrivedAt)
            c.startGuidance(here)
            assertNull(c.directions.value?.arrivedAt)
            c.guide(kunsthaus)
            assertEquals(time, c.directions.value?.arrivedAt)
        }

    private val steps =
        listOf(
            RouteStep("Drive north.", Turn.Depart, 35.0, here),
            RouteStep("Turn right onto Museumstrasse.", Turn.Right, 52.0, GeoPoint(47.3785, 8.5410)),
            RouteStep("You have arrived.", Turn.Arrive, 0.0, kunsthaus),
        )

    /** Directions with a route found by car, its steps listed. */
    private fun TestScope.stepsOpen(routing: FakeRouting = FakeRouting { RouteAnswer.Found(route.copy(steps = steps), "s") }) =
        controller(routing).also {
            it.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
        }

    @Test
    fun aTappedStepIsMarkedAndTheMapMovesToItOncePerTap() =
        runTest {
            val c = stepsOpen()
            assertNull(c.directions.value?.markedStep)
            assertNull(c.directions.value?.stepTapToMoveTo)
            c.showStep(1)
            val tapped = c.directions.value!!
            assertEquals(steps[1], tapped.markedStep)
            val tap = assertNotNull(tapped.stepTapToMoveTo)
            c.mapMovedToStep(tap)
            // Back from Settings the map stays where the user moved it since.
            assertEquals(steps[1], c.directions.value?.markedStep)
            assertNull(c.directions.value?.stepTapToMoveTo)
            // The same step tapped again moves the map again.
            c.showStep(1)
            val again = assertNotNull(c.directions.value?.stepTapToMoveTo)
            assertTrue(again > tap)
            // A move for an older tap does not count for this one.
            c.mapMovedToStep(tap)
            assertEquals(again, c.directions.value?.stepTapToMoveTo)
        }

    @Test
    fun anotherRouteHasNoTappedStep() =
        runTest {
            val c = stepsOpen()
            c.showStep(1)
            c.selectMode(TravelMode.Walk)
            assertNull(c.directions.value?.markedStep)
            advanceUntilIdle()
            val walk = c.directions.value!!
            assertEquals(steps, walk.steps)
            assertNull(walk.markedStep)
            assertNull(walk.stepTapToMoveTo)
        }

    @Test
    fun aStepTapOutsideTheListDoesNothing() =
        runTest {
            val c = stepsOpen()
            c.showStep(3)
            c.showStep(-1)
            assertNull(c.directions.value?.markedStep)
            assertNull(c.directions.value?.stepTapToMoveTo)
        }

    @Test
    fun aStepTapWithoutARouteDoesNothing() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Unreachable })
            c.showStep(0)
            assertNull(c.directions.value)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.showStep(0)
            assertNull(c.directions.value?.markedStep)
            assertNull(c.directions.value?.stepTapToMoveTo)
        }

    @Test
    fun aStepTappedBeforeTheRouteIsFittedKeepsTheMapAtTheStep() =
        runTest {
            val c = stepsOpen()
            // Found with the sheet at its top: the route waits for room to be fitted.
            assertNotNull(c.directions.value?.routeToFit)
            c.showStep(1)
            assertNull(c.directions.value?.routeToFit)
            assertNotNull(c.directions.value?.stepTapToMoveTo)
        }

    @Test
    fun aSwapAsksForTheRouteFromThePlaceBackToTheUserAndASecondOneTurnsItAroundAgain() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.routeFitted(route)
            c.swap()
            assertEquals(RouteStatus.Finding, c.directions.value?.status)
            advanceUntilIdle()
            val back = c.directions.value!!
            assertTrue(back.reversed)
            assertTrue(back.status is RouteStatus.Found)
            // The route back is fitted as a new route.
            assertNotNull(back.routeToFit)
            c.swap()
            advanceUntilIdle()
            assertEquals(false, c.directions.value?.reversed)
            assertEquals(
                listOf(
                    Triple(here, kunsthaus, TravelMode.Car),
                    Triple(kunsthaus, here, TravelMode.Car),
                    Triple(here, kunsthaus, TravelMode.Car),
                ),
                routing.asked,
            )
        }

    @Test
    fun aSwapWhileThePositionIsAwaitedIsKeptForItsRoute() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, null)
            c.swap()
            assertEquals(RouteStatus.Locating, c.directions.value?.status)
            assertTrue(routing.asked.isEmpty())
            c.located(here)
            advanceUntilIdle()
            assertEquals(listOf(Triple(kunsthaus, here, TravelMode.Car)), routing.asked)
            assertTrue(c.directions.value!!.reversed)
        }

    @Test
    fun aSwapReplacesTheRequestStillRunning() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            routing.gate = CompletableDeferred()
            val c = DirectionsController(routing, TestScope(StandardTestDispatcher(testScheduler)))
            c.start("osm:node/1", kunsthaus, here)
            runCurrent()
            c.swap()
            runCurrent()
            routing.gate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(Triple(here, kunsthaus, TravelMode.Car), Triple(kunsthaus, here, TravelMode.Car)), routing.asked)
            val directions = c.directions.value!!
            assertTrue(directions.reversed)
            assertTrue(directions.status is RouteStatus.Found)
        }

    @Test
    fun theSwappedRouteKeepsItsModeButNotTheTappedStep() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route.copy(steps = steps), "s") }
            val c = stepsOpen(routing)
            c.selectMode(TravelMode.Walk)
            advanceUntilIdle()
            c.showStep(1)
            c.swap()
            assertNull(c.directions.value?.markedStep)
            advanceUntilIdle()
            val back = c.directions.value!!
            assertEquals(TravelMode.Walk, back.mode)
            assertEquals(steps, back.steps)
            assertEquals(Triple(kunsthaus, here, TravelMode.Walk), routing.asked.last())
        }

    @Test
    fun tryAgainKeepsTheWayRoundAndDirectionsOrTheNextPlaceStartFromTheUser() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, null)
            c.locationMissing(NoLocationReason.NoFix)
            c.swap()
            // Try again for the missing position starts the same directions anew, the same way round.
            c.start("osm:node/1", kunsthaus, here, reversed = c.directions.value!!.reversed)
            advanceUntilIdle()
            assertTrue(c.directions.value!!.reversed)
            assertEquals(Triple(kunsthaus, here, TravelMode.Car), routing.asked.last())
            // The page's Directions again: to the place.
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(false, c.directions.value?.reversed)
            assertEquals(Triple(here, kunsthaus, TravelMode.Car), routing.asked.last())
            c.swap()
            c.close()
            c.start("osm:node/2", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(false, c.directions.value?.reversed)
            assertEquals(Triple(here, kunsthaus, TravelMode.Car), routing.asked.last())
            // Without directions a swap does nothing.
            c.close()
            c.swap()
            assertNull(c.directions.value)
        }

    @Test
    fun eachStartIsAnotherOpeningAndItsOtherModesAndWayRoundAreTheSame() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Found(route, "s") })
            c.start("osm:node/1", kunsthaus, null)
            val first = c.directions.value!!.opening
            c.swap()
            c.selectMode(TravelMode.Bike)
            c.located(here)
            advanceUntilIdle()
            assertEquals(first, c.directions.value!!.opening)
            c.close()
            c.start("osm:node/1", kunsthaus, null)
            assertTrue(c.directions.value!!.opening != first)
        }

    @Test
    fun theMapShowsBothEndsOfARouteThatDidNotComeOncePerRequest() =
        runTest {
            // A hotel in Bern chosen as the start, a museum in Zürich: too far on foot, and offline no server.
            val bern = RouteStart("osm:node/7", GeoPoint(46.9480, 7.4474), "Hotel Bern")
            val routing =
                FakeRouting { mode ->
                    if (mode ==
                        TravelMode.Walk
                    ) {
                        RouteAnswer.NoRoute(NoRouteReason.TooFar)
                    } else {
                        RouteAnswer.Unreachable
                    }
                }
            val c = controller(routing)
            c.chooseStart(bern)
            c.start("osm:node/1", kunsthaus, null)
            assertNull(c.directions.value?.endsToFit, "nothing answered yet")
            advanceUntilIdle()
            assertEquals(bern.point to kunsthaus, c.directions.value?.endsToFit)
            c.endsFitted()
            // Back from Settings the map stays where the user panned it.
            assertNull(c.directions.value?.endsToFit)

            // Asking again (Try again), another mode, the other way: each failure brings both ends into view again.
            // Each is another request, which the map keys its move on: the same ends, maybe failing within the tap.
            val first = c.directions.value!!.request
            c.retry()
            assertNull(c.directions.value?.endsToFit, "asked again, not answered yet")
            advanceUntilIdle()
            assertEquals(bern.point to kunsthaus, c.directions.value?.endsToFit)
            assertTrue(c.directions.value!!.request != first)
            c.endsFitted()
            c.selectMode(TravelMode.Walk)
            advanceUntilIdle()
            assertEquals(RouteStatus.NoRoute(NoRouteReason.TooFar), c.directions.value?.status)
            assertEquals(bern.point to kunsthaus, c.directions.value?.endsToFit)
            c.endsFitted()
            c.swap()
            advanceUntilIdle()
            assertEquals(bern.point to kunsthaus, c.directions.value?.endsToFit)

            // From the user's own position too; a found route is fitted as a route, not by its ends.
            c.clearStart()
            c.close()
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(here to kunsthaus, c.directions.value?.endsToFit)
            routing.answer = { RouteAnswer.Found(route, "s") }
            c.retry()
            advanceUntilIdle()
            assertNull(c.directions.value?.endsToFit)
            c.endsFitted()
            assertEquals(route, c.toFit(), "marking the ends fitted does not count for a found route")
        }

    @Test
    fun noPositionHasNoEndsToShow() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Unreachable })
            c.start("osm:node/1", kunsthaus, null)
            advanceTimeBy(60_000)
            advanceUntilIdle()
            assertTrue(c.directions.value?.status is RouteStatus.NoLocation)
            assertNull(c.directions.value?.endsToFit)
        }

    private val hotel = RouteStart("osm:node/9", GeoPoint(47.3667, 8.5450), "Hotel Adler")

    @Test
    fun aChosenStartServesTheNextPlacesAtOnceWithoutAPosition() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.chooseStart(hotel)
            assertEquals(hotel, c.chosenStart.value)
            c.start("osm:node/1", kunsthaus, null)
            // No waiting for the user's position: the route starts at the hotel.
            assertEquals(RouteStatus.Finding, c.directions.value?.status)
            assertEquals(hotel, c.directions.value?.from)
            advanceUntilIdle()
            assertEquals(listOf(Triple(hotel.point, kunsthaus, TravelMode.Car)), routing.asked)
            // A fix that comes now does not ask again, nor does the position timeout end anything.
            c.located(here)
            advanceTimeBy(60_000)
            advanceUntilIdle()
            assertEquals(1, routing.asked.size)
            assertTrue(c.directions.value?.status is RouteStatus.Found)
            // Another place, a known position: still from the hotel.
            c.close()
            c.start("osm:node/2", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(Triple(hotel.point, kunsthaus, TravelMode.Car), routing.asked.last())
        }

    @Test
    fun aShopBesideTheChosenStartIsAnotherPlaceWhenBothKnowTheirElement() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            val bakery = RouteStart("osm:node/21", GeoPoint(47.37000, 8.54000), "Bakery", OsmId(OsmType.Node, 21))
            c.chooseStart(bakery)
            // The florist next door, about 3 m away: its own element, so the route starts at the bakery.
            val florist = GeoPoint(47.37002, 8.54002)
            assertEquals(bakery, c.startFor("osm:node/22", florist, OsmId(OsmType.Node, 22)))
            c.start("osm:node/22", florist, null, placeOsm = OsmId(OsmType.Node, 22))
            assertEquals(bakery, c.directions.value?.from)
            assertEquals(OsmId(OsmType.Node, 22), c.directions.value?.placeOsm)
            advanceUntilIdle()
            assertEquals(listOf(Triple(bakery.point, florist, TravelMode.Car)), routing.asked)
            // The bakery itself through another link and another point (a way's centre 40 m off): the
            // same element, the same place.
            assertNull(c.startFor("https://www.openstreetmap.org/node/21", GeoPoint(47.37036, 8.54), OsmId(OsmType.Node, 21)))
            // A place with no element known (a dropped pin, a link's text) is still told by its point.
            assertNull(c.startFor("geo:47.37002,8.54002", florist))
            // A dropped pin as the start: the shop on it is told by its point, as the pin knows no element.
            c.chooseStart(RouteStart("geo:47.37,8.54", GeoPoint(47.37000, 8.54000), "Dropped pin"))
            assertNull(c.startFor("osm:node/22", florist, OsmId(OsmType.Node, 22)))
        }

    @Test
    fun theChosenStartsOwnDirectionsStartFromTheUser() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.chooseStart(hotel)
            assertNull(c.startFor(hotel.placeUri, hotel.point))
            assertEquals(hotel, c.startFor("osm:node/1", kunsthaus))
            // The hotel through another link (its card, an OSM URL): the same point, the same place.
            assertNull(c.startFor("https://www.openstreetmap.org/node/9", GeoPoint(47.36672, 8.54503)))
            c.start(hotel.placeUri, hotel.point, null)
            assertEquals(RouteStatus.Locating, c.directions.value?.status)
            assertNull(c.directions.value?.from)
            c.located(here)
            advanceUntilIdle()
            assertEquals(listOf(Triple(here, hotel.point, TravelMode.Car)), routing.asked)
        }

    @Test
    fun aChosenStartIsSwappedRetriedAndAskedByEachMode() =
        runTest {
            var answer: RouteAnswer = RouteAnswer.Unreachable
            val routing = FakeRouting { answer }
            val c = controller(routing)
            c.chooseStart(hotel)
            c.start("osm:node/1", kunsthaus, null)
            advanceUntilIdle()
            assertEquals(RouteStatus.Unreachable, c.directions.value?.status)
            answer = RouteAnswer.Found(route, "s")
            c.retry()
            advanceUntilIdle()
            assertTrue(c.directions.value?.status is RouteStatus.Found)
            c.swap()
            advanceUntilIdle()
            assertEquals(Triple(kunsthaus, hotel.point, TravelMode.Car), routing.asked.last())
            c.selectMode(TravelMode.Walk)
            advanceUntilIdle()
            assertEquals(Triple(kunsthaus, hotel.point, TravelMode.Walk), routing.asked.last())
            assertEquals(4, routing.asked.size)
        }

    @Test
    fun aClearedStartLeavesTheNextDirectionsToTheUsersPosition() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.chooseStart(hotel)
            c.start("osm:node/1", kunsthaus, null)
            advanceUntilIdle()
            c.clearStart()
            assertNull(c.chosenStart.value)
            // The open directions stay as they are until the caller starts them again.
            assertEquals(hotel, c.directions.value?.from)
            c.start("osm:node/1", kunsthaus, null)
            assertEquals(RouteStatus.Locating, c.directions.value?.status)
            assertNull(c.directions.value?.from)
            c.located(here)
            advanceUntilIdle()
            assertEquals(Triple(here, kunsthaus, TravelMode.Car), routing.asked.last())
        }

    @Test
    fun aStartPickedInTheRouteCardRoutesTheOpenDirectionsFromItAndServesTheNextPlaces() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            // No position: the directions wait for it, then say it is missing.
            c.start("osm:node/1", kunsthaus, null)
            advanceTimeBy(31_000)
            assertTrue(c.directions.value?.status is RouteStatus.NoLocation)
            c.selectMode(TravelMode.Walk)
            c.swap()
            c.routeFrom(hotel)
            // At once, by the mode and the way round the card had, without the position.
            assertEquals(RouteStatus.Finding, c.directions.value?.status)
            assertEquals(hotel, c.directions.value?.from)
            advanceUntilIdle()
            assertEquals(listOf(Triple(kunsthaus, hotel.point, TravelMode.Walk)), routing.asked)
            assertTrue(c.directions.value?.status is RouteStatus.Found)
            assertEquals(true, c.directions.value?.reversed)
            // A fix that comes now asks nothing more.
            c.located(here)
            advanceUntilIdle()
            assertEquals(1, routing.asked.size)
            // The start of the places opened next too, as Start here makes it.
            assertEquals(hotel, c.chosenStart.value)
            c.close()
            c.start("osm:node/2", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(Triple(hotel.point, kunsthaus, TravelMode.Walk), routing.asked.last())
        }

    @Test
    fun thePlaceItselfPickedAsTheStartChangesNothing() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            val before = c.directions.value
            // The Kunsthaus again through another link, at its point.
            c.routeFrom(RouteStart("https://www.openstreetmap.org/node/1", kunsthaus, "Kunsthaus"))
            advanceUntilIdle()
            assertEquals(before, c.directions.value)
            assertNull(c.chosenStart.value)
            assertEquals(1, routing.asked.size)
        }

    @Test
    fun fromYourLocationClearsTheStartTheDirectionsCameFromButNotOneChosenSince() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Found(route, "s") })
            c.chooseStart(hotel)
            c.start("osm:node/1", kunsthaus, null)
            c.leaveStart()
            assertNull(c.chosenStart.value)
            // From the hotel to the Kunsthaus, then Start here on the Kunsthaus: the card still says the
            // hotel; leaving it keeps the Kunsthaus as the start.
            c.chooseStart(hotel)
            c.start("osm:node/1", kunsthaus, null)
            val museum = RouteStart("osm:node/1", kunsthaus, "Kunsthaus")
            c.chooseStart(museum)
            c.leaveStart()
            assertEquals(museum, c.chosenStart.value)
            // Without directions from a start nothing is cleared.
            c.close()
            c.leaveStart()
            assertEquals(museum, c.chosenStart.value)
        }

    @Test
    fun aStartChosenBeforeItsCardCameTakesTheCardsName() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Found(route, "s") })
            c.chooseStart(hotel.copy(name = "47.3667, 8.545"))
            c.renameStart("osm:node/2", "Kunsthaus")
            assertEquals("47.3667, 8.545", c.chosenStart.value?.name)
            c.renameStart(hotel.placeUri, "Hotel Adler")
            assertEquals(hotel, c.chosenStart.value)
        }

    @Test
    fun onlyARouteFromTheUsersPositionToThePlaceCanGuideThem() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Found(route, "s") })
            c.start("osm:node/1", kunsthaus, here)
            assertEquals(false, c.directions.value?.canGuide)
            advanceUntilIdle()
            assertEquals(true, c.directions.value?.canGuide)
            c.swap()
            advanceUntilIdle()
            // Back from the place to the user: nothing to guide them along.
            assertEquals(false, c.directions.value?.canGuide)
            c.startGuidance(here)
            assertEquals(false, c.directions.value?.guiding)
            c.swap()
            c.chooseStart(hotel)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(false, c.directions.value?.canGuide)
        }

    @Test
    fun startedGuidanceTracksTheUserAlongTheRouteAndTakesTheTappedStepOffTheMap() =
        runTest {
            val c = controller(FakeRouting { RouteAnswer.Found(route.copy(steps = steps), "s") })
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.showStep(0)
            assertNotNull(c.directions.value?.markedStep)
            c.startGuidance(here)
            val started = assertNotNull(c.directions.value)
            assertTrue(started.guiding)
            assertNull(started.markedStep)
            assertEquals(0, started.progress?.segment)
            // Half way: half the route left.
            val half = GeoPoint((here.lat + kunsthaus.lat) / 2, (here.lon + kunsthaus.lon) / 2)
            c.guide(half)
            val now = assertNotNull(c.directions.value?.progress)
            assertEquals(metersBetween(half, kunsthaus), now.metersLeft, 1.0)
            assertEquals(145.0, now.secondsLeft, 1.0)
            assertEquals(half, c.directions.value?.position)
            c.endGuidance()
            assertEquals(false, c.directions.value?.guiding)
            assertNull(c.directions.value?.progress)
            assertTrue(c.directions.value?.status is RouteStatus.Found)
        }

    @Test
    fun aNewRouteFromWhereTheUserIsKeepsGuidingThemAndIsNotFitted() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.startGuidance(here)
            val off = GeoPoint(47.3800, 8.5300)
            c.guide(off)
            assertEquals(
                true,
                c.directions.value
                    ?.progress
                    ?.offRoute,
            )
            val again = Route(listOf(off, kunsthaus), seconds = 400.0, meters = 1900.0)
            routing.answer = { RouteAnswer.Found(again, "s") }
            c.routeAgainFrom(off)
            // The route the user is on stays on the map, and where they are on it, until the new one comes.
            val asking = assertNotNull(c.directions.value)
            assertEquals(RouteStatus.Found(route, "s", listOf(here, kunsthaus)), asking.status)
            assertTrue(asking.rerouting)
            assertEquals(true, asking.progress?.offRoute)
            advanceUntilIdle()
            assertEquals(Triple(off, kunsthaus, TravelMode.Car), routing.asked.last())
            val d = assertNotNull(c.directions.value)
            assertTrue(d.guiding)
            assertEquals(RouteStatus.Found(again, "s", listOf(off, kunsthaus)), d.status)
            assertEquals(false, d.rerouting)
            assertEquals(false, d.progress?.offRoute)
            assertEquals(400.0, d.progress?.secondsLeft ?: 0.0, 1.0)
            // The map follows the user: the new route is not fitted over that.
            assertNull(d.routeToFit)
            // Not while not guiding.
            c.endGuidance()
            c.routeAgainFrom(here)
            assertEquals(2, routing.asked.size)
        }

    @Test
    fun aNewRouteStillAskedForWhenGuidanceEndsIsFittedOnceFound() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.startGuidance(here)
            val gate = CompletableDeferred<Unit>()
            routing.gate = gate
            c.routeAgainFrom(GeoPoint(47.3800, 8.5300))
            runCurrent()
            c.endGuidance()
            // The card waits for the new route, not one from where the user was.
            assertEquals(RouteStatus.Finding, c.directions.value?.status)
            assertEquals(false, c.directions.value?.rerouting)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(false, c.directions.value?.guiding)
            assertNotNull(c.directions.value?.routeToFit)
        }

    /** Guidance on [route] from [here], with one position off it already (no new route asked yet). */
    private fun TestScope.guidedOffOnce(routing: FakeRouting): DirectionsController {
        val c = controller(routing)
        c.start("osm:node/1", kunsthaus, here)
        advanceUntilIdle()
        c.startGuidance(here)
        c.guide(off)
        return c
    }

    private val off = GeoPoint(47.3800, 8.5300)

    /** [p] moved [meters] east. */
    private fun east(
        p: GeoPoint,
        meters: Double,
    ) = GeoPoint(p.lat, p.lon + meters / (111_320.0 * kotlin.math.cos(p.lat * kotlin.math.PI / 180)))

    @Test
    fun offTheRouteTwiceInARowAsksForANewRouteByItselfAndKeepsGuidingMeanwhile() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = guidedOffOnce(routing)
            // One position off the route may be a fix that jumped: nothing asked yet.
            assertEquals(1, routing.asked.size)
            assertEquals(false, c.directions.value?.rerouting)
            val again = Route(listOf(off, kunsthaus), seconds = 400.0, meters = 1900.0)
            routing.answer = { RouteAnswer.Found(again, "s") }
            val gate = CompletableDeferred<Unit>()
            routing.gate = gate
            val further = east(off, 5.0)
            c.guide(further)
            runCurrent()
            assertEquals(Triple(further, kunsthaus, TravelMode.Car), routing.asked.last())
            val asking = assertNotNull(c.directions.value)
            assertTrue(asking.rerouting)
            assertEquals(RouteStatus.Found(route, "s", listOf(here, kunsthaus)), asking.status)
            // Positions meanwhile still go on the route the user is on, and ask nothing more.
            c.guide(off)
            assertEquals(2, routing.asked.size)
            assertEquals(off, c.directions.value?.position)
            assertEquals("Finding a new route…", guidanceText(assertNotNull(c.directions.value), "K").title)
            gate.complete(Unit)
            advanceUntilIdle()
            val d = assertNotNull(c.directions.value)
            assertEquals(RouteStatus.Found(again, "s", listOf(further, kunsthaus)), d.status)
            assertEquals(false, d.rerouting)
            assertEquals(false, d.progress?.offRoute)
            assertTrue(d.guiding)
            assertNull(d.routeToFit)
        }

    @Test
    fun theFixGuidanceStartedFromSentAgainIsNotASecondPositionOffTheRoute() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            // Start off the route (the route begins on the road): the map's location sends the same fix again.
            val at = Instant.parse("2026-11-28T05:00:00Z")
            c.startGuidance(off, measuredAt = at, age = Duration.ZERO)
            c.guide(off, measuredAt = at, age = Duration.ZERO)
            advanceUntilIdle()
            assertEquals(1, routing.asked.size)
            // The same point and own timestamp delivered again with non-zero age is still ignored.
            c.guide(off, measuredAt = at, age = 1.seconds)
            advanceUntilIdle()
            assertEquals(1, routing.asked.size)
            // A new fix at the same point (the user stands there) is another position.
            advanceTimeBy(1.seconds)
            c.guide(off, measuredAt = at + 1.seconds, age = Duration.ZERO)
            advanceUntilIdle()
            assertEquals(2, routing.asked.size)
        }

    @Test
    fun oneFixOffTheRouteBetweenTwoOnItAsksForNothing() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = guidedOffOnce(routing)
            c.guide(here)
            c.guide(off)
            advanceUntilIdle()
            assertEquals(1, routing.asked.size)
            assertEquals(
                true,
                c.directions.value
                    ?.progress
                    ?.offRoute,
            )
        }

    @Test
    fun backOnTheRouteBeforeTheNewOneCameItIsNoLongerAskedFor() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = guidedOffOnce(routing)
            val gate = CompletableDeferred<Unit>()
            routing.gate = gate
            routing.answer = { RouteAnswer.Found(Route(listOf(off, kunsthaus), seconds = 400.0, meters = 1900.0), "s") }
            c.guide(off)
            runCurrent()
            assertEquals(true, c.directions.value?.rerouting)
            c.guide(here)
            gate.complete(Unit)
            advanceUntilIdle()
            val d = assertNotNull(c.directions.value)
            assertEquals(false, d.rerouting)
            assertEquals(RouteStatus.Found(route, "s", listOf(here, kunsthaus)), d.status)
            assertEquals(false, d.progress?.offRoute)
        }

    @Test
    fun noNewRouteKeepsTheRouteGuidingAndSaysWhy() =
        runTest {
            val health = ServiceHealth()
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing, health)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.startGuidance(here)
            routing.answer = { RouteAnswer.Unreachable }
            c.guide(off)
            c.guide(off)
            advanceUntilIdle()
            val d = assertNotNull(c.directions.value)
            assertTrue(d.guiding)
            assertEquals(RouteStatus.Found(route, "s", listOf(here, kunsthaus)), d.status)
            assertEquals(false, d.rerouting)
            assertEquals(RouteStatus.Unreachable, d.noNewRoute)
            assertTrue(ServicePart.Routing in health.missing.value)
            assertEquals(
                GuidanceText(
                    "No new route",
                    "Can't reach routing",
                    GuidanceIcon.OffRoute,
                    routeAgain = true,
                ),
                guidanceText(d, "K"),
            )
            // Back on the route, it guides them as before.
            c.guide(here)
            assertNull(c.directions.value?.noNewRoute)
            assertEquals(
                false,
                c.directions.value
                    ?.progress
                    ?.offRoute,
            )
        }

    @Test
    fun aNewRouteIsAskedByItselfAgainOnlyAfterTheSpacingAndOnceTheUserMovedOn() =
        runTest {
            // The server's new route starts on a road out of the user's reach: still off it.
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = guidedOffOnce(routing)
            c.guide(off)
            advanceUntilIdle()
            assertEquals(2, routing.asked.size)
            assertEquals(
                true,
                c.directions.value
                    ?.progress
                    ?.offRoute,
            )
            // Standing there, long after: the same route would come again.
            advanceTimeBy(REROUTE_SPACING * 3)
            repeat(3) { c.guide(east(off, 10.0)) }
            advanceUntilIdle()
            assertEquals(2, routing.asked.size)
            // Find a new route asks at once.
            c.routeAgainFrom(off)
            advanceUntilIdle()
            assertEquals(3, routing.asked.size)
            // Moved on, but within the spacing of the last one; then after it.
            val moved = east(off, 80.0)
            c.guide(moved)
            c.guide(moved)
            advanceUntilIdle()
            assertEquals(3, routing.asked.size)
            advanceTimeBy(REROUTE_SPACING)
            c.guide(moved)
            advanceUntilIdle()
            assertEquals(4, routing.asked.size)
            assertEquals(Triple(moved, kunsthaus, TravelMode.Car), routing.asked.last())
        }

    @Test
    fun stopsCanBeAddedUpToEightReorderedReplacedRemovedRestoredAndSwapped() =
        runTest {
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()

            val stop1 = RouteStop("osm:node/10", GeoPoint(47.375, 8.542), "Stop 1")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.373, 8.545), "Stop 2")
            c.addStop(stop1)
            c.addStop(stop2)
            advanceUntilIdle()
            assertEquals(listOf(here, stop1.point, stop2.point, kunsthaus), routing.askedPoints.last().first)
            assertEquals(listOf(stop1, stop2), c.directions.value?.stops)

            // Reorder: move Stop 2 before Stop 1.
            c.moveStop(1, 0)
            advanceUntilIdle()
            assertEquals(listOf(stop2, stop1), c.directions.value?.stops)
            assertEquals(listOf(here, stop2.point, stop1.point, kunsthaus), routing.askedPoints.last().first)

            // Replace Stop 1.
            val stop3 = RouteStop("osm:node/12", GeoPoint(47.371, 8.547), "Stop 3")
            c.replaceStop(1, stop3)
            advanceUntilIdle()
            assertEquals(listOf(stop2, stop3), c.directions.value?.stops)

            // Swap reverses start, destination, and all intermediate stops.
            c.swap()
            advanceUntilIdle()
            assertTrue(c.directions.value?.reversed == true)
            assertEquals(listOf(stop3, stop2), c.directions.value?.stops)
            assertEquals(listOf(kunsthaus, stop3.point, stop2.point, here), routing.askedPoints.last().first)

            // Remove and restore (Undo).
            c.removeStop(0)
            advanceUntilIdle()
            assertEquals(listOf(stop2), c.directions.value?.stops)
            c.restoreStop(0, stop3)
            advanceUntilIdle()
            assertEquals(listOf(stop3, stop2), c.directions.value?.stops)

            // Up to 8 stops allowed; a 9th is ignored.
            for (i in 3..9) c.addStop(RouteStop("osm:node/$i", GeoPoint(47.37 + i * 0.001, 8.54), "Extra $i"))
            advanceUntilIdle()
            assertEquals(
                MAX_ROUTE_STOPS,
                c.directions.value
                    ?.stops
                    ?.size,
            )
            assertEquals(false, c.directions.value?.canAddStop)
        }

    @Test
    fun failedMultiStopRouteFramesAllPointsAndReroutingKeepsStops() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.375, 8.542), "Stop 1")
            val routing = FakeRouting { RouteAnswer.Unreachable }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1))
            advanceUntilIdle()
            assertEquals(listOf(here, stop1.point, kunsthaus), c.directions.value?.pointsToFit)

            routing.answer = { RouteAnswer.Found(route, "s") }
            c.retry()
            advanceUntilIdle()
            c.startGuidance(here)
            c.guide(off)
            c.guide(off)
            advanceUntilIdle()
            assertEquals(listOf(off, stop1.point, kunsthaus), routing.askedPoints.last().first)
        }

    @Test
    fun reachedStopsAreSkippedOnRerouteAndEndPlusModeChangeAndKeptOnFailure() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "Conditorei Schober")
            val midLeg1 = GeoPoint(47.3738, 8.5435)
            val twoStopRoute =
                Route(
                    points = listOf(here, stop1.point, midLeg1, stop2.point, kunsthaus),
                    seconds = 400.0,
                    meters = 1_800.0,
                    legs =
                        listOf(
                            RouteLeg(seconds = 140.0, meters = 600.0, stepRange = 0 until 2, endPointIndex = 1),
                            RouteLeg(seconds = 130.0, meters = 600.0, stepRange = 2 until 4, endPointIndex = 3),
                            RouteLeg(seconds = 130.0, meters = 600.0, stepRange = 4 until 6, endPointIndex = 4),
                        ),
                )
            val routing = FakeRouting { RouteAnswer.Found(twoStopRoute, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2))
            advanceUntilIdle()
            c.startGuidance(here)

            // Before reaching stop 1, going off route still asks for all stops.
            c.guide(off)
            c.guide(off)
            advanceUntilIdle()
            assertEquals(listOf(off, stop1.point, stop2.point, kunsthaus), routing.askedPoints.last().first)

            // Pass stop 1 onto leg 2, then go off route while reroute fails: old stops stay intact.
            val pastStop1 = east(midLeg1, 0.0)
            c.guide(pastStop1)
            assertEquals(1, c.directions.value?.reachedStops)
            assertEquals(listOf(stop2), c.directions.value?.stopsAhead)
            assertEquals(listOf(stop1, stop2), c.directions.value?.stops)

            val offLeg2 = east(midLeg1, 150.0)
            routing.answer = { RouteAnswer.Unreachable }
            advanceTimeBy(REROUTE_SPACING)
            c.guide(offLeg2)
            c.guide(offLeg2)
            advanceUntilIdle()
            assertEquals(listOf(offLeg2, stop2.point, kunsthaus), routing.askedPoints.last().first)
            // Failed reroute leaves old route and both stops unchanged.
            assertEquals(listOf(stop1, stop2), c.directions.value?.stops)
            assertEquals(1, c.directions.value?.reachedStops)

            // Successful reroute drops stop 1 together with the new route.
            val rerouted =
                Route(
                    points = listOf(offLeg2, stop2.point, kunsthaus),
                    seconds = 250.0,
                    meters = 1_100.0,
                    legs =
                        listOf(
                            RouteLeg(seconds = 120.0, meters = 550.0, endPointIndex = 1),
                            RouteLeg(seconds = 130.0, meters = 550.0, endPointIndex = 2),
                        ),
                )
            routing.answer = { RouteAnswer.Found(rerouted, "s") }
            advanceTimeBy(REROUTE_SPACING)
            val furtherOff = east(offLeg2, 60.0)
            c.guide(furtherOff)
            advanceUntilIdle()
            assertEquals(listOf(furtherOff, stop2.point, kunsthaus), routing.askedPoints.last().first)
            assertEquals(listOf(stop2), c.directions.value?.stops)
            assertEquals(0, c.directions.value?.reachedStops)

            // Parking beside stop 2 (within OFF_ROUTE_METERS) marks it reached, and End + mode change skips it.
            val parkedBesideStop2 = east(stop2.point, 30.0)
            c.guide(parkedBesideStop2)
            assertEquals(1, c.directions.value?.reachedStops)
            c.endGuidance()
            routing.answer = { RouteAnswer.Unreachable }
            c.selectMode(TravelMode.Walk)
            advanceUntilIdle()
            assertEquals(listOf(parkedBesideStop2, kunsthaus), routing.askedPoints.last().first)
            // Failure keeps stop 2 until a retry succeeds.
            assertEquals(listOf(stop2), c.directions.value?.stops)
            routing.answer = { RouteAnswer.Found(Route(listOf(parkedBesideStop2, kunsthaus), seconds = 200.0, meters = 400.0), "s") }
            c.retry()
            advanceUntilIdle()
            assertEquals(listOf(parkedBesideStop2, kunsthaus), routing.askedPoints.last().first)
            assertTrue(
                c.directions.value
                    ?.stops
                    .orEmpty()
                    .isEmpty(),
            )
            assertEquals(0, c.directions.value?.reachedStops)
        }

    @Test
    fun transitModeHidesAndGuardsIntermediateStopsAndExcludesThemFromPointsToFit() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.375, 8.542), "Stop 1")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.376, 8.543), "Stop 2")
            val routing = FakeRouting { RouteAnswer.Unreachable }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2))
            advanceUntilIdle()
            assertEquals(listOf(here, stop1.point, stop2.point, kunsthaus), c.directions.value?.pointsToFit)

            c.selectMode(TravelMode.Transit)
            advanceUntilIdle()
            val d = c.directions.value!!
            assertEquals(false, d.canAddStop)
            assertTrue(d.stopsAhead.isEmpty())
            assertEquals(listOf(here, kunsthaus), d.pointsToFit)

            c.addStop(RouteStop("osm:node/12", GeoPoint(47.377, 8.544), "Stop 3"))
            c.replaceStop(0, RouteStop("osm:node/13", GeoPoint(47.378, 8.545), "Stop 4"))
            c.moveStop(0, 1)
            c.removeStop(0)
            advanceUntilIdle()
            assertEquals(listOf(stop1, stop2), c.directions.value?.stops)

            c.swap()
            advanceUntilIdle()
            assertEquals(listOf(kunsthaus, here), c.directions.value?.pointsToFit)
        }

    @Test
    fun addNextStopDuringGuidanceInsertsInFrontSurvivesGpsFixAndAnnounces() =
        runTest {
            val existingStop = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val coffeeStop = RouteStop("osm:node/22", GeoPoint(47.3765, 8.5410), "Café Odeon")
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val gate = CompletableDeferred<Unit>()
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(existingStop))
            advanceUntilIdle()
            c.startGuidance(here)

            val rebuilt =
                Route(
                    points = listOf(here, coffeeStop.point, existingStop.point, kunsthaus),
                    seconds = 360.0,
                    meters = 1_650.0,
                )
            routing.gate = gate
            routing.answer = { RouteAnswer.Found(rebuilt, "s") }
            c.addNextStop(coffeeStop)
            runCurrent()
            // An on-route GPS fix arriving while the stop rebuild is in flight must not cancel it.
            c.guide(here)
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(here, coffeeStop.point, existingStop.point, kunsthaus), routing.askedPoints.last().first)
            assertEquals(listOf(coffeeStop, existingStop), c.directions.value?.stops)
            assertEquals(
                "Added Café Odeon as your next stop.",
                c.directions.value
                    ?.announcement
                    ?.text,
            )
        }

    @Test
    fun skipNextStopAndRemoveGuidedStopRebuildWithoutRemovedStop() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "Conditorei Schober")
            val stop3 = RouteStop("osm:node/12", GeoPoint(47.3715, 8.5470), "Bellevue")
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2, stop3))
            advanceUntilIdle()
            c.startGuidance(here)

            c.skipNextStop()
            advanceUntilIdle()
            assertEquals(listOf(here, stop2.point, stop3.point, kunsthaus), routing.askedPoints.last().first)
            assertEquals(listOf(stop2, stop3), c.directions.value?.stops)
            assertEquals(
                "Skipped Central.",
                c.directions.value
                    ?.announcement
                    ?.text,
            )

            c.removeGuidedStop(aheadIndex = 1)
            advanceUntilIdle()
            assertEquals(listOf(here, stop2.point, kunsthaus), routing.askedPoints.last().first)
            assertEquals(listOf(stop2), c.directions.value?.stops)
            assertEquals(
                "Removed Bellevue.",
                c.directions.value
                    ?.announcement
                    ?.text,
            )
        }

    @Test
    fun failedStopEditsKeepActiveStopsIntactAndSetStopNoticeAcrossGpsFixes() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "Bellevue")
            val coffee = RouteStop("osm:node/22", GeoPoint(47.3765, 8.5410), "Café Odeon")
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2))
            advanceUntilIdle()
            c.startGuidance(here)

            routing.answer = { RouteAnswer.NoRoute(NoRouteReason.NotConnected) }
            c.addNextStop(coffee)
            advanceUntilIdle()
            assertEquals(listOf(stop1, stop2), c.directions.value?.stops)
            assertNull(c.directions.value?.noNewRoute)
            val addNotice = assertNotNull(c.directions.value?.stopNotice)
            assertTrue(addNotice.text.startsWith("Couldn't add Café Odeon:"), addNotice.text)

            // An on-route GPS fix keeps the stop error notice intact instead of wiping it.
            c.guide(here)
            assertEquals(addNotice, c.directions.value?.stopNotice)

            // A failing skip or remove leaves stops, reachedStops, and stopsAhead unchanged.
            c.skipNextStop()
            advanceUntilIdle()
            assertEquals(listOf(stop1, stop2), c.directions.value?.stops)
            assertEquals(listOf(stop1, stop2), c.directions.value?.stopsAhead)
            assertEquals(0, c.directions.value?.reachedStops)
            val skipNotice = assertNotNull(c.directions.value?.stopNotice)
            assertTrue(skipNotice.text.startsWith("Couldn't skip Central:"), skipNotice.text)

            c.removeGuidedStop(aheadIndex = 1)
            advanceUntilIdle()
            assertEquals(listOf(stop1, stop2), c.directions.value?.stops)
            val removeNotice = assertNotNull(c.directions.value?.stopNotice)
            assertTrue(removeNotice.text.startsWith("Couldn't remove Bellevue:"), removeNotice.text)
        }

    @Test
    fun concurrentRemoveGuidedStopCallsUsePendingStopsSoRemovedStopIsNotReAdded() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "Conditorei Schober")
            val stop3 = RouteStop("osm:node/12", GeoPoint(47.3715, 8.5470), "Bellevue")
            val routing = FakeRouting { RouteAnswer.Found(route, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2, stop3))
            advanceUntilIdle()
            c.startGuidance(here)

            val gate = CompletableDeferred<Unit>()
            routing.gate = gate
            c.removeGuidedStop(aheadIndex = 1)
            runCurrent()
            // Remove the new second ahead stop (Bellevue, now at index 1 in pendingStops [stop1, stop3]) before the first rebuild resolves.
            c.removeGuidedStop(aheadIndex = 1)
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(stop1), c.directions.value?.stops)
            assertEquals(listOf(here, stop1.point, kunsthaus), routing.askedPoints.last().first)
        }

    @Test
    fun addNextStopAndSkipNextStopDropStopsReachedWhileRebuilding() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "Conditorei Schober")
            val coffee = RouteStop("osm:node/22", GeoPoint(47.3765, 8.5410), "Café Odeon")
            val initialRoute =
                Route(
                    points = listOf(here, stop1.point, stop2.point, kunsthaus),
                    seconds = 400.0,
                    meters = 1_800.0,
                    legs =
                        listOf(
                            RouteLeg(seconds = 140.0, meters = 600.0, endPointIndex = 1),
                            RouteLeg(seconds = 130.0, meters = 600.0, endPointIndex = 2),
                            RouteLeg(seconds = 130.0, meters = 600.0, endPointIndex = 3),
                        ),
                )
            val routing = FakeRouting { RouteAnswer.Found(initialRoute, "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2))
            advanceUntilIdle()
            c.startGuidance(here)

            // 1) addNextStop(coffee) while stop1 is reached in flight drops stop1 and rebuilds [coffee, stop2].
            val gate1 = CompletableDeferred<Unit>()
            routing.gate = gate1
            routing.answer = {
                RouteAnswer.Found(Route(listOf(stop1.point, coffee.point, stop2.point, kunsthaus), seconds = 300.0, meters = 1_400.0), "s")
            }
            c.addNextStop(coffee)
            runCurrent()
            c.guide(stop1.point)
            assertEquals(1, c.directions.value?.reachedStops)
            gate1.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(coffee, stop2), c.directions.value?.stops)
            assertEquals(0, c.directions.value?.reachedStops)
            assertEquals(listOf(stop1.point, coffee.point, stop2.point, kunsthaus), routing.askedPoints.last().first)

            // 2) skipNextStop() (skipping coffee) while stop2 is reached in flight drops stop2 too.
            val midRoute =
                Route(
                    points = listOf(stop1.point, coffee.point, stop2.point, kunsthaus),
                    seconds = 320.0,
                    meters = 1_500.0,
                    legs =
                        listOf(
                            RouteLeg(seconds = 100.0, meters = 500.0, endPointIndex = 1),
                            RouteLeg(seconds = 110.0, meters = 500.0, endPointIndex = 2),
                            RouteLeg(seconds = 110.0, meters = 500.0, endPointIndex = 3),
                        ),
                )
            c.start("osm:node/1", kunsthaus, stop1.point, stops = listOf(coffee, stop2))
            routing.gate = null
            routing.answer = { RouteAnswer.Found(midRoute, "s") }
            advanceUntilIdle()
            c.startGuidance(stop1.point)

            val gate2 = CompletableDeferred<Unit>()
            routing.gate = gate2
            routing.answer = {
                RouteAnswer.Found(Route(listOf(stop2.point, kunsthaus), seconds = 200.0, meters = 900.0), "s")
            }
            c.skipNextStop()
            runCurrent()
            // Reach coffee (already skipped) and stop2 while the skip rebuild is in flight.
            c.guide(coffee.point)
            c.guide(stop2.point)
            gate2.complete(Unit)
            advanceUntilIdle()

            assertTrue(
                c.directions.value
                    ?.stops
                    .orEmpty()
                    .isEmpty(),
            )
            assertEquals(0, c.directions.value?.reachedStops)
            assertEquals(listOf(stop2.point, kunsthaus), routing.askedPoints.last().first)
        }

    @Test
    fun optimizeStopsRequiresThreeStopsReordersAndSupportsSetStopsUndo() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "Schober")
            val stop3 = RouteStop("osm:node/12", GeoPoint(47.3715, 8.5470), "Bellevue")
            val optRoute = Route(listOf(here, stop3.point, stop1.point, stop2.point, kunsthaus), seconds = 300.0, meters = 1_500.0)
            val routing =
                FakeRouting { RouteAnswer.Found(route, "s") }.apply {
                    optimizeAnswer = { _, _ -> OptimizedRouteAnswer.Found(optRoute, listOf(2, 0, 1), "s") }
                }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2))
            advanceUntilIdle()
            assertEquals(false, c.directions.value?.canOptimizeStops)
            c.optimizeStops()
            advanceUntilIdle()
            assertTrue(routing.askedOptimize.isEmpty())

            c.addStop(stop3)
            advanceUntilIdle()
            assertEquals(true, c.directions.value?.canOptimizeStops)

            var callbackResult: Pair<List<RouteStop>, Boolean>? = null
            c.optimizeStops { prev, changed -> callbackResult = prev to changed }
            advanceUntilIdle()

            assertEquals(listOf(stop3, stop1, stop2), c.directions.value?.stops)
            assertEquals(listOf(stop1, stop2, stop3) to true, callbackResult)
            assertEquals(optRoute, (c.directions.value?.status as? RouteStatus.Found)?.route)

            // Re-running when already optimal reports changed = false.
            routing.optimizeAnswer = { _, _ -> OptimizedRouteAnswer.Found(optRoute, listOf(0, 1, 2), "s") }
            c.optimizeStops { prev, changed -> callbackResult = prev to changed }
            advanceUntilIdle()
            assertEquals(listOf(stop3, stop1, stop2) to false, callbackResult)

            // Undo restores previous stop order.
            c.setStops(listOf(stop1, stop2, stop3))
            advanceUntilIdle()
            assertEquals(listOf(stop1, stop2, stop3), c.directions.value?.stops)
        }

    @Test
    fun optimizeStopsFailuresPreserveStopsAndUpdateStatusAndHealth() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val stop2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "Schober")
            val stop3 = RouteStop("osm:node/12", GeoPoint(47.3715, 8.5470), "Bellevue")
            val health = ServiceHealth()
            val routing =
                FakeRouting { RouteAnswer.Found(route, "s") }.apply {
                    optimizeAnswer = { _, _ -> OptimizedRouteAnswer.NoRoute(NoRouteReason.NotConnected) }
                }
            val c = controller(routing, health)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2, stop3))
            advanceUntilIdle()

            var callbackCount = 0
            c.optimizeStops { _, _ -> callbackCount++ }
            advanceUntilIdle()
            assertEquals(0, callbackCount)
            assertEquals(listOf(stop1, stop2, stop3), c.directions.value?.stops)
            assertEquals(RouteStatus.NoRoute(NoRouteReason.NotConnected), c.directions.value?.status)
            assertEquals(emptySet(), health.missing.value)

            routing.optimizeAnswer = { _, _ -> OptimizedRouteAnswer.Unreachable }
            c.optimizeStops { _, _ -> callbackCount++ }
            advanceUntilIdle()
            assertEquals(0, callbackCount)
            assertEquals(listOf(stop1, stop2, stop3), c.directions.value?.stops)
            assertEquals(RouteStatus.Unreachable, c.directions.value?.status)
            assertEquals(setOf(ServicePart.Routing), health.missing.value)
        }

    @Test
    fun startingInTransitClearsInitialStops() =
        runTest {
            val stop1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "Central")
            val c = controller(FakeRouting { RouteAnswer.Found(route, "s") })
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1), mode = TravelMode.Transit)
            assertEquals(emptyList(), c.directions.value?.stops)
        }

    @Test
    fun vehicleProfileAppliesOnlyToCarAndChangesRerouteCarImmediately() =
        runTest {
            var currentVehicle = VehicleProfile(heightMeters = 3.2, avoidTolls = true)
            val seenVehicles = ArrayList<Pair<TravelMode, VehicleProfile>>()
            val seenOptimize = ArrayList<Pair<TravelMode, VehicleProfile>>()
            val vehicleRouting =
                object : Routing, VehicleRouting, OptimizedRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = route(points, mode, VehicleProfile.Default)

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        seenVehicles += mode to vehicle
                        return RouteAnswer.Found(route, "s")
                    }

                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): OptimizedRouteAnswer = optimizeRoute(points, mode, VehicleProfile.Default)

                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): OptimizedRouteAnswer {
                        seenOptimize += mode to vehicle
                        return OptimizedRouteAnswer.Found(route, listOf(0, 1, 2), "s")
                    }
                }
            val c =
                DirectionsController(
                    vehicleRouting,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { currentVehicle },
                )
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(listOf(TravelMode.Car to currentVehicle), seenVehicles)
            assertEquals(currentVehicle, c.directions.value?.vehicle)

            // Bike mode omits car vehicle limits from both request and state.
            c.selectMode(TravelMode.Bike)
            advanceUntilIdle()
            assertEquals(TravelMode.Bike to VehicleProfile.Default, seenVehicles.last())
            assertNull(c.directions.value?.vehicle)

            // Updating vehicle while in Bike does not re-ask routing; switching back to Car uses the update.
            val taller = currentVehicle.copy(heightMeters = 3.6, avoidFerries = true)
            currentVehicle = taller
            c.onVehicleChanged(taller)
            advanceUntilIdle()
            assertEquals(2, seenVehicles.size)

            c.selectMode(TravelMode.Car)
            advanceUntilIdle()
            assertEquals(TravelMode.Car to taller, seenVehicles.last())
            assertEquals(taller, c.directions.value?.vehicle)

            // Updating vehicle while Car is active re-routes with the new sizes.
            val shorter = taller.copy(heightMeters = 2.9)
            currentVehicle = shorter
            c.onVehicleChanged(shorter)
            advanceUntilIdle()
            assertEquals(TravelMode.Car to shorter, seenVehicles.last())
            assertEquals(shorter, c.directions.value?.vehicle)

            // Multi-stop optimization forwards the active car vehicle as well.
            val s1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "A")
            val s2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "B")
            val s3 = RouteStop("osm:node/12", GeoPoint(47.3715, 8.5470), "C")
            c.setStops(listOf(s1, s2, s3))
            advanceUntilIdle()
            c.optimizeStops()
            advanceUntilIdle()
            assertEquals(listOf(TravelMode.Car to shorter), seenOptimize)
        }

    @Test
    fun carRouteShowsImmediatelyThenPopulatesCountriesOffCallerThreadAndClearsOnNonCar() =
        runTest {
            val geneva = GeoPoint(46.2044, 6.1432)
            val border = GeoPoint(46.1100, 6.0800)
            val lyon = GeoPoint(45.7640, 4.8357)
            val chFrRoute =
                Route(
                    points = listOf(geneva, border, lyon),
                    seconds = 5_400.0,
                    meters = 148_000.0,
                    steps =
                        listOf(
                            RouteStep("Drive south.", Turn.Depart, 5_000.0, geneva, shapeIndex = 0, toll = false),
                            RouteStep("Take A40.", Turn.Merge, 143_000.0, border, shapeIndex = 1, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, lyon, shapeIndex = 2, toll = false),
                        ),
                    hasToll = true,
                )
            var currentVehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.9, weightTonnes = 4.2)
            var workDispatches = 0
            val offThreadWork =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        workDispatches += 1
                        Dispatchers.Default.dispatch(context, block)
                    }
                }
            var traceGate = CompletableDeferred<Unit>()
            val traceServers = ArrayList<String>()
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(chFrRoute, "https://valhalla-chosen.example")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String {
                        traceServers += server
                        traceGate.await()
                        return """{"units":"kilometers","admins":[{"country_code":"CH"},{"country_code":"FR"}],""" +
                            """"edges":[{"toll":false,"length":5.0,"begin_shape_index":0,""" +
                            """"end_shape_index":1,"end_node":{"admin_index":0}},""" +
                            """{"toll":true,"length":143.0,"begin_shape_index":1,""" +
                            """"end_shape_index":2,"end_node":{"admin_index":1}}]}"""
                    }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { currentVehicle },
                    work = offThreadWork,
                )
            c.start("osm:node/1", lyon, geneva)
            runCurrent()

            // Route and guidance are available immediately while trace_attributes is pending; toll line stays hidden.
            val pending = c.directions.value!!
            assertIs<RouteStatus.Found>(pending.status)
            assertTrue(pending.tollsPending)
            assertNull(routeTollLine(pending, chFrRoute))
            c.startGuidance(geneva)
            runCurrent()
            assertTrue(c.directions.value?.guiding == true)
            c.endGuidance()
            runCurrent()

            traceGate.complete(Unit)
            awaitTollSettled(c)
            val settled = c.directions.value!!
            assertEquals(listOf("https://valhalla-chosen.example"), traceServers)
            assertTrue(workDispatches > 0, "Expected trace slicing/parsing/aggregation on work dispatcher")
            assertEquals(setOf("CH", "FR"), settled.routeCountries)
            assertEquals(setOf("FR"), settled.tolledCountries)
            assertEquals(setOf(1), settled.nonVignetteTollSteps)

            // Switching to Bike clears vehicle toll rules; its own trace asks for tunnels only.
            c.selectMode(TravelMode.Bike)
            advanceUntilIdle()
            assertEquals(false, c.directions.value?.tollsPending)
            assertEquals(emptySet(), c.directions.value?.routeCountries)
            assertEquals(emptySet(), c.directions.value?.tolledCountries)
            assertNull(c.directions.value?.nonVignetteTollSteps)

            // Switching back to Car and changing VehicleKind re-traces cleanly.
            currentVehicle = currentVehicle.copy(kind = VehicleKind.Van)
            c.selectMode(TravelMode.Car)
            awaitTollSettled(c)
            assertEquals(
                VehicleKind.Van,
                c.directions.value
                    ?.vehicle
                    ?.kind,
            )
            assertEquals(setOf("CH", "FR"), c.directions.value?.routeCountries)

            // onVehicleChanged while Car is active re-routes and refreshes vehicle/countries.
            currentVehicle = currentVehicle.copy(kind = VehicleKind.Motorhome)
            c.onVehicleChanged(currentVehicle)
            awaitTollSettled(c)
            assertEquals(
                VehicleKind.Motorhome,
                c.directions.value
                    ?.vehicle
                    ?.kind,
            )
            assertEquals(setOf("CH", "FR"), c.directions.value?.routeCountries)
        }

    @Test
    fun plainCarHandlesVignettesMixedCountriesFallback443ChunkedTraceAndStaleRouteDrop() =
        runTest {
            val geneva = GeoPoint(46.2044, 6.1432)
            val chMotorway = GeoPoint(46.1700, 6.1000)
            val frA40 = GeoPoint(46.0800, 5.9500)
            val lyon = GeoPoint(45.7640, 4.8357)
            val chFrMotorway =
                Route(
                    points = listOf(geneva, chMotorway, frA40, lyon),
                    seconds = 5_400.0,
                    meters = 157_800.0,
                    steps =
                        listOf(
                            RouteStep("Drive in Geneva.", Turn.Depart, 3_000.0, geneva, shapeIndex = 0, toll = false),
                            RouteStep("Take A1a.", Turn.Merge, 6_000.0, chMotorway, shapeIndex = 1, toll = true),
                            RouteStep("Take A40.", Turn.Straight, 148_800.0, frA40, shapeIndex = 2, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, lyon, shapeIndex = 3, toll = false),
                        ),
                    hasToll = true,
                )
            val zurich = GeoPoint(47.3769, 8.5417)
            val bern = GeoPoint(46.9480, 7.4474)
            val chOnly =
                Route(
                    points = listOf(zurich, GeoPoint(47.25, 8.0), bern),
                    seconds = 4_800.0,
                    meters = 124_800.0,
                    steps =
                        listOf(
                            RouteStep("Drive.", Turn.Depart, 8_600.0, zurich, shapeIndex = 0, toll = false),
                            RouteStep("Take A1.", Turn.Merge, 116_200.0, GeoPoint(47.25, 8.0), shapeIndex = 1, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, bern, shapeIndex = 2, toll = false),
                        ),
                    hasToll = true,
                )
            val budapest = GeoPoint(47.4979, 19.0402)
            val arad = GeoPoint(46.1866, 21.3123)
            val aradRoute =
                Route(
                    points = listOf(budapest, GeoPoint(46.8, 20.1), arad),
                    seconds = 9_600.0,
                    meters = 260_000.0,
                    steps =
                        listOf(
                            RouteStep("Take M5.", Turn.Merge, 180_000.0, budapest, shapeIndex = 0, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, arad, shapeIndex = 2, toll = false),
                        ),
                    hasToll = true,
                )
            val longPts = List(16_500) { i -> GeoPoint(47.0 + i * 0.00001, 8.0) }
            val longRoute =
                Route(
                    points = longPts,
                    seconds = 3_600.0,
                    meters = 20_000.0,
                    steps =
                        listOf(
                            RouteStep("Take toll motorway.", Turn.Depart, 20_000.0, longPts[0], shapeIndex = 0, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, longPts.last(), shapeIndex = longPts.lastIndex, toll = false),
                        ),
                    hasToll = true,
                )

            val dispatcher = kotlin.coroutines.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
            var answerRoute = chOnly
            val staleGate = CompletableDeferred<Unit>()
            var routeSeq = 0
            var activeTraces = 0
            var maxConcurrentTraces = 0
            var longSliceCalls = 0
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(answerRoute, "s-${++routeSeq}")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String? {
                        activeTraces += 1
                        maxConcurrentTraces = maxOf(maxConcurrentTraces, activeTraces)
                        return try {
                            when (answerRoute) {
                                chOnly -> {
                                    """{"units":"kilometers","admins":[{"country_code":"CH"}],""" +
                                        """"edges":[{"toll":false,"length":8.6,"begin_shape_index":0,""" +
                                        """"end_shape_index":1,"end_node":{"admin_index":0}},""" +
                                        """{"toll":true,"length":116.2,"begin_shape_index":1,""" +
                                        """"end_shape_index":2,"end_node":{"admin_index":0}}]}"""
                                }

                                chFrMotorway -> {
                                    if (server == "s-stale") staleGate.await()
                                    """{"units":"kilometers","admins":[{"country_code":"CH"},{"country_code":"FR"}],""" +
                                        """"edges":[{"toll":false,"length":3.0,"begin_shape_index":0,""" +
                                        """"end_shape_index":1,"end_node":{"admin_index":0}},""" +
                                        """{"toll":true,"length":6.0,"begin_shape_index":1,""" +
                                        """"end_shape_index":2,"end_node":{"admin_index":0}},""" +
                                        """{"toll":true,"length":148.8,"begin_shape_index":2,""" +
                                        """"end_shape_index":3,"end_node":{"admin_index":1}}]}"""
                                }

                                aradRoute -> {
                                    null
                                }

                                else -> {
                                    longSliceCalls += 1
                                    val end = decodePolyline6(encodedPolyline).lastIndex
                                    """{"units":"kilometers","admins":[{"country_code":"DE"}],""" +
                                        """"edges":[{"toll":true,"length":10.0,"begin_shape_index":0,""" +
                                        """"end_shape_index":$end,"end_node":{"admin_index":0}}]}"""
                                }
                            }
                        } finally {
                            activeTraces -= 1
                        }
                    }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { VehicleProfile.Default },
                    work = dispatcher,
                )

            // 1. CH only -> vignette, no step marked Toll.
            c.start("osm:node/1", bern, zurich)
            advanceUntilIdle()
            val dirCh = c.directions.value!!
            assertEquals(setOf("CH"), dirCh.tolledCountries)
            assertEquals(emptySet(), dirCh.nonVignetteTollSteps)
            assertEquals("Motorway vignette needed", routeTollLine(dirCh, chOnly))

            // 2. CH + FR -> "Includes tolls", only FR step marked Toll.
            answerRoute = chFrMotorway
            c.start("osm:node/2", lyon, geneva)
            advanceUntilIdle()
            val dirMixed = c.directions.value!!
            assertEquals(setOf("CH", "FR"), dirMixed.tolledCountries)
            assertEquals(setOf(2), dirMixed.nonVignetteTollSteps)
            assertEquals("Includes tolls", routeTollLine(dirMixed, chFrMotorway))

            // 3. Error / 443 fallback (Budapest-Arad) -> plain "Includes tolls" with no step "Toll" tag.
            answerRoute = aradRoute
            c.start("osm:node/3", arad, budapest)
            advanceUntilIdle()
            val dirArad = c.directions.value!!
            assertEquals(false, dirArad.tollsPending)
            assertEquals(emptySet(), dirArad.tolledCountries)
            assertNull(dirArad.nonVignetteTollSteps)
            assertEquals("Includes tolls", routeTollLine(dirArad, aradRoute))
            assertEquals(false, isStepTolled(dirArad, 0, aradRoute.steps[0]))

            // 4. Stale trace result for an earlier route must never overwrite a newer route.
            answerRoute = chFrMotorway
            val staleRouting =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(answerRoute, if (answerRoute === chFrMotorway) "s-stale" else "s-fresh")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String {
                        if (server == "s-stale") {
                            staleGate.await()
                            return """{"units":"kilometers","admins":[{"country_code":"FR"}],""" +
                                """"edges":[{"toll":true,"length":50.0,"begin_shape_index":0,""" +
                                """"end_shape_index":1,"end_node":{"admin_index":0}}]}"""
                        }
                        return """{"units":"kilometers","admins":[{"country_code":"CH"}],""" +
                            """"edges":[{"toll":true,"length":116.2,"begin_shape_index":0,""" +
                            """"end_shape_index":1,"end_node":{"admin_index":0}}]}"""
                    }
                }
            val staleController =
                DirectionsController(
                    staleRouting,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { VehicleProfile.Default },
                    work = dispatcher,
                )
            staleController.start("osm:node/2", lyon, geneva)
            runCurrent()
            answerRoute = chOnly
            staleController.start("osm:node/1", bern, zurich)
            runCurrent()
            staleGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(setOf("CH"), staleController.directions.value?.tolledCountries)

            // 5. > 16,000 pts splits sequentially across 2 chunks.
            answerRoute = longRoute
            c.start("osm:node/4", longPts.last(), longPts.first())
            advanceUntilIdle()
            assertEquals(2, longSliceCalls)
            assertEquals(1, maxConcurrentTraces)
            assertEquals(setOf("DE"), c.directions.value?.tolledCountries)
            assertEquals(setOf(0), c.directions.value?.nonVignetteTollSteps)
        }

    @Test
    fun stopChangeRerouteIsNotCancelledByOnRouteFixWhileTraceSuspendsAndOptimizePopulatesCountries() =
        runTest {
            val lookupGate = CompletableDeferred<Unit>()
            val s1 = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "A")
            val s2 = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "B")
            val s3 = RouteStop("osm:node/12", GeoPoint(47.3715, 8.5470), "C")
            val chRoute =
                Route(
                    points = listOf(here, GeoPoint(47.374, 8.544), kunsthaus),
                    seconds = 300.0,
                    meters = 1_500.0,
                    hasToll = true,
                )
            val dispatcher = kotlin.coroutines.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
            var lookupCount = 0
            val routing =
                object : Routing, OptimizedRouting, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(chRoute, "s")

                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): OptimizedRouteAnswer = OptimizedRouteAnswer.Found(chRoute, listOf(0, 2, 1), "s")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String {
                        lookupCount += 1
                        if (lookupCount >= 3) lookupGate.await()
                        return """{"units":"kilometers","admins":[{"country_code":"CH"}],""" +
                            """"edges":[{"toll":true,"length":1.5,"begin_shape_index":0,""" +
                            """"end_shape_index":2,"end_node":{"admin_index":0}}]}"""
                    }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { VehicleProfile(kind = VehicleKind.Motorhome, weightTonnes = 4.2) },
                    work = dispatcher,
                )
            c.start("osm:node/1", kunsthaus, here, stops = listOf(s1, s2, s3))
            advanceUntilIdle()
            c.optimizeStops()
            advanceUntilIdle()
            assertEquals(setOf("CH"), c.directions.value?.routeCountries)
            assertEquals(setOf("CH"), c.directions.value?.tolledCountries)

            // Start guidance and insert a stop; an on-route GPS fix arriving while trace_attributes suspends must not cancel it.
            c.startGuidance(here)
            runCurrent()
            c.addNextStop(RouteStop("osm:node/13", GeoPoint(47.3735, 8.5430), "D"))
            runCurrent()
            c.guide(GeoPoint(47.374, 8.544))
            runCurrent()
            lookupGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                "D",
                c.directions.value
                    ?.stops
                    ?.firstOrNull()
                    ?.name,
            )
            assertEquals(setOf("CH"), c.directions.value?.routeCountries)
        }

    private suspend fun TestScope.awaitTollSettled(controller: DirectionsController) {
        advanceUntilIdle()
        withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                while (controller.directions.value?.tollsPending != false) {
                    delay(5)
                    advanceUntilIdle()
                }
            }
        }
        advanceUntilIdle()
    }

    @Test
    fun avoidBaselineCachesFromDefaultRouteFetchesAfterTraceAndCancelsOnGuidanceOrModeSwitch() =
        runTest {
            var currentVehicle = VehicleProfile.Default
            val baselineCalls = ArrayList<Pair<List<GeoPoint>, VehicleProfile>>()
            val traceOrder = ArrayList<String>()
            var baselineGate = CompletableDeferred<Unit>()
            var traceGate: CompletableDeferred<Unit>? = null
            var baselineAnswer: RouteAnswer = RouteAnswer.Found(route.copy(seconds = 12_276.0), "https://valhalla.test")
            val avoidRoute = route.copy(seconds = 21_486.0, hasToll = false)
            val routing =
                object : Routing, VehicleRouting, TollTraceRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = route(points, mode, VehicleProfile.Default)

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer =
                        if (vehicle.hasAvoids) {
                            RouteAnswer.Found(avoidRoute, "https://valhalla.test")
                        } else {
                            RouteAnswer.Found(route.copy(seconds = 12_276.0), "https://valhalla.test")
                        }

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String {
                        traceOrder += "trace"
                        traceGate?.await()
                        return """{"units":"kilometers","admins":[{"country_code":"CH"}],""" +
                            """"edges":[{"toll":false,"length":1.4,"begin_shape_index":0,"end_shape_index":1,"end_node":{"admin_index":0}}]}"""
                    }

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer {
                        traceOrder += "baseline"
                        baselineCalls += points to vehicleWithoutAvoids
                        baselineGate.await()
                        return baselineAnswer
                    }
                }

            val health = ServiceHealth()
            val dispatcher = kotlin.coroutines.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
            val c1 =
                DirectionsController(
                    routing,
                    this,
                    health = health,
                    timeSource = testScheduler.timeSource,
                    vehicle = { currentVehicle },
                    work = dispatcher,
                )

            // 1. Default route caches baseline; toggling avoidTolls -> avoidTolls+avoidMotorways hits cache with 0 baseline calls.
            c1.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertNull(c1.directions.value?.avoidBaselineSeconds)

            currentVehicle = VehicleProfile(avoidTolls = true)
            c1.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertEquals(12_276.0, c1.directions.value?.avoidBaselineSeconds)
            assertEquals("+2 h 33 min without tolls", routeAvoidCostLine(c1.directions.value!!, avoidRoute))
            assertTrue(baselineCalls.isEmpty())

            currentVehicle = VehicleProfile(avoidTolls = true, avoidMotorways = true)
            c1.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertEquals(12_276.0, c1.directions.value?.avoidBaselineSeconds)
            assertEquals("+2 h 33 min without tolls or motorways", routeAvoidCostLine(c1.directions.value!!, avoidRoute))
            assertTrue(baselineCalls.isEmpty())

            // Turning avoids off clears the baseline cost, and switching to Bike clears it (and cancels in-flight fetches).
            currentVehicle = VehicleProfile.Default
            c1.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertNull(c1.directions.value?.avoidBaselineSeconds)

            currentVehicle = VehicleProfile(avoidTolls = true)
            c1.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertEquals(12_276.0, c1.directions.value?.avoidBaselineSeconds)
            c1.selectMode(TravelMode.Bike)
            advanceUntilIdle()
            assertNull(c1.directions.value?.avoidBaselineSeconds)

            // 2. Starting directly with avoids ON + >3.5 t motorhome runs trace first, then baseline off-blocking.
            traceOrder.clear()
            val pendingTrace = CompletableDeferred<Unit>()
            traceGate = pendingTrace
            val motorhomeTolls =
                VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, weightTonnes = 4.2, avoidTolls = true)
            var active2 = motorhomeTolls
            val c2 =
                DirectionsController(
                    routing,
                    this,
                    health = health,
                    timeSource = testScheduler.timeSource,
                    vehicle = { active2 },
                    work = dispatcher,
                )
            c2.start("osm:node/1", kunsthaus, here)
            runCurrent()
            val pending = c2.directions.value!!
            assertIs<RouteStatus.Found>(pending.status)
            assertTrue(pending.tollsPending)
            assertNull(pending.avoidBaselineSeconds)
            assertNull(routeAvoidCostLine(pending, avoidRoute))

            traceGate = null
            pendingTrace.complete(Unit)
            baselineGate.complete(Unit)
            advanceUntilIdle()
            val settled = c2.directions.value!!
            assertEquals(listOf("trace", "baseline"), traceOrder)
            assertEquals(
                listOf(listOf(here, kunsthaus) to VehicleProfile(heightMeters = 3.2, weightTonnes = 4.2)),
                baselineCalls,
            )
            assertEquals(setOf("CH"), settled.routeCountries)
            assertEquals(12_276.0, settled.avoidBaselineSeconds)
            assertEquals("+2 h 33 min without tolls", routeAvoidCostLine(settled, avoidRoute))

            // 3. Starting guidance cancels in-flight baseline without polluting Routing health; ending guidance resumes it,
            // switching to Bike cancels an in-flight baseline, and failed baseline never trips health.
            baselineCalls.clear()
            baselineGate = CompletableDeferred()
            active2 = VehicleProfile(avoidFerries = true)
            c2.onVehicleChanged(active2)
            runCurrent()
            c2.startGuidance(here)
            runCurrent()
            baselineGate.complete(Unit)
            advanceUntilIdle()
            assertNull(c2.directions.value?.avoidBaselineSeconds)

            baselineGate = CompletableDeferred()
            c2.endGuidance()
            runCurrent()
            baselineGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(12_276.0, c2.directions.value?.avoidBaselineSeconds)

            baselineCalls.clear()
            baselineGate = CompletableDeferred()
            active2 = VehicleProfile(avoidTolls = true, avoidFerries = true)
            c2.onVehicleChanged(active2)
            runCurrent()
            c2.selectMode(TravelMode.Bike)
            runCurrent()
            baselineGate.complete(Unit)
            advanceUntilIdle()
            assertNull(c2.directions.value?.avoidBaselineSeconds)
            assertTrue(baselineCalls.isEmpty())
            c2.selectMode(TravelMode.Car)
            advanceUntilIdle()

            baselineAnswer = RouteAnswer.Unreachable
            active2 = VehicleProfile(widthMeters = 2.4, avoidMotorways = true)
            c2.onVehicleChanged(active2)
            advanceUntilIdle()
            assertEquals(emptySet(), health.missing.value)
            assertNull(c2.directions.value?.avoidBaselineSeconds)
        }

    @Test
    fun optimizeStopsUpdatesAvoidBaselineForReorderedStops() =
        runTest {
            val stopA = RouteStop("osm:node/10", GeoPoint(47.3750, 8.5420), "A")
            val stopB = RouteStop("osm:node/11", GeoPoint(47.3725, 8.5450), "B")
            val stopC = RouteStop("osm:node/12", GeoPoint(47.3715, 8.5470), "C")
            val optRoute = route.copy(seconds = 3_600.0)
            val seenBaselinePoints = ArrayList<List<GeoPoint>>()
            val routing =
                object : Routing, VehicleRouting, OptimizedRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(optRoute, "s")

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer = RouteAnswer.Found(optRoute, "s")

                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): OptimizedRouteAnswer = OptimizedRouteAnswer.Found(optRoute, listOf(2, 0, 1), "s")

                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): OptimizedRouteAnswer = optimizeRoute(points, mode, VehicleProfile.Default)

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer {
                        seenBaselinePoints += points
                        return RouteAnswer.Found(optRoute.copy(seconds = 2_400.0), "s")
                    }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { VehicleProfile(avoidTolls = true) },
                )
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stopA, stopB, stopC))
            advanceUntilIdle()
            seenBaselinePoints.clear()

            c.optimizeStops()
            advanceUntilIdle()
            val expectedOrder = listOf(here, stopC.point, stopA.point, stopB.point, kunsthaus)
            assertEquals(listOf(expectedOrder), seenBaselinePoints)
            assertEquals(2_400.0, c.directions.value?.avoidBaselineSeconds)
            assertEquals("+20 min without tolls", routeAvoidCostLine(c.directions.value!!, optRoute))
        }

    @Test
    fun endGuidanceRequestsAvoidBaselineWithShownRoutesPointsAfterStopReached() =
        runTest {
            val stop1 = RouteStop("osm:node/21", GeoPoint(47.3750, 8.5420), "Stop 1")
            val stop2 = RouteStop("osm:node/22", GeoPoint(47.3725, 8.5450), "Stop 2")
            val fullPoints = listOf(here, stop1.point, stop2.point, kunsthaus)
            val fullRoute =
                Route(
                    points = fullPoints,
                    seconds = 2_400.0,
                    meters = 20_000.0,
                    legs =
                        listOf(
                            RouteLeg(seconds = 600.0, meters = 5_000.0, stepRange = 0 until 0, endPointIndex = 1),
                            RouteLeg(seconds = 900.0, meters = 7_500.0, stepRange = 0 until 0, endPointIndex = 2),
                            RouteLeg(seconds = 900.0, meters = 7_500.0, stepRange = 0 until 0, endPointIndex = 3),
                        ),
                )
            val baselineGate = CompletableDeferred<Unit>()
            val baselinePoints = ArrayList<List<GeoPoint>>()
            val routing =
                object : Routing, VehicleRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(fullRoute, "https://v1.test")

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer = RouteAnswer.Found(fullRoute, "https://v1.test")

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer {
                        baselineGate.await()
                        baselinePoints += points
                        return RouteAnswer.Found(fullRoute.copy(seconds = 1_800.0), "https://v1.test")
                    }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { VehicleProfile(avoidTolls = true) },
                )
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2))
            runCurrent()
            // Start guidance before the initial baseline settles, reach Stop 1 without rerouting, then end guidance.
            c.startGuidance(here)
            c.guide(stop1.point)
            assertEquals(1, c.directions.value?.reachedStops)

            c.endGuidance()
            baselineGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(fullPoints), baselinePoints)
            assertEquals<Double?>(1_800.0, c.directions.value?.avoidBaselineSeconds)
        }

    @Test
    fun endGuidanceAfterGuidedRerouteRequestsBaselineWithReroutedPoints() =
        runTest {
            val stop1 = RouteStop("osm:node/21", GeoPoint(47.3750, 8.5420), "Stop 1")
            val stop2 = RouteStop("osm:node/22", GeoPoint(47.3725, 8.5450), "Stop 2")
            val initialPoints = listOf(here, stop1.point, stop2.point, kunsthaus)
            val initialRoute =
                Route(
                    points = initialPoints,
                    seconds = 2_400.0,
                    meters = 20_000.0,
                    legs =
                        listOf(
                            RouteLeg(seconds = 600.0, meters = 5_000.0, stepRange = 0 until 0, endPointIndex = 1),
                            RouteLeg(seconds = 900.0, meters = 7_500.0, stepRange = 0 until 0, endPointIndex = 2),
                            RouteLeg(seconds = 900.0, meters = 7_500.0, stepRange = 0 until 0, endPointIndex = 3),
                        ),
                )
            val rerouteOrigin = GeoPoint(47.3760, 8.5410)
            val reroutedPoints = listOf(rerouteOrigin, stop2.point, kunsthaus)
            val reroutedRoute =
                Route(
                    points = reroutedPoints,
                    seconds = 1_800.0,
                    meters = 15_000.0,
                    legs =
                        listOf(
                            RouteLeg(seconds = 900.0, meters = 7_500.0, stepRange = 0 until 0, endPointIndex = 1),
                            RouteLeg(seconds = 900.0, meters = 7_500.0, stepRange = 0 until 0, endPointIndex = 2),
                        ),
                )
            val baselinePoints = ArrayList<List<GeoPoint>>()
            val routing =
                object : Routing, VehicleRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = route(points, mode, VehicleProfile.Default)

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer =
                        if (points == initialPoints) {
                            RouteAnswer.Found(initialRoute, "https://v1.test")
                        } else {
                            RouteAnswer.Found(reroutedRoute, "https://v1.test")
                        }

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer {
                        baselinePoints += points
                        val secs = if (points == initialPoints) 1_900.0 else 1_200.0
                        return RouteAnswer.Found(reroutedRoute.copy(seconds = secs), "https://v1.test")
                    }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { VehicleProfile(avoidTolls = true) },
                )
            c.start("osm:node/1", kunsthaus, here, stops = listOf(stop1, stop2))
            advanceUntilIdle()
            assertEquals(listOf(initialPoints), baselinePoints)
            baselinePoints.clear()

            c.startGuidance(here)
            c.guide(stop1.point)
            assertEquals(1, c.directions.value?.reachedStops)
            c.routeAgainFrom(rerouteOrigin)
            advanceUntilIdle()
            assertNull(c.directions.value?.avoidBaselineSeconds)

            // Reach Stop 2 along the rerouted route, then end guidance: baseline must match the rerouted route's points.
            c.guide(stop2.point)
            assertEquals(1, c.directions.value?.reachedStops)
            c.endGuidance()
            advanceUntilIdle()
            assertEquals(listOf(reroutedPoints), baselinePoints)
            assertEquals<Double?>(1_200.0, c.directions.value?.avoidBaselineSeconds)
        }

    @Test
    fun avoidBaselineCacheIsolatesDifferentRoutingServers() =
        runTest {
            var currentVehicle = VehicleProfile.Default
            var activeServer = "https://v1.test"
            var baselineServerOverride: String? = null
            val baselineCalls = ArrayList<Pair<String?, List<GeoPoint>>>()
            val routing =
                object : Routing, VehicleRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = route(points, mode, VehicleProfile.Default)

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        val seconds =
                            when (activeServer) {
                                "https://v1.test" -> if (vehicle.hasAvoids) 3_600.0 else 1_800.0
                                else -> if (vehicle.hasAvoids) 4_200.0 else 3_000.0
                            }
                        return RouteAnswer.Found(route.copy(seconds = seconds), activeServer)
                    }

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer {
                        baselineCalls += preferredServer to points
                        val answerServer = baselineServerOverride ?: preferredServer ?: activeServer
                        val seconds = if (answerServer == "https://v1.test") 1_800.0 else 3_000.0
                        return RouteAnswer.Found(route.copy(seconds = seconds), answerServer)
                    }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { currentVehicle },
                )
            // Un-avoided route on server 1 caches baseline 1_800.0 for server 1.
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()

            // Switch to server 2 and turn on avoidTolls: must NOT reuse server 1's cached baseline.
            activeServer = "https://v2.test"
            currentVehicle = VehicleProfile(avoidTolls = true)
            c.onVehicleChanged(currentVehicle)
            advanceUntilIdle()

            assertEquals<Double?>(3_000.0, c.directions.value?.avoidBaselineSeconds)
            assertEquals(listOf<Pair<String?, List<GeoPoint>>>("https://v2.test" to listOf(here, kunsthaus)), baselineCalls)

            // If baseline falls over to a different server than the avoid route's server, do not compare across servers.
            activeServer = "https://v3.test"
            baselineServerOverride = "https://v1.test"
            currentVehicle = VehicleProfile(avoidMotorways = true)
            c.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertNull(c.directions.value?.avoidBaselineSeconds)
        }

    @Test
    fun avoidBaselineIsNotRequestedWhenRouteKeepsAvoidedTollFerryMotorwayOrTolledCountry() =
        runTest {
            var currentVehicle = VehicleProfile(avoidTolls = true)
            var currentRoute = route.copy(seconds = 3_600.0, hasToll = true)
            var traceJson =
                """{"units":"kilometers","admins":[{"country_code":"CH"}],""" +
                    """"edges":[{"toll":false,"length":1.4,"begin_shape_index":0,"end_shape_index":1,"end_node":{"admin_index":0}}]}"""
            val traceCalls = ArrayList<String>()
            val baselineCalls = ArrayList<List<GeoPoint>>()
            val routing =
                object : Routing, VehicleRouting, TollTraceRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = route(points, mode, VehicleProfile.Default)

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer = RouteAnswer.Found(currentRoute, "https://v1.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String? {
                        traceCalls += encodedPolyline
                        return traceJson
                    }

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer {
                        baselineCalls += points
                        return RouteAnswer.Found(currentRoute.copy(seconds = 2_400.0), "https://v1.test")
                    }
                }
            val dispatcher = kotlin.coroutines.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { currentVehicle },
                    work = dispatcher,
                )

            // 1. hasToll with avoidTolls skips baseline immediately.
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())
            assertNull(c.directions.value?.avoidBaselineSeconds)

            // 2. Heavy vehicle trace finishes with a tolled country while route.hasToll == false: skips baseline after trace.
            traceCalls.clear()
            currentRoute = route.copy(seconds = 3_600.0, hasToll = false)
            traceJson =
                """{"units":"kilometers","admins":[{"country_code":"CH"}],""" +
                """"edges":[{"toll":true,"length":1.4,"begin_shape_index":0,"end_shape_index":1,"end_node":{"admin_index":0}}]}"""
            currentVehicle = VehicleProfile(weightTonnes = 4.2, avoidTolls = true)
            c.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertEquals(1, traceCalls.size)
            assertEquals(setOf("CH"), c.directions.value?.tolledCountries)
            assertTrue(baselineCalls.isEmpty())
            assertNull(c.directions.value?.avoidBaselineSeconds)

            // 3. Ending guidance after a tolled-country trace still skips baseline.
            c.startGuidance(here)
            c.endGuidance()
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())

            // 4. Ferry flag and Turn.Ferry step with avoidFerries skip baseline.
            currentRoute = route.copy(seconds = 3_600.0, hasFerry = true)
            currentVehicle = VehicleProfile(avoidFerries = true)
            c.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())

            currentRoute =
                route.copy(
                    seconds = 3_600.0,
                    hasFerry = false,
                    steps = listOf(RouteStep("Board ferry", Turn.Ferry, 1_000.0, here)),
                )
            c.start("osm:node/2", kunsthaus, here)
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())

            // 5. Highway flag with avoidMotorways skips baseline, including after endGuidance.
            currentRoute = route.copy(seconds = 3_600.0, hasHighway = true)
            currentVehicle = VehicleProfile(avoidMotorways = true)
            c.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())

            c.startGuidance(here)
            c.endGuidance()
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())

            // 6. Cached baseline is cleared when an avoided feature or tolled country remains on the route.
            val cachedPlace = "osm:node/4"
            currentRoute = route.copy(seconds = 2_400.0, hasToll = false, hasFerry = false, hasHighway = false)
            currentVehicle = VehicleProfile(weightTonnes = 4.2)
            c.start(cachedPlace, kunsthaus, here)
            advanceUntilIdle()
            baselineCalls.clear()

            // Route has hasToll = true: applyCarRouteExtras and endGuidance drop the cached baseline without querying.
            currentRoute = route.copy(seconds = 3_600.0, hasToll = true)
            currentVehicle = VehicleProfile(weightTonnes = 4.2, avoidTolls = true)
            c.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())
            assertNull(c.directions.value?.avoidBaselineSeconds)
            c.startGuidance(here)
            c.endGuidance()
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())
            assertNull(c.directions.value?.avoidBaselineSeconds)

            // Route has hasToll = false, then trace finds CH tolledCountries: launchTollTrace + endGuidance clear cached baseline.
            currentRoute = route.copy(seconds = 3_600.0, hasToll = false)
            traceJson =
                """{"units":"kilometers","admins":[{"country_code":"CH"}],""" +
                """"edges":[{"toll":true,"length":1.4,"begin_shape_index":0,"end_shape_index":1,"end_node":{"admin_index":0}}]}"""
            c.start(cachedPlace, kunsthaus, here)
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())
            assertEquals(setOf("CH"), c.directions.value?.tolledCountries)
            assertNull(c.directions.value?.avoidBaselineSeconds)
            c.startGuidance(here)
            c.endGuidance()
            advanceUntilIdle()
            assertTrue(baselineCalls.isEmpty())
            assertNull(c.directions.value?.avoidBaselineSeconds)

            // 7. When avoided features are absent, baseline still runs.
            currentVehicle = VehicleProfile(avoidTolls = true)
            currentRoute = route.copy(seconds = 3_600.0, hasToll = false, hasFerry = false, hasHighway = false)
            c.start("osm:node/3", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(1, baselineCalls.size)
            assertEquals(2_400.0, c.directions.value?.avoidBaselineSeconds)
        }

    @Test
    fun selectingAlternativeUpdatesRouteStepsTollsAvoidCostAndGuidanceWithoutReroutingBack() =
        runTest {
            val midA = GeoPoint(47.3750, 8.5500)
            val midB = GeoPoint(47.3700, 8.5320)
            val routeA =
                Route(
                    points = listOf(here, midA, kunsthaus),
                    seconds = 1_800.0,
                    meters = 10_000.0,
                    steps = listOf(RouteStep("Take North Ave.", Turn.Depart, 10_000.0, here, 0)),
                    hasToll = true,
                    hasHighway = true,
                    hasHighwayKnown = true,
                )
            val routeB =
                Route(
                    points = listOf(here, midB, kunsthaus),
                    seconds = 2_400.0,
                    meters = 12_000.0,
                    steps = listOf(RouteStep("Take South Rd.", Turn.Depart, 12_000.0, here, 0)),
                    hasToll = false,
                    hasHighway = false,
                    hasHighwayKnown = true,
                )
            val rerouted =
                Route(
                    points = listOf(midB, kunsthaus),
                    seconds = 1_200.0,
                    meters = 6_000.0,
                    steps = listOf(RouteStep("Continue on South Rd.", Turn.Straight, 6_000.0, midB, 0)),
                )
            var currentVehicle = VehicleProfile(avoidTolls = true)
            var traceCalls = 0
            var rerouteCount = 0
            val routing =
                object : Routing, VehicleRouting, AlternativeRouting, TollTraceRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = route(points, mode, VehicleProfile.Default)

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        rerouteCount += 1
                        return RouteAnswer.Found(rerouted, "https://v.test")
                    }

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(routeA, "https://v.test", alternatives = listOf(routeB))

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String {
                        traceCalls += 1
                        return """{"units":"kilometers","admins":[{"country_code":"FR"}],""" +
                            """"edges":[{"toll":true,"length":2.0,"begin_shape_index":0,"end_shape_index":2,""" +
                            """"end_node":{"admin_index":0}}]}"""
                    }

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer = RouteAnswer.Found(routeA.copy(seconds = 1_500.0), "https://v.test")
                }

            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { currentVehicle },
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                )
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()

            val initial = assertIs<RouteStatus.Found>(c.directions.value?.status)
            assertEquals(routeA, initial.route)
            assertEquals(listOf(routeA, routeB), initial.routes)
            assertEquals(0, initial.selectedIndex)
            assertEquals(1, traceCalls)
            assertEquals(
                listOf("Take North Ave."),
                c.directions.value
                    ?.steps
                    ?.map { it.instruction },
            )
            assertEquals(setOf("FR"), c.directions.value?.tolledCountries)

            c.showStep(0)
            assertEquals(0, c.directions.value?.shownStep)

            // Pick alternative B: summary, steps, tolls, and avoid cost update, routeFitted stays true, step clears.
            c.selectAlternative(1)
            advanceUntilIdle()
            val picked = assertIs<RouteStatus.Found>(c.directions.value?.status)
            assertEquals(routeB, picked.route)
            assertEquals(1, picked.selectedIndex)
            assertEquals(true, c.directions.value?.routeFitted)
            assertNull(c.directions.value?.shownStep)
            assertEquals(
                listOf("Take South Rd."),
                c.directions.value
                    ?.steps
                    ?.map { it.instruction },
            )
            assertEquals(emptySet(), c.directions.value?.tolledCountries)
            assertEquals("+15 min without tolls", routeAvoidCostLine(c.directions.value!!, picked.route))

            // Switching back to A hits the toll geo and tunnel caches without another /trace_attributes request.
            // Picking B earlier traced B once for tunnels (traceCalls == 2).
            c.selectAlternative(0)
            advanceUntilIdle()
            assertEquals(2, traceCalls)
            assertEquals(setOf("FR"), c.directions.value?.tolledCountries)

            // Pick B again, start guidance on it, and trigger an off-route reroute: stays on B/rerouted, never jumps to A.
            c.selectAlternative(1)
            advanceUntilIdle()
            c.startGuidance(here)
            assertEquals(routeB, (c.directions.value?.status as RouteStatus.Found).route)
            val far = GeoPoint(47.3600, 8.5100)
            c.guide(far, measuredAt = Instant.fromEpochSeconds(10))
            c.guide(far, measuredAt = Instant.fromEpochSeconds(20))
            advanceUntilIdle()
            assertEquals(1, rerouteCount)
            val afterReroute = assertIs<RouteStatus.Found>(c.directions.value?.status)
            assertEquals(rerouted, afterReroute.route)
            assertEquals(listOf(rerouted), afterReroute.routes)
        }

    @Test
    fun pickingSlowerAlternativeWithoutAvoidsDoesNotOverwriteAvoidBaseline() =
        runTest {
            val midA = GeoPoint(47.3750, 8.5500)
            val midB = GeoPoint(47.3700, 8.5320)
            val mainRoute =
                Route(
                    points = listOf(here, midA, kunsthaus),
                    seconds = 1_800.0,
                    meters = 10_000.0,
                    hasToll = true,
                )
            val slowerAlt =
                Route(
                    points = listOf(here, midB, kunsthaus),
                    seconds = 2_400.0,
                    meters = 12_000.0,
                    hasToll = false,
                )
            var currentVehicle = VehicleProfile.Default
            val routing =
                object : Routing, VehicleRouting, AlternativeRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = route(points, mode, VehicleProfile.Default)

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer = RouteAnswer.Found(slowerAlt, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer =
                        if (vehicle.avoidTolls) {
                            RouteAnswer.Found(slowerAlt, "https://v.test")
                        } else {
                            RouteAnswer.Found(mainRoute, "https://v.test", alternatives = listOf(slowerAlt))
                        }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    vehicle = { currentVehicle },
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                )

            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            c.selectAlternative(1)
            advanceUntilIdle()
            assertEquals(1, assertIs<RouteStatus.Found>(c.directions.value?.status).selectedIndex)

            currentVehicle = VehicleProfile(avoidTolls = true)
            c.onVehicleChanged(currentVehicle)
            advanceUntilIdle()
            val avoided = c.directions.value!!
            assertEquals(1_800.0, avoided.avoidBaselineSeconds)
            assertEquals("+10 min without tolls", routeAvoidCostLine(avoided, slowerAlt))
        }

    @Test
    fun alternativeOptionsComputeOnWorkDispatcherAndControllerDoesNotRefilterParserOutput() =
        runTest {
            val midA = GeoPoint(47.3750, 8.5500)
            val midB = GeoPoint(47.3700, 8.5320)
            val routeA = Route(listOf(here, midA, kunsthaus), seconds = 1_000.0, meters = 10_000.0)
            // Slow > 1.5x route returned directly by AlternativeRouting proves statusOf does not re-run filterRouteAlternatives.
            val routeB = Route(listOf(here, midB, kunsthaus), seconds = 2_000.0, meters = 12_000.0)
            val callerDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
            var workDispatches = 0
            val countingWork =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        workDispatches += 1
                        callerDispatcher.dispatch(context, block)
                    }
                }
            val routing =
                object : Routing, AlternativeRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(routeA, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(routeA, "https://v.test", alternatives = listOf(routeB))
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    work = countingWork,
                )

            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            val initial = assertIs<RouteStatus.Found>(c.directions.value?.status)
            assertEquals(listOf(routeA, routeB), initial.routes)
            assertEquals(1, initial.alternativeOptions.size)
            assertEquals(1, initial.alternativeOptions.single().routeIndex)
            val dispatchesAfterStart = workDispatches
            assertTrue(dispatchesAfterStart >= 1)

            c.selectAlternative(1)
            advanceUntilIdle()
            val picked = assertIs<RouteStatus.Found>(c.directions.value?.status)
            assertEquals(1, picked.selectedIndex)
            assertEquals(1, picked.alternativeOptions.size)
            assertEquals(0, picked.alternativeOptions.single().routeIndex)
            assertTrue(workDispatches > dispatchesAfterStart)
        }

    @Test
    fun rerouteCancelsRunningTollLookupWhenNewRouteNeedsNoneOrEndsWithNoRoute() =
        runTest {
            val pts = List(121) { i -> GeoPoint(45.0, 0.0 + i * 0.14) } // ~1,320 km -> 2 trace slices
            val tolledRoute =
                Route(
                    points = pts,
                    seconds = 40_000.0,
                    meters = 1_320_000.0,
                    steps =
                        listOf(
                            RouteStep("A1.", Turn.Depart, 1_320_000.0, pts.first(), shapeIndex = 0, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, pts.last(), shapeIndex = pts.lastIndex, toll = false),
                        ),
                    hasToll = true,
                )
            val tollFreeRoute =
                Route(
                    points = listOf(here, kunsthaus),
                    seconds = 600.0,
                    meters = 2_000.0,
                    hasToll = false,
                )
            var nextRouteAnswer: RouteAnswer = RouteAnswer.Found(tolledRoute, "https://v.test")
            var routeGate: CompletableDeferred<Unit>? = null
            var traceCalls = 0
            var tolledTraceCalls = 0
            var slice1Started = CompletableDeferred<Unit>()
            var slice1Gate = CompletableDeferred<Unit>()
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        routeGate?.await()
                        return nextRouteAnswer
                    }

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String {
                        traceCalls += 1
                        val decodedCount = decodePolyline6(encodedPolyline).size
                        if (decodedCount > 10) tolledTraceCalls += 1
                        if (tolledTraceCalls == 1 && nextRouteAnswer == RouteAnswer.Found(tolledRoute, "https://v.test")) {
                            slice1Started.complete(Unit)
                            slice1Gate.await()
                        }
                        val end = decodedCount - 1
                        return """{"units":"kilometers","admins":[{"country_code":"FR"}],""" +
                            """"edges":[{"toll":true,"length":500.0,"begin_shape_index":0,""" +
                            """"end_shape_index":$end,"end_node":{"admin_index":0}}]}"""
                    }
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                )

            // 1. Guidance ends while reroute is in flight and slice 1 completes BEFORE reroute answers:
            // endGuidance() cancels old tollJob immediately instead of requesting slice 2 while /route waits.
            c.start("osm:node/1", pts.last(), pts.first())
            runCurrent()
            slice1Started.await()
            assertEquals(1, tolledTraceCalls)
            assertTrue(c.directions.value?.tollsPending == true)

            c.startGuidance(pts.first())
            runCurrent()
            val pendingReroute = CompletableDeferred<Unit>()
            routeGate = pendingReroute
            nextRouteAnswer = RouteAnswer.NoRoute(NoRouteReason.NoRoadNear)
            c.routeAgainFrom(GeoPoint(45.1, 1.0))
            runCurrent()

            c.endGuidance()
            runCurrent()
            assertEquals(false, c.directions.value?.tollsPending)
            slice1Gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, tolledTraceCalls, "endGuidance() while rerouting should cancel old tollJob before /route completes")

            routeGate = null
            pendingReroute.complete(Unit)
            advanceUntilIdle()

            assertIs<RouteStatus.NoRoute>(c.directions.value?.status)
            assertEquals(1, tolledTraceCalls, "Old tollJob should remain cancelled after non-guiding reroute failure")

            // 2. Guiding reroute succeeds with a toll-free route: old tollJob slice 2 must be cancelled.
            traceCalls = 0
            tolledTraceCalls = 0
            slice1Started = CompletableDeferred()
            slice1Gate = CompletableDeferred()
            nextRouteAnswer = RouteAnswer.Found(tolledRoute, "https://v.test")
            c.start("osm:node/1", pts.last(), pts.first())
            runCurrent()
            slice1Started.await()
            assertEquals(1, tolledTraceCalls)

            c.startGuidance(pts.first())
            runCurrent()
            nextRouteAnswer = RouteAnswer.Found(tollFreeRoute, "https://v.test")
            c.routeAgainFrom(here)
            runCurrent()
            slice1Gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(false, c.directions.value?.tollsPending)
            assertEquals(1, tolledTraceCalls, "Old tollJob should be cancelled when rerouted to a toll-free route")

            // 3. Stop change during guidance (addNextStop) that yields a toll-free route cancels old tollJob.
            traceCalls = 0
            tolledTraceCalls = 0
            slice1Started = CompletableDeferred()
            slice1Gate = CompletableDeferred()
            nextRouteAnswer = RouteAnswer.Found(tolledRoute, "https://v.test")
            c.start("osm:node/1", pts.last(), pts.first())
            runCurrent()
            slice1Started.await()
            assertEquals(1, tolledTraceCalls)

            c.startGuidance(pts.first())
            runCurrent()
            nextRouteAnswer = RouteAnswer.Found(tollFreeRoute, "https://v.test")
            c.addNextStop(RouteStop("osm:node/99", GeoPoint(47.3720, 8.5450), "Detour"))
            runCurrent()
            slice1Gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(false, c.directions.value?.tollsPending)
            assertEquals(1, tolledTraceCalls, "Old tollJob should be cancelled when guided stop edit produces a toll-free route")
        }

    @Test
    fun detourSecondsFromMeasuresEachCandidateOnTheLegItLiesOn() =
        runTest {
            // 445 km route due north along 8° E: stop at 316.9 km splits the 303..333 km evening stretch.
            val line = (0..80).map { GeoPoint(46.0 + it * 0.05, 8.0) }
            val along = cumulativeMeters(line)
            val stopIdx = 57 // ~316.9 km
            val stop1 = RouteStop("osm:node/10", line[stopIdx], "Daytime Stop")
            val routing =
                FakeMatrixRouting(
                    Route(
                        line,
                        seconds = 14_400.0,
                        meters = along.last(),
                        legs =
                            listOf(
                                RouteLeg(10_000.0, along[stopIdx], endPointIndex = stopIdx),
                                RouteLeg(4_400.0, along.last() - along[stopIdx], endPointIndex = line.lastIndex),
                            ),
                    ),
                )
            val c = controller(routing)
            c.start("osm:node/1", line.last(), line.first())
            advanceUntilIdle()
            c.addStop(stop1)
            advanceUntilIdle()
            c.startGuidance(line.first())

            val fromAlong = 303_000.0
            val beforeStop = GeoPoint(line[55].lat, line[55].lon + 0.002) // ~305.8 km (leg 0)
            val pastStop = GeoPoint(line[59].lat, line[59].lon + 0.002) // ~328.0 km (leg 1)
            val detours = c.detourSecondsFrom(listOf(beforeStop, pastStop), fromAlong)
            assertEquals(listOf<Double?>(60.0, 60.0), detours)
            assertEquals(2, routing.targets.size, "candidates on different legs must be measured separately")

            // Group 0 (beforeStop): origin = 303 km, target = stop1 (316.9 km, within 15 km rejoin).
            assertEquals(listOf(beforeStop), routing.askedCandidates[0])
            assertEquals(fromAlong, projectOnLine(line, routing.origins[0]).alongMeters, 50.0)
            assertEquals(along[stopIdx], projectOnLine(line, routing.targets[0]).alongMeters, 50.0)

            // Group 1 (pastStop): origin = stop1 (316.9 km), target = pastStop + 15 km (~343 km), never stop1.
            assertEquals(listOf(pastStop), routing.askedCandidates[1])
            assertEquals(along[stopIdx], projectOnLine(line, routing.origins[1]).alongMeters, 50.0)
            assertEquals(
                projectOnLine(line, pastStop).alongMeters + DETOUR_REJOIN_METERS,
                projectOnLine(line, routing.targets[1]).alongMeters,
                50.0,
            )
        }

    @Test
    fun addNextStopWithAfterAlongMetersInsertsAfterEarlierStopsAndKeepsOrdinaryFirst() =
        runTest {
            val p0 = GeoPoint(46.0, 8.0)
            val p1 = GeoPoint(47.0, 8.0) // ~111 km
            val p2 = GeoPoint(48.8, 8.0) // ~311 km
            val p3 = GeoPoint(49.5, 8.0) // ~389 km
            val p4 = GeoPoint(50.0, 8.0) // ~445 km
            val line = listOf(p0, p1, p2, p3, p4)
            val along = cumulativeMeters(line)
            val routeWithStops =
                Route(
                    line,
                    seconds = 14_400.0,
                    meters = along.last(),
                    legs =
                        listOf(
                            RouteLeg(3_600.0, along[1], endPointIndex = 1),
                            RouteLeg(9_000.0, along[3] - along[1], endPointIndex = 3),
                            RouteLeg(1_800.0, along[4] - along[3], endPointIndex = 4),
                        ),
                )
            val stop100 = RouteStop("osm:node/10", p1, "Daytime Stop")
            val stop400 = RouteStop("osm:node/40", p3, "Late Stop")
            val routing = FakeRouting { RouteAnswer.Found(routeWithStops, "https://v.test") }
            val c = controller(routing)
            c.start("osm:node/1", p4, p0)
            advanceUntilIdle()
            c.addStop(stop100)
            advanceUntilIdle()
            c.addStop(stop400)
            advanceUntilIdle()
            c.startGuidance(p0)

            val camp = RouteStop("osm:node/20", p2, "Camp 20:00")
            c.addNextStop(
                camp,
                insertAfterEarlierStops = true,
                routeAlongMeters = along[2],
                searchedRoute = routeWithStops,
            )
            advanceUntilIdle()
            assertEquals(
                listOf("Daytime Stop", "Camp 20:00", "Late Stop"),
                c.directions.value
                    ?.stops
                    ?.map { it.name },
            )
            assertEquals(
                "Added Camp 20:00 after Daytime Stop.",
                c.directions.value
                    ?.announcement
                    ?.text,
            )

            // Ordinary along-route pick (insertAfterEarlierStops = false) still prepends in front of all stops.
            val coffee = RouteStop("osm:node/5", GeoPoint(46.2, 8.0), "Coffee")
            c.addNextStop(coffee)
            advanceUntilIdle()
            assertEquals(
                listOf("Coffee", "Daytime Stop", "Camp 20:00", "Late Stop"),
                c.directions.value
                    ?.stops
                    ?.map { it.name },
            )
            assertEquals(
                "Added Coffee as your next stop.",
                c.directions.value
                    ?.announcement
                    ?.text,
            )
        }

    @Test
    fun addNextStopNearEveningKeepsPlaceBeforeCloserStopAfterDrivingAndProjectsOnNewRoute() =
        runTest {
            val p0 = GeoPoint(46.0, 8.0) // 0 km
            val pos50 = GeoPoint(46.45, 8.0) // ~50 km
            val pos60 = GeoPoint(46.54, 8.0) // ~60 km
            val pCamp = GeoPoint(49.4, 8.0) // ~378 km
            val pLateStop = GeoPoint(49.45, 8.0) // ~383.6 km (5.6 km past pCamp)
            val pDest = GeoPoint(50.0, 8.0) // ~444.8 km
            val line = listOf(p0, pCamp, pLateStop, pDest)
            val along = cumulativeMeters(line)
            val routeWithStop =
                Route(
                    line,
                    seconds = 14_400.0,
                    meters = along.last(),
                    legs =
                        listOf(
                            RouteLeg(12_420.0, along[2], endPointIndex = 2),
                            RouteLeg(1_980.0, along[3] - along[2], endPointIndex = 3),
                        ),
                )
            val lateStop = RouteStop("osm:node/40", pLateStop, "Late Stop")
            var activeRoute = routeWithStop
            val routing = FakeRouting { RouteAnswer.Found(activeRoute, "https://v.test") }
            val c = controller(routing)
            c.start("osm:node/1", pDest, p0)
            advanceUntilIdle()
            c.addStop(lateStop)
            advanceUntilIdle()
            c.startGuidance(p0)

            // Search happened at 50 km, then the driver kept driving 10 km to 60 km before tapping Add stop.
            val campRouteAlongAtSearch = along[1]
            c.guide(pos60)
            val camp = RouteStop("osm:node/20", pCamp, "Camp 20:00")
            c.addNextStop(
                camp,
                insertAfterEarlierStops = true,
                routeAlongMeters = campRouteAlongAtSearch,
                searchedRoute = routeWithStop,
            )
            advanceUntilIdle()
            assertEquals(
                listOf("Camp 20:00", "Late Stop"),
                c.directions.value
                    ?.stops
                    ?.map { it.name },
            )

            // Now reset to [lateStop], recalculate the route from pos50 (shifting all route-start distances by -50 km),
            // and pick using the stale routeAlongMeters from routeWithStop: must project onto the new route instead.
            val c2 = controller(FakeRouting { RouteAnswer.Found(activeRoute, "https://v.test") })
            c2.start("osm:node/1", pDest, p0)
            advanceUntilIdle()
            c2.addStop(lateStop)
            advanceUntilIdle()
            c2.startGuidance(p0)

            val reroutedLine = listOf(pos50, pCamp, pLateStop, pDest)
            val reroutedAlong = cumulativeMeters(reroutedLine)
            activeRoute =
                Route(
                    reroutedLine,
                    seconds = 12_780.0,
                    meters = reroutedAlong.last(),
                    legs =
                        listOf(
                            RouteLeg(10_800.0, reroutedAlong[2], endPointIndex = 2),
                            RouteLeg(1_980.0, reroutedAlong[3] - reroutedAlong[2], endPointIndex = 3),
                        ),
                )
            c2.routeAgainFrom(pos50)
            advanceUntilIdle()
            assertEquals(activeRoute, (c2.directions.value?.status as? RouteStatus.Found)?.route)

            // On activeRoute, Late Stop is at ~333.6 km, whereas stale routeWithStop's campRouteAlongAtSearch is ~378 km.
            // Detecting searchedRoute != activeRoute avoids inserting Camp 20:00 after Late Stop.
            c2.addNextStop(
                camp,
                insertAfterEarlierStops = true,
                routeAlongMeters = campRouteAlongAtSearch,
                searchedRoute = routeWithStop,
            )
            advanceUntilIdle()
            assertEquals(
                listOf("Camp 20:00", "Late Stop"),
                c2.directions.value
                    ?.stops
                    ?.map { it.name },
            )
        }

    @Test
    fun endGuidanceForgetsSpokenPromptsSoSameRouteSpeaksAgain() =
        runTest {
            val pts = listOf(GeoPoint(47.3769, 8.5417), GeoPoint(47.3755, 8.5425), GeoPoint(47.3702, 8.5450))
            val route =
                Route(
                    seconds = 120.0,
                    meters = 1000.0,
                    points = pts,
                    steps =
                        listOf(
                            RouteStep("Drive south.", Turn.Depart, 200.0, pts[0], shapeIndex = 0, seconds = 30.0),
                            RouteStep("Turn right.", Turn.Right, 800.0, pts[1], shapeIndex = 1, seconds = 90.0),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, pts[2], shapeIndex = 2, seconds = 0.0),
                        ),
                )
            val c = DirectionsController(Routing { _, _ -> RouteAnswer.Found(route, "s") }, backgroundScope)
            c.start("osm:node/1", pts.last(), pts.first())
            runCurrent()

            c.startGuidance(pts.first())
            val firstSpoken = c.voicePrompts.next(c.directions.value!!)
            assertEquals("Drive south.", firstSpoken)

            // Simulates GuidanceService ACTION_END cancelling collection before guiding=false is collected.
            c.endGuidance()
            c.startGuidance(pts.first())
            val restartedSpoken = c.voicePrompts.next(c.directions.value!!)
            assertEquals("Drive south.", restartedSpoken)
        }

    @Test
    fun emissionZoneCheckFinishingAfterStartGuidanceKeepsGuidanceActive() =
        runTest {
            val pts = listOf(GeoPoint(47.3769, 8.5417), GeoPoint(47.3755, 8.5425), GeoPoint(47.3702, 8.5450))
            val route =
                Route(
                    seconds = 120.0,
                    meters = 1000.0,
                    points = pts,
                    steps =
                        listOf(
                            RouteStep("Drive south.", Turn.Depart, 200.0, pts[0], shapeIndex = 0, seconds = 30.0),
                            RouteStep("Turn right.", Turn.Right, 800.0, pts[1], shapeIndex = 1, seconds = 90.0),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, pts[2], shapeIndex = 2, seconds = 0.0),
                        ),
                )
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val c =
                DirectionsController(
                    routing = Routing { _, _ -> RouteAnswer.Found(route, "s") },
                    scope = backgroundScope,
                    work = StandardTestDispatcher(testScheduler),
                    emissionZonesProvider = {
                        gate.await()
                        emptyList()
                    },
                )
            c.start("osm:node/1", pts.last(), pts.first(), mode = TravelMode.Car)
            runCurrent()

            c.startGuidance(pts.first())
            assertTrue(c.directions.value?.guiding == true)

            gate.complete(Unit)
            runCurrent()

            assertTrue(c.directions.value?.guiding == true)
            assertEquals("Drive south.", c.voicePrompts.next(c.directions.value!!))
        }

    @Test
    fun addStopWithInsertAfterEarlierStopsPlacesPlannedStopInRouteOrder() =
        runTest {
            val p0 = GeoPoint(46.0, 8.0)
            val pEarly = GeoPoint(47.0, 8.0) // ~111 km
            val pCamp = GeoPoint(48.8, 8.0) // ~311 km
            val pLate = GeoPoint(49.5, 8.0) // ~389 km
            val pDest = GeoPoint(50.0, 8.0) // ~444.8 km
            val baseLine = listOf(p0, pEarly, pCamp, pLate, pDest)
            val along = cumulativeMeters(baseLine)
            val routeWithTwoStops =
                Route(
                    baseLine,
                    seconds = 14_400.0,
                    meters = along.last(),
                    legs =
                        listOf(
                            RouteLeg(3_600.0, along[1], endPointIndex = 1),
                            RouteLeg(9_000.0, along[3] - along[1], endPointIndex = 3),
                            RouteLeg(1_800.0, along[4] - along[3], endPointIndex = 4),
                        ),
                )
            val earlyStop = RouteStop("osm:node/10", pEarly, "Early Stop")
            val lateStop = RouteStop("osm:node/40", pLate, "Late Stop")
            val camp = RouteStop("osm:node/20", pCamp, "Camp 20:00")
            val extra = RouteStop("osm:node/50", GeoPoint(49.7, 8.0), "End Stop")
            val c = controller(FakeRouting { RouteAnswer.Found(routeWithTwoStops, "https://v.test") })
            c.start("osm:node/1", pDest, p0, stops = listOf(earlyStop, lateStop))
            advanceUntilIdle()

            c.addStop(
                camp,
                insertAfterEarlierStops = true,
                routeAlongMeters = along[2],
                searchedRoute = routeWithTwoStops,
            )
            advanceUntilIdle()
            assertEquals(listOf(earlyStop, camp, lateStop), c.directions.value?.stops)

            // Default addStop without insertAfterEarlierStops still appends at the end.
            c.addStop(extra)
            advanceUntilIdle()
            assertEquals(listOf(earlyStop, camp, lateStop, extra), c.directions.value?.stops)
        }

    @Test
    fun addStopWithInsertAfterEarlierStopsAfterEndGuidanceUsesZeroLegOffsetAndClampsReachedStops() =
        runTest {
            val p0 = GeoPoint(46.0, 8.0)
            val pStop1 = GeoPoint(47.0, 8.0)
            val pStop2 = GeoPoint(49.5, 8.0)
            val pDest = GeoPoint(50.0, 8.0)
            val line = listOf(p0, pStop1, pStop2, pDest)
            val along = cumulativeMeters(line)
            val found =
                Route(
                    line,
                    seconds = 14_400.0,
                    meters = along.last(),
                    legs =
                        listOf(
                            RouteLeg(3_600.0, along[1], endPointIndex = 1),
                            RouteLeg(9_000.0, along[2] - along[1], endPointIndex = 2),
                            RouteLeg(1_800.0, along[3] - along[2], endPointIndex = 3),
                        ),
                )
            val stop1 = RouteStop("osm:node/10", pStop1, "Stop 1")
            val stop2 = RouteStop("osm:node/20", pStop2, "Stop 2")
            val earlierStop = RouteStop("osm:node/5", GeoPoint(46.5, 8.0), "Before Stop 1")
            val routing = FakeRouting { RouteAnswer.Found(found, "https://v.test") }
            val c = controller(routing)
            c.start("osm:node/1", pDest, p0, stops = listOf(stop1, stop2))
            advanceUntilIdle()

            // Pass stop 1 during guidance (reachedStops -> 1), then tap End before planning again.
            c.startGuidance(p0)
            c.guide(GeoPoint(47.1, 8.0))
            assertEquals(1, c.directions.value?.reachedStops)
            c.endGuidance()
            assertEquals(1, c.directions.value?.reachedStops)

            val earlierAlong = projectOnLine(line, earlierStop.point).alongMeters
            c.addStop(
                earlierStop,
                insertAfterEarlierStops = true,
                routeAlongMeters = earlierAlong,
                searchedRoute = found,
            )
            advanceUntilIdle()

            val updated = assertNotNull(c.directions.value)
            assertEquals(listOf(earlierStop, stop1, stop2), updated.stops)
            assertEquals(0, updated.reachedStops)
            assertEquals(
                listOf(GeoPoint(47.1, 8.0), earlierStop.point, pStop1, pStop2, pDest),
                routing.askedPoints.last().first,
            )
        }

    @Test
    fun detourSecondsWhenNotGuidingUsesPlannedStartAndReversedEndWithoutPosition() =
        runTest {
            val chosenStart = GeoPoint(46.0, 8.0)
            val stalePosition = GeoPoint(47.37, 8.54)
            val destination = GeoPoint(50.0, 8.0)
            val forwardLine = (0..10).map { GeoPoint(46.0 + it * 0.4, 8.0) }
            val forwardRouting =
                FakeMatrixRouting(
                    Route(
                        forwardLine,
                        seconds = 14_400.0,
                        meters = cumulativeMeters(forwardLine).last(),
                    ),
                )
            val cForward = controller(forwardRouting)
            cForward.start("osm:node/99", destination, position = null)
            cForward.routeFrom(RouteStart("osm:node/1", chosenStart, "Starttown"))
            advanceUntilIdle()
            assertNull(cForward.directions.value?.position)

            val candidate = GeoPoint(46.1, 8.01)
            assertEquals(listOf<Double?>(60.0), cForward.detourSeconds(listOf(candidate)))
            assertEquals(chosenStart, forwardRouting.origins.single())

            val reverseLine = forwardLine.reversed()
            val reverseRouting =
                FakeMatrixRouting(
                    Route(
                        reverseLine,
                        seconds = 14_400.0,
                        meters = cumulativeMeters(reverseLine).last(),
                    ),
                )
            val cReverse = controller(reverseRouting)
            cReverse.start("osm:node/99", destination, stalePosition, reversed = true)
            advanceUntilIdle()
            val reverseCandidate = GeoPoint(49.9, 8.01)
            assertEquals(listOf<Double?>(60.0), cReverse.detourSeconds(listOf(reverseCandidate)))
            assertEquals(destination, reverseRouting.origins.single())
        }

    @Test
    fun draggingThroughPointsAddsMovesRemovesUndoesAndKeepsOldRouteOnFailure() =
        runTest {
            val mid = GeoPoint(47.3740, 8.5440)
            val detourRoad = GeoPoint(47.3750, 8.5415)
            val offRoad = GeoPoint(47.3751, 8.5414)
            val movedRoad = GeoPoint(47.3730, 8.5470)
            val baseRoute = Route(listOf(here, mid, kunsthaus), seconds = 290.0, meters = 1401.0)
            val shapedRoute =
                Route(listOf(here, detourRoad, kunsthaus), seconds = 340.0, meters = 1620.0, hasHighway = false, hasHighwayKnown = true)
            val movedRoute = Route(listOf(here, movedRoad, kunsthaus), seconds = 360.0, meters = 1710.0)
            var activeVehicle = VehicleProfile()

            var nextAnswer: RouteAnswer = RouteAnswer.Found(baseRoute, "https://v.test")
            val askedWaypoints = ArrayList<List<RouteWaypoint>>()
            val askedBaseline = ArrayList<List<RouteWaypoint>>()
            val routing =
                object : Routing, WaypointRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = nextAnswer

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        askedWaypoints += waypoints
                        return nextAnswer
                    }

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer = RouteAnswer.Found(Route(listOf(here, kunsthaus), seconds = 250.0, meters = 1300.0), "https://v.test")

                    override suspend fun baselineRouteWaypoints(
                        waypoints: List<RouteWaypoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer {
                        askedBaseline += waypoints
                        return RouteAnswer.Found(Route(listOf(here, kunsthaus), seconds = 250.0, meters = 1300.0), "https://v.test")
                    }
                }
            val c = DirectionsController(routing, this, vehicle = { activeVehicle }, timeSource = testScheduler.timeSource)
            c.start("osm:node/1", kunsthaus, here)
            advanceUntilIdle()
            assertEquals(baseRoute, (c.directions.value?.status as? RouteStatus.Found)?.route)

            // 1. Add through point: asks routing with type="through", snaps echoed coords onto road line, allows Undo.
            nextAnswer = RouteAnswer.Found(shapedRoute, "https://v.test")
            lateinit var addOutcome: RouteDragEditOutcome
            c.addThroughPoint(offRoad) { addOutcome = it }
            advanceUntilIdle()
            val appliedAdd = assertIs<RouteDragEditOutcome.Applied>(addOutcome)
            assertEquals(
                listOf(RouteWaypoint(here), RouteWaypoint(offRoad, through = true), RouteWaypoint(kunsthaus)),
                askedWaypoints.single(),
            )
            val addedThrough =
                assertNotNull(
                    c.directions.value
                        ?.throughPoints
                        ?.single(),
                )
            assertEquals(0, addedThrough.legIndex)
            assertTrue(projectOnLine(shapedRoute.points, addedThrough.point).offMeters < 0.1)
            assertEquals(shapedRoute, (c.directions.value?.status as? RouteStatus.Found)?.route)

            // 2. Move existing through point.
            nextAnswer = RouteAnswer.Found(movedRoute, "https://v.test")
            lateinit var moveOutcome: RouteDragEditOutcome
            c.moveThroughPoint(0, movedRoad) { moveOutcome = it }
            advanceUntilIdle()
            val appliedMove = assertIs<RouteDragEditOutcome.Applied>(moveOutcome)
            assertEquals(listOf(RouteThroughPoint(movedRoad, legIndex = 0)), c.directions.value?.throughPoints)

            // 3. Failure (NoRoadNear / NotConnected / Unreachable) keeps old route and existing through points untouched!
            val beforeError = c.directions.value
            for (err in listOf(
                RouteAnswer.NoRoute(NoRouteReason.NoRoadNear),
                RouteAnswer.NoRoute(NoRouteReason.NotConnected),
                RouteAnswer.Unreachable,
            )) {
                nextAnswer = err
                lateinit var errOutcome: RouteDragEditOutcome
                c.addThroughPoint(GeoPoint(47.376, 8.546)) { errOutcome = it }
                advanceUntilIdle()
                val kept = assertIs<RouteDragEditOutcome.KeptPrevious>(errOutcome)
                assertTrue(kept.message.isNotBlank())
                assertEquals(beforeError?.status, c.directions.value?.status)
                assertEquals(beforeError?.throughPoints, c.directions.value?.throughPoints)
            }

            // 4. Undo restores instantaneously without calling routing again.
            val asksBeforeUndo = askedWaypoints.size
            c.restoreThroughEdit(appliedMove.snapshot)
            assertEquals(asksBeforeUndo, askedWaypoints.size)
            assertEquals(shapedRoute, (c.directions.value?.status as? RouteStatus.Found)?.route)
            c.restoreThroughEdit(appliedAdd.snapshot)
            assertEquals(baseRoute, (c.directions.value?.status as? RouteStatus.Found)?.route)
            assertEquals(emptyList(), c.directions.value?.throughPoints)

            // 5. Remove with Undo.
            nextAnswer = RouteAnswer.Found(shapedRoute, "https://v.test")
            c.addThroughPoint(offRoad) {}
            advanceUntilIdle()
            val addedAgain = c.directions.value?.throughPoints
            assertEquals(1, addedAgain?.size)
            nextAnswer = RouteAnswer.Found(baseRoute, "https://v.test")
            lateinit var removeOutcome: RouteDragEditOutcome
            c.removeThroughPoint(0) { removeOutcome = it }
            advanceUntilIdle()
            val appliedRemove = assertIs<RouteDragEditOutcome.Applied>(removeOutcome)
            assertEquals(emptyList(), c.directions.value?.throughPoints)
            c.restoreThroughEdit(appliedRemove.snapshot)
            assertEquals(addedAgain, c.directions.value?.throughPoints)

            // 6. Baseline avoids asks the exact same through waypoints when avoid options apply.
            nextAnswer = RouteAnswer.Found(shapedRoute, "https://v.test")
            activeVehicle = VehicleProfile(avoidMotorways = true)
            c.onVehicleChanged(activeVehicle)
            advanceUntilIdle()
            assertTrue(askedBaseline.any { w -> w.any { it.through } })
        }

    @Test
    fun throughPointsCapAtFiveSwapCorrectlyTrackPassedStateDuringGuidanceAndAreIgnoredInTransit() =
        runTest {
            val stop = RouteStop("osm:node/9", GeoPoint(47.3740, 8.5440), "Stop 1")
            val pts =
                listOf(
                    here,
                    GeoPoint(47.3768, 8.5410),
                    GeoPoint(47.3758, 8.5420),
                    GeoPoint(47.3748, 8.5430),
                    stop.point,
                    GeoPoint(47.3728, 8.5456),
                    GeoPoint(47.3718, 8.5468),
                    kunsthaus,
                )
            val twoLegRoute =
                Route(
                    points = pts,
                    seconds = 400.0,
                    meters = 1800.0,
                    legs =
                        listOf(
                            RouteLeg(200.0, 900.0, endPointIndex = 4),
                            RouteLeg(200.0, 900.0, endPointIndex = 7),
                        ),
                )
            val reversedTwoLegRoute =
                Route(
                    points = pts.reversed(),
                    seconds = 400.0,
                    meters = 1800.0,
                    legs =
                        listOf(
                            RouteLeg(200.0, 900.0, endPointIndex = 3),
                            RouteLeg(200.0, 900.0, endPointIndex = 7),
                        ),
                )
            val routing =
                object : Routing, WaypointRouting {
                    val calls = ArrayList<Pair<List<RouteWaypoint>, TravelMode>>()

                    private fun routeFor(start: GeoPoint) = if (start == kunsthaus) reversedTwoLegRoute else twoLegRoute

                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        calls += points.map { RouteWaypoint(it) } to mode
                        return RouteAnswer.Found(routeFor(points.first()), "https://v.test")
                    }

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        calls += waypoints to mode
                        return RouteAnswer.Found(routeFor(waypoints.first().point), "https://v.test")
                    }
                }
            val c = controller(routing)
            c.start(
                placeUri = "osm:node/1",
                place = kunsthaus,
                position = here,
                stops = listOf(stop),
                throughPoints =
                    listOf(
                        RouteThroughPoint(pts[1], legIndex = 0),
                        RouteThroughPoint(pts[2], legIndex = 0),
                        RouteThroughPoint(pts[3], legIndex = 0),
                        RouteThroughPoint(pts[5], legIndex = 1),
                        RouteThroughPoint(pts[6], legIndex = 1),
                    ),
            )
            advanceUntilIdle()
            assertEquals(
                MAX_ROUTE_THROUGH_POINTS,
                c.directions.value
                    ?.throughPoints
                    ?.size,
            )

            // 6th through point is rejected locally without touching routing.
            val callsBeforeCap = routing.calls.size
            lateinit var capOutcome: RouteDragEditOutcome
            c.addThroughPoint(pts[1]) { capOutcome = it }
            advanceUntilIdle()
            assertIs<RouteDragEditOutcome.KeptPrevious>(capOutcome)
            assertEquals(callsBeforeCap, routing.calls.size)

            // Swap reverses stops and through points (including legIndex = stops.size - legIndex).
            c.swap()
            advanceUntilIdle()
            val swapped = assertNotNull(c.directions.value)
            assertEquals(listOf(pts[6], pts[5], pts[3], pts[2], pts[1]), swapped.throughPoints.map { it.point })
            assertEquals(listOf(0, 0, 1, 1, 1), swapped.throughPoints.map { it.legIndex })
            c.swap()
            advanceUntilIdle()

            // Remove stop 0 shifts remaining leg indices cleanly.
            c.removeStop(0)
            advanceUntilIdle()
            assertEquals(
                listOf(0, 0, 0, 0, 0),
                c.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )

            // Transit mode ignores through points in routing calls.
            routing.calls.clear()
            c.selectMode(TravelMode.Transit)
            advanceUntilIdle()
            assertTrue(routing.calls.all { (wps, mode) -> mode == TravelMode.Transit && wps.none { it.through } })
            c.selectMode(TravelMode.Car)
            advanceUntilIdle()

            // Guidance marks passed through points monotonically and reroute drops passed ones only!
            c.startGuidance(here)
            c.guide(pts[2]) // Past pts[1] (idx 0); pts[2] may mark passed or ahead.
            val passedCount = c.directions.value?.passedThrough ?: 0
            assertTrue(passedCount >= 1, "expected at least first through point passed at pts[2], got $passedCount")
            c.guide(here) // Jittered backward GPS fix must NEVER un-pass a passed through point!
            assertEquals(passedCount, c.directions.value?.passedThrough)

            routing.calls.clear()
            c.routeAgainFrom(pts[2])
            advanceUntilIdle()
            val rerouteWaypoints = routing.calls.last().first
            assertEquals(5 - passedCount, rerouteWaypoints.count { it.through })
        }

    /** The point [t] of the way along the straight line from [here] to [kunsthaus]. */
    private fun along(t: Double) = GeoPoint(here.lat + t * (kunsthaus.lat - here.lat), here.lon + t * (kunsthaus.lon - here.lon))

    /** A straight route from [here] to [kunsthaus] through [ts] (fractions of the way), with a leg ending at each of [legEnds]. */
    private fun straightRoute(
        ts: List<Double>,
        legEnds: List<Int>,
    ): Route {
        val points = listOf(here) + ts.map { along(it) } + kunsthaus
        return Route(points, seconds = 400.0, meters = 1_050.0, legs = legEnds.map { RouteLeg(100.0, 100.0, endPointIndex = it) })
    }

    /** Whether a point between the ends of these asked points (the start is the user's position) is [point]. */
    private fun List<GeoPoint>.hasNear(point: GeoPoint) = drop(1).dropLast(1).any { metersBetween(it, point) < 1.0 }

    @Test
    fun bestOrderSendsOnlyTheStopsAndKeepsThePointsWhenAlreadyInBestOrder() =
        runTest {
            val s1 = RouteStop("osm:node/10", along(0.25), "One")
            val s2 = RouteStop("osm:node/11", along(0.5), "Two")
            val s3 = RouteStop("osm:node/12", along(0.75), "Three")
            val p = RouteThroughPoint(along(0.1), legIndex = 0)
            val routing =
                FakeRouting { RouteAnswer.Found(straightRoute(listOf(0.1, 0.25, 0.5, 0.75), listOf(2, 3, 4, 5)), "s") }.apply {
                    // The server orders every middle point it is sent: the last one first.
                    optimizeAnswer = { points, _ -> OptimizedRouteAnswer.Found(route, (points.size - 3 downTo 0).toList(), "s") }
                }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(s1, s2, s3), throughPoints = listOf(p))
            advanceUntilIdle()

            c.optimizeStops()
            advanceUntilIdle()
            assertEquals(listOf(here, s1.point, s2.point, s3.point, kunsthaus), routing.askedOptimize.last().first)
            assertEquals(listOf(s3, s2, s1), c.directions.value?.stops)

            // Undo of Best order brings the points back with the old order.
            c.setStops(listOf(s1, s2, s3), listOf(p))
            advanceUntilIdle()
            assertEquals(
                listOf(0),
                c.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )

            // Already in best order: the route keeps its point and is asked for with it.
            routing.optimizeAnswer = { _, _ -> OptimizedRouteAnswer.Found(route, listOf(0, 1, 2), "s") }
            c.optimizeStops()
            advanceUntilIdle()
            assertEquals(listOf(s1, s2, s3), c.directions.value?.stops)
            assertEquals(
                1,
                c.directions.value
                    ?.throughPoints
                    ?.size,
            )
            assertTrue(
                routing.askedPoints
                    .last()
                    .first
                    .hasNear(p.point),
            )
        }

    @Test
    fun aStopReachedWhileAStopChangeIsOutKeepsTheLaterPointOnTheRoute() =
        runTest {
            val s1 = RouteStop("osm:node/10", along(0.4), "One")
            val s2 = RouteStop("osm:node/11", along(0.7), "Two")
            val q = RouteThroughPoint(along(0.85), legIndex = 2)
            val routing = FakeRouting { RouteAnswer.Found(straightRoute(listOf(0.4, 0.7, 0.85), listOf(1, 2, 4)), "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(s1, s2), throughPoints = listOf(q))
            advanceUntilIdle()
            c.startGuidance(here)

            val gate = CompletableDeferred<Unit>()
            routing.gate = gate
            c.removeGuidedStop(1)
            runCurrent()
            c.guide(s1.point)
            gate.complete(Unit)
            advanceUntilIdle()

            // Asked again without the stop reached: the point after the removed stop is still asked for.
            assertTrue(
                routing.askedPoints
                    .last()
                    .first
                    .hasNear(q.point),
            )
            assertEquals(emptyList(), c.directions.value?.stopsAhead)
            assertEquals(
                listOf(0),
                c.directions.value
                    ?.throughPointsAhead
                    ?.map { it.legIndex },
            )
        }

    @Test
    fun aPointPassedWhileAStopChangeIsOutIsNotGoneBackTo() =
        runTest {
            val s1 = RouteStop("osm:node/10", along(0.6), "One")
            val x = RouteStop("osm:node/13", along(0.5), "Coffee")
            val p0 = RouteThroughPoint(along(0.3), legIndex = 0)
            val p1 = RouteThroughPoint(along(0.8), legIndex = 1)
            val routing = FakeRouting { RouteAnswer.Found(straightRoute(listOf(0.3, 0.6, 0.8), listOf(2, 4)), "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(s1), throughPoints = listOf(p0, p1))
            advanceUntilIdle()
            c.startGuidance(here)

            val gate = CompletableDeferred<Unit>()
            routing.gate = gate
            c.addNextStop(x)
            runCurrent()
            c.guide(p0.point)
            assertEquals(1, c.directions.value?.passedThrough)
            gate.complete(Unit)
            advanceUntilIdle()

            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p0.point),
                "asked again without the passed point",
            )
            assertTrue(
                c.directions.value
                    ?.throughPointsAhead
                    .orEmpty()
                    .none { metersBetween(it.point, p0.point) < 1.0 },
            )
            assertEquals(listOf(x, s1), c.directions.value?.stopsAhead)
        }

    @Test
    fun aSecondStopChangeWhileTheFirstIsOutDropsThePointsBeforeTheStopReached() =
        runTest {
            val s1 = RouteStop("osm:node/10", along(0.6), "One")
            val x = RouteStop("osm:node/13", along(0.2), "Coffee")
            val p = RouteThroughPoint(along(0.3), legIndex = 0)
            val routing = FakeRouting { RouteAnswer.Found(straightRoute(listOf(0.3, 0.6), listOf(2, 3)), "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(s1), throughPoints = listOf(p))
            advanceUntilIdle()
            c.startGuidance(here)

            val gate = CompletableDeferred<Unit>()
            routing.gate = gate
            // Coffee first; then, while that is out, the old route reaches the point and the stop after it.
            c.addNextStop(x)
            runCurrent()
            c.guide(p.point)
            c.guide(s1.point)
            c.skipNextStop()
            runCurrent()

            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p.point),
                "the point before the stop reached is not asked for again",
            )
            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p.point),
            )
        }

    @Test
    fun undoOfARemovedStopPutsThePointsBackOnTheirLegs() =
        runTest {
            val s1 = RouteStop("osm:node/10", along(0.3), "One")
            val s2 = RouteStop("osm:node/11", along(0.6), "Two")
            val r = RouteThroughPoint(along(0.45), legIndex = 1)
            val q = RouteThroughPoint(along(0.8), legIndex = 2)
            val routing = FakeRouting { RouteAnswer.Found(straightRoute(listOf(0.3, 0.45, 0.6, 0.8), listOf(1, 3, 5)), "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(s1, s2), throughPoints = listOf(r, q))
            advanceUntilIdle()

            // The first stop out and back: each point leads to its own stop again, also without the old list.
            c.removeStop(0)
            advanceUntilIdle()
            c.restoreStop(0, s1)
            advanceUntilIdle()
            assertEquals(
                listOf(1, 2),
                c.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )

            // The second stop out: the point before it now leads to the end; Undo with the old list puts it before the stop.
            val before = c.directions.value!!.throughPoints
            c.removeStop(1)
            advanceUntilIdle()
            assertEquals(
                listOf(1, 1),
                c.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
            c.restoreStop(1, s2, before)
            advanceUntilIdle()
            assertEquals(listOf(s1, s2), c.directions.value?.stops)
            assertEquals(
                listOf(1, 2),
                c.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
        }

    @Test
    fun aPointMovedPastAnotherPointAndAStopIsAskedForInItsNewOrder() =
        runTest {
            val s1 = RouteStop("osm:node/10", along(0.5), "One")
            val p = RouteThroughPoint(along(0.2), legIndex = 0)
            val r = RouteThroughPoint(along(0.3), legIndex = 0)
            val routing = FakeRouting { RouteAnswer.Found(straightRoute(listOf(0.2, 0.3, 0.5), listOf(3, 4)), "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(s1), throughPoints = listOf(p, r))
            advanceUntilIdle()

            val moved = along(0.8)
            c.moveThroughPoint(0, moved)
            advanceUntilIdle()
            val asked = routing.askedPoints.last().first
            assertEquals(listOf(here, r.point, s1.point, moved, kunsthaus).size, asked.size)
            assertTrue(metersBetween(asked[1], r.point) < 1.0 && metersBetween(asked[3], moved) < 1.0, "asked $asked")
            assertEquals(
                listOf(0, 1),
                c.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
        }

    @Test
    fun aPointDroppedNearerAnotherLegStaysOnTheLegItWasGrabbedFrom() =
        runTest {
            val s1 = RouteStop("osm:node/10", along(0.5), "One")
            val routing = FakeRouting { RouteAnswer.Found(straightRoute(listOf(0.5), listOf(1, 2)), "s") }
            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(s1))
            advanceUntilIdle()

            // Grabbed on the second leg, let go beside the first one.
            c.addThroughPoint(point = along(0.3), grabbed = along(0.7))
            advanceUntilIdle()
            assertEquals(
                listOf(1),
                c.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
        }

    @Test
    fun aThroughEditWhoseRouteWasClosedWhileItsZonesWereCheckedChangesNothing() =
        runTest {
            val zonesGate = CompletableDeferred<Unit>()
            var zonesAsked = 0
            val alt = Route(listOf(here, along(0.5), kunsthaus), seconds = 320.0, meters = 1_100.0)
            val routing =
                object : Routing, AlternativeRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(straightRoute(listOf(0.4), listOf(2)), "s")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(route, "s", alternatives = listOf(alt))
                }
            val c =
                DirectionsController(
                    routing,
                    this,
                    timeSource = testScheduler.timeSource,
                    work = StandardTestDispatcher(testScheduler),
                    emissionZonesProvider = {
                        zonesAsked += 1
                        zonesGate.await()
                        emptyList()
                    },
                )
            c.start("osm:node/1", kunsthaus, here, mode = TravelMode.Car, throughPoints = listOf(RouteThroughPoint(along(0.4))))
            advanceUntilIdle()
            val outcomes = ArrayList<RouteDragEditOutcome>()
            val zonesBefore = zonesAsked
            c.removeThroughPoint(0) { outcomes += it }
            runCurrent()
            assertTrue(zonesAsked > zonesBefore, "the edit waits for the zones of its alternatives")
            c.close()
            zonesGate.complete(Unit)
            advanceUntilIdle()
            assertNull(c.directions.value)
            assertTrue(outcomes.isEmpty())
        }

    @Test
    fun duplicateStopsABAKeepPointsOnTheirOwnLegsOnRemoveReachAndPrepend() =
        runTest {
            val a = RouteStop("osm:node/10", along(0.3), "A")
            val b = RouteStop("osm:node/11", along(0.6), "B")
            val x = RouteStop("osm:node/12", along(0.2), "X")
            val p0 = RouteThroughPoint(along(0.15), legIndex = 0)
            val p1 = RouteThroughPoint(along(0.45), legIndex = 1)
            val p2 = RouteThroughPoint(along(0.75), legIndex = 2)
            val p3 = RouteThroughPoint(along(0.9), legIndex = 3)
            val allPoints = listOf(p0, p1, p2, p3)
            val routing =
                FakeRouting {
                    RouteAnswer.Found(straightRoute(listOf(0.15, 0.3, 0.45, 0.6, 0.75, 0.8, 0.9), listOf(2, 4, 6, 8)), "s")
                }

            // 1. A, B, A with a point on each leg: remove the first A -> p0, p1 on leg 0 (before B), p2 on leg 1, p3 on leg 2.
            val c1 = controller(routing)
            c1.start("osm:node/1", kunsthaus, here, stops = listOf(a, b, a), throughPoints = allPoints)
            advanceUntilIdle()
            c1.removeStop(0)
            advanceUntilIdle()
            assertEquals(listOf(b, a), c1.directions.value?.stops)
            assertEquals(
                listOf(0, 0, 1, 2),
                c1.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )

            // 2. Put A in front of A, B, A: every point shifts up by one leg (stays before the old A, not the new one).
            val c2 = controller(routing)
            c2.start("osm:node/1", kunsthaus, here, stops = listOf(a, b, a), throughPoints = allPoints)
            advanceUntilIdle()
            c2.restoreStop(0, a)
            advanceUntilIdle()
            assertEquals(listOf(a, a, b, a), c2.directions.value?.stops)
            assertEquals(
                listOf(1, 2, 3, 4),
                c2.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )

            // 3. A, B, A during guidance: put X in front and reach the first A in flight -> [X, B, A] with [p1(1), p2(2), p3(3)].
            val c3 = controller(routing)
            c3.start("osm:node/1", kunsthaus, here, stops = listOf(a, b, a), throughPoints = allPoints)
            advanceUntilIdle()
            c3.startGuidance(here)
            val gate3 = CompletableDeferred<Unit>()
            routing.gate = gate3
            c3.addNextStop(x)
            runCurrent()
            c3.guide(a.point)
            gate3.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(x, b, a), c3.directions.value?.stopsAhead)
            assertEquals(
                listOf(1, 2, 3),
                c3.directions.value
                    ?.throughPointsAhead
                    ?.map { it.legIndex },
            )

            // 4. Put A in front of A, B, A during guidance and reach the old first A -> [A(new), B, A(second)] with [p1(1), p2(2), p3(3)].
            val c4 = controller(routing)
            c4.start("osm:node/1", kunsthaus, here, stops = listOf(a, b, a), throughPoints = allPoints)
            advanceUntilIdle()
            c4.startGuidance(here)
            val gate4 = CompletableDeferred<Unit>()
            routing.gate = gate4
            c4.addNextStop(a)
            runCurrent()
            c4.guide(a.point)
            gate4.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(a, b, a), c4.directions.value?.stopsAhead)
            assertEquals(
                listOf(1, 2, 3),
                c4.directions.value
                    ?.throughPointsAhead
                    ?.map { it.legIndex },
            )

            // 5. Skip the first A in [A, B, A] and reach that removed first A in flight -> keeps the second A!
            val c5 = controller(routing)
            c5.start("osm:node/1", kunsthaus, here, stops = listOf(a, b, a), throughPoints = allPoints)
            advanceUntilIdle()
            c5.startGuidance(here)
            val gate5 = CompletableDeferred<Unit>()
            routing.gate = gate5
            c5.skipNextStop()
            runCurrent()
            c5.guide(a.point)
            gate5.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(b, a), c5.directions.value?.stopsAhead)
            assertEquals(
                listOf(0, 1, 2),
                c5.directions.value
                    ?.throughPointsAhead
                    ?.map { it.legIndex },
            )
        }

    @Test
    fun insertingStopInBetweenWithThroughPointsPreservesLegsAcrossPlanningGuidanceAndRunningRequests() =
        runTest {
            val a = RouteStop("osm:node/10", along(0.3), "A")
            val b = RouteStop("osm:node/11", along(0.55), "B")
            val cStop = RouteStop("osm:node/12", along(0.75), "C")
            val d = RouteStop("osm:node/13", along(0.65), "D")
            val p0 = RouteThroughPoint(along(0.15), legIndex = 0)
            val p1 = RouteThroughPoint(along(0.45), legIndex = 1)
            val p2 = RouteThroughPoint(along(0.9), legIndex = 2)
            val allPoints = listOf(p0, p1, p2)
            val initialRoute = straightRoute(listOf(0.15, 0.3, 0.45, 0.75, 0.9), listOf(2, 4, 6))
            var nextRoute = initialRoute
            val routing = FakeRouting { RouteAnswer.Found(nextRoute, "s") }
            val bAlong = projectOnLine(initialRoute.points, b.point).alongMeters

            // 1. Planning: stops A, C with a point on each leg, B put in between by "Overnight near 20:00".
            val cPlan = controller(routing)
            cPlan.start("osm:node/1", kunsthaus, here, stops = listOf(a, cStop), throughPoints = allPoints)
            advanceUntilIdle()
            nextRoute = straightRoute(listOf(0.15, 0.3, 0.55, 0.45, 0.75, 0.9), listOf(2, 3, 5, 7))
            cPlan.addStop(b, insertAfterEarlierStops = true, routeAlongMeters = bAlong, searchedRoute = initialRoute)
            advanceUntilIdle()
            assertEquals(listOf(a, b, cStop), cPlan.directions.value?.stops)
            assertEquals(
                listOf(0, 2, 3),
                cPlan.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
            assertEquals(
                listOf(here, p0.point, a.point, b.point, p1.point, cStop.point, p2.point, kunsthaus),
                routing.askedPoints.last().first,
            )

            // 2. Guiding: B put in between A and C by "Overnight near 20:00".
            nextRoute = initialRoute
            val cGuide = controller(routing)
            cGuide.start("osm:node/1", kunsthaus, here, stops = listOf(a, cStop), throughPoints = allPoints)
            advanceUntilIdle()
            cGuide.startGuidance(here)
            nextRoute = straightRoute(listOf(0.15, 0.3, 0.55, 0.45, 0.75, 0.9), listOf(2, 3, 5, 7))
            cGuide.addNextStop(b, insertAfterEarlierStops = true, routeAlongMeters = bAlong, searchedRoute = initialRoute)
            advanceUntilIdle()
            assertEquals(listOf(a, b, cStop), cGuide.directions.value?.stopsAhead)
            assertEquals(
                listOf(0, 2, 3),
                cGuide.directions.value
                    ?.throughPointsAhead
                    ?.map { it.legIndex },
            )
            assertEquals(
                "Added B after A.",
                cGuide.directions.value
                    ?.announcement
                    ?.text,
            )

            // 3. Guiding with a route request still running when A is reached in flight: B (source -1) stays!
            nextRoute = initialRoute
            val cInFlightReach = controller(routing)
            cInFlightReach.start("osm:node/1", kunsthaus, here, stops = listOf(a, cStop), throughPoints = allPoints)
            advanceUntilIdle()
            cInFlightReach.startGuidance(here)
            val gate1 = CompletableDeferred<Unit>()
            routing.gate = gate1
            cInFlightReach.addNextStop(b, insertAfterEarlierStops = true, routeAlongMeters = bAlong, searchedRoute = initialRoute)
            runCurrent()
            cInFlightReach.guide(a.point)
            assertEquals(1, cInFlightReach.directions.value?.reachedStops)
            nextRoute = straightRoute(listOf(0.55, 0.45, 0.75, 0.9), listOf(1, 3, 5))
            gate1.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(b, cStop), cInFlightReach.directions.value?.stopsAhead)
            assertEquals(
                listOf(1, 2),
                cInFlightReach.directions.value
                    ?.throughPointsAhead
                    ?.map { it.legIndex },
            )
            assertEquals(
                listOf(a.point, b.point, p1.point, cStop.point, p2.point, kunsthaus),
                routing.askedPoints.last().first,
            )

            // 4. Guiding with a first addNextStop request still running when a second stop D is added in between, then A is reached.
            routing.gate = null
            nextRoute = initialRoute
            val cTwoInFlight = controller(routing)
            cTwoInFlight.start("osm:node/1", kunsthaus, here, stops = listOf(a, cStop), throughPoints = allPoints)
            advanceUntilIdle()
            cTwoInFlight.startGuidance(here)
            val gate2 = CompletableDeferred<Unit>()
            routing.gate = gate2
            cTwoInFlight.addNextStop(b, insertAfterEarlierStops = true, routeAlongMeters = bAlong, searchedRoute = initialRoute)
            runCurrent()
            cTwoInFlight.addNextStop(d, insertAfterEarlierStops = true)
            runCurrent()
            cTwoInFlight.guide(a.point)
            nextRoute = straightRoute(listOf(0.55, 0.65, 0.45, 0.75, 0.9), listOf(1, 2, 4, 6))
            gate2.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(b, d, cStop), cTwoInFlight.directions.value?.stopsAhead)
            assertEquals(
                listOf(2, 3),
                cTwoInFlight.directions.value
                    ?.throughPointsAhead
                    ?.map { it.legIndex },
            )
            assertEquals(
                "Added D after B.",
                cTwoInFlight.directions.value
                    ?.announcement
                    ?.text,
            )
            assertEquals(
                listOf(a.point, b.point, d.point, p1.point, cStop.point, p2.point, kunsthaus),
                routing.askedPoints.last().first,
            )
        }

    @Test
    fun stopEditsAfterEndGuidanceWithReachedStopDropPassedLegThroughPoints() =
        runTest {
            val a = RouteStop("osm:node/10", along(0.3), "A")
            val b = RouteStop("osm:node/11", along(0.6), "B")
            val bNew = RouteStop("osm:node/12", along(0.65), "B2")
            val cStop = RouteStop("osm:node/13", along(0.85), "C")
            val x = RouteStop("osm:node/14", along(0.5), "X")
            val p0 = RouteThroughPoint(along(0.15), legIndex = 0)
            val p1 = RouteThroughPoint(along(0.45), legIndex = 1)
            val p2 = RouteThroughPoint(along(0.75), legIndex = 2)
            val allPoints = listOf(p0, p1, p2)
            val initialRoute = straightRoute(listOf(0.15, 0.3, 0.45, 0.6, 0.75), listOf(2, 4, 6))
            var nextRoute = initialRoute
            val routing = FakeRouting { RouteAnswer.Found(nextRoute, "s") }
            val xAlong = projectOnLine(initialRoute.points, x.point).alongMeters

            suspend fun startAndEndAfterFirstStop(): DirectionsController {
                nextRoute = initialRoute
                val ctrl = controller(routing)
                ctrl.start("osm:node/1", kunsthaus, here, stops = listOf(a, b), throughPoints = allPoints)
                advanceUntilIdle()
                ctrl.startGuidance(here)
                ctrl.guide(a.point)
                assertEquals(1, ctrl.directions.value?.reachedStops)
                assertEquals(1, ctrl.directions.value?.passedThrough)
                ctrl.endGuidance()
                return ctrl
            }

            // 1. addStop (default append) after End drops p0 on reached leg 0 and keeps p1, p2 on legs 0, 2.
            val cAdd = startAndEndAfterFirstStop()
            nextRoute = straightRoute(listOf(0.45, 0.6, 0.85, 0.75), listOf(2, 3, 5))
            cAdd.addStop(cStop)
            advanceUntilIdle()
            assertEquals(listOf(b, cStop), cAdd.directions.value?.stops)
            assertEquals(
                listOf(0, 2),
                cAdd.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p0.point),
                "p0 on reached leg must not be asked",
            )
            assertEquals(
                listOf(a.point, p1.point, b.point, cStop.point, p2.point, kunsthaus),
                routing.askedPoints.last().first,
            )

            // 2. addStop(insertAfterEarlierStops = true) between reached A and B keeps p1 after X and drops p0.
            val cInsertBetween = startAndEndAfterFirstStop()
            nextRoute = straightRoute(listOf(0.5, 0.45, 0.6, 0.75), listOf(1, 3, 5))
            cInsertBetween.addStop(x, insertAfterEarlierStops = true, routeAlongMeters = xAlong, searchedRoute = initialRoute)
            advanceUntilIdle()
            assertEquals(listOf(x, b), cInsertBetween.directions.value?.stops)
            assertEquals(
                listOf(1, 2),
                cInsertBetween.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p0.point),
                "p0 on reached leg must not be asked",
            )

            // 3. removeStop on later stop B drops p0 on reached leg 0 and merges p1, p2 onto leg 0.
            val cRemove = startAndEndAfterFirstStop()
            nextRoute = straightRoute(listOf(0.45, 0.75), listOf(3))
            cRemove.removeStop(1)
            advanceUntilIdle()
            assertEquals(emptyList(), cRemove.directions.value?.stops)
            assertEquals(
                listOf(0, 0),
                cRemove.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p0.point),
                "p0 on reached leg must not be asked",
            )

            // 4. replaceStop on later stop B drops p0 on reached leg 0 and shifts p1, p2 onto legs 0, 1.
            val cReplace = startAndEndAfterFirstStop()
            nextRoute = straightRoute(listOf(0.45, 0.65, 0.75), listOf(2, 4))
            cReplace.replaceStop(1, bNew)
            advanceUntilIdle()
            assertEquals(listOf(bNew), cReplace.directions.value?.stops)
            assertEquals(
                listOf(0, 1),
                cReplace.directions.value
                    ?.throughPoints
                    ?.map { it.legIndex },
            )
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p0.point),
                "p0 on reached leg must not be asked",
            )

            // 5. Point on active leg 1 already passed before End stays dropped across addStop.
            nextRoute = initialRoute
            val cActivePassed = controller(routing)
            cActivePassed.start("osm:node/1", kunsthaus, here, stops = listOf(a, b), throughPoints = allPoints)
            advanceUntilIdle()
            cActivePassed.startGuidance(here)
            cActivePassed.guide(a.point)
            cActivePassed.guide(p1.point)
            assertEquals(2, cActivePassed.directions.value?.passedThrough)
            cActivePassed.endGuidance()
            nextRoute = straightRoute(listOf(0.6, 0.85, 0.75), listOf(1, 2, 4))
            cActivePassed.addStop(cStop)
            advanceUntilIdle()
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p0.point),
            )
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p1.point),
                "passed p1 on active leg must not be asked",
            )
            assertEquals(
                listOf(p1.point, b.point, cStop.point, p2.point, kunsthaus),
                routing.askedPoints.last().first,
            )
        }

    @Test
    fun restartGuidanceAfterEndKeepsPassedThroughAcrossNullAndOffRouteStarts() =
        runTest {
            val a = RouteStop("osm:node/10", along(0.3), "A")
            val b = RouteStop("osm:node/11", along(0.7), "B")
            val p0 = RouteThroughPoint(along(0.15), legIndex = 0)
            val p1 = RouteThroughPoint(along(0.45), legIndex = 1)
            val p2 = RouteThroughPoint(along(0.85), legIndex = 2)
            val initialRoute = straightRoute(listOf(0.15, 0.3, 0.45, 0.7, 0.85), listOf(2, 4, 6))
            val routing = FakeRouting { RouteAnswer.Found(initialRoute, "s") }

            val c = controller(routing)
            c.start("osm:node/1", kunsthaus, here, stops = listOf(a, b), throughPoints = listOf(p0, p1, p2))
            advanceUntilIdle()
            c.startGuidance(here)
            c.guide(a.point)
            c.guide(p1.point)
            assertEquals(1, c.directions.value?.reachedStops)
            assertEquals(2, c.directions.value?.passedThrough)
            c.endGuidance()

            // Restart with position = null preserves passedThrough and omits p0, p1 from throughPointsAhead.
            c.startGuidance(position = null)
            assertEquals(1, c.directions.value?.reachedStops)
            assertEquals(2, c.directions.value?.passedThrough)
            assertEquals(listOf(p2), c.directions.value?.throughPointsAhead)
            c.endGuidance()

            // Restart from an off-route fix keeps active-leg passedThrough = 2 so reroute drops p0 and p1.
            val offFix = GeoPoint(p1.point.lat + 0.01, p1.point.lon + 0.01)
            c.startGuidance(offFix)
            assertEquals(1, c.directions.value?.reachedStops)
            assertEquals(2, c.directions.value?.passedThrough)
            assertEquals(listOf(p2), c.directions.value?.throughPointsAhead)

            routing.askedPoints.clear()
            c.routeAgainFrom(offFix)
            advanceUntilIdle()
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p0.point),
            )
            assertTrue(
                !routing.askedPoints
                    .last()
                    .first
                    .hasNear(p1.point),
                "already-passed p1 must not be re-asked",
            )
            assertTrue(
                routing.askedPoints
                    .last()
                    .first
                    .hasNear(p2.point),
            )
        }
}
