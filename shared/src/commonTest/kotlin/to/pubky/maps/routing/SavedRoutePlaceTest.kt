package to.pubky.maps.routing

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * The place on a saved line ([SavedLineLocator]): rows of positions through [DirectionsController].
 * The place moves only on the line inside its window; off it the user is told and taps Continue
 * from here ([DirectionsController.routeAgainFrom]), which looks once along the whole line.
 */
class SavedRoutePlaceTest {
    /** A point [north] metres north and [east] metres east of 47° N, 8° E. */
    private fun at(
        north: Double,
        east: Double = 0.0,
    ) = GeoPoint(47.0 + north / 111_195.0, 8.0 + east / 75_836.0)

    private class Routes(
        private val matched: Route,
    ) : Routing,
        TraceRouteRouting {
        val routeCalls = ArrayList<List<GeoPoint>>()

        override suspend fun route(
            points: List<GeoPoint>,
            mode: TravelMode,
        ): RouteAnswer {
            routeCalls += points
            return RouteAnswer.Found(buildLineOnlyRoute(listOf(points.first(), points.last()), mode), "https://v.test")
        }

        override suspend fun traceRoute(
            points: List<GeoPoint>,
            mode: TravelMode,
            vehicle: VehicleProfile,
            stopIndices: Set<Int>,
        ): RouteAnswer = RouteAnswer.Found(matched, "https://v.test")
    }

    private class Guided(
        val ctrl: DirectionsController,
        val routes: Routes,
        val time: TestTimeSource,
        val scope: TestScope,
    ) {
        /** One position [after] the last one (a second); returns the progress after it. */
        fun fix(
            point: GeoPoint,
            accuracy: Double = 5.0,
            after: kotlin.time.Duration = 1.seconds,
        ): RouteProgress {
            time += after
            ctrl.guide(point, accuracy)
            scope.runCurrent()
            return assertNotNull(ctrl.directions.value?.progress)
        }

        /** Taps Continue from here at [point]. */
        fun continueFrom(point: GeoPoint) {
            assertEquals(CONTINUE_FROM_HERE, guidanceText(directions, "Row").actionLabel)
            ctrl.routeAgainFrom(point)
            scope.runCurrent()
        }

        val directions: Directions get() = assertNotNull(ctrl.directions.value)
    }

    private fun TestScope.guided(
        line: List<GeoPoint>,
        mode: TravelMode,
        start: GeoPoint,
    ): Guided {
        val routes = Routes(buildLineOnlyRoute(line, mode))
        val time = TestTimeSource()
        val ctrl =
            DirectionsController(
                routes,
                backgroundScope,
                timeSource = time,
                work = StandardTestDispatcher(testScheduler),
            )
        ctrl.startSavedRoute(OpenTrack(Track("Row", listOf(line)), "Row", 1L), mode, start)
        runCurrent()
        return Guided(ctrl, routes, time, this)
    }

    /** Out [length] metres north and back on exactly the same line, a point every 50 m. */
    private fun outAndBack(length: Double): List<GeoPoint> {
        val out = (0..(length / 50).toInt()).map { at(it * 50.0) }
        return out + out.reversed().drop(1)
    }

    /** The point [along] metres along an out-and-back of [length]. */
    private fun onOutAndBack(
        length: Double,
        along: Double,
    ) = at(if (along <= length) along else 2 * length - along)

    /**
     * Goes from [from] to [to] metres along the saved line ([total] metres long) at [step] metres a
     * second, at [point] of each, checking the user stays on the route and what is left follows.
     */
    private fun Guided.follow(
        from: Double,
        to: Double,
        step: Double,
        total: Double,
        point: (Double) -> GeoPoint,
    ): RouteProgress {
        var along = from
        var progress = assertNotNull(directions.progress)
        while (along + step <= to) {
            along += step
            progress = fix(point(along))
            assertFalse(progress.offRoute, "on the line at $along m")
            assertTrue(abs(progress.metersLeft - (total - along)) < 10.0, "at $along m, ${progress.metersLeft} m left")
        }
        return progress
    }

    @Test
    fun anOutAndBackOnExactlyTheSameLineGoesOnOverTheTurn() =
        runTest {
            val g = guided(outAndBack(1_000.0), TravelMode.Car, at(0.0))
            val end = g.follow(0.0, 1_990.0, 20.0, 2_000.0) { onOutAndBack(1_000.0, it) }
            assertTrue(abs(end.metersLeft - 10.0) < 10.0, "left ${end.metersLeft}")
            assertTrue(end.arrived)
            assertTrue(g.routes.routeCalls.isEmpty())
        }

