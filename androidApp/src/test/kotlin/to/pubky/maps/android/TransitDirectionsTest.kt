package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.NoRouteReason
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitOccupancy
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTimeChoice
import to.pubky.maps.routing.TransitTimeMode
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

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
                        startTime = Instant.parse("2026-12-25T20:04:00Z"),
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
    ): DirectionsUi =
        DirectionsUi(
            directions = Directions(RouteFixtures.place.uri, RouteFixtures.kunsthaus, TravelMode.Transit, RouteFixtures.hb, status),
            onMode = onMode,
            onStep = {},
            onClose = {},
            onSwap = {},
            onRetry = {},
            onOpenSettings = {},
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
        compose.onNodeWithText("From Luzern · Pl.\u00A03").assertIsDisplayed()
        compose.onNodeWithText("1st Low · 2nd Med").assertIsDisplayed()
        compose.onNodeWithText("Walk 5 min (350 m)").assertIsDisplayed()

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
        compose.onNodeWithText("From Luzern · Pl.\u00A03").assertIsDisplayed().performTouchInput {
            swipeLeft(startX = right * 0.9f, endX = left + 10f)
        }
        compose.waitForIdle()
        assertEquals(listOf(1), selectedIndices)
        compose.onNodeWithContentDescription("Trip 2 of 2").assertIsDisplayed()

        compose.onNodeWithText("From Luzern · Pl.\u00A05").assertIsDisplayed().performTouchInput {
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

        status = RouteStatus.NoRoute(NoRouteReason.NoTransitTrips)
        offline = false
        compose.waitForIdle()
        compose.onNodeWithText("No transit trips found").assertIsDisplayed()
    }
}
