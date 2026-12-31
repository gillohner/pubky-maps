package to.pubky.maps.map

import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.location.LocationAccuracyAuthorization
import org.maplibre.compose.location.LocationPermission
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkStop
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.LinkedRoute
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.NoLocationReason
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.RouteThroughPoint
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitPlanAnswer
import to.pubky.maps.routing.TransitRouting
import to.pubky.maps.routing.TransitRunState
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTimeChoice
import to.pubky.maps.routing.TransitTripRun
import to.pubky.maps.routing.TransitTripRunAnswer
import to.pubky.maps.routing.TravelMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import to.pubky.maps.links.TravelMode as LinkTravelMode

@OptIn(ExperimentalCoroutinesApi::class)
class DirectionsRouteTest {
    @Test
    fun offlineModeSwitchedOffAsksAgainForARouteNoServerWasAskedFor() {
        // "Routes need a connection": the status of a route in Offline mode.
        assertTrue(asksAgainAfterOfflineMode(wasOn = true, on = false, status = RouteStatus.Unreachable))
        // Still on, switched on, or never on: nothing to ask again for.
        assertFalse(asksAgainAfterOfflineMode(wasOn = true, on = true, status = RouteStatus.Unreachable))
        assertFalse(asksAgainAfterOfflineMode(wasOn = false, on = true, status = RouteStatus.Unreachable))
        assertFalse(asksAgainAfterOfflineMode(wasOn = false, on = false, status = RouteStatus.Unreachable))
        // No directions open, or directions the mode did not stop: left as they are.
        assertFalse(asksAgainAfterOfflineMode(wasOn = true, on = false, status = null))
        assertFalse(asksAgainAfterOfflineMode(wasOn = true, on = false, status = RouteStatus.Finding))
        assertFalse(asksAgainAfterOfflineMode(wasOn = true, on = false, status = RouteStatus.Locating))
        assertFalse(
            asksAgainAfterOfflineMode(wasOn = true, on = false, status = RouteStatus.NoLocation(NoLocationReason.LocationOff)),
        )
        val p = GeoPoint(47.05, 8.31)
        val leg =
            TransitLeg(
                mode = TransitLegMode.Rail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Luzern", p),
                to = TransitStopPoint("Zürich HB", p),
                durationSeconds = 600,
                distanceMeters = null,
                points = listOf(p, p),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
                tripId = "trip-1",
            )
        val plan =
            TransitPlan(
                listOf(
                    TransitItinerary(
                        id = "it-1",
                        startTime = Instant.fromEpochSeconds(1000),
                        endTime = Instant.fromEpochSeconds(1600),
                        durationSeconds = 600,
                        transfers = 0,
                        legs = listOf(leg),
                    ),
                ),
                server = "https://api.transitous.org",
            )
        assertTrue(
            asksAgainAfterOfflineMode(
                wasOn = true,
                on = false,
                status =
                    RouteStatus.TransitFound(
                        plan,
                        tripPageOpen = true,
                        tripRun = TransitRunState.Failed(leg, "trip-1", notFound = false),
                    ),
            ),
        )
        assertFalse(
            asksAgainAfterOfflineMode(
                wasOn = true,
                on = false,
                status =
                    RouteStatus.TransitFound(
                        plan,
                        tripPageOpen = true,
                        tripRun = TransitRunState.Failed(leg, "trip-1", notFound = true),
                    ),
            ),
        )
    }