    @Test
    fun aThreePointTrackThereAndBackGoesOnOverTheTurn() =
        runTest {
            val g = guided(listOf(at(0.0), at(600.0), at(0.0)), TravelMode.Walk, at(0.0))
            val back = g.follow(0.0, 1_100.0, 2.0, 1_200.0) { onOutAndBack(600.0, it) }
            assertFalse(back.arrived)
            assertTrue(abs(back.metersLeft - 100.0) < 10.0, "left ${back.metersLeft}")
        }

    @Test
    fun aSlowWalkAtHalfAMetreASecondIsFollowed() =
        runTest {
            val g = guided(listOf(at(0.0), at(400.0), at(400.0, 400.0)), TravelMode.Walk, at(0.0))
            g.follow(0.0, 150.0, 0.5, 800.0) { at(it) }
        }

    @Test
    fun sixtySecondsWithoutSignalAtEightyOverTheTurnSaysOffTheRouteAndOneTapGoesOnOnTheWayBack() =
        runTest {
            val g = guided(outAndBack(1_500.0), TravelMode.Car, at(0.0))
            g.follow(0.0, 1_000.0, 22.0, 3_000.0) { onOutAndBack(1_500.0, it) }
            // No estimate on a saved route: the place stays while no position comes.
            g.time += 30.seconds
            g.ctrl.tickGuidance()
            assertFalse(g.directions.positionEstimated)
            // 60 s at 80 km/h: 1,333 m on, at 2,323 m, on the way back 667 m from the start.
            var along = 990.0 + 1_333.0
            val first = g.fix(onOutAndBack(1_500.0, along), after = 30.seconds)
            assertFalse(first.offRoute, "one position off its window is not yet off the route")
            along += 22.0
            val second = g.fix(onOutAndBack(1_500.0, along))
            assertTrue(second.offRoute, "the second one is")
            assertTrue(abs(second.along - 990.0) < 10.0, "the place stayed: ${second.along}")
            assertTrue(g.routes.routeCalls.isEmpty(), "no new route by itself")
            g.continueFrom(onOutAndBack(1_500.0, along))
            assertTrue(g.routes.routeCalls.isEmpty(), "on the line: no approach")
            val found = assertIs<RouteStatus.Found>(g.directions.status)
            assertTrue(abs(found.route.meters - (3_000.0 - along)) < 10.0, "on the way back: ${found.route.meters} m left")
            along += 22.0
            val progress = g.fix(onOutAndBack(1_500.0, along))
            assertFalse(progress.offRoute)
            assertTrue(abs(progress.metersLeft - (3_000.0 - along)) < 10.0, "left ${progress.metersLeft}")
        }

    @Test
    fun oneWildPositionTwoKilometresAheadAfterOneSecondMovesNothing() =
        runTest {
            val g = guided(listOf(at(0.0), at(1_500.0), at(3_000.0)), TravelMode.Walk, at(0.0))
            g.follow(0.0, 300.0, 1.5, 3_000.0) { at(it) }
            val wild = g.fix(at(2_300.0))
            assertTrue(abs(wild.along - 300.0) < 5.0, "the place stayed: ${wild.along}")
            assertFalse(wild.offRoute)
            assertFalse(wild.arrived)
            g.follow(300.0, 330.0, 1.5, 3_000.0) { at(it) }
        }

    @Test
    fun oneWildPositionAtTheEndDoesNotArrive() =
        runTest {
            val g = guided(listOf(at(0.0), at(1_000.0)), TravelMode.Walk, at(0.0))
            g.follow(0.0, 300.0, 1.5, 1_000.0) { at(it) }
            val wild = g.fix(at(995.0))
            assertFalse(wild.arrived)
            assertTrue(abs(wild.along - 300.0) < 5.0, "the place stayed: ${wild.along}")
            assertEquals(null, g.directions.arrivedAt)
        }

