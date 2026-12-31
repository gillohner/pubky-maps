package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.CameraKind
import to.pubky.maps.routing.CameraWarning
import to.pubky.maps.routing.CameraWarningStrip
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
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
    private fun assertNoLineStartsWithTheDotAtAnyWidth(): Int {
        var wrapped = 0
        for (w in 200..412 step 2) {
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

    /** At every width, no line of the text starting with [startingWith] ends with [number] alone. */
    private fun assertTheNumberStaysWithItsUnit(
        startingWith: String,
        number: String,
    ) {
        for (w in 200..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            val results = mutableListOf<TextLayoutResult>()
            compose
                .onAllNodes(
                    SemanticsMatcher("the text starting with $startingWith") { node ->
                        node.config
                            .getOrNull(SemanticsProperties.Text)
                            .orEmpty()
                            .any { it.text.startsWith(startingWith) }
                    },
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
                .single()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(results)
            val layout = results.single()
            val text = layout.layoutInput.text.text
            for (line in 0 until layout.lineCount) {
                val shown = text.substring(layout.getLineStart(line), layout.getLineEnd(line)).trimEnd()
                assertTrue("at $w dp a line of '$text' ends with the number alone: '$shown'", !shown.endsWith(number))
            }
        }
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
        assertTheNumberStaysWithItsUnit(startingWith = "Museum", number = "1.2")
    }

    /** Luzern to Zürich HB with a missed connection and a walk in Zug, its trip page open. */
    private fun missedConnectionTrip(): DirectionsUi {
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
                    ),
            )
        val trip =
            TransitItinerary(
                id = "missed",
                startTime = Instant.parse("2026-12-25T20:09:00Z"),
                endTime = Instant.parse("2026-12-25T20:55:00Z"),
                durationSeconds = 2760,
                transfers = 1,
                legs = listOf(ir70, walk, s5),
            )
        val later = trip.copy(id = "later", startTime = Instant.parse("2026-12-25T20:35:00Z"))
        val plan = TransitPlan(listOf(trip, later), server = "https://api.transitous.org")
        return DirectionsUi(
            directions =
                Directions(
                    RouteFixtures.place.uri,
                    RouteFixtures.kunsthaus,
                    TravelMode.Transit,
                    RouteFixtures.hb,
                    RouteStatus.TransitFound(plan, selectedIndex = 0, tripPageOpen = true),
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
        assertTheNumberStaysWithItsUnit(startingWith = "Speed and red light camera", number = "350")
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

    private fun top(text: String) = bounds(text).top

    private fun bottom(text: String) = bounds(text).bottom

    private fun bounds(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
}
