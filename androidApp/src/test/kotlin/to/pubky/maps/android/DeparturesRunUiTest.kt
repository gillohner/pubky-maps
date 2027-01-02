package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.DepartureRunDirectionsSyncEffect
import to.pubky.maps.map.DepartureRunMapBridge
import to.pubky.maps.map.MapPlacesLayer
import to.pubky.maps.map.MapRouteUiState
import to.pubky.maps.map.PageRoom
import to.pubky.maps.map.SavedCameraView
import to.pubky.maps.map.ShownPlace
import to.pubky.maps.map.StartDirections
import to.pubky.maps.map.popDepartureBackStack
import to.pubky.maps.map.rememberDepartureRunSlotConfig
import to.pubky.maps.map.rememberMapRouteUiState
import to.pubky.maps.map.rememberPlacePage
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DepartureRowNotice
import to.pubky.maps.place.DepartureRunFailure
import to.pubky.maps.place.DepartureRunState
import to.pubky.maps.place.DepartureRunUi
import to.pubky.maps.place.DepartureTapKey
import to.pubky.maps.place.Departures
import to.pubky.maps.place.DeparturesAnswer
import to.pubky.maps.place.DeparturesController
import to.pubky.maps.place.DeparturesState
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.StopBoard
import to.pubky.maps.place.StopKind
import to.pubky.maps.place.TransitStop
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitPlanAnswer
import to.pubky.maps.routing.TransitRouting
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTimeChoice
import to.pubky.maps.routing.TransitTripRun
import to.pubky.maps.routing.TransitTripRunAnswer
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.parseMotisTrip
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.TouchTarget
import kotlin.time.Clock
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class DeparturesRunUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val now = Instant.parse("2026-12-26T22:55:00Z")
    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-12-26"), LocalTime(22, 55)),
            nowMillis = now.toEpochMilliseconds(),
            timeZone = TimeZone.of("Europe/Amsterdam"),
            language = "en",
            distance = null,
        )
    private val damPoint = GeoPoint(52.3731, 4.8926)
    private val damStop = TransitStop("Dam", damPoint, StopKind.Rail)
    private val tram17 =
        Departure(
            line = "17",
            to = "Centraal Station",
            planned = Instant.parse("2026-12-26T23:11:00Z").epochSeconds,
            mode = TransitLegMode.Tram,
            tripId = "nl-trip-17",
        )
    private val board =
        StopBoard(
            stop = "Amsterdam, Dam",
            departures = listOf(tram17),
            timeZoneId = "Europe/Amsterdam",
            api = DeparturesApi.Motis,
            stopId = "dam-1",
            stopPoint = damPoint,
        )

    private val damPage =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9140785825",
                    name = "Dam",
                    point = damPoint,
                    osm = null,
                    source = PlaceSource.Map,
                    category = "Tram stop",
                ),
            posts =
                (1..12).map {
                    PlacePost(
                        uri = "pubky://a/pub/social/v1/posts/$it",
                        author = "a",
                        kind = "note",
                        content = "Tram stop note $it",
                        indexedAt = 1_795_000_000_000,
                        images = emptyList(),
                    )
                },
            loading = emptySet(),
        )

    private fun sampleRun(
        cancelled: Boolean = false,
        hasShape: Boolean = true,
    ): DepartureRunState {
        val stops =
            listOf(
                TransitStopPoint(
                    "Osdorp",
                    GeoPoint(52.356, 4.789),
                    time = Instant.parse("2026-12-26T22:50:00Z"),
                    scheduledTime = Instant.parse("2026-12-26T22:50:00Z"),
                ),
                TransitStopPoint(
                    "Amsterdam, Dam",
                    damPoint,
                    time = Instant.parse("2026-12-26T23:11:00Z"),
                    scheduledTime = Instant.parse("2026-12-26T23:11:00Z"),
                    track = "A",
                ),
                TransitStopPoint(
                    "Centraal Station",
                    GeoPoint(52.3791, 4.9003),
                    arrivalTime = Instant.parse("2026-12-26T23:18:00Z"),
                    scheduledArrivalTime = Instant.parse("2026-12-26T23:18:00Z"),
                    cancelled = cancelled,
                ),
            )
        val leg =
            TransitLeg(
                mode = TransitLegMode.Tram,
                routeShortName = "17",
                routeLongName = "Tram 17",
                routeColorHex = "c62828",
                routeTextColorHex = "ffffff",
                headsign = "Centraal Station",
                agencyName = "GVB",
                from = stops[0],
                to = stops[2],
                durationSeconds = 1680L,
                distanceMeters = null,
                points = if (hasShape) stops.mapNotNull { it.point } else emptyList(),
                intermediateStops = listOf(stops[1]),
                realTime = true,
                cancelled = cancelled,
                tripId = if (hasShape) "nl-trip-17" else null,
            )
        val itinerary =
            TransitItinerary(
                id = leg.tripId ?: "passlist",
                startTime = stops.first().plannedTime!!,
                endTime = stops.last().plannedArrivalTime!!,
                durationSeconds = 1680L,
                transfers = 0,
                legs = listOf(leg),
            )
        return DepartureRunState(
            hostStop = damStop,
            hostBoard = board,
            departure = tram17,
            key = DepartureTapKey.of(tram17),
            itinerary = itinerary,
            leg = leg,
            boardStopIndex = 1,
            hasShape = hasShape,
            tripId = leg.tripId,
            server = "https://api.transitous.org",
        )
    }

    @Test
    fun interactiveDepartureRowIs48DpButtonWithShowRouteDescriptionAndInlineFailures() {
        var tapped = 0
        var notice by mutableStateOf<DepartureRowNotice?>(null)
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departures = DeparturesState(damStop, board, loading = false),
                onSelectDeparture = { _, _ -> tapped += 1 },
                departureRowNotice = notice,
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        damPage,
                        context,
                        actions.copy(departureRowNotice = notice),
                    )
                }
            }
        }
        compose.waitForIdle()
        val row = compose.onNodeWithContentDescription("Tram 17 to Centraal Station at Sun 00:11, in 16 min, show route")
        row.assertExists()
        row.assertHeightIsAtLeast(48.dp)
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        row.performClick()
        assertEquals(1, tapped)

        notice = DepartureRowNotice(damStop, DepartureTapKey.of(tram17), loading = false, failure = DepartureRunFailure.Offline)
        compose.waitForIdle()
        compose.onNodeWithText("Needs a connection", useUnmergedTree = true).assertExists()

        notice = DepartureRowNotice(damStop, DepartureTapKey.of(tram17), loading = false, failure = DepartureRunFailure.NotFound)
        compose.waitForIdle()
        compose.onNodeWithText("Route not available", useUnmergedTree = true).assertExists()
    }

    @Test
    fun placeSheetShowsCancelledAndStopsOnlyDepartureRunAndDispatchesFocusOpenAndBack() {
        var focused: TransitStopPoint? = null
        var opened: TransitStopPoint? = null
        var backTapped = 0
        val cancelledRun = sampleRun(cancelled = true, hasShape = false)
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departureRun =
                    DepartureRunUi(
                        run = cancelledRun,
                        onBack = { backTapped += 1 },
                        onFocusStop = { focused = it },
                        onOpenStopPlace = { s, _ -> opened = s },
                        onOpenLink = {},
                    ),
            )
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    PlaceSheet(
                        damPage,
                        context,
                        actions,
                        SheetStop.Full,
                        {},
                        frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp, opensAtOnce = true),
                        modifier = Modifier.align(Alignment.BottomCenter).height(800.dp),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("Cancelled", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("Stops only", substring = true).assertExists()
        compose.onNodeWithText("This stop", substring = true).assertExists()
        compose.onNodeWithText("Sun 00:11", useUnmergedTree = true).assertExists()

        compose
            .onNode(
                SemanticsMatcher("OnClick label 'Show Amsterdam, Dam on map'") {
                    it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show Amsterdam, Dam on map"
                },
            ).performClick()
        assertEquals("Amsterdam, Dam", focused?.name)

        compose
            .onNode(
                SemanticsMatcher("OnClick label 'Open Centraal Station'") {
                    it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open Centraal Station"
                },
            ).performScrollTo()
            .performClick()
        assertEquals("Centraal Station", opened?.name)

        compose.onNodeWithContentDescription("Back to stop").performClick()
        assertEquals(1, backTapped)
    }

    @Test
    fun placeSheetBackFromDepartureRunRestoresScrollPositionAndSheetStop() {
        val run = sampleRun()
        var stop by mutableStateOf(SheetStop.Full)
        var activeRun by mutableStateOf<DepartureRunState?>(null)
        var showOtherStop by mutableStateOf(false)
        var reportedScroll = 0
        var initialScroll by mutableStateOf(0)
        var restoredCalls = 0
        val otherStopPage =
            damPage.copy(
                place = damPage.place.copy(uri = "osm:node:999", name = "Amsterdam, Centraal Station"),
            )

        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    val displayedPage = if (showOtherStop) otherStopPage else damPage
                    val actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                            departures = DeparturesState(damStop, board, loading = false),
                            onSelectDeparture = { _, _ ->
                                initialScroll = reportedScroll
                                activeRun = run
                                stop = SheetStop.Half
                            },
                            departureRun =
                                activeRun?.let { openRun ->
                                    DepartureRunUi(
                                        run = openRun,
                                        onBack = {
                                            activeRun = null
                                            stop = SheetStop.Full
                                        },
                                        onFocusStop = {},
                                        onOpenStopPlace = { _, _ -> },
                                        onOpenLink = {},
                                    )
                                },
                            initialPlaceScroll = if (showOtherStop) 0 else initialScroll,
                            onPlaceScrollChanged = { reportedScroll = it },
                            onPlaceScrollRestored = {
                                restoredCalls += 1
                                initialScroll = 0
                            },
                        )
                    PlaceSheet(
                        displayedPage,
                        context,
                        actions,
                        stop,
                        { stop = it },
                        frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp, opensAtOnce = true),
                        modifier = Modifier.align(Alignment.BottomCenter).height(800.dp),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Tram stop note 10").performScrollTo()
        compose.waitForIdle()
        val scrollBeforeTap = reportedScroll
        assertTrue("Expected scroll > 0 before tapping departure, got $scrollBeforeTap", scrollBeforeTap > 0)

        val row = compose.onNodeWithContentDescription("Tram 17 to Centraal Station at Sun 00:11, in 16 min, show route")
        row.performScrollTo()
        compose.waitForIdle()
        val departureScroll = reportedScroll
        row.performClick()
        compose.waitForIdle()

        assertEquals(SheetStop.Half, stop)
        compose.onNodeWithContentDescription("Back to stop").assertExists().performClick()
        compose.waitForIdle()

        assertEquals(SheetStop.Full, stop)
        assertEquals(departureScroll, reportedScroll)
        assertEquals(1, restoredCalls)

        // Simulate 2-hop Back where Stop A's PlaceSheet composition was replaced by Stop B and then recreated.
        initialScroll = departureScroll
        showOtherStop = true
        compose.waitForIdle()
        showOtherStop = false
        compose.waitForIdle()

        assertEquals(departureScroll, reportedScroll)
        assertEquals(2, restoredCalls)
        assertEquals(0, initialScroll)
    }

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

    private fun liveDamBoard(
        plannedEpochSec: Long,
        tripId: String = "nl-trip-17",
    ): StopBoard {
        val dep =
            Departure(
                line = "17",
                to = "Centraal Station",
                planned = plannedEpochSec,
                mode = TransitLegMode.Tram,
                tripId = tripId,
            )
        return StopBoard(
            stop = "Amsterdam, Dam",
            departures = listOf(dep),
            timeZoneId = "Europe/Amsterdam",
            api = DeparturesApi.Motis,
            stopId = "dam-1",
            stopPoint = damPoint,
        )
    }

    private fun liveTripRun(
        plannedEpochSec: Long,
        tripId: String = "nl-trip-17",
        withShape: Boolean = true,
    ): TransitTripRun {
        val stops =
            listOf(
                TransitStopPoint(
                    "Osdorp",
                    GeoPoint(52.356, 4.789),
                    time = Instant.fromEpochSeconds(plannedEpochSec - 600),
                    scheduledTime = Instant.fromEpochSeconds(plannedEpochSec - 600),
                ),
                TransitStopPoint(
                    "Amsterdam, Dam",
                    damPoint,
                    time = Instant.fromEpochSeconds(plannedEpochSec),
                    scheduledTime = Instant.fromEpochSeconds(plannedEpochSec),
                    track = "A",
                ),
                TransitStopPoint(
                    "Centraal Station",
                    GeoPoint(52.3791, 4.9003),
                    arrivalTime = Instant.fromEpochSeconds(plannedEpochSec + 420),
                    scheduledArrivalTime = Instant.fromEpochSeconds(plannedEpochSec + 420),
                ),
            )
        val leg =
            TransitLeg(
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
                points = if (withShape) stops.mapNotNull { it.point } else emptyList(),
                intermediateStops = listOf(stops[1]),
                realTime = true,
                cancelled = false,
                tripId = tripId,
            )
        return TransitTripRun(
            tripId = tripId,
            itinerary =
                TransitItinerary(
                    id = tripId,
                    startTime = stops.first().time!!,
                    endTime = stops.last().arrivalTime!!,
                    durationSeconds = 1020L,
                    transfers = 0,
                    legs = listOf(leg),
                ),
            server = "https://api.transitous.org",
        )
    }

    @Composable
    private fun ComposedPlaceAndDepartureRunHost(
        processToken: Int,
        initialPlace: PlaceRef,
        liveBoard: StopBoard,
        tripAnswer: (String) -> TransitTripRunAnswer,
        onUiReady: (MapRouteUiState, PlaceServices) -> Unit,
    ) {
        val scope = rememberCoroutineScope()
        val ui = rememberMapRouteUiState()
        val services =
            remember(processToken) {
                val data = emptyPlaceData()
                val pages = PlacePageController(data, cache = null, scope = scope)
                val layer = MapPlacesLayer(data, scope)
                val directions =
                    DirectionsController(
                        Routing { _, _ ->
                            RouteAnswer.Found(Route(listOf(damPoint, GeoPoint(52.3791, 4.9003)), 180.0, 900.0), "fixture")
                        },
                        scope,
                    )
                val transit =
                    object : TransitRouting {
                        override suspend fun plan(
                            from: GeoPoint,
                            to: GeoPoint,
                            time: TransitTimeChoice,
                            pageCursor: String?,
                        ) = TransitPlanAnswer.Unreachable

                        override suspend fun trip(
                            tripId: String,
                            preferredServer: String?,
                            bypassCache: Boolean,
                        ) = tripAnswer(tripId)
                    }
                val departures =
                    DeparturesController(
                        source = Departures { DeparturesAnswer.Found(liveBoard) },
                        scope = scope,
                        transit = transit,
                        offlineMode = { false },
                    )
                PlaceServices(pages = pages, layer = layer, data = data, directions = directions, departures = departures)
            }
        onUiReady(ui, services)
        if (ui.tappedState.value == null && ui.browsingDepartureStopState.value == null) {
            ui.tappedState.value = initialPlace
        }
        val directions = services.directions
        val directionsState = directions?.directions?.collectAsStateWithLifecycle()?.value
        val startDirections =
            remember(directions) {
                directions?.let { dir ->
                    StartDirections { uri, to, osm, reversed, stops, mode, _, _ ->
                        dir.start(
                            placeUri = uri,
                            place = to,
                            position = GeoPoint(52.370, 4.890),
                            reversed = reversed,
                            placeOsm = osm,
                            stops = stops,
                            mode = mode ?: TravelMode.Car,
                        )
                    }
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
                )
            }
        val shown =
            when {
                ui.browsingDepartureStopState.value != null -> {
                    ShownPlace(
                        ui.browsingDepartureStopState.value!!,
                        SheetStop.Half,
                        onClose = { popDepartureBackStack(ui, services.departures) },
                    )
                }

                ui.tappedState.value != null -> {
                    ShownPlace(
                        ui.tappedState.value!!,
                        SheetStop.Half,
                        onClose = { ui.tappedState.value = null },
                    )
                }

                else -> {
                    null
                }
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
                linkOpening = false,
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
                opening = false,
                offlineMode = false,
                departureRun = departureRunConfig,
                onSheetMoved = {},
            )
        Box(Modifier.fillMaxSize()) {
            slot?.bar?.invoke(Modifier.align(Alignment.TopCenter))
            slot?.sheet(SheetFrame(topSpace = 0.dp, bottomInset = 0.dp, opensAtOnce = true))
        }
    }

    @Test
    fun backFromBrowsedStopRestoresRunAndItsShapeLine() {
        val planned = Clock.System.now().epochSeconds + 600L
        val liveBoard = liveDamBoard(planned)
        val runAnswer = TransitTripRunAnswer.Found(liveTripRun(planned, withShape = true))
        var uiRef: MapRouteUiState? = null
        var servicesRef: PlaceServices? = null

        compose.setContent {
            PubkyMapsTheme {
                ComposedPlaceAndDepartureRunHost(
                    processToken = 1,
                    initialPlace = damPage.place,
                    liveBoard = liveBoard,
                    tripAnswer = { runAnswer },
                    onUiReady = { ui, services ->
                        uiRef = ui
                        servicesRef = services
                    },
                )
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
        compose.onNodeWithContentDescription("Centraal Station", substring = true).performScrollTo().performClick()
        compose.waitUntil(5_000) { servicesRef?.departures?.runState?.value != null }
        compose.waitForIdle()
        compose.onNodeWithText("This stop", substring = true).assertIsDisplayed()

        // Open Stop B ("Centraal Station") out of the run.
        compose
            .onNode(
                SemanticsMatcher("OnClick label 'Open Centraal Station'") {
                    it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open Centraal Station"
                },
            ).performScrollTo()
            .performClick()
        compose.waitForIdle()
        assertNotNull(uiRef?.browsingDepartureStopState?.value)
        assertNull(servicesRef?.departures?.runState?.value)

        // Press SystemBack on Stop B -> sheet closes and popDepartureBackStack restores the run & its line.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.waitUntil(5_000) { uiRef?.browsingDepartureStopState?.value == null }
        compose.waitForIdle()

        val restoredRun = servicesRef?.departures?.runState?.value
        assertNotNull("Run should be restored after Back from browsed stop", restoredRun)
        assertTrue("Line shape points should be restored", restoredRun!!.hasShape && restoredRun.leg.points.size >= 2)
        compose.onNodeWithText("This stop", substring = true).assertIsDisplayed()
    }

    @Test
    fun processDeathInsideDepartureRunRestoresRunAndItsShapeLine() {
        val restoration = StateRestorationTester(compose)
        val planned = Clock.System.now().epochSeconds + 600L
        val liveBoard = liveDamBoard(planned)
        val runAnswer = TransitTripRunAnswer.Found(liveTripRun(planned, withShape = true))
        var processToken by mutableIntStateOf(1)
        var servicesRef: PlaceServices? = null

        restoration.setContent {
            PubkyMapsTheme {
                ComposedPlaceAndDepartureRunHost(
                    processToken = processToken,
                    initialPlace = damPage.place,
                    liveBoard = liveBoard,
                    tripAnswer = { runAnswer },
                    onUiReady = { _, services -> servicesRef = services },
                )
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
        compose.onNodeWithContentDescription("Centraal Station", substring = true).performScrollTo().performClick()
        compose.waitUntil(5_000) { servicesRef?.departures?.runState?.value != null }
        compose.waitForIdle()
        compose.onNodeWithText("This stop", substring = true).assertIsDisplayed()

        // Simulate process death: fresh controllers (runState = null, pageState = null) + saved Compose state.
        processToken = 2
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.waitUntil(5_000) { servicesRef?.departures?.runState?.value != null }
        compose.waitForIdle()

        val restored = servicesRef?.departures?.runState?.value
        assertNotNull("Run must survive process death", restored)
        assertTrue("Line shape must survive process death", restored!!.hasShape && restored.leg.points.size >= 2)
        compose.onNodeWithText("This stop", substring = true).assertIsDisplayed()
    }

    @Test
    fun directionsFromBrowsedStopKeepsBrowsedStopAndOpensRouteSheet() {
        val planned = Clock.System.now().epochSeconds + 600L
        val liveBoard = liveDamBoard(planned)
        val runAnswer = TransitTripRunAnswer.Found(liveTripRun(planned, withShape = true))
        var uiRef: MapRouteUiState? = null
        var servicesRef: PlaceServices? = null

        compose.setContent {
            PubkyMapsTheme {
                ComposedPlaceAndDepartureRunHost(
                    processToken = 1,
                    initialPlace = damPage.place,
                    liveBoard = liveBoard,
                    tripAnswer = { runAnswer },
                    onUiReady = { ui, services ->
                        uiRef = ui
                        servicesRef = services
                    },
                )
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
        compose.onNodeWithContentDescription("Centraal Station", substring = true).performScrollTo().performClick()
        compose.waitUntil(5_000) { servicesRef?.departures?.runState?.value != null }
        compose.waitForIdle()

        compose
            .onNode(
                SemanticsMatcher("OnClick label 'Open Centraal Station'") {
                    it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open Centraal Station"
                },
            ).performScrollTo()
            .performClick()
        compose.waitForIdle()
        val browsedUri = uiRef?.browsingDepartureStopState?.value?.uri
        assertNotNull(browsedUri)

        // Tap Directions on the browsed stop's sheet.
        compose.onNodeWithText("Directions").performClick()
        compose.waitForIdle()

        assertEquals(
            browsedUri,
            servicesRef
                ?.directions
                ?.directions
                ?.value
                ?.placeUri,
        )
        assertEquals(browsedUri, uiRef?.tappedState?.value?.uri)
        assertNull(uiRef?.browsingDepartureStopState?.value)
        compose.onNodeWithContentDescription("Destination: Centraal Station").assertIsDisplayed()
        compose.onNodeWithText("3\u00A0min", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Start", substring = true).assertIsDisplayed()
    }

    @Test
    fun motisTripWithoutGeometryShowsStopsOnlyAndNoLineInComposedPage() {
        val planned = Clock.System.now().epochSeconds + 600L
        val liveBoard = liveDamBoard(planned, tripId = "nl-no-geom")
        val noGeomJson =
            """{
              "startTime": "${Instant.fromEpochSeconds(planned - 600)}",
              "endTime": "${Instant.fromEpochSeconds(planned + 420)}",
              "duration": 1020,
              "transfers": 0,
              "legs": [{
                "mode": "TRAM",
                "routeShortName": "17",
                "headsign": "Centraal Station",
                "from": {"name": "Osdorp", "lat": 52.356, "lon": 4.789, "departure": "${Instant.fromEpochSeconds(planned - 600)}"},
                "to": {"name": "Centraal Station", "lat": 52.3791, "lon": 4.9003, "arrival": "${Instant.fromEpochSeconds(planned + 420)}"},
                "intermediateStops": [
                  {"name": "Amsterdam, Dam", "lat": 52.3731, "lon": 4.8926, "departure": "${Instant.fromEpochSeconds(planned)}"}
                ],
                "duration": 1020
              }]
            }"""
        val parsed = parseMotisTrip(noGeomJson, "nl-no-geom", "https://api.transitous.org")!!
        var servicesRef: PlaceServices? = null

        compose.setContent {
            PubkyMapsTheme {
                ComposedPlaceAndDepartureRunHost(
                    processToken = 1,
                    initialPlace = damPage.place,
                    liveBoard = liveBoard,
                    tripAnswer = { TransitTripRunAnswer.Found(parsed) },
                    onUiReady = { _, services -> servicesRef = services },
                )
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
        compose.onNodeWithContentDescription("Centraal Station", substring = true).performScrollTo().performClick()
        compose.waitUntil(5_000) { servicesRef?.departures?.runState?.value != null }
        compose.waitForIdle()

        val openRun = servicesRef?.departures?.runState?.value!!
        assertTrue(!openRun.hasShape && openRun.leg.points.isEmpty())
        compose.onNodeWithText("Stops only", substring = true).assertIsDisplayed()
    }

    @Test
    fun largeFontDepartureRunHeaderWrapsLongHeadsignAndKeepsBadgeBesideTitleOnPhone() {
        val baseRun = sampleRun()
        val longHeadsign = "Zürich Flughafen, Bahnhof"
        val longRun = baseRun.copy(leg = baseRun.leg.copy(headsign = longHeadsign))
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departureRun =
                    DepartureRunUi(
                        run = longRun,
                        onBack = {},
                        onFocusStop = {},
                        onOpenStopPlace = { _, _ -> },
                        onOpenLink = {},
                    ),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlaceSheet(
                            damPage,
                            context,
                            actions,
                            SheetStop.Full,
                            {},
                            frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp, opensAtOnce = true),
                            modifier = Modifier.align(Alignment.BottomCenter).height(800.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        val badgeBounds = compose.onNodeWithText("17", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val titleBounds = compose.onNodeWithText("Tram 17", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertNoTextEllipsis("Tram 17")
        assertNoTextEllipsis("→ $longHeadsign")
        assertTrue(
            "On 412 dp phone, title (${titleBounds.left}) stays beside badge (${badgeBounds.right})",
            titleBounds.left >= badgeBounds.right,
        )
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi")
    fun narrowLargeFontDepartureRunHeaderStacksBadgeAboveTitleAndHeadsign() {
        val baseRun = sampleRun()
        val longHeadsign = "Amsterdam Centraal"
        val longRun = baseRun.copy(leg = baseRun.leg.copy(headsign = longHeadsign))
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departureRun =
                    DepartureRunUi(
                        run = longRun,
                        onBack = {},
                        onFocusStop = {},
                        onOpenStopPlace = { _, _ -> },
                        onOpenLink = {},
                    ),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlaceSheet(
                            damPage,
                            context,
                            actions,
                            SheetStop.Full,
                            {},
                            frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp, opensAtOnce = true),
                            modifier = Modifier.align(Alignment.BottomCenter).height(640.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        val badgeBounds = compose.onNodeWithText("17", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val titleBounds = compose.onNodeWithText("Tram 17", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val subBounds = compose.onNodeWithText("→ $longHeadsign", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertNoTextEllipsis("Tram 17")
        assertNoTextEllipsis("→ $longHeadsign")
        assertTrue(
            "Narrow 280 dp header should stack title (${titleBounds.top}) below badge (${badgeBounds.bottom})",
            titleBounds.top >= badgeBounds.bottom,
        )
        assertTrue(
            "Headsign (${subBounds.right}) must fit within 280 dp screen",
            subBounds.right <= 280.dp,
        )
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun narrowLargeFontDepartureRunPutsTheTimesAboveTheStopsSoNamesKeepTheirWords() {
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departureRun =
                    DepartureRunUi(run = sampleRun(), onBack = {}, onFocusStop = {}, onOpenStopPlace = { _, _ -> }, onOpenLink = {}),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlaceSheet(
                            damPage,
                            context,
                            actions,
                            SheetStop.Full,
                            {},
                            frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp, opensAtOnce = true),
                            modifier = Modifier.align(Alignment.BottomCenter).height(915.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        // Beside an 81 dp time column it read "Amsterda" / "m, Dam"; above the name the time leaves it the width.
        // The stop's name in the run, inside the button that opens it (not the board's title).
        val name =
            compose
                .onNode(
                    hasText("Amsterdam, Dam") and
                        hasAnyAncestor(
                            SemanticsMatcher("opens Amsterdam, Dam") {
                                it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open Amsterdam, Dam"
                            },
                        ),
                    useUnmergedTree = true,
                ).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        name.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            assertFalse(
                "'Amsterdam, Dam' breaks inside a word after '${layout.layoutInput.text.text.substring(0, end)}'",
                layout.layoutInput.text.text[end - 1]
                    .isLetter() &&
                    layout.layoutInput.text.text[end]
                        .isLetter(),
            )
        }
        val time = compose.onNodeWithText("00:11", substring = true, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("00:11 (${time.bottom}) is above its stop (${name.boundsInRoot.top})", time.bottom <= name.boundsInRoot.top + 0.5f)
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi")
    fun narrowLargeFontDepartureRunKeepsStopCountAndBreaksHostCreditOnlyAfterDot() {
        val baseRun = sampleRun()
        val stops =
            (0 until 18).map { idx ->
                TransitStopPoint(
                    "Stop $idx",
                    GeoPoint(47.37 + idx * 0.001, 8.54),
                    time = Instant.fromEpochSeconds(1_795_608_000L + idx * 60L),
                    scheduledTime = Instant.fromEpochSeconds(1_795_608_000L + idx * 60L),
                )
            }
        val manyStopRun =
            baseRun.copy(
                leg =
                    baseRun.leg.copy(
                        agencyName = "Verkehrsbetriebe Zürich",
                        from = stops.first(),
                        to = stops.last(),
                        intermediateStops = stops.subList(1, stops.lastIndex),
                    ),
                hostBoard =
                    baseRun.hostBoard.copy(
                        credit = ServerDefaults.opendataChTimetable,
                    ),
                tripId = null,
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departureRun =
                    DepartureRunUi(run = manyStopRun, onBack = {}, onFocusStop = {}, onOpenStopPlace = { _, _ -> }, onOpenLink = {}),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlaceSheet(
                            damPage,
                            context,
                            actions,
                            SheetStop.Full,
                            {},
                            frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp, opensAtOnce = true),
                            modifier = Modifier.align(Alignment.BottomCenter).height(640.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        val summaryNode = compose.onNodeWithText("18\u00A0stops", substring = true, useUnmergedTree = true)
        summaryNode.assertExists()
        val summaryLayouts = mutableListOf<TextLayoutResult>()
        summaryNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(summaryLayouts)
        val summaryLayout = summaryLayouts.single()
        val summaryText = summaryLayout.layoutInput.text.text
        for (line in 0 until summaryLayout.lineCount - 1) {
            val end = summaryLayout.getLineEnd(line)
            assertFalse(
                "Summary line breaks before dot or between count and unit: '$summaryText'",
                summaryText.getOrNull(end) == '·' ||
                    (end in 1 until summaryText.length && summaryText[end - 1].isDigit() && summaryText[end].isWhitespace()),
            )
        }

        val creditNode = compose.onNodeWithText("Timetable: opentransportdata.swiss", useUnmergedTree = true)
        creditNode.performScrollTo()
        compose
            .onNode(hasText("Timetable: opentransportdata.swiss") and hasClickAction())
            .assertHeightIsAtLeast(TouchTarget)
        val creditLayouts = mutableListOf<TextLayoutResult>()
        creditNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(creditLayouts)
        val creditLayout = creditLayouts.single()
        assertTrue("Host credit should wrap across lines at 280 dp 200 % font", creditLayout.lineCount >= 2)
        val creditShown = creditLayout.layoutInput.text.text
        for (line in 0 until creditLayout.lineCount - 1) {
            val end = creditLayout.getLineEnd(line)
            if (end <= 0 || end >= creditShown.length) continue
            val before = creditShown[end - 1]
            val after = creditShown[end]
            assertFalse(
                "Host credit broke mid-word across line $line: '${creditShown.substring(0, end)}' / '${creditShown.substring(end)}'",
                before.isLetter() && after.isLetter(),
            )
        }
    }

    @Test
    fun departureRunCreditMeetsMinimumTouchTargetAtNormalFont() {
        var openedUrl: String? = null
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departureRun =
                    DepartureRunUi(
                        run = sampleRun(),
                        onBack = {},
                        onFocusStop = {},
                        onOpenStopPlace = { _, _ -> },
                        onOpenLink = { openedUrl = it },
                    ),
            )
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    PlaceSheet(
                        damPage,
                        context,
                        actions,
                        SheetStop.Full,
                        {},
                        frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp, opensAtOnce = true),
                        modifier = Modifier.align(Alignment.BottomCenter).height(800.dp),
                    )
                }
            }
        }
        compose.waitForIdle()
        val creditNode =
            compose
                .onNode(hasText("Timetable: Transitous sources") and hasClickAction())
                .performScrollTo()
        creditNode.assertHeightIsAtLeast(TouchTarget)
        creditNode.performClick()
        assertEquals(ServerDefaults.transitous.url, openedUrl)
    }

    private fun assertNoTextEllipsis(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        assertTrue("Expected text layout for '$text'", layouts.isNotEmpty())
        val layout = layouts.first()
        val info = "lines=${layout.lineCount} w=${layout.size.width} h=${layout.size.height} overflowH=${layout.didOverflowHeight}"
        assertFalse("Text '$text' overflowed height ($info)", layout.didOverflowHeight)
        assertFalse("Text '$text' was ellipsized ($info)", (0 until layout.lineCount).any(layout::isLineEllipsized))
    }
}
