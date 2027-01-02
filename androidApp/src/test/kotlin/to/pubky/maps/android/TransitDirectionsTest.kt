package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.rememberTransitArrivalNow
import to.pubky.maps.map.rememberTransitLivePoll
import to.pubky.maps.map.transitCredits
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.NoRouteReason
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitOccupancy
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitPlanAnswer
import to.pubky.maps.routing.TransitProgress
import to.pubky.maps.routing.TransitRouting
import to.pubky.maps.routing.TransitRunState
import to.pubky.maps.routing.TransitStepKind
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTimeChoice
import to.pubky.maps.routing.TransitTimeMode
import to.pubky.maps.routing.TransitTripRun
import to.pubky.maps.routing.TransitTripRunAnswer
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.TouchTarget
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.TimeSource

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class TransitDirectionsTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = Instant.parse("2026-12-25T20:00:00Z")
    private val luzern = GeoPoint(47.0502, 8.3093)
    private val zurich = GeoPoint(47.3769, 8.5417)

    private fun samplePlan(): TransitPlan {
        val t1Dep = Instant.parse("2026-12-25T20:09:00Z")
        val t1Arr = Instant.parse("2026-12-25T20:51:00Z")
        val t2Dep = Instant.parse("2026-12-25T20:35:00Z")
        val t2Arr = Instant.parse("2026-12-25T21:25:00Z")
        val walkLeg =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Start", luzern, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Luzern", luzern, timeZoneId = "Europe/Zurich"),
                durationSeconds = 300,
                distanceMeters = 350.0,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val ir70 =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = "1f6fb2",
                routeTextColorHex = "ffffff",
                headsign = "Sargans",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        track = "3",
                        time = Instant.parse("2026-12-25T20:10:00Z"),
                        scheduledTime = t1Dep,
                        delayMinutes = 1,
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        track = "4",
                        time = t1Arr,
                        scheduledTime = t1Arr,
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 2460,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
            )
        val ir75 =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR75",
                routeLongName = null,
                routeColorHex = "1f6fb2",
                routeTextColorHex = "ffffff",
                headsign = "Zürich HB",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        track = "5",
                        time = t2Dep,
                        scheduledTime = t2Dep,
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        track = "7",
                        time = t2Arr,
                        scheduledTime = t2Arr,
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 3000,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
            )
        return TransitPlan(
            itineraries =
                listOf(
                    TransitItinerary(
                        id = "trip-1",
                        startTime = Instant.parse("2026-12-25T20:05:00Z"),
                        endTime = t1Arr,
                        durationSeconds = 2820,
                        transfers = 0,
                        legs = listOf(walkLeg, ir70),
                        occupancy = TransitOccupancy(firstClass = 1, secondClass = 2),
                    ),
                    TransitItinerary(
                        id = "trip-2",
                        startTime = t2Dep,
                        endTime = t2Arr,
                        durationSeconds = 3000,
                        transfers = 1,
                        legs = listOf(ir75),
                    ),
                ),
            previousCursor = "EARLIER|1",
            nextCursor = "LATER|1",
            server = "https://api.transitous.org",
            enrichedBySwiss = true,
        )
    }

    private fun transitUi(
        status: RouteStatus = RouteStatus.TransitFound(samplePlan()),
        offlineMode: Boolean = false,
        onSelect: (Int) -> Unit = {},
        onTime: (TransitTimeChoice) -> Unit = {},
        onEarlier: () -> Unit = {},
        onLater: () -> Unit = {},
        onMode: (TravelMode) -> Unit = {},
        onStart: (() -> Unit)? = null,
        onOpenMapData: (() -> Unit)? = null,
        onReportMapError: (() -> Unit)? = null,
        transitTime: TransitTimeChoice = TransitTimeChoice(),
    ): DirectionsUi =
        DirectionsUi(
            directions =
                Directions(
                    RouteFixtures.place.uri,
                    RouteFixtures.kunsthaus,
                    TravelMode.Transit,
                    RouteFixtures.hb,
                    status,
                    transitTime = transitTime,
                ),
            onMode = onMode,
            onStep = {},
            onClose = {},
            onSwap = {},
            onRetry = {},
            onOpenSettings = {},
            onStart = onStart,
            onOpenMapData = onOpenMapData,
            onReportMapError = onReportMapError,
            onSelectTransitTrip = onSelect,
            onTransitTime = onTime,
            onEarlierTransit = onEarlier,
            onLaterTransit = onLater,
            transitNow = now,
            offlineMode = offlineMode,
        )

    @Test
    fun halfSheetShowsSbbTripCardsEarlierLaterOccupancyAndTimeDialog() {
        var selected = -1
        var earlierClicks = 0
        var laterClicks = 0
        var appliedTime: TransitTimeChoice? = null
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    transitUi(
                        onSelect = { selected = it },
                        onEarlier = { earlierClicks++ },
                        onLater = { laterClicks++ },
                        onTime = { appliedTime = it },
                    ),
                    stop = SheetStop.Half,
                )
            }
        }
        compose.waitForIdle()

        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(hasText("Transit") and tab).assertIsSelected()
        compose.onNodeWithText("Depart now").assertIsDisplayed()
        compose.onNodeWithText("Earlier").assertIsDisplayed().performClick()
        assertEquals(1, earlierClicks)

        compose.onNodeWithText("IR70").assertIsDisplayed()
        compose.onNodeWithText("From Luzern\u00A0· Pl.\u00A03").assertIsDisplayed()
        compose.onNodeWithTag("transit-card-occupancy", useUnmergedTree = true).assertIsDisplayed()
        val cardNode =
            compose
                .onNode(hasContentDescription("Occupancy: 1st class low, 2nd class medium", substring = true))
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(1, cardNode.config[SemanticsProperties.ContentDescription].size)
        compose.onNodeWithText("Walk 5\u00A0min (350\u00A0m)").assertIsDisplayed()

        // Tap second trip card
        compose.onNodeWithText("IR75").performClick()
        assertEquals(1, selected)

        compose.onNodeWithText("Later").performScrollTo().performClick()
        assertEquals(1, laterClicks)
        compose.onNodeWithText("Timetable: Transitous sources").performScrollTo().assertIsDisplayed()

        // Open Depart at / Arrive by dialog and switch to Arrive by
        compose.onNodeWithText("Depart now").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Arrive by").performClick()
        compose.onNodeWithText("Apply").performClick()
        assertEquals(TransitTimeMode.ArriveBy, appliedTime?.mode)
    }

    @Test
    fun lowestSheetShowsPagerAndSwipingChangesSelectedTrip() {
        val selectedIndices = mutableListOf<Int>()
        val plan = samplePlan()
        var status by mutableStateOf<RouteStatus>(RouteStatus.TransitFound(plan))
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    transitUi(
                        status = status,
                        onSelect = { idx ->
                            selectedIndices += idx
                            status = RouteStatus.TransitFound(plan, selectedIndex = idx)
                        },
                    ),
                    stop = SheetStop.Lowest,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Trip 1 of 2").assertIsDisplayed()
        compose.onNodeWithText("From Luzern\u00A0· Pl.\u00A03").assertIsDisplayed().performTouchInput {
            swipeLeft(startX = right * 0.9f, endX = left + 10f)
        }
        compose.waitForIdle()
        assertEquals(listOf(1), selectedIndices)
        compose.onNodeWithContentDescription("Trip 2 of 2").assertIsDisplayed()

        compose.onNodeWithText("From Luzern\u00A0· Pl.\u00A05").assertIsDisplayed().performTouchInput {
            swipeRight(startX = left + 10f, endX = right * 0.9f)
        }
        compose.waitForIdle()
        assertEquals(listOf(1, 0), selectedIndices)
        compose.onNodeWithContentDescription("Trip 1 of 2").assertIsDisplayed()
    }

    @Test
    fun offlineModeAndNoTripsShowPlainMessages() {
        var status by mutableStateOf<RouteStatus>(RouteStatus.Unreachable)
        var offline by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(transitUi(status = status, offlineMode = offline), stop = SheetStop.Lowest)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Transit needs a connection").assertIsDisplayed()
        compose.onNodeWithText("Turn off Offline mode").assertIsDisplayed()
        compose.onNodeWithText("Depart now").assertIsDisplayed()

        offline = false
        compose.waitForIdle()
        compose.onNodeWithText("Can't reach routing").assertIsDisplayed()
        compose.onNodeWithText("Depart now").assertIsDisplayed()

        status = RouteStatus.NoRoute(NoRouteReason.NoTransitTrips)
        compose.waitForIdle()
        compose.onNodeWithText("No transit trips found").assertIsDisplayed()
        compose.onNodeWithText("Depart now").assertIsDisplayed()
    }

    @Test
    fun noTripsAtNightKeepsTimeControlAndNowReloadsTrips() {
        val lateNight = Instant.parse("2026-12-26T02:00:00Z") // 03:00 CET
        var status by mutableStateOf<RouteStatus>(RouteStatus.NoRoute(NoRouteReason.NoTransitTrips))
        var chosenTime by mutableStateOf(TransitTimeChoice(TransitTimeMode.DepartAt, lateNight))
        val expectedNightLabel =
            "Depart ${to.pubky.maps.routing.formatTransitTimeChoiceClock(lateNight, kotlinx.datetime.TimeZone.currentSystemDefault(), now)}"
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    DirectionsUi(
                        directions =
                            Directions(
                                RouteFixtures.place.uri,
                                RouteFixtures.kunsthaus,
                                TravelMode.Transit,
                                RouteFixtures.hb,
                                status,
                                transitTime = chosenTime,
                            ),
                        onMode = {},
                        onStep = {},
                        onClose = {},
                        onSwap = {},
                        onRetry = {},
                        onOpenSettings = {},
                        onTransitTime = { next ->
                            chosenTime = next
                            if (next.at == null) {
                                status = RouteStatus.TransitFound(samplePlan())
                            }
                        },
                        transitNow = now,
                    ),
                    stop = SheetStop.Lowest,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("No transit trips found").assertIsDisplayed()
        compose.onNodeWithText(expectedNightLabel).assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Now").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Depart now").assertIsDisplayed()
        compose.onNodeWithText("IR70").assertIsDisplayed()
    }

    @Test
    fun cardShowsDoorToDoorSpanAndPreservesSixMinuteMotisDelay() {
        val start = Instant.parse("2026-12-25T20:10:00Z") // live walk start = 20:15 - 5 min (planned 20:04 = 21:04 CET)
        val end = Instant.parse("2026-12-25T20:59:00Z") // 21:59 CET
        val walkIn =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Start", luzern, time = start, scheduledTime = start, timeZoneId = "Europe/Zurich"),
                to =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        time = Instant.parse("2026-12-25T20:10:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:10:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 300,
                distanceMeters = 350.0,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val train =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = "1f6fb2",
                routeTextColorHex = "ffffff",
                headsign = "Zürich HB",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        track = "3",
                        time = Instant.parse("2026-12-25T20:15:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:09:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        track = "4",
                        time = Instant.parse("2026-12-25T20:51:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:51:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 2460,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
            )
        val walkOut =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        time = Instant.parse("2026-12-25T20:51:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T20:51:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to = TransitStopPoint("END", zurich, arrivalTime = end, scheduledArrivalTime = end, timeZoneId = "Europe/Zurich"),
                durationSeconds = 480,
                distanceMeters = 540.0,
                points = listOf(zurich, zurich),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val plan =
            TransitPlan(
                itineraries =
                    listOf(
                        TransitItinerary(
                            id = "door-to-door",
                            startTime = start,
                            endTime = end,
                            durationSeconds = 3240, // 54 min
                            transfers = 0,
                            legs = listOf(walkIn, train, walkOut),
                        ),
                    ),
                server = "https://api.transitous.org",
            )
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(transitUi(status = RouteStatus.TransitFound(plan)), stop = SheetStop.Half)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("54\u00A0min\u00A0· Direct").assertIsDisplayed()
        compose.onNodeWithText("21:04\u00A0+6").assertIsDisplayed()
        compose.onNodeWithText("21:59").assertIsDisplayed()
    }

    @Test
    fun tripPageShowsLegsPlatformsDirectionFoldableStopsChangeWalkDisruptionAndActions() {
        val zug = GeoPoint(47.1744, 8.5155)
        val t1Dep = Instant.parse("2026-12-25T20:09:00Z")
        val t1ArrLate = Instant.parse("2026-12-25T20:32:00Z")
        val t2Dep = Instant.parse("2026-12-25T20:30:00Z")
        val t2Arr = Instant.parse("2026-12-25T20:55:00Z")
        val zugMid =
            TransitStopPoint(
                "Baar",
                zug,
                track = "2",
                time = Instant.parse("2026-12-25T20:20:00Z"),
                scheduledTime = Instant.parse("2026-12-25T20:20:00Z"),
                arrivalTime = Instant.parse("2026-12-25T20:19:00Z"),
                scheduledArrivalTime = Instant.parse("2026-12-25T20:19:00Z"),
                timeZoneId = "Europe/Zurich",
            )
        val ir70 =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = "1f6fb2",
                routeTextColorHex = "ffffff",
                headsign = "Sargans",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        track = "5",
                        scheduledTrack = "3",
                        time = Instant.parse("2026-12-25T20:10:00Z"),
                        scheduledTime = t1Dep,
                        delayMinutes = 1,
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Zug",
                        zug,
                        track = "4",
                        time = t1ArrLate,
                        scheduledTime = Instant.parse("2026-12-25T20:25:00Z"),
                        delayMinutes = 7,
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 1320,
                distanceMeters = null,
                points = listOf(luzern, zug),
                intermediateStops = listOf(zugMid),
                realTime = true,
                cancelled = false,
                tripId = "trip-ir70",
                tripShortName = "2640",
            )
        val walkTransfer =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Zug", zug, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Zug Bahnhofplatz", zug, timeZoneId = "Europe/Zurich"),
                durationSeconds = 180,
                distanceMeters = 180.0,
                points = listOf(zug, zug),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val s5 =
            TransitLeg(
                mode = TransitLegMode.Subway,
                routeShortName = "S5",
                routeLongName = null,
                routeColorHex = "2e7d32",
                routeTextColorHex = "ffffff",
                headsign = "Zürich HB",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Zug Bahnhofplatz",
                        zug,
                        track = "1",
                        time = t2Dep,
                        scheduledTime = t2Dep,
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        track = "41",
                        time = t2Arr,
                        scheduledTime = t2Arr,
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 1500,
                distanceMeters = null,
                points = listOf(zug, zurich),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
                tripId = "trip-s5",
            )
        val brokenTrip =
            TransitItinerary(
                id = "broken",
                startTime = t1Dep,
                endTime = t2Arr,
                durationSeconds = 2760,
                transfers = 1,
                legs = listOf(ir70, walkTransfer, s5),
            )
        val viableTrip =
            samplePlan().itineraries[1].copy(
                id = "viable",
                startTime = Instant.parse("2026-12-25T20:35:00Z"),
            )
        val plan = TransitPlan(listOf(brokenTrip, viableTrip), server = "https://api.transitous.org", enrichedBySwiss = true)

        var status by mutableStateOf(RouteStatus.TransitFound(plan, selectedIndex = 0, tripPageOpen = true))
        var closedTrips = 0
        var openedRunTripId: String? = null
        var focusedStopName: String? = null
        var focusedLegBadge: String? = null
        var openedPlaceStop: String? = null
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    DirectionsUi(
                        directions =
                            Directions(
                                RouteFixtures.place.uri,
                                RouteFixtures.kunsthaus,
                                TravelMode.Transit,
                                RouteFixtures.hb,
                                status,
                            ),
                        onMode = {},
                        onStep = {},
                        onClose = {},
                        onSwap = {},
                        onRetry = {},
                        onOpenSettings = {},
                        onSelectTransitTrip = { idx -> status = status.copy(selectedIndex = idx) },
                        onCloseTransitTrip = { closedTrips++ },
                        onOpenTransitLegRun = { leg -> openedRunTripId = leg.tripId },
                        onFocusTransitStop = { stop -> focusedStopName = stop.name },
                        onFocusTransitLeg = { leg -> focusedLegBadge = leg.badgeLabel },
                        onOpenTransitStopPlace = { stop, _ -> openedPlaceStop = stop.name },
                        transitNow = now,
                    ),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()

        // Missed connection banner + changed platform + direction + train name
        compose.onNodeWithText("Missed connection").assertIsDisplayed()
        compose.onNodeWithText("Pl.\u00A05 (was 3)").assertIsDisplayed()
        compose.onNodeWithText("→ Sargans").assertIsDisplayed()

        // Tapping line/train header opens full run
        compose.onNodeWithText("Train 2640").performClick()
        assertEquals("trip-ir70", openedRunTripId)

        // Tapping stop name opens stop place page; tapping time/dot focuses stop on map (no chevrons).
        compose.onNodeWithText("Luzern").performClick()
        assertEquals("Luzern", openedPlaceStop)
        compose.onNodeWithText("21:09").performClick()
        assertEquals("Luzern", focusedStopName)

        // Tapping ride duration focuses leg on map (no operator name on trip page).
        compose.onNodeWithText("22\u00A0min").performClick()
        assertEquals("IR70", focusedLegBadge)

        // Intermediate stops fold open and closed
        compose.onNodeWithText("1 stop").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Baar").assertIsDisplayed()
        compose.onNodeWithText("1 stop").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Baar").assertDoesNotExist()

        // Missed transfer row
        compose
            .onNodeWithText("Missed connection\u00A0· arrives 21:32, next leaves 21:30\u00A0· Walk 3\u00A0min (180\u00A0m)")
            .performScrollTo()
            .assertIsDisplayed()

        // Next option switches to viable trip
        compose.onNodeWithText("Next option\u00A0· 21:35").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, status.selectedIndex)

        // Back button closes trip page
        compose.onNodeWithContentDescription("Back to trips").performClick()
        assertEquals(1, closedTrips)
    }

    @Test
    fun fullRunViewShowsAllStopsAndHighlightsBoardToGetOff() {
        val zug = GeoPoint(47.1744, 8.5155)
        val arth = GeoPoint(47.0493, 8.5495)
        val sargans = GeoPoint(47.0481, 9.4408)
        val riderLeg =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = "1f6fb2",
                routeTextColorHex = "ffffff",
                headsign = "Sargans",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        track = "3",
                        time = Instant.parse("2026-12-25T20:09:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        track = "4",
                        time = Instant.parse("2026-12-25T20:51:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 2520,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
                tripId = "trip-ir70",
            )
        val fullLeg =
            riderLeg.copy(
                intermediateStops =
                    listOf(
                        TransitStopPoint(
                            "Arth-Goldau",
                            arth,
                            track = "5",
                            time = Instant.parse("2026-12-25T20:25:00Z"),
                            timeZoneId = "Europe/Zurich",
                        ),
                        TransitStopPoint(
                            "Zug",
                            zug,
                            track = "4",
                            time = Instant.parse("2026-12-25T20:35:00Z"),
                            timeZoneId = "Europe/Zurich",
                        ),
                        TransitStopPoint(
                            "Zürich HB",
                            zurich,
                            track = "4",
                            time = Instant.parse("2026-12-25T20:51:00Z"),
                            timeZoneId = "Europe/Zurich",
                        ),
                    ),
                to =
                    TransitStopPoint(
                        "Sargans",
                        sargans,
                        track = "2",
                        time = Instant.parse("2026-12-25T21:45:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
            )
        val fullRun =
            TransitTripRun(
                tripId = "trip-ir70",
                itinerary =
                    TransitItinerary(
                        id = "run-ir70",
                        startTime = Instant.parse("2026-12-25T20:09:00Z"),
                        endTime = Instant.parse("2026-12-25T21:45:00Z"),
                        durationSeconds = 5760,
                        transfers = 0,
                        legs = listOf(fullLeg),
                    ),
                server = "https://api.transitous.org",
            )
        val plan = samplePlan()
        var closedRun = 0
        var focusedStop: String? = null
        var openedStop: String? = null
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    DirectionsUi(
                        directions =
                            Directions(
                                RouteFixtures.place.uri,
                                RouteFixtures.kunsthaus,
                                TravelMode.Transit,
                                RouteFixtures.hb,
                                RouteStatus.TransitFound(
                                    plan = plan,
                                    tripPageOpen = true,
                                    tripRun = TransitRunState.Found(riderLeg, "trip-ir70", fullRun),
                                ),
                            ),
                        onMode = {},
                        onStep = {},
                        onClose = {},
                        onSwap = {},
                        onRetry = {},
                        onOpenSettings = {},
                        onCloseTransitRun = { closedRun++ },
                        onFocusTransitStop = { focusedStop = it.name },
                        onOpenTransitStopPlace = { stop, _ -> openedStop = stop.name },
                        transitNow = now,
                    ),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("5\u00A0stops\u00A0· SBB").assertIsDisplayed()
        compose.onNodeWithText("Board\u00A0· Pl.\u00A03").assertIsDisplayed()
        compose.onNodeWithText("Arth-Goldau").assertIsDisplayed()
        compose.onNodeWithText("Get off\u00A0· Pl.\u00A04").assertIsDisplayed()
        compose.onNodeWithText("22:45").performScrollTo().performClick()
        assertEquals("Sargans", focusedStop)
        compose.onNodeWithText("Sargans").performScrollTo().performClick()
        assertEquals("Sargans", openedStop)

        compose.onNodeWithContentDescription("Back to trip").performClick()
        assertEquals(1, closedRun)
    }

    @Test
    fun cancelledTripBannerLoadLaterFailureAndFullRunErrorStates() {
        val base = samplePlan()
        val cancelledLeg =
            base.itineraries[0]
                .transitLegs
                .first()
                .copy(cancelled = true, tripId = "trip-ir70")
        val cancelledTrip = base.itineraries[0].copy(id = "cancelled", legs = listOf(cancelledLeg))
        val onlyCancelledPlan =
            TransitPlan(
                itineraries = listOf(cancelledTrip),
                nextCursor = "LATER|2",
                server = "https://api.transitous.org",
            )
        var status by mutableStateOf(RouteStatus.TransitFound(onlyCancelledPlan, tripPageOpen = true, pagingError = true))
        var offline by mutableStateOf(false)
        var laterClicks = 0
        var tryAgainClicks = 0
        var turnOffOfflineClicks = 0
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    DirectionsUi(
                        directions =
                            Directions(
                                RouteFixtures.place.uri,
                                RouteFixtures.kunsthaus,
                                TravelMode.Transit,
                                RouteFixtures.hb,
                                status,
                            ),
                        onMode = {},
                        onStep = {},
                        onClose = {},
                        onSwap = {},
                        onRetry = {},
                        onOpenSettings = {},
                        onLaterTransit = { laterClicks++ },
                        onOpenTransitLegRun = { tryAgainClicks++ },
                        onTurnOffOfflineMode = { turnOffOfflineClicks++ },
                        offlineMode = offline,
                        transitNow = now,
                    ),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Part of this trip is cancelled.").assertIsDisplayed()
        compose.onNodeWithText("Couldn't load more trips").assertIsDisplayed()
        compose.onNodeWithText("Load later trips").performClick()
        assertEquals(1, laterClicks)

        // Full run: NotFound
        status = status.copy(tripRun = TransitRunState.Failed(cancelledLeg, "trip-ir70", notFound = true))
        compose.waitForIdle()
        compose.onNodeWithText("Full run is not available for this line.").assertIsDisplayed()

        // Full run: Unreachable online -> Try again
        status = status.copy(tripRun = TransitRunState.Failed(cancelledLeg, "trip-ir70", notFound = false))
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't load the full run").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, tryAgainClicks)

        // Full run: Offline mode
        offline = true
        compose.waitForIdle()
        compose.onNodeWithText("Transit needs a connection").assertIsDisplayed()
        compose.onNodeWithText("Turn off Offline mode").performClick()
        assertEquals(1, turnOffOfflineClicks)
    }

    @Test
    fun tripPageStartsFollowingAndFollowOverlayShowsNextStepGetOffNoticeMissedReplanAndEnd() {
        val plan = samplePlan()
        val trip = plan.itineraries.first()
        val ir70 = trip.transitLegs.first()
        var started = 0
        var replans = 0
        var ended = 0
        var progress by mutableStateOf(
            TransitProgress(
                legIndex = 1,
                kind = TransitStepKind.Ride,
                leg = ir70,
                nextTransitLeg = null,
                nextStop = TransitStopPoint("Zug", GeoPoint(47.1744, 8.5155)),
                stopsRemaining = 2,
                metersToTarget = 5_000.0,
                secondsLeft = 2460.0,
                expectedArrival = Instant.parse("2026-12-25T20:51:00Z"),
                expectedDelayMinutes = 1,
                missedOrCancelled = false,
            ),
        )
        var guiding by mutableStateOf(false)

        compose.setContent {
            PubkyMapsTheme {
                val directions =
                    Directions(
                        RouteFixtures.place.uri,
                        RouteFixtures.kunsthaus,
                        TravelMode.Transit,
                        RouteFixtures.hb,
                        RouteStatus.TransitFound(plan, tripPageOpen = true),
                        guiding = guiding,
                        transitProgress = if (guiding) progress else null,
                    )
                val credits =
                    ServerDefaults.lists
                        .mapStyles(darkTheme = false)
                        .first()
                        .attribution
                val guidanceUi =
                    if (guiding) {
                        GuidanceUi(
                            directions = directions,
                            placeName = "Kunsthaus Zürich",
                            arrival = "21:51",
                            following = true,
                            onRecenter = {},
                            onRouteAgain = { replans++ },
                            onEnd = { ended++ },
                            voice = true,
                            now = now,
                        )
                    } else {
                        null
                    }
                if (guiding) {
                    MapScreen(
                        attribution = credits,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenYou = {},
                        mapData =
                            MapDataUi(
                                credits,
                                routing = transitCredits(ServerDefaults.lists, plan.server, plan.enrichedBySwiss),
                            ),
                        guidance = guidanceUi,
                    ) {}
                } else {
                    RouteScreen(
                        DirectionsUi(
                            directions = directions,
                            onMode = {},
                            onStep = {},
                            onClose = {},
                            onSwap = {},
                            onRetry = {},
                            onOpenSettings = {},
                            onStart = {
                                started++
                                guiding = true
                            },
                            transitNow = now,
                        ),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        // Trip page Start button begins live trip following
        compose.onNodeWithText("Start").assertIsDisplayed().performClick()
        assertEquals(1, started)
        compose.waitForIdle()

        // Ride step shows next stop and remaining time with live delay
        compose.onNodeWithText("Next stop: Zug").assertIsDisplayed()
        compose.onNodeWithText("41\u00A0min left").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 21:51 (+1\u00A0min)").assertIsDisplayed()

        // Get off at the next stop notice
        progress =
            progress.copy(
                kind = TransitStepKind.GetOffNextStop,
                nextStop = ir70.to,
                stopsRemaining = 1,
                expectedDelayMinutes = null,
            )
        compose.waitForIdle()
        compose.onNodeWithText("Get off at the next stop").assertIsDisplayed()

        // Missed departure offers one-tap Re-plan
        progress =
            progress.copy(
                kind = TransitStepKind.Disrupted,
                missedOrCancelled = true,
                disruptionReason = "Missed IR70 (21:09)",
            )
        compose.waitForIdle()
        compose.onNodeWithText("Missed departure").assertIsDisplayed()
        compose.onNodeWithText("Re-plan").assertIsDisplayed().performClick()
        assertEquals(1, replans)

        // End returns out of guidance
        compose.onNodeWithText("End").performClick()
        assertEquals(1, ended)
    }

    @Test
    fun walkFirstDelayedTripShowsPlannedStartWithDelayAndMatchesTripHeader() {
        val walkIn =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Start", luzern, timeZoneId = "UTC"),
                to = TransitStopPoint("Luzern", luzern, timeZoneId = "UTC"),
                durationSeconds = 600,
                distanceMeters = 700.0,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val delayedTrain =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = "1f6fb2",
                routeTextColorHex = "ffffff",
                headsign = "Zürich HB",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        time = Instant.parse("2026-12-25T22:10:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T22:00:00Z"),
                        timeZoneId = "UTC",
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        time = Instant.parse("2026-12-25T22:45:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T22:45:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T22:45:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-25T22:45:00Z"),
                        timeZoneId = "UTC",
                    ),
                durationSeconds = 2100,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
            )
        val delayedTrip =
            TransitItinerary(
                id = "motis-delayed",
                startTime = Instant.parse("2026-12-25T22:00:00Z"),
                endTime = Instant.parse("2026-12-25T22:45:00Z"),
                durationSeconds = 2700,
                transfers = 0,
                legs = listOf(walkIn, delayedTrain),
            )
        val opendataTrip =
            delayedTrip.copy(
                id = "opendata-only",
                startTime = Instant.parse("2026-12-25T21:50:00Z"),
                legs =
                    listOf(
                        walkIn,
                        delayedTrain.copy(
                            from =
                                delayedTrain.from.copy(
                                    time = Instant.parse("2026-12-25T22:00:00Z"),
                                    scheduledTime = Instant.parse("2026-12-25T22:00:00Z"),
                                    delayMinutes = 5,
                                ),
                        ),
                    ),
            )
        val earlyTrip =
            delayedTrip.copy(
                id = "early",
                startTime = Instant.parse("2026-12-25T21:45:00Z"),
                legs =
                    listOf(
                        walkIn,
                        delayedTrain.copy(
                            from =
                                delayedTrain.from.copy(
                                    time = Instant.parse("2026-12-25T21:55:00Z"),
                                    scheduledTime = Instant.parse("2026-12-25T22:00:00Z"),
                                ),
                        ),
                    ),
            )

        var status by mutableStateOf(
            RouteStatus.TransitFound(TransitPlan(listOf(delayedTrip), server = "https://api.transitous.org")),
        )
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(transitUi(status = status), stop = SheetStop.Half)
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("21:50\u00A0+10").assertIsDisplayed()
        compose.onNodeWithText("22:00\u00A0+10").assertDoesNotExist()
        compose.onNode(hasContentDescription("Depart 21:50, +10 minutes", substring = true)).assertIsDisplayed()

        // Trip page header displays the exact same planned start time as the card (with Today since >1h ahead)
        status = status.copy(tripPageOpen = true)
        compose.waitForIdle()
        compose.onNodeWithText("Today 21:50 → 22:45").assertIsDisplayed()

        // Opendata-only delay keeps start unchanged (21:50 +5)
        status = RouteStatus.TransitFound(TransitPlan(listOf(opendataTrip), server = "https://api.transitous.org"))
        compose.waitForIdle()
        compose.onNodeWithText("21:50\u00A0+5").assertIsDisplayed()

        // Early train (live before planned) keeps live walk start 21:45 with no +N
        status = RouteStatus.TransitFound(TransitPlan(listOf(earlyTrip), server = "https://api.transitous.org"))
        compose.waitForIdle()
        compose.onNodeWithText("21:45").assertIsDisplayed()
    }

    @Test
    fun livePollingAndTicksStopWhenLifecycleStoppedAndResumeOnReturn() {
        val lifecycle = TransitTestLifecycleOwner(Lifecycle.State.STARTED)
        var virtualMs = 0L
        val testTimeSource =
            object : TimeSource.WithComparableMarks {
                override fun markNow(): kotlin.time.ComparableTimeMark =
                    object : kotlin.time.ComparableTimeMark {
                        private val createdAt = virtualMs

                        override fun elapsedNow(): kotlin.time.Duration = (virtualMs - createdAt).milliseconds

                        override fun plus(duration: kotlin.time.Duration): kotlin.time.ComparableTimeMark = this

                        override fun minus(other: kotlin.time.ComparableTimeMark): kotlin.time.Duration = kotlin.time.Duration.ZERO

                        override fun compareTo(other: kotlin.time.ComparableTimeMark): Int = 0

                        override fun equals(other: Any?): Boolean = false

                        override fun hashCode(): Int = createdAt.hashCode()
                    }
            }
        var clockNow = Instant.parse("2026-12-25T20:00:00Z")
        val testClock =
            object : Clock {
                override fun now(): Instant = clockNow
            }
        var tripCalls = 0
        var planCalls = 0
        val leg =
            samplePlan()
                .itineraries
                .first()
                .transitLegs
                .first()
                .copy(tripId = "trip-ir70")
        val trip =
            samplePlan().itineraries.first().copy(legs = listOf(leg))
        val transit =
            object : TransitRouting {
                override suspend fun plan(
                    from: GeoPoint,
                    to: GeoPoint,
                    time: TransitTimeChoice,
                    pageCursor: String?,
                ): TransitPlanAnswer {
                    planCalls++
                    return TransitPlanAnswer.Found(TransitPlan(listOf(trip), server = "https://api.transitous.org"))
                }

                override suspend fun trip(
                    tripId: String,
                    preferredServer: String?,
                ): TransitTripRunAnswer {
                    tripCalls++
                    return TransitTripRunAnswer.NotFound
                }
            }
        val controller =
            DirectionsController(
                Routing { _, _ -> RouteAnswer.Unreachable },
                CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate),
                timeSource = testTimeSource,
                clock = testClock,
                transit = transit,
            )
        controller.start("osm:node/1", zurich, luzern)
        controller.selectMode(TravelMode.Transit)
        compose.waitForIdle()
        controller.openTransitTrip(0)
        controller.startGuidance(luzern)
        assertEquals(1, planCalls)
        assertEquals(0, tripCalls)

        var shownNow by mutableStateOf(clockNow)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycle) {
                rememberTransitLivePoll(controller, active = true)
                shownNow = rememberTransitArrivalNow(controller, guiding = true, clock = testClock)
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        // Move lifecycle to CREATED (stopped) and advance 70 s -> zero /trip requests and zero ticks
        compose.runOnUiThread { lifecycle.state = Lifecycle.State.CREATED }
        compose.mainClock.advanceTimeByFrame()
        virtualMs = 70_000L
        clockNow = Instant.parse("2026-12-25T20:01:10Z")
        compose.mainClock.advanceTimeBy(70_000L)
        compose.waitForIdle()
        assertEquals(0, tripCalls)
        assertEquals(Instant.parse("2026-12-25T20:00:00Z"), shownNow)

        // Return to STARTED -> ticks at once AND refreshes at once (> 60 s since last answer)
        compose.runOnUiThread { lifecycle.state = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertTrue(tripCalls >= 1)
        assertEquals(Instant.parse("2026-12-25T20:01:10Z"), shownNow)
    }

    @Test
    fun largeFontTripCardKeepsDepartureAndArrivalPairedAboveSummary() {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    RouteScreen(transitUi(), stop = SheetStop.Half)
                }
            }
        }
        compose.waitForIdle()

        val depBounds = compose.onNodeWithText("21:04\u00A0+1", useUnmergedTree = true).getBoundsInRoot()
        val arrBounds = compose.onNodeWithText("21:51", useUnmergedTree = true).getBoundsInRoot()
        val summaryBounds = compose.onNodeWithText("47\u00A0min\u00A0· Direct", useUnmergedTree = true).getBoundsInRoot()

        assertTrue(
            "Arrival (${arrBounds.left}, ${arrBounds.top}) should stay to the right of departure (${depBounds.right}, ${depBounds.top})",
            arrBounds.left >= depBounds.right,
        )
        assertTrue(
            "Arrival (${arrBounds.top}..${arrBounds.bottom}) should stay on the departure row (${depBounds.top}..${depBounds.bottom})",
            arrBounds.top < depBounds.bottom && depBounds.top < arrBounds.bottom,
        )
        assertTrue(
            "Summary (${summaryBounds.top}) should sit below departure (${depBounds.bottom})",
            summaryBounds.top >= depBounds.bottom,
        )
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun tripPageHeaderKeepsBackAndMoreOnTopRowAndStartBesideTimesOnTablet() {
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    transitUi(
                        status = RouteStatus.TransitFound(samplePlan(), tripPageOpen = true),
                        onStart = {},
                        onOpenMapData = {},
                    ),
                )
            }
        }
        compose.waitForIdle()

        val backBounds = compose.onNodeWithContentDescription("Back to trips").getBoundsInRoot()
        val titleBounds = compose.onNodeWithText("21:04 → 21:51").getBoundsInRoot()
        val summaryBounds = compose.onNodeWithText("47\u00A0min\u00A0· Direct").getBoundsInRoot()
        val startBounds = compose.onNodeWithText("Start").getBoundsInRoot()
        val moreBounds = compose.onNodeWithContentDescription("More").getBoundsInRoot()

        assertTrue(
            "Start (${startBounds.top}) should sit beside title above summary (${summaryBounds.top})",
            startBounds.top < summaryBounds.top,
        )
        assertTrue(
            "More (${moreBounds.top}) should stay on the top row above summary (${summaryBounds.top})",
            moreBounds.top < summaryBounds.top,
        )
        assertTrue("Back (${backBounds.top}) should stay aligned with title (${titleBounds.bottom})", backBounds.top < titleBounds.bottom)
        assertTrue("More (${moreBounds.left}) should follow Start (${startBounds.right})", moreBounds.left >= startBounds.right)
    }

    @Test
    fun tripPageHeaderKeepsBackAndMoreOnTopRowWhenStartWrapsAtLargeFont() {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(
                            status = RouteStatus.TransitFound(samplePlan(), tripPageOpen = true),
                            onStart = {},
                            onOpenMapData = {},
                        ),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        val backBounds = compose.onNodeWithContentDescription("Back to trips").getBoundsInRoot()
        val titleBounds = compose.onNodeWithText("21:04 → 21:51").getBoundsInRoot()
        val summaryBounds = compose.onNodeWithText("47\u00A0min\u00A0· Direct").getBoundsInRoot()
        val startBounds = compose.onNodeWithText("Start").getBoundsInRoot()
        val moreBounds = compose.onNodeWithContentDescription("More").getBoundsInRoot()

        assertTrue(
            "Back (${backBounds.bottom}) should stay aligned on the top row above summary (${summaryBounds.top})",
            backBounds.top < titleBounds.bottom && backBounds.bottom <= summaryBounds.bottom,
        )
        assertTrue(
            "More (${moreBounds.top}) should stay on the top row above summary (${summaryBounds.top})",
            moreBounds.top < summaryBounds.top,
        )
        assertTrue(
            "Start (${startBounds.top}) should sit cleanly below summary (${summaryBounds.bottom})",
            startBounds.top >= summaryBounds.bottom,
        )
    }

    private fun assertNoTextEllipsis(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        assertTrue("Expected text layout for '$text'", layouts.isNotEmpty())
        val layout = layouts.first()
        val info =
            "lines=${layout.lineCount} w=${layout.size.width} h=${layout.size.height} " +
                "overflowH=${layout.didOverflowHeight}"
        assertFalse("Text '$text' overflowed height ($info)", layout.didOverflowHeight)
        assertFalse(
            "Text '$text' was ellipsized ($info)",
            (0 until layout.lineCount).any(layout::isLineEllipsized),
        )
    }

    private fun assertPillTouchTarget(label: String) {
        val minTouchPx = with(compose.density) { TouchTarget.toPx() } - 1f
        val node = compose.onNode(hasText(label) and hasClickAction()).fetchSemanticsNode()
        assertTrue(
            "Touch target height ${node.touchBoundsInRoot.height} < $minTouchPx for '$label'",
            node.touchBoundsInRoot.height >= minTouchPx,
        )
    }

    @Test
    fun largeFontLongTransitTimeLabelStaysUncutInList() {
        val tomorrowAfternoon = Instant.parse("2026-12-26T13:30:00Z")
        val longChoice = TransitTimeChoice(TransitTimeMode.DepartAt, tomorrowAfternoon)
        val expectedLabel =
            "Depart ${
                to.pubky.maps.routing.formatTransitTimeChoiceClock(
                    tomorrowAfternoon,
                    kotlinx.datetime.TimeZone.of("Europe/Zurich"),
                    now,
                )
            }"
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(
                            transitTime = longChoice,
                            onOpenMapData = {},
                        ),
                        stop = SheetStop.Half,
                    )
                }
            }
        }
        compose.waitForIdle()

        val listPill = compose.onNodeWithText(expectedLabel).assertIsDisplayed().getBoundsInRoot()
        assertNoTextEllipsis(expectedLabel)
        assertPillTouchTarget(expectedLabel)
        val listMore = compose.onNodeWithContentDescription("More").assertIsDisplayed().getBoundsInRoot()
        assertTrue("Half-sheet time pill (${listPill.right}) must not overlap More (${listMore.left})", listPill.right <= listMore.left)
        assertTrue("Half-sheet More (${listMore.right}) must stay inside 412 dp phone", listMore.right <= 412.dp)
        compose.onNodeWithText("2 trips").assertIsDisplayed()
    }

    @Test
    fun largeFontLongTransitTimeLabelStaysUncutInPagerAndTransitionsToHalf() {
        val tomorrowAfternoon = Instant.parse("2026-12-26T13:30:00Z")
        val longChoice = TransitTimeChoice(TransitTimeMode.DepartAt, tomorrowAfternoon)
        val expectedLabel =
            "Depart ${
                to.pubky.maps.routing.formatTransitTimeChoiceClock(
                    tomorrowAfternoon,
                    kotlinx.datetime.TimeZone.of("Europe/Zurich"),
                    now,
                )
            }"
        var stop by mutableStateOf(SheetStop.Lowest)
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(
                            transitTime = longChoice,
                            onOpenMapData = {},
                        ),
                        stop = stop,
                        onStopChange = { stop = it },
                    )
                }
            }
        }
        compose.waitForIdle()

        val pagerPill = compose.onNodeWithText(expectedLabel).assertIsDisplayed().getBoundsInRoot()
        assertNoTextEllipsis(expectedLabel)
        assertPillTouchTarget(expectedLabel)
        val pagerMore = compose.onNodeWithContentDescription("More").assertIsDisplayed().getBoundsInRoot()
        assertTrue("Pager time pill (${pagerPill.right}) must not overlap More (${pagerMore.left})", pagerPill.right <= pagerMore.left)
        assertTrue("Pager More (${pagerMore.right}) must stay inside 412 dp phone", pagerMore.right <= 412.dp)
        compose.onNodeWithContentDescription("Trip 1 of 2").assertIsDisplayed()

        // Switching from merged Lowest to Full/Half leaves the pager for the trip list cleanly
        compose.runOnUiThread { stop = SheetStop.Full }
        compose.waitForIdle()
        compose.onNodeWithText("2 trips").assertIsDisplayed()
        compose.onNodeWithText("Earlier").assertIsDisplayed()
    }

    @Test
    fun tripPageHeaderHandlesNoStartOrMoreAndMirrorsInRtl() {
        var rtl by mutableStateOf(false)
        compose.setContent {
            val dir = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides dir) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(
                            status = RouteStatus.TransitFound(samplePlan(), tripPageOpen = true),
                            onStart = null,
                            onOpenMapData = null,
                            onReportMapError = null,
                        ),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Start").assertDoesNotExist()
        compose.onNodeWithContentDescription("More").assertDoesNotExist()
        val ltrBack = compose.onNodeWithContentDescription("Back to trips").assertIsDisplayed().getBoundsInRoot()
        val ltrTitle = compose.onNodeWithText("21:04 → 21:51").assertIsDisplayed().getBoundsInRoot()
        compose.onNodeWithText("47\u00A0min\u00A0· Direct").assertIsDisplayed()
        assertTrue("LTR Back (${ltrBack.right}) precedes title (${ltrTitle.left})", ltrBack.right <= ltrTitle.left)

        rtl = true
        compose.waitForIdle()
        val rtlBack = compose.onNodeWithContentDescription("Back to trips").assertIsDisplayed().getBoundsInRoot()
        val rtlTitle = compose.onNodeWithText("21:04 → 21:51").assertIsDisplayed().getBoundsInRoot()
        assertTrue("RTL Back (${rtlBack.left}) sits to the right of title (${rtlTitle.right})", rtlBack.left >= rtlTitle.right)
    }

    @Test
    fun tripTimelineTracksStayUnbrokenAcrossWalkStopsLegsAndTransfers() {
        val walkIn =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Start", luzern, time = Instant.parse("2026-12-25T20:04:00Z"), timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Luzern", luzern, time = Instant.parse("2026-12-25T20:09:00Z"), timeZoneId = "Europe/Zurich"),
                durationSeconds = 300,
                distanceMeters = 350.0,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val bus =
            TransitLeg(
                mode = TransitLegMode.Bus,
                routeShortName = "1",
                routeLongName = null,
                routeColorHex = "6a1b9a",
                routeTextColorHex = "ffffff",
                headsign = "Luzern",
                agencyName = "vbl",
                from =
                    TransitStopPoint(
                        "Kriens",
                        luzern,
                        track = "C",
                        time = Instant.parse("2026-12-25T20:10:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        time = Instant.parse("2026-12-25T20:20:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T20:20:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 600,
                distanceMeters = null,
                points = listOf(luzern, luzern),
                intermediateStops = listOf(TransitStopPoint("Kriens, Busschleife", luzern, timeZoneId = "Europe/Zurich")),
                realTime = false,
                cancelled = false,
                tripId = "trip-bus1",
            )
        val train =
            samplePlan()
                .itineraries[0]
                .transitLegs
                .first()
                .copy(
                    from =
                        TransitStopPoint(
                            "Luzern",
                            luzern,
                            track = "3",
                            time = Instant.parse("2026-12-25T20:25:00Z"),
                            timeZoneId = "Europe/Zurich",
                        ),
                )
        val itinerary =
            TransitItinerary(
                id = "unbroken",
                startTime = Instant.parse("2026-12-25T20:04:00Z"),
                endTime = Instant.parse("2026-12-25T20:51:00Z"),
                durationSeconds = 2820,
                transfers = 1,
                legs = listOf(walkIn, bus, train),
            )
        val plan = TransitPlan(listOf(itinerary), server = "https://api.transitous.org")

        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    transitUi(status = RouteStatus.TransitFound(plan, tripPageOpen = true)),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("1 stop").performClick()
        compose.waitForIdle()

        val tags =
            listOf(
                "transit-track-0-walk",
                "transit-track-1-from",
                "transit-track-1-ride",
                "transit-track-1-mid-0",
                "transit-track-1-to",
                "transit-track-2-transfer",
                "transit-track-2-from",
                "transit-track-2-ride",
                "transit-track-2-to",
            )
        val bounds = tags.map { tag -> compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot() }
        for (idx in 0 until bounds.lastIndex) {
            val prev = bounds[idx]
            val next = bounds[idx + 1]
            val gap = kotlin.math.abs((next.top - prev.bottom).value)
            assertTrue(
                "Expected unbroken timeline between ${tags[idx]} (${prev.bottom}) and ${tags[idx + 1]} (${next.top}), gap=$gap",
                gap <= 1f,
            )
        }
    }

    @Test
    fun tightChangeShowsInListAndTripPageWithOneTapSaferOptionAndOccupancyIcon() {
        val bus =
            TransitLeg(
                mode = TransitLegMode.Bus,
                routeShortName = "1",
                routeLongName = null,
                routeColorHex = "6a1b9a",
                routeTextColorHex = "ffffff",
                headsign = "Luzern",
                agencyName = "Verkehrsbetriebe Luzern",
                from =
                    TransitStopPoint(
                        "Kriens",
                        luzern,
                        track = "C",
                        time = Instant.parse("2026-12-25T15:50:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        time = Instant.parse("2026-12-25T16:02:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T16:02:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 720,
                distanceMeters = null,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val walk4 =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Luzern", luzern, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Luzern Bahnhof", luzern, timeZoneId = "Europe/Zurich"),
                durationSeconds = 240,
                distanceMeters = 330.0,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val train06 =
            TransitLeg(
                mode = TransitLegMode.Rail,
                routeShortName = "S3",
                routeLongName = null,
                routeColorHex = "1565c0",
                routeTextColorHex = "ffffff",
                headsign = "Brunnen",
                agencyName = "Schweizerische Bundesbahnen SBB",
                from =
                    TransitStopPoint(
                        "Luzern Bahnhof",
                        luzern,
                        track = "11",
                        time = Instant.parse("2026-12-25T16:06:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Merlischachen",
                        zurich,
                        time = Instant.parse("2026-12-25T16:20:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T16:20:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 840,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
                tripId = "trip-s3",
                occupancy = TransitOccupancy(firstClass = 1, secondClass = 2),
            )
        val tightTrip =
            TransitItinerary(
                id = "tight",
                startTime = Instant.parse("2026-12-25T15:50:00Z"),
                endTime = Instant.parse("2026-12-25T16:20:00Z"),
                durationSeconds = 1800,
                transfers = 1,
                legs = listOf(bus, walk4, train06),
                occupancy = TransitOccupancy(firstClass = 1, secondClass = 2),
            )
        val saferTrip =
            tightTrip.copy(
                id = "safe",
                startTime = Instant.parse("2026-12-25T16:10:00Z"),
                endTime = Instant.parse("2026-12-25T16:40:00Z"),
                legs =
                    listOf(
                        bus.copy(
                            from = bus.from.copy(time = Instant.parse("2026-12-25T16:10:00Z")),
                            to = bus.to.copy(arrivalTime = Instant.parse("2026-12-25T16:20:00Z")),
                        ),
                        walk4,
                        train06.copy(
                            from = train06.from.copy(time = Instant.parse("2026-12-25T16:26:00Z")),
                            occupancy = TransitOccupancy(firstClass = 1, secondClass = 1),
                        ),
                    ),
                occupancy = TransitOccupancy(firstClass = 1, secondClass = 1),
            )
        val plan = TransitPlan(listOf(tightTrip, saferTrip), server = "https://api.transitous.org")
        val dayNow = Instant.parse("2026-12-25T13:00:00Z") // 14:00 CET -> 16:50 is later today
        var status by mutableStateOf(RouteStatus.TransitFound(plan, selectedIndex = 0, tripPageOpen = false))

        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    DirectionsUi(
                        directions =
                            Directions(
                                RouteFixtures.place.uri,
                                RouteFixtures.kunsthaus,
                                TravelMode.Transit,
                                RouteFixtures.hb,
                                status,
                            ),
                        onMode = {},
                        onStep = {},
                        onClose = {},
                        onSwap = {},
                        onRetry = {},
                        onOpenSettings = {},
                        onSelectTransitTrip = { idx -> status = status.copy(selectedIndex = idx) },
                        onOpenTransitTrip = { idx -> status = status.copy(selectedIndex = idx, tripPageOpen = true) },
                        transitNow = dayNow,
                    ),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()

        // Trip list shows "Tight change", Stop C for bus, and Today label
        compose.onNodeWithText("Tight change").assertIsDisplayed()
        compose.onNodeWithText("Tight: 4\u00A0min for 330\u00A0m").assertDoesNotExist()
        compose.onAllNodesWithText("From Kriens\u00A0· Stop\u00A0C")[0].assertIsDisplayed()

        // Open trip page: no top banner, one tight-change row with plain Next safer trip button
        compose.onNodeWithText("Tight change").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Today 16:50 → 17:20").assertIsDisplayed()
        compose.onNodeWithText("Tight connection").assertDoesNotExist()
        compose.onNodeWithText("Less than 2 min to spare at the change.").assertDoesNotExist()
        compose.onNodeWithText("Tight: 4\u00A0min for 330\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("Stop\u00A0C").assertIsDisplayed()
        compose.onNodeWithText("Pl.\u00A011").assertIsDisplayed()
        compose.onNodeWithText("Verkehrsbetriebe Luzern").assertDoesNotExist()
        compose.onNodeWithText("Schweizerische Bundesbahnen SBB").assertDoesNotExist()
        compose.onNodeWithContentDescription("Occupancy: 1st class low, 2nd class medium").assertIsDisplayed()

        // One tap switches to safer trip, where low/low occupancy hides the people icon
        compose.onNodeWithText("Next safer trip\u00A0· 17:10").performClick()
        compose.waitForIdle()
        assertEquals(1, status.selectedIndex)
        compose.onNodeWithContentDescription("Occupancy: 1st class low, 2nd class low").assertDoesNotExist()
    }

    @Test
    fun stayOnBoardInterlinedLegShowsCalmRowAndTightWithoutLaterSaferHidesLoadLater() {
        val bus1 =
            TransitLeg(
                mode = TransitLegMode.Bus,
                routeShortName = "1",
                routeLongName = null,
                routeColorHex = "6a1b9a",
                routeTextColorHex = "ffffff",
                headsign = "Luzern",
                agencyName = "vbl",
                from =
                    TransitStopPoint(
                        "Kriens",
                        luzern,
                        track = "C",
                        time = Instant.parse("2026-12-25T15:50:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        time = Instant.parse("2026-12-25T16:02:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T16:02:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 720,
                distanceMeters = null,
                points = listOf(luzern, luzern),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val bus2Interlined =
            bus1.copy(
                routeShortName = "7",
                from =
                    TransitStopPoint(
                        "Luzern",
                        luzern,
                        time = Instant.parse("2026-12-25T16:02:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Biregghof",
                        zurich,
                        time = Instant.parse("2026-12-25T16:12:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T16:12:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                interlineWithPreviousLeg = true,
            )
        val walk326 =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Biregghof", zurich, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Bahnhof", zurich, timeZoneId = "Europe/Zurich"),
                durationSeconds = 240,
                distanceMeters = 326.0,
                points = listOf(zurich, zurich),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val train =
            bus1.copy(
                mode = TransitLegMode.Rail,
                routeShortName = "S3",
                from =
                    TransitStopPoint(
                        "Bahnhof",
                        zurich,
                        track = "11",
                        time = Instant.parse("2026-12-25T16:16:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Merlischachen",
                        zurich,
                        time = Instant.parse("2026-12-25T16:30:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T16:30:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
            )
        val earlierTrain =
            train.copy(
                from = train.from.copy(time = Instant.parse("2026-12-25T15:20:00Z")),
                to = train.to.copy(arrivalTime = Instant.parse("2026-12-25T16:00:00Z")),
            )
        val earlierSafe =
            TransitItinerary(
                id = "earlier-safe",
                startTime = Instant.parse("2026-12-25T15:20:00Z"),
                endTime = Instant.parse("2026-12-25T16:00:00Z"),
                durationSeconds = 2400,
                transfers = 0,
                legs = listOf(earlierTrain),
            )
        val trip =
            TransitItinerary(
                id = "interline-tight",
                startTime = Instant.parse("2026-12-25T15:50:00Z"),
                endTime = Instant.parse("2026-12-25T16:30:00Z"),
                durationSeconds = 2400,
                transfers = 1,
                legs = listOf(bus1, bus2Interlined, walk326, train),
            )
        val plan =
            TransitPlan(
                itineraries = listOf(earlierSafe, trip),
                nextCursor = "LATER|1",
                server = "https://api.transitous.org",
            )
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    transitUi(status = RouteStatus.TransitFound(plan, selectedIndex = 1, tripPageOpen = true)),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Stay on board").assertIsDisplayed()
        compose.onNodeWithText("Tight: 4\u00A0min for 330\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("Next safer trip", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Load later trips").assertDoesNotExist()
    }

    @Test
    fun tripPageTalkBackOrderPlacesTimeFocusBeforeStopOpen() {
        val base = samplePlan()
        val withTripId =
            base.copy(
                itineraries =
                    base.itineraries.mapIndexed { idx, trip ->
                        if (idx == 0) {
                            trip.copy(
                                legs =
                                    trip.legs.map { leg ->
                                        if (leg.isTransit) leg.copy(tripId = "trip-${leg.badgeLabel}") else leg
                                    },
                            )
                        } else {
                            trip
                        }
                    },
            )
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    transitUi(status = RouteStatus.TransitFound(withTripId, tripPageOpen = true)),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()

        val timeBounds = compose.onNodeWithText("21:09", useUnmergedTree = true).getBoundsInRoot()
        val stopBounds = compose.onNodeWithText("Luzern", useUnmergedTree = true).getBoundsInRoot()
        assertTrue("Time (${timeBounds.right}) precedes stop name (${stopBounds.left}) in LTR", timeBounds.right <= stopBounds.left)
        compose
            .onNode(
                SemanticsMatcher("Click label Open Luzern") { node ->
                    node.config
                        .getOrNull(SemanticsActions.OnClick)
                        ?.label == "Open Luzern"
                },
            ).assertExists()
        compose
            .onNode(
                SemanticsMatcher("Click label Show Luzern on map") { node ->
                    node.config
                        .getOrNull(SemanticsActions.OnClick)
                        ?.label == "Show Luzern on map"
                },
            ).assertExists()
        compose
            .onNode(
                SemanticsMatcher("Click label Show full run of IR70") { node ->
                    node.config
                        .getOrNull(SemanticsActions.OnClick)
                        ?.label == "Show full run of IR70"
                },
            ).assertExists()
    }

    @Test
    fun largeFontTripPageDoesNotClipStopsToggleWhenLineHeaderWraps() {
        val base = samplePlan()
        val trip = base.itineraries.first()
        val legWithStop =
            trip.transitLegs.first().copy(
                routeLongName = "InterRegio 70 Luzern - Zürich HB",
                intermediateStops = listOf(TransitStopPoint("Zug", luzern, timeZoneId = "Europe/Zurich")),
            )
        val plan =
            TransitPlan(
                itineraries = listOf(trip.copy(legs = listOf(legWithStop))),
                server = "https://api.transitous.org",
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(status = RouteStatus.TransitFound(plan, tripPageOpen = true)),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        assertNoTextEllipsis("1 stop")
        val toggleBounds = compose.onNodeWithText("1 stop").assertIsDisplayed().getBoundsInRoot()
        val trackBounds = compose.onNodeWithTag("transit-track-0-ride", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(
            "Ride track (${trackBounds.bottom}) must cover unclipped stops toggle (${toggleBounds.bottom})",
            trackBounds.bottom >= toggleBounds.bottom,
        )
    }

    @Test
    fun tripListShowsOccupancyIconOnlyWhenMediumOrHighAndHidesText() {
        val base = samplePlan()
        val lowOnly =
            base.itineraries[1].copy(
                id = "t2-low",
                occupancy = TransitOccupancy(firstClass = 1, secondClass = 1),
            )
        val plan = base.copy(itineraries = listOf(base.itineraries[0], lowOnly))
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(transitUi(status = RouteStatus.TransitFound(plan)), stop = SheetStop.Half)
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("1st Low · 2nd Med").assertDoesNotExist()
        compose.onNodeWithText("1st Low · 2nd Low").assertDoesNotExist()
        compose.onNodeWithTag("transit-card-occupancy", useUnmergedTree = true).assertIsDisplayed()
        val medCard =
            compose
                .onNode(hasContentDescription("Occupancy: 1st class low, 2nd class medium", substring = true))
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(1, medCard.config[SemanticsProperties.ContentDescription].size)
        compose
            .onNode(hasContentDescription("Occupancy: 1st class low, 2nd class low", substring = true))
            .assertDoesNotExist()
    }

    @Test
    fun transitPreviewPagerReadsOccupancyOnceAndShowsIcon() {
        val base = samplePlan()
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(transitUi(status = RouteStatus.TransitFound(base)), stop = SheetStop.Lowest)
            }
        }
        compose.waitForIdle()

        compose.onAllNodesWithTag("transit-card-occupancy", useUnmergedTree = true)[0].assertIsDisplayed()
        val pagerNodes =
            compose
                .onAllNodes(hasContentDescription("Occupancy: 1st class low, 2nd class medium", substring = true))
                .fetchSemanticsNodes()
        assertTrue(pagerNodes.isNotEmpty())
        pagerNodes.forEach { node ->
            assertEquals(1, node.config[SemanticsProperties.ContentDescription].size)
        }
    }

    @Test
    fun tripPageWalkAndTransferTextAlignToStartInRtl() {
        val base = samplePlan()
        val t1 = base.itineraries.first()
        val walk2 =
            t1.legs
                .first()
                .copy(
                    from = TransitStopPoint("Zürich HB", zurich, timeZoneId = "Europe/Zurich"),
                    to = TransitStopPoint("Zürich, Bahnhofquai/HB", zurich, timeZoneId = "Europe/Zurich"),
                    durationSeconds = 180,
                    distanceMeters = 190.0,
                )
        val tram4 =
            t1.legs[1].copy(
                mode = TransitLegMode.Tram,
                routeShortName = "Tram 4",
                from =
                    TransitStopPoint(
                        "Zürich, Bahnhofquai/HB",
                        zurich,
                        track = "Bahnhofquai",
                        time = Instant.parse("2026-12-25T20:56:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Kunsthaus",
                        RouteFixtures.kunsthaus,
                        time = Instant.parse("2026-12-25T21:03:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 420,
            )
        val trip = t1.copy(legs = listOf(t1.legs[0], t1.legs[1], walk2, tram4))
        val plan = TransitPlan(listOf(trip), server = "https://api.transitous.org")
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(status = RouteStatus.TransitFound(plan, tripPageOpen = true)),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        assertAlignedToRtlRightStart("Walk 5\u00A0min (350\u00A0m) to Luzern")
        assertAlignedToRtlRightStart("5\u00A0min change\u00A0· 3\u00A0min walk (190\u00A0m)")
    }

    @Test
    fun inlineIconsScaleWithFontSizeAcrossTripListAndTripPage() {
        val base = samplePlan()
        val t1 = base.itineraries.first()
        val walk1 = t1.legs[0]
        val ir70WithStop =
            t1.legs[1].copy(
                intermediateStops =
                    listOf(
                        TransitStopPoint(
                            "Zug",
                            GeoPoint(47.1744, 8.5155),
                            time = Instant.parse("2026-12-25T20:25:00Z"),
                            timeZoneId = "Europe/Zurich",
                        ),
                    ),
            )
        val walk2 =
            walk1.copy(
                from = TransitStopPoint("Zürich HB", zurich, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Zürich, Bahnhofquai/HB", zurich, timeZoneId = "Europe/Zurich"),
                durationSeconds = 180,
                distanceMeters = 190.0,
            )
        val tram4 =
            t1.legs[1].copy(
                mode = TransitLegMode.Tram,
                routeShortName = "Tram 4",
                from =
                    TransitStopPoint(
                        "Zürich, Bahnhofquai/HB",
                        zurich,
                        track = "Bahnhofquai",
                        time = Instant.parse("2026-12-25T20:56:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                to =
                    TransitStopPoint(
                        "Kunsthaus",
                        RouteFixtures.kunsthaus,
                        time = Instant.parse("2026-12-25T21:03:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 420,
            )
        val tightWalk =
            walk1.copy(
                from = TransitStopPoint("Zürich HB", zurich, timeZoneId = "Europe/Zurich"),
                to = TransitStopPoint("Zürich, Central", zurich, timeZoneId = "Europe/Zurich"),
                durationSeconds = 240,
                distanceMeters = 330.0,
            )
        val tightTram =
            tram4.copy(
                from = tram4.from.copy(time = Instant.parse("2026-12-25T20:55:00Z")),
                routeShortName = "Tram 7",
            )
        val directBus =
            tram4.copy(
                mode = TransitLegMode.Bus,
                routeShortName = "Bus 31",
                from = tram4.from.copy(time = Instant.parse("2026-12-25T20:51:00Z")),
            )
        val trip1 = t1.copy(legs = listOf(walk1, ir70WithStop, walk2, tram4, directBus))
        val trip2 =
            t1.copy(
                id = "trip-tight",
                legs = listOf(ir70WithStop, tightWalk, tightTram),
                occupancy = TransitOccupancy(firstClass = 2, secondClass = 2),
            )
        val plan = TransitPlan(listOf(trip1, trip2), server = "https://api.transitous.org")

        var fontScale by mutableStateOf(2f)
        var tripPageOpen by mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(status = RouteStatus.TransitFound(plan, tripPageOpen = tripPageOpen)),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        fun assertIconSize(
            tag: String,
            expectedDp: Float,
        ) {
            val node = compose.onAllNodesWithTag(tag, useUnmergedTree = true)[0]
            node.performScrollTo()
            val bounds = node.getUnclippedBoundsInRoot()
            assertEquals("Width for $tag at fontScale=$fontScale", expectedDp, (bounds.right - bounds.left).value, 0.5f)
            assertEquals("Height for $tag at fontScale=$fontScale", expectedDp, (bounds.bottom - bounds.top).value, 0.5f)
        }

        // Trip list at 200 % font: 14 sp badges/warning scale to 26 dp, 16 sp chevron & occupancy scale to 28 dp.
        assertIconSize("transit-line-badge-icon", 26f)
        assertIconSize("transit-walk-badge-icon", 26f)
        assertIconSize("transit-leg-chevron", 28f)
        assertIconSize("transit-tight-change-icon", 26f)
        assertIconSize("transit-card-occupancy", 28f)

        // Trip page at 200 % font: timeline walk, transfer, leg occupancy, and "1 stop" chevron scale to 28 dp.
        tripPageOpen = true
        compose.waitForIdle()

        assertIconSize("transit-timeline-walk-icon", 28f)
        assertIconSize("transit-timeline-transfer-icon", 28f)
        assertIconSize("transit-stops-toggle-icon", 28f)
        val legOcc =
            compose
                .onNodeWithContentDescription("Occupancy: 1st class low, 2nd class medium", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        assertEquals(28f, (legOcc.right - legOcc.left).value, 0.5f)

        // At normal font (100 %), inline icons keep their 14 dp / 16 dp baseline sizes.
        fontScale = 1f
        compose.waitForIdle()
        assertIconSize("transit-line-badge-icon", 14f)
        assertIconSize("transit-timeline-walk-icon", 16f)
        assertIconSize("transit-stops-toggle-icon", 16f)
    }

    @Test
    fun largeFontTransitRunHeaderWrapsLongHeadsign() {
        val baseLeg =
            samplePlan()
                .itineraries
                .first()
                .transitLegs
                .first()
        val longHeadsign = "Zürich Flughafen, Bahnhof"
        val leg = baseLeg.copy(headsign = longHeadsign, routeLongName = "Train 2640")
        val fullRun =
            TransitTripRun(
                tripId = "trip-ir70",
                itinerary =
                    TransitItinerary(
                        id = "run-ir70",
                        startTime = Instant.parse("2026-12-25T20:09:00Z"),
                        endTime = Instant.parse("2026-12-25T21:45:00Z"),
                        durationSeconds = 5760,
                        transfers = 0,
                        legs = listOf(leg),
                    ),
                server = "https://api.transitous.org",
            )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(
                            status =
                                RouteStatus.TransitFound(
                                    plan = samplePlan(),
                                    tripPageOpen = true,
                                    tripRun = TransitRunState.Found(leg, "trip-ir70", fullRun),
                                ),
                            onOpenMapData = {},
                        ),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        val badgeBounds = compose.onNodeWithText("IR70", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val titleBounds = compose.onNodeWithText("Train 2640", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertNoTextEllipsis("Train 2640")
        assertNoTextEllipsis("→ $longHeadsign")
        assertTrue(
            "On 412 dp phone, title (${titleBounds.left}) stays beside badge (${badgeBounds.right})",
            titleBounds.left >= badgeBounds.right,
        )
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi")
    fun narrowLargeFontTransitRunHeaderStacksBadgeAboveTitleAndHeadsign() {
        val baseLeg =
            samplePlan()
                .itineraries
                .first()
                .transitLegs
                .first()
        val longHeadsign = "Zürich Flughafen, Bahnhof"
        val leg = baseLeg.copy(routeShortName = "IR 70", routeLongName = "InterRegio 70", headsign = longHeadsign)
        val fullRun =
            TransitTripRun(
                tripId = "trip-ir70",
                itinerary =
                    TransitItinerary(
                        id = "run-ir70",
                        startTime = Instant.parse("2026-12-25T20:09:00Z"),
                        endTime = Instant.parse("2026-12-25T21:45:00Z"),
                        durationSeconds = 5760,
                        transfers = 0,
                        legs = listOf(leg),
                    ),
                server = "https://api.transitous.org",
            )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(
                            status =
                                RouteStatus.TransitFound(
                                    plan = samplePlan(),
                                    tripPageOpen = true,
                                    tripRun = TransitRunState.Found(leg, "trip-ir70", fullRun),
                                ),
                            onOpenMapData = {},
                        ),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        val badgeBounds = compose.onNodeWithText("IR 70", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val titleBounds = compose.onNodeWithText("InterRegio 70", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val subBounds = compose.onNodeWithText("→ $longHeadsign", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertNoTextEllipsis("InterRegio 70")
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
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi")
    fun narrowNormalFontTripCardStacksSummaryInsteadOfTruncating() {
        val baseLeg =
            samplePlan()
                .itineraries
                .first()
                .transitLegs
                .first()
        val arrInstant = Instant.parse("2026-12-25T21:34:00Z")
        val delayedLeg =
            baseLeg.copy(
                from = baseLeg.from.copy(delayMinutes = 12),
                to = baseLeg.to.copy(time = arrInstant, scheduledTime = arrInstant, delayMinutes = 15),
            )
        val longTrip =
            TransitItinerary(
                id = "trip-long",
                startTime = Instant.parse("2026-12-25T20:09:00Z"),
                endTime = arrInstant,
                durationSeconds = 5100,
                transfers = 2,
                legs = listOf(delayedLeg),
            )
        val plan = TransitPlan(listOf(longTrip), server = "https://api.transitous.org")
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    transitUi(status = RouteStatus.TransitFound(plan)),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()

        val depBounds = compose.onNodeWithText("21:09\u00A0+12", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val arrBounds = compose.onNodeWithText("22:34\u00A0+15", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val summaryBounds =
            compose
                .onNodeWithText(
                    "1\u00A0h 25\u00A0min\u00A0· 2\u00A0changes",
                    useUnmergedTree = true,
                ).assertIsDisplayed()
                .getBoundsInRoot()
        assertNoTextEllipsis("1\u00A0h 25\u00A0min\u00A0· 2\u00A0changes")
        assertTrue("Arrival (${arrBounds.left}) stays right of departure (${depBounds.right})", arrBounds.left >= depBounds.right)
        assertTrue(
            "Summary (${summaryBounds.top}) should stack below departure (${depBounds.bottom}) when narrow",
            summaryBounds.top >= depBounds.bottom,
        )
    }

    @Test
    fun largeFontTripCardPointsArrowLeftInRtlAndRightInLtr() {
        var rtl by mutableStateOf(true)
        var stop by mutableStateOf(SheetStop.Full)
        var densityValue = 1f
        val baseTrip = samplePlan().itineraries.first()
        val plan = TransitPlan(listOf(baseTrip), server = "https://api.transitous.org")
        compose.setContent {
            val base = LocalDensity.current
            densityValue = base.density
            val dir = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(
                LocalDensity provides Density(base.density, fontScale = 2f),
                LocalLayoutDirection provides dir,
            ) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(status = RouteStatus.TransitFound(plan)),
                        stop = stop,
                    )
                }
            }
        }
        compose.waitForIdle()

        val depBoundsRtl = compose.onNodeWithText("21:04\u00A0+1", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val arrBoundsRtl = compose.onNodeWithText("21:51", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertTrue(
            "Departure (${depBoundsRtl.left}) stays right of arrival (${arrBoundsRtl.right}) in RTL",
            depBoundsRtl.left >= arrBoundsRtl.right,
        )
        val (leftInkRtl, rightInkRtl) =
            measureGapArrowInkHalves(
                leftDp = arrBoundsRtl.right.value,
                rightDp = depBoundsRtl.left.value,
                topDp = minOf(depBoundsRtl.top.value, arrBoundsRtl.top.value),
                bottomDp = maxOf(depBoundsRtl.bottom.value, arrBoundsRtl.bottom.value),
                density = densityValue,
            )
        assertTrue(
            "Stacked RTL trip card arrow must point left (leftInk=$leftInkRtl > rightInk=$rightInkRtl)",
            leftInkRtl > rightInkRtl,
        )

        stop = SheetStop.Lowest
        compose.waitForIdle()
        val pagerDepBoundsRtl =
            compose
                .onAllNodesWithText(
                    "21:04\u00A0+1",
                    useUnmergedTree = true,
                ).onFirst()
                .assertIsDisplayed()
                .getBoundsInRoot()
        val pagerArrBoundsRtl =
            compose
                .onAllNodesWithText("21:51", useUnmergedTree = true)
                .onFirst()
                .assertIsDisplayed()
                .getBoundsInRoot()
        val (pagerLeftInkRtl, pagerRightInkRtl) =
            measureGapArrowInkHalves(
                leftDp = pagerArrBoundsRtl.right.value,
                rightDp = pagerDepBoundsRtl.left.value,
                topDp = minOf(pagerDepBoundsRtl.top.value, pagerArrBoundsRtl.top.value),
                bottomDp = maxOf(pagerDepBoundsRtl.bottom.value, pagerArrBoundsRtl.bottom.value),
                density = densityValue,
            )
        assertTrue(
            "Stacked RTL pager card arrow must point left (leftInk=$pagerLeftInkRtl > rightInk=$pagerRightInkRtl)",
            pagerLeftInkRtl > pagerRightInkRtl,
        )

        stop = SheetStop.Full
        rtl = false
        compose.waitForIdle()
        val depBoundsLtr = compose.onNodeWithText("21:04\u00A0+1", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val arrBoundsLtr = compose.onNodeWithText("21:51", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertTrue(
            "Arrival (${arrBoundsLtr.left}) stays right of departure (${depBoundsLtr.right}) in LTR",
            arrBoundsLtr.left >= depBoundsLtr.right,
        )
        val (leftInkLtr, rightInkLtr) =
            measureGapArrowInkHalves(
                leftDp = depBoundsLtr.right.value,
                rightDp = arrBoundsLtr.left.value,
                topDp = minOf(depBoundsLtr.top.value, arrBoundsLtr.top.value),
                bottomDp = maxOf(depBoundsLtr.bottom.value, arrBoundsLtr.bottom.value),
                density = densityValue,
            )
        assertTrue(
            "Stacked LTR trip card arrow must point right (rightInk=$rightInkLtr > leftInk=$leftInkLtr)",
            rightInkLtr > leftInkLtr,
        )
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi")
    fun narrowNormalFontTripCardPointsArrowLeftInRtl() {
        var densityValue = 1f
        val baseLeg =
            samplePlan()
                .itineraries
                .first()
                .transitLegs
                .first()
        val arrInstant = Instant.parse("2026-12-25T21:34:00Z")
        val delayedLeg =
            baseLeg.copy(
                from = baseLeg.from.copy(delayMinutes = 12),
                to = baseLeg.to.copy(time = arrInstant, scheduledTime = arrInstant, delayMinutes = 15),
            )
        val longTrip =
            TransitItinerary(
                id = "trip-long",
                startTime = Instant.parse("2026-12-25T20:09:00Z"),
                endTime = arrInstant,
                durationSeconds = 5100,
                transfers = 2,
                legs = listOf(delayedLeg),
            )
        val plan = TransitPlan(listOf(longTrip), server = "https://api.transitous.org")
        compose.setContent {
            densityValue = LocalDensity.current.density
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(status = RouteStatus.TransitFound(plan)),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        val depBounds = compose.onNodeWithText("21:09\u00A0+12", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val arrBounds = compose.onNodeWithText("22:34\u00A0+15", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertTrue("Departure (${depBounds.left}) stays right of arrival (${arrBounds.right}) in RTL", depBounds.left >= arrBounds.right)
        val (leftInk, rightInk) =
            measureGapArrowInkHalves(
                leftDp = arrBounds.right.value,
                rightDp = depBounds.left.value,
                topDp = minOf(depBounds.top.value, arrBounds.top.value),
                bottomDp = maxOf(depBounds.bottom.value, arrBounds.bottom.value),
                density = densityValue,
            )
        assertTrue(
            "Narrow stacked RTL trip card arrow must point left (leftInk=$leftInk > rightInk=$rightInk)",
            leftInk > rightInk,
        )
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi")
    fun narrowLargeFontWrappedTripCardPointsArrowLeftInRtl() {
        var densityValue = 1f
        val baseLeg =
            samplePlan()
                .itineraries
                .first()
                .transitLegs
                .first()
        val arrInstant = Instant.parse("2026-12-25T21:34:00Z")
        val delayedLeg =
            baseLeg.copy(
                from = baseLeg.from.copy(delayMinutes = 12),
                to = baseLeg.to.copy(time = arrInstant, scheduledTime = arrInstant, delayMinutes = 15),
            )
        val longTrip =
            TransitItinerary(
                id = "trip-long",
                startTime = Instant.parse("2026-12-25T20:09:00Z"),
                endTime = arrInstant,
                durationSeconds = 5100,
                transfers = 2,
                legs = listOf(delayedLeg),
            )
        val plan = TransitPlan(listOf(longTrip), server = "https://api.transitous.org")
        compose.setContent {
            val base = LocalDensity.current
            densityValue = base.density
            CompositionLocalProvider(
                LocalDensity provides Density(base.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    RouteScreen(
                        transitUi(status = RouteStatus.TransitFound(plan)),
                        stop = SheetStop.Full,
                    )
                }
            }
        }
        compose.waitForIdle()

        val depBounds = compose.onNodeWithText("21:09\u00A0+12", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val arrBounds = compose.onNodeWithText("22:34\u00A0+15", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertTrue(
            "Wrapped arrival (${arrBounds.top}) moves below departure (${depBounds.bottom})",
            arrBounds.top >= depBounds.bottom,
        )
        val (leftInk, rightInk) =
            measureGapArrowInkHalves(
                leftDp = 28f,
                rightDp = depBounds.left.value,
                topDp = depBounds.top.value,
                bottomDp = depBounds.bottom.value,
                density = densityValue,
            )
        assertTrue(
            "Wrapped RTL row-1 arrow beside departure must point left (leftInk=$leftInk > rightInk=$rightInk)",
            leftInk > rightInk,
        )
    }

    @Test
    fun attributionFooterLinksMeetMinimumTouchTargetAndOpenUrlsAcrossTripViews() {
        val plan = samplePlan()
        val riderLeg =
            plan.itineraries
                .first()
                .transitLegs
                .first()
        val fullRun =
            TransitTripRun(
                tripId = "trip-ir70",
                itinerary =
                    TransitItinerary(
                        id = "run-ir70",
                        startTime = Instant.parse("2026-12-25T20:09:00Z"),
                        endTime = Instant.parse("2026-12-25T21:45:00Z"),
                        durationSeconds = 5760,
                        transfers = 0,
                        legs = listOf(riderLeg),
                    ),
                server = "https://api.transitous.org",
            )
        var status by mutableStateOf<RouteStatus>(RouteStatus.TransitFound(plan))
        val openedUrls = mutableListOf<String>()
        val uriHandler =
            object : UriHandler {
                override fun openUri(uri: String) {
                    openedUrls += uri
                }
            }
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                    RouteScreen(transitUi(status = status), stop = SheetStop.Full)
                }
            }
        }
        compose.waitForIdle()

        fun assertFooterTargets(viewName: String) {
            val transitousNode =
                compose
                    .onNode(hasText(ServerDefaults.transitous.label) and hasClickAction())
                    .performScrollTo()
            transitousNode.assertHeightIsAtLeast(TouchTarget)
            transitousNode.assertWidthIsAtLeast(TouchTarget)
            val swissNode =
                compose
                    .onNode(hasText("Occupancy: opentransportdata.swiss") and hasClickAction())
                    .performScrollTo()
            swissNode.assertHeightIsAtLeast(TouchTarget)
            swissNode.assertWidthIsAtLeast(TouchTarget)

            val transitousBounds = transitousNode.getBoundsInRoot()
            val swissBounds = swissNode.getBoundsInRoot()
            assertTrue(
                "$viewName: expected footer links not to overlap (${transitousBounds.bottom} <= ${swissBounds.top})",
                transitousBounds.bottom <= swissBounds.top,
            )

            transitousNode.performClick()
            swissNode.performClick()
        }

        assertFooterTargets("TransitTripList")

        compose.runOnUiThread { status = RouteStatus.TransitFound(plan, tripPageOpen = true) }
        compose.waitForIdle()
        assertFooterTargets("TransitTripDetailView")

        compose.runOnUiThread {
            status =
                RouteStatus.TransitFound(
                    plan,
                    tripPageOpen = true,
                    tripRun = TransitRunState.Found(riderLeg, "trip-ir70", fullRun),
                )
        }
        compose.waitForIdle()
        assertFooterTargets("TransitTripRunView")

        assertEquals(
            listOf(
                ServerDefaults.transitous.url,
                ServerDefaults.opendataChTimetable.url,
                ServerDefaults.transitous.url,
                ServerDefaults.opendataChTimetable.url,
                ServerDefaults.transitous.url,
                ServerDefaults.opendataChTimetable.url,
            ),
            openedUrls,
        )
    }

    private fun measureGapArrowInkHalves(
        leftDp: Float,
        rightDp: Float,
        topDp: Float,
        bottomDp: Float,
        density: Float,
    ): Pair<Int, Int> {
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val xStart = (leftDp * density).toInt().coerceIn(0, pixels.width - 1)
        val xEnd = (rightDp * density).toInt().coerceIn(xStart + 1, pixels.width)
        val yStart = (topDp * density).toInt().coerceIn(0, pixels.height - 1)
        val yEnd = (bottomDp * density).toInt().coerceIn(yStart + 1, pixels.height)
        val bgLum = pixels[xStart, yStart].luminance()
        val inkXs = mutableListOf<Int>()
        for (y in yStart until yEnd) {
            for (x in xStart until xEnd) {
                if (kotlin.math.abs(pixels[x, y].luminance() - bgLum) > 0.12f) {
                    inkXs += x
                }
            }
        }
        assertTrue("Expected arrow ink pixels between clocks in [$xStart..$xEnd, $yStart..$yEnd]", inkXs.isNotEmpty())
        val midX = (inkXs.min() + inkXs.max()) / 2.0
        var leftCount = 0
        var rightCount = 0
        for (x in inkXs) {
            if (x < midX) {
                leftCount++
            } else if (x > midX) {
                rightCount++
            }
        }
        return leftCount to rightCount
    }

    private fun assertAlignedToRtlRightStart(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        assertTrue("Expected text layout for '$text'", layouts.isNotEmpty())
        val layout = layouts.first()
        assertTrue(
            "Expected '$text' aligned to right start in RTL (left=${layout.getLineLeft(
                0,
            )} right=${layout.getLineRight(0)} width=${layout.size.width})",
            layout.getLineRight(0) >= layout.size.width - 2f && layout.getLineLeft(0) > 20f,
        )
    }
}

private class TransitTestLifecycleOwner(
    initial: Lifecycle.State,
) : LifecycleOwner {
    private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = initial }
    override val lifecycle: Lifecycle get() = registry

    var state: Lifecycle.State
        get() = registry.currentState
        set(value) {
            registry.currentState = value
        }
}
