package to.pubky.maps.android

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableSharedFlow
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.TappedTransitRoute
import to.pubky.maps.map.TransitVectorRouteBody
import to.pubky.maps.map.TransitVectorRouteDetails
import to.pubky.maps.map.TransitVectorStop
import to.pubky.maps.map.guidedPlaceDetailText
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.osm.OsmAddPlaceFormState
import to.pubky.maps.osm.OsmAddPlacePage
import to.pubky.maps.osm.OsmNearbyPlace
import to.pubky.maps.place.COORDINATES_UNDER_COPIED_TAG
import to.pubky.maps.place.ChargerConnectorAvailability
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.MangroveReview
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routes.SavedRoute
import to.pubky.maps.routes.SavedRouteKind
import to.pubky.maps.routes.SavedRoutesScreen
import to.pubky.maps.routing.CameraKind
import to.pubky.maps.routing.CameraWarning
import to.pubky.maps.routing.CameraWarningStrip
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceSearchOverlay
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.GuidedPlaceCard
import to.pubky.maps.routing.GuidedPlaceCardUi
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitRunState
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTripRun
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.OVERNIGHT_QUERY
import to.pubky.maps.search.OsmPlaceCategory
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.OvernightBottomCardPager
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchReach
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.settings.EmissionsAndStickersScreen
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.TrackPanel
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.typed.ConditionLine
import to.pubky.maps.typed.HazardLine
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPlaceUi
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.typed.TypedSummary
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.PaidHow
import to.pubky.maps.you.MyPostsScreen
import to.pubky.maps.you.YouPostItem
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.YouUiState
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The facts on the route sheet, a public transport trip, the camera warning, the offline maps page and the
 * place page ("Arrive at 12:03 · 3 min · 820 m", "Missed connection · arrives 21:32, next leaves 21:30 · Walk 3 min",
 * "Germany · 0.1 MB · October 2026", "Museum · 1.2 km · Open · Closes 18:00") wrap at 200 % font on split screens and phones; a wrapped line
 * ends with the dot after its fact, and no line starts with it as a list mark would. Native graphics, so
 * text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h2200dp-notnight-mdpi")
class FactsWrapLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var width by mutableIntStateOf(280)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme { Box(Modifier.width(width.dp)) { content() } }
            }
        }
        compose.waitForIdle()
    }

    /**
     * From a 200 dp split screen to a 412 dp phone in 2 dp steps, so a line is surely cut right
     * before a dot somewhere: no line starts with it. Returns how many texts wrapped at any width.
     */
    private fun assertNoLineStartsWithTheDotAtAnyWidth(startWidth: Int = 200): Int {
        var wrapped = 0
        for (w in startWidth..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            wrapped += assertNoLineStartsWithTheDot(w)
        }
        return wrapped
    }

    /**
     * Every shown text with a dot between facts: none of its lines after the first starts with the
     * dot. Returns how many of those texts wrapped, so a test can check it measured a wrap at all.
     */
    private fun assertNoLineStartsWithTheDot(w: Int): Int {
        val texts =
            SemanticsMatcher("has a dot between facts") { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                    "· " in
                        it.text
                }
            }
        var wrapped = 0
        for (node in compose.onAllNodes(texts, useUnmergedTree = true).fetchSemanticsNodes()) {
            val results = mutableListOf<TextLayoutResult>()
            node.config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
                ?.action
                ?.invoke(results) ?: continue
            val layout = results.singleOrNull() ?: continue
            val text = layout.layoutInput.text.text
            if (layout.lineCount > 1) wrapped++
            for (line in 1 until layout.lineCount) {
                val start = text.substring(layout.getLineStart(line), layout.getLineEnd(line))
                // One word that fills a line alone ("connection") cannot take its dot along: the
                // break at the no-break space is then forced, as any break inside a word is.
                val before = text.substring(layout.getLineStart(line - 1), layout.getLineEnd(line - 1)).trim('\u00A0', ' ')
                val atNoBreakSpace = start.startsWith('\u00A0') || text.getOrNull(layout.getLineStart(line) - 1) == '\u00A0'
                if (atNoBreakSpace && ' ' !in before) continue
                assertTrue("at $w dp line ${line + 1} of '$text' starts with the dot: '$start'", !start.trimStart().startsWith("·"))
            }
        }
        return wrapped
    }

    /**
     * At every width, no line of the texts starting with [startingWith] (else of every text holding
     * [number]) ends with [number] alone, as "(180" over "m)" would. Returns how many of those texts
     * wrapped at any width, so a test can check it measured a wrap at all.
     */
    private fun assertTheNumberStaysWithItsUnit(
        number: String,
        startingWith: String? = null,
        startWidth: Int = 200,
    ): Int {
        var wrapped = 0
        for (w in startWidth..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            val nodes =
                compose
                    .onAllNodes(
                        SemanticsMatcher("the text with $number") { node ->
                            node.config
                                .getOrNull(SemanticsProperties.Text)
                                .orEmpty()
                                .any { if (startingWith != null) it.text.startsWith(startingWith) else number in it.text }
                        },
                        useUnmergedTree = true,
                    ).fetchSemanticsNodes()
            assertTrue("at $w dp a text with $number is shown", nodes.isNotEmpty())
            for (node in nodes) {
                val results = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult]
                    .action
                    ?.invoke(results)
                val layout = results.single()
                val text = layout.layoutInput.text.text
                if (layout.lineCount > 1) wrapped++
                for (line in 0 until layout.lineCount) {
                    val shown = text.substring(layout.getLineStart(line), layout.getLineEnd(line)).trimEnd()
                    assertTrue("at $w dp a line of '$text' ends with the number alone: '$shown'", !shown.endsWith(number))
                }
            }
        }
        return wrapped
    }

    @Test
    fun theRouteSheetsFactsNeverStartALineWithTheDot() {
        val directions =
            RouteFixtures
                .directions(status = RouteFixtures.multiStopFound, stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2))
                .copy(
                    vehicle =
                        VehicleProfile(
                            heightMeters = 3.2,
                            widthMeters = 2.3,
                            lengthMeters = 7.4,
                            weightTonnes = 3.5,
                            avoidTolls = true,
                        ),
                )
        show { RouteScreen(RouteFixtures.ui(directions, arrival = "12:09", legArrivals = listOf("12:03", "12:07", "12:09"))) }
        val wrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("the stops' arrivals and the vehicle line wrap at 200 % ($wrapped wrapped)", wrapped >= 100)
    }

    /**
     * From a 200 dp split screen to a 412 dp phone in 2 dp steps: no shown text ends a line with a
     * number whose unit starts the next one ("1.4" over "km", "5" over "min", "1" over "change", "2" over "stops"). Returns how many texts
     * with a number and a unit wrapped at any width, so a test can check it measured a wrap at all.
     */
    private fun assertNoNumberLeavesItsUnitAtAnyWidth(startWidth: Int = 200): Int {
        val unitAfterNumber = Regex("""^[\u00A0 ]*($COUNTED_WORDS)\b""")
        val numberWithUnit = Regex("""\d[\u00A0 ]($COUNTED_WORDS)\b""")
        var wrapped = 0
        for (w in startWidth..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            val texts =
                SemanticsMatcher("has a number with its unit") { node ->
                    node.config
                        .getOrNull(SemanticsProperties.Text)
                        .orEmpty()
                        .any { numberWithUnit.containsMatchIn(it.text) }
                }
            for (node in compose.onAllNodes(texts, useUnmergedTree = true).fetchSemanticsNodes()) {
                val results = mutableListOf<TextLayoutResult>()
                node.config
                    .getOrNull(SemanticsActions.GetTextLayoutResult)
                    ?.action
                    ?.invoke(results) ?: continue
                val layout = results.singleOrNull() ?: continue
                val text = layout.layoutInput.text.text
                if (layout.lineCount > 1) wrapped++
                for (line in 0 until layout.lineCount - 1) {
                    val shown = text.substring(layout.getLineStart(line), layout.getLineEnd(line)).trimEnd('\u00A0', ' ')
                    val next = text.substring(layout.getLineStart(line + 1), layout.getLineEnd(line + 1))
                    assertTrue(
                        "at $w dp '$text' leaves a number without its unit: '$shown' / '$next'",
                        !(shown.lastOrNull()?.isDigit() == true && unitAfterNumber.containsMatchIn(next)),
                    )
                }
            }
        }
        return wrapped
    }

    @Test
    fun theRouteSheetsTimesAndLengthsKeepTheirUnits() {
        val directions =
            RouteFixtures.directions(status = RouteFixtures.multiStopFound, stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2))
        show {
            RouteScreen(
                RouteFixtures.ui(directions, arrival = "12:09", legArrivals = listOf("12:03", "12:07", "12:09")),
                stop = SheetStop.Full,
            )
        }
        compose.onNodeWithText("Arrive at 12:03", substring = true).assertExists()
        val wrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("the route's time and length and the stops' lines wrap at 200 % ($wrapped wrapped)", wrapped >= 100)
    }

    @Test
    fun aShownStepsPositionKeepsItsLengthWhole() {
        show { RouteScreen(RouteFixtures.ui(RouteFixtures.directions(shownStep = 3))) }
        compose.onNodeWithText("Step 4 of 9", substring = true).assertExists()
        assertTheNumberStaysWithItsUnit("410", startingWith = "Step 4 of 9")
    }

    @Test
    fun theGuidanceBarsTimeAndWayLeftKeepTheirUnits() {
        val progress = RouteProgress(0, 530.0, 3.0, false, false, 1, 150.0, 1_401.0, 289.0, 289.0)
        val guidance =
            GuidanceUi(
                RouteFixtures.directions().copy(guiding = true, progress = progress),
                placeName = RouteFixtures.PLACE_NAME,
                arrival = "12:05",
                following = true,
                onRecenter = {},
                onRouteAgain = {},
                onEnd = {},
            )
        show { GuidanceBar(guidance) }
        compose.onNodeWithText("Arrive at 12:05").assertExists()
        val wrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("the time and way left wrap at 200 % ($wrapped wrapped)", wrapped >= 10)
    }

    @Test
    fun theOfflineMapsPagesFactsNeverStartALineWithTheDot() {
        val none = {}
        show {
            OfflineMapsScreen(
                OfflineMapsState.Ready(emptyList()),
                onDownloadArea = none,
                onResume = {},
                onDelete = {},
                onBack = none,
                onPause = {},
                onShow = {},
                regions = RegionsUi(RegionFixtures.catalog, RegionFixtures.withChecking, NetworkKind.Unmetered, wifiOnly = true),
                regionActions = RegionActions(),
                messages = MutableSharedFlow(),
            )
        }
        val wrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("the regions' lines wrap at 200 % ($wrapped wrapped)", wrapped >= 100)
    }

    @Test
    fun thePlacePagesFactsNeverStartALineWithTheDot() {
        val uri = "https://www.openstreetmap.org/node/1"
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = uri,
                        name = "Kunsthaus",
                        point = GeoPoint(47.3701, 8.5481),
                        osm = OsmId(OsmType.Node, 1),
                        source = PlaceSource.Map,
                        category = "Museum",
                    ),
                card =
                    PlaceCardInfo(
                        id = "1",
                        uri = uri,
                        name = "Kunsthaus",
                        type = "Museum",
                        category = "tourism/museum",
                        address = "Heimplatz 1, 8001 Zürich",
                        lat = 47.3701,
                        lon = 8.5481,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = listOf(uri),
                        collections = 0,
                        facts = mapOf("opening_hours" to "Mo-Su 10:00-18:00"),
                    ),
                loading = emptySet(),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = "1.2 km",
                provider = LinkProvider.Google,
            )
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        show {
            Column {
                PlaceHeader(page, context, actions)
                PlaceSections(page, context, actions)
            }
        }
        val wrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("the header line and the address line wrap at 200 % ($wrapped wrapped)", wrapped >= 100)
        // The distance's number stays with its unit, now that "km ·" is held together as one word.
        assertTheNumberStaysWithItsUnit("1.2", startingWith = "Museum")
    }

    @Test
    fun thePlacePagesCoordinatesStayWholeAtLargeFont() {
        fun pageAt(
            lat: Double,
            lon: Double,
        ): PlacePageState =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/1",
                        name = "Brandenburger Tor",
                        point = GeoPoint(lat, lon),
                        osm = OsmId(OsmType.Node, 1),
                        source = PlaceSource.Map,
                        category = "Monument",
                    ),
                loading = emptySet(),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
                provider = null,
            )
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        var shownPage by mutableStateOf(pageAt(52.5163, 13.3777))
        var layoutDirection by mutableStateOf(LayoutDirection.Ltr)
        show {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                PlaceSections(shownPage, context, actions)
            }
        }

        fun assertCoordinatesNotBroken(
            expectedText: String,
            expectedLines: Set<String>,
            w: Int,
        ) {
            val layout = coordinatesLayout(expectedText)
            val drawn = layout.layoutInput.text.text
            for (line in 0 until layout.lineCount) {
                assertTrue("at $w dp '$expectedText' was ellipsized", !layout.isLineEllipsized(line))
                val part = drawn.substring(layout.getLineStart(line), layout.getLineEnd(line)).trimEnd()
                assertTrue(
                    "at $w dp '$expectedText' broke inside a coordinate: line ${line + 1} is '$part'",
                    part in expectedLines,
                )
            }
        }

        // Positive coordinates (Berlin): from 200 dp split screen to 412 dp phone, never "52.516" / "3,".
        for (w in 200..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            assertCoordinatesNotBroken("52.5163, 13.3777", setOf("52.5163, 13.3777", "52.5163,", "13.3777"), w)
        }
        // On a phone the decorative pin keeps the text indented and one line fits; at 200 dp the pin
        // drops so each coordinate keeps its whole width.
        val phoneCoordsLeft = bounds("52.5163, 13.3777").left
        assertEquals(1, layoutOf("52.5163, 13.3777").lineCount)
        compose.runOnUiThread { width = 200 }
        compose.waitForIdle()
        assertTrue("at 200 dp the pin drops", bounds("52.5163, 13.3777").left < phoneCoordsLeft)
        // Tapping copies the plain coordinates and keeps them unbroken while "Copied" shows in their place.
        compose.onNodeWithText("52.5163, 13.3777").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Copied").assertExists()
        assertCopiedInPlaceOf("52.5163, 13.3777")
        assertCoordinatesNotBroken("52.5163, 13.3777", setOf("52.5163, 13.3777", "52.5163,", "13.3777"), 200)

        // Negative longitude: switching places clears "Copied", and "-" never stays alone on line 1.
        compose.runOnUiThread { shownPage = pageAt(52.5163, -13.3777) }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Copied").fetchSemanticsNodes().size)
        for (w in 200..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            assertCoordinatesNotBroken(
                "52.5163, -13.3777",
                setOf("52.5163, -\u206013.3777", "52.5163,", "-\u206013.3777"),
                w,
            )
        }

        // Long negative coordinates (Sydney) at split-screen widths (280..412 dp), starting uncopied.
        compose.runOnUiThread { shownPage = pageAt(-33.86882, 151.20929) }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Copied").fetchSemanticsNodes().size)
        for (w in 280..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            assertCoordinatesNotBroken(
                "-33.86882, 151.20929",
                setOf("-\u206033.86882, 151.20929", "-\u206033.86882,", "151.20929"),
                w,
            )
        }
        // At 360 dp, tapping keeps the decorative pin steady (same coordinate start edge).
        compose.runOnUiThread { width = 360 }
        compose.waitForIdle()
        val sydneyBeforeTapLeft = bounds("-33.86882, 151.20929").left
        assertEquals("pin stays at 360 dp", phoneCoordsLeft, sydneyBeforeTapLeft, 0.5f)
        compose.onNodeWithText("-33.86882, 151.20929").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Copied").assertExists()
        assertEquals(
            "pin stays steady when Copied appears at 360 dp",
            sydneyBeforeTapLeft,
            coordinatesBounds("-33.86882, 151.20929").left,
            0.5f,
        )
        assertCoordinatesNotBroken(
            "-33.86882, 151.20929",
            setOf("-\u206033.86882, 151.20929", "-\u206033.86882,", "151.20929"),
            360,
        )
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        assertEquals(
            "-33.86882, 151.20929",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )

        // RTL layout: keeps coordinates whole at 200 dp and starts "Copied" at the coordinates' right edge.
        compose.runOnUiThread {
            layoutDirection = LayoutDirection.Rtl
            shownPage = pageAt(52.5163, 13.3777)
            width = 200
        }
        compose.waitForIdle()
        assertCoordinatesNotBroken("52.5163, 13.3777", setOf("52.5163, 13.3777", "52.5163,", "13.3777"), 200)
        compose.onNodeWithText("52.5163, 13.3777").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Copied").assertExists()
        assertCopiedInPlaceOf("52.5163, 13.3777", rtl = true)
        assertCoordinatesNotBroken("52.5163, 13.3777", setOf("52.5163, 13.3777", "52.5163,", "13.3777"), 200)
    }

    @Test
    fun thePlacePagesCoordinatesRowKeepsItsSizeWhileCopiedShows() {
        fun pageAt(
            lat: Double,
            lon: Double,
        ): PlacePageState =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/1",
                        name = "Opera House",
                        point = GeoPoint(lat, lon),
                        osm = OsmId(OsmType.Node, 1),
                        source = PlaceSource.Map,
                        category = "Theatre",
                    ),
                loading = emptySet(),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
                provider = null,
            )
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        var shownPage by mutableStateOf(pageAt(52.5163, 13.3777))
        show { PlaceSections(shownPage, context, actions) }

        // The row is the clickable node that merges the coordinates, and "Copied" alone once shown.
        fun rowBounds(coordinates: String) = compose.onNodeWithText(coordinates).fetchSemanticsNode().boundsInRoot

        fun copiedRow() = compose.onNode(hasClickAction() and hasText("Copied")).fetchSemanticsNode()

        fun assertSteadyAcrossTheTap(
            coordinates: String,
            widths: IntProgression,
        ) {
            for (w in widths) {
                compose.runOnUiThread { width = w }
                compose.waitForIdle()
                val row = rowBounds(coordinates)
                val coords = bounds(coordinates)
                val lines = layoutOf(coordinates).lineCount
                compose.onNodeWithText(coordinates).performClick()
                compose.waitForIdle()
                compose.onNodeWithText("Copied").assertExists()
                assertCopiedInPlaceOf(coordinates)
                assertEquals("at $w dp \"Copied\" keeps to one line", 1, layoutOf("Copied").lineCount)
                val copied = copiedRow()
                // TalkBack hears the mark alone, not the hidden coordinates again.
                assertEquals(
                    listOf("Coordinates copied"),
                    copied.config.getOrNull(SemanticsProperties.ContentDescription),
                )
                assertTrue(
                    "at $w dp TalkBack would read the hidden coordinates",
                    copied.config
                        .getOrNull(SemanticsProperties.Text)
                        .orEmpty()
                        .none { coordinates in it.text },
                )
                assertEquals("at $w dp the row's height stays when Copied shows", row.height, copied.boundsInRoot.height, 0.5f)
                assertEquals("at $w dp the coordinates stay put when Copied shows", coords, coordinatesBounds(coordinates))
                assertEquals("at $w dp the coordinates keep their lines when Copied shows", lines, coordinatesLayout(coordinates).lineCount)
                compose.mainClock.advanceTimeBy(2_500)
                compose.waitForIdle()
                assertEquals(0, compose.onAllNodesWithText("Copied").fetchSemanticsNodes().size)
                assertEquals("at $w dp the row's height stays when Copied goes", row.height, rowBounds(coordinates).height, 0.5f)
            }
        }

        // Berlin from a 200 dp split screen to a 412 dp phone, and Sydney's longer ones from 280 dp.
        assertSteadyAcrossTheTap("52.5163, 13.3777", 200..412 step 4)
        compose.runOnUiThread { shownPage = pageAt(-33.86882, 151.20929) }
        compose.waitForIdle()
        assertSteadyAcrossTheTap("-33.86882, 151.20929", 280..412 step 4)
        // Short coordinates: "Copied" is the longer word and must still fit in one line, also below
        // 200 dp, where beside the pin and the copy icon it would break "Copie" / "d".
        compose.runOnUiThread { shownPage = pageAt(0.0, 0.0) }
        compose.waitForIdle()
        assertSteadyAcrossTheTap("0, 0", 160..412 step 4)
        compose.runOnUiThread { shownPage = pageAt(51.0, 0.0) }
        compose.waitForIdle()
        assertSteadyAcrossTheTap("51, 0", 160..412 step 4)
    }

    /**
     * The "Look it up on" rows ("Search on Tripadvisor", "Search on Booking.com")
     * keep every word whole from a 200 dp split screen to a 412 dp phone: where a word would not fit
     * beside the row's icon, the icon steps aside, as the coordinates row's pin does. Where it fits, the
     * icon stays, and the rows of the section start at the same edge. A site name wider than the whole
     * row breaks after its dot ("Booking." / "com"), never between two letters.
     */
    @Test
    fun thePlacePagesLookUpRowsBreakNoWordInTheMiddle() {
        var shownPage by mutableStateOf(lookUpPage("Monument"))
        show { PlaceSections(shownPage, lookUpContext(), lookUpActions(LookUpSite.entries.toSet())) }
        val rows = listOf("Search on Tripadvisor", "Search on Google Maps")
        compose.runOnUiThread { width = 412 }
        compose.waitForIdle()
        val phoneLeft = bounds("Search on Google Maps").left

        assertLookUpRowsWhole(rows)
        // On a phone the icon stays beside each row; at 200 dp it steps aside for "Tripadvisor".
        assertEquals(phoneLeft, bounds("Search on Tripadvisor").left, 0.5f)
        compose.runOnUiThread { width = 200 }
        compose.waitForIdle()
        assertTrue("at 200 dp the search icon steps aside", bounds("Search on Tripadvisor").left < phoneLeft)

        compose.runOnUiThread { shownPage = lookUpPage("tourism/hotel") }
        compose.waitForIdle()
        assertLookUpRowsWhole(listOf("Search on Booking.com") + rows)
        assertBookingBreaksAfterItsDotAndReadsWhole()
    }

    /**
     * A hotel with only Booking.com switched on in Settings: its one row decides alone whether the
     * icon steps aside, from its parts "Booking." and "com", not from the whole name. With Tripadvisor
     * beside it, "Tripadvisor" moves the icon anyway, so only this page shows it.
     */
    @Test
    fun aLoneBookingRowBreaksNoWordInTheMiddle() {
        show { PlaceSections(lookUpPage("tourism/hotel"), lookUpContext(), lookUpActions(setOf(LookUpSite.BookingCom))) }
        compose.onAllNodesWithText("Search on Tripadvisor").assertCountEquals(0)
        compose.onAllNodesWithText("Search on Google Maps").assertCountEquals(0)
        compose.runOnUiThread { width = 412 }
        compose.waitForIdle()
        val phoneLeft = bounds("Search on Booking.com").left

        // "Search", "on", "Booking." and "com" each fit beside the icon from 200 dp, so it stays at every
        // width, also where the whole "Booking.com" fits the row but not beside the icon.
        assertLookUpRowsWhole(listOf("Search on Booking.com"), iconStaysAt = phoneLeft)
        assertBookingBreaksAfterItsDotAndReadsWhole()
    }

    /** A page "Look it up on" offers links for: a sight, or a hotel with [category] "tourism/hotel". */
    private fun lookUpPage(category: String): PlacePageState =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/3",
                    name = "Hotel Adlon",
                    point = GeoPoint(52.5163, 13.3777),
                    osm = OsmId(OsmType.Node, 3),
                    source = PlaceSource.Map,
                    category = category,
                ),
            loading = emptySet(),
        )

    private fun lookUpContext() =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
            provider = null,
        )

    /** The place page's actions with the "Look it up on" [sites] switched on in Settings. */
    private fun lookUpActions(sites: Set<LookUpSite>) =
        PlacePageActions(
            onClose = {},
            onShare = null,
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            lookUpSites = sites,
        )

    /**
     * From 200 to 412 dp in 2 dp steps no line of [texts] ends inside a word, and the rows of the
     * section start at the same edge (the section decides once), at [iconStaysAt] when given: the
     * left edge of a row whose icon stays beside it.
     */
    private fun assertLookUpRowsWhole(
        texts: List<String>,
        iconStaysAt: Float? = null,
    ) {
        for (w in 200..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            for (row in texts) {
                val layout = layoutOf(row)
                // The drawn text: a site name's dot may carry a break ("Booking.\u200Bcom").
                val drawn = layout.layoutInput.text.text
                for (line in 0 until layout.lineCount - 1) {
                    val start = layout.getLineStart(line)
                    val end = layout.getLineEnd(line)
                    assertTrue(
                        "at $w dp '$row' breaks inside a word: '${drawn.substring(start, end)}' / " +
                            "'${drawn.substring(end, layout.getLineEnd(line + 1))}'",
                        !drawn[end - 1].isLetterOrDigit() || !drawn[end].isLetterOrDigit(),
                    )
                }
            }
            val lefts = texts.map { bounds(it).left }
            assertTrue("at $w dp the rows do not line up: $lefts", lefts.all { kotlin.math.abs(it - lefts.first()) < 0.5f })
            if (iconStaysAt != null) assertEquals("at $w dp the icon steps aside", iconStaysAt, lefts.first(), 0.5f)
        }
    }

    /** At 200 dp "Booking.com" is wider than the row: it breaks after its dot, and TalkBack still reads it whole. */
    private fun assertBookingBreaksAfterItsDotAndReadsWhole() {
        compose.runOnUiThread { width = 200 }
        compose.waitForIdle()
        val booking = layoutOf("Search on Booking.com")
        val lines =
            (0 until booking.lineCount).map {
                booking.layoutInput.text.text.substring(
                    booking.getLineStart(it),
                    booking.getLineEnd(it),
                )
            }
        assertTrue(
            "at 200 dp 'Booking.com' breaks after its dot: $lines",
            lines.zipWithNext().any { (a, b) -> a.endsWith("Booking.\u200B") && b.startsWith("com") },
        )
        val row =
            compose
                .onNodeWithText("Search on Booking.com")
                .assertHasClickAction()
                .fetchSemanticsNode()
                .config
        assertEquals(listOf("Search on Booking.com"), row[SemanticsProperties.Text].map { it.text })
        assertEquals("Search on Booking.com", row[SemanticsActions.OnClick].label)
    }

    /** A place page for an OSM node with [facts] on its card, as [thePlacePagesFactsNeverStartALineWithTheDot] shows it. */
    private fun showOsmPlacePage(
        name: String,
        type: String,
        category: String,
        facts: Map<String, String>,
        chargerStatus: LiveChargerStatus? = null,
    ) {
        val uri = "https://www.openstreetmap.org/node/2"
        val point = GeoPoint(52.5163, 13.3777)
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = uri,
                        name = name,
                        point = point,
                        osm = OsmId(OsmType.Node, 2),
                        source = PlaceSource.Map,
                        category = type,
                    ),
                card =
                    PlaceCardInfo(
                        id = "2",
                        uri = uri,
                        name = name,
                        type = type,
                        category = category,
                        address = null,
                        lat = point.lat,
                        lon = point.lon,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = listOf(uri),
                        collections = 0,
                        facts = facts,
                    ),
                loading = emptySet(),
                chargerStatus = chargerStatus,
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
                provider = LinkProvider.Google,
            )
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        show { PlaceSections(page, context, actions) }
    }

    @Test
    fun aChargersPlugsKeepTheirPowerWithItsUnit() {
        showOsmPlacePage(
            name = "Ladepark",
            type = "Charging station",
            category = "amenity/charging_station",
            facts =
                mapOf(
                    "amenity" to "charging_station",
                    "socket:type2_combo" to "2",
                    "socket:type2_combo:output" to "150 kW",
                    "socket:type2" to "4",
                    "socket:type2:output" to "22 kW",
                ),
        )
        compose.onNodeWithText("2× CCS", substring = true).assertExists()
        // "2× CCS 150 kW · 4× Type 2 22 kW": never "150" over "kW", while "Type 2" may still break.
        val wrapped = assertTheNumberStaysWithItsUnit("150", startingWith = "2× CCS")
        assertTrue("the plug row wraps at 200 % ($wrapped wrapped)", wrapped > 0)
        assertTheNumberStaysWithItsUnit("22", startingWith = "2× CCS")
    }

    @Test
    fun aChargersLiveAvailabilityKeepsItsPowerWithItsUnit() {
        showOsmPlacePage(
            name = "Laadplein",
            type = "Charging station",
            category = "amenity/charging_station",
            facts = mapOf("amenity" to "charging_station"),
            chargerStatus =
                LiveChargerStatus(
                    stationId = "ev3",
                    point = GeoPoint(52.5163, 13.3777),
                    connectors = listOf(ChargerConnectorAvailability("chademo", "CCS, CHAdeMO", 4, 2, 150.0)),
                    fetchedAtMs = 1_795_600_000_000L,
                ),
        )
        compose.onNodeWithText("Live availability").assertExists()
        // "CCS, CHAdeMO 150 kW" beside or above "2 of 4 available": never "150" over "kW".
        val wrapped = assertTheNumberStaysWithItsUnit("150", startingWith = "CCS, CHAdeMO")
        assertTrue("the live plug label wraps at 200 % ($wrapped wrapped)", wrapped > 0)
    }

    @Test
    fun aChargersLiveAvailabilityBreaksNoPlugNameInTheMiddle() {
        showOsmPlacePage(
            name = "Laadplein",
            type = "Charging station",
            category = "amenity/charging_station",
            facts = mapOf("amenity" to "charging_station"),
            chargerStatus =
                LiveChargerStatus(
                    stationId = "ev3",
                    point = GeoPoint(52.5163, 13.3777),
                    connectors =
                        listOf(
                            ChargerConnectorAvailability("chademo", "CCS, CHAdeMO", 4, 2, 150.0),
                            ChargerConnectorAvailability("type2", "Type 2", 6, 0, 22.0),
                        ),
                    fetchedAtMs = 1_795_600_000_000L,
                ),
        )
        compose.onNodeWithText("Live availability").assertExists()
        // From a 200 dp split screen at 200 %: "CHAdeMO" never as "CHAde" / "MO". Where it would
        // not fit beside the bolt, the rows drop it (the section's title says what they are).
        for (w in 200..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            // The page's coordinates row is not part of the section.
            assertNoWordBreaksInTheMiddle(w, except = setOf("52.5163, 13.3777"))
        }
        val labelLeft = { text: String ->
            compose
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.left
        }
        // Both rows together: with or without the bolt, their labels start at the same place.
        compose.runOnUiThread { width = 200 }
        compose.waitForIdle()
        assertEquals(labelLeft("CCS, CHAdeMO 150\u00A0kW"), labelLeft("Type 2 22\u00A0kW"), 0.5f)
        val narrowLeft = labelLeft("Type 2 22\u00A0kW")
        compose.runOnUiThread { width = 412 }
        compose.waitForIdle()
        assertEquals(labelLeft("CCS, CHAdeMO 150\u00A0kW"), labelLeft("Type 2 22\u00A0kW"), 0.5f)
        assertTrue("on a phone the bolt stands before the labels", labelLeft("Type 2 22\u00A0kW") > narrowLeft)
    }

    @Test
    fun aType2OnlyChargersLiveAvailabilityBreaksNoWordInTheMiddle() {
        showOsmPlacePage(
            name = "Laadpaal",
            type = "Charging station",
            category = "amenity/charging_station",
            facts = mapOf("amenity" to "charging_station"),
            chargerStatus =
                LiveChargerStatus(
                    stationId = "ev-type2",
                    point = GeoPoint(52.5163, 13.3777),
                    connectors = listOf(ChargerConnectorAvailability("type2", "Type 2", 6, 2, 22.0)),
                    fetchedAtMs = 1_795_600_000_000L,
                ),
        )
        compose.onNodeWithText("Live availability").assertExists()
        compose.onNodeWithText("2 of 6 available").assertExists()
        // At narrow split-screen widths and 200 % font on a Type 2-only charger, "available" needs
        // the bolt's width too; measuring only plug labels left the bolt in place and broke "available".
        for (w in 180..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            // The page's coordinates row is not part of the section.
            assertNoWordBreaksInTheMiddle(w, except = setOf("52.5163, 13.3777"))
            assertWhole("Type 2 22\u00A0kW", w)
            assertWhole("2 of 6 available", w)
        }
        val labelLeft = { text: String ->
            compose
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.left
        }
        compose.runOnUiThread { width = 180 }
        compose.waitForIdle()
        val narrowLeft = labelLeft("Type 2 22\u00A0kW")
        compose.runOnUiThread { width = 412 }
        compose.waitForIdle()
        assertTrue("on a phone the bolt stands before the label", labelLeft("Type 2 22\u00A0kW") > narrowLeft)
    }

    @Test
    fun aCampsitesVehicleLimitsKeepTheirUnits() {
        showOsmPlacePage(
            name = "Stellplatz am See",
            type = "Campsite",
            category = "tourism/camp_site",
            facts = mapOf("tourism" to "camp_site", "maxlength" to "8.5", "maxheight" to "3.5"),
        )
        compose.onNodeWithText("Max length", substring = true).assertExists()
        // "Max length 8.5 m" and "Max height 3.5 m": never "8.5" over "m".
        val wrapped =
            assertTheNumberStaysWithItsUnit("8.5", startingWith = "Max length") +
                assertTheNumberStaysWithItsUnit("3.5", startingWith = "Max height")
        assertTrue("the size limits wrap at 200 % ($wrapped wrapped)", wrapped > 0)
    }

    /**
     * Luzern to Zürich HB with a missed connection and a walk in Zug, its trip page open; with
     * [stopWithoutATime], the S5 also calls at Kilchberg, for which the timetable gives no time; with
     * [swissOccupancy], the occupancy came from opentransportdata.swiss, which the list then credits; the
     * trip takes [tripSeconds].
     */
    private fun missedConnectionTrip(
        stopWithoutATime: Boolean = false,
        s5RunOpen: Boolean = false,
        tripPageOpen: Boolean = true,
        swissOccupancy: Boolean = false,
        tripSeconds: Long = 2760,
    ): DirectionsUi {
        val luzern = GeoPoint(47.0502, 8.3093)
        val zug = GeoPoint(47.1744, 8.5155)
        val zurich = GeoPoint(47.3769, 8.5417)

        fun stop(
            name: String,
            point: GeoPoint,
            track: String?,
            at: String,
        ) = TransitStopPoint(
            name,
            point,
            track = track,
            time = Instant.parse(at),
            scheduledTime = Instant.parse(at),
            timeZoneId = "Europe/Zurich",
        )

        fun leg(
            mode: TransitLegMode,
            line: String?,
            from: TransitStopPoint,
            to: TransitStopPoint,
            seconds: Long,
        ) = TransitLeg(
            mode = mode,
            routeShortName = line,
            routeLongName = null,
            routeColorHex = null,
            routeTextColorHex = null,
            headsign = to.name.takeIf { line != null },
            agencyName = "SBB".takeIf { line != null },
            from = from,
            to = to,
            durationSeconds = seconds,
            distanceMeters = if (line == null) 180.0 else null,
            points = listOfNotNull(from.point, to.point),
            intermediateStops = emptyList(),
            realTime = false,
            cancelled = false,
            tripId = line?.let { "trip-$it" },
        )
        // Arrives in Zug at 21:32 and the S5 leaves at 21:30: a missed connection with a walk between.
        val ir70 =
            leg(
                TransitLegMode.RegionalRail,
                "IR70",
                // Two minutes late, so the time above the stop carries its "+2".
                stop("Luzern", luzern, "5", "2026-12-25T20:09:00Z").copy(time = Instant.parse("2026-12-25T20:11:00Z")),
                stop("Zug", zug, "4", "2026-12-25T20:32:00Z"),
                1380,
            )
        val walk =
            leg(
                TransitLegMode.Walk,
                null,
                stop("Zug", zug, null, "2026-12-25T20:32:00Z"),
                stop("Zug Bahnhofplatz", zug, null, "2026-12-25T20:35:00Z"),
                180,
            )
        val s5 =
            leg(
                TransitLegMode.Subway,
                "S5",
                stop("Zug Bahnhofplatz", zug, "1", "2026-12-25T20:30:00Z"),
                stop("Zürich HB", zurich, "41", "2026-12-25T20:55:00Z"),
                1500,
            ).copy(
                // Stands in Thalwil from 21:45 to 21:46: one time range above the stop.
                intermediateStops =
                    listOf(
                        stop("Thalwil", GeoPoint(47.2914, 8.5640), "2", "2026-12-25T20:46:00Z").copy(
                            arrivalTime = Instant.parse("2026-12-25T20:45:00Z"),
                            scheduledArrivalTime = Instant.parse("2026-12-25T20:45:00Z"),
                        ),
                    ) +
                        listOfNotNull(
                            TransitStopPoint("Kilchberg", GeoPoint(47.3236, 8.5466), timeZoneId = "Europe/Zurich")
                                .takeIf { stopWithoutATime },
                        ),
            )
        val trip =
            TransitItinerary(
                id = "missed",
                startTime = Instant.parse("2026-12-25T20:09:00Z"),
                endTime = Instant.parse("2026-12-25T20:09:00Z") + tripSeconds.seconds,
                durationSeconds = tripSeconds,
                transfers = 1,
                legs = listOf(ir70, walk, s5),
            )
        val later = trip.copy(id = "later", startTime = Instant.parse("2026-12-25T20:35:00Z"))
        val plan = TransitPlan(listOf(trip, later), server = "https://api.transitous.org", enrichedBySwiss = swissOccupancy)
        return DirectionsUi(
            directions =
                Directions(
                    RouteFixtures.place.uri,
                    RouteFixtures.kunsthaus,
                    TravelMode.Transit,
                    RouteFixtures.hb,
                    RouteStatus.TransitFound(
                        plan,
                        selectedIndex = 0,
                        tripPageOpen = tripPageOpen,
                        // The S5's whole run, from Zug Bahnhofplatz on, as its line page shows it.
                        tripRun =
                            if (s5RunOpen) {
                                TransitRunState.Found(
                                    s5,
                                    "trip-S5",
                                    TransitTripRun("trip-S5", trip.copy(id = "trip-S5", legs = listOf(s5)), plan.server),
                                )
                            } else {
                                null
                            },
                    ),
                ),
            onMode = {},
            onStep = {},
            onClose = {},
            onSwap = {},
            onRetry = {},
            onOpenSettings = {},
            transitNow = Instant.parse("2026-12-25T20:00:00Z"),
        )
    }

    @Test
    fun aTransitTripsAndTheCameraWarningsFactsNeverStartALineWithTheDot() {
        val ui = missedConnectionTrip()
        show {
            Column {
                CameraWarningStrip(
                    CameraWarning("cam:SpeedAndRedLight:100", CameraKind.SpeedAndRedLight, metersAhead = 350.0, maxSpeed = 50),
                )
                RouteScreen(ui, stop = SheetStop.Full)
            }
        }
        compose.onNodeWithText("next leaves 21:30", substring = true).assertExists()
        val wrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("the missed connection and the camera warning wrap at 200 % ($wrapped wrapped)", wrapped >= 100)
        // Once "camera ·" holds together, the distance after it keeps its unit: never "· 350" over "m".
        assertTheNumberStaysWithItsUnit("350", startingWith = "Speed and red light camera")
    }

    /**
     * Every shown text of the trip page: no line breaks inside a word ("Miss/ed", "connecti/on",
     * "Non-sto/p"). [except] are texts outside it that this does not cover.
     */
    private fun assertNoWordBreaksInTheMiddle(
        w: Int,
        except: Set<String>,
    ) {
        val texts =
            SemanticsMatcher("has a text") { node ->
                node.config
                    .getOrNull(SemanticsProperties.Text)
                    .orEmpty()
                    .any { it.text.isNotEmpty() && it.text !in except }
            }
        for (node in compose.onAllNodes(texts, useUnmergedTree = true).fetchSemanticsNodes()) {
            val results = mutableListOf<TextLayoutResult>()
            node.config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
                ?.action
                ?.invoke(results) ?: continue
            val layout = results.singleOrNull() ?: continue
            val text = layout.layoutInput.text.text
            for (line in 0 until layout.lineCount - 1) {
                if (layout.isLineEllipsized(line)) continue
                val end = layout.getLineEnd(line)
                assertTrue(
                    "at $w dp '$text' breaks inside a word: '${text.substring(layout.getLineStart(line), end)}' / " +
                        "'${text.substring(end, layout.getLineEnd(line + 1))}'",
                    text.getOrNull(end - 1)?.isLetterOrDigit() != true || text.getOrNull(end)?.isLetterOrDigit() != true,
                )
            }
        }
    }

    @Test
    fun aNarrowTripPageAtLargeFontBreaksNoWordInTheMiddle() {
        val ui = missedConnectionTrip()
        show { RouteScreen(ui, stop = SheetStop.Full) }
        compose.onNodeWithText("next leaves 21:30", substring = true).assertExists()
        // From a 238 dp split screen at 200 %: the times go above the stop names there, so the
        // missed connection, "23 min · Non-stop" and the stops keep their words whole.
        for (w in 238..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            // The destination field above the trip page is not part of it.
            assertNoWordBreaksInTheMiddle(w, except = setOf("Kunsthaus Zürich"))
        }
        // On a phone the time stands beside its stop; at 238 dp above it, with its delay.
        assertTrue("at 412 dp 21:09 is beside Luzern", top("21:09") < bottom("Luzern") && bottom("21:09") > top("Luzern"))
        compose.runOnUiThread { width = 238 }
        compose.waitForIdle()
        assertTrue("at 238 dp 21:09 is above Luzern", bottom("21:09") <= top("Luzern"))
        compose.onNodeWithText("+2", useUnmergedTree = true).assertExists()
        // An intermediate stop's arrival and departure read as one range above it.
        compose.onNodeWithText("1 stop", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("21:45\u201321:46", useUnmergedTree = true).assertExists()
        assertNoWordBreaksInTheMiddle(238, except = setOf("Kunsthaus Zürich"))
        // The time is the button that shows its stop on the map.
        compose
            .onNode(
                hasText("21:09") and
                    SemanticsMatcher("shows Luzern on the map") {
                        it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show Luzern on map"
                    },
            ).assertHasClickAction()
    }

    @Test
    fun aNarrowTripPagesStopWithoutATimeKeepsAFullSizeMapButton() {
        show { RouteScreen(missedConnectionTrip(stopWithoutATime = true), stop = SheetStop.Full) }
        compose.onNodeWithText("2 stops", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        val showKilchberg =
            SemanticsMatcher("shows Kilchberg on the map") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show Kilchberg on map"
            }
        for (w in listOf(238, 280, 412)) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            // Without a time above it, the line's dot is the button: never narrower than a finger.
            val button = compose.onNode(showKilchberg).fetchSemanticsNode().boundsInRoot
            val dp = compose.density.density
            assertTrue("at $w dp the map button of Kilchberg is ${button.width / dp} dp wide", button.width / dp >= 47.5f)
            assertTrue("at $w dp it is ${button.height / dp} dp high", button.height / dp >= 47.5f)
            // It shows the stop on the map; its name still opens the stop.
            compose.onNode(showKilchberg).assertHasClickAction()
            compose
                .onNode(
                    SemanticsMatcher("opens Kilchberg") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open Kilchberg" },
                ).assertHasClickAction()
            // The line passes Kilchberg where it passes Thalwil: only the name moves in.
            assertEquals(
                "at $w dp the line at Kilchberg",
                trackLeft("transit-track-2-mid-0"),
                trackLeft("transit-track-2-mid-1"),
                0.5f,
            )
        }
    }

    @Test
    fun aTripsWalkKeepsItsDistanceWhole() {
        show { RouteScreen(missedConnectionTrip(), stop = SheetStop.Full) }
        compose.onNodeWithText("next leaves 21:30", substring = true).assertExists()
        // The missed connection's "Walk 3 min (180 m)": never "(180" over "m)".
        assertTheNumberStaysWithItsUnit("180")
    }

    @Test
    fun aTripListsTimesKeepTheirUnits() {
        // The trip list: each card's "1 h 5 min · 1 change" never leaves "1" over "change" or "5" over "min".
        show { RouteScreen(missedConnectionTrip(tripPageOpen = false, tripSeconds = 3900), stop = SheetStop.Full) }
        compose.onAllNodesWithText("change", substring = true, useUnmergedTree = true).onFirst().assertExists()
        val inTheList = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("the trip cards' times wrap at 200 % ($inTheList wrapped)", inTheList >= 10)
    }

    @Test
    fun aTripPagesTimesKeepTheirUnits() {
        // Its header's "46 min · 1 change", each ride's "23 min · Non-stop", the walk and the change.
        show { RouteScreen(missedConnectionTrip(), stop = SheetStop.Full) }
        compose.onNodeWithText("next leaves 21:30", substring = true).assertExists()
        val onThePage = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("the trip page's times wrap at 200 % ($onThePage wrapped)", onThePage >= 10)
    }

    @Test
    fun aTransitTripRunsSummaryKeepsItsStopCountWithItsUnit() {
        // TransitTripRunView summary: "3 stops · Verkehrsbetriebe Zürich" must keep "3" and "stops" together on wrap.
        val base = missedConnectionTrip(s5RunOpen = true)
        val found = base.directions.status as RouteStatus.TransitFound
        val runFound = found.tripRun as TransitRunState.Found
        val longAgencyLeg = runFound.leg.copy(agencyName = "Verkehrsbetriebe Zürich")
        val ui =
            base.copy(
                directions =
                    base.directions.copy(
                        status =
                            found.copy(
                                tripRun =
                                    runFound.copy(
                                        leg = longAgencyLeg,
                                        run = runFound.run.copy(itinerary = runFound.run.itinerary.copy(legs = listOf(longAgencyLeg))),
                                    ),
                            ),
                    ),
            )
        show { RouteScreen(ui, stop = SheetStop.Full) }
        compose.onNodeWithText("3\u00A0stops", substring = true, useUnmergedTree = true).assertExists()
        val wrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("the trip run summary wraps at 200 % ($wrapped wrapped)", wrapped >= 10)
    }

    @Test
    fun aTransitLinesStopCountKeepsItsNumber() {
        // A tapped line's "SBB CFF FFS · 2 stops in view": never "· 2" over "stops in view".
        val stops =
            listOf("Zürich HB" to GeoPoint(47.378, 8.540), "Thalwil" to GeoPoint(47.291, 8.565)).mapIndexed { i, (name, at) ->
                TransitVectorStop(OsmId(OsmType.Node, 10L + i), name, "train", TransitLegMode.Rail, at, 1, null, setOf(101L))
            }
        val route =
            TappedTransitRoute(
                relId = 101L,
                modeRaw = "train",
                mode = TransitLegMode.Rail,
                ref = "S2",
                refs = listOf("S2"),
                colourHex = "#0066CC",
                name = "S-Bahn S2",
                from = "Zürich HB",
                to = "Ziegelbrücke",
                operatorName = "SBB CFF FFS",
                corridorRoutes = emptyList(),
            )
        val details = TransitVectorRouteDetails(segments = listOf(stops.map { it.point }), stops = stops)
        show {
            TransitVectorRouteBody(route, details, null, onSelectCorridorRoute = {}, onFocusStop = {}, onOpenOsmRelation = {})
        }
        compose.onNodeWithText("stops in view", substring = true, useUnmergedTree = true).assertExists()
        val wrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("the line's stop count wraps at 200 % ($wrapped wrapped)", wrapped >= 10)
    }

    @Test
    fun theRoutesPagesFactsKeepTheirNumbersAndUnits() {
        // You -> Routes: "On foot · 1.4 km · 1 h 5 min · 3 stops" and "Track · 12.3 km · … · 2 waypoints".
        val line = listOf(GeoPoint(47.37, 8.54), GeoPoint(47.35, 8.49))
        val routes =
            listOf(
                SavedRoute(
                    "1",
                    "To Kunsthaus",
                    SavedRouteKind.Planned,
                    TravelMode.Walk,
                    meters = 1400.0,
                    seconds = 3900.0,
                    waypointsCount = 3,
                ),
                SavedRoute(
                    "2",
                    "Uetliberg",
                    SavedRouteKind.Track,
                    meters = 12_300.0,
                    seconds = 5700.0,
                    climbUpMeters = 468.0,
                    climbDownMeters = 7.0,
                    waypointsCount = 2,
                    previewLines = listOf(line),
                ),
            )
        show { SavedRoutesScreen(routes, onBack = {}, onOpen = {}, onRename = { _, _ -> }, onDelete = {}) }
        compose.onNodeWithText("waypoints", substring = true, useUnmergedTree = true).assertExists()
        val wrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("the routes' facts wrap at 200 % ($wrapped wrapped)", wrapped >= 10)
    }

    @Test
    fun anOpenTracksFactsKeepTheirNumbersAndUnits() {
        // The track card's "Track · 12.3 km in 2 parts · 1 h 35 min · … · 2 waypoints".
        val track =
            Track(
                "Uetliberg",
                listOf(
                    listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914)),
                    listOf(GeoPoint(47.3497, 8.4914), GeoPoint(47.3000, 8.4500)),
                ),
                waypoints = listOf(Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914)), Waypoint("Felsenegg", GeoPoint(47.31, 8.46))),
                duration = 5700.seconds,
            )
        show { TrackPanel(OpenTrack(track, title = "Uetliberg", openedAt = 1), onClose = {}) }
        compose.onNodeWithText("waypoints", substring = true, useUnmergedTree = true).assertExists()
        val wrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("the track's facts wrap at 200 % ($wrapped wrapped)", wrapped >= 10)
    }

    @Test
    fun aNarrowVehicleRunAtLargeFontBreaksNoWordInTheMiddle() {
        show { RouteScreen(missedConnectionTrip(s5RunOpen = true), stop = SheetStop.Full) }
        compose.onNodeWithText("Thalwil", useUnmergedTree = true).assertExists()
        // As on the trip page: below about 330 dp at 200 % the times go above the stops, so
        // "Zug Bahnhofplatz" never reads "Bahnhofpla" / "tz" beside a time column.
        for (w in 238..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            assertNoWordBreaksInTheMiddle(w, except = setOf("Kunsthaus Zürich"))
            // Nor cut short to "Zug Bahnhofpl…" by its two lines.
            for (stop in listOf("Zug Bahnhofplatz", "Thalwil", "Zürich HB")) assertWhole(stop, w)
        }
        assertTrue(
            "at 412 dp 21:30 is beside Zug Bahnhofplatz",
            top("21:30") < bottom("Zug Bahnhofplatz") && bottom("21:30") > top("Zug Bahnhofplatz"),
        )
        compose.runOnUiThread { width = 280 }
        compose.waitForIdle()
        assertTrue("at 280 dp 21:30 is above Zug Bahnhofplatz", bottom("21:30") <= top("Zug Bahnhofplatz"))
        // The time is the button that shows its stop on the map, and the line passes every stop alike.
        compose
            .onNode(
                hasText("21:30") and
                    SemanticsMatcher("shows Zug Bahnhofplatz on the map") {
                        it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show Zug Bahnhofplatz on map"
                    },
            ).assertHasClickAction()
        assertEquals("at 280 dp the line", trackLeft("transit-run-track-0"), trackLeft("transit-run-track-1"), 0.5f)
    }

    @Test
    fun theTripListsCreditsBreakOnlyBetweenWordsAndAfterADot() {
        show { RouteScreen(missedConnectionTrip(tripPageOpen = false, swissOccupancy = true), stop = SheetStop.Full) }
        val credits = listOf("Timetable: Transitous sources", "Occupancy: opentransportdata.swiss")
        for (w in 238..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            for (credit in credits) {
                // "opentransportdata.s" / "wiss" at 280 dp before: a host name breaks only after its dot,
                // unless a piece (up to a space or the break after a dot) is wider than a whole line, as
                // "opentransportdata." is below about 270 dp.
                val layout = layoutOf(credit)
                val shown = layout.layoutInput.text.text
                for (line in 0 until layout.lineCount - 1) {
                    val end = layout.getLineEnd(line)
                    val pieceStart =
                        (end - 1 downTo 0).firstOrNull { shown[it] == ' ' || shown[it] == '\u200B' || shown[it] == '.' }?.plus(1) ?: 0
                    if (pieceStart == layout.getLineStart(line)) continue
                    assertTrue(
                        "at $w dp '$credit' breaks inside a word: '${shown.substring(layout.getLineStart(line), end)}' / " +
                            "'${shown.substring(end, layout.getLineEnd(line + 1))}'",
                        shown.getOrNull(end - 1)?.isLetterOrDigit() != true || shown.getOrNull(end)?.isLetterOrDigit() != true,
                    )
                }
            }
        }
        // TalkBack reads the credit as written, and it still opens its page.
        for (credit in credits) compose.onNodeWithText(credit).assertHasClickAction()
    }

    @Test
    fun theSearchResultsAndRecentsFactsNeverStartALineWithTheDotAndKeepUnits() {
        val origin = GeoPoint(47.3701, 8.5481)
        val nearby = GeoPoint(47.3809, 8.5481) // ~1.2 km
        val fuelMeta =
            FuelCountryMeta(
                country = "ch",
                sourceName = "Test",
                sourceUrl = "https://example.invalid/",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = 1_795_608_000L,
                file = "ch.json.gz",
            )
        val fuelPrices =
            FuelStationPrices(
                FuelStation(
                    "s1",
                    "ch",
                    nearby.lat,
                    nearby.lon,
                    brand = "Shell",
                    prices =
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 1.589),
                            FuelPriceEntry(FuelGrade.Petrol95, 1.679),
                        ),
                ),
                fuelMeta,
            )
        val charger =
            LiveChargerStatus(
                stationId = "ev1",
                point = nearby,
                operator = "Ionity",
                connectors = listOf(ChargerConnectorAvailability("type2_combo", "CCS", 6, 3, 180.0)),
                fetchedAtMs = 1_795_500_000_000L,
            )
        val clock = PlaceClock(Instant.fromEpochSeconds(1_795_608_000L), TimeZone.UTC)
        val museum =
            SearchResult(
                PlaceRef("https://osm.org/node/1", "Kunsthaus", nearby, OsmId(OsmType.Node, 1), PlaceSource.Photon, category = "Museum"),
                openingHours = "Mo-Su 10:00-18:00",
            )
        val station =
            SearchResult(
                PlaceRef(
                    "https://osm.org/node/2",
                    "Shell",
                    nearby,
                    OsmId(OsmType.Node, 2),
                    PlaceSource.Photon,
                    category = "Petrol station",
                ),
                kind = PlaceKind.Fuel,
                fuelPrices = fuelPrices,
            )
        val ev =
            SearchResult(
                PlaceRef(
                    "https://osm.org/node/3",
                    "Ionity",
                    nearby,
                    OsmId(OsmType.Node, 3),
                    PlaceSource.Photon,
                    category = "Charging station",
                ),
                kind = PlaceKind.Fuel,
                chargerStatus = charger,
                osmDetails = OsmDetails.from(mapOf("socket:type2_combo" to "6", "operator" to "Ionity", "fee" to "no")),
            )
        val motorhome =
            SearchResult(
                PlaceRef("https://osm.org/node/4", "Donaubad", nearby, OsmId(OsmType.Node, 4), PlaceSource.Map, category = "Caravan site"),
                kind = PlaceKind.CaravanSite,
                osmDetails =
                    OsmDetails.from(
                        mapOf(
                            "tourism" to "caravan_site",
                            "motorhome" to "yes",
                            "caravans" to "no",
                            "maxlength" to "8.5",
                        ),
                    ),
            )
        val recents =
            listOf(
                RecentSearch("kunsthaus", museum.place),
                RecentSearch("shell", station.place),
            )
        var showResults by mutableStateOf(true)
        show {
            val state =
                if (showResults) {
                    SearchState(
                        mode = SearchMode.Results,
                        query = "test",
                        resultsQuery = "test",
                        results = listOf(museum, station, ev, motorhome),
                        photon = SourceState.Answered,
                        pinakes = SourceState.Answered,
                    )
                } else {
                    SearchState(mode = SearchMode.Editing, query = "")
                }
            SearchList(state, recents = recents, userLocation = origin, actions = SearchActions(), now = clock)
        }
        val resultsWrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        val resultUnitsWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("search result facts wrap at 200 % ($resultsWrapped wrapped)", resultsWrapped >= 50)
        assertTrue("search result units wrap at 200 % ($resultUnitsWrapped wrapped)", resultUnitsWrapped >= 10)
        compose.runOnUiThread { showResults = false }
        compose.waitForIdle()
        val recentsWrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        val recentUnitsWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("recent facts wrap at 200 % ($recentsWrapped wrapped)", recentsWrapped >= 10)
        assertTrue("recent units wrap at 200 % ($recentUnitsWrapped wrapped)", recentUnitsWrapped >= 10)
    }

    @Test
    fun theOvernightSpotCardAndGuidedPlaceCardFactsNeverStartALineWithTheDotAndKeepUnits() {
        val clock = PlaceClock(Instant.fromEpochSeconds(1_795_608_000L), TimeZone.UTC)
        val origin = GeoPoint(48.400, 9.980)
        val nearby = GeoPoint(48.412, 9.995)
        val spotPlace =
            PlaceRef(
                uri = "https://osm.org/node/501",
                name = "Donaubad",
                point = nearby,
                osm = OsmId(OsmType.Node, 501L),
                source = PlaceSource.Map,
                category = "Caravan site",
            )
        val spot =
            SearchResult(
                place = spotPlace,
                kind = PlaceKind.CaravanSite,
                openingHours = "Mo-Su 06:00-22:00",
                osmDetails =
                    OsmDetails.from(
                        mapOf(
                            "tourism" to "caravan_site",
                            "fee" to "yes",
                            "charge" to "15 kr night",
                            "maxlength" to "8.5",
                            "maxheight" to "3.4",
                        ),
                    ),
            )
        val overnightState =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                overnightView = true,
                listsStaySpots = true,
                results = listOf(spot),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        val guidedPlace =
            PlaceRef(
                uri = "https://osm.org/node/502",
                name = "Café Kunsthaus",
                point = nearby,
                osm = OsmId(OsmType.Node, 502L),
                source = PlaceSource.Map,
                category = "Café",
                address = "Napfgasse 4, 8001 Zürich",
            )
        var showGuidedCard by mutableStateOf(false)
        show {
            if (showGuidedCard) {
                GuidedPlaceCard(
                    place =
                        GuidedPlaceCardUi(
                            name = guidedPlace.title,
                            detail = guidedPlaceDetailText(guidedPlace, origin, DistanceUnit.Kilometres),
                            canAddStop = true,
                            onAddStop = {},
                            onClose = {},
                        ),
                )
            } else {
                OvernightBottomCardPager(
                    state = overnightState,
                    userLocation = origin,
                    now = clock,
                    reach = SearchReach.Online,
                    extrasByUri = emptyMap(),
                    onFocusSpot = {},
                    onOpenSpot = {},
                    onDirections = {},
                    onClearFilters = {},
                    onSearchThisArea = null,
                )
            }
        }
        // The card places an 84 dp photo/icon tile beside its facts, so below ~238 dp a single
        // "1.7 km" token at 200 % font is wider than the remaining column (~72 dp at 200 dp).
        val cardWrapped = assertNoLineStartsWithTheDotAtAnyWidth(startWidth = 238)
        val cardUnitsWrapped = assertNoNumberLeavesItsUnitAtAnyWidth(startWidth = 238)
        assertTheNumberStaysWithItsUnit("15", startingWith = "15\u00A0kr", startWidth = 238)
        assertTrue("Overnight card hours wrap at 200 % ($cardWrapped wrapped)", cardWrapped >= 5)
        assertTrue("Overnight card distance/limit units wrap at 200 % ($cardUnitsWrapped wrapped)", cardUnitsWrapped >= 10)
        compose.runOnUiThread { showGuidedCard = true }
        compose.waitForIdle()
        val guidedWrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        val guidedUnitsWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("GuidedPlaceCard detail facts wrap at 200 % ($guidedWrapped wrapped)", guidedWrapped >= 5)
        assertTrue("GuidedPlaceCard distance unit wraps at 200 % ($guidedUnitsWrapped wrapped)", guidedUnitsWrapped >= 5)
    }

    @Test
    fun theAlongRouteSearchFactsNeverStartALineWithTheDotAndKeepUnits() {
        val clock = PlaceClock(Instant.fromEpochSeconds(1_795_608_000L), TimeZone.UTC)
        val nearby = GeoPoint(47.3809, 8.5481)
        val fuelMeta =
            FuelCountryMeta(
                country = "it",
                sourceName = "MIMIT",
                sourceUrl = "https://example.invalid/",
                rhythmHours = 36,
                priceRhythmHours = 168,
                fetchedAt = 1_795_608_000L,
                file = "it.json.gz",
            )
        val prices =
            FuelStationPrices(
                FuelStation(
                    "it1",
                    "it",
                    nearby.lat,
                    nearby.lon,
                    brand = "Eni",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.679)),
                ),
                fuelMeta,
            )
        val charger =
            LiveChargerStatus(
                stationId = "ev2",
                point = nearby,
                connectors = listOf(ChargerConnectorAvailability("type2_combo", "CCS", 4, 2, 150.0)),
                fetchedAtMs = 1_795_500_000_000L,
            )
        val item1 =
            AlongRoutePlace(
                result =
                    SearchResult(
                        PlaceRef("https://osm.org/node/10", "Eni Station", nearby, OsmId(OsmType.Node, 10), PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        fuelPrices = prices,
                        openingHours = "24/7",
                    ),
                detourMeters = 80.0,
                alongMeters = 850.0,
                detourSeconds = 180.0,
                fuelPrices = prices,
            )
        val item2 =
            AlongRoutePlace(
                result =
                    SearchResult(
                        PlaceRef("https://osm.org/node/11", "Fastned", nearby, OsmId(OsmType.Node, 11), PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        chargerStatus = charger,
                        openingHours = "Mo-Fr 08:00-18:00",
                    ),
                detourMeters = 180.0,
                alongMeters = 1_400.0,
            )
        var pickedId by mutableStateOf<String?>(null)
        show {
            GuidanceSearchOverlay(
                GuidanceSearchUi(
                    state =
                        AlongRouteState(
                            open = true,
                            query = "Fuel",
                            activeTile = AlongRouteTile.Fuel,
                            availableFuelGrades = listOf(FuelGrade.Diesel),
                            activeFuelGrade = FuelGrade.Diesel,
                            results = listOf(item1, item2),
                            selectedUri = pickedId,
                        ),
                    onClose = {},
                    onBackToTiles = {},
                    onPickTile = {},
                    onSubmitQuery = {},
                    onPickPlace = {},
                    now = clock,
                ),
            )
        }
        val listWrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        val listUnitsWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("along-route list facts wrap at 200 % ($listWrapped wrapped)", listWrapped >= 20)
        assertTrue("along-route list units wrap at 200 % ($listUnitsWrapped wrapped)", listUnitsWrapped >= 10)
        compose.runOnUiThread { pickedId = item1.result.place.uri }
        compose.waitForIdle()
        val pickedWrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        val pickedUnitsWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("along-route picked card facts wrap at 200 % ($pickedWrapped wrapped)", pickedWrapped >= 10)
        assertTrue("along-route picked card units wrap at 200 % ($pickedUnitsWrapped wrapped)", pickedUnitsWrapped >= 10)
    }

    @Test
    fun theEmissionsSuggestionsNeverStartALineWithTheDot() {
        show {
            EmissionsAndStickersScreen(
                vehicle =
                    VehicleProfile(
                        fuelOrPlug = "diesel",
                        firstRegistrationYear = 2004,
                        germanSticker = GermanSticker.Green,
                    ),
                onVehicleChange = {},
                onBack = {},
            )
        }
        compose.onNodeWithText("Not known\u00A0· Probably Euro 3", useUnmergedTree = true).assertExists()
        val wrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("emissions suggestions wrap at 200 % ($wrapped wrapped)", wrapped >= 20)
    }

    @Test
    fun myPostsAndYouRatingsNeverStartALineWithTheDot() {
        val state =
            YouUiState(
                account =
                    AccountState.SignedIn(
                        AccountUser("8pin", "Test"),
                        cached = CachedAccount("8pin", "Test", refreshedAt = null, tags = emptyList(), bookmarks = emptyList()),
                        connection = Connection.Online,
                    ),
                posts =
                    listOf(
                        YouPostItem(
                            place = "https://osm.org/node/1",
                            placeName = "Kunsthaus",
                            text = "★ 4.5 · Quiet, level, shaded spot",
                            at = 1_795_608_000_000L,
                            uri = "pubky://8pin/pub/social/v1/posts/1",
                        ),
                        YouPostItem(
                            place = "https://osm.org/node/2",
                            placeName = "Bakery",
                            text = "Paid with Lightning contactless · Quick payment",
                            at = 1_795_608_000_000L,
                            typedKindTitle = "Paid here",
                            uri = "pubky://8pin/pub/maps/v1/posts/2",
                        ),
                    ),
                postsKnown = true,
            )
        var showYou by mutableStateOf(false)
        show {
            if (showYou) {
                YouScreen(
                    state = state,
                    onBack = {},
                    onOpenSettings = {},
                    nowMillis = 1_795_608_060_000L,
                    timeZone = TimeZone.UTC,
                )
            } else {
                MyPostsScreen(
                    state = state,
                    onBack = {},
                    nowMillis = 1_795_608_060_000L,
                    timeZone = TimeZone.UTC,
                )
            }
        }
        val postsWrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("post rating lines wrap at 200 % ($postsWrapped wrapped)", postsWrapped >= 10)
        compose.runOnUiThread { showYou = true }
        compose.waitForIdle()
        val youWrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("You page post rating lines wrap at 200 % ($youWrapped wrapped)", youWrapped >= 10)
    }

    @Test
    fun nearbyOsmPlacesKeepFactsDotAndDistanceUnit() {
        show {
            OsmAddPlacePage(
                point = GeoPoint(47.3722, 8.5446),
                form =
                    OsmAddPlaceFormState(
                        category = OsmPlaceCategory(OsmTag("amenity", "cafe"), "Café", allowsUnnamed = false),
                        name = "Conditorei Schober",
                    ),
                onFormChange = {},
                categoryQuery = "",
                onCategoryQueryChange = {},
                categories = emptyList(),
                nearbyPlaces =
                    listOf(
                        OsmNearbyPlace(
                            osm = OsmId(OsmType.Node, 42),
                            name = "Conditorei Schober",
                            categoryLabel = "Bakery and café",
                            primaryKey = "amenity",
                            primaryValue = "cafe",
                            point = GeoPoint(47.3722, 8.5446),
                            distanceMeters = 180.0,
                            tags = mapOf("amenity" to "cafe", "name" to "Conditorei Schober"),
                        ),
                    ),
                fetchingNearby = false,
                nearbyError = null,
                reviewing = false,
                onReview = {},
                onBackToForm = {},
                comment = "",
                onCommentChange = {},
                send = null,
                onSend = {},
                onConfirmNearbyAndSend = {},
                onSwitchToEdit = {},
                onClose = {},
                osmUser = null,
            )
        }
        val wrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        val unitsWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("nearby OSM subtitle wraps at 200 % ($wrapped wrapped)", wrapped >= 10)
        assertTrue("nearby OSM distance unit wraps at 200 % ($unitsWrapped wrapped)", unitsWrapped >= 5)
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return results.single()
    }

    private fun assertWhole(
        text: String,
        w: Int,
    ) {
        for (node in compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes()) {
            val results = mutableListOf<TextLayoutResult>()
            node.config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
                ?.action
                ?.invoke(results) ?: continue
            val layout = results.single()
            assertTrue("at $w dp '$text' is cut short", (0 until layout.lineCount).none(layout::isLineEllipsized))
        }
    }

    private fun trackLeft(tag: String) =
        compose
            .onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot.left

    /**
     * "Copied" is drawn over the (hidden) [coordinates] from their start edge (the right one when
     * [rtl]), within their height; it may be wider than short coordinates such as "0, 0".
     */
    private fun assertCopiedInPlaceOf(
        coordinates: String,
        rtl: Boolean = false,
    ) {
        val coords = coordinatesBounds(coordinates)
        val copied = bounds("Copied")
        if (rtl) {
            assertEquals("Copied starts at the coordinates' right edge", coords.right, copied.right, 0.5f)
        } else {
            assertEquals("Copied starts at the coordinates' left edge", coords.left, copied.left, 0.5f)
        }
        assertTrue(
            "Copied ($copied) sits within the coordinates' height ($coords)",
            copied.top >= coords.top - 0.5f && copied.bottom <= coords.bottom + 0.5f,
        )
    }

    /** The coordinates row's text: under "Copied" it is hidden from TalkBack and found by its tag. */
    private fun coordinatesNode(coordinates: String) =
        if (compose.onAllNodesWithText("Copied").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText(coordinates, useUnmergedTree = true)
        } else {
            compose.onNodeWithTag(COORDINATES_UNDER_COPIED_TAG, useUnmergedTree = true)
        }.fetchSemanticsNode()

    private fun coordinatesBounds(coordinates: String) = coordinatesNode(coordinates).boundsInRoot

    private fun coordinatesLayout(coordinates: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        coordinatesNode(coordinates).config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    private fun top(text: String) = bounds(text).top

    private fun bottom(text: String) = bounds(text).bottom

    private fun bounds(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun powerHookupsAndCeePlugsKeepNumbersWithTheirUnitsOnPlacePageAndSearch() {
        val origin = GeoPoint(47.3769, 8.5417)
        val spot = GeoPoint(47.381, 8.548)
        val uri = "https://www.openstreetmap.org/node/901"
        val facts =
            mapOf(
                "tourism" to "caravan_site",
                "motorhome" to "yes",
                "power_supply" to "3.6 kw;16 A;230 V;500 W",
                "socket:cee_red_16a" to "2",
                "socket:cee_red_32a" to "1",
                "fee" to "yes",
                "charge" to "0.69 EUR/kWh",
            )
        val details = OsmDetails.from(facts)
        val result =
            SearchResult(
                PlaceRef(uri, "Stellplatz", spot, OsmId(OsmType.Node, 901), PlaceSource.Map, category = "Caravan site"),
                kind = PlaceKind.CaravanSite,
                osmDetails = details,
            )
        val page =
            PlacePageState(
                place = result.place,
                card =
                    PlaceCardInfo(
                        id = "901",
                        uri = uri,
                        name = "Stellplatz",
                        type = "Caravan site",
                        category = "tourism/caravan_site",
                        address = null,
                        lat = spot.lat,
                        lon = spot.lon,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = listOf(uri),
                        collections = 0,
                        facts = facts,
                    ),
                loading = emptySet(),
            )
        val clock = PlaceClock(Instant.fromEpochSeconds(1_795_608_000L), TimeZone.UTC)
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000L,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
                provider = LinkProvider.Google,
            )
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        var showPage by mutableStateOf(false)
        show {
            if (showPage) {
                PlaceSections(page, context, actions)
            } else {
                SearchList(
                    SearchState(
                        mode = SearchMode.Results,
                        query = "stellplatz",
                        resultsQuery = "stellplatz",
                        results = listOf(result),
                        photon = SourceState.Answered,
                        pinakes = SourceState.Answered,
                    ),
                    recents = emptyList(),
                    userLocation = origin,
                    actions = SearchActions(),
                    now = clock,
                )
            }
        }
        val searchWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("search power/CEE units wrap at 200 % ($searchWrapped wrapped)", searchWrapped >= 10)
        compose.runOnUiThread { showPage = true }
        compose.waitForIdle()
        val pageWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("place page power/CEE units wrap at 200 % ($pageWrapped wrapped)", pageWrapped >= 10)
        for (number in listOf("3.6", "16", "230", "500")) {
            assertTheNumberStaysWithItsUnit(number, startingWith = "Power hookup")
        }
        assertTheNumberStaysWithItsUnit("16", startingWith = "2× CEE")
        assertTheNumberStaysWithItsUnit("32", startingWith = "2× CEE")
        assertTheNumberStaysWithItsUnit("0.69", startingWith = "Paid")
    }

    @Test
    fun fuelPricesWithCurrencyCodesKeepNumbersWithTheirUnits() {
        val origin = GeoPoint(55.745, 12.485)
        val spot = GeoPoint(55.752, 12.495)
        val uri = "https://www.openstreetmap.org/node/902"
        val meta =
            FuelCountryMeta(
                country = "dk",
                sourceName = "OK",
                sourceUrl = "https://example.org",
                currency = "DKK",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = 1_798_620_000L,
                sourceUpdatedAt = 1_798_620_000L,
                file = "dk.json.gz",
            )
        val station =
            FuelStation(
                id = "dk1",
                country = "dk",
                lat = spot.lat,
                lon = spot.lon,
                brand = "OK",
                name = "OK Søborg",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 14.49, updatedAtEpochSec = 1_798_620_000L, currency = "DKK"),
                        FuelPriceEntry(FuelGrade.Petrol95, 300.9, updatedAtEpochSec = 1_798_620_000L, currency = "ISK"),
                        FuelPriceEntry(FuelGrade.Petrol98, 1.85, updatedAtEpochSec = 1_798_620_000L, currency = "CHF"),
                    ),
            )
        val prices = FuelStationPrices(station, meta, isCountryMax = true)
        val result =
            SearchResult(
                PlaceRef(uri, "OK Søborg", spot, OsmId(OsmType.Node, 902), PlaceSource.Map, category = "Petrol station"),
                kind = PlaceKind.Fuel,
                fuelPrices = prices,
            )
        val item =
            AlongRoutePlace(
                result = result,
                detourMeters = 100.0,
                alongMeters = 900.0,
                detourSeconds = 120.0,
                fuelPrices = prices,
            )
        val page = PlacePageState(place = result.place, loading = emptySet(), fuelPrices = prices)
        val clock = PlaceClock(Instant.fromEpochSeconds(1_798_620_000L), TimeZone.UTC)
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-12-30"), LocalTime(12, 0)),
                nowMillis = 1_798_620_000_000L,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
                provider = LinkProvider.Google,
            )
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        var screen by mutableIntStateOf(0)
        var pickedUri by mutableStateOf<String?>(null)
        show {
            when (screen) {
                0 -> {
                    PlaceSections(page, context, actions)
                }

                1 -> {
                    SearchList(
                        SearchState(
                            mode = SearchMode.Results,
                            query = "fuel",
                            resultsQuery = "fuel",
                            results = listOf(result),
                            photon = SourceState.Answered,
                            pinakes = SourceState.Answered,
                        ),
                        recents = emptyList(),
                        userLocation = origin,
                        actions = SearchActions(),
                        now = clock,
                    )
                }

                else -> {
                    GuidanceSearchOverlay(
                        GuidanceSearchUi(
                            state =
                                AlongRouteState(
                                    open = true,
                                    query = "Fuel",
                                    activeTile = AlongRouteTile.Fuel,
                                    availableFuelGrades = listOf(FuelGrade.Diesel, FuelGrade.Petrol95),
                                    activeFuelGrade = FuelGrade.Petrol95,
                                    results = listOf(item),
                                    selectedUri = pickedUri,
                                ),
                            onClose = {},
                            onBackToTiles = {},
                            onPickTile = {},
                            onSubmitQuery = {},
                            onPickPlace = {},
                            now = clock,
                        ),
                    )
                }
            }
        }
        val pageWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("place page currency fuel prices wrap at 200 % ($pageWrapped wrapped)", pageWrapped >= 10)
        for (number in listOf("14.49", "300.9", "1.85")) {
            assertTheNumberStaysWithItsUnit(number)
        }
        compose.runOnUiThread { screen = 1 }
        compose.waitForIdle()
        val searchWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("search currency fuel prices wrap at 200 % ($searchWrapped wrapped)", searchWrapped >= 5)
        assertTheNumberStaysWithItsUnit("14.49")
        compose.runOnUiThread { screen = 2 }
        compose.waitForIdle()
        val alongListWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("along-route currency fuel row wraps at 200 % ($alongListWrapped wrapped)", alongListWrapped >= 5)
        compose.runOnUiThread { pickedUri = uri }
        compose.waitForIdle()
        val alongPickedWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("along-route currency fuel picked card wraps at 200 % ($alongPickedWrapped wrapped)", alongPickedWrapped >= 5)
        assertTheNumberStaysWithItsUnit("300.9")
    }

    @Test
    fun relativeAgesKeepNumbersWithTheirUnitsAcrossPostsReviewsConditionsAndMyPosts() {
        val nowMillis = 1_795_608_000_000L
        val uri = "https://www.openstreetmap.org/node/903"
        val place = PlaceRef(uri, "Café", GeoPoint(47.37, 8.54), OsmId(OsmType.Node, 903), PlaceSource.Map, category = "Café")
        val condition =
            ConditionLine(
                about = "amenity=drinking_water",
                state = ConditionIs.Ok,
                note = null,
                at = nowMillis - 4 * 60_000L,
                expiresAt = nowMillis + 7 * 86_400_000L,
                current = true,
                postUri = "pubky://anna/pub/maps/v1/posts/c1",
            )
        val hazard =
            HazardLine(
                type = HazardKind.Obstacle,
                heading = 180,
                note = null,
                at = nowMillis - 2 * 60_000L,
                expiresAt = nowMillis + 3_600_000L,
                postUri = "pubky://anna/pub/maps/v1/posts/h1",
            )
        val ownTyped =
            TypedPostView(
                uri = "pubky://me/pub/maps/v1/posts/t1",
                author = "me",
                createdAt = nowMillis - 6 * 60_000L,
                parent = uri,
                content = TypedContent.Paid(accepted = true, methods = listOf(PaidHow.Lightning), at = nowMillis - 6 * 60_000L),
            )
        val typedUi =
            TypedPlaceUi(
                summary = TypedSummary(conditions = listOf(condition), hazards = listOf(hazard)),
                mine = listOf(ownTyped),
                loading = false,
                unreachable = false,
                canDelete = true,
                onDelete = {},
            )
        val page =
            PlacePageState(
                place = place,
                loading = emptySet(),
                posts =
                    listOf(
                        PlacePost(
                            uri = "pubky://anna/pub/social/v1/posts/p1",
                            author = "anna",
                            kind = "note",
                            content = "Fresh croissants.",
                            indexedAt = nowMillis - 5 * 60_000L,
                            images = emptyList(),
                        ),
                    ),
                mangroveReviews =
                    listOf(
                        MangroveReview(
                            signature = "sig1",
                            subject = "geo:47.37,8.54",
                            author = "Ada",
                            rating = 80,
                            opinion = "Great coffee.",
                            writtenAtMillis = nowMillis - 3 * 3_600_000L,
                            license = "CC-BY-4.0",
                        ),
                    ),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = nowMillis,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
                provider = LinkProvider.Google,
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                typed = typedUi,
            )
        val youState =
            YouUiState(
                account =
                    AccountState.SignedIn(
                        AccountUser("me", "Me"),
                        cached = CachedAccount("me", "Me", refreshedAt = null, tags = emptyList(), bookmarks = emptyList()),
                        connection = Connection.Online,
                    ),
                posts =
                    listOf(
                        YouPostItem(
                            place = uri,
                            placeName = "Café",
                            text = "Fresh croissants.",
                            at = nowMillis - 55 * 60_000L,
                            uri = "pubky://me/pub/social/v1/posts/p2",
                        ),
                    ),
                postsKnown = true,
            )
        var screen by mutableIntStateOf(0)
        show {
            when (screen) {
                0 -> {
                    PlaceSections(
                        page = page,
                        context = context,
                        actions = actions,
                    )
                }

                1 -> {
                    MyPostsScreen(
                        state = youState,
                        onBack = {},
                        nowMillis = nowMillis,
                        timeZone = TimeZone.UTC,
                    )
                }

                else -> {
                    YouScreen(
                        state = youState,
                        onBack = {},
                        onOpenSettings = {},
                        nowMillis = nowMillis,
                        timeZone = TimeZone.UTC,
                    )
                }
            }
        }
        val pageWrapped = assertNoNumberLeavesItsUnitAtAnyWidth()
        assertTrue("place page relative ages wrap at 200 % ($pageWrapped wrapped)", pageWrapped >= 10)
        assertTheNumberStaysWithItsUnit("4", startingWith = "Now")
        assertTheNumberStaysWithItsUnit("2", startingWith = "2\u00A0min")
        assertTheNumberStaysWithItsUnit("6", startingWith = "Paid here")
        assertTheNumberStaysWithItsUnit("5", startingWith = "5\u00A0min")
        assertTheNumberStaysWithItsUnit("3", startingWith = "3\u00A0h")
        compose.runOnUiThread { screen = 1 }
        compose.waitForIdle()
        val myPostsWrapped = assertNoNumberLeavesItsUnitAtAnyWidth(startWidth = 136)
        assertTrue("MyPosts relative age wraps at 200 % ($myPostsWrapped wrapped)", myPostsWrapped >= 5)
        assertTheNumberStaysWithItsUnit("55", startingWith = "55\u00A0min", startWidth = 136)
        compose.runOnUiThread { screen = 2 }
        compose.waitForIdle()
        val youWrapped = assertNoNumberLeavesItsUnitAtAnyWidth(startWidth = 180)
        assertTrue("You relative age wraps at 200 % ($youWrapped wrapped)", youWrapped >= 5)
        assertTheNumberStaysWithItsUnit("55", startingWith = "55\u00A0min", startWidth = 180)
    }
}

/** The units and counted words a number is held to in a line of facts. */
private const val COUNTED_WORDS = """km|m|mi|ft|yd|min|h|[kK][wW]|[AVW]|kr|[A-Z]{3}|changes?|stops?|waypoints?|parts"""