    @Test
    fun aPositionOneKilometreInaccurateChangesNothing() =
        runTest {
            val g = guided(listOf(at(0.0), at(1_500.0), at(3_000.0)), TravelMode.Walk, at(0.0))
            g.follow(0.0, 300.0, 1.5, 3_000.0) { at(it) }
            g.fix(at(0.0, 900.0))
            val before = g.directions
            g.time += 1.seconds
            assertFalse(g.ctrl.guide(at(2_300.0), 1_000.0), "not taken")
            g.time += 1.seconds
            assertFalse(g.ctrl.guide(at(0.0, 900.0), 1_000.0), "not counted as off the route")
            runCurrent()
            assertEquals(before, g.directions)
            assertTrue(g.routes.routeCalls.isEmpty())
            val good = g.fix(at(301.5))
            assertFalse(good.offRoute)
            assertTrue(abs(good.along - 301.5) < 5.0, "next good position: ${good.along}")
        }

    @Test
    fun aFigureEightKeepsEachPassAtTheCrossing() =
        runTest {
            // (0,0) -> (1000,1000) -> (1000,0) -> (0,1000) -> (0,0): the diagonals cross at (500,500).
            val line = listOf(at(0.0), at(1_000.0, 1_000.0), at(1_000.0, 0.0), at(0.0, 1_000.0), at(0.0, 0.0))
            val route = buildLineOnlyRoute(line, TravelMode.Walk)
            val g = guided(line, TravelMode.Walk, at(0.0))
            g.follow(0.0, 4_800.0, 10.0, route.meters) { pointAtAlong(route, it) }
        }

    @Test
    fun turningBackBeforeTheTurnSaysOffTheRouteAndATapTakesTheWayBack() =
        runTest {
            val g = guided(outAndBack(1_000.0), TravelMode.Walk, at(0.0))
            g.follow(0.0, 800.0, 2.0, 2_000.0) { at(it) }
            var north = 800.0
            var progress = assertNotNull(g.directions.progress)
            while (!progress.offRoute) {
                north -= 2.0
                progress = g.fix(at(north))
                assertTrue(abs(progress.along - 800.0) < 1.0, "never back: ${progress.along}")
            }
            assertTrue(north < 750.0, "off the route only past the 50 m behind: $north m")
            assertTrue(g.routes.routeCalls.isEmpty())
            g.continueFrom(at(north))
            val found = assertIs<RouteStatus.Found>(g.directions.status)
            assertTrue(abs(found.route.meters - north) < 10.0, "the way back is what is left: ${found.route.meters} m")
            g.follow(2_000.0 - north, 1_900.0, 2.0, 2_000.0) { onOutAndBack(1_000.0, it) }
        }

    @Test
    fun steppingAsideToAViewpointOnTheWayOutContinuesOnTheWayOut() =
        runTest {
            val g = guided(outAndBack(1_000.0), TravelMode.Walk, at(0.0))
            g.follow(0.0, 800.0, 2.0, 2_000.0) { at(it) }
            g.fix(at(797.0, 100.0))
            assertTrue(g.fix(at(797.0, 100.0)).offRoute)
            g.continueFrom(at(797.0, 100.0))
            val asked = g.routes.routeCalls.single()
            assertTrue(metersBetween(asked.last(), at(797.0)) < 5.0, "back to the way out: ${asked.last()}")
            val found = assertIs<RouteStatus.Found>(g.directions.status)
            assertTrue(abs(found.route.meters - (100.0 + 2_000.0 - 797.0)) < 10.0, "the summit still ahead: ${found.route.meters}")
        }

    @Test
    fun aLoopTakenUpAtItsTrailheadStartsItAgainInsteadOfArriving() =
        runTest {
            val loop = listOf(at(0.0), at(500.0), at(500.0, 500.0), at(0.0, 500.0), at(0.0))
            val g = guided(loop, TravelMode.Walk, at(0.0))
            g.follow(0.0, 200.0, 2.0, 2_000.0) { at(it) }
            // Back at the trailhead, 20 m from the first leg and 10 m from the closing one.
            g.fix(at(10.0, 20.0))
            assertTrue(g.fix(at(10.0, 20.0)).offRoute)
            g.continueFrom(at(10.0, 20.0))
            val progress = g.fix(at(12.0))
            assertFalse(progress.arrived)
            assertTrue(abs(progress.metersLeft - 1_988.0) < 10.0, "the loop again: ${progress.metersLeft}")
        }

