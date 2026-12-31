package to.pubky.maps.routing

import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.arrivalText
import to.pubky.maps.map.guidanceArrival
import to.pubky.maps.map.guidanceArrivalText
import to.pubky.maps.map.plannedLegArrivals
import to.pubky.maps.map.plannedRouteArrival
import to.pubky.maps.map.visibleRouteStops
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.search.Fixtures
import to.pubky.maps.search.formatDistance
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class GuidanceTest {
    // FOSSGIS' answer by car from Zürich HB to the Kunsthaus: 94 points, steps at 0, 7, 12, 13, 36, 56, 65, 85, 93.
    private val route = parseValhallaRoute(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"))
    private val along = cumulativeMeters(route.points)

    @Test
    fun theLineIsAboutAsLongAsTheServerSays() {
        assertEquals(route.meters, along.last(), route.meters * 0.02)
    }

    @Test
    fun atTheStartTheNextStepIsTheFirstTurn() {
        val p = routeProgress(route, route.points[0])
        assertEquals(1, p.nextStep)
        assertEquals("Turn right onto Museumstrasse.", route.steps[p.nextStep!!].instruction)
        assertEquals(along[7], p.toNextStep, 0.5)
        assertEquals(along.last(), p.metersLeft, 0.5)
        assertEquals(route.seconds, p.secondsLeft, 0.5)
        assertFalse(p.offRoute)
        assertFalse(p.arrived)
        // "Drive north.": the map turns to the north.
        assertTrue(p.ahead < 30 || p.ahead > 330, "ahead ${p.ahead}")
    }

    @Test
    fun onTheWayTheNextStepIsTheOneAheadAndTheTimeLeftIsItsShare() {
        // On Bahnhofquai, past "Keep left to stay on Bahnhofquai." (13): next is the bridge (36).
        val at = midpoint(route.points[20], route.points[21])
        val p = routeProgress(route, at)
        assertEquals(20, p.segment)
        assertEquals(4, p.nextStep)
        val done = (along[20] + along[21]) / 2
        assertEquals(along[36] - done, p.toNextStep, 1.0)
        assertEquals(along.last() - done, p.metersLeft, 1.0)
        assertEquals(route.seconds * p.metersLeft / along.last(), p.secondsLeft, 0.01)
        assertTrue(p.offBy < 1.0)
        // Bahnhofquai runs south along the Limmat.
        assertTrue(p.ahead in 135.0..225.0, "ahead ${p.ahead}")
    }

    @Test
    fun aPositionAStreetAwayIsStillOnTheRouteAndOneFurtherIsOff() {
        val on = routeProgress(route, east(route.points[20], 30.0))
        assertFalse(on.offRoute)
        assertEquals(4, on.nextStep)
        val off = routeProgress(route, east(route.points[20], 120.0), previousAlong = along[20])
        assertTrue(off.offRoute)
        assertEquals(120.0, off.offBy, 25.0)
        // A fix that may be 150 m off is not taken for a wrong turn.
        assertFalse(routeProgress(route, east(route.points[20], 120.0), previousAlong = along[20], accuracyMeters = 150.0).offRoute)
    }

    @Test
    fun atTheEndTheUserHasArrived() {
        val p = routeProgress(route, route.points.last(), previousAlong = along[80])
        assertTrue(p.arrived)
        assertEquals(route.steps.lastIndex, p.nextStep)
        assertEquals(0.0, p.metersLeft, 0.5)
        // 40 m before the end: not yet.
        val before = routeProgress(route, pointAlong(along.last() - 40), previousAlong = along[80])
        assertFalse(before.arrived)
    }

    @Test
    fun oneFixThatJumpedAheadIsUndoneByTheNext() {
        // A fix 30 m beside the line at segment 40 (an urban canyon), then the user where they are.
        val jumped = routeProgress(route, east(route.points[40], 30.0), previousAlong = along[3])
        assertFalse(jumped.offRoute)
        val back = routeProgress(route, route.points[4], previousAlong = jumped.onRouteAlong)
        assertFalse(back.offRoute)
        assertEquals(along[4], back.along, 1.0)
    }

    @Test
    fun offTheRouteTheUserIsLookedForWhereTheyLeftIt() {
        val off = routeProgress(route, east(route.points[20], 120.0), previousAlong = along[20])
        assertTrue(off.offRoute)
        assertEquals(along[20], off.onRouteAlong)
    }

    @Test
    fun aRouteThereAndBackTakesThePartTheUserIsOn() {
        val a = GeoPoint(47.0, 8.0)
        val b = GeoPoint(47.0, 8.01)
        val back =
            Route(listOf(a, b, a), seconds = 200.0, meters = 1520.0, steps = listOf(RouteStep("Turn around.", Turn.UTurnLeft, 760.0, b, 1)))
        val quarter = GeoPoint(47.0, 8.0025)
        val there = routeProgress(back, quarter)
        assertEquals(0, there.segment)
        assertEquals(0, there.nextStep)
        // Past the turn, the same street is the way back.
        val afterTurn = routeProgress(back, quarter, previousAlong = 800.0)
        assertEquals(1, afterTurn.segment)
        assertEquals(null, afterTurn.nextStep)
        assertTrue(afterTurn.metersLeft < 300, "left ${afterTurn.metersLeft}")
    }

    @Test
    fun theBannerSaysTheNextStepItsDistanceAndNowWhenItIsHere() {
        val d = guiding(routeProgress(route, route.points[0]))
        val text = guidanceText(d, "Kunsthaus Zürich")
        assertEquals("Turn right onto Museumstrasse.", text.detail)
        assertEquals(GuidanceIcon.Step(Turn.Right), text.icon)
        assertTrue(text.title.endsWith(" m"), text.title)
        // The distance changes with every few metres: TalkBack reads the step instead.
        assertTrue(text.titleIsDistance)
        assertFalse(text.routeAgain)
        val near = guidanceText(guiding(routeProgress(route, pointAlong(along[7] - 4))), "Kunsthaus Zürich")
        assertEquals("Now", near.title)
        assertEquals("5\u00A0min\u00A0· 1.4\u00A0km", guidanceLeftText(d))
    }

    @Test
    fun theBannerSaysArrivedOffTheRouteAndWhyThereIsNoNewRoute() {
        val arrived = guidanceText(guiding(routeProgress(route, route.points.last(), previousAlong = along[80])), "Kunsthaus Zürich")
        assertEquals(GuidanceText("You have arrived", "Kunsthaus Zürich", GuidanceIcon.Arrived), arrived)
        val off = guidanceText(guiding(routeProgress(route, east(route.points[20], 120.0), previousAlong = along[20])), "Kunsthaus Zürich")
        assertEquals("You're off the route", off.title)
        assertEquals(GuidanceIcon.OffRoute, off.icon)
        assertTrue(off.routeAgain)
        assertFalse(off.titleIsDistance)
        val offBy120 = guiding(routeProgress(route, east(route.points[20], 120.0), previousAlong = along[20]))
        val finding = guidanceText(offBy120.copy(rerouting = true), "K")
        assertEquals("Finding a new route…", finding.title)
        assertEquals(GuidanceIcon.OffRoute, finding.icon)
        assertEquals("You're about ${formatDistance(offBy120.progress!!.offBy)} off the route", finding.detail)
        assertFalse(finding.routeAgain)
        val failed = guidanceText(offBy120.copy(noNewRoute = RouteStatus.Unreachable), "K")
        assertEquals(
            GuidanceText(
                "No new route",
                "Can't reach routing",
                GuidanceIcon.OffRoute,
                routeAgain = true,
            ),
            failed,
        )
        // Back on the route, a new route not found is no longer the banner's news.
        val onIt = guiding(routeProgress(route, route.points[20], previousAlong = along[20])).copy(noNewRoute = RouteStatus.Unreachable)
        assertTrue(guidanceText(onIt, "K").titleIsDistance)
        assertFalse(guidanceText(onIt, "K").routeAgain)
        assertEquals("Finding your location…", guidanceText(guiding(null), "K").title)
        assertEquals(null, guidanceLeftText(guiding(null)))
    }

    @Test
    fun theArrivalIsTheClockTimeInTheUsersZone() {
        assertEquals("13:05", arrivalText(Instant.parse("2026-11-25T12:05:00Z"), TimeZone.of("Europe/Zurich")))
        assertEquals("00:00", arrivalText(Instant.parse("2026-11-25T23:00:00Z"), TimeZone.of("Europe/Zurich")))
    }

    @Test
    fun theBarSaysTheTimeLeftAndWhenAndOnceArrivedOnlyWhenTheyDid() {
        val onTheWay = guiding(routeProgress(route, route.points[0]))
        assertEquals("5\u00A0min\u00A0· 1.4\u00A0km" to "Arrive at 12:05", guidanceBarText(onTheWay, "12:05"))
        val arrived = guiding(routeProgress(route, route.points.last(), previousAlong = along[80]))
        assertTrue(arrived.progress!!.arrived)
        // No "1 min · 10 m" under "You have arrived".
        assertEquals("Arrived at 12:04" to null, guidanceBarText(arrived, "12:04"))
        assertEquals("By car" to null, guidanceBarText(guiding(null), null))
        assertEquals("By car" to null, guidanceBarText(arrived.copy(status = RouteStatus.Unreachable), "12:04"))
    }

    @Test
    fun theBarsTimeIsWhenTheUserArrivedOrWhenTheyWill() {
        val first = Instant.parse("2026-11-25T12:04:30Z")
        val later = Instant.parse("2026-11-25T12:09:00Z")
        val there = guiding(routeProgress(route, route.points.last(), previousAlong = along[80])).copy(arrivedAt = first)
        assertEquals(first, guidanceArrival(there, later))
        val start = guiding(routeProgress(route, route.points[0])).copy(arrivedAt = first)
        assertEquals(later.plus(start.progress!!.secondsLeft.seconds), guidanceArrival(start, later))
        assertEquals(null, guidanceArrival(guiding(null), later))
    }

    @Test
    fun routeAndGuidanceArrivalsUseEachDestinationsLocalTimeZone() =
        runTest {
            registerTestSearchAssets()
            PlaceTimeZones.ensureLoaded()
            val departure = Instant.parse("2026-12-27T06:24:00Z")
            val utc = TimeZone.UTC
            val tokyo = GeoPoint(35.65912, 139.69988)
            val naples = GeoPoint(40.85256, 14.26734)
            val mexicoCity = GeoPoint(19.4326, -99.1332)
            val nairobi = GeoPoint(-1.28542, 36.81907)
            val tokyoRoute = Route(listOf(GeoPoint(35.6595, 139.7004), tokyo), seconds = 60.0, meters = 112.0)
            val naplesRoute = Route(listOf(GeoPoint(40.8518, 14.2681), naples), seconds = 120.0, meters = 250.0)
            val cdmxRoute = Route(listOf(GeoPoint(19.432, -99.134), mexicoCity), seconds = 180.0, meters = 400.0)
            val nairobiRoute = Route(listOf(GeoPoint(-1.2864, 36.8172), nairobi), seconds = 240.0, meters = 500.0)

            fun planned(
                uri: String,
                point: GeoPoint,
                r: Route,
            ) = Directions(uri, point, TravelMode.Car, null, RouteStatus.Found(r, "https://v.test"))

            assertEquals("15:25", plannedRouteArrival(planned("geo:35.65912,139.69988", tokyo, tokyoRoute), tokyoRoute, departure, utc))
            assertEquals("07:26", plannedRouteArrival(planned("geo:40.85256,14.26734", naples, naplesRoute), naplesRoute, departure, utc))
            assertEquals("00:27", plannedRouteArrival(planned("geo:19.4326,-99.1332", mexicoCity, cdmxRoute), cdmxRoute, departure, utc))
            assertEquals(
                "09:28",
                plannedRouteArrival(planned("geo:-1.28542,36.81907", nairobi, nairobiRoute), nairobiRoute, departure, utc),
            )
            assertEquals(emptyList(), plannedLegArrivals(planned("geo:35.65912,139.69988", tokyo, tokyoRoute), tokyoRoute, departure, utc))

            // Multi-stop crossing a time zone border: stop in Zurich (UTC+1), destination in London (UTC+0).
            val zurich = GeoPoint(47.3769, 8.5417)
            val london = GeoPoint(51.5074, -0.1278)
            val newYork = TimeZone.of("America/New_York")
            val crossRoute =
                Route(
                    points = listOf(GeoPoint(47.5596, 7.5886), zurich, london),
                    seconds = 36_000.0,
                    meters = 900_000.0,
                    legs = listOf(RouteLeg(3_600.0, 90_000.0), RouteLeg(32_400.0, 810_000.0)),
                )
            val crossDirections =
                Directions(
                    placeUri = "geo:51.5074,-0.1278",
                    place = london,
                    mode = TravelMode.Car,
                    position = GeoPoint(47.5596, 7.5886),
                    status = RouteStatus.Found(crossRoute, "https://v.test"),
                    stops = listOf(RouteStop("geo:47.3769,8.5417", zurich, "Zürich")),
                )
            assertEquals(listOf("08:24", "16:24"), plannedLegArrivals(crossDirections, crossRoute, departure, phoneZone = newYork))

            // Reached stops keep their legs in RouteStatus.Found until replaced, so leg alignment stays intact.
            val reachedStopDirections = crossDirections.copy(reachedStops = 1)
            assertEquals(listOf("08:24", "16:24"), plannedLegArrivals(reachedStopDirections, crossRoute, departure, phoneZone = newYork))

            // When legs do not match stops + 1, leg arrivals fall back cleanly to the destination's time zone.
            val mismatchedStopsDirections = crossDirections.copy(stops = emptyList())
            assertEquals(
                listOf("07:24", "16:24"),
                plannedLegArrivals(mismatchedStopsDirections, crossRoute, departure, phoneZone = newYork),
            )

            // Intermediate stop over open ocean falls back to phoneZone while the land destination keeps its own zone.
            val ocean = GeoPoint(0.0, -30.0)
            val oceanStopDirections = crossDirections.copy(stops = listOf(RouteStop("geo:0,-30", ocean, "Atlantic")))
            assertEquals(listOf("02:24", "16:24"), plannedLegArrivals(oceanStopDirections, crossRoute, departure, phoneZone = newYork))

            // Swapped (reversed = true) routes resolve destination from `from`, then `position`, then `route.points.last()`.
            val reversedFrom =
                crossDirections.copy(
                    place = tokyo,
                    from = RouteStart("geo:51.5074,-0.1278", london, "London"),
                    reversed = true,
                )
            val tokyoZone = TimeZone.of("Asia/Tokyo")
            assertEquals("16:24", plannedRouteArrival(reversedFrom, crossRoute, departure, phoneZone = tokyoZone))
            assertEquals(listOf("08:24", "16:24"), plannedLegArrivals(reversedFrom, crossRoute, departure, phoneZone = newYork))

            val reversedByPosition = reversedFrom.copy(from = null, position = london)
            assertEquals("16:24", plannedRouteArrival(reversedByPosition, crossRoute, departure, phoneZone = tokyoZone))

            val reversedByRouteEnd = reversedFrom.copy(from = null, position = null)
            assertEquals("16:24", plannedRouteArrival(reversedByRouteEnd, crossRoute, departure, phoneZone = tokyoZone))

            // Guidance bar arrival (and arrived time) uses the destination's time zone, and falls back to phoneZone over ocean.
            val tokyoProgress =
                RouteProgress(
                    segment = 0,
                    along = 0.0,
                    offBy = 0.0,
                    offRoute = false,
                    arrived = false,
                    nextStep = null,
                    toNextStep = 112.0,
                    metersLeft = 112.0,
                    secondsLeft = 60.0,
                    ahead = 0.0,
                )
            val tokyoGuiding =
                Directions(
                    placeUri = "geo:35.65912,139.69988",
                    place = tokyo,
                    mode = TravelMode.Car,
                    position = tokyoRoute.points[0],
                    status = RouteStatus.Found(tokyoRoute, "https://v.test"),
                    guiding = true,
                    progress = tokyoProgress,
                )
            assertEquals("15:25", guidanceArrivalText(tokyoGuiding, departure, phoneZone = utc))
            assertEquals(null, guidanceArrivalText(tokyoGuiding.copy(progress = null), departure, phoneZone = utc))
            val arrivedTokyo =
                tokyoGuiding.copy(
                    progress = tokyoProgress.copy(arrived = true, secondsLeft = 0.0),
                    arrivedAt = Instant.parse("2026-12-27T06:25:00Z"),
                )
            assertEquals("15:25", guidanceArrivalText(arrivedTokyo, departure.plus(120.seconds), phoneZone = utc))

            val oceanGuiding = tokyoGuiding.copy(place = ocean)
            assertEquals("06:25", guidanceArrivalText(oceanGuiding, departure, phoneZone = utc))
        }

    private fun guiding(progress: RouteProgress?) =
        Directions(
            "osm:way/1",
            route.points.last(),
            TravelMode.Car,
            route.points[0],
            RouteStatus.Found(route, "https://v.test"),
            guiding = true,
            progress = progress,
        )

    private fun midpoint(
        a: GeoPoint,
        b: GeoPoint,
    ) = GeoPoint((a.lat + b.lat) / 2, (a.lon + b.lon) / 2)

    /** [meters] east of [p]. */
    private fun east(
        p: GeoPoint,
        meters: Double,
    ) = GeoPoint(p.lat, p.lon + meters / (111_195.0 * kotlin.math.cos(p.lat * kotlin.math.PI / 180)))

    /** The point [meters] along the route's line. */
    private fun pointAlong(meters: Double): GeoPoint {
        val i = (0 until along.size - 1).first { along[it + 1] >= meters }
        val t = (meters - along[i]) / (along[i + 1] - along[i])
        val a = route.points[i]
        val b = route.points[i + 1]
        return GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
    }

    @Test
    fun twoLegBannerNamesIntermediateStopContinuesOntoNextLegAndKeepsPinsAhead() {
        val start = GeoPoint(47.3779, 8.5403)
        val stop1 = RouteStop("osm:node/21", GeoPoint(47.3748, 8.5435), "Central")
        val stop2 = RouteStop("osm:node/22", GeoPoint(47.3722, 8.5446), "Conditorei Schober")
        val twoLegRoute =
            Route(
                points = listOf(start, stop1.point, stop2.point, route.points.last()),
                seconds = 500.0,
                meters = 1_500.0,
                steps =
                    listOf(
                        RouteStep("Drive south.", Turn.Depart, 400.0, start, 0),
                        RouteStep("Your destination is on the left.", Turn.Arrive, 0.0, stop1.point, 1),
                        RouteStep("Head east onto Münstergasse.", Turn.Depart, 300.0, stop1.point, 1),
                        RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, stop2.point, 2),
                        RouteStep("Continue onto Heimplatz.", Turn.Depart, 400.0, stop2.point, 2),
                        RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, route.points.last(), 3),
                    ),
                legs =
                    listOf(
                        RouteLeg(seconds = 160.0, meters = 450.0, stepRange = 0 until 2, endPointIndex = 1),
                        RouteLeg(seconds = 140.0, meters = 350.0, stepRange = 2 until 4, endPointIndex = 2),
                        RouteLeg(seconds = 200.0, meters = 700.0, stepRange = 4 until 6, endPointIndex = 3),
                    ),
            )
        val base =
            Directions(
                "osm:way/1",
                route.points.last(),
                TravelMode.Car,
                start,
                RouteStatus.Found(twoLegRoute, "https://v.test"),
                stops = listOf(stop1, stop2),
                guiding = true,
            )

        // Approaching stop 1: banner names Central, not "destination".
        val beforeStop1 = midpoint(start, stop1.point)
        val pApproach = routeProgress(twoLegRoute, beforeStop1)
        val approachingText = guidanceText(base.copy(progress = pApproach), "Kunsthaus Zürich")
        assertEquals("Arrive at Central.", approachingText.detail)
        assertEquals(GuidanceIcon.Step(Turn.Arrive), approachingText.icon)

        // At stop 1 (< 25 m): banner shows arrival at Central, and visibleRouteStops drops stop 1 once reached.
        val atStop1 = GeoPoint((stop1.point.lat * 0.99 + start.lat * 0.01), (stop1.point.lon * 0.99 + start.lon * 0.01))
        val pAtStop1 = routeProgress(twoLegRoute, atStop1, previousAlong = pApproach.onRouteAlong)
        assertFalse(pAtStop1.arrived)
        assertEquals(
            GuidanceText("You have arrived at Central.", null, GuidanceIcon.Arrived),
            guidanceText(base.copy(progress = pAtStop1), "Kunsthaus Zürich"),
        )
        assertEquals(listOf(stop1, stop2) to 1, visibleRouteStops(base))
        val reached1 = reachedStopCount(twoLegRoute, base.stops, atStop1, pAtStop1, 0)
        assertEquals(1, reached1)
        assertEquals(listOf(stop2) to 2, visibleRouteStops(base.copy(reachedStops = reached1)))

        // Past stop 1 onto leg 2, then past stop 2 onto final leg: destination wording returns on final leg only.
        val onLeg2 = midpoint(stop1.point, stop2.point)
        val pLeg2 = routeProgress(twoLegRoute, onLeg2, previousAlong = pAtStop1.onRouteAlong)
        assertEquals(3, pLeg2.nextStep)
        assertEquals("Arrive at Conditorei Schober.", guidanceText(base.copy(progress = pLeg2), "Kunsthaus Zürich").detail)

        val onFinalLeg = midpoint(stop2.point, route.points.last())
        val pFinal = routeProgress(twoLegRoute, onFinalLeg, previousAlong = pLeg2.onRouteAlong)
        assertEquals(5, pFinal.nextStep)
        assertEquals("Your destination is on the right.", guidanceText(base.copy(progress = pFinal), "Kunsthaus Zürich").detail)

        val pEnd = routeProgress(twoLegRoute, route.points.last(), previousAlong = pFinal.onRouteAlong)
        assertTrue(pEnd.arrived)
        assertEquals(
            GuidanceText("You have arrived", "Kunsthaus Zürich", GuidanceIcon.Arrived),
            guidanceText(base.copy(progress = pEnd), "Kunsthaus Zürich"),
        )
        assertEquals(emptyList<RouteStop>() to 1, visibleRouteStops(base.copy(mode = TravelMode.Transit)))
    }

    @Test
    fun routeProgressBearingAheadWrapsAcrossAntimeridian() {
        val p0 = GeoPoint(-16.8000, 179.9900)
        val p1 = GeoPoint(-16.8000, -179.9900)
        val road = Route(listOf(p0, p1), seconds = 120.0, meters = 2_130.0)
        val progress = routeProgress(road, GeoPoint(-16.8000, 179.9910))
        assertTrue(progress.ahead in 85.0..95.0, "expected eastbound bearing ~90 deg, was ${progress.ahead}")
    }
}