    @Test
    fun retryingAfterOfflineModeReloadsFailedFullTransitRun() =
        runTest {
            val p = GeoPoint(47.05, 8.31)
            val leg =
                TransitLeg(
                    mode = TransitLegMode.Rail,
                    routeShortName = "IR70",
                    routeLongName = null,
                    routeColorHex = null,
                    routeTextColorHex = null,
                    headsign = null,
                    agencyName = null,
                    from = TransitStopPoint("Luzern", p),
                    to = TransitStopPoint("Zürich HB", p),
                    durationSeconds = 600,
                    distanceMeters = null,
                    points = listOf(p, p),
                    intermediateStops = emptyList(),
                    realTime = false,
                    cancelled = false,
                    tripId = "trip-1",
                )
            val itinerary =
                TransitItinerary(
                    id = "it-1",
                    startTime = Instant.fromEpochSeconds(1000),
                    endTime = Instant.fromEpochSeconds(1600),
                    durationSeconds = 600,
                    transfers = 0,
                    legs = listOf(leg),
                )
            val plan = TransitPlan(listOf(itinerary), server = "https://api.transitous.org")
            var offline = true
            val transit =
                object : TransitRouting {
                    override suspend fun plan(
                        from: GeoPoint,
                        to: GeoPoint,
                        time: TransitTimeChoice,
                        pageCursor: String?,
                    ): TransitPlanAnswer = TransitPlanAnswer.Found(plan)

                    override suspend fun trip(
                        tripId: String,
                        preferredServer: String?,
                    ): TransitTripRunAnswer =
                        if (offline) {
                            TransitTripRunAnswer.Unreachable
                        } else {
                            TransitTripRunAnswer.Found(TransitTripRun(tripId, itinerary, "https://api.transitous.org"))
                        }
                }
            val controller = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope, transit = transit)
            controller.start("osm:node/1", p, p)
            controller.selectMode(TravelMode.Transit)
            runCurrent()
            controller.openTransitTrip(0)
            controller.openTransitLegRun(leg)
            runCurrent()
            val failedStatus = controller.directions.value?.status as RouteStatus.TransitFound
            assertTrue(failedStatus.tripRun is TransitRunState.Failed && !failedStatus.tripRun.notFound)

