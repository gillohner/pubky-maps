package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DepartureRowNotice
import to.pubky.maps.place.DepartureRunFailure
import to.pubky.maps.place.DepartureRunState
import to.pubky.maps.place.DepartureRunUi
import to.pubky.maps.place.DepartureTapKey
import to.pubky.maps.place.DeparturesState
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StopBoard
import to.pubky.maps.place.StopKind
import to.pubky.maps.place.TransitStop
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class DeparturesRunUiTest {
    @get:Rule
    val compose = createComposeRule()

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
        val row = compose.onNodeWithContentDescription("17 to Centraal Station at Sun 00:11, in 16 min, show route")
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

        compose.onNodeWithContentDescription("Open Centraal Station").performClick()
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

        val row = compose.onNodeWithContentDescription("17 to Centraal Station at Sun 00:11, in 16 min, show route")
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
}
