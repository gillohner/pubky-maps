package to.pubky.maps.routing

import kotlinx.datetime.TimeZone
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.guidanceRouteAgainPosition
import to.pubky.maps.ui.FACT_SEPARATOR
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class GuidanceNotificationTest {
    private val origin = GeoPoint(47.3769, 8.5417)
    private val mid = GeoPoint(47.3755, 8.5425)
    private val dest = GeoPoint(47.3702, 8.5450)

    private fun sampleRoute(): Route =
        Route(
            seconds = 300.0,
            meters = 1400.0,
            points = listOf(origin, mid, dest),
            steps =
                listOf(
                    RouteStep(
                        instruction = "Drive south.",
                        meters = 200.0,
                        seconds = 30.0,
                        turn = Turn.Depart,
                        at = origin,
                        shapeIndex = 0,
                    ),
                    RouteStep(
                        instruction = "Turn right onto Museumstrasse.",
                        meters = 1000.0,
                        seconds = 220.0,
                        turn = Turn.Right,
                        at = mid,
                        shapeIndex = 1,
                    ),
                    RouteStep(
                        instruction = "Arrive at Kunsthaus Zurich.",
                        meters = 0.0,
                        seconds = 0.0,
                        turn = Turn.Arrive,
                        at = dest,
                        shapeIndex = 2,
                    ),
                ),
        )

    @Test
    fun `returns null when not guiding`() {
        val d = Directions("osm:node/1", dest, TravelMode.Car, origin, RouteStatus.Found(sampleRoute(), "s"))
        assertNull(guidanceNotificationContent(d, "Kunsthaus Zurich"))
    }

    @Test
    fun `road step notification includes distance instruction arrival time and remaining`() {
        val route = sampleRoute()
        val progress = routeProgress(route, origin)
        val d =
            Directions(
                placeUri = "osm:node/1",
                place = dest,
                mode = TravelMode.Car,
                position = origin,
                status = RouteStatus.Found(route, "s"),
                guiding = true,
                progress = progress,
                placeName = "Kunsthaus Zurich",
            )
        val now = Instant.parse("2026-12-30T10:00:00Z")
        val content = guidanceNotificationContent(d, now = now, unit = DistanceUnit.Kilometres, phoneZone = TimeZone.UTC)
        assertNotNull(content)
        assertTrue(content.title.endsWith("\u00A0· Turn right onto Museumstrasse."), "unexpected title: ${content.title}")
        assertTrue(content.body.contains("Arrive at 10:05") || content.body.contains("Arrive at 11:05"), "unexpected body: ${content.body}")
        assertTrue(content.body.contains("5\u00A0min\u00A0· 790\u00A0m"), "unexpected body: ${content.body}")
    }

    @Test
    fun `off route notification shows off route warning and arrival time`() {
        val route = sampleRoute()
        val off = GeoPoint(47.3769, 8.5440)
        val progress = routeProgress(route, off)
        assertTrue(progress.offRoute)
        val d =
            Directions(
                placeUri = "osm:node/1",
                place = dest,
                mode = TravelMode.Car,
                position = off,
                status = RouteStatus.Found(route, "s"),
                guiding = true,
                progress = progress,
                placeName = "Kunsthaus Zurich",
            )
        val now = Instant.parse("2026-12-30T10:00:00Z")
        val content = guidanceNotificationContent(d, now = now, unit = DistanceUnit.MilesYards, phoneZone = TimeZone.UTC)
        assertNotNull(content)
        assertEquals("You're off the route", content.title)
        assertTrue(content.body.contains("from it"))
        assertTrue(content.body.contains("Arrive at"))
    }

    @Test
    fun `hasArrived reflects road arrival and transit arrival`() {
        val route = sampleRoute()
        val atEnd = routeProgress(route, dest)
        val roadArrived =
            Directions(
                placeUri = "osm:node/1",
                place = dest,
                mode = TravelMode.Car,
                position = dest,
                status = RouteStatus.Found(route, "s"),
                guiding = true,
                progress = atEnd,
            )
        assertTrue(roadArrived.hasArrived)
        val roadMid = roadArrived.copy(progress = routeProgress(route, origin))
        assertFalse(roadMid.hasArrived)
        assertEquals("the place", roadMid.resolvedPlaceName())
        assertEquals("your location", roadMid.copy(reversed = true).resolvedPlaceName())
        assertEquals("Kunsthaus", roadMid.copy(placeName = "Kunsthaus").resolvedPlaceName())
    }

    @Test
    fun `waiting for initial fix shows finding your location`() {
        val route = sampleRoute()
        val d =
            Directions(
                placeUri = "osm:node/1",
                place = dest,
                mode = TravelMode.Car,
                position = null,
                status = RouteStatus.Found(route, "s"),
                guiding = true,
                progress = null,
                placeName = "Kunsthaus Zurich",
            )
        val content = guidanceNotificationContent(d, phoneZone = TimeZone.UTC)
        assertNotNull(content)
        assertEquals("Finding your location…", content.title)
        assertEquals("By car", content.body)
    }

    @Test
    fun `transit notification shows active step and expected arrival`() {
        val startTime = Instant.parse("2026-12-30T10:05:00Z")
        val endTime = Instant.parse("2026-12-30T10:35:00Z")
        val leg =
            TransitLeg(
                mode = TransitLegMode.Tram,
                routeShortName = "4",
                routeLongName = "Tram 4",
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Tiefenbrunnen",
                agencyName = "VBZ",
                from = TransitStopPoint("Hauptbahnhof", origin, time = startTime, timeZoneId = "UTC"),
                to = TransitStopPoint("Kunsthaus", dest, arrivalTime = endTime, timeZoneId = "UTC"),
                durationSeconds = 1800L,
                distanceMeters = 1400.0,
                points = listOf(origin, dest),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
            )
        val trip =
            TransitItinerary(
                id = "trip-1",
                startTime = startTime,
                endTime = endTime,
                durationSeconds = 1800L,
                transfers = 0,
                legs = listOf(leg),
            )
        val d =
            Directions(
                placeUri = "osm:node/1",
                place = dest,
                mode = TravelMode.Transit,
                position = origin,
                status = RouteStatus.TransitFound(plan = TransitPlan(itineraries = listOf(trip), server = "s")),
                guiding = true,
                transitProgress =
                    TransitProgress(
                        legIndex = 0,
                        kind = TransitStepKind.GetOffNow,
                        leg = leg,
                        nextTransitLeg = null,
                        nextStop = leg.to,
                        stopsRemaining = 0,
                        metersToTarget = 30.0,
                        secondsLeft = 600.0,
                        expectedArrival = endTime,
                        expectedDelayMinutes = null,
                        missedOrCancelled = false,
                    ),
                placeName = "Kunsthaus Zurich",
            )
        val now = Instant.parse("2026-12-30T10:25:00Z")
        val content = guidanceNotificationContent(d, now = now, phoneZone = TimeZone.UTC)
        assertNotNull(content)
        assertEquals("Get off at Kunsthaus", content.title)
        assertTrue(content.body.contains("Walk to Kunsthaus Zurich"), "unexpected body: ${content.body}")
        assertTrue(content.body.contains("Arrive at 10:35"), "unexpected body: ${content.body}")
    }

    @Test
    fun `transit guidance lines keep the dot with the fact before it`() {
        val t0 = Instant.parse("2026-12-30T10:05:00Z")
        val t1 = Instant.parse("2026-12-30T10:35:00Z")
        val t2 = Instant.parse("2026-12-30T10:40:00Z")

        fun leg(
            line: String,
            from: TransitStopPoint,
            to: TransitStopPoint,
        ) = TransitLeg(
            mode = TransitLegMode.Tram,
            routeShortName = line,
            routeLongName = null,
            routeColorHex = null,
            routeTextColorHex = null,
            headsign = to.name,
            agencyName = "VBZ",
            from = from,
            to = to,
            durationSeconds = 1800L,
            distanceMeters = 1400.0,
            points = listOf(origin, dest),
            intermediateStops = emptyList(),
            realTime = true,
            cancelled = false,
        )
        val tram =
            leg(
                "4",
                TransitStopPoint("Hauptbahnhof", origin, track = "3", time = t0, timeZoneId = "UTC"),
                TransitStopPoint("Kunsthaus", dest, track = "1", arrivalTime = t1, timeZoneId = "UTC"),
            )
        val bus =
            leg(
                "31",
                TransitStopPoint("Kunsthaus", dest, track = "2", time = t2, timeZoneId = "UTC"),
                TransitStopPoint("Hegibachplatz", mid, arrivalTime = t2, timeZoneId = "UTC"),
            )
        val trip = TransitItinerary("trip-1", t0, t2, 2100L, 1, listOf(tram, bus))

        fun detail(
            kind: TransitStepKind,
            stopsRemaining: Int = 0,
        ): String {
            val d =
                Directions(
                    placeUri = "osm:node/1",
                    place = dest,
                    mode = TravelMode.Transit,
                    position = origin,
                    status = RouteStatus.TransitFound(plan = TransitPlan(itineraries = listOf(trip), server = "s")),
                    guiding = true,
                    transitProgress =
                        TransitProgress(
                            legIndex = 0,
                            kind = kind,
                            leg = tram,
                            nextTransitLeg = bus,
                            nextStop = null,
                            stopsRemaining = stopsRemaining,
                            metersToTarget = 30.0,
                            secondsLeft = 600.0,
                            expectedArrival = t2,
                            expectedDelayMinutes = null,
                            missedOrCancelled = false,
                        ),
                    placeName = "Kunsthaus Zurich",
                )
            val text = assertNotNull(guidanceText(d, "Kunsthaus Zurich", Instant.parse("2026-12-30T10:00:00Z")).detail)
            assertFalse(" · " in text, "a plain space before the dot in '$text'")
            return text
        }
        // Where to board, how far to ride, where to get off and what comes next: each fact ends with
        // the dot, so at a large font no line of the banner starts with it.
        assertEquals(4, detail(TransitStepKind.Board).split(FACT_SEPARATOR).size)
        assertEquals("3 stops${FACT_SEPARATOR}Get off at Kunsthaus${FACT_SEPARATOR}10:35", detail(TransitStepKind.Ride, stopsRemaining = 3))
        assertEquals(4, detail(TransitStepKind.GetOffNextStop).split(FACT_SEPARATOR).size)
        assertEquals(2, detail(TransitStepKind.GetOffNow).split(FACT_SEPARATOR).size)
        assertEquals("Walk to Kunsthaus${FACT_SEPARATOR}31 at 10:40", detail(TransitStepKind.Walk))
    }

    @Test
    fun `intermediate stop arrival notification names stop`() {
        val stopPoint = mid
        val stop = RouteStop("osm:node/2", stopPoint, "Cafe Odeon")
        val steps =
            listOf(
                RouteStep("Drive south.", Turn.Depart, 200.0, origin, shapeIndex = 0, seconds = 30.0),
                RouteStep("Arrive at stop.", Turn.Arrive, 0.0, stopPoint, shapeIndex = 1, seconds = 0.0),
                RouteStep("Continue south.", Turn.Depart, 1000.0, stopPoint, shapeIndex = 1, seconds = 220.0),
                RouteStep("Arrive at Kunsthaus Zurich.", Turn.Arrive, 0.0, dest, shapeIndex = 2, seconds = 0.0),
            )
        val route =
            sampleRoute().copy(
                steps = steps,
                legs =
                    listOf(
                        RouteLeg(seconds = 30.0, meters = 200.0, stepRange = 0..1, endPointIndex = 1),
                        RouteLeg(seconds = 220.0, meters = 1000.0, stepRange = 2..3, endPointIndex = 2),
                    ),
            )
        val d =
            Directions(
                placeUri = "osm:node/1",
                place = dest,
                mode = TravelMode.Car,
                position = stopPoint,
                status = RouteStatus.Found(route, "s"),
                stops = listOf(stop),
                guiding = true,
                progress =
                    RouteProgress(
                        segment = 0,
                        along = 195.0,
                        offBy = 0.0,
                        offRoute = false,
                        arrived = false,
                        nextStep = 1,
                        toNextStep = 5.0,
                        metersLeft = 1005.0,
                        secondsLeft = 225.0,
                        ahead = 180.0,
                    ),
                placeName = "Kunsthaus Zurich",
            )
        val content = guidanceNotificationContent(d, phoneZone = TimeZone.UTC)
        assertNotNull(content)
        assertEquals("You have arrived at Cafe Odeon.", content.title)
    }

    @Test
    fun `route again prefers background service position over stale ui location`() {
        val route = sampleRoute()
        val bgPos = GeoPoint(47.3755, 8.5425)
        val staleUi = GeoPoint(47.3769, 8.5417)
        val withBg =
            Directions(
                placeUri = "osm:node/1",
                place = dest,
                mode = TravelMode.Car,
                position = bgPos,
                status = RouteStatus.Found(route, "s"),
                guiding = true,
            )
        assertEquals(bgPos, guidanceRouteAgainPosition(withBg, staleUi))
        assertEquals(bgPos, guidanceRouteAgainPosition(withBg, null))
        assertEquals(staleUi, guidanceRouteAgainPosition(withBg.copy(position = null), staleUi))
    }
}