    @Test
    fun aTrackOfTwoPointsJoinedInTheMiddleStartsThere() =
        runTest {
            val g = guided(listOf(at(0.0), at(2_000.0)), TravelMode.Walk, at(1_000.0, 10.0))
            val found = assertIs<RouteStatus.Found>(g.directions.status)
            assertTrue(abs(found.route.meters - 1_000.0) < 20.0, "sliced at the join: ${found.route.meters}")
            assertFalse(assertNotNull(g.directions.progress).offRoute)
            val progress = g.fix(at(1_020.0))
            assertFalse(progress.offRoute)
            assertTrue(abs(progress.metersLeft - 980.0) < 20.0, "left ${progress.metersLeft}")
        }

    @Test
    fun leavingOutOneKilometreAndTappingLeadsToTheLineAhead() =
        runTest {
            val g = guided(listOf(at(0.0), at(1_500.0), at(3_000.0)), TravelMode.Car, at(0.0))
            g.follow(0.0, 500.0, 20.0, 3_000.0) { at(it) }
            // A road 300 m east of the line from 500 m to 1,500 m: off the route, nothing asked by itself.
            var north = 500.0
            var progress = assertNotNull(g.directions.progress)
            for (east in listOf(100.0, 200.0, 300.0)) {
                north += 20.0
                progress = g.fix(at(north, east))
            }
            while (north < 1_500.0) {
                north += 20.0
                progress = g.fix(at(north, 300.0))
            }
            assertTrue(progress.offRoute)
            assertTrue(g.routes.routeCalls.isEmpty(), "no new route by itself: ${g.routes.routeCalls}")
            g.continueFrom(at(north, 300.0))
            val asked = g.routes.routeCalls.single()
            assertTrue(metersBetween(asked.last(), at(north)) < 5.0, "an approach to the line ahead: ${asked.last()}")
            val found = assertIs<RouteStatus.Found>(g.directions.status)
            assertTrue(abs(found.route.meters - (3_000.0 - north + 300.0)) < 10.0, "approach and the rest: ${found.route.meters}")
            for (east in listOf(250.0, 150.0, 50.0, 0.0)) progress = g.fix(at(north, east))
            g.follow(north, north + 300.0, 20.0, 3_000.0) { at(it) }
        }

    @Test
    fun aPositionLooksAtFewSegmentsOfATrackOfFifteenThousandPoints() {
        val line = (0 until 15_000).map { at(it * 2.0) }
        val route = buildLineOnlyRoute(line, TravelMode.Bike)
        val time = TestTimeSource()
        val locator = SavedLineLocator(route, startMark = time.markNow())
        var north = 0.0
        repeat(500) {
            time += 1.seconds
            north += 5.0
            val fix = assertNotNull(locator.locate(at(north, 3.0), 5.0, time.markNow()))
            assertTrue(fix.onLine)
        }
        assertTrue(abs(locator.place - north) < 1.0)
        assertTrue(locator.segmentsLooked < 200L * 500, "looked at ${locator.segmentsLooked} segments for 500 positions")
        assertTrue(locator.segmentsLooked / 500 < 60, "about ${locator.segmentsLooked / 500} a position")
    }

    @Test
    fun sliceRouteFromCutsATwoPointRoute() {
        val route = buildLineOnlyRoute(listOf(at(0.0), at(2_000.0)), TravelMode.Walk)
        val sliced = sliceRouteFrom(route, 500.0)
        assertEquals(2, sliced.points.size)
        assertTrue(abs(metersBetween(sliced.points.first(), at(500.0))) < 1.0)
        assertTrue(abs(sliced.meters - 1_500.0) < 5.0)

        val almostEnd = sliceRouteFrom(route, route.meters - 1e-12)
        assertEquals(listOf(at(2_000.0), at(2_000.0)), almostEnd.points)
        assertEquals(0.0, almostEnd.meters, 0.01)
    }

    @Test
    fun startingAtTheEndOfATwoPointTrackArrives() =
        runTest {
            val g = guided(listOf(at(0.0), at(2_000.0)), TravelMode.Walk, at(2_000.0))
            assertTrue(assertNotNull(g.directions.progress).arrived)
            assertTrue(g.fix(at(2_000.0)).arrived)
        }

    @Test
    fun continueFromHereAtTheEndOfATwoPointTrackArrives() =
        runTest {
            val g = guided(listOf(at(0.0), at(2_000.0)), TravelMode.Walk, at(0.0))
            g.follow(0.0, 1_900.0, 2.0, 2_000.0) { at(it) }
            g.fix(at(2_000.0, 100.0))
            assertTrue(g.fix(at(2_000.0, 100.0)).offRoute)
            g.continueFrom(at(2_000.0))
            assertTrue(g.routes.routeCalls.isEmpty())
            assertTrue(assertNotNull(g.directions.progress).arrived)
            assertTrue(g.fix(at(2_000.0)).arrived)
        }

