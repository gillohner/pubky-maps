package to.pubky.maps.routing

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.HAZARD_APPROXIMATE
import to.pubky.maps.map.HAZARD_ESTIMATED
import to.pubky.maps.map.HAZARD_IMPRECISE
import to.pubky.maps.map.HAZARD_NO_FRESH_FIX
import to.pubky.maps.map.HAZARD_NO_LOCATION
import to.pubky.maps.map.HazardSpot
import to.pubky.maps.map.PositionTrouble
import to.pubky.maps.map.canPostHazard
import to.pubky.maps.map.hazardReportTarget
import to.pubky.maps.map.hazardSpot
import to.pubky.maps.map.offersHazardReport
import to.pubky.maps.settings.TypedPostsGrant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Where an in-drive hazard report goes: only a fresh, precise, measured position, the heading only on the route. */
@OptIn(ExperimentalCoroutinesApi::class)
class HazardSpotTest {
    // Nairobi, Uhuru Highway northwards: a 5 km straight road.
    private val points = List(51) { i -> GeoPoint(-1.3 + i * 0.0009, 36.82) }
    private val route =
        Route(
            points = points,
            seconds = 250.0,
            meters = 5_000.0,
            steps =
                listOf(
                    RouteStep("Drive north.", Turn.Depart, 5_000.0, points.first(), shapeIndex = 0, seconds = 250.0),
                    RouteStep("Arrive.", Turn.Arrive, 0.0, points.last(), shapeIndex = points.lastIndex, seconds = 0.0),
                ),
        )
    private val routing =
        object : Routing {
            override suspend fun route(
                points: List<GeoPoint>,
                mode: TravelMode,
            ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")
        }

    private fun TestScope.guiding(): DirectionsController {
        val c =
            DirectionsController(
                routing,
                this,
                work = StandardTestDispatcher(testScheduler),
                timeSource = testScheduler.timeSource,
                camerasOnRoute = { _, _ -> null },
            )
        c.start("osm:node/1", points.last(), points.first())
        advanceUntilIdle()
        c.startGuidance(points.first(), accuracyMeters = 5.0)
        return c
    }

    private val fresh = MeasuredFix(points[3], accuracyMeters = 5.0, age = 1.seconds)

    private fun onRoute(): Directions =
        Directions(
            "osm:node/1",
            points.last(),
            TravelMode.Car,
            points[3],
            RouteStatus.Found(route, "https://v.test"),
            guiding = true,
            progress = routeProgress(route, points[3]),
        )

    @Test
    fun aFreshMeasuredFixOnTheRouteIsTheSpotWithTheWayAhead() =
        runTest {
            val c = guiding()
            advanceTimeBy(2.seconds)
            c.guide(points[3], accuracyMeters = 5.0)

            val spot = hazardSpot(c.directions.value!!, trouble = null, fix = c.lastMeasuredFix())

            assertIs<HazardSpot.At>(spot)
            assertEquals(points[3], spot.point)
            assertEquals(0, spot.heading, "northwards")
        }

    @Test
    fun anOldFixIsNoSpot() =
        runTest {
            val c = guiding()
            c.guide(points[3], accuracyMeters = 5.0)
            advanceTimeBy(11.seconds)

            assertEquals(HazardSpot.Unavailable(HAZARD_NO_FRESH_FIX), hazardSpot(c.directions.value!!, null, c.lastMeasuredFix()))
        }

    @Test
    fun anEstimatedPositionIsNoSpotAlsoWithARecentRealFix() {
        val open = onRoute()
        assertEquals(
            HazardSpot.Unavailable(HAZARD_ESTIMATED),
            hazardSpot(open.copy(positionEstimated = true, tunnelEstimated = true), null, fresh),
        )
        assertEquals(
            HazardSpot.Unavailable(HAZARD_ESTIMATED),
            hazardSpot(open.copy(positionEstimated = true, estimatingOutside = true), null, fresh),
        )
        assertEquals(HazardSpot.Unavailable(HAZARD_ESTIMATED), hazardSpot(open, PositionTrouble.TunnelEstimated, fresh))
        assertEquals(HazardSpot.Unavailable(HAZARD_NO_FRESH_FIX), hazardSpot(open.copy(waitingAtTunnelEnd = true), null, fresh))
    }