            offline = false
            retryAfterOfflineMode(controller, controller.directions.value?.status)
            runCurrent()
            val recovered = controller.directions.value?.status as RouteStatus.TransitFound
            assertTrue(recovered.tripRun is TransitRunState.Found)
        }

    @Test
    fun aPlacePickedForThePlacesOwnEndGetsDirectionsTheSameWayRound() {
        val kunsthaus = GeoPoint(47.3702, 8.5486)
        val zoo =
            PlaceRef(
                "https://www.openstreetmap.org/way/1",
                "Zoo Zürich",
                GeoPoint(47.3850, 8.5740),
                osm = OsmId(OsmType.Way, 1),
                source = PlaceSource.Photon,
            )
        val open = Directions("osm:node/1", kunsthaus, TravelMode.Walk, GeoPoint(47.3779, 8.5403), RouteStatus.Finding)
        // To the place: the pick is the new destination.
        assertEquals(DirectionsToOpen(zoo.uri, zoo.point!!, zoo.osm, reversed = false), directionsForPickedPlace(zoo, open))
        // Swapped, the route starts at the place: it starts at the pick, still swapped.
        assertEquals(
            DirectionsToOpen(zoo.uri, zoo.point, zoo.osm, reversed = true),
            directionsForPickedPlace(zoo, open.copy(reversed = true)),
        )
        // The directions closed meanwhile: to the pick.
        assertEquals(false, directionsForPickedPlace(zoo, null)?.reversed)
        // A pick with no point (a web page) is no end of a route.
        assertNull(directionsForPickedPlace(zoo.copy(point = null), open))
    }

    @Test
    fun theEndsOfARouteThatDidNotComeAreShownWithAStreetAroundEach() {
        // A start in Bern, the place in Zürich: the box holds both, a little beyond each.
        val far = endsBounds(GeoPoint(46.9480, 7.4474) to GeoPoint(47.3702, 8.5486))
        assertEquals(7.4464, far.west, 1e-9)
        assertEquals(46.9470, far.south, 1e-9)
        assertEquals(8.5496, far.east, 1e-9)
        assertEquals(47.3712, far.north, 1e-9)
        // A start 5 m from the place (no road near it): about 100 m around them, not the closest zoom.
        val near = endsBounds(GeoPoint(47.37000, 8.54000) to GeoPoint(47.37004, 8.54003))
        assertTrue(near.north - near.south > 0.002 && near.east - near.west > 0.002)
    }

    @Test
    fun endsBoundsAcrossTheAntimeridianTakesTheShorterPacificArc() {
        val box = endsBounds(listOf(GeoPoint(-16.80, 179.95), GeoPoint(-16.75, -179.95)))
        assertEquals(179.949, box.west, 1e-6)
        assertEquals(180.051, box.east, 1e-6)
        assertEquals(-16.801, box.south, 1e-6)
        assertEquals(-16.749, box.north, 1e-6)
        assertTrue(box.east - box.west < 1.0, "span=${box.east - box.west}")
    }

    @Test
    fun routeBoundsFramesFoundRouteAcrossTheAntimeridian() {
        assertEquals(null, routeBounds(emptyList()))
        val box = routeBounds(listOf(GeoPoint(-16.80, 179.95), GeoPoint(-16.78, 179.99), GeoPoint(-16.75, -179.95)))
        requireNotNull(box)
        assertEquals(179.95, box.west, 1e-6)
        assertEquals(180.05, box.east, 1e-6)
        assertEquals(-16.80, box.south, 1e-6)
        assertEquals(-16.75, box.north, 1e-6)
    }

    @Test
    fun aRouteIsFittedInsideTheMapThePageLeavesInView() {
        // A phone: under the search bar, above the half-open sheet.
        val padding = routeFitPadding(DpRect(0.dp, 80.dp, 412.dp, 500.dp), DpSize(412.dp, 915.dp))
        assertEquals(DpPadding(left = 32.dp, top = 112.dp, right = 32.dp, bottom = 447.dp), padding)
        // A tablet: beside the panel.
        val wide = routeFitPadding(DpRect(424.dp, 80.dp, 1280.dp, 700.dp), DpSize(1280.dp, 800.dp))
        assertEquals(DpPadding(left = 456.dp, top = 112.dp, right = 32.dp, bottom = 132.dp), wide)
    }

    @Test
    fun aRouteWaitsWhileThePageCoversTheMap() {
        // The phone sheet at its top: no map left under the bar (less than none under the notices),
        // or a strip when the page is short.
        assertFalse(PageRoom(DpRect(0.dp, 80.dp, 412.dp, 80.dp), sheetAtTop = true).holdsRoute)
        assertFalse(PageRoom(DpRect(0.dp, 120.dp, 412.dp, 80.dp), sheetAtTop = true).holdsRoute)
        assertFalse(PageRoom(DpRect(0.dp, 80.dp, 412.dp, 200.dp), sheetAtTop = true).holdsRoute)
        // A short page at its top that leaves much of the map.
        assertTrue(PageRoom(DpRect(0.dp, 80.dp, 412.dp, 636.dp), sheetAtTop = true).holdsRoute)
        // A lower stop, however small its room; the panel of a wide screen.
        assertTrue(PageRoom(DpRect(0.dp, 68.dp, 412.dp, 185.dp), sheetAtTop = false).holdsRoute)
        assertTrue(PageRoom(DpRect(0.dp, 92.dp, 412.dp, 137.dp), sheetAtTop = false).holdsRoute)
        assertTrue(PageRoom(DpRect(424.dp, 80.dp, 1280.dp, 800.dp), sheetAtTop = false).holdsRoute)
    }

    @Test
    fun aRouteWaitsWhileThereIsAboutNoMapInView() {
        // The sheet dragged up to its top: it is not at its top stop until let go.
        assertFalse(PageRoom(DpRect(0.dp, 80.dp, 412.dp, 80.dp), sheetAtTop = false).holdsRoute)
        assertFalse(PageRoom(DpRect(0.dp, 80.dp, 412.dp, 100.dp), sheetAtTop = false).holdsRoute)
    }

    @Test
    fun aSmallRoomKeepsAtLeastHalfOfItForTheRoute() {
        // The reference phone at the largest font: Peek leaves 117 dp between the bar and my location.
        assertEquals(
            DpPadding(left = 32.dp, top = 97.25.dp, right = 32.dp, bottom = 759.25.dp),
            routeFitPadding(DpRect(0.dp, 68.dp, 412.dp, 185.dp), DpSize(412.dp, 915.dp)),
        )
        val padding = routeFitPadding(DpRect(0.dp, 68.dp, 412.dp, 128.dp), DpSize(412.dp, 640.dp))
        assertEquals(15.dp, padding.top - 68.dp)
        assertEquals(15.dp, padding.bottom - 512.dp)
    }

    @Test
    fun aRouteFoundWithTheSheetAtItsTopIsFittedWhereTheSheetStops() =
        runTest {
            // The steps open at Full: the map left has no height.
            val rooms = MutableStateFlow<PageRoom?>(PageRoom(DpRect(0.dp, 80.dp, 412.dp, 80.dp), sheetAtTop = true))
            var got: DpRect? = null
            val job = launch { got = routeRoom(rooms) }
            advanceTimeBy(ROOM_SETTLE_MS * 4)
            runCurrent()
            assertNull(got)
            assertTrue(job.isActive)
            // The sheet lowered to Half: a new, taller room every frame.
            for (bottom in listOf(160, 240, 320, 400, 460)) {
                rooms.value = PageRoom(DpRect(0.dp, 80.dp, 412.dp, bottom.dp), sheetAtTop = false)
                advanceTimeBy(16)
                runCurrent()
                assertNull(got)
            }
            val half = DpRect(0.dp, 80.dp, 412.dp, 500.dp)
            rooms.value = PageRoom(half, sheetAtTop = false)
            advanceTimeBy(ROOM_SETTLE_MS + 1)
            runCurrent()
            assertEquals(half, got)
            assertTrue(job.isCompleted)
        }

    @Test
    fun aShortPageAtItsTopStillCoversTheMap() =
        runTest {
            // A short page's top stop leaves a strip of map: the route waits for the sheet to come down.
            val rooms = MutableStateFlow<PageRoom?>(PageRoom(DpRect(0.dp, 80.dp, 412.dp, 200.dp), sheetAtTop = true))
            var got: DpRect? = null
            val job = launch { got = routeRoom(rooms) }
            advanceTimeBy(ROOM_SETTLE_MS * 4)
            runCurrent()
            assertNull(got)
            assertTrue(job.isActive)
            job.cancel()
        }

    @Test
    fun aRouteFoundAtRestIsFittedIntoTheRoomThere() =
        runTest {
            val half = DpRect(0.dp, 80.dp, 412.dp, 500.dp)
            var got: DpRect? = null
            launch { got = routeRoom(MutableStateFlow(PageRoom(half, sheetAtTop = false))) }
            advanceTimeBy(ROOM_SETTLE_MS + 1)
            runCurrent()
            assertEquals(half, got)
        }

    @Test
    fun aRouteFoundAtTheLowestStopIsFittedThereHoweverSmall() =
        runTest {
            // The reference phone at the largest font: 117 dp; with a status and a navigation bar, 45 dp.
            for (peek in listOf(DpRect(0.dp, 68.dp, 412.dp, 185.dp), DpRect(0.dp, 92.dp, 412.dp, 137.dp))) {
                var got: DpRect? = null
                launch { got = routeRoom(MutableStateFlow(PageRoom(peek, sheetAtTop = false))) }
                advanceTimeBy(ROOM_SETTLE_MS + 1)
                runCurrent()
                assertEquals(peek, got)
            }
        }

    @Test
    fun aRouteFoundAsTheSheetIsDraggedUpWaitsForTheMapInView() =
        runTest {
            val rooms = MutableStateFlow<PageRoom?>(PageRoom(DpRect(0.dp, 80.dp, 412.dp, 90.dp), sheetAtTop = false))
            var got: DpRect? = null
            val job = launch { got = routeRoom(rooms) }
            advanceTimeBy(ROOM_SETTLE_MS * 4)
            runCurrent()
            assertNull(got)
            // Let go: the sheet comes back to Half.
            val half = DpRect(0.dp, 80.dp, 412.dp, 500.dp)
            rooms.value = PageRoom(half, sheetAtTop = false)
            advanceTimeBy(ROOM_SETTLE_MS + 1)
            runCurrent()
            assertEquals(half, got)
            assertTrue(job.isCompleted)
        }

    @Test
    fun aRouteFoundAsThePageIsLaidOutAnewWaitsForItsRoom() =
        runTest {
            // Back from Settings with the steps open: the sheet reports its room in its first frames.
            val rooms = MutableStateFlow<PageRoom?>(null)
            var got: DpRect? = null
            val job = launch { got = routeRoom(rooms) }
            advanceTimeBy(100)
            rooms.value = PageRoom(DpRect(0.dp, 80.dp, 412.dp, 80.dp), sheetAtTop = true)
            advanceTimeBy(OPEN_ROOM_WAIT_MS * 4)
            runCurrent()
            assertNull(got)
            assertTrue(job.isActive)
            job.cancel()
        }

    @Test
    fun aRouteWhosePageReportsNoRoomIsFittedToTheWholeMap() =
        runTest {
            var done = false
            launch {
                assertNull(routeRoom(MutableStateFlow<PageRoom?>(null)))
                done = true
            }
            advanceTimeBy(OPEN_ROOM_WAIT_MS - 1)
            runCurrent()
            assertFalse(done)
            advanceTimeBy(2)
            runCurrent()
            assertTrue(done)
        }

    @Test
    fun withoutARoomYetTheBottomHalfIsLeftForTheSheet() {
        assertEquals(DpPadding(left = 32.dp, top = 136.dp, right = 32.dp, bottom = 400.dp), routeFitPadding(null, DpSize(412.dp, 800.dp)))
    }

    @Test
    fun theCreditsAreThoseOfTheServerThatFoundTheRouteAndTheFixTheMapLink() {
        val defaults = AppSettings().servers
        val fossgis = defaults[Service.Valhalla].first()
        assertEquals(fossgis.attribution + ServerDefaults.fixTheMap, routeCredits(defaults, fossgis.url))
        val withOwn = AppSettings().withServerAdded(Service.Valhalla, "https://valhalla.example.org")
        val own = (withOwn as AppSettings.AddServerResult.Added).settings.servers[Service.Valhalla].last()
        assertEquals(
            listOf(
                AttributionLink("valhalla.example.org", "https://valhalla.example.org"),
                ServerDefaults.openStreetMap,
                ServerDefaults.fixTheMap,
            ),
            routeCredits(withOwn.settings.servers, own.url),
        )
    }

    private val kunsthaus = GeoPoint(47.3702, 8.5486)

    @Test
    fun onlyDirectionsToldTheLocationIsOffAskAgainWhenTheAppComesBack() {
        assertTrue(asksAgainOnReturn(RouteStatus.NoLocation(NoLocationReason.LocationOff)))
        // A slow first fix or a refused permission dialog: not asked again behind the user's back.
        assertFalse(asksAgainOnReturn(RouteStatus.NoLocation(NoLocationReason.NoFix)))
        assertFalse(asksAgainOnReturn(RouteStatus.NoLocation(NoLocationReason.AccessNotAllowed)))
        assertFalse(asksAgainOnReturn(RouteStatus.NoLocation(NoLocationReason.AccessOff)))
        assertFalse(asksAgainOnReturn(RouteStatus.Locating))
        assertFalse(asksAgainOnReturn(RouteStatus.Unreachable))
    }

    @Test
    fun aMissingPositionNamesThePermissionFirstThenTheLocationSetting() {
        val refusedForGood = LocationPermission.NotGranted(canRequest = false)
        val refused = LocationPermission.NotGranted(canRequest = true)
        assertEquals(NoLocationReason.AccessOff, missingPositionReason(refusedForGood, trackingUnavailable = true))
        assertEquals(NoLocationReason.AccessNotAllowed, missingPositionReason(refused, trackingUnavailable = false))
        // Not known whether Android would ask again (before the first answer): the dialog is tried.
        assertEquals(NoLocationReason.AccessNotAllowed, missingPositionReason(LocationPermission.NotGranted(canRequest = null), false))
        // The dialog never answered: not called a location problem either.
        assertEquals(NoLocationReason.AccessNotAllowed, missingPositionReason(LocationPermission.NotDetermined, trackingUnavailable = true))
        val granted = LocationPermission.Granted(accuracy = null)
        assertEquals(NoLocationReason.LocationOff, missingPositionReason(granted, trackingUnavailable = true))
        assertEquals(NoLocationReason.NoFix, missingPositionReason(granted, trackingUnavailable = false))
        val approximate = LocationPermission.Granted(LocationAccuracyAuthorization.Approximate)
        assertEquals(NoLocationReason.NoFix, missingPositionReason(approximate, trackingUnavailable = false))
        assertEquals(NoLocationReason.Approximate, missingPositionReason(approximate, trackingUnavailable = false, requirePrecise = true))
        assertEquals(NoLocationReason.LocationOff, missingPositionReason(approximate, trackingUnavailable = true, requirePrecise = true))
    }

    /** A controller whose directions wait for a position, as after a tap on Directions with location unavailable. */
    private fun TestScope.waitingDirections(): DirectionsController {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope)
        directions.start("osm:node/1", kunsthaus, null)
        return directions
    }

    @Test
    fun aRetryThatDoesNotBringLocationBackSaysThePositionIsMissing() =
        runTest {
            val directions = waitingDirections()
            var retried = false
            retryLocationFor(directions, { retried = true }, MutableStateFlow(true))
            advanceTimeBy(LocationRetryGrace - 1.seconds)
            assertTrue(retried)
            assertEquals(RouteStatus.Locating, directions.directions.value?.status, "not before the grace ends")
            advanceTimeBy(2.seconds)
            // Long before the controller's own wait (30 s) ends; the phone's location is off.
            assertEquals(RouteStatus.NoLocation(NoLocationReason.LocationOff), directions.directions.value?.status)
        }

    @Test
    fun aRetryThatBringsLocationBackKeepsWaitingForThePosition() =
        runTest {
            val directions = waitingDirections()
            val unavailable = MutableStateFlow(true)
            retryLocationFor(directions, {}, unavailable)
            advanceTimeBy(1.seconds)
            unavailable.value = false
            advanceTimeBy(LocationRetryGrace)
            assertEquals(RouteStatus.Locating, directions.directions.value?.status)
        }

    @Test
    fun aFailedRetrySaysThePositionIsMissingAlsoAfterAModeChangeOrASwap() =
        runTest {
            val directions = waitingDirections()
            retryLocationFor(directions, {}, MutableStateFlow(true))
            advanceTimeBy(1.seconds)
            directions.selectMode(TravelMode.Walk)
            directions.swap()
            advanceTimeBy(LocationRetryGrace)
            val shown = directions.directions.value
            assertEquals(RouteStatus.NoLocation(NoLocationReason.LocationOff), shown?.status)
            assertEquals(TravelMode.Walk, shown?.mode)
            assertTrue(shown?.reversed == true)
        }

    @Test
    fun aFailedRetryLeavesDirectionsOpenedAgainMeanwhileWaiting() =
        runTest {
            val directions = waitingDirections()
            retryLocationFor(directions, {}, MutableStateFlow(true))
            advanceTimeBy(1.seconds)
            directions.close()
            directions.start("osm:node/1", kunsthaus, null)
            advanceTimeBy(LocationRetryGrace)
            assertEquals(RouteStatus.Locating, directions.directions.value?.status)
        }

    @Test
    fun theRetryIsForTheDirectionsOpenWhenItIsAskedNotWhenItRuns() =
        runTest {
            val directions = waitingDirections()
            retryLocationFor(directions, {}, MutableStateFlow(true))
            // Opened again before the retry's coroutine first runs.
            directions.close()
            directions.start("osm:node/1", kunsthaus, null)
            advanceTimeBy(LocationRetryGrace + 1.seconds)
            assertEquals(RouteStatus.Locating, directions.directions.value?.status)
        }

    @Test
    fun aFailedRetryOpensNothingOnceTheDirectionsAreClosed() =
        runTest {
            val directions = waitingDirections()
            retryLocationFor(directions, {}, MutableStateFlow(true))
            advanceTimeBy(1.seconds)
            directions.close()
            advanceTimeBy(LocationRetryGrace)
            assertNull(directions.directions.value)
        }

    @Test
    fun aPagesDirectionsAndTheirAskingAgainTellThePlacesElement() {
        val asked = mutableListOf<List<Any?>>()
        val start: StartDirections = { uri, to, osm, reversed, _, _, _, _ -> asked += listOf(uri, to, osm, reversed) }
        val florist = GeoPoint(47.37002, 8.54002)
        val place = PlaceRef("osm:node/22", "Florist", florist, osm = OsmId(OsmType.Node, 22), source = PlaceSource.Map)
        assertNull(directionsAction(start, place, null))
        directionsAction(start, place, florist)!!.invoke()
        assertEquals(listOf<Any?>("osm:node/22", florist, OsmId(OsmType.Node, 22), false), asked.single())
        val open =
            Directions(
                "osm:node/22",
                florist,
                TravelMode.Walk,
                null,
                RouteStatus.Locating,
                reversed = true,
                placeOsm = OsmId(OsmType.Node, 22),
            )
        start.again(open)
        assertEquals(listOf<Any?>("osm:node/22", florist, OsmId(OsmType.Node, 22), true), asked.last())
    }

    @Test
    fun askingAgainKeepsTheStopsAndTheThroughPoints() {
        // Try again, Your location and back from Settings ask for the same route: shaping points included.
        var askedStops: List<RouteStop>? = null
        var askedThrough: List<RouteThroughPoint>? = null
        val start: StartDirections = { _, _, _, _, stops, _, _, through ->
            askedStops = stops
            askedThrough = through
        }
        val stop = RouteStop("osm:node/5", GeoPoint(47.371, 8.541), "Stop")
        val through = listOf(RouteThroughPoint(GeoPoint(47.372, 8.542), legIndex = 1))
        val open =
            Directions(
                "osm:node/22",
                GeoPoint(47.37002, 8.54002),
                TravelMode.Car,
                null,
                RouteStatus.Locating,
                stops = listOf(stop),
                throughPoints = through,
            )
        start.again(open)
        assertEquals(listOf(stop), askedStops)
        assertEquals(through, askedThrough)
    }

    @Test
    fun resolveLinkedRouteFallsBackToNameAndNeverUsesRouteUrlAsDestinationUri() =
        runTest {
            val destPoint = GeoPoint(47.3702, 8.5486)
            val routeWithNameOnly =
                LinkedPlaceState(
                    place = PlaceRef("https://www.google.com/maps/dir/Home/Stop/Kunsthaus", "Kunsthaus", null, null, PlaceSource.LinkText),
                    provider = LinkProvider.Google,
                    placedAt = 1L,
                    route =
                        LinkedRoute(
                            origin = LinkStop(null, null, "42 Private Lane"),
                            waypoints = listOf(LinkStop(GeoPoint(47.3748, 8.5435), "Central", null)),
                            destination = LinkStop(point = null, name = "Kunsthaus", query = null),
                            mode = LinkTravelMode.Walking,
                        ),
                )
            // Never opens a place page for the raw route link while stops resolve.
            assertNull(shownLinkedPlace(routeWithNameOnly))

            val geocoded = mutableListOf<String>()
            val resolved =
                resolveLinkedRoute(routeWithNameOnly) { q ->
                    geocoded += q
                    when (q) {
                        "Kunsthaus" -> {
                            PlaceRef(
                                "https://www.openstreetmap.org/way/1",
                                "Kunsthaus",
                                destPoint,
                                OsmId(OsmType.Way, 1),
                                PlaceSource.Photon,
                            )
                        }

                        "42 Private Lane" -> {
                            PlaceRef("geo:47.3779,8.5403", "Home", GeoPoint(47.3779, 8.5403), null, PlaceSource.Photon)
                        }

                        else -> {
                            null
                        }
                    }
                }!!
            assertEquals(listOf("Kunsthaus", "42 Private Lane"), geocoded)
            assertEquals("https://www.openstreetmap.org/way/1", resolved.destination.uri)
            assertEquals(TravelMode.Walk, resolved.mode)
            assertEquals(GeoPoint(47.3779, 8.5403), resolved.origin?.point)

            // When destination already has coordinates, uri is osm or geo:, never the raw route link.
            val directCoordState =
                routeWithNameOnly.copy(
                    route = routeWithNameOnly.route!!.copy(destination = LinkStop(destPoint, "Kunsthaus", null)),
                )
            val direct = resolveLinkedRoute(directCoordState, geocode = null)!!
            assertEquals("geo:47.3702,8.5486", direct.destination.uri)
        }

    @Test
    fun isLinkedPlaceOpeningIsTrueWhileFollowingLinkOrResolvingRouteStops() {
        val route =
            LinkedRoute(
                origin = null,
                waypoints = listOf(LinkStop(null, "Stop", "Stop")),
                destination = LinkStop(null, "Dest", "Dest"),
                mode = null,
            )
        assertTrue(isLinkedPlaceOpening(LinkedPlaceState(opening = true), hasDirections = false))
        assertTrue(isLinkedPlaceOpening(LinkedPlaceState(opening = true), hasDirections = true))
        assertTrue(isLinkedPlaceOpening(LinkedPlaceState(opening = false, route = route), hasDirections = true))
        assertFalse(isLinkedPlaceOpening(LinkedPlaceState(opening = false, route = route), hasDirections = false))
        assertFalse(isLinkedPlaceOpening(LinkedPlaceState(opening = false, route = null), hasDirections = true))
    }

    @Test
    fun closingDirectionsKeepsIncomingLinkMessagesAndDismissesRouteMessages() {
        assertFalse(shouldDismissSnackbarOnDirectionsClose(ROUTE_LINK_DESTINATION_NOT_FOUND))
        assertFalse(shouldDismissSnackbarOnDirectionsClose(ROUTE_LINK_STOPS_NOT_FOUND))
        assertFalse(shouldDismissSnackbarOnDirectionsClose(LinkedPlaces.NOT_A_MAP_LINK))
        assertTrue(shouldDismissSnackbarOnDirectionsClose("Removed Central"))
        assertTrue(shouldDismissSnackbarOnDirectionsClose("Stops reordered"))
        assertTrue(shouldDismissSnackbarOnDirectionsClose("Already in best order"))
    }

    @Test
    fun positionToGeoPointOrNullAcceptsWgs84AndRejectsNaNInfinityAndOutOfRange() {
        assertEquals(GeoPoint(47.37, 8.54), Position(longitude = 8.54, latitude = 47.37).toGeoPointOrNull())
        assertNull(Position(longitude = Double.NaN, latitude = 47.37).toGeoPointOrNull())
        assertNull(Position(longitude = 8.54, latitude = Double.POSITIVE_INFINITY).toGeoPointOrNull())
        assertNull(Position(longitude = 8.54, latitude = 90.01).toGeoPointOrNull())
        assertNull(Position(longitude = -180.01, latitude = 47.37).toGeoPointOrNull())
        assertEquals(12.5, guidanceAccuracyMeters(12.5))
        assertEquals(0.0, guidanceAccuracyMeters(0.0))
        assertNull(guidanceAccuracyMeters(-1.0))
        assertNull(guidanceAccuracyMeters(Double.NaN))
        assertNull(guidanceAccuracyMeters(Double.POSITIVE_INFINITY))
    }
}