    @Test
    fun continueOnAJitteredSinglePassAtThirtyFiveMetresTakesTheNearestPoint() {
        val line = listOf(at(0.0), at(450.0), at(455.0, 8.0), at(458.0), at(460.0), at(500.0))
        val route = buildLineOnlyRoute(line, TravelMode.Walk)
        val place = continuePlaceOnLine(route, at(500.0, 35.0), lastAlong = 400.0)
        assertTrue(place.along > 500.0 && place.off <= 36.0, "expected nearest end at ~510 m (35 m off), got $place")
    }

    @Test
    fun continueOnAJitteredSinglePassAtThreeHundredMetresTakesTheNearestPoint() {
        val line = listOf(at(0.0), at(280.0), at(290.0, 8.0), at(300.0), at(400.0), at(500.0))
        val route = buildLineOnlyRoute(line, TravelMode.Car)
        val place = continuePlaceOnLine(route, at(400.0, 300.0), lastAlong = 100.0)
        assertTrue(place.along > 395.0 && place.off <= 301.0, "expected nearest at ~405 m (300 m off), got $place")
    }

    @Test
    fun continueNearTurnaroundUnderNearGivesWayOutFirstThenWayBack() {
        val route = buildLineOnlyRoute(outAndBack(1_000.0), TravelMode.Walk)
        val user = at(980.0, 20.0)
        val outbound = continuePlaceOnLine(route, user, lastAlong = 940.0)
        assertTrue(outbound.along in 975.0..985.0, "expected outbound pass ~980 m, got $outbound")
        val inbound = continuePlaceOnLine(route, user, lastAlong = 1_040.0)
        assertTrue(inbound.along in 1_015.0..1_025.0, "expected inbound pass ~1020 m, got $inbound")
    }

    @Test
    fun nearestInWindowPicksClosestStretchWhenLateSegmentNarrowsNearBand() {
        // Seg 0 passes 6 m east of user (along ~20, |20 - 45| = 25 m from place=45).
        // Seg 1 moves past 15 m away (> 6 + 5), splitting the runs.
        // Seg 2..3 return 0.5 m east of user (along ~73.7, |73.7 - 45| = 28.7 m from place=45).
        // With near = 0.5 + 5.0 = 5.5 m, seg 0 (6 m) drops out so seg 2..3 wins even though
        // seg 0 is closer in along-distance to place=45.
        val line =
            listOf(
                at(0.0, 6.0),
                at(40.0, 6.0),
                at(40.0, 15.0),
                at(20.0, 0.5),
                at(0.0, 0.5),
            )
        val route = buildLineOnlyRoute(line, TravelMode.Walk)
        val time = TestTimeSource()
        val locator = SavedLineLocator(route, startAlong = 45.0, startMark = time.markNow())
        time += 5.seconds
        val fix = assertNotNull(locator.locate(at(20.0, 0.0), 5.0, time.markNow()))
        assertTrue(fix.onLine)
        assertTrue(fix.progress.along > 70.0, "expected late closer stretch ~73.7 m along, got ${fix.progress.along}")
    }

    @Test
    fun nearestInWindowPrefersAfterPlaceWithinTieMeters() {
        // Outbound leg (0..40) is 0.0 m off at along=30 (< place=45), while inbound leg (40..80)
        // is ~0.09 m off at along=50 (> place=45) — strictly farther, but within WINDOW_TIE_METERS
        // (0.5 m), so the tie-breaker advances place past 45 m to ~50 m.
        val line = listOf(at(0.0, 0.0), at(40.0, 0.0), at(0.0, 0.35))
        val route = buildLineOnlyRoute(line, TravelMode.Walk)
        val time = TestTimeSource()
        val locator = SavedLineLocator(route, startAlong = 45.0, startMark = time.markNow())
        time += 2.seconds
        val fix = assertNotNull(locator.locate(at(30.0, 0.0), 5.0, time.markNow()))
        assertTrue(fix.onLine)
        assertTrue(fix.progress.along >= 49.5, "expected progress ~50 m on second leg, got ${fix.progress.along}")
    }