    @Test
    fun positionTroubleOrACoarseFixIsNoSpot() {
        val open = onRoute()
        assertEquals(HazardSpot.Unavailable(HAZARD_APPROXIMATE), hazardSpot(open, PositionTrouble.Approximate, fresh))
        assertEquals(HazardSpot.Unavailable(HAZARD_NO_LOCATION), hazardSpot(open, PositionTrouble.LocationOff, fresh))
        assertEquals(HazardSpot.Unavailable(HAZARD_NO_LOCATION), hazardSpot(open, PositionTrouble.AccessOff, fresh))
        assertEquals(HazardSpot.Unavailable(HAZARD_NO_FRESH_FIX), hazardSpot(open, PositionTrouble.NoSignal, fresh))
        assertEquals(HazardSpot.Unavailable(HAZARD_NO_FRESH_FIX), hazardSpot(open, null, null))
        assertEquals(HazardSpot.Unavailable(HAZARD_IMPRECISE), hazardSpot(open, null, fresh.copy(accuracyMeters = 120.0)))
        assertEquals(HazardSpot.Unavailable(HAZARD_IMPRECISE), hazardSpot(open, null, fresh.copy(accuracyMeters = Double.NaN)))
        assertEquals(HazardSpot.Unavailable(HAZARD_IMPRECISE), hazardSpot(open, null, fresh.copy(accuracyMeters = null)), "width unknown")
    }

    @Test
    fun offTheRouteOrReroutingNoHeadingIsSent() {
        val open = onRoute()
        val off = open.copy(progress = open.progress!!.copy(offRoute = true, offBy = 120.0))
        assertNull((hazardSpot(off, null, fresh) as HazardSpot.At).heading)
        assertNull((hazardSpot(open.copy(rerouting = true), null, fresh) as HazardSpot.At).heading)
        // The route's progress is from another position than the fix: no heading taken from it.
        assertNull((hazardSpot(open.copy(position = points[10]), null, fresh) as HazardSpot.At).heading)
        assertEquals(0, (hazardSpot(open, null, fresh) as HazardSpot.At).heading)
    }

    @Test
    fun reportHazardIsOfferedOnlyWhereAPostCanGoOut() {
        val me = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        assertFalse(canPostHazard(viewer = null, grant = TypedPostsGrant.Allowed), "signed out")
        assertFalse(canPostHazard(me, TypedPostsGrant.NotAllowed), "the sign-in does not allow typed posts")
        assertTrue(canPostHazard(me, TypedPostsGrant.Allowed))
        assertTrue(canPostHazard(me, TypedPostsGrant.Unknown), "not known yet: the public step says so if it fails")

        assertTrue(offersHazardReport(typedPosts = true, transit = false, arrived = false, canPost = true))
        assertFalse(offersHazardReport(typedPosts = true, transit = false, arrived = false, canPost = false))
        assertFalse(offersHazardReport(typedPosts = false, transit = false, arrived = false, canPost = true))
        assertFalse(offersHazardReport(typedPosts = true, transit = true, arrived = false, canPost = true))
        assertFalse(offersHazardReport(typedPosts = true, transit = false, arrived = true, canPost = true))
    }

    @Test
    fun aReportIsAboutAPointPageWithoutItsRawLinkAsName() {
        val shinjuku = GeoPoint(35.6896, 139.70042)
        val target = hazardReportTarget(shinjuku)
        assertEquals("geo:35.6896,139.70042", target.uri)
        assertNull(target.name, "You > Posts names the point itself, never \"geo:…\"")
        assertTrue(target.pointPage)
        assertEquals(shinjuku, target.point)
    }
}
