package to.pubky.maps.routing

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.search.Fixtures
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class SavedRouteGuidanceTest {
    private fun stepRoute(
        points: List<GeoPoint>,
        meters: Double,
        seconds: Double,
        instructionPrefix: String = "Turn",
    ): Route {
        val steps =
            if (points.size >= 3) {
                listOf(
                    RouteStep("Head out.", Turn.Depart, meters / 2, points.first(), shapeIndex = 0, seconds = seconds / 2),
                    RouteStep(
                        "$instructionPrefix middle.",
                        Turn.Right,
                        meters / 2,
                        points[points.size / 2],
                        shapeIndex = points.size / 2,
                        seconds =
                            seconds / 2,
                    ),
                    RouteStep("Arrive at end.", Turn.Arrive, 0.0, points.last(), shapeIndex = points.lastIndex, seconds = 0.0),
                )
            } else {
                listOf(
                    RouteStep("Head out.", Turn.Depart, meters, points.first(), shapeIndex = 0, seconds = seconds),
                    RouteStep("Arrive at end.", Turn.Arrive, 0.0, points.last(), shapeIndex = points.lastIndex, seconds = 0.0),
                )
            }
        return Route(
            points = points,
            seconds = seconds,
            meters = meters,
            steps = steps,
            legs = listOf(RouteLeg(seconds = seconds, meters = meters, stepRange = steps.indices, endPointIndex = points.lastIndex)),
        )
    }

    private class FakeSavedRouting(
        private val onRoute: (List<GeoPoint>, TravelMode) -> RouteAnswer,
        private val onTrace: (List<GeoPoint>, TravelMode, Set<Int>) -> RouteAnswer,
    ) : Routing,
        TraceRouteRouting {
        val routeCalls = ArrayList<List<GeoPoint>>()
        val traceCalls = ArrayList<Pair<List<GeoPoint>, TravelMode>>()

        override suspend fun route(
            points: List<GeoPoint>,
            mode: TravelMode,
        ): RouteAnswer {
            routeCalls += points
            return onRoute(points, mode)
        }

        override suspend fun traceRoute(
            points: List<GeoPoint>,
            mode: TravelMode,
            vehicle: VehicleProfile,
            stopIndices: Set<Int>,
        ): RouteAnswer {
            traceCalls += points to mode
            return onTrace(points, mode, stopIndices)
        }
    }

    @Test
    fun nearLineStartsAtNearestPointInMiddleAndGuidesToEnd() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line =
                listOf(
                    GeoPoint(47.000, 8.000),
                    GeoPoint(47.005, 8.000),
                    GeoPoint(47.010, 8.000),
                    GeoPoint(47.015, 8.000),
                )
            val fullMatched = stepRoute(line, meters = 1_668.0, seconds = 180.0)
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("approach route not needed when near the line") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(fullMatched, "https://v.test") },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            val track = OpenTrack(Track("Hike", listOf(line)), "Hike", openedAt = 1L, mode = TravelMode.Walk)
            // Standing 20 m east of the midpoint (~556 m from start).
            val pos = GeoPoint(47.005, 8.0002)
            ctrl.startSavedRoute(track, TravelMode.Walk, pos)
            runCurrent()

            val dir = assertNotNull(ctrl.directions.value)
            assertTrue(dir.guiding)
            assertTrue(dir.isSavedRoute)
            val found = assertIs<RouteStatus.Found>(dir.status)
            assertFalse(dir.savedRoute!!.lineOnly)
            assertTrue(found.route.meters < 1_200.0, "expected sliced route from middle, got ${found.route.meters}")
            assertEquals(1, fake.traceCalls.size)
            assertTrue(fake.routeCalls.isEmpty())
            assertFalse(dir.progress!!.offRoute)
        }

    @Test
    fun farFromLinePrependsApproachAndContinuesAlongSavedRouteInOneGuidance() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line =
                listOf(
                    GeoPoint(47.010, 8.000),
                    GeoPoint(47.015, 8.000),
                    GeoPoint(47.020, 8.000),
                )
            val userStart = GeoPoint(47.000, 8.000)
            val approach =
                stepRoute(listOf(userStart, GeoPoint(47.005, 8.000), line.first()), meters = 1_112.0, seconds = 120.0, "Approach")
            val matched = stepRoute(line, meters = 1_112.0, seconds = 120.0, "Saved")
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> RouteAnswer.Found(approach, "https://v.test") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(matched, "https://v.test") },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            val track = OpenTrack(Track("Trail", listOf(line)), "Trail", openedAt = 2L, mode = TravelMode.Bike)
            ctrl.startSavedRoute(track, TravelMode.Bike, userStart)
            runCurrent()

            val dir = assertNotNull(ctrl.directions.value)
            assertTrue(dir.guiding)
            val found = assertIs<RouteStatus.Found>(dir.status)
            // Combined route has both approach and saved route without an intermediate Arrive step at trailhead.
            assertEquals(2_224.0, found.route.meters, 20.0)
            assertEquals(1, found.route.steps.count { it.turn == Turn.Arrive })
            assertEquals(listOf(userStart, line.first()), fake.routeCalls.single())
            assertEquals(approach.meters, dir.savedRoute!!.approachMeters, 1.0)
        }

    @Test
    fun continueFromHereRejoinsTheSavedLineNearbyInsteadOfTheFastestPathToTheEnd() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line =
                listOf(
                    GeoPoint(47.000, 8.000),
                    GeoPoint(47.005, 8.000),
                    GeoPoint(47.010, 8.000),
                    GeoPoint(47.015, 8.000),
                )
            val matched = stepRoute(line, meters = 1_668.0, seconds = 180.0)
            val fake =
                FakeSavedRouting(
                    onRoute = { pts, _ ->
                        // Rejoin route back to the line (not straight to line.last()!).
                        val r = stepRoute(listOf(pts.first(), pts.last()), meters = 300.0, seconds = 40.0, "Rejoin")
                        RouteAnswer.Found(r, "https://v.test")
                    },
                    onTrace = { _, _, _ -> RouteAnswer.Found(matched, "https://v.test") },
                )
            val time = TestTimeSource()
            val ctrl = DirectionsController(fake, backgroundScope, work = d, timeSource = time)
            val track = OpenTrack(Track("Scenic loop", listOf(line)), "Scenic loop", openedAt = 3L, mode = TravelMode.Car)
            ctrl.startSavedRoute(track, TravelMode.Car, line.first())
            runCurrent()

            // Drive onto the first leg, then stray 250 m east off the line around 47.005.
            time += 30.seconds
            ctrl.guide(GeoPoint(47.004, 8.000))
            assertFalse(
                ctrl.directions.value!!
                    .progress!!
                    .offRoute,
                "on the line at 444 m after 30 s",
            )
            time += 5.seconds
            val stray1 = GeoPoint(47.005, 8.0035)
            val stray2 = GeoPoint(47.0052, 8.0035)
            ctrl.guide(stray1)
            ctrl.guide(stray2)
            runCurrent()
            assertTrue(
                ctrl.directions.value!!
                    .progress!!
                    .offRoute,
            )
            assertTrue(fake.routeCalls.isEmpty(), "off the line, no new route by itself")
            ctrl.routeAgainFrom(stray2)
            runCurrent()

            assertEquals(1, fake.routeCalls.size)
            val rejoinTarget = fake.routeCalls.single().last()
            assertTrue(
                rejoinTarget.lat < 47.012,
                "Expected rejoin onto nearby saved line, not end ${line.last()}; got $rejoinTarget",
            )
            val updated = assertIs<RouteStatus.Found>(ctrl.directions.value!!.status)
            assertTrue(updated.route.points.last() == line.last())
        }

    @Test
    fun loopTrailheadSlightlyCloserToEndStillStartsAtBeginning() =
        runTest {
            // 1. Loop starting & ending at (47.0, 8.0) with user 3 m from final segment and 5 m from start.
            val loopPts =
                listOf(
                    GeoPoint(47.00000, 8.00000),
                    GeoPoint(47.00500, 8.00000),
                    GeoPoint(47.00500, 8.00500),
                    GeoPoint(47.00003, 8.00005),
                    GeoPoint(47.00000, 8.00000),
                )
            val loopRoute = buildLineOnlyRoute(loopPts, TravelMode.Walk)
            val d = StandardTestDispatcher(testScheduler)
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> RouteAnswer.Unreachable },
                    onTrace = { _, _, _ -> RouteAnswer.Found(loopRoute, "https://v.test") },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            val trailhead = GeoPoint(46.99997, 8.00003)
            ctrl.startSavedRoute(OpenTrack(Track("Loop", listOf(loopPts)), "Loop", 4L), TravelMode.Walk, trailhead)
            runCurrent()
            val loopDir = assertNotNull(ctrl.directions.value)
            val loopProgress = assertNotNull(loopDir.progress)
            assertFalse(loopProgress.arrived)
            assertTrue(loopProgress.metersLeft > 1_000.0)

            // 1b. Trailhead junction whose end is ~40 m from start still starts from beginning when near start.
            val openGapLoopPts =
                listOf(
                    GeoPoint(47.00000, 8.00000),
                    GeoPoint(47.00500, 8.00000),
                    GeoPoint(47.00500, 8.00500),
                    GeoPoint(47.00000, 8.00050),
                )
            val openGapRoute = buildLineOnlyRoute(openGapLoopPts, TravelMode.Walk)
            val gapCtrl =
                DirectionsController(
                    FakeSavedRouting(
                        onRoute = { _, _ -> RouteAnswer.Unreachable },
                        onTrace = { _, _, _ -> RouteAnswer.Found(openGapRoute, "https://v.test") },
                    ),
                    backgroundScope,
                    work = d,
                )
            // 30 m from start, ~9 m from closing end on a loop trailhead: must start at 0, not snap to end.
            val gapTrailhead = GeoPoint(47.00000, 8.00040)
            gapCtrl.startSavedRoute(
                OpenTrack(Track("Junction loop", listOf(openGapLoopPts)), "Junction loop", 41L),
                TravelMode.Walk,
                gapTrailhead,
            )
            runCurrent()
            val gapProgress = assertNotNull(gapCtrl.directions.value?.progress)
            assertFalse(gapProgress.arrived)
            assertTrue(gapProgress.metersLeft > 1_000.0)
        }

    @Test
    fun offlineAndRefusedMatchFallBackToLineOnlyWithoutTurnsAndStillDetectOffRoute() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val multiPart =
                listOf(
                    listOf(GeoPoint(47.000, 8.000), GeoPoint(47.003, 8.000)),
                    listOf(GeoPoint(47.003, 8.000), GeoPoint(47.006, 8.000)),
                )
            val refusedFake =
                FakeSavedRouting(
                    onRoute = { _, _ -> RouteAnswer.NoRoute(NoRouteReason.NotConnected) },
                    onTrace = { _, _, _ -> RouteAnswer.NoRoute(NoRouteReason.NotConnected) },
                )
            val time = TestTimeSource()
            val ctrl = DirectionsController(refusedFake, backgroundScope, work = d, timeSource = time)
            val track = OpenTrack(Track("Off-road ridge", multiPart), "Off-road ridge", 5L)
            ctrl.startSavedRoute(track, TravelMode.Walk, GeoPoint(47.000, 8.000))
            runCurrent()

            val dir = assertNotNull(ctrl.directions.value)
            assertTrue(dir.guiding)
            assertTrue(dir.savedRoute!!.lineOnly)
            val onLineText = guidanceText(dir, "Off-road ridge", unit = DistanceUnit.Kilometres)
            assertEquals("Couldn't match to roads\u00A0· following the line", onLineText.detail)
            assertEquals(GuidanceIcon.Other, onLineText.icon)

            // Leave the line -> off-route warning; no new route, the line is taken up again from here.
            ctrl.guide(GeoPoint(47.002, 8.002))
            ctrl.guide(GeoPoint(47.0022, 8.002))
            runCurrent()
            val offDir = assertNotNull(ctrl.directions.value)
            assertTrue(offDir.progress!!.offRoute)
            assertFalse(offDir.rerouting)
            val offText = guidanceText(offDir, "Off-road ridge")
            assertEquals("You're off the route", offText.title)
            assertTrue(offText.routeAgain)
            assertEquals(CONTINUE_FROM_HERE, offText.actionLabel)

            // Walking back onto the line within its window goes on by itself (333 m in 5 minutes).
            time += 300.seconds
            ctrl.guide(GeoPoint(47.003, 8.000))
            assertFalse(
                ctrl.directions.value!!
                    .progress!!
                    .offRoute,
            )

            // Offline mode skips trace_route and says Offline.
            try {
                OfflineMode.set(true)
                val offlineFake =
                    FakeSavedRouting(
                        onRoute = { _, _ -> error("must not call network when offline") },
                        onTrace = { _, _, _ -> error("must not call trace_route when offline") },
                    )
                val offlineCtrl = DirectionsController(offlineFake, backgroundScope, work = d)
                offlineCtrl.startSavedRoute(track, TravelMode.Walk, GeoPoint(47.000, 8.000))
                runCurrent()
                val offLineDir = assertNotNull(offlineCtrl.directions.value)
                assertTrue(offLineDir.savedRoute!!.lineOnly)
                assertEquals("Offline\u00A0· following the line without turns", guidanceText(offLineDir, "Off-road ridge").detail)
                assertTrue(offlineFake.traceCalls.isEmpty())
            } finally {
                OfflineMode.set(false)
            }
        }

    @Test
    fun massive10kTrackTraceShapePassesIntactAndWaitingForLocationStartsOnceFixArrives() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val tenThousand = List(10_000) { i -> GeoPoint(47.0 + i * 0.00001, 8.0) }
            val (kept10k, _) = downsampleTraceShape(tenThousand)
            assertEquals(10_000, kept10k.size)

            val twentyThousand = List(20_000) { i -> GeoPoint(47.0 + i * 0.00001, 8.0) }
            val (kept20k, stops) = downsampleTraceShape(twentyThousand, stopIndices = setOf(7_777))
            assertTrue(kept20k.size in (MAX_TRACE_POINTS - 5)..MAX_TRACE_POINTS)
            assertEquals(twentyThousand.first(), kept20k.first())
            assertEquals(twentyThousand.last(), kept20k.last())
            assertEquals(1, stops.size)
            assertEquals(twentyThousand[7_777], kept20k[stops.single()])

            // Waiting for location when position = null, then first guide(pos) resolves it.
            val smallLine = listOf(GeoPoint(47.000, 8.000), GeoPoint(47.004, 8.000))
            val matched = stepRoute(smallLine, meters = 445.0, seconds = 300.0)
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> RouteAnswer.Unreachable },
                    onTrace = { _, _, _ -> RouteAnswer.Found(matched, "https://v.test") },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            ctrl.startSavedRoute(OpenTrack(Track("Late GPS", listOf(smallLine)), "Late GPS", 6L), TravelMode.Walk, position = null)
            assertEquals(RouteStatus.Locating, ctrl.directions.value?.status)
            assertTrue(ctrl.directions.value?.guiding == true)

            ctrl.guide(smallLine.first())
            runCurrent()
            assertIs<RouteStatus.Found>(ctrl.directions.value?.status)
            assertFalse(
                ctrl.directions.value
                    ?.progress!!
                    .offRoute,
            )

            ctrl.endGuidance()
            assertNull(ctrl.directions.value)
        }

    @Test
    fun savedRouteDisablesGuidedStopsKeepsArriveStepOnEndSliceReportsHealthAndRecoversLocation() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line = listOf(GeoPoint(47.000, 8.000), GeoPoint(47.005, 8.000), GeoPoint(47.010, 8.000))
            val bikeMatched = stepRoute(line, meters = 1_110.0, seconds = 200.0)

            // 1. sliceRouteFrom past end keeps Arrive step at zero length and time.
            val endSlice = sliceRouteFrom(bikeMatched, 2_000.0)
            assertEquals(Turn.Arrive, endSlice.steps.lastOrNull()?.turn)
            assertEquals(listOf(line.last(), line.last()), endSlice.points)
            assertEquals(0.0, endSlice.meters, 0.01)
            assertEquals(0.0, endSlice.seconds, 0.01)

            // 2. ServiceHealth tracks Unreachable and recovery; saved-route disables stop edits and recovers from LocationOff.
            val health = ServiceHealth()
            var traceShouldFail = true
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> RouteAnswer.Unreachable },
                    onTrace = { _, _, _ ->
                        if (traceShouldFail) RouteAnswer.Unreachable else RouteAnswer.Found(bikeMatched, "https://v.test")
                    },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d, health = health)
            val track = OpenTrack(Track("Ridge", listOf(line)), "Ridge", 7L)

            ctrl.startSavedRoute(track, TravelMode.Bike, line.first())
            runCurrent()
            assertEquals(setOf(ServicePart.Routing), health.missing.value)
            assertFalse(ctrl.directions.value!!.canAddGuidedStop)

            // Try again (the notice's) with trace succeeding clears health and keeps canAddGuidedStop false.
            traceShouldFail = false
            health.tryAgain()
            runCurrent()
            assertEquals(emptySet(), health.missing.value)
            val foundDir = assertNotNull(ctrl.directions.value)
            assertFalse(foundDir.canAddGuidedStop)
            ctrl.addNextStop(RouteStop("osm:node/1", GeoPoint(47.006, 8.001), "Cafe"))
            runCurrent()
            assertTrue(
                ctrl.directions.value!!
                    .stops
                    .isEmpty(),
            )

            // 3. NoLocation renders real notice rather than "Finding your location…" and restartSavedRouteLocation keeps saved state.
            ctrl.startSavedRoute(track, TravelMode.Bike, position = null) { NoLocationReason.LocationOff }
            ctrl.locationMissing(NoLocationReason.LocationOff)
            val noLocDir = assertNotNull(ctrl.directions.value)
            assertEquals("Location is off", guidanceText(noLocDir, "Ridge").title)

            ctrl.restartSavedRouteLocation { NoLocationReason.LocationOff }
            val restarted = assertNotNull(ctrl.directions.value)
            assertEquals(RouteStatus.Locating, restarted.status)
            assertTrue(restarted.isSavedRoute)
            assertTrue(restarted.guiding)

            ctrl.located(line.first())
            runCurrent()
            assertIs<RouteStatus.Found>(ctrl.directions.value?.status)
            assertEquals(TravelMode.Bike, ctrl.directions.value?.mode)
        }

    @Test
    fun trailhead35mFromStartAnd5mFromClosingLegStartsAtBeginningWithoutArriving() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            // Loop starting at (47.0000, 8.0000) and ending at (47.0000, 8.00053) (~40 m east of start).
            val loopPts =
                listOf(
                    GeoPoint(47.0000, 8.0000),
                    GeoPoint(47.0050, 8.0000),
                    GeoPoint(47.0050, 8.0050),
                    GeoPoint(47.0000, 8.00053),
                )
            val fullRoute = stepRoute(loopPts, meters = 1_500.0, seconds = 1_000.0)
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("approach not needed within 50 m") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(fullRoute, "https://v.test") },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            // User is 35 m east of start and 5 m west of the closing leg end.
            val user = GeoPoint(47.0000, 8.00046)
            ctrl.startSavedRoute(OpenTrack(Track("Loop", listOf(loopPts)), "Loop", 10L), TravelMode.Walk, user)
            runCurrent()

            val dir = assertNotNull(ctrl.directions.value)
            val progress = assertNotNull(dir.progress)
            assertFalse(progress.arrived, "Must not arrive at trailhead start")
            assertFalse(progress.offRoute, "35 m from start is within 50 m join threshold")
            assertTrue(progress.metersLeft > 1_200.0, "Expected full loop left, got ${progress.metersLeft}")
            assertEquals(0.0, progress.onRouteAlong, 1.0)
        }

    @Test
    fun continueFromHereTakesTheNearestPassAndOfPassesAsNearTheFirstAfterTheLastPlace() {
        // Out 1,000 m north and back on a lane 15 m east; the user stands 100 m east of the outbound leg.
        val outAndBack =
            buildLineOnlyRoute(
                listOf(GeoPoint(47.0000, 8.0000), GeoPoint(47.0090, 8.0000), GeoPoint(47.0090, 8.0002), GeoPoint(47.0000, 8.0002)),
                TravelMode.Walk,
            )
        val stray = GeoPoint(47.00765, 8.0013)
        assertEquals(850.0, continuePlaceOnLine(outAndBack, stray, lastAlong = 800.0).along, 10.0, "both ahead: the first")
        assertEquals(850.0, continuePlaceOnLine(outAndBack, stray, lastAlong = 880.0).along, 10.0, "stepped aside: the same pass")
        assertEquals(1_165.0, continuePlaceOnLine(outAndBack, stray, lastAlong = 950.0).along, 10.0, "the way back, past 900 m")
        assertEquals(1_165.0, continuePlaceOnLine(outAndBack, stray, lastAlong = 1_500.0).along, 10.0, "both passed: the closest before")
        // A loop whose closing leg is 11 m from the user and its first leg 76 m: only the nearest is taken.
        val loop =
            buildLineOnlyRoute(
                listOf(
                    GeoPoint(47.0000, 8.0000),
                    GeoPoint(47.0045, 8.0000),
                    GeoPoint(47.0045, 8.0065),
                    GeoPoint(47.0000, 8.0065),
                    GeoPoint(47.0000, 8.0002),
                ),
                TravelMode.Walk,
            )
        val near = continuePlaceOnLine(loop, GeoPoint(47.0001, 8.0010), lastAlong = 100.0)
        assertTrue(near.along > 1_900.0 && near.off < 15.0, "the closing leg: $near")
    }

    @Test
    fun leavingApproachLegReroutesToSameJoinPointInsteadOfSkippingAhead() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line =
                listOf(
                    GeoPoint(47.010, 8.000),
                    GeoPoint(47.015, 8.000),
                    GeoPoint(47.020, 8.000),
                )
            val userStart = GeoPoint(47.000, 8.000)
            val approach =
                stepRoute(listOf(userStart, GeoPoint(47.005, 8.000), line.first()), meters = 1_112.0, seconds = 120.0, "Approach")
            val matched = stepRoute(line, meters = 1_112.0, seconds = 120.0, "Saved")
            val fake =
                FakeSavedRouting(
                    onRoute = { pts, _ ->
                        RouteAnswer.Found(stepRoute(listOf(pts.first(), pts.last()), meters = 900.0, seconds = 90.0), "https://v.test")
                    },
                    onTrace = { _, _, _ -> RouteAnswer.Found(matched, "https://v.test") },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            ctrl.startSavedRoute(OpenTrack(Track("Approach test", listOf(line)), "Approach test", 11L), TravelMode.Car, userStart)
            runCurrent()
            // Move halfway up approach, then stray east closer to line[1] than line[0].
            ctrl.guide(GeoPoint(47.005, 8.000))
            ctrl.guide(GeoPoint(47.014, 8.003))
            ctrl.guide(GeoPoint(47.0142, 8.003))
            runCurrent()

            assertEquals(2, fake.routeCalls.size)
            assertEquals(line.first(), fake.routeCalls.last().last())
        }

    @Test
    fun seventyMetersFromLineBuildsShortApproachOnlineAndSuppressesInitialOffRouteInLineOnly() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line =
                listOf(
                    GeoPoint(47.000, 8.000),
                    GeoPoint(47.005, 8.000),
                    GeoPoint(47.010, 8.000),
                )
            val matched = stepRoute(line, meters = 1_112.0, seconds = 120.0)
            // 70 m east of midpoint (47.005, 8.000).
            val seventyMetersEast = GeoPoint(47.005, 8.00093)
            val approach =
                stepRoute(listOf(seventyMetersEast, GeoPoint(47.005, 8.000)), meters = 70.0, seconds = 15.0, "Approach")
            val onlineFake =
                FakeSavedRouting(
                    onRoute = { _, _ -> RouteAnswer.Found(approach, "https://v.test") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(matched, "https://v.test") },
                )
            val onlineCtrl = DirectionsController(onlineFake, backgroundScope, work = d)
            onlineCtrl.startSavedRoute(OpenTrack(Track("Seventy", listOf(line)), "Seventy", 12L), TravelMode.Walk, seventyMetersEast)
            runCurrent()

            val onlineDir = assertNotNull(onlineCtrl.directions.value)
            assertFalse(onlineDir.progress!!.offRoute, "70 m from line online must have a short approach, not offRoute")
            assertEquals(1, onlineFake.routeCalls.size)
            assertTrue(onlineDir.savedRoute!!.approachMeters > 50.0)

            // Offline / line-only at 70 m: no off-route warning before reaching the line once.
            try {
                OfflineMode.set(true)
                val offlineFake =
                    FakeSavedRouting(
                        onRoute = { _, _ -> error("offline") },
                        onTrace = { _, _, _ -> error("offline") },
                    )
                val offlineCtrl = DirectionsController(offlineFake, backgroundScope, work = d)
                offlineCtrl.startSavedRoute(
                    OpenTrack(Track("Seventy offline", listOf(line)), "Seventy offline", 13L),
                    TravelMode.Walk,
                    seventyMetersEast,
                )
                runCurrent()
                assertFalse(
                    offlineCtrl.directions.value!!
                        .progress!!
                        .offRoute,
                    "Line-only at 70 m must not show off-route before reaching the line",
                )
                // Reach the line once, then stray 120 m off -> offRoute shows.
                offlineCtrl.guide(GeoPoint(47.005, 8.000))
                assertFalse(
                    offlineCtrl.directions.value!!
                        .progress!!
                        .offRoute,
                )
                offlineCtrl.guide(GeoPoint(47.005, 8.002))
                offlineCtrl.guide(GeoPoint(47.0051, 8.002))
                assertTrue(
                    offlineCtrl.directions.value!!
                        .progress!!
                        .offRoute,
                )
            } finally {
                OfflineMode.set(false)
            }
        }

    @Test
    fun endDuringSavedRouteRerouteCancelsRerouteSkipsCameraAndAvoidBaselineAndCloses() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line =
                listOf(
                    GeoPoint(47.000, 8.000),
                    GeoPoint(47.005, 8.000),
                    GeoPoint(47.010, 8.000),
                )
            val matched = stepRoute(line, meters = 1_112.0, seconds = 120.0)
            var routeCalls = 0
            var cameraCalls = 0
            val deferred = kotlinx.coroutines.CompletableDeferred<RouteAnswer>()
            val routing =
                object : Routing, TraceRouteRouting, AvoidBaselineRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        routeCalls += 1
                        return deferred.await()
                    }

                    override suspend fun traceRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        stopIndices: Set<Int>,
                    ): RouteAnswer = RouteAnswer.Found(matched, "https://v.test")

                    override suspend fun baselineRoute(
                        points: List<GeoPoint>,
                        vehicleWithoutAvoids: VehicleProfile,
                        preferredServer: String?,
                    ): RouteAnswer {
                        routeCalls += 1
                        return RouteAnswer.Found(matched, "https://v.test")
                    }
                }
            val ctrl =
                DirectionsController(
                    routing = routing,
                    scope = backgroundScope,
                    work = d,
                    vehicle = { VehicleProfile(avoidTolls = true) },
                    camerasOnRoute = { _, _ ->
                        cameraCalls += 1
                        null
                    },
                )
            ctrl.startSavedRoute(OpenTrack(Track("Car track", listOf(line)), "Car track", 15L), TravelMode.Car, line.first())
            runCurrent()
            val camerasBeforeReroute = cameraCalls

            // Go off-route and tap Continue from here: an approach to the line is asked.
            ctrl.guide(GeoPoint(47.005, 8.003))
            ctrl.guide(GeoPoint(47.0052, 8.003))
            ctrl.routeAgainFrom(GeoPoint(47.0052, 8.003))
            runCurrent()
            assertTrue(ctrl.directions.value!!.rerouting)
            assertEquals(1, routeCalls)

            // End guidance from notification while backgrounded during reroute.
            ctrl.endGuidance()
            assertNull(ctrl.directions.value, "endGuidance on saved route must close immediately")

            // Late reroute answer arrives -> dropped, no camera check, no avoid baseline /route request.
            deferred.complete(RouteAnswer.Found(matched, "https://v.test"))
            runCurrent()
            assertNull(ctrl.directions.value)
            assertEquals(camerasBeforeReroute, cameraCalls)
            assertEquals(1, routeCalls)
        }

    @Test
    fun farFromLineRefusedMatchWithSuccessfulApproachFallsBackCleanly() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line =
                listOf(
                    GeoPoint(47.010, 8.000),
                    GeoPoint(47.015, 8.000),
                )
            val userStart = GeoPoint(47.000, 8.000)
            val approach = stepRoute(listOf(userStart, line.first()), meters = 1_112.0, seconds = 120.0, "Approach")
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> RouteAnswer.Found(approach, "https://v.test") },
                    onTrace = { _, _, _ -> RouteAnswer.NoRoute(NoRouteReason.NotConnected) },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            ctrl.startSavedRoute(OpenTrack(Track("Refused far", listOf(line)), "Refused far", 16L), TravelMode.Walk, userStart)
            runCurrent()

            val dir = assertNotNull(ctrl.directions.value)
            val found = assertIs<RouteStatus.Found>(dir.status)
            assertTrue(dir.savedRoute!!.lineOnly)
            assertEquals(approach.meters, dir.savedRoute.approachMeters, 1.0)
            assertEquals(2, found.route.legs.size)
            assertFalse(dir.progress!!.offRoute)
        }

    @Test
    fun unreachableTraceRouteSkipsApproachRequestAndMultipartGapAddsBannerNote() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val farMultiPart =
                listOf(
                    listOf(GeoPoint(47.010, 8.000), GeoPoint(47.012, 8.000)),
                    // ~250 m gap (> 100 m) to second part.
                    listOf(GeoPoint(47.0145, 8.000), GeoPoint(47.016, 8.000)),
                )
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> RouteAnswer.Unreachable },
                    onTrace = { _, _, _ -> RouteAnswer.Unreachable },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            ctrl.startSavedRoute(
                OpenTrack(Track("Gapped", farMultiPart), "Gapped", 17L),
                TravelMode.Walk,
                position = GeoPoint(47.000, 8.000),
            )
            runCurrent()

            assertTrue(fake.routeCalls.isEmpty(), "Approach request must be skipped when /trace_route was unreachable")
            val dir = assertNotNull(ctrl.directions.value)
            assertTrue(dir.savedRoute!!.lineOnly)
            val note = assertNotNull(dir.savedRoute.lineOnlyNote)
            assertTrue(note.contains("This track has gaps; they are shown as straight lines."), "Got note: $note")
            assertEquals(4, (dir.status as RouteStatus.Found).route.points.size)
        }

    @Test
    fun startSavedRouteDispatchesFlattenAndProgressOntoWorkForTenThousandPoints() =
        runTest {
            val delegate = StandardTestDispatcher(testScheduler)
            var workDispatches = 0
            val trackingWork =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        workDispatches += 1
                        delegate.dispatch(context, block)
                    }
                }
            val tenThousand = List(10_000) { i -> GeoPoint(47.0 + i * 0.00001, 8.0) }
            val matched = stepRoute(listOf(tenThousand.first(), tenThousand.last()), meters = 11_000.0, seconds = 1_000.0)
            var workBeforeTrace = 0
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("no approach needed") },
                    onTrace = { _, _, _ ->
                        workBeforeTrace = workDispatches
                        RouteAnswer.Found(matched, "https://v.test")
                    },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = trackingWork)
            ctrl.startSavedRoute(OpenTrack(Track("10k", listOf(tenThousand)), "10k", 18L), TravelMode.Walk, tenThousand.first())
            // Before running work, flattenTrackLinesWithGaps has not populated line points on main thread.
            assertEquals(
                0,
                ctrl.directions.value!!
                    .savedRoute!!
                    .line.size,
            )
            runCurrent()

            assertTrue(workBeforeTrace >= 2, "flattenTrackLinesWithGaps and projectOnLine must run in work before trace")
            assertTrue(workDispatches > workBeforeTrace, "target projection, slice, and initial routeProgress must run in work")
            assertEquals(
                10_000,
                ctrl.directions.value!!
                    .savedRoute!!
                    .line.size,
            )
        }

    @Test
    fun tryAgainAfterFailedContinueSendsOneApproachRequestAndReturningToLineRecoversHealth() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val time = TestTimeSource()
            val line = listOf(GeoPoint(47.000, 8.000), GeoPoint(47.005, 8.000), GeoPoint(47.010, 8.000))
            val matched = stepRoute(line, meters = 1_110.0, seconds = 120.0)
            val health = ServiceHealth()
            var routeShouldFail = true
            val fake =
                FakeSavedRouting(
                    onRoute = { pts, _ ->
                        if (routeShouldFail) {
                            RouteAnswer.Unreachable
                        } else {
                            RouteAnswer.Found(stepRoute(listOf(pts.first(), pts.last()), meters = 200.0, seconds = 30.0), "https://v.test")
                        }
                    },
                    onTrace = { _, _, _ -> RouteAnswer.Found(matched, "https://v.test") },
                )
            val ctrl = DirectionsController(fake, backgroundScope, timeSource = time, work = d, health = health)
            ctrl.startSavedRoute(OpenTrack(Track("Retry", listOf(line)), "Retry", 19L), TravelMode.Car, line.first())
            runCurrent()

            val stray1 = GeoPoint(47.005, 8.003)
            val stray2 = GeoPoint(47.0052, 8.003)
            time += 30.seconds
            ctrl.guide(stray1)
            time += 1.seconds
            ctrl.guide(stray2)
            assertTrue(
                ctrl.directions.value!!
                    .progress!!
                    .offRoute,
            )

            // Continue fails as Unreachable -> noNewRoute = Unreachable and Routing fails in ServiceHealth.
            ctrl.routeAgainFrom(stray2)
            runCurrent()
            assertEquals(RouteStatus.Unreachable, ctrl.directions.value?.noNewRoute)
            assertEquals(setOf(ServicePart.Routing), health.missing.value)
            assertEquals(1, fake.routeCalls.size)
            assertEquals(1, fake.traceCalls.size)

            // Try again sends one /route request (no /trace_route) and clears health when it succeeds.
            routeShouldFail = false
            health.tryAgain()
            runCurrent()
            assertEquals(2, fake.routeCalls.size)
            assertEquals(1, fake.traceCalls.size)
            assertNull(ctrl.directions.value?.noNewRoute)
            assertEquals(emptySet(), health.missing.value)

            // Fail Continue from the approach leg, then walk back onto the saved line: health recovers on the line too.
            routeShouldFail = true
            time += 30.seconds
            ctrl.guide(GeoPoint(47.0052, 8.005))
            time += 1.seconds
            ctrl.guide(GeoPoint(47.0054, 8.005))
            assertTrue(
                ctrl.directions.value!!
                    .progress!!
                    .offRoute,
            )
            ctrl.routeAgainFrom(GeoPoint(47.0054, 8.005))
            runCurrent()
            assertEquals(RouteStatus.Unreachable, ctrl.directions.value?.noNewRoute)
            assertEquals(setOf(ServicePart.Routing), health.missing.value)

            time += 30.seconds
            ctrl.guide(GeoPoint(47.0054, 8.000))
            assertNull(ctrl.directions.value?.noNewRoute)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun coarseOrOldFirstPositionChangesNothingUntilFineFreshFixArrives() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line = listOf(GeoPoint(47.000, 8.000), GeoPoint(47.005, 8.000), GeoPoint(47.010, 8.000))
            val matched = stepRoute(line, meters = 1_110.0, seconds = 120.0)
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("approach not needed") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(matched, "https://v.test") },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            ctrl.startSavedRoute(OpenTrack(Track("Wait", listOf(line)), "Wait", 20L), TravelMode.Walk, position = null)
            assertEquals(RouteStatus.Locating, ctrl.directions.value?.status)

            // 1 km coarse fix and stale (> 5 s) fix change nothing while Locating, including initial startSavedRoute/located.
            ctrl.startSavedRoute(
                OpenTrack(Track("Wait coarse", listOf(line)), "Wait coarse", 22L),
                TravelMode.Walk,
                GeoPoint(47.020, 8.020),
                accuracyMeters = 1_000.0,
            )
            assertEquals(RouteStatus.Locating, ctrl.directions.value?.status)
            assertTrue(fake.traceCalls.isEmpty())

            ctrl.located(GeoPoint(47.020, 8.020), accuracyMeters = 1_000.0)
            ctrl.located(GeoPoint(47.020, 8.020), accuracyMeters = 5.0, age = 10.seconds)
            assertFalse(ctrl.guide(GeoPoint(47.020, 8.020), accuracyMeters = 1_000.0))
            assertFalse(ctrl.guide(GeoPoint(47.020, 8.020), accuracyMeters = 5.0, age = 10.seconds))
            runCurrent()
            assertEquals(RouteStatus.Locating, ctrl.directions.value?.status)
            assertTrue(fake.traceCalls.isEmpty())

            // Good fix arrives -> starts single trace request from that good position.
            assertTrue(ctrl.guide(line.first(), accuracyMeters = 5.0, age = 1.seconds))
            runCurrent()
            assertEquals(1, fake.traceCalls.size)
            assertIs<RouteStatus.Found>(ctrl.directions.value?.status)
            assertEquals(line.first(), ctrl.directions.value?.position)

            // Approximate-only permission stops looking right away and says so without waiting forever.
            ctrl.endGuidance()
            ctrl.startSavedRoute(
                OpenTrack(Track("Approx", listOf(line)), "Approx", 23L),
                TravelMode.Walk,
                GeoPoint(47.020, 8.020),
                accuracyMeters = 1_000.0,
            ) { NoLocationReason.Approximate }
            assertEquals(RouteStatus.NoLocation(NoLocationReason.Approximate), ctrl.directions.value?.status)
            assertEquals("Only approximate location is allowed", guidanceText(ctrl.directions.value!!, "Approx").title)
            assertFalse(ctrl.guide(GeoPoint(47.020, 8.020), accuracyMeters = 1_000.0))
            assertEquals(1, fake.traceCalls.size)
        }

    @Test
    fun savedRouteNeverRequestsTunnelOnlyTraceAttributes() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line = listOf(GeoPoint(47.000, 8.000), GeoPoint(47.005, 8.000), GeoPoint(47.010, 8.000))
            val matched = stepRoute(line, meters = 1_110.0, seconds = 120.0)
            var traceAttrCalls = 0
            val routing =
                object : Routing, TraceRouteRouting, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(stepRoute(listOf(points.first(), points.last()), 200.0, 30.0), "https://v.test")

                    override suspend fun traceRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        stopIndices: Set<Int>,
                    ): RouteAnswer = RouteAnswer.Found(matched, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String {
                        traceAttrCalls += 1
                        return """{"units":"kilometers","edges":[]}"""
                    }
                }
            val ctrl = DirectionsController(routing, backgroundScope, work = d)
            for (mode in listOf(TravelMode.Walk, TravelMode.Bike, TravelMode.Car)) {
                ctrl.startSavedRoute(OpenTrack(Track("Tunnel skip", listOf(line)), "Tunnel skip", 21L), mode, line.first())
                runCurrent()
                ctrl.guide(GeoPoint(47.005, 8.003))
                ctrl.guide(GeoPoint(47.0052, 8.003))
                ctrl.routeAgainFrom(GeoPoint(47.0052, 8.003))
                runCurrent()
                ctrl.endGuidance()
            }
            assertEquals(0, traceAttrCalls)
        }

    @Test
    fun carOutAndBackWithRealSplitValhallaAnswerFallsBackToLineOnlyFollowsRoundTurnAndArrives() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val time = TestTimeSource()
            val track = assertNotNull(Gpx.read(Fixtures.read("out-and-back.gpx")))
            val line = track.lines.single()
            val client =
                HttpClient(MockEngine) {
                    engine {
                        dispatcher = d
                        addHandler {
                            respond(
                                Fixtures.read("out-and-back-trace.valhalla.json"),
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                    }
                }
            val routing = HttpRouting(client, { listOf("https://v.test") }, timeSource = testScheduler.timeSource, work = d)
            val health = ServiceHealth()
            val ctrl = DirectionsController(routing, backgroundScope, timeSource = time, work = d, health = health)
            ctrl.startSavedRoute(OpenTrack(track, track.name ?: "Out and back", 22L), TravelMode.Car, line.first())
            runCurrent()

            val dir = assertNotNull(ctrl.directions.value)
            val found = assertIs<RouteStatus.Found>(dir.status)
            assertTrue(dir.savedRoute!!.lineOnly)
            assertEquals("Couldn't match to roads\u00A0· following the line", dir.savedRoute.lineOnlyNote)
            assertEquals(emptySet(), health.missing.value)
            assertTrue(found.route.meters > 2_250.0, "expected full ~2308 m track length, got ${found.route.meters}")

            for (i in 1 until line.size) {
                time += 1.seconds
                ctrl.guide(line[i], accuracyMeters = 5.0)
                val progress = assertNotNull(ctrl.directions.value?.progress)
                assertFalse(progress.offRoute, "unexpected offRoute at point $i/${line.lastIndex}")
            }
            val end = assertNotNull(ctrl.directions.value?.progress)
            assertTrue(end.arrived, "expected arrival back at start point")
            assertTrue(end.metersLeft < 15.0, "expected ~0 m left, got ${end.metersLeft}")
        }

    @Test
    fun matchedRouteStoppingHalfWayOrWrongLengthFallsBackToLineOnlyAndOnePartCoversTrackPasses() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val line = List(11) { i -> GeoPoint(47.0 + i * 0.001, 8.0) } // ~1,112 m
            val halfWay = stepRoute(line.take(6), meters = 556.0, seconds = 60.0)
            val halfFake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("no approach needed") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(halfWay, "https://v.test") },
                )
            val ctrlHalf = DirectionsController(halfFake, backgroundScope, work = d)
            ctrlHalf.startSavedRoute(OpenTrack(Track("Half", listOf(line)), "Half", 23L), TravelMode.Car, line.first())
            runCurrent()
            val halfDir = assertNotNull(ctrlHalf.directions.value)
            assertTrue(halfDir.savedRoute!!.lineOnly, "route ending > 100 m before track end must fall back to line-only")
            assertEquals("Couldn't match to roads\u00A0· following the line", halfDir.savedRoute.lineOnlyNote)
            assertTrue((halfDir.status as RouteStatus.Found).route.meters > 1_050.0)

            // Ends at line.last(), but length differs by > 25% (half the length).
            val shortShortcut = stepRoute(listOf(line.first(), line.last()), meters = 500.0, seconds = 60.0)
            val shortFake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("no approach needed") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(shortShortcut, "https://v.test") },
                )
            val ctrlShort = DirectionsController(shortFake, backgroundScope, work = d)
            ctrlShort.startSavedRoute(OpenTrack(Track("Short", listOf(line)), "Short", 24L), TravelMode.Car, line.first())
            runCurrent()
            assertTrue(
                ctrlShort.directions.value!!
                    .savedRoute!!
                    .lineOnly,
            )

            // > 25% longer than track or split across alternatives also falls back to line-only.
            val longDetour = stepRoute(line, meters = 1_500.0, seconds = 150.0)
            val longFake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("no approach needed") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(longDetour, "https://v.test") },
                )
            val ctrlLong = DirectionsController(longFake, backgroundScope, work = d)
            ctrlLong.startSavedRoute(OpenTrack(Track("Long", listOf(line)), "Long", 26L), TravelMode.Car, line.first())
            runCurrent()
            assertTrue(
                ctrlLong.directions.value!!
                    .savedRoute!!
                    .lineOnly,
            )

            val splitFake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("no approach needed") },
                    onTrace = { _, _, _ ->
                        RouteAnswer.Found(
                            stepRoute(line, meters = 1_112.0, seconds = 120.0),
                            "https://v.test",
                            alternatives = listOf(stepRoute(line.reversed(), meters = 1_112.0, seconds = 120.0)),
                        )
                    },
                )
            val ctrlSplit = DirectionsController(splitFake, backgroundScope, work = d)
            ctrlSplit.startSavedRoute(OpenTrack(Track("Split", listOf(line)), "Split", 27L), TravelMode.Car, line.first())
            runCurrent()
            assertTrue(
                ctrlSplit.directions.value!!
                    .savedRoute!!
                    .lineOnly,
            )

            assertFalse(
                matchedRouteCoversTrack(
                    stepRoute(listOf(line.first(), line.first()), meters = 200.0, seconds = 20.0),
                    listOf(line.first(), line.first()),
                ),
            )

            // Normal one-part answer matching end and length stays road-matched.
            val fullMatched = stepRoute(line, meters = 1_112.0, seconds = 120.0)
            val fullFake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("no approach needed") },
                    onTrace = { _, _, _ -> RouteAnswer.Found(fullMatched, "https://v.test") },
                )
            val ctrlFull = DirectionsController(fullFake, backgroundScope, work = d)
            ctrlFull.startSavedRoute(OpenTrack(Track("Full", listOf(line)), "Full", 25L), TravelMode.Car, line.first())
            runCurrent()
            assertFalse(
                ctrlFull.directions.value!!
                    .savedRoute!!
                    .lineOnly,
            )
        }

    @Test
    fun startSavedRouteLineOnlySimplifiesDenseFortyThousandPointTrack() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val dense =
                (0 until 40_000).map { i ->
                    val angle = (i.toDouble() / 39_999.0) * (kotlin.math.PI / 2.0)
                    GeoPoint(47.0 + 0.01 * kotlin.math.sin(angle), 8.0 + 0.01 * (1.0 - kotlin.math.cos(angle)))
                }
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("no approach needed") },
                    onTrace = { _, _, _ -> RouteAnswer.NoRoute(NoRouteReason.NotConnected) },
                )
            val ctrl = DirectionsController(fake, backgroundScope, work = d)
            ctrl.startSavedRoute(OpenTrack(Track("Dense", listOf(dense)), "Dense", 28L), TravelMode.Walk, dense.first())
            runCurrent()

            val dir = assertNotNull(ctrl.directions.value)
            val saved = assertNotNull(dir.savedRoute)
            assertTrue(saved.lineOnly)
            assertEquals(40_000, saved.line.size)
            val found = assertIs<RouteStatus.Found>(dir.status)
            assertTrue(found.route.points.size <= MAX_TRACE_POINTS, "route points=${found.route.points.size}")
        }

    @Test
    fun tryAgainOnDenseOutAndBackTrackScalesSimplifiedAlongToFullMatchedRoute() =
        runTest {
            val d = StandardTestDispatcher(testScheduler)
            val time = TestTimeSource()

            fun at(
                north: Double,
                east: Double = 0.0,
            ) = GeoPoint(47.0 + north / 111_195.0, 8.0 + east / 75_836.0)

            // 16,002 points (~6,734 m raw, ~2,030 m simplified): 8,000 zigzag points out at east=0..0.4 m,
            // 30 m across at north=1,000 m, and 8,000 zigzag points back at east=30..30.4 m.
            val dense = ArrayList<GeoPoint>(16_002)
            for (i in 0 until 8_000) {
                dense += at((i.toDouble() / 8_000.0) * 1_000.0, if (i % 2 == 0) 0.0 else 0.4)
            }
            dense += at(1_000.0, 0.0)
            dense += at(1_000.0, 30.0)
            for (i in 0 until 8_000) {
                dense += at(1_000.0 - (i.toDouble() / 8_000.0) * 1_000.0, if (i % 2 == 0) 30.0 else 30.4)
            }
            val rawMeters = cumulativeMeters(dense).last()
            val health = ServiceHealth()
            var traceShouldFail = true
            val fake =
                FakeSavedRouting(
                    onRoute = { _, _ -> error("approach not needed within 50 m") },
                    onTrace = { _, _, _ ->
                        if (traceShouldFail) {
                            RouteAnswer.Unreachable
                        } else {
                            RouteAnswer.Found(stepRoute(dense, meters = rawMeters, seconds = 600.0), "https://v.test")
                        }
                    },
                )
            val ctrl = DirectionsController(fake, backgroundScope, health = health, timeSource = time, work = d)
            ctrl.startSavedRoute(
                OpenTrack(Track("Dense out and back", listOf(dense)), "Dense out and back", 29L),
                TravelMode.Walk,
                dense.first(),
            )
            runCurrent()
            assertTrue(
                ctrl.directions.value!!
                    .savedRoute!!
                    .lineOnly,
            )
            assertEquals(setOf(ServicePart.Routing), health.missing.value)

            // Walk out, round the turn, and move 300 m down the inbound leg (~1,330 m on the 2,030 m simplified route,
            // then step to the midpoint 15 m from both passes).
            time += 600.seconds
            ctrl.guide(at(500.0, 0.0), accuracyMeters = 5.0)
            time += 600.seconds
            ctrl.guide(at(1_000.0, 0.0), accuracyMeters = 5.0)
            time += 60.seconds
            ctrl.guide(at(1_000.0, 30.0), accuracyMeters = 5.0)
            time += 300.seconds
            ctrl.guide(at(700.0, 30.0), accuracyMeters = 5.0)
            time += 30.seconds
            ctrl.guide(at(700.0, 15.0), accuracyMeters = 5.0)

            // Now trace succeeds with the unsimplified ~6,734 m route (turnaround at ~3,350 m).
            // Unscaled lastAlong (~1,330 m) would pick the outbound pass (~2,345 m) instead of inbound (~4,385 m).
            traceShouldFail = false
            health.tryAgain()
            runCurrent()

            val updated = assertNotNull(ctrl.directions.value?.savedRoute)
            assertFalse(updated.lineOnly)
            assertTrue(
                updated.joinedAlongMeters > rawMeters * 0.5,
                "expected inbound pass past turnaround (~${rawMeters * 0.65} m), got ${updated.joinedAlongMeters} m",
            )
        }
}
