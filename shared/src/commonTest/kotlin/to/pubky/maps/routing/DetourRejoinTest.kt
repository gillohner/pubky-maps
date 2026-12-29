package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DetourRejoinTest {
    private val start = GeoPoint(46.0, 8.0)
    private val metersPerDegreeLat = metersBetween(start, GeoPoint(47.0, 8.0))

    /** A route going north from [start] for [km], with a point every 5 km. */
    private fun northRoute(
        km: Int,
        legEndsKm: List<Int> = emptyList(),
    ): Route {
        val points = (0..km step 5).map { GeoPoint(start.lat + it * 1000.0 / metersPerDegreeLat, start.lon) }
        val legs =
            legEndsKm.map { RouteLeg(seconds = 0.0, meters = 0.0, endPointIndex = it / 5) } +
                RouteLeg(0.0, 0.0, endPointIndex = points.lastIndex)
        return Route(points, seconds = km * 36.0, meters = km * 1000.0, legs = legs)
    }

    /** A place [km] along the route, [eastMeters] to the side of it. */
    private fun at(
        km: Double,
        eastMeters: Double = 0.0,
    ): GeoPoint {
        val lat = start.lat + km * 1000.0 / metersPerDegreeLat
        return GeoPoint(lat, start.lon + eastMeters / (metersPerDegreeLat * cos(lat * PI / 180.0)))
    }

    private fun alongOf(
        route: Route,
        point: GeoPoint,
    ): Double = projectOnLine(route.points, point).alongMeters

    @Test
    fun onLongTripsTheDetourIsMeasuredToFifteenKilometresPastTheFarthestPlaceNotToTheDestination() {
        for (km in listOf(50, 140, 300)) {
            val route = northRoute(km)
            val rejoin = assertNotNull(detourRejoinPoint(route, 0.0, listOf(at(4.0), at(22.0, eastMeters = 1_500.0), at(9.0))), "$km km")
            assertEquals(37_000.0, alongOf(route, rejoin), 5.0, "$km km")
            // Well inside the 150 km the server's matrix measures, however long the trip.
            assertTrue(metersBetween(start, rejoin) < 40_000.0, "$km km")
        }
    }

    @Test
    fun theRejoinPointMovesOnWithTheUser() {
        val route = northRoute(300)
        val rejoin = assertNotNull(detourRejoinPoint(route, 100_000.0, listOf(at(110.0), at(104.0))))
        assertEquals(125_000.0, alongOf(route, rejoin), 5.0)
        // A place put behind the user (the corridor's edge) counts from where the user is.
        val behind = assertNotNull(detourRejoinPoint(route, 100_000.0, listOf(at(99.0))))
        assertEquals(115_000.0, alongOf(route, behind), 5.0)
    }

    @Test
    fun aNearerDestinationOrNextStopIsKeptAsTheTarget() {
        // The destination 20 km away is nearer than 15 km past a place at 10 km.
        assertNull(detourRejoinPoint(northRoute(20), 0.0, listOf(at(10.0))))
        // The next stop at 30 km is nearer than 15 km past a place at 20 km.
        val withStop = northRoute(140, legEndsKm = listOf(30))
        assertNull(detourRejoinPoint(withStop, 0.0, listOf(at(20.0))))
        // ... but not than 15 km past a place at 10 km.
        assertEquals(25_000.0, alongOf(withStop, assertNotNull(detourRejoinPoint(withStop, 0.0, listOf(at(10.0))))), 5.0)
        // Past that stop, the next leg's end counts.
        assertEquals(75_000.0, alongOf(withStop, assertNotNull(detourRejoinPoint(withStop, 50_000.0, listOf(at(60.0))))), 5.0)
    }

    @Test
    fun aStopReachedByComingNearItIsNoLongerTheLegEnd() {
        // Parked 30 m before a stop at 30 km: guidance counts it reached, so the next leg (to 300 km) is ahead.
        val route = northRoute(300, legEndsKm = listOf(30))
        val rejoin = assertNotNull(detourRejoinPoint(route, 29_970.0, listOf(at(40.0)), currentLeg = 1))
        assertEquals(55_000.0, alongOf(route, rejoin), 5.0)
        // Without the leg, the stop 30 m on is taken for the next one.
        assertNull(detourRejoinPoint(route, 29_970.0, listOf(at(40.0))))
    }

    @Test
    fun aPlaceIsPutOnTheStretchSearchedNotOnALaterPassOfTheRoute() {
        // Out 40 km north and back 300 m to the east: a place 250 m east at 5 km is nearer the way back.
        val out = (0..40 step 5).map { at(it.toDouble()) }
        val back = (40 downTo 0 step 5).map { at(it.toDouble(), eastMeters = 300.0) }
        val route = Route(out + back, seconds = 2_900.0, meters = 80_300.0)
        val rejoin = assertNotNull(detourRejoinPoint(route, 0.0, listOf(at(5.0, eastMeters = 250.0))))
        assertEquals(20_000.0, alongOf(route, rejoin), 5.0)
    }

    @Test
    fun noLineOrNoPlacesKeepTheNextWaypoint() {
        assertNull(detourRejoinPoint(Route(listOf(start), 0.0, 0.0), 0.0, listOf(at(1.0))))
        assertNull(detourRejoinPoint(northRoute(140), 0.0, emptyList()))
    }

    @Test
    fun aLegEndAtPointZeroReturnsNullInsteadOfSkippingToALaterLeg() {
        val route = northRoute(300, legEndsKm = listOf(0))
        // Stop 0 sits at point 0: neither currentLeg = 0 nor an inferred leg at startAlong = 0 may skip to leg 1.
        assertNull(detourRejoinPoint(route, 0.0, listOf(at(20.0)), currentLeg = 0))
        assertNull(detourRejoinPoint(route, 0.0, listOf(at(20.0))))
        // Once past stop 0, leg 1 becomes active and computes a rejoin point.
        val leg1Rejoin = assertNotNull(detourRejoinPoint(route, 0.0, listOf(at(20.0)), currentLeg = 1))
        assertEquals(35_000.0, alongOf(route, leg1Rejoin), 5.0)
        val afterStartRejoin = assertNotNull(detourRejoinPoint(route, 5_000.0, listOf(at(20.0))))
        assertEquals(35_000.0, alongOf(route, afterStartRejoin), 5.0)
    }

    @Test
    fun anOutOfRangeLegOrNegativeLegEndIndexReturnsNullInsteadOfFallingBack() {
        val route = northRoute(300, legEndsKm = listOf(30))
        assertNull(detourRejoinPoint(route, 0.0, listOf(at(10.0)), currentLeg = 2))
        assertNull(detourRejoinPoint(route, 0.0, listOf(at(10.0)), currentLeg = -1))

        val malformed =
            Route(
                route.points,
                seconds = route.seconds,
                meters = route.meters,
                legs = listOf(RouteLeg(0.0, 0.0, endPointIndex = -1), RouteLeg(0.0, 0.0, endPointIndex = route.points.lastIndex)),
            )
        assertNull(detourRejoinPoint(malformed, 0.0, listOf(at(40.0)), currentLeg = 0))
        assertNull(detourRejoinPoint(malformed, 0.0, listOf(at(40.0))))
    }
}
