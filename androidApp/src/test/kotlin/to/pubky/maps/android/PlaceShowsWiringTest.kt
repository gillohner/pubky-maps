package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.DepartureRunDirectionsSyncEffect
import to.pubky.maps.map.DepartureRunMapBridge
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapPlacesLayer
import to.pubky.maps.map.MapRouteUiState
import to.pubky.maps.map.PageRoom
import to.pubky.maps.map.SavedCameraView
import to.pubky.maps.map.ShownPlace
import to.pubky.maps.map.StartDirections
import to.pubky.maps.map.rememberDepartureRunSlotConfig
import to.pubky.maps.map.rememberMapRouteUiState
import to.pubky.maps.map.rememberPlacePage
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DepartureRunRestore
import to.pubky.maps.place.Departures
import to.pubky.maps.place.DeparturesAnswer
import to.pubky.maps.place.DeparturesController
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.StopBoard
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStatus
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
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Live wiring tests for [rememberPlacePage] -> [to.pubky.maps.map.PlacePageSlot.shows] -> [to.pubky.maps.map.MapScreen]:
 * verifies that opening a departure run, directions, a transit trip page, or a full transit leg
 * run through the real slot builder closes an open Layers panel, while 60 s run refreshes keep it open.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class PlaceShowsWiringTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val damPoint = GeoPoint(52.3731, 4.8926)
    private val centraalPoint = GeoPoint(52.3791, 4.9003)
    private val damPlace =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/9140785825",
            name = "Dam",
            point = damPoint,
            osm = null,
            source = PlaceSource.Map,
            category = "Tram stop",
        )

    private fun emptyPlaceData() =
        object : PlaceData {
            override suspend fun card(uris: List<String>) = SourceAnswer.Unreachable

            override suspend fun cards(uris: List<String>) = SourceAnswer.Unreachable

            override suspend fun resolve(uri: String) = SourceAnswer.Unreachable

            override suspend fun placesIn(
                bbox: GeoBox,
                cursor: String?,
            ): SourceAnswer<MapPlacesPage> = SourceAnswer.Unreachable

            override suspend fun views(
                uris: List<String>,
                viewer: String?,
            ): SourceAnswer<List<ResourceView>> = SourceAnswer.Unreachable

            override suspend fun posts(
                resourceId: String,
                embeds: Boolean,
                skip: Int,
                limit: Int,
            ): SourceAnswer<List<PlacePost>> = SourceAnswer.Unreachable

            override suspend fun people(
                ids: List<String>,
                viewer: String?,
            ): SourceAnswer<List<PlacePerson>> = SourceAnswer.Unreachable
        }

    private fun noopBridge() =
        object : DepartureRunMapBridge {
            override fun currentCamera() = SavedCameraView(52.3731, 4.8926, 15.0, 0.0, 0.0)

            override suspend fun fitRun(
                bounds: GeoBox,
                rooms: Flow<PageRoom?>,
            ) {}

            override suspend fun moveToStep(
                point: GeoPoint,
                rooms: Flow<PageRoom?>,
            ) {}

            override suspend fun moveToBrowsedStop(
                point: GeoPoint,
                zoom: Double,
                rooms: Flow<DpRect?>,
            ) {}

            override suspend fun restoreCamera(camera: SavedCameraView) {}
        }

    private fun liveBoard(planned: Long): StopBoard =
        StopBoard(
            stop = "Amsterdam, Dam",
            departures =
                listOf(
                    Departure(
                        line = "17",
                        to = "Centraal Station",
                        planned = planned,
                        mode = TransitLegMode.Tram,
                        tripId = "nl-trip-17",
                    ),
                ),
            timeZoneId = "Europe/Amsterdam",
            api = DeparturesApi.Motis,
            stopId = "dam-1",
            stopPoint = damPoint,
        )

    private fun liveTripLeg(planned: Long): TransitLeg {
        val stops =
            listOf(
                TransitStopPoint(
                    "Osdorp",
                    GeoPoint(52.356, 4.789),
                    time = Instant.fromEpochSeconds(planned - 600),
                    scheduledTime = Instant.fromEpochSeconds(planned - 600),
                ),
                TransitStopPoint(
                    "Amsterdam, Dam",
                    damPoint,
                    time = Instant.fromEpochSeconds(planned),
                    scheduledTime = Instant.fromEpochSeconds(planned),
                    track = "A",
                ),
                TransitStopPoint(
                    "Centraal Station",
                    centraalPoint,
                    arrivalTime = Instant.fromEpochSeconds(planned + 420),
                    scheduledArrivalTime = Instant.fromEpochSeconds(planned + 420),
                ),
            )
        return TransitLeg(
            mode = TransitLegMode.Tram,
            routeShortName = "17",
            routeLongName = "Tram 17",
            routeColorHex = "c62828",
            routeTextColorHex = "ffffff",
            headsign = "Centraal Station",
            agencyName = "GVB",
            from = stops[0],
            to = stops[2],
            durationSeconds = 1020L,
            distanceMeters = null,
            points = stops.mapNotNull { it.point },
            intermediateStops = listOf(stops[1]),
            realTime = true,
            cancelled = false,
            tripId = "nl-trip-17",
        )
    }

    private fun liveTripRun(planned: Long): TransitTripRun {
        val leg = liveTripLeg(planned)
        return TransitTripRun(
            tripId = "nl-trip-17",
            itinerary =
                TransitItinerary(
                    id = "nl-trip-17",
                    startTime = leg.from.time!!,
                    endTime = leg.to.arrivalTime!!,
                    durationSeconds = 1020L,
                    transfers = 0,
                    legs = listOf(leg),
                ),
            server = "https://api.transitous.org",
        )
    }

    @Composable
    private fun LivePlaceAndLayersHost(
        boardState: StopBoard,
        initialPlace: PlaceRef?,
        opening: Boolean,
        departureTripAnswer: () -> TransitTripRunAnswer = {
            TransitTripRunAnswer.Found(liveTripRun(boardState.departures.first().planned))
        },
        onReady: (MapRouteUiState, PlaceServices, (PlaceRef?) -> Unit) -> Unit,
    ) {
        val scope = rememberCoroutineScope()
        val ui = rememberMapRouteUiState()
        val services =
            remember {
                val data = emptyPlaceData()
                val pages = PlacePageController(data, cache = null, scope = scope)
                val layer = MapPlacesLayer(data, scope)
                val leg = liveTripLeg(boardState.departures.first().planned)
                val plan =
                    TransitPlan(
                        itineraries =
                            listOf(
                                TransitItinerary(
                                    id = "nl-trip-17",
                                    startTime = leg.from.time!!,
                                    endTime = leg.to.arrivalTime!!,
                                    durationSeconds = 1020L,
                                    transfers = 0,
                                    legs = listOf(leg),
                                ),
                            ),
                        server = "https://api.transitous.org",
                    )
                val transitClient: (TransitPlanAnswer) -> TransitRouting = { planAnswer ->
                    object : TransitRouting {
                        override suspend fun plan(
                            from: GeoPoint,
                            to: GeoPoint,
                            time: TransitTimeChoice,
                            pageCursor: String?,
                        ) = planAnswer

                        override suspend fun trip(
                            tripId: String,
                            preferredServer: String?,
                        ) = departureTripAnswer()

                        override suspend fun trip(
                            tripId: String,
                            preferredServer: String?,
                            bypassCache: Boolean,
                        ) = departureTripAnswer()
                    }
                }
                val directions =
                    DirectionsController(
                        routing =
                            Routing { _, _ ->
                                RouteAnswer.Found(Route(listOf(damPoint, centraalPoint), 180.0, 900.0), "fixture")
                            },
                        scope = scope,
                        transit = transitClient(TransitPlanAnswer.Found(plan)),
                    )
                val departures =
                    DeparturesController(
                        source = Departures { DeparturesAnswer.Found(boardState) },
                        scope = scope,
                        transit = transitClient(TransitPlanAnswer.Unreachable),
                        offlineMode = { false },
                    )
                PlaceServices(pages = pages, layer = layer, data = data, directions = directions, departures = departures)
            }
        var currentPlace by remember { mutableStateOf(initialPlace) }
        LaunchedEffect(initialPlace) {
            currentPlace = initialPlace
            ui.tappedState.value = initialPlace
        }
        SideEffect {
            onReady(ui, services) { next ->
                currentPlace = next
                ui.tappedState.value = next
            }
        }
        val directions = services.directions!!
        val directionsState = directions.directions.collectAsStateWithLifecycle().value
        val startDirections =
            remember(directions) {
                StartDirections { uri, to, osm, reversed, stops, mode, _, throughPoints ->
                    directions.start(
                        placeUri = uri,
                        place = to,
                        position = GeoPoint(52.370, 4.890),
                        reversed = reversed,
                        placeOsm = osm,
                        stops = stops,
                        throughPoints = throughPoints,
                        mode = mode ?: TravelMode.Car,
                    )
                }
            }
        val directionsUi =
            directionsState?.let { state ->
                DirectionsUi(
                    directions = state,
                    onMode = directions::selectMode,
                    onStep = directions::showStep,
                    onClose = directions::close,
                    onSwap = directions::swap,
                    onRetry = directions::retry,
                    onOpenSettings = null,
                    onStart = {},
                    onSelectTransitTrip = directions::selectTransitTrip,
                    onOpenTransitTrip = directions::openTransitTrip,
                    onCloseTransitTrip = directions::closeTransitTrip,
                    onOpenTransitLegRun = directions::openTransitLegRun,
                    onCloseTransitRun = directions::closeTransitRun,
                )
            }
        val shown =
            currentPlace?.let { place ->
                ShownPlace(
                    place,
                    SheetStop.Half,
                    onClose = {
                        currentPlace = null
                        ui.tappedState.value = null
                    },
                )
            }
        DepartureRunDirectionsSyncEffect(
            directionsPlaceUri = directionsState?.placeUri,
            ui = ui,
            closeSearch = {},
            closeLinkedPlace = {},
            departures = services.departures,
        )
        val departureRunConfig =
            rememberDepartureRunSlotConfig(
                places = services,
                shown = shown,
                linkOpening = opening && shown == null,
                hasDirections = directionsState != null,
                ui = ui,
                bridge = remember { noopBridge() },
                onOpenLink = {},
            )
        val slot =
            rememberPlacePage(
                places = services,
                shown = shown,
                userLocation = GeoPoint(52.370, 4.890),
                onSharePlace = null,
                openIn = null,
                writes = null,
                photos = null,
                photoLocationsPublic = false,
                onWrite = { _, _ -> },
                onSignInAgainForTypedPosts = null,
                startDirections = startDirections,
                directions = directionsUi,
                onAddToRoute = null,
                onReportProblem = null,
                onOpenStreetView = {},
                typedPosts = false,
                typedPostsGrant = TypedPostsGrant.Unknown,
                opening = opening,
                offlineMode = false,
                departureRun = departureRunConfig,
                onSheetMoved = {},
            )
        var layerChoice by remember { mutableStateOf(MapLayerChoice(MapType.Default, MapLayerChoice.DEFAULT_DETAILS, usable = true)) }
        PlaceholderMap(
            placePage = slot,
            layers =
                MapLayersUi(
                    choice = layerChoice,
                    onMapTypeChange = { layerChoice = layerChoice.copy(type = it) },
                    onDetailChange = { detail, on ->
                        layerChoice =
                            layerChoice.copy(
                                details = if (on) layerChoice.details + detail else layerChoice.details - detail,
                            )
                    },
                ),
        )
    }

    private fun layersPanel() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers"))

    private fun openLayers() {
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        layersPanel().assertIsDisplayed()
    }

    @Test
    fun openingDepartureRunDirectionsTripPageAndTripRunClosesLayersOnPhone() {
        verifyLiveTransitionsCloseLayers()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun openingDepartureRunDirectionsTripPageAndTripRunClosesLayersOnWideScreen() {
        verifyLiveTransitionsCloseLayers()
    }

    @Test
    fun resolvingLoadingLinkClosesOpenLayersPanel() {
        val planned = Clock.System.now().epochSeconds + 600L
        val board = liveBoard(planned)
        var opening by mutableStateOf(true)
        var uiRef: MapRouteUiState? = null
        var setPlace: ((PlaceRef?) -> Unit)? = null

        compose.setContent {
            PubkyMapsTheme {
                LivePlaceAndLayersHost(
                    boardState = board,
                    initialPlace = null,
                    opening = opening,
                ) { ui, _, updatePlace ->
                    uiRef = ui
                    setPlace = updatePlace
                }
            }
        }
        compose.waitForIdle()
        openLayers()

        compose.runOnUiThread {
            opening = false
            setPlace?.invoke(damPlace)
        }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()
        assertEquals(damPlace, uiRef?.tappedState?.value)
    }

    private fun verifyLiveTransitionsCloseLayers() {
        val planned = Clock.System.now().epochSeconds + 600L
        val board = liveBoard(planned)
        var tripCalls = 0
        var refreshedStops = false
        var servicesRef: PlaceServices? = null

        compose.setContent {
            PubkyMapsTheme {
                LivePlaceAndLayersHost(
                    boardState = board,
                    initialPlace = damPlace,
                    opening = false,
                    departureTripAnswer = {
                        tripCalls += 1
                        val run = liveTripRun(planned)
                        val refreshed =
                            if (!refreshedStops) {
                                run
                            } else {
                                val updatedLeg = run.leg!!.copy(cancelled = true)
                                run.copy(itinerary = run.itinerary.copy(legs = listOf(updatedLeg)))
                            }
                        TransitTripRunAnswer.Found(refreshed)
                    },
                ) { _, services, _ ->
                    servicesRef = services
                }
            }
        }
        compose.waitUntil(5_000) {
            servicesRef
                ?.departures
                ?.state
                ?.value
                ?.board != null
        }
        compose.waitForIdle()

        val services = servicesRef!!
        val departures = services.departures!!
        val directions = services.directions!!

        // 1. Layers opened over the place sheet stays open until a departure run opens.
        openLayers()
        compose.runOnUiThread {
            departures.selectDeparture(
                departures.state.value!!.stop,
                board,
                board.departures.first(),
            )
        }
        compose.waitUntil(5_000) { departures.runState.value != null }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()

        // 2. A live run refresh keeping the same DepartureTapKey leaves Layers open.
        openLayers()
        val openRun = departures.runState.value!!
        refreshedStops = true
        compose.runOnUiThread {
            departures.restoreRun(
                DepartureRunRestore(
                    hostStop = openRun.hostStop,
                    hostBoard = openRun.hostBoard,
                    departure = openRun.departure,
                    leg = openRun.leg,
                    boardStopIndex = openRun.boardStopIndex,
                    hasShape = openRun.hasShape,
                    tripId = openRun.tripId,
                    server = openRun.server,
                    fittedRunKey = openRun.fittedRunKey,
                ),
            )
        }
        compose.waitUntil(5_000) {
            tripCalls >= 2 && departures.runState.value
                ?.leg
                ?.cancelled == true
        }
        compose.waitForIdle()
        layersPanel().assertIsDisplayed()

        // Close the departure run while Layers is open -> Layers closes and the stop page returns.
        compose.runOnUiThread { departures.closeRun() }
        compose.waitUntil(5_000) { departures.runState.value == null }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()

        openLayers()
        compose.runOnUiThread {
            directions.start(
                placeUri = damPlace.uri,
                place = damPoint,
                position = GeoPoint(52.370, 4.890),
                mode = TravelMode.Car,
            )
        }
        compose.waitUntil(5_000) { directions.directions.value != null }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()

        // 3. Switching to Transit, then opening a trip page and its full leg run each close Layers.
        compose.runOnUiThread {
            directions.selectMode(TravelMode.Transit)
        }
        compose.waitUntil(5_000) {
            directions.directions.value?.status is RouteStatus.TransitFound
        }
        compose.waitForIdle()

        openLayers()
        compose.runOnUiThread {
            directions.openTransitTrip(0)
        }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()

        refreshedStops = false
        openLayers()
        compose.runOnUiThread {
            val leg = liveTripLeg(planned)
            directions.openTransitLegRun(leg)
        }
        compose.waitUntil(5_000) {
            (directions.directions.value?.status as? RouteStatus.TransitFound)?.tripRun is TransitRunState.Found
        }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()

        // A live transit refresh while Layers is open over the trip run leaves Layers open.
        openLayers()
        val callsBeforeTransitRefresh = tripCalls
        refreshedStops = true
        compose.runOnUiThread {
            compose.activity.lifecycleScope.launch { directions.refreshTransitLive() }
        }
        compose.waitUntil(5_000) {
            tripCalls > callsBeforeTransitRefresh &&
                (
                    (directions.directions.value?.status as? RouteStatus.TransitFound)?.tripRun as? TransitRunState.Found
                )?.run?.leg?.cancelled == true
        }
        compose.waitForIdle()
        layersPanel().assertIsDisplayed()

        // Close the trip run, then close the trip page, then close Directions: each closes Layers.
        compose.runOnUiThread { directions.closeTransitRun() }
        compose.waitUntil(5_000) {
            (directions.directions.value?.status as? RouteStatus.TransitFound)?.tripRun == null
        }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()

        openLayers()
        compose.runOnUiThread { directions.closeTransitTrip() }
        compose.waitUntil(5_000) {
            (directions.directions.value?.status as? RouteStatus.TransitFound)?.tripPageOpen == false
        }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()

        // 4. Closing Directions back to the place page closes Layers too.
        openLayers()
        compose.runOnUiThread {
            directions.close()
        }
        compose.waitUntil(5_000) { directions.directions.value == null }
        compose.waitForIdle()
        layersPanel().assertDoesNotExist()
        compose.onNodeWithText("Dam").assertIsDisplayed()
    }
}
