package to.pubky.maps.map

import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DepartureRunState
import to.pubky.maps.place.DepartureRunUi
import to.pubky.maps.place.DepartureTapKey
import to.pubky.maps.place.StopBoard
import to.pubky.maps.place.StopKind
import to.pubky.maps.place.TransitStop
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitRunState
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTripRun
import to.pubky.maps.routing.TravelMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Instant

class PlaceShowsTest {
    private val pointA = GeoPoint(52.3731, 4.8926)
    private val pointB = GeoPoint(52.3791, 4.9003)
    private val stop = TransitStop("Dam", pointA, StopKind.Rail)
    private val dep =
        Departure(
            line = "17",
            to = "Centraal Station",
            planned = 1_798_326_660L,
            mode = TransitLegMode.Tram,
            tripId = "nl-trip-17",
        )
    private val otherDep = dep.copy(line = "2", planned = 1_798_327_000L, tripId = "nl-trip-2")
    private val board =
        StopBoard(
            stop = "Amsterdam, Dam",
            departures = listOf(dep, otherDep),
            timeZoneId = "Europe/Amsterdam",
            api = DeparturesApi.Motis,
            stopId = "dam-1",
            stopPoint = pointA,
        )
    private val leg =
        TransitLeg(
            mode = TransitLegMode.Tram,
            routeShortName = "17",
            routeLongName = "Tram 17",
            routeColorHex = "c62828",
            routeTextColorHex = "ffffff",
            headsign = "Centraal Station",
            agencyName = "GVB",
            from = TransitStopPoint("Dam", pointA, time = Instant.fromEpochSeconds(1_798_326_660L)),
            to = TransitStopPoint("Centraal Station", pointB, arrivalTime = Instant.fromEpochSeconds(1_798_327_080L)),
            durationSeconds = 420L,
            distanceMeters = null,
            points = listOf(pointA, pointB),
            intermediateStops = emptyList(),
            realTime = true,
            cancelled = false,
            tripId = "nl-trip-17",
        )
    private val itinerary =
        TransitItinerary(
            id = "nl-trip-17",
            startTime = Instant.fromEpochSeconds(1_798_326_660L),
            endTime = Instant.fromEpochSeconds(1_798_327_080L),
            durationSeconds = 420L,
            transfers = 0,
            legs = listOf(leg),
        )
    private val plan = TransitPlan(itineraries = listOf(itinerary), server = "https://api.transitous.org")

    private fun directionsUi(
        status: RouteStatus,
        mode: TravelMode = TravelMode.Car,
    ) = DirectionsUi(
        directions =
            Directions(
                placeUri = "osm:node/1",
                place = pointA,
                mode = mode,
                position = pointB,
                status = status,
            ),
        onMode = {},
        onStep = {},
        onClose = {},
        onSwap = {},
        onRetry = {},
        onOpenSettings = null,
    )

    private fun runUi(
        departure: Departure = dep,
        cancelled: Boolean = false,
    ) = DepartureRunUi(
        run =
            DepartureRunState(
                hostStop = stop,
                hostBoard = board,
                departure = departure,
                key = DepartureTapKey.of(departure),
                itinerary = itinerary,
                leg = leg.copy(cancelled = cancelled),
                boardStopIndex = 0,
                hasShape = true,
                tripId = departure.tripId,
                server = "https://api.transitous.org",
            ),
        onBack = {},
        onFocusStop = {},
        onOpenStopPlace = { _, _ -> },
        onOpenLink = {},
    )

    @Test
    fun openingDirectionsDepartureRunTripPageOrTripRunChangesPlaceShows() {
        val base = placeShows("osm:node/1", route = null, runUi = null)
        val otherPlace = placeShows("osm:node/2", route = null, runUi = null)
        val withDirections =
            placeShows("osm:node/1", directionsUi(RouteStatus.Found(Route(listOf(pointA, pointB), 60.0, 200.0), "valhalla")), null)
        val withDepartureRun = placeShows("osm:node/1", route = null, runUi = runUi(dep))
        val withOtherRun = placeShows("osm:node/1", route = null, runUi = runUi(otherDep))
        val withTransitList =
            placeShows("osm:node/1", directionsUi(RouteStatus.TransitFound(plan, tripPageOpen = false), TravelMode.Transit), null)
        val withTripPage =
            placeShows("osm:node/1", directionsUi(RouteStatus.TransitFound(plan, tripPageOpen = true), TravelMode.Transit), null)
        val withTripRunLoading =
            placeShows(
                "osm:node/1",
                directionsUi(
                    RouteStatus.TransitFound(plan, tripPageOpen = true, tripRun = TransitRunState.Loading(leg, "nl-trip-17")),
                    TravelMode.Transit,
                ),
                null,
            )

        assertNotEquals(base, otherPlace)
        assertNotEquals(base, withDirections)
        assertNotEquals(base, withDepartureRun)
        assertNotEquals(withDepartureRun, withOtherRun)
        assertNotEquals(withTransitList, withTripPage)
        assertNotEquals(withTripPage, withTripRunLoading)
    }

    @Test
    fun liveRefreshesKeepPlaceShowsEqualAndDirectionsHideDepartureRun() {
        val runBefore = placeShows("osm:node/1", route = null, runUi = runUi(dep, cancelled = false))
        val runAfterRefresh = placeShows("osm:node/1", route = null, runUi = runUi(dep.copy(delay = 3), cancelled = true))
        assertEquals(runBefore, runAfterRefresh)

        val tripRunLoading =
            placeShows(
                "osm:node/1",
                directionsUi(
                    RouteStatus.TransitFound(plan, tripPageOpen = true, tripRun = TransitRunState.Loading(leg, "nl-trip-17")),
                    TravelMode.Transit,
                ),
                null,
            )
        val tripRunFound =
            placeShows(
                "osm:node/1",
                directionsUi(
                    RouteStatus.TransitFound(
                        plan,
                        tripPageOpen = true,
                        tripRun =
                            TransitRunState.Found(
                                leg,
                                "nl-trip-17",
                                TransitTripRun("nl-trip-17", itinerary, "https://api.transitous.org"),
                            ),
                    ),
                    TravelMode.Transit,
                ),
                null,
            )
        assertEquals(tripRunLoading, tripRunFound)
        val tripRunFailed =
            placeShows(
                "osm:node/1",
                directionsUi(
                    RouteStatus.TransitFound(plan, tripPageOpen = true, tripRun = TransitRunState.Failed(leg, "nl-trip-17")),
                    TravelMode.Transit,
                ),
                null,
            )
        assertEquals(tripRunLoading, tripRunFailed)

        // Switching between Car/Bike/Walk and the Transit trip list keeps PlaceShows equal until a trip opens.
        val carRoute = directionsUi(RouteStatus.Found(Route(listOf(pointA, pointB), 60.0, 200.0), "valhalla"))
        val transitList = directionsUi(RouteStatus.TransitFound(plan, tripPageOpen = false), TravelMode.Transit)
        assertEquals(placeShows("osm:node/1", carRoute, runUi = null), placeShows("osm:node/1", transitList, runUi = null))

        // While directions are open, a stale departure run in memory does not change PlaceShows.
        assertEquals(
            placeShows("osm:node/1", carRoute, runUi = null),
            placeShows("osm:node/1", carRoute, runUi = runUi(dep)),
        )
    }
}
