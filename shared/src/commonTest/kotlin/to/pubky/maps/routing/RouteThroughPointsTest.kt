package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals

class RouteThroughPointsTest {
    private val a = RouteStop("osm:node/1", GeoPoint(47.0, 8.0), "A")
    private val b = RouteStop("osm:node/2", GeoPoint(47.1, 8.1), "B")
    private val c = RouteStop("osm:node/3", GeoPoint(47.2, 8.2), "C")
    private val x = RouteStop("osm:node/4", GeoPoint(47.3, 8.3), "X")

    private fun tp(
        n: Int,
        leg: Int,
    ) = RouteThroughPoint(GeoPoint(46.0 + n / 100.0, 7.0), legIndex = leg)

    @Test
    fun aPointKeepsTheStopItLeadsTo() {
        val points = listOf(tp(0, 0), tp(1, 1), tp(2, 2))
        // B removed (at index 1): the point before B now leads to the end, as the one after it.
        assertEquals(listOf(0, 1, 1), throughPointsOnStopRemoved(points, at = 1).map { it.legIndex })
        // A stop put first (at index 0): every point still leads to its own stop.
        assertEquals(listOf(1, 2, 3), throughPointsOnStopInserted(points, at = 0).map { it.legIndex })
        // A stop put in between (at index 1): the point before B stays before B.
        assertEquals(listOf(0, 2, 3), throughPointsOnStopInserted(points, at = 1).map { it.legIndex })
        // A stop added before the end (at index 2): the point on the way to the end still leads to the end.
        assertEquals(listOf(0, 1, 3), throughPointsOnStopInserted(points, at = 2).map { it.legIndex })
    }

    @Test
    fun reachedStopsDropThePointsBeforeThemByTheirPlaceNotByACount() {
        // X was put first while A was still ahead: reaching A drops the point between X and A.
        val stops = listOf(x, a, b)
        val points = listOf(tp(0, 0), tp(1, 1), tp(2, 2), tp(3, 3))
        val remaining =
            stopsAndThroughAfterProgress(
                stops = stops,
                stopSources = listOf(-1, 0, 1),
                points = points,
                reachedBefore = 1,
                passed = emptyList(),
            )
        assertEquals(listOf(x, b), remaining.stops)
        assertEquals(listOf(-1, 1), remaining.stopSources)
        assertEquals(listOf(tp(2, 1), tp(3, 2)), remaining.throughPoints)
    }

    @Test
    fun duplicateStopsKeepPointsOnTheirOwnLegsWhenFirstIsReached() {
        val stops = listOf(a, b, a)
        val points = listOf(tp(0, 0), tp(1, 1), tp(2, 2), tp(3, 3))
        // Remove the first A (index 0): p0 and p1 share leg 0 (before B), p2 stays before the second A, p3 after it.
        assertEquals(listOf(0, 0, 1, 2), throughPointsOnStopRemoved(points, at = 0).map { it.legIndex })
        // Put A in front (index 0): every point shifts up by one leg.
        val shifted = throughPointsOnStopInserted(points, at = 0)
        assertEquals(listOf(1, 2, 3, 4), shifted.map { it.legIndex })

        // Reach the first A in [A, B, A]: B becomes leg 0, second A becomes leg 1.
        val remaining =
            stopsAndThroughAfterProgress(
                stops = stops,
                stopSources = listOf(0, 1, 2),
                points = points,
                reachedBefore = 1,
                passed = emptyList(),
            )
        assertEquals(listOf(b, a), remaining.stops)
        assertEquals(listOf(1, 2), remaining.stopSources)
        assertEquals(listOf(tp(1, 0), tp(2, 1), tp(3, 2)), remaining.throughPoints)

        // Put A in front of [A, B, A] and reach the old first A: the newly prepended A stays at index 0.
        val remainingPrepended =
            stopsAndThroughAfterProgress(
                stops = listOf(a, a, b, a),
                stopSources = listOf(-1, 0, 1, 2),
                points = shifted,
                reachedBefore = 1,
                passed = emptyList(),
            )
        assertEquals(listOf(a, b, a), remainingPrepended.stops)
        assertEquals(listOf(-1, 1, 2), remainingPrepended.stopSources)
        assertEquals(listOf(tp(1, 1), tp(2, 2), tp(3, 3)), remainingPrepended.throughPoints)

        // Skip the first A in [A, B, A], then reach the skipped first A while rebuilding: the second A stays!
        val remainingAfterSkip =
            stopsAndThroughAfterProgress(
                stops = listOf(b, a),
                stopSources = listOf(1, 2),
                points = throughPointsOnStopRemoved(points, at = 0),
                reachedBefore = 1,
                passed = listOf(tp(0, 0).point),
            )
        assertEquals(listOf(b, a), remainingAfterSkip.stops)
        assertEquals(listOf(1, 2), remainingAfterSkip.stopSources)
        assertEquals(listOf(tp(1, 0), tp(2, 1), tp(3, 2)), remainingAfterSkip.throughPoints)
    }