    @Test
    fun buildLineOnlyRouteSimplifiesDenseTracksBeyondMaxTracePoints() {
        val cornerIndex = 20_000
        val denseL =
            (0 until cornerIndex).map { at(it * 0.1, 0.0) } +
                (0..20_000).map { at(2_000.0, it * 0.1) }
        val routeL = buildLineOnlyRoute(denseL, TravelMode.Walk)
        assertTrue(routeL.points.size in 3..MAX_TRACE_POINTS, "size=${routeL.points.size}")
        assertEquals(denseL.first(), routeL.points.first())
        assertEquals(denseL.last(), routeL.points.last())
        assertTrue(routeL.points.any { metersBetween(it, denseL[cornerIndex]) < 1.0 })
        assertTrue(abs(routeL.meters - cumulativeMeters(denseL).last()) < 5.0)

        // Quarter-circle arc of 40,000 points preserves curve shape and stays under the point cap.
        val radius = 1_000.0
        val denseArc =
            (0 until 40_000).map { i ->
                val angle = (i.toDouble() / 39_999.0) * (kotlin.math.PI / 2.0)
                at(radius * kotlin.math.sin(angle), radius * (1.0 - kotlin.math.cos(angle)))
            }
        val routeArc = buildLineOnlyRoute(denseArc, TravelMode.Bike)
        assertTrue(routeArc.points.size in 10..MAX_TRACE_POINTS, "arc size=${routeArc.points.size}")
        assertEquals(denseArc.first(), routeArc.points.first())
        assertEquals(denseArc.last(), routeArc.points.last())
        assertTrue(abs(routeArc.meters - cumulativeMeters(denseArc).last()) < 10.0)
    }

    @Test
    fun buildLineOnlyRouteKeepsOriginalPointsWhenSimplificationCollapsesToZeroLength() {
        // Closed 16,000-point loop with radius 0.5 m around at(0, 0): every point is <= 1.0 m from
        // start == end, so Douglas-Peucker collapses to [start, end] (0 m), while the path is ~314 m.
        val laps = 100
        val pointsPerLap = 160
        val totalPoints = laps * pointsPerLap
        val smallLoop =
            List(totalPoints) { i ->
                val step = if (i == totalPoints - 1) 0 else i % pointsPerLap
                val angle = (step.toDouble() / pointsPerLap) * (2.0 * kotlin.math.PI)
                at(0.5 * kotlin.math.sin(angle), 0.5 * kotlin.math.cos(angle))
            }
        assertEquals(smallLoop.first(), smallLoop.last())
        val rawMeters = cumulativeMeters(smallLoop).last()
        assertTrue(rawMeters > 300.0, "expected rawMeters > 300, got $rawMeters")

        val route = buildLineOnlyRoute(smallLoop, TravelMode.Walk)
        assertEquals(smallLoop.size, route.points.size)
        assertEquals(smallLoop, route.points)
        assertEquals(rawMeters, route.meters, 1e-6)

        val time = TestTimeSource()
        val locator = SavedLineLocator(route, startMark = time.markNow())
        time += 5.seconds
        val fix = assertNotNull(locator.locate(smallLoop.first(), 5.0, time.markNow()))
        assertTrue(fix.onLine)
        assertFalse(fix.progress.arrived, "small closed track must not arrive immediately at start")
    }

    @Test
    fun scaleSavedAlongMapsProgressAcrossDifferentRouteLengths() {
        val shortRoute = buildLineOnlyRoute(listOf(at(0.0), at(1_000.0)), TravelMode.Walk)
        val longRoute = buildLineOnlyRoute(listOf(at(0.0), at(3_000.0)), TravelMode.Walk)
        val expected = 600.0 * longRoute.meters / shortRoute.meters
        assertEquals(expected, scaleSavedAlong(600.0, shortRoute, longRoute), 1e-6)
        assertEquals(longRoute.meters, scaleSavedAlong(shortRoute.meters * 1.5, shortRoute, longRoute), 1e-6)
        assertEquals(600.0, scaleSavedAlong(600.0, null, longRoute))
        assertEquals(600.0, scaleSavedAlong(600.0, shortRoute, shortRoute))
        assertEquals(0.0, scaleSavedAlong(0.0, shortRoute, longRoute))
        assertEquals(0.0, scaleSavedAlong(Double.NaN, shortRoute, longRoute))
    }
}
