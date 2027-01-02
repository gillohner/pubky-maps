package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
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
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DepartureRowNotice
import to.pubky.maps.place.DepartureRunFailure
import to.pubky.maps.place.DepartureTapKey
import to.pubky.maps.place.DeparturesState
import to.pubky.maps.place.NotUpdated
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StopBoard
import to.pubky.maps.place.TransitStop
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * A stop's departures on its place page: each departure one TalkBack stop that says it all, departures
 * already gone left out, the stop's timetable name when the page calls it otherwise, the timetable's
 * credit opening its terms, placeholder lines while the first answer is awaited, and no section for a
 * place the timetable has no stop for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class DeparturesSectionTest {
    @get:Rule
    val compose = createComposeRule()

    /** 2026-11-25 12:00 UTC, 13:00 in Zürich. */
    private val now = 1_795_608_000L

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = now * 1000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val point = GeoPoint(47.37717, 8.53951)
    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    "https://www.openstreetmap.org/node/2609394",
                    "Bahnhofplatz/HB",
                    point,
                    null,
                    PlaceSource.Map,
                    category = "Tram stop",
                ),
            loading = emptySet(),
        )
    private val stop = TransitStop("Bahnhofplatz/HB", point)
    private val board =
        StopBoard(
            "Zürich, Bahnhofplatz/HB",
            listOf(
                Departure("Tram 3", "Zürich, Albisrieden", now - 120),
                Departure("Tram 3", "Zürich, Klusplatz", now + 120, delay = 2, platform = "B"),
                Departure("Bus 31", "Zürich, Kienastenwies", now + 300),
            ),
        )

    private val opened = ArrayList<String>()

    private fun show(
        state: DeparturesState?,
        context: PlacePageContext = this.context,
    ) {
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = { opened += it },
                onLoadMorePosts = {},
                departures = state,
            )
        compose.setContent {
            PubkyMapsTheme { Column(Modifier.verticalScroll(rememberScrollState())) { PlaceSections(page, context, actions) } }
        }
        compose.waitForIdle()
    }

    @Test
    fun eachDepartureNotYetGoneIsOneStopSayingLineDestinationTimeDelayPlatformAndMinutes() {
        show(DeparturesState(stop, board, loading = false))
        compose.onNodeWithText("Departures").assertExists()
        compose.onNodeWithContentDescription("Tram 3 to Zürich, Klusplatz at 13:02, 2 minutes late, platform B, in 4 min").assertExists()
        compose.onNodeWithContentDescription("Bus 31 to Zürich, Kienastenwies at 13:05, in 5 min").assertExists()
        // Its lines are part of that one stop, not stops of their own; the one gone two minutes ago is not listed.
        compose.onAllNodesWithText("Zürich, Klusplatz").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Tram 3 to Zürich, Albisrieden", substring = true).assertCountEquals(0)
        // The page calls the stop as the map does; the timetable's name says which stop these are.
        compose.onNodeWithText("From Zürich, Bahnhofplatz/HB").assertExists()
    }

    @Test
    fun platformLabelsFollowTransitModeForEyeAndTalkBack() {
        val mixedModes =
            StopBoard(
                stop = "Zürich HB",
                departures =
                    listOf(
                        Departure("S2", "Ziegelbrücke", now + 120, platform = "32", mode = TransitLegMode.Rail),
                        Departure("Tram 3", "Zürich, Klusplatz", now + 180, platform = "B", mode = TransitLegMode.Tram),
                        Departure("Bus 31", "Zürich, Kienastenwies", now + 240, platform = "C", mode = TransitLegMode.Bus),
                    ),
            )
        show(DeparturesState(TransitStop("Zürich HB", point), mixedModes, loading = false))
        compose.onNodeWithText("Pl.\u00A032", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Stop\u00A0B", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Stop\u00A0C", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("Platform", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("Train S2 to Ziegelbrücke at 13:02, platform 32, in 2 min").assertExists()
        compose.onNodeWithContentDescription("Tram 3 to Zürich, Klusplatz at 13:03, stop B, in 3 min").assertExists()
        compose.onNodeWithContentDescription("Bus 31 to Zürich, Kienastenwies at 13:04, stop C, in 4 min").assertExists()
    }

    @Test
    fun theTimesAreTheTimetablesInZurichWhateverThePhonesZone() {
        // The page's context is in UTC (an hour behind Zürich in November); a phone set to New York
        // reads the same times too, as on the stop's signs, and the same minutes until each leaves.
        show(DeparturesState(stop, board, loading = false), context.copy(timeZone = TimeZone.of("America/New_York")))
        compose.onNodeWithText("13:05", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Bus 31 to Zürich, Kienastenwies at 13:05, in 5 min").assertExists()
        compose.onAllNodesWithText("07:05", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("12:05", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun theTimetableIsCreditedAndItsTermsOpen() {
        show(DeparturesState(stop, board, loading = false))
        compose.onNodeWithText("Timetable: opentransportdata.swiss").performScrollTo().performClick()
        assertEquals(listOf("https://opentransportdata.swiss/en/terms-of-use/"), opened)
    }

    @Test
    fun departuresKeptThroughAnOutageSayTheyAreNotUpdated() {
        show(DeparturesState(stop, board, loading = false, notUpdated = NotUpdated.Unreachable))
        compose.onNodeWithText("Not updated: can't reach the timetable").assertExists()
        compose.onNodeWithContentDescription("Bus 31 to Zürich, Kienastenwies at 13:05, in 5 min").assertExists()
    }

    @Test
    fun departuresKeptThroughAnAnswerWithNoStopSayOnlyThatTheyAreNotUpdated() {
        // A server answered, only not with this stop: the timetable was reached.
        show(DeparturesState(stop, board, loading = false, notUpdated = NotUpdated.NoStop))
        compose.onNodeWithText("Not updated").assertExists()
        compose.onAllNodesWithText("can't reach", substring = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("Bus 31 to Zürich, Kienastenwies at 13:05, in 5 min").assertExists()
    }

    @Test
    fun aBoardWithNothingLeftSaysSo() {
        show(
            DeparturesState(
                stop,
                StopBoard("Zürich, Bahnhofplatz/HB", listOf(Departure("Tram 3", "Zürich, Klusplatz", now - 600))),
                loading = false,
            ),
        )
        compose.onNodeWithText("No departures soon").assertExists()
    }

    @Test
    fun whileTheFirstAnswerIsAwaitedTheSectionKeepsItsRoom() {
        show(DeparturesState(stop))
        compose.onNodeWithText("Departures").assertExists()
        compose.onAllNodesWithText("Timetable: opentransportdata.swiss").assertCountEquals(0)
    }

    @Test
    fun noStopInTheTimetableNoSection() {
        show(DeparturesState(stop, null, loading = false))
        compose.onAllNodesWithText("Departures").assertCountEquals(0)
    }

    @Test
    fun noAnswerForTheFirstQuestionNoSection() {
        show(DeparturesState(stop, null, loading = false, notUpdated = NotUpdated.Unreachable))
        compose.onAllNodesWithText("Departures").assertCountEquals(0)
    }

    @Test
    fun aPlaceThatIsNoStopNoSection() {
        show(null)
        compose.onAllNodesWithText("Departures").assertCountEquals(0)
    }

    @Test
    fun aLiveDepartureShowsLiveMarkAndTalkBackReadsIt() {
        val mixedBoard =
            StopBoard(
                stop = "Berlin Hbf",
                departures =
                    listOf(
                        Departure("M10", "U Turmstr.", now + 120, delay = 1, platform = "Pos. 4", live = true),
                        Departure("M8", "Moabit, Lüneburger Str.", now + 180, live = false),
                    ),
                timeZoneId = "Europe/Berlin",
                credit = ServerDefaults.transitous,
            )
        show(
            DeparturesState(
                TransitStop("Berlin Hauptbahnhof", GeoPoint(52.5255, 13.3695)),
                mixedBoard,
                loading = false,
            ),
        )
        compose.onAllNodesWithText("Live", useUnmergedTree = true).assertCountEquals(1)
        compose
            .onNodeWithContentDescription("M10 to U Turmstr. at 13:02, 1 minute late, live, platform Pos. 4, in 3 min")
            .assertExists()
        compose
            .onNodeWithContentDescription("M8 to Moabit, Lüneburger Str. at 13:03, in 3 min")
            .assertExists()
    }

    @Test
    fun internationalStopShowsTimesInItsOwnZoneAndTransitousCredit() {
        val tokyoStop = TransitStop("東京", GeoPoint(35.6812546, 139.766706))
        val tokyoPage =
            PlacePageState(
                place =
                    PlaceRef(
                        "https://www.openstreetmap.org/node/2149761647",
                        "東京",
                        tokyoStop.point,
                        null,
                        PlaceSource.Map,
                        category = "Subway",
                    ),
                loading = emptySet(),
            )
        val tokyoBoard =
            StopBoard(
                stop = "東京 Tōkyō",
                departures =
                    listOf(
                        Departure("RE9 (4842)", "Takao", now + 120),
                    ),
                timeZoneId = "Asia/Tokyo",
                credit = ServerDefaults.transitous,
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = { opened += it },
                onLoadMorePosts = {},
                departures = DeparturesState(tokyoStop, tokyoBoard, loading = false),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    // Phone zone is New York (07:02 EST), Tokyo board zone is Asia/Tokyo (21:02 JST).
                    PlaceSections(tokyoPage, context.copy(timeZone = TimeZone.of("America/New_York")), actions)
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("21:02", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("07:02", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("13:02", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("Timetable: Transitous sources").performScrollTo().performClick()
        assertEquals(listOf("https://transitous.org/sources/"), opened)
    }

    @Test
    fun nextDayDepartureShowsShortWeekdayInVisualTextAndTalkBack() {
        // Friday 2026-12-25 12:50 EST in New York -> Saturday 08:18 EST departure shows "Sat 08:18".
        val nyNowMillis =
            kotlin.time.Instant
                .parse("2026-12-25T17:50:00Z")
                .toEpochMilliseconds()
        val nyTomorrowSec =
            kotlin.time.Instant
                .parse("2026-12-26T13:18:00Z")
                .epochSeconds
        val nyStop = TransitStop("E 42nd St & Park Ave", GeoPoint(40.7518, -73.9776))
        val nyBoard =
            StopBoard(
                stop = "E 42nd St & Park Ave",
                departures = listOf(Departure("42nd St", "E 42nd St & 3rd Ave", nyTomorrowSec)),
                timeZoneId = "America/New_York",
                credit = ServerDefaults.transitous,
            )
        val nyPage =
            PlacePageState(
                place =
                    PlaceRef(
                        "https://www.openstreetmap.org/node/1",
                        "E 42nd St & Park Ave",
                        nyStop.point,
                        null,
                        PlaceSource.Map,
                        category = "Bus stop",
                    ),
                loading = emptySet(),
            )
        val nyContext =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-12-25"), LocalTime(17, 50)),
                nowMillis = nyNowMillis,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departures = DeparturesState(nyStop, nyBoard, loading = false),
            )
        compose.setContent {
            PubkyMapsTheme { Column(Modifier.verticalScroll(rememberScrollState())) { PlaceSections(nyPage, nyContext, actions) } }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Sat 08:18", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("42nd St to E 42nd St & 3rd Ave at Sat 08:18").assertExists()
    }

    @Test
    fun headerUpdatesStopWordFromOsmTagsOrDeparturesAndTalkBackNamesVehicleMode() {
        val damPoint = GeoPoint(52.3735765, 4.8915153)
        val damRef =
            PlaceRef(
                "https://www.openstreetmap.org/node/9140785825",
                "Dam",
                damPoint,
                null,
                PlaceSource.Map,
                category = "Bus stop",
            )
        val damStop = TransitStop("Dam", damPoint)
        val damTramBoard =
            StopBoard(
                "Amsterdam, Dam",
                listOf(
                    Departure("17", "Centraal Station", now + 60, live = true, mode = TransitLegMode.Tram),
                    Departure("2", "Centraal Station", now + 180, mode = TransitLegMode.Tram),
                ),
                timeZoneId = "Europe/Brussels",
                credit = ServerDefaults.transitous,
            )
        val combinedCard =
            PlaceCardInfo(
                id = "dam-9140785825",
                uri = damRef.uri,
                name = "Dam",
                type = "Place",
                category = "highway/bus_stop",
                address = null,
                lat = damPoint.lat,
                lon = damPoint.lon,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = emptyList(),
                collections = 0,
                facts = mapOf("highway" to "bus_stop", "tram" to "yes", "bus" to "yes"),
            )
        var shownPage by mutableStateOf(PlacePageState(damRef, loading = emptySet()))
        var shownDepartures by mutableStateOf<DeparturesState?>(DeparturesState(damStop))
        compose.setContent {
            val actions =
                PlacePageActions(
                    onClose = {},
                    onShare = null,
                    openIn = emptyList(),
                    onOpenIn = {},
                    onOpenLink = {},
                    onLoadMorePosts = {},
                    departures = shownDepartures,
                )
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceHeader(shownPage, context, actions)
                    PlaceSections(shownPage, context, actions)
                }
            }
        }
        compose.waitForIdle()
        // Before departures arrive (and no facts yet), Dam shows "Bus stop".
        compose.onNodeWithText("Bus stop").assertExists()

        // Once tram departures arrive, Dam's header updates to "Tram stop" and TalkBack reads "Tram 17".
        shownDepartures = DeparturesState(damStop, damTramBoard, loading = false)
        compose.waitForIdle()
        compose.onNodeWithText("Tram stop").assertExists()
        compose.onNodeWithContentDescription("Tram 17 to Centraal Station at 13:01, live, in 1 min").assertExists()

        // Node 9140785825 with tram=yes + bus=yes shows "Tram and bus stop" even when only trams are listed.
        shownPage = PlacePageState(damRef, card = combinedCard, loading = emptySet())
        compose.waitForIdle()
        compose.onNodeWithText("Tram and bus stop").assertExists()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun departureBadgeIconScalesWithFontSizeWithoutEllipsizingShortLines() {
        val railBoard =
            StopBoard(
                "Zürich HB",
                listOf(
                    Departure("S2", "Ziegelbrücke", now + 60, platform = "32", mode = TransitLegMode.Rail),
                    Departure("IR 36", "Zürich Flughafen", now + 420, platform = "33", mode = TransitLegMode.Rail),
                    Departure("RE9 (4842)", "Angermünde, Bahnhof", now + 480, platform = "7", mode = TransitLegMode.Rail),
                ),
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departures = DeparturesState(TransitStop("Zürich HB", point), railBoard, loading = false),
            )
        var fontScale by mutableStateOf(2f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()

        val iconBounds2x = compose.onAllNodesWithTag("departures-badge-icon", useUnmergedTree = true)[1].getUnclippedBoundsInRoot()
        assertEquals(26f, (iconBounds2x.right - iconBounds2x.left).value, 0.5f)
        assertEquals(26f, (iconBounds2x.bottom - iconBounds2x.top).value, 0.5f)

        val labelNode = compose.onNodeWithText("IR 36", useUnmergedTree = true)
        val labelBounds = labelNode.getUnclippedBoundsInRoot()
        assertTrue("IR 36 must start after the scaled icon", labelBounds.left - iconBounds2x.right >= 4.dp)

        val layouts = mutableListOf<TextLayoutResult>()
        labelNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue(layouts.isNotEmpty())
        assertEquals(1, layouts.first().lineCount)
        assertFalse(layouts.first().isLineEllipsized(0))

        val longLineNode = compose.onNodeWithText("RE9 (4842)", useUnmergedTree = true)
        val longLayouts = mutableListOf<TextLayoutResult>()
        longLineNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(longLayouts)
        assertTrue(longLayouts.isNotEmpty())
        val longLayout = longLayouts.first()
        assertFalse("RE9 (4842) must fit within two lines without ellipsis", longLayout.isLineEllipsized(longLayout.lineCount - 1))

        // At 100 % font, the badge icon keeps its 14 dp baseline size.
        fontScale = 1f
        compose.waitForIdle()
        val iconBounds1x = compose.onAllNodesWithTag("departures-badge-icon", useUnmergedTree = true)[1].getUnclippedBoundsInRoot()
        assertEquals(14f, (iconBounds1x.right - iconBounds1x.left).value, 0.5f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun berlinDeparturesAt200PercentStackLongLineBadgeAndKeepStationNamesWhole() {
        val berlinPoint = GeoPoint(52.5255, 13.3695)
        val berlinPage =
            PlacePageState(
                place =
                    PlaceRef(
                        "https://www.openstreetmap.org/node/240010",
                        "Berlin Hauptbahnhof",
                        berlinPoint,
                        null,
                        PlaceSource.Map,
                        category = "Station",
                    ),
                loading = emptySet(),
            )
        val berlinBoard =
            StopBoard(
                stop = "Berlin Hbf",
                departures =
                    listOf(
                        Departure("M10", "U Turmstr.", now + 60, delay = 2, platform = "Pos. 4", live = true, mode = TransitLegMode.Tram),
                        Departure(
                            "U5",
                            "U Tierpark (Berlin)",
                            now + 180,
                            delay = 0,
                            platform = "2 (U5)",
                            live = true,
                            mode = TransitLegMode.Subway,
                        ),
                        Departure(
                            "RE9 (4842)",
                            "Angermünde, Bahnhof",
                            now + 240,
                            platform = "7",
                            live = true,
                            mode = TransitLegMode.RegionalRail,
                        ),
                        Departure("M8", "Moabit, Lüneburger Str.", now + 300, live = false, mode = TransitLegMode.Tram),
                        Departure(
                            "S5",
                            "S Westkreuz (Berlin)",
                            now + 420,
                            delay = 0,
                            platform = "16",
                            live = true,
                            mode = TransitLegMode.RegionalRail,
                        ),
                    ),
                timeZoneId = "Europe/Berlin",
                credit = ServerDefaults.transitous,
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onSelectDeparture = { _, _ -> },
                departures = DeparturesState(TransitStop("Berlin Hauptbahnhof", berlinPoint), berlinBoard, loading = false),
            )
        var fontScale by mutableStateOf(2f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceSections(berlinPage, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()

        // RE9 (4842) no longer wraps onto two lines inside its pill and Angermünde stays whole.
        for (line in listOf("M10", "U5", "RE9 (4842)", "M8", "S5")) {
            val layout = layoutOfUnmerged(line)
            assertEquals("$line badge must stay on 1 line at 200 % font", 1, layout.lineCount)
            assertFalse("$line badge must not ellipsize", layout.isLineEllipsized(0))
        }
        for (destination in listOf(
            "U Turmstr.",
            "U Tierpark (Berlin)",
            "Angermünde, Bahnhof",
            "Moabit, Lüneburger Str.",
            "S Westkreuz (Berlin)",
        )) {
            assertNoMidWordBreak(layoutOfUnmerged(destination), destination)
        }
        val rowNode =
            compose.onNodeWithContentDescription(
                "Train RE9 (4842) to Angermünde, Bahnhof at 13:04, live, platform 7, in 4 min, show route",
            )
        rowNode.assertExists()
        rowNode.assertHeightIsAtLeast(48.dp)
        val badgeBounds = compose.onNodeWithText("RE9 (4842)", useUnmergedTree = true).getBoundsInRoot()
        val destBounds = compose.onNodeWithText("Angermünde, Bahnhof", useUnmergedTree = true).getBoundsInRoot()
        val minBounds = compose.onNodeWithText("4 min", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(
            "Stacked destination (${destBounds.top}) must sit below badge (${badgeBounds.bottom})",
            destBounds.top >= badgeBounds.bottom,
        )
        assertTrue(
            "Minutes (${minBounds.left}) must sit beside badge (${badgeBounds.right})",
            minBounds.left >= badgeBounds.right,
        )
        assertEquals("4 min stays on one line", 1, layoutOfUnmerged("4 min").lineCount)

        // At 100 % font on 412 dp, the compact 3-column layout stays inline.
        fontScale = 1f
        compose.waitForIdle()
        val badge1x = compose.onNodeWithText("RE9 (4842)", useUnmergedTree = true).getBoundsInRoot()
        val dest1x = compose.onNodeWithText("Angermünde, Bahnhof", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(
            "100 % font keeps destination (${dest1x.left}) beside badge (${badge1x.right})",
            dest1x.left >= badge1x.right,
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowAndSplitWidthsKeepStationNamesAndMinutesWholeAcrossCities() {
        val mixedBoard =
            StopBoard(
                stop = "Global Transit",
                departures =
                    listOf(
                        Departure("S2", "Ziegelbrücke", now + 60, platform = "32", mode = TransitLegMode.Rail),
                        Departure("IR 36", "Zürich Flughafen", now + 420, platform = "33", mode = TransitLegMode.Rail),
                        Departure(
                            "42nd St",
                            "E 42nd St & 3rd Ave",
                            now + 540,
                            delay = 2,
                            live = true,
                            mode = TransitLegMode.Bus,
                        ),
                        Departure("JC12", "東京 新宿西口 (Shinjuku)", now + 720, platform = "4", mode = TransitLegMode.Rail),
                    ),
                timeZoneId = "Europe/Zurich",
                credit = ServerDefaults.transitous,
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onSelectDeparture = { _, _ -> },
                departures = DeparturesState(stop, mixedBoard, loading = false),
            )
        var widthDp by mutableIntStateOf(412)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.width(widthDp.dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlaceSections(page, context, actions)
                        }
                    }
                }
            }
        }
        for (w in listOf(280, 320, 360, 412)) {
            compose.runOnUiThread { widthDp = w }
            compose.waitForIdle()
            for (destination in listOf("Ziegelbrücke", "Zürich Flughafen", "E 42nd St & 3rd Ave", "東京 新宿西口 (Shinjuku)")) {
                assertNoMidWordBreak(layoutOfUnmerged(destination), "$destination at ${w}dp")
            }
            for (minutes in listOf("1 min", "7 min", "11 min", "12 min")) {
                val layout = layoutOfUnmerged(minutes)
                assertEquals("$minutes must stay on 1 line at ${w}dp", 1, layout.lineCount)
            }
        }
        // At 280 dp split screen, Ziegelbrücke sits cleanly below S2 rather than breaking mid-word.
        compose.runOnUiThread { widthDp = 280 }
        compose.waitForIdle()
        val s2Bounds = compose.onNodeWithText("S2", useUnmergedTree = true).getBoundsInRoot()
        val ziegelBounds = compose.onNodeWithText("Ziegelbrücke", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(
            "Split-screen destination (${ziegelBounds.top}) stacks below S2 (${s2Bounds.bottom})",
            ziegelBounds.top >= s2Bounds.bottom,
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tappingARowKeepsBoardLayoutStable() {
        val depEpoch = now + 3600L
        val shortDestBoard =
            StopBoard(
                stop = "Bern",
                departures = listOf(Departure("S2", "Bern", depEpoch, mode = TransitLegMode.Rail)),
            )
        var notice by mutableStateOf<DepartureRowNotice?>(null)
        var widthDp by mutableIntStateOf(300)
        compose.setContent {
            val density = LocalDensity.current
            val testContext = context.copy(nowMillis = (depEpoch - 600L) * 1000)
            val actions =
                PlacePageActions(
                    onClose = {},
                    onShare = null,
                    openIn = emptyList(),
                    onOpenIn = {},
                    onOpenLink = {},
                    onLoadMorePosts = {},
                    onSelectDeparture = { _, _ -> },
                    departures = DeparturesState(stop, shortDestBoard, loading = false),
                    departureRowNotice = notice,
                )
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.width(widthDp.dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlaceSections(page, testContext, actions)
                        }
                    }
                }
            }
        }

        // Tapping a row (loading, then failed) keeps the board's inline layout at a width where
        // the destination and worst-case minutes fit, even though "Loading route…" / "timetable"
        // is wider than the destination.
        var sawInlineWithNotice = false
        for (w in 260..360 step 10) {
            compose.runOnUiThread {
                widthDp = w
                notice = null
            }
            compose.waitForIdle()
            val baseInline = isRowInline("S2", "Bern")
            if (baseInline) sawInlineWithNotice = true
            for (nextNotice in listOf(
                DepartureRowNotice(stop, DepartureTapKey.of(shortDestBoard.departures.first()), loading = true),
                DepartureRowNotice(
                    stop,
                    DepartureTapKey.of(shortDestBoard.departures.first()),
                    loading = false,
                    failure = DepartureRunFailure.Unreachable,
                ),
            )) {
                compose.runOnUiThread { notice = nextNotice }
                compose.waitForIdle()
                assertEquals("Row layout jumped at ${w}dp on notice $nextNotice", baseInline, isRowInline("S2", "Bern"))
            }
        }
        assertTrue("Expected inline layout to fit at least at the wider test widths", sawInlineWithNotice)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun minutesPassingKeepBoardLayoutStable() {
        val depEpoch = now + 3600L
        val board =
            StopBoard(
                stop = "Zürich HB",
                departures = listOf(Departure("S2", "Zürich", depEpoch, mode = TransitLegMode.Rail)),
            )
        var clockNowSeconds by mutableStateOf(depEpoch - 3600L)
        var clockWidthDp by mutableIntStateOf(300)
        compose.setContent {
            val density = LocalDensity.current
            val testContext = context.copy(nowMillis = clockNowSeconds * 1000)
            val actions =
                PlacePageActions(
                    onClose = {},
                    onShare = null,
                    openIn = emptyList(),
                    onOpenIn = {},
                    onOpenLink = {},
                    onLoadMorePosts = {},
                    onSelectDeparture = { _, _ -> },
                    departures = DeparturesState(stop, board, loading = false),
                )
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.width(clockWidthDp.dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlaceSections(page, testContext, actions)
                        }
                    }
                }
            }
        }
        var sawStacked = false
        var sawInline = false
        for (w in 240..412 step 8) {
            compose.runOnUiThread {
                clockWidthDp = w
                clockNowSeconds = depEpoch - 3600L // 60 min (no minutes label)
            }
            compose.waitForIdle()
            val at60 = isRowInline("S2", "Zürich")
            if (at60) sawInline = true else sawStacked = true
            for (secondsAhead in listOf(3540L, 600L, 540L, 60L, 0L)) {
                compose.runOnUiThread { clockNowSeconds = depEpoch - secondsAhead }
                compose.waitForIdle()
                assertEquals(
                    "Row layout jumped at ${w}dp when moving to ${secondsAhead / 60} min",
                    at60,
                    isRowInline("S2", "Zürich"),
                )
            }
        }
        assertTrue("Expected both stacked and inline widths to be tested", sawStacked && sawInline)
    }

    private fun isRowInline(
        line: String,
        dest: String,
    ): Boolean {
        val badgeBounds = compose.onNodeWithText(line, useUnmergedTree = true).getBoundsInRoot()
        val destBounds = compose.onNodeWithText(dest, useUnmergedTree = true).getBoundsInRoot()
        return destBounds.left >= badgeBounds.right
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun splitScreenLargeFontDestinationAllowsThreeLinesBeforeEllipsis() {
        val longDest = "E 42nd St & 3rd Ave (Midtown East)"
        val longBoard =
            StopBoard(
                stop = "Global Transit",
                departures = listOf(Departure("42nd St", longDest, now + 180, mode = TransitLegMode.Bus)),
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                departures = DeparturesState(stop, longBoard, loading = false),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.width(280.dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlaceSections(page, context, actions)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val layout = layoutOfUnmerged(longDest)
        assertTrue("Expected 3 lines on 280 dp split screen at 200 % font, got ${layout.lineCount}", layout.lineCount >= 3)
        assertFalse("Destination must not ellipsize within 3 lines", layout.isLineEllipsized(layout.lineCount - 1))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inlineDepartureLoadingAndFailureUseFullRowWidthWithoutMidWordBreak() {
        val shortStop = TransitStop("Zürich HB", point)
        val shortBoard =
            StopBoard(
                stop = "Zürich HB",
                departures =
                    listOf(
                        Departure("S2", "Zug", now + 180, platform = "1", live = true, mode = TransitLegMode.Rail),
                    ),
                timeZoneId = "Europe/Zurich",
            )
        val key = DepartureTapKey("S2", "Zug", now + 180, tripId = null)
        var notice by mutableStateOf<DepartureRowNotice?>(DepartureRowNotice(shortStop, key, loading = true))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.width(292.dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlaceSections(
                                page,
                                context,
                                PlacePageActions(
                                    onClose = {},
                                    onShare = null,
                                    openIn = emptyList(),
                                    onOpenIn = {},
                                    onOpenLink = {},
                                    onLoadMorePosts = {},
                                    onSelectDeparture = { _, _ -> },
                                    departures = DeparturesState(shortStop, shortBoard, loading = false),
                                    departureRowNotice = notice,
                                ),
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()

        assertTrue("Short destination must keep row inline at 292 dp", isRowInline("S2", "Zug"))
        val badgeBounds = compose.onNodeWithText("S2", useUnmergedTree = true).getBoundsInRoot()
        val destBounds = compose.onNodeWithText("Zug", useUnmergedTree = true).getBoundsInRoot()
        val loadingBounds = compose.onNodeWithText("Loading route…", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(
            "Loading status (${loadingBounds.top}) should sit below the inline row (${destBounds.bottom})",
            loadingBounds.top >= destBounds.bottom,
        )
        assertTrue(
            "Loading status (${loadingBounds.left}) should align with the row start (${badgeBounds.left}), not the narrow middle column",
            loadingBounds.left <= badgeBounds.left + 0.5.dp,
        )
        assertNoMidWordBreak(layoutOfUnmerged("Loading route…"), "Inline loading notice")
        compose.onNodeWithContentDescription("Loading route", substring = true).assertExists()

        for (
        (failure, text) in listOf(
            DepartureRunFailure.Unreachable to "Can't reach the timetable",
            DepartureRunFailure.Offline to "Needs a connection",
            DepartureRunFailure.NotFound to "Route not available",
        )
        ) {
            compose.runOnUiThread { notice = DepartureRowNotice(shortStop, key, loading = false, failure = failure) }
            compose.waitForIdle()
            assertTrue("Row must stay inline while showing '$text'", isRowInline("S2", "Zug"))
            val failureBounds = compose.onNodeWithText(text, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(
                "'$text' (${failureBounds.top}) should sit below the inline row (${destBounds.bottom})",
                failureBounds.top >= destBounds.bottom,
            )
            assertTrue(
                "'$text' (${failureBounds.left}) should start full-width with badge (${badgeBounds.left})",
                failureBounds.left <= badgeBounds.left + 0.5.dp,
            )
            assertNoMidWordBreak(layoutOfUnmerged(text), "Inline failure '$text'")
            compose.onNodeWithContentDescription(text, substring = true).assertExists()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun timetableCreditAtNarrowLargeFontBreaksHostOnlyAfterDot() {
        val creditBoard =
            StopBoard(
                stop = "Bahnhofplatz/HB",
                departures = listOf(Departure("4", "Tiefenbrunnen", now + 120, mode = TransitLegMode.Tram)),
                timeZoneId = "Europe/Zurich",
                credit = ServerDefaults.opendataChTimetable,
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.width(280.dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            PlaceSections(
                                page,
                                context,
                                PlacePageActions(
                                    onClose = {},
                                    onShare = null,
                                    openIn = emptyList(),
                                    onOpenIn = {},
                                    onOpenLink = {},
                                    onLoadMorePosts = {},
                                    departures = DeparturesState(TransitStop("Bahnhofplatz/HB", point), creditBoard, loading = false),
                                ),
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()

        val creditLayout = layoutOfUnmerged("Timetable: opentransportdata.swiss")
        assertTrue("Host credit should wrap across lines at 280 dp 200 % font", creditLayout.lineCount >= 2)
        val shown = creditLayout.layoutInput.text.text
        for (line in 0 until creditLayout.lineCount - 1) {
            val end = creditLayout.getLineEnd(line)
            if (end <= 0 || end >= shown.length) continue
            val before = shown[end - 1]
            val after = shown[end]
            assertFalse(
                "Host credit broke mid-word across line $line: '${shown.substring(0, end)}' / '${shown.substring(end)}'",
                before.isLetter() && after.isLetter(),
            )
        }
    }

    private fun layoutOfUnmerged(text: String): TextLayoutResult {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        assertTrue("Expected layout result for '$text'", layouts.isNotEmpty())
        return layouts.first()
    }

    private fun assertNoMidWordBreak(
        layout: TextLayoutResult,
        label: String,
    ) {
        val text = layout.layoutInput.text.text
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            if (end <= 0 || end >= text.length) continue
            val before = text[end - 1]
            val after = text[end]
            assertFalse(
                "$label broke mid-word across line $line: '${text.substring(0, end)}' / '${text.substring(end)}'",
                !before.isWhitespace() && !after.isWhitespace(),
            )
        }
    }
}