    @Test
    fun passedPointsLeaveWhereverTheyAreInTheList() {
        val points = listOf(tp(0, 0), tp(1, 1), tp(2, 1))
        val remaining =
            stopsAndThroughAfterProgress(
                stops = listOf(x, a),
                stopSources = listOf(-1, 0),
                points = points,
                reachedBefore = 0,
                passed = listOf(tp(1, 0).point),
            )
        assertEquals(listOf(x, a), remaining.stops)
        assertEquals(listOf(tp(0, 0), tp(2, 1)), remaining.throughPoints)
    }

    @Test
    fun turningRoundMirrorsTheLegs() {
        val points = listOf(tp(0, 0), tp(1, 1), tp(2, 2))
        assertEquals(listOf(tp(2, 0), tp(1, 1), tp(0, 2)), reversedThroughPoints(points, stopsCount = 2))
        assertEquals(points, reversedThroughPoints(reversedThroughPoints(points, 2), 2))
    }

    @Test
    fun anotherPlaceKeepsOnlyThePointsThatLeadToAStop() {
        val open =
            Directions(
                placeUri = "osm:node/9",
                place = GeoPoint(47.5, 8.5),
                mode = TravelMode.Car,
                position = GeoPoint(47.4, 8.4),
                status = RouteStatus.Locating,
                stops = listOf(a, b),
                throughPoints = listOf(tp(0, 0), tp(1, 1), tp(2, 2)),
            )
        assertEquals(listOf(tp(0, 0), tp(1, 1)), throughPointsForNewPlace(open))
        // Turned round, the route leaves from the place: its first leg goes.
        assertEquals(listOf(tp(1, 1), tp(2, 2)), throughPointsForNewPlace(open.copy(reversed = true)))
        assertEquals(emptyList(), throughPointsForNewPlace(open.copy(mode = TravelMode.Transit)))
        assertEquals(emptyList(), throughPointsForNewPlace(null))
        // Another start: the points on the way from the old start go (the last leg when turned round).
        assertEquals(listOf(tp(1, 1), tp(2, 2)), throughPointsForNewStart(open))
        assertEquals(listOf(tp(0, 0), tp(1, 1)), throughPointsForNewStart(open.copy(reversed = true)))
    }

    @Test
    fun aMovedPointStaysOnItsOwnLegOfARoadThatRunsBesideItself() {
        // Out east along one street to a stop, back west 11 m north of it.
        val out = (0..4).map { GeoPoint(47.0, 8.0 + it * 0.001) }
        val back = (4 downTo 0).map { GeoPoint(47.0001, 8.0 + it * 0.001) }
        val route =
            Route(
                points = out + back,
                seconds = 100.0,
                meters = 700.0,
                legs = listOf(RouteLeg(50.0, 350.0, endPointIndex = 4), RouteLeg(50.0, 350.0, endPointIndex = 9)),
            )
        // The dot of the way back, let go 3 m south of the way out: nearer the way out, but it stays on its leg.
        val drop = GeoPoint(46.99997, 8.0015)
        assertEquals(0, throughPointInsertion(route, stopsCount = 1, existing = emptyList(), point = drop).first)
        assertEquals(1, throughPointInsertion(route, stopsCount = 1, existing = emptyList(), point = drop, keepLeg = 1).first)
    }
}
