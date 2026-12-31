package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.StartSearch
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.EmissionZone
import to.pubky.maps.routing.EmissionZoneSeverity
import to.pubky.maps.routing.LocalRouteGpxDispatcher
import to.pubky.maps.routing.LocalRouteOptions
import to.pubky.maps.routing.NoLocationReason
import to.pubky.maps.routing.NoRouteReason
import to.pubky.maps.routing.ROUTE_STEPS_LOADING
import to.pubky.maps.routing.RouteEmissionBypass
import to.pubky.maps.routing.RouteEmissionZoneDetail
import to.pubky.maps.routing.RouteEmissionZoneWarning
import to.pubky.maps.routing.RouteOptions
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.routing.ZoneCrossing
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.Space
import kotlin.coroutines.CoroutineContext

/**
 * Route planning on a phone (redesign slice 5): **Directions** changes the screen to a route panel
 * in the search bar's place (Back, the two ends, swap, the tabs Car, Bike, Walk) and the route in the
 * place's sheet (its time, when it gets there, Start and More at the lowest stop; its steps above).
 * What stands in a route's way is one line with one action. A tapped step lowers the sheet and shows
 * there with the way to the previous and the next one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class RoutePlanningTest {
    @get:Rule
    val compose = createComposeRule()

    private val tapped = mutableListOf<String>()
    private var route by mutableStateOf<DirectionsUi?>(null)
    private var stop by mutableStateOf(SheetStop.Lowest)

    /** The place's own stop, which its sheet goes back to when the route closes. */
    private var placeStop by mutableStateOf(SheetStop.Half)
    private var missing by mutableStateOf(emptySet<ServicePart>())

    /** As the controller does: a tapped step is the one the directions mark, and closing them leaves the place. */
    private fun live(ui: DirectionsUi): DirectionsUi =
        ui.copy(
            onStep = { index ->
                tapped += "step $index"
                route = route?.let { it.copy(directions = it.directions.copy(shownStep = index)) }
            },
            onClose = {
                tapped += "close"
                route = null
            },
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun show(
        ui: DirectionsUi? = RouteFixtures.ui(tapped = tapped),
        at: SheetStop = SheetStop.Lowest,
        gpxDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(),
    ) {
        route = ui
        stop = at
        compose.setContent {
            CompositionLocalProvider(LocalRouteGpxDispatcher provides gpxDispatcher) {
                PubkyMapsTheme {
                    val planning = route != null
                    RouteScreen(
                        route?.let(::live),
                        if (planning) stop else placeStop,
                        { if (planning) stop = it else placeStop = it },
                        missing = missing,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun label(node: androidx.compose.ui.semantics.SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            ?: "?"

    /** What TalkBack and a finger can reach on the screen: enabled nodes that take a click, as MapChromeTest counts them. */
    private fun tapTargets(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and isEnabled())
            .fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0f && it.boundsInRoot.width > 0f }
            .map(::label)

    private fun inSheet(title: String = "Directions to Kunsthaus Zürich") =
        hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title))

    /** The tap targets inside the route sheet. */
    private fun sheetTargets(title: String = "Directions to Kunsthaus Zürich"): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and isEnabled() and inSheet(title))
            .fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0f && it.boundsInRoot.width > 0f }
            .map(::label)

    private val onTheMap = listOf("Map data: ©\u00A0OpenMapTiles ©\u00A0OpenStreetMap", "Map layers", "Show my location")

    private fun sheetHeight() = compose.onNodeWithTag("sheet").getUnclippedBoundsInRoot().let { it.bottom - it.top }

    private fun notice(
        status: RouteStatus,
        offlineMode: Boolean = false,
        canOpenSettings: Boolean = true,
        canTurnOnLocation: Boolean = true,
    ) = show(
        RouteFixtures.ui(
            RouteFixtures.directions(status),
            offlineMode = offlineMode,
            tapped = tapped,
            canOpenSettings = canOpenSettings,
            canTurnOnLocation = canTurnOnLocation,
        ),
    )

    @Test
    fun thePanelHasEightTapTargetsAndTheSheetThree() {
        show()
        assertEquals(listOf(SHEET_HANDLE, "Start", "Keep route", "More"), sheetTargets())
        val panel = tapTargets() - sheetTargets().toSet() - onTheMap.toSet()
        assertEquals(
            listOf(
                "Back",
                "Start: Your location",
                "Destination: Kunsthaus Zürich",
                "Swap start and destination",
                "Add stop",
                "Car",
                "Bike",
                "Walk",
                "Transit",
            ),
            panel,
        )
        // The search bar has left for the panel, and the place's own actions for the route's.
        compose.onNodeWithContentDescription("You").assertDoesNotExist()
        compose.onNode(hasText("Directions") and hasClickAction()).assertDoesNotExist()
        assertEquals(16, tapTargets().size)
    }

    @Test
    fun theSheetsLowestStopIs108DpHighAndThePanel104() {
        val shortPlace = RouteFixtures.page.copy(place = RouteFixtures.place.copy(name = "Kunsthaus"))
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(tapped = tapped), page = shortPlace) } }
        compose.waitForIdle()
        // The handle's 48 dp, the time and arrival in 48 dp, 12 dp under them (no navigation bar here).
        assertEquals(108f, sheetHeight().value, 1f)
        // The search bar's 56 dp row and a 48 dp row of tabs: from the top of Back, 40 dp in the middle
        // of the first, to the bottom of a tab.
        val top = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot().top
        val bottom = compose.onNode(hasText("Car") and hasClickAction()).getUnclippedBoundsInRoot().bottom
        assertEquals(104f, (bottom - top).value + 8f, 1f)
    }

    @Test
    fun theSheetStaysWhereItIsWhenTheRouteComesAndWhileAnotherIsAskedFor() {
        notice(RouteStatus.Finding)
        val asking = sheetHeight()
        assertEquals(108f, asking.value, 1f)
        // Frame by frame: the sheet does not rise towards the steps' height on the way.
        compose.mainClock.autoAdvance = false
        route = RouteFixtures.ui(tapped = tapped)
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals("frame $it", asking.value, sheetHeight().value, 1f)
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertIsDisplayed()
        assertEquals(listOf(SHEET_HANDLE, "Start", "Keep route", "More"), sheetTargets())
        // Another mode: asked for again, the sheet as high as before.
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding, TravelMode.Walk), tapped = tapped)
        compose.waitForIdle()
        assertEquals(asking.value, sheetHeight().value, 1f)
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Unreachable), tapped = tapped)
        compose.waitForIdle()
        assertEquals(asking.value, sheetHeight().value, 1f)
    }

    /** Whether the grey rows that hold the steps' place are the sheet's page now. */
    private fun greyRows(): Boolean = compose.onAllNodes(hasTestTag(ROUTE_STEPS_LOADING)).fetchSemanticsNodes().isNotEmpty()

    /** The sheet's height on each of [frames] frames from now, the clock stopped meanwhile; [onFrame] sees each too. */
    private fun heightsOver(
        frames: Int,
        onFrame: (Float) -> Unit = {},
    ): List<Float> {
        compose.mainClock.autoAdvance = false
        val heights =
            (1..frames).map {
                compose.mainClock.advanceTimeByFrame()
                sheetHeight().value.also(onFrame)
            }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return heights
    }

    @Test
    fun askedForAgainWithTheStepsShowingTheSheetStaysAtItsStop() {
        for (at in listOf(SheetStop.Half, SheetStop.Full)) {
            if (at == SheetStop.Half) show(at = at) else stop = at
            compose.waitForIdle()
            val found = sheetHeight().value
            assertTrue("the sheet is up at $at: $found", found > 300f)
            // Another mode: no steps while the route is asked for. Grey rows hold their place.
            route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding, TravelMode.Walk), tapped = tapped)
            val asked = heightsOver(30)
            assertTrue("$at, asked for again, frame by frame: $asked", asked.all { kotlin.math.abs(it - found) <= 1f })
            assertEquals(at, stop)
            compose.onNodeWithText("Turn right onto Museumstrasse.").assertDoesNotExist()
            compose.onNode(hasContentDescription(LOADING) and inSheet()).assertExists()
            // The route comes: the steps take the rows' place, the sheet still where it was.
            route = RouteFixtures.ui(RouteFixtures.directions(mode = TravelMode.Walk), tapped = tapped)
            val back = heightsOver(30)
            assertTrue("$at, found again, frame by frame: $back", back.all { kotlin.math.abs(it - found) <= 1f })
            compose.onNodeWithText("Turn right onto Museumstrasse.").assertIsDisplayed()
            assertEquals(at, stop)
        }
    }

    @Test
    fun aRouteThatCannotComeLowersTheRaisedSheetWithItsSpring() {
        show(at = SheetStop.Half)
        val half = sheetHeight().value
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding), tapped = tapped)
        compose.waitForIdle()
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Unreachable), tapped = tapped)
        // The grey rows stay as the page all the way down (they fade over its last 64 dp), and go once
        // the sheet has arrived.
        val rowsOnTheWay = mutableListOf<Pair<Float, Boolean>>()
        val heights = heightsOver(60) { rowsOnTheWay += it to greyRows() }
        val missing = rowsOnTheWay.filter { (height, rows) -> height > 108f + 8f && !rows }
        assertTrue("no grey rows at ${missing.map { it.first }} of $heights", missing.isEmpty())
        assertTrue("the rows were there on the way", rowsOnTheWay.count { it.second } >= 5)
        assertFalse("the rows are gone at the lowest stop", greyRows())
        // On its way down over several frames, never in one.
        assertTrue("the first frames are still near half ($half): ${heights.take(3)}", heights[1] > half - 60f)
        assertTrue(
            "the sheet passes heights between half and its lowest stop: $heights",
            heights.count { it > 120f && it < half - 10f } >= 3,
        )
        assertEquals(108f, sheetHeight().value, 1f)
        assertEquals(SheetStop.Lowest, stop)
        compose.onNodeWithText("Can't reach routing").assertIsDisplayed()
        assertEquals(listOf("Try again"), sheetTargets())
    }

    @Test
    fun directionsOpenedOnARaisedPlaceLowerTheSheetWithItsSpring() {
        show(ui = null)
        placeStop = SheetStop.Half
        compose.waitForIdle()
        val place = sheetHeight().value
        assertTrue("the place's sheet is up: $place", place > 200f)
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding), tapped = tapped)
        // A page stays under the header all the way down: the grey rows of the route asked for.
        val rowsOnTheWay = mutableListOf<Pair<Float, Boolean>>()
        val heights = heightsOver(60) { rowsOnTheWay += it to greyRows() }
        assertTrue("the sheet goes down over several frames: $heights", heights.count { it > 120f && it < place - 10f } >= 3)
        val missing = rowsOnTheWay.drop(2).filter { (height, rows) -> height > 108f + 8f && !rows }
        assertTrue("no page at ${missing.map { it.first }} of $heights", missing.isEmpty())
        assertFalse("the rows are gone at the lowest stop", greyRows())
        assertEquals(108f, sheetHeight().value, 1f)
    }

    @Test
    fun aNewRoutesTimeIsReadOutButNotTheArrivalThatMovesWithTheClock() {
        show()
        val live = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        compose.onNode(hasText("5\u00A0min\u00A0· 1.4\u00A0km") and live).assertExists()
        compose.onNode(hasText("Arrive at 12:05") and live).assertDoesNotExist()
        compose.onNode(hasText("Arrive at 12:05")).assertIsDisplayed()
        // What is in the way is read out too.
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Unreachable), tapped = tapped)
        compose.waitForIdle()
        compose.onNode(hasText("Can't reach routing") and live).assertExists()
    }

    @Test
    fun anEndIsATargetOf48DpHoweverShortItsName() {
        val zoo = RouteFixtures.page.copy(place = RouteFixtures.place.copy(name = "Zoo"))
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(tapped = tapped), page = zoo) } }
        compose.waitForIdle()
        val end = compose.onNodeWithContentDescription("Destination: Zoo").getUnclippedBoundsInRoot()
        assertTrue("the end is ${end.right - end.left} wide", (end.right - end.left).value >= 48f)
        assertTrue("the end is ${end.bottom - end.top} high", (end.bottom - end.top).value >= 48f)
    }

    @Test
    fun theSheetSaysTheRoutesTimeAndLengthAndWhenItGetsThere() {
        show()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:05").assertIsDisplayed()
        // TalkBack announces the sheet by which way the route goes.
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Directions to Kunsthaus Zürich")).assertExists()
    }

    @Test
    fun aTapOnAnEndOpensTheSearchForThatEnd() {
        show()
        compose.onNodeWithContentDescription("Start: Your location").performClick()
        compose.onNodeWithContentDescription("Destination: Kunsthaus Zürich").performClick()
        assertEquals(listOf("choose other", "choose place"), tapped)
        // TalkBack says what the tap picks.
        val start = compose.onNodeWithContentDescription("Start: Your location").fetchSemanticsNode()
        assertEquals("Choose start", start.config[SemanticsActions.OnClick].label)
        val end = compose.onNodeWithContentDescription("Destination: Kunsthaus Zürich").fetchSemanticsNode()
        assertEquals("Choose destination", end.config[SemanticsActions.OnClick].label)
    }

    @Test
    fun swappedTheRouteStartsAtThePlaceAndAChosenStartIsNamed() {
        show(RouteFixtures.ui(RouteFixtures.directions(reversed = true, from = RouteFixtures.hotel), tapped = tapped))
        compose.onNodeWithContentDescription("Start: Kunsthaus Zürich").performClick()
        compose.onNodeWithContentDescription("Destination: Hotel Adler").performClick()
        assertEquals(listOf("choose place", "choose other"), tapped)
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Directions from Kunsthaus Zürich")).assertExists()
    }

    @Test
    fun withoutASearchTheEndsAreNamedButTakeNoTap() {
        show(RouteFixtures.ui(tapped = tapped, canSearch = false))
        compose.onNodeWithContentDescription("Start: Your location").assertIsDisplayed()
        compose.onNodeWithContentDescription("Destination: Kunsthaus Zürich").assertIsDisplayed()
        val panel = tapTargets() - sheetTargets().toSet() - onTheMap.toSet()
        assertEquals(listOf("Back", "Swap start and destination", "Car", "Bike", "Walk", "Transit"), panel)
        // Each end is one thing for TalkBack to read, not a box and its text.
        assertEquals(0, compose.onAllNodes(hasText("Your location")).fetchSemanticsNodes().size)
    }

    @Test
    fun theTabsPickTheModeAndSayWhichIsPicked() {
        show(RouteFixtures.ui(RouteFixtures.directions(mode = TravelMode.Bike), tapped = tapped))
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(hasText("Bike") and tab).assertIsSelected()
        compose.onNode(hasText("Car") and tab).assertIsNotSelected()
        compose.onNode(hasText("Walk") and tab).assertIsNotSelected().performClick()
        compose.onNode(hasText("Car") and tab).performClick()
        assertEquals(listOf("mode Walk", "mode Car"), tapped)
    }

    @Test
    fun swapAndBackDoWhatTheySay() {
        show()
        compose.onNodeWithContentDescription("Swap start and destination").performClick()
        assertEquals(listOf("swap"), tapped)
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("swap", "close"), tapped)
        // The place's page and the search bar are back.
        compose.onNode(hasText("Directions") and hasClickAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("You").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertDoesNotExist()
    }

    @Test
    fun startStartsARouteFromTheUsersPositionToThePlace() {
        show()
        compose.onNode(hasText("Start") and hasClickAction() and inSheet()).performClick()
        assertEquals(listOf("start"), tapped)
    }

    @Test
    fun aRouteBackToTheUserOrFromAChosenStartHasNoStart() {
        show(RouteFixtures.ui(RouteFixtures.directions(reversed = true), tapped = tapped))
        assertEquals(listOf(SHEET_HANDLE, "Keep route", "More"), sheetTargets("Directions from Kunsthaus Zürich"))
        route = RouteFixtures.ui(RouteFixtures.directions(from = RouteFixtures.hotel), tapped = tapped)
        compose.waitForIdle()
        assertEquals(listOf(SHEET_HANDLE, "Keep route", "More"), sheetTargets())
    }

    @Test
    fun moreSharesTheRouteAsAGpxFileOpensMapDataAndReportsAMapError() {
        show()

        fun item(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isPopup()))
        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").assertIsDisplayed()
        item("Map data").assertIsDisplayed()
        item("Report a map error").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("More").performClick()
        item("Map data").performClick()
        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").performClick()
        compose.onNodeWithText("Share as GPX file?").assertIsDisplayed()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(listOf("report", "map data", "gpx To Kunsthaus Zürich by car.gpx"), tapped)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aQuickSecondGpxShareAfterWritingIsIgnoredUntilTheCooldownEnds() {
        var ui by mutableStateOf(RouteFixtures.ui(tapped = tapped))
        val gpxDispatcher = UnconfinedTestDispatcher()
        compose.setContent {
            CompositionLocalProvider(LocalRouteGpxDispatcher provides gpxDispatcher) {
                PubkyMapsTheme { RouteScreen(ui) }
            }
        }

        fun item(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isPopup()))
        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(1, tapped.size)

        // Updating routeFitted (as the camera fit finishes) must not reset the share cooldown.
        ui = RouteFixtures.ui(ui.directions.copy(routeFitted = true), tapped = tapped)
        compose.waitForIdle()

        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(1, tapped.size)

        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(2, tapped.size)
    }

    @Test
    fun aSecondGpxShareWhileWritingIsStillRunningIsIgnored() {
        val gpxDispatcher = HeldRouteGpxDispatcher()
        val ui = RouteFixtures.ui(tapped = tapped)
        compose.setContent {
            CompositionLocalProvider(LocalRouteGpxDispatcher provides gpxDispatcher) {
                PubkyMapsTheme { RouteScreen(ui) }
            }
        }

        fun item(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isPopup()))
        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(1, gpxDispatcher.dispatches)
        assertEquals(0, tapped.size)

        // A second tap while the first file is still being built must not even start another write.
        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(1, gpxDispatcher.dispatches)
        assertEquals(0, tapped.size)

        gpxDispatcher.releaseNext()
        compose.waitForIdle()
        assertEquals(1, tapped.size)

        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(2, gpxDispatcher.dispatches)
        gpxDispatcher.releaseNext()
        compose.waitForIdle()
        assertEquals(2, tapped.size)
    }

    @Test
    fun moreHasNoGpxFileWhereTheAppCannotShareOneOrTheRouteHasNoLine() {
        fun item(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isPopup()))
        show(RouteFixtures.ui(tapped = tapped, onShareGpx = null))
        compose.onNodeWithContentDescription("More").performClick()
        item("Share as GPX file").assertDoesNotExist()
        item("Report a map error").assertIsDisplayed()
    }

    @Test
    fun whileARouteIsAskedForGreyBarsStandForItsTime() {
        notice(RouteStatus.Finding)
        compose.onNode(hasContentDescription(LOADING) and inSheet()).assertExists()
        // Nothing to start or share yet, and no steps to raise the sheet for: its handle takes no tap.
        assertEquals(emptyList<String>(), sheetTargets())
    }

    @Test
    fun eachThingInTheWayIsOneLineWithItsOneAction() {
        val cases =
            listOf(
                Triple(RouteStatus.NoLocation(NoLocationReason.AccessOff), "Location access is off", "Allow location" to "settings"),
                Triple(RouteStatus.NoLocation(NoLocationReason.AccessNotAllowed), "Location access is needed", "Allow location" to "retry"),
                Triple(RouteStatus.NoLocation(NoLocationReason.LocationOff), "Location is off", "Turn on location" to "turn on location"),
                Triple(RouteStatus.NoLocation(NoLocationReason.NoFix), "No location yet", "Try again" to "retry"),
                Triple(RouteStatus.Unreachable, "Can't reach routing", "Try again" to "retry"),
            )
        for ((status, line, action) in cases) {
            tapped.clear()
            route = RouteFixtures.ui(RouteFixtures.directions(status), tapped = tapped)
            if (status == cases.first().first) show(route)
            compose.waitForIdle()
            compose.onNodeWithText(line).assertIsDisplayed()
            // The one action; a sheet of one height has a handle that takes no tap.
            assertEquals("$status", listOf(action.first), sheetTargets())
            compose.onNode(hasText(action.first) and hasClickAction()).performClick()
            assertEquals("$status", listOf(action.second), tapped)
        }
    }

    @Test
    fun aRouteThatCannotBeHasOneLineAndNoAction() {
        notice(RouteStatus.NoRoute(NoRouteReason.TooFar))
        compose.onNodeWithText("Too far for a route by car").assertIsDisplayed()
        assertEquals(emptyList<String>(), sheetTargets())
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Locating), tapped = tapped)
        compose.waitForIdle()
        compose.onNodeWithText("Finding your location…").assertIsDisplayed()
        assertEquals(emptyList<String>(), sheetTargets())
    }

    @Test
    fun inOfflineModeTheSheetSaysRoutesNeedAConnection() {
        notice(RouteStatus.Unreachable, offlineMode = true)
        compose.onNodeWithText("Routes need a connection").assertIsDisplayed()
        compose.onNode(hasText("Turn off Offline mode") and hasClickAction()).performClick()
        assertEquals(listOf("turn off offline mode"), tapped)
    }

    @Test
    fun whereThePhoneCannotOpenASettingTheActionIsLeftOutOrIsTryAgain() {
        notice(RouteStatus.NoLocation(NoLocationReason.AccessOff), canOpenSettings = false)
        compose.onNodeWithText("Location access is off").assertIsDisplayed()
        assertEquals(emptyList<String>(), sheetTargets())
        route =
            RouteFixtures.ui(
                RouteFixtures.directions(RouteStatus.NoLocation(NoLocationReason.LocationOff)),
                tapped = tapped,
                canTurnOnLocation = false,
            )
        compose.waitForIdle()
        assertEquals(listOf("Try again"), sheetTargets())
    }

    @Test
    fun aFailedRouteIsSaidInTheSheetAndNotAgainUnderThePanel() {
        missing = setOf(ServicePart.Routing)
        notice(RouteStatus.Unreachable)
        // Once: the sheet's line.
        assertEquals(1, compose.onAllNodes(hasText("Can't reach routing")).fetchSemanticsNodes().size)
        // Another missing part still shows under the panel.
        missing = setOf(ServicePart.Routing, ServicePart.Homeserver)
        compose.waitForIdle()
        compose.onNodeWithText(ServicePart.Homeserver.missingText).assertIsDisplayed()
        assertEquals(1, compose.onAllNodes(hasText("Can't reach routing")).fetchSemanticsNodes().size)
    }

    @Test
    fun theStepsAreTheSheetsPageAndATappedStepLowersTheSheetAndShowsThere() {
        show(at = SheetStop.Half)
        compose.onNodeWithText("Turn right onto Museumstrasse.").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(listOf("step 1"), tapped)
        assertEquals(SheetStop.Lowest, stop)
        // The step takes the time's place, with the way to the previous and the next one.
        compose.onNodeWithText("Step 2 of 9\u00A0· 50\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertDoesNotExist()
        assertEquals(listOf(SHEET_HANDLE, "Previous step", "Next step"), sheetTargets())
        compose.onNodeWithContentDescription("Next step").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Step 3 of 9\u00A0· 30\u00A0m").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous step").performClick()
        compose.onNodeWithContentDescription("Previous step").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Step 1 of 9\u00A0· 40\u00A0m").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous step").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Next step").assertIsEnabled()
        assertEquals(listOf("step 1", "step 2", "step 1", "step 0"), tapped)
    }

    @Test
    fun raisedAgainTheSheetSaysTheRoutesTimeOverTheListWithTheStepMarked() {
        show(RouteFixtures.ui(RouteFixtures.directions(shownStep = 1), tapped = tapped))
        compose.onNodeWithText("Step 2 of 9\u00A0· 50\u00A0m").assertIsDisplayed()
        stop = SheetStop.Half
        compose.waitForIdle()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertIsDisplayed()
        compose.onNodeWithText("Step 2 of 9\u00A0· 50\u00A0m").assertDoesNotExist()
        val marked = compose.onNode(hasText("Turn right onto Museumstrasse.") and hasClickAction()).fetchSemanticsNode()
        assertEquals(true, marked.config.getOrNull(SemanticsProperties.Selected))
        assertEquals("Show on map", marked.config[SemanticsActions.OnClick].label)
    }

    @Test
    fun theLastStepHasNoNextOne() {
        show(RouteFixtures.ui(RouteFixtures.directions(shownStep = 8), tapped = tapped))
        // The end has no distance to go.
        compose.onNodeWithText("Step 9 of 9").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next step").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Previous step").assertIsEnabled()
    }

    @Test
    fun aDragDownFromTheLowestStopLeavesTheRouteForThePlace() {
        show()
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipe(center, Offset(centerX, centerY + 180f), 200) }
        compose.waitForIdle()
        assertEquals(listOf("close"), tapped)
        // The place's sheet takes its place, at the stop it had.
        compose.onNode(hasText("Directions") and hasClickAction()).assertIsDisplayed()
        assertTrue("the place's sheet is back up: ${sheetHeight()}", sheetHeight().value > 200f)
    }

    @Test
    fun aShortRouteAtItsTopStopHidesTheRidingControlsInTheGap() {
        var uncovered: DpRect? = null
        stop = SheetStop.Half
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    RouteFixtures.ui(tapped = tapped),
                    stop,
                    { stop = it },
                    missing = missing,
                    onUncoveredMap = { uncovered = it },
                )
            }
        }
        compose.waitForIdle()
        for (target in onTheMap) compose.onNodeWithContentDescription(target).assertIsDisplayed()
        val halfSheetTop = compose.onNodeWithTag("sheet").getUnclippedBoundsInRoot().top
        val myLocationTop = compose.onNodeWithContentDescription("Show my location").getUnclippedBoundsInRoot().top
        assertTrue("at Half the uncovered map ends above the controls: $uncovered", uncovered!!.bottom <= myLocationTop + 1.dp)
        assertTrue("at Half the controls are above the sheet", myLocationTop < halfSheetTop)

        stop = SheetStop.Full
        compose.waitForIdle()
        for (target in onTheMap) compose.onNodeWithContentDescription(target).assertDoesNotExist()
        val fullSheetTop = compose.onNodeWithTag("sheet").getUnclippedBoundsInRoot().top
        assertEquals("at Full the uncovered map reaches the sheet's top", fullSheetTop.value, uncovered!!.bottom.value, 1f)
    }

    @Test
    fun routeSummaryShowsAvoidCostWithoutRepeatingAvoidsAndKeepsDimensions() {
        val tolledRoute = RouteFixtures.route.copy(seconds = 21_486.0, meters = 426_000.0)
        val costDirections =
            RouteFixtures
                .directions(
                    status = RouteStatus.Found(tolledRoute, "https://valhalla1.openstreetmap.de"),
                    mode = TravelMode.Car,
                ).copy(
                    vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, avoidTolls = true),
                    avoidBaselineSeconds = 12_276.0,
                )
        var ui by mutableStateOf(RouteFixtures.ui(costDirections))
        compose.setContent { PubkyMapsTheme { RouteScreen(ui, SheetStop.Lowest, { }) } }
        compose.onNodeWithText("+2 h 33 min without tolls").assertIsDisplayed()
        compose.onNodeWithText("Checked for 3.2 m").assertIsDisplayed()
        compose.onNodeWithText("Checked for 3.2 m\u00A0· avoids tolls").assertDoesNotExist()
        compose.onNodeWithText("Avoids tolls").assertDoesNotExist()

        // Without a baseline or under 1 minute extra, the summary falls back to listing active avoids.
        ui = RouteFixtures.ui(costDirections.copy(avoidBaselineSeconds = 21_486.0))
        compose.waitForIdle()
        compose.onNodeWithText("+2 h 33 min without tolls").assertDoesNotExist()
        compose.onNodeWithText("Checked for 3.2 m\u00A0· avoids tolls").assertIsDisplayed()

        // While /trace_attributes is pending or when an avoided road type remains on the route, omit the cost line.
        ui = RouteFixtures.ui(costDirections.copy(tollsPending = true))
        compose.waitForIdle()
        compose.onNodeWithText("+2 h 33 min without tolls").assertDoesNotExist()
        compose.onNodeWithText("Checked for 3.2 m\u00A0· avoids tolls").assertIsDisplayed()

        val unavoidedTolledRoute = tolledRoute.copy(hasToll = true)
        ui =
            RouteFixtures.ui(
                costDirections.copy(status = RouteStatus.Found(unavoidedTolledRoute, "https://valhalla1.openstreetmap.de")),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Tolls on route — could not avoid").assertIsDisplayed()
        compose.onNodeWithText("+2 h 33 min without tolls").assertDoesNotExist()
        compose.onNodeWithText("Checked for 3.2 m\u00A0· avoids tolls").assertIsDisplayed()
    }

    @Test
    fun routeSummaryKeepsStartBesideTimeAndSpansNotesFullWidth() {
        val tolledVehicle =
            RouteFixtures
                .directions(
                    status = RouteStatus.Found(RouteFixtures.route, "https://valhalla1.openstreetmap.de"),
                    mode = TravelMode.Car,
                ).copy(
                    vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, weightTonnes = 4.2, avoidTolls = true),
                    routeCountries = setOf("CH"),
                )
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(tolledVehicle), SheetStop.Lowest, { }) } }
        compose.waitForIdle()

        val startBounds = compose.onNode(hasText("Start") and hasClickAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
        val timeBounds = compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertIsDisplayed().getUnclippedBoundsInRoot()
        val tollBounds =
            compose.onNodeWithText("Over 3.5 t: Swiss heavy vehicle charge applies").assertIsDisplayed().getUnclippedBoundsInRoot()
        val noteBounds =
            compose.onNodeWithText("Not every limit is in OSM — watch road signs.").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Start (${startBounds.top}) should sit beside time (${timeBounds.top}) above toll note (${tollBounds.top})",
            startBounds.bottom <= tollBounds.top + 1.dp,
        )
        assertTrue(
            "Start (${startBounds.left}) should share the header row with time (${timeBounds.right})",
            startBounds.left >= timeBounds.right,
        )
        assertTrue(
            "Toll note (${tollBounds.right}) should span full sheet width past Start's left (${startBounds.left})",
            tollBounds.right > startBounds.left,
        )
        assertTrue(
            "Limits note (${noteBounds.right}) should span full sheet width past Start's left (${startBounds.left})",
            noteBounds.right > startBounds.left,
        )
    }

    @Test
    fun routeSummaryOmitsDuplicateAvoidsWhenRouteOptionsRowIsShown() {
        val avoidOnlyVehicle = VehicleProfile(avoidMotorways = true)
        var directions by mutableStateOf(
            RouteFixtures.directions(mode = TravelMode.Car).copy(vehicle = avoidOnlyVehicle),
        )
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalRouteOptions provides
                        RouteOptions(directions.vehicle ?: VehicleProfile.Default, onVehicleChange = {}, onOpenMyVehicle = {}),
                ) {
                    RouteScreen(RouteFixtures.ui(directions), SheetStop.Lowest, { })
                }
            }
        }
        compose.waitForIdle()

        assertEquals(1, compose.onAllNodesWithText("Avoids motorways").fetchSemanticsNodes().size)

        directions =
            directions.copy(
                vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, avoidTolls = true),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Checked for 3.2 m").assertIsDisplayed()
        compose.onNodeWithText("Checked for 3.2 m\u00A0· avoids tolls").assertDoesNotExist()
        assertEquals(1, compose.onAllNodesWithText("Avoids tolls").fetchSemanticsNodes().size)
    }

    @Test
    fun routeSummaryKeepsRouteAvoidsWhenRouteOptionsShowsDifferentAvoids() {
        var optionsVehicle by mutableStateOf(
            VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, avoidMotorways = true),
        )
        var routeVehicle by mutableStateOf(
            VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, avoidTolls = true),
        )
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalRouteOptions provides
                        RouteOptions(optionsVehicle, onVehicleChange = {}, onOpenMyVehicle = {}),
                ) {
                    RouteScreen(
                        RouteFixtures.ui(RouteFixtures.directions(mode = TravelMode.Car).copy(vehicle = routeVehicle)),
                        SheetStop.Lowest,
                        { },
                    )
                }
            }
        }
        compose.waitForIdle()

        // Top panel shows the newly toggled option while the shown route was computed with tolls avoided.
        compose.onNodeWithText("Avoids motorways").assertIsDisplayed()
        compose.onNodeWithText("Checked for 3.2 m\u00A0· avoids tolls").assertIsDisplayed()

        // Subset in RouteOptions (tolls only vs tolls + ferries on the shown route) still keeps the route's avoids.
        optionsVehicle = VehicleProfile(avoidTolls = true)
        routeVehicle = VehicleProfile(avoidTolls = true, avoidFerries = true)
        compose.waitForIdle()
        compose.onNodeWithText("Avoids tolls").assertIsDisplayed()
        compose.onNodeWithText("Avoids tolls and ferries").assertIsDisplayed()

        // Exact match suppresses the duplicate line.
        optionsVehicle = VehicleProfile(avoidTolls = true, avoidFerries = true)
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithText("Avoids tolls and ferries").fetchSemanticsNodes().size)
    }

    @Test
    fun stackedRouteEndsKeepVerticalPaddingAtLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(RouteFixtures.ui(RouteFixtures.directions()), SheetStop.Lowest, { })
            }
        }
        compose.waitForIdle()

        val fromBox = compose.onNodeWithContentDescription("Start: Your location").assertIsDisplayed().getUnclippedBoundsInRoot()
        val fromText =
            compose.onNode(hasText("Your location"), useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Start RouteEnd needs top padding (${fromText.top - fromBox.top})",
            (fromText.top - fromBox.top).value >= 3.5f,
        )
        assertTrue(
            "Start RouteEnd needs bottom padding (${fromBox.bottom - fromText.bottom})",
            (fromBox.bottom - fromText.bottom).value >= 3.5f,
        )

        val toBox = compose.onNodeWithContentDescription("Destination: Kunsthaus Zürich").assertIsDisplayed().getUnclippedBoundsInRoot()
        val toText =
            compose.onNode(hasText("Kunsthaus Zürich"), useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Destination RouteEnd needs top padding (${toText.top - toBox.top})",
            (toText.top - toBox.top).value >= 3.5f,
        )
        assertTrue(
            "Destination RouteEnd needs bottom padding (${toBox.bottom - toText.bottom})",
            (toBox.bottom - toText.bottom).value >= 3.5f,
        )
    }

    @Test
    fun routeEndAndWaypointEndWrapInsteadOfEllipsizingAtLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        var stops by mutableStateOf(emptyList<to.pubky.maps.routing.RouteStop>())
        val longDestination = "Kunsthaus Zürich Ausstellung"
        val longPage = RouteFixtures.page.copy(place = RouteFixtures.place.copy(name = longDestination))
        compose.setContent {
            PubkyMapsTheme {
                val dirs =
                    if (stops.isEmpty()) {
                        RouteFixtures.directions()
                    } else {
                        RouteFixtures.directions(status = RouteFixtures.multiStopFound, stops = stops)
                    }
                RouteScreen(
                    RouteFixtures.ui(
                        dirs,
                        arrival = if (stops.isEmpty()) "12:05" else "12:09",
                        legArrivals = if (stops.isEmpty()) emptyList() else listOf("12:03", "12:07", "12:09"),
                    ),
                    stop = if (stops.isEmpty()) SheetStop.Lowest else SheetStop.Full,
                    page = if (stops.isEmpty()) RouteFixtures.page else longPage,
                )
            }
        }
        compose.waitForIdle()

        fun assertWrappedAndNotEllipsized(
            label: String,
            node: androidx.compose.ui.semantics.SemanticsNode,
        ) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            assertTrue("$label should wrap onto 2 lines", layout.lineCount == 2)
            assertFalse(
                "$label must wrap instead of ellipsizing",
                layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized),
            )
        }

        val stackedEnd = compose.onNodeWithText("Kunsthaus Zürich").assertIsDisplayed().fetchSemanticsNode()
        assertWrappedAndNotEllipsized("stacked RouteEnd", stackedEnd)

        stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)
        compose.waitForIdle()
        val panelEnd =
            compose
                .onAllNodes(
                    hasText(longDestination) and !hasAnyAncestor(hasTestTag("sheet")),
                    useUnmergedTree = true,
                ).onFirst()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertWrappedAndNotEllipsized("WaypointEndRow", panelEnd)
        val sheetEnd =
            compose
                .onAllNodes(hasText(longDestination) and hasAnyAncestor(hasTestTag("sheet")), useUnmergedTree = true)
                .onFirst()
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertWrappedAndNotEllipsized("RouteStepList Stops destination", sheetEnd)
    }

    @Test
    fun stepPreviewRouteStepsAndSkeletonScaleIconsAtLargeFont() {
        var fontScale by mutableStateOf(1f)
        var stepUi by mutableStateOf(RouteFixtures.ui(RouteFixtures.directions(shownStep = 4)))
        var sheetAt by mutableStateOf(SheetStop.Lowest)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme { RouteScreen(stepUi, sheetAt, { sheetAt = it }) }
            }
        }
        compose.waitForIdle()

        fun stepPreviewIconHeight(): Int {
            val sheet = compose.onNodeWithTag("sheet")
            val sheetBounds = sheet.getUnclippedBoundsInRoot()
            val handleBounds = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot()
            val textBounds =
                compose
                    .onAllNodesWithText("Turn left onto Rudolf-Brun-Brücke.", useUnmergedTree = true)
                    .onFirst()
                    .getUnclippedBoundsInRoot()
            val pixels = sheet.captureToImage().toPixelMap()
            val xStart = 0
            val xEnd = with(compose.density) { (textBounds.left - sheetBounds.left).roundToPx() }.coerceIn(0, pixels.width)
            val yStart = with(compose.density) { (handleBounds.bottom - sheetBounds.top).roundToPx() }.coerceIn(0, pixels.height)
            val yEnd = pixels.height
            var minY = Int.MAX_VALUE
            var maxY = -1
            for (y in yStart until yEnd) {
                for (x in xStart until xEnd) {
                    val c = pixels[x, y]
                    if (c.alpha > 0.2f && c.red < 0.75f && c.green < 0.75f && c.blue < 0.75f) {
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            return if (maxY >= minY) maxY - minY + 1 else 0
        }

        fun stepRowIconHeight(): Int {
            val row = compose.onNodeWithText("Turn right onto Museumstrasse.")
            val rowBounds = row.getUnclippedBoundsInRoot()
            val textBounds = compose.onNodeWithText("Turn right onto Museumstrasse.", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val pixels = row.captureToImage().toPixelMap()
            val xEnd = with(compose.density) { (textBounds.left - rowBounds.left).roundToPx() }.coerceIn(0, pixels.width)
            var minY = Int.MAX_VALUE
            var maxY = -1
            for (y in 0 until pixels.height) {
                for (x in 0 until xEnd) {
                    val c = pixels[x, y]
                    if (c.alpha > 0.2f && c.red < 0.75f && c.green < 0.75f && c.blue < 0.75f) {
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            return if (maxY >= minY) maxY - minY + 1 else 0
        }

        fun skeletonCircleHeight(): Int {
            val node = compose.onNodeWithTag(ROUTE_STEPS_LOADING)
            val pixels = node.captureToImage().toPixelMap()
            val xStart = with(compose.density) { Space.lg.roundToPx() }.coerceIn(0, pixels.width)
            val xEnd = with(compose.density) { (Space.lg + 38.dp).roundToPx() }.coerceIn(0, pixels.width)
            val rowYEnd = with(compose.density) { 72.dp.roundToPx() }.coerceIn(0, pixels.height)
            var minY = Int.MAX_VALUE
            var maxY = -1
            for (y in 0 until rowYEnd) {
                for (x in xStart until xEnd) {
                    val c = pixels[x, y]
                    if (c.alpha > 0.2f && (c.red < 0.9f || c.green < 0.9f || c.blue < 0.9f)) {
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            return if (maxY >= minY) maxY - minY + 1 else 0
        }

        val preview1x = stepPreviewIconHeight()
        assertTrue("1x StepPreview icon height=$preview1x px should stay near 24 dp (11..22 px)", preview1x in 11..22)

        sheetAt = SheetStop.Full
        compose.waitForIdle()
        val row1x = stepRowIconHeight()
        assertTrue("1x RouteStepRow icon height=$row1x px should stay near 24 dp (11..22 px)", row1x in 11..22)

        stepUi = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding))
        compose.waitForIdle()
        val skeleton1x = skeletonCircleHeight()
        assertTrue("1x RouteStepsLoading circle height=$skeleton1x px should be 24 px", skeleton1x in 22..26)

        fontScale = 2f
        sheetAt = SheetStop.Lowest
        stepUi = RouteFixtures.ui(RouteFixtures.directions(shownStep = 4))
        compose.waitForIdle()
        val preview2x = stepPreviewIconHeight()
        assertTrue(
            "2x StepPreview icon height=$preview2x px should scale (~1.5x from $preview1x px, >= 19 px)",
            preview2x >= 19 && preview2x > preview1x,
        )

        sheetAt = SheetStop.Full
        compose.waitForIdle()
        val row2x = stepRowIconHeight()
        assertTrue(
            "2x RouteStepRow icon height=$row2x px should scale (~1.5x from $row1x px, >= 19 px)",
            row2x >= 19 && row2x > row1x,
        )

        stepUi = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding))
        compose.waitForIdle()
        val skeleton2x = skeletonCircleHeight()
        assertTrue(
            "2x RouteStepsLoading circle height=$skeleton2x px should scale (> $skeleton1x px, >= 34 px)",
            skeleton2x >= 34 && skeleton2x > skeleton1x,
        )
    }
}

/** Route planning on a wide screen: the route panel over the side panel, which holds the route's time, Start, More and the steps. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w1280dp-h800dp-notnight-mdpi")
class RoutePlanningWideTest {
    @get:Rule
    val compose = createComposeRule()

    private val tapped = mutableListOf<String>()

    @Test
    fun theRoutePanelSitsOverTheSidePanelWithTheRouteAndItsSteps() {
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(tapped = tapped)) } }
        compose.waitForIdle()
        val back = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        val time = compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertIsDisplayed().getUnclippedBoundsInRoot()
        val walk = compose.onNode(hasText("Walk") and hasClickAction()).getUnclippedBoundsInRoot()
        assertTrue("the route's time is under the tabs", time.top > walk.bottom)
        assertTrue("both are in the panel's 400 dp at the start", back.left.value < 60f && walk.right.value <= 416f + 1f)
        // No handle on a wide screen: the steps are listed under the time at once.
        compose.onNodeWithContentDescription(SHEET_HANDLE).assertDoesNotExist()
        compose.onNodeWithText("Turn right onto Museumstrasse.").assertIsDisplayed().performClick()
        compose.onNode(hasText("Start") and hasClickAction() and !hasContentDescription("Start: Your location")).performClick()
        assertEquals(listOf("step 1", "start"), tapped)
        // A tapped step is marked in the list; the time stays at the panel's top.
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertIsDisplayed()
    }

    @Test
    fun askedForAgainThePanelKeepsItsHeightWithGreyRowsForTheSteps() {
        var route by mutableStateOf(RouteFixtures.ui(tapped = tapped))
        compose.setContent { PubkyMapsTheme { RouteScreen(route) } }
        compose.waitForIdle()
        val pane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Directions to Kunsthaus Zürich")
        val found = compose.onNode(pane).getUnclippedBoundsInRoot()
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding, TravelMode.Bike), tapped = tapped)
        compose.waitForIdle()
        compose.onNodeWithText("Turn right onto Museumstrasse.").assertDoesNotExist()
        val asked = compose.onNode(pane).getUnclippedBoundsInRoot()
        assertEquals((found.bottom - found.top).value, (asked.bottom - asked.top).value, 1f)
        // A route that cannot come has no rows to keep.
        route = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Unreachable), tapped = tapped)
        compose.waitForIdle()
        val failed = compose.onNode(pane).getUnclippedBoundsInRoot()
        assertTrue("the panel is as high as its line: ${failed.bottom - failed.top}", (failed.bottom - failed.top).value < 120f)
    }

    @Test
    fun carRouteShowsTollStatusStepTagAndCountryVehicleNotices() {
        val tolledSteps =
            listOf(
                RouteStep("Drive north.", Turn.Depart, 35.0, RouteFixtures.hb, 0, toll = false),
                RouteStep("Take A1 motorway.", Turn.Merge, 1_200.0, RouteFixtures.hb, 0, toll = true),
                RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, RouteFixtures.kunsthaus, 1),
            )
        val tolledRoute = RouteFixtures.route.copy(steps = tolledSteps, hasToll = true)
        var ui by mutableStateOf(
            RouteFixtures.ui(
                RouteFixtures
                    .directions(status = RouteStatus.Found(tolledRoute, "s"), mode = TravelMode.Car)
                    .copy(
                        vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.9, weightTonnes = 4.2, avoidTolls = true),
                        routeCountries = setOf("CH", "FR"),
                        tolledCountries = setOf("FR"),
                        nonVignetteTollSteps = setOf(1),
                    ),
            ),
        )
        compose.setContent { PubkyMapsTheme { RouteScreen(ui) } }
        compose.waitForIdle()

        compose.onNodeWithText("Tolls on route — could not avoid").assertDoesNotExist()
        compose
            .onNodeWithText("Over 3.5 t: Swiss heavy vehicle charge applies\u00A0· Tolls, class 3 in France")
            .assertIsDisplayed()
        compose.onNodeWithText("1.2\u00A0km\u00A0· Toll").assertIsDisplayed()

        // While /trace_attributes is pending, both the toll line and step "Toll" tag stay hidden.
        ui =
            RouteFixtures.ui(
                RouteFixtures
                    .directions(status = RouteStatus.Found(tolledRoute, "s"), mode = TravelMode.Car)
                    .copy(tollsPending = true),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Includes tolls").assertDoesNotExist()
        compose.onNodeWithText("Motorway vignette needed").assertDoesNotExist()
        compose.onNodeWithText("1.2\u00A0km\u00A0· Toll").assertDoesNotExist()
        compose.onNodeWithText("1.2\u00A0km").assertIsDisplayed()

        // When /trace_attributes fails, plain "Includes tolls" shows without marking individual steps "Toll".
        ui =
            RouteFixtures.ui(
                RouteFixtures
                    .directions(status = RouteStatus.Found(tolledRoute, "s"), mode = TravelMode.Car)
                    .copy(tollsPending = false, nonVignetteTollSteps = null),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Includes tolls").assertIsDisplayed()
        compose.onNodeWithText("1.2\u00A0km\u00A0· Toll").assertDoesNotExist()
        compose.onNodeWithText("1.2\u00A0km").assertIsDisplayed()

        // Austria + Italy > 3.5 t keeps uncovered tolls visible alongside the Austrian notice.
        ui =
            RouteFixtures.ui(
                RouteFixtures
                    .directions(status = RouteStatus.Found(tolledRoute, "s"), mode = TravelMode.Car)
                    .copy(
                        vehicle = VehicleProfile(kind = VehicleKind.Motorhome, weightTonnes = 4.2),
                        routeCountries = setOf("AT", "IT"),
                        tolledCountries = setOf("AT", "IT"),
                        nonVignetteTollSteps = setOf(1),
                    ),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Over 3.5 t: GO-Box or toll needed in Austria\u00A0· Includes tolls").assertIsDisplayed()
        compose.onNodeWithText("1.2\u00A0km\u00A0· Toll").assertIsDisplayed()

        // Austria/RO/BG/MD up to 3.5 t shows "Vignette or toll needed" without "Toll" on steps.
        ui =
            RouteFixtures.ui(
                RouteFixtures
                    .directions(status = RouteStatus.Found(tolledRoute, "s"), mode = TravelMode.Car)
                    .copy(
                        routeCountries = setOf("AT"),
                        tolledCountries = setOf("AT"),
                        nonVignetteTollSteps = emptySet(),
                    ),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Vignette or toll needed").assertIsDisplayed()
        compose.onNodeWithText("1.2\u00A0km\u00A0· Toll").assertDoesNotExist()

        // Plain car in a List 1 vignette country shows "Motorway vignette needed" and hides "Toll" on its steps.
        ui =
            RouteFixtures.ui(
                RouteFixtures
                    .directions(status = RouteStatus.Found(tolledRoute, "s"), mode = TravelMode.Car)
                    .copy(
                        routeCountries = setOf("CH"),
                        tolledCountries = setOf("CH"),
                        nonVignetteTollSteps = emptySet(),
                    ),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Motorway vignette needed").assertIsDisplayed()
        compose.onNodeWithText("1.2\u00A0km\u00A0· Toll").assertDoesNotExist()
        compose.onNodeWithText("1.2\u00A0km").assertIsDisplayed()

        // Switching to a Van in Germany shows the HGV warning; switching to Bike hides car toll lines.
        ui =
            RouteFixtures.ui(
                RouteFixtures
                    .directions(status = RouteStatus.Found(tolledRoute.copy(hasToll = false), "s"), mode = TravelMode.Car)
                    .copy(
                        vehicle = VehicleProfile(kind = VehicleKind.Van, weightTonnes = 4.2),
                        routeCountries = setOf("DE"),
                    ),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Tolls on route — could not avoid").assertDoesNotExist()
        compose.onNodeWithText("Over 3.5 t van: German truck toll may apply").assertIsDisplayed()

        ui = RouteFixtures.ui(RouteFixtures.directions(status = RouteStatus.Found(tolledRoute, "s"), mode = TravelMode.Bike))
        compose.waitForIdle()
        compose.onNodeWithText("Includes tolls").assertDoesNotExist()
        compose.onNodeWithText("Motorway vignette needed").assertDoesNotExist()
        compose.onNodeWithText("1.2\u00A0km\u00A0· Toll").assertDoesNotExist()
        compose.onNodeWithText("1.2\u00A0km").assertIsDisplayed()
    }
}

/**
 * With Android's "Remove animations" (duration scale 0) route planning shows its end state as soon as
 * the change is composed: the panel in the bar's place, the route in the sheet, and the place again
 * after Back.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class RoutePlanningWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    private var route by mutableStateOf<DirectionsUi?>(null)
    private var stop by mutableStateOf(SheetStop.Half)
    private var search by mutableStateOf<StartSearch?>(null)

    private fun set(ui: DirectionsUi?) =
        compose.runOnUiThread {
            route = ui
            stop = if (ui != null) SheetStop.Lowest else SheetStop.Half
            Snapshot.sendApplyNotifications()
        }

    private fun searchFor(startSearch: StartSearch?) =
        compose.runOnUiThread {
            search = startSearch
            Snapshot.sendApplyNotifications()
        }

    /**
     * The frames a change takes to show without animations: one to compose it, one to measure the new
     * header, one each for the stop's new height and the sheet's move (each ends on its first frame),
     * one to lay out where they ended.
     */
    private fun fewFrames() = repeat(5) { compose.mainClock.advanceTimeByFrame() }

    private fun sheetHeight() = compose.onNodeWithTag("sheet").getUnclippedBoundsInRoot().let { it.bottom - it.top }

    @Test
    fun thePanelAndTheRouteAreThereAtOnceAndSoIsThePlaceAfterBack() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PubkyMapsTheme { RouteScreen(route, stop, { stop = it }, startSearch = search) } }
        fewFrames()
        compose.onNodeWithContentDescription("You").assertIsDisplayed()
        val placeHeight = sheetHeight()
        assertTrue("the place's sheet is up: $placeHeight", placeHeight.value > 200f)

        set(RouteFixtures.ui())
        fewFrames()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
        compose.onNodeWithContentDescription("You").assertDoesNotExist()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertIsDisplayed()
        compose.onNode(hasText("Directions") and hasClickAction()).assertDoesNotExist()
        assertEquals("the route's sheet is at its lowest stop", 108f, sheetHeight().value, 1f)

        // A step shown on the map: the step is in the header at once.
        set(RouteFixtures.ui(RouteFixtures.directions(shownStep = 1)))
        fewFrames()
        compose.onNodeWithText("Step 2 of 9\u00A0· 50\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertDoesNotExist()

        // A route asked for again and found again: the sheet stays at its lowest stop's height.
        set(RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding)))
        fewFrames()
        assertEquals("a route asked for", 108f, sheetHeight().value, 1f)
        set(RouteFixtures.ui())
        fewFrames()
        assertEquals("the route found", 108f, sheetHeight().value, 1f)

        // The search for an end is there at once, and what is under it out of TalkBack's reach.
        searchFor(
            StartSearch(
                MapSearch(SearchState(mode = SearchMode.Editing), recents = emptyList(), userLocation = null, actions = SearchActions()),
                hint = "Choose start",
                onYourLocation = {},
            ),
        )
        fewFrames()
        compose.onNodeWithText("Choose start").assertIsDisplayed()
        compose.onNode(hasText("Your location") and hasClickAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Swap start and destination").assertDoesNotExist()
        compose.onNodeWithContentDescription(SHEET_HANDLE).assertDoesNotExist()
        searchFor(null)
        fewFrames()
        compose.onNodeWithText("Choose start").assertDoesNotExist()
        compose.onNodeWithContentDescription("Swap start and destination").assertIsDisplayed()

        set(null)
        fewFrames()
        compose.onNodeWithContentDescription("You").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.onNode(hasText("Directions") and hasClickAction()).assertIsDisplayed()
        assertEquals(placeHeight.value, sheetHeight().value, 1f)
    }

    @Test
    fun tappingLowEmissionZoneLineShowsRulesHoursSourceDateAndMyVehicleAction() {
        var openedMyVehicle = false
        val munichZone =
            EmissionZone(
                id = "osm:r4016166",
                country = "DE",
                name = "Umweltzone München",
                isToll = false,
                unknownRule = false,
                vanOnly = false,
                zeroEmissionOnly = false,
                chargeNonCompliantOnly = false,
                dieselMinEuro = 5,
                petrolMinEuro = null,
                otherMinEuro = null,
                sticker = "de_green",
                weightMinTonnes = null,
                charge = "",
                hours = "24/7",
                validFrom = "",
                validTo = "",
                source = "Umweltbundesamt + OpenStreetMap",
                checkedDate = "2026-12-29",
                url = "https://stadt.muenchen.de/infos/umweltzone-muenchen.html",
                ruleNote = "Green sticker required; diesel Euro 5 or better",
            )
        val blockedWarning =
            RouteEmissionZoneWarning(
                severity = EmissionZoneSeverity.Blocked,
                line = "Munich: diesel below Euro 5 not allowed",
                details =
                    listOf(
                        RouteEmissionZoneDetail(
                            zone = munichZone,
                            shortName = "Munich",
                            crossing = ZoneCrossing.EndsInZone,
                            severity = EmissionZoneSeverity.Blocked,
                            ruleText = "Green sticker required; diesel Euro 5 or better",
                            hoursText = "24/7",
                            outOfHours = false,
                            needsEmissionClassAction = true,
                        ),
                    ),
                needsEmissionClassAction = true,
            )
        val ui =
            RouteFixtures.ui(
                RouteFixtures.directions(mode = TravelMode.Car).copy(
                    emissionZones = listOf(blockedWarning),
                ),
            )
        compose.setContent {
            CompositionLocalProvider(
                LocalRouteOptions provides
                    RouteOptions(
                        vehicle = VehicleProfile.Default,
                        onVehicleChange = {},
                        onOpenMyVehicle = { openedMyVehicle = true },
                    ),
            ) {
                PubkyMapsTheme { RouteScreen(ui, SheetStop.Lowest, {}, startSearch = null) }
            }
        }
        compose.onNodeWithText("Munich: diesel below Euro 5 not allowed").performClick()
        compose.onNodeWithText("Umweltzone München").assertIsDisplayed()
        compose.onNodeWithText("Destination is inside this zone.").assertIsDisplayed()
        compose.onNodeWithText("Active hours: 24/7").assertIsDisplayed()
        compose.onNodeWithText("Source: Umweltbundesamt + OpenStreetMap\u00A0· checked 2026-12-29").assertIsDisplayed()
        compose.onNodeWithText("Official rules").assertIsDisplayed()
        compose.onNodeWithText("My vehicle").performClick()
        assertTrue(openedMyVehicle)
    }

    @Test
    fun emissionBypassSummaryOffersUseDirectRouteAndDestinationInsideWarnsBeforeStart() {
        var usedDirect = false
        var started = false
        var parkAndRideTapped = false
        val bypassUi =
            RouteFixtures
                .ui(
                    RouteFixtures.directions(mode = TravelMode.Car).copy(
                        emissionBypass =
                            RouteEmissionBypass(
                                avoidedZoneNames = listOf("Berlin"),
                                extraSeconds = 900.0,
                                taken = true,
                                directRouteIndex = 0,
                                bypassRouteIndex = 1,
                            ),
                    ),
                ).copy(
                    onUseDirectRoute = { usedDirect = true },
                    onStart = { started = true },
                )
        var activeUi by mutableStateOf(bypassUi)
        compose.setContent {
            PubkyMapsTheme { RouteScreen(activeUi, SheetStop.Lowest, {}, startSearch = null) }
        }
        compose.onNodeWithText("Avoids Berlin zone, +15 min").assertIsDisplayed()
        compose.onNodeWithText("Use the direct route").performClick()
        assertTrue(usedDirect)

        val blockedDestZone =
            EmissionZone(
                id = "osm:r4016166",
                country = "DE",
                name = "Umweltzone München",
                dieselMinEuro = 5,
                hours = "24/7",
                source = "Umweltbundesamt",
                checkedDate = "2026-12-29",
                ruleNote = "Diesel Euro 5+ required",
            )
        val blockedWarning =
            RouteEmissionZoneWarning(
                severity = EmissionZoneSeverity.Blocked,
                line = "Munich: diesel below Euro 5 not allowed",
                details =
                    listOf(
                        RouteEmissionZoneDetail(
                            zone = blockedDestZone,
                            shortName = "Munich",
                            crossing = ZoneCrossing.EndsInZone,
                            severity = EmissionZoneSeverity.Blocked,
                            ruleText = "Diesel Euro 5+ required",
                            hoursText = "24/7",
                            outOfHours = false,
                            needsEmissionClassAction = false,
                        ),
                    ),
                needsEmissionClassAction = false,
            )
        val blockedDestUi =
            RouteFixtures
                .ui(
                    RouteFixtures.directions(mode = TravelMode.Car).copy(
                        emissionZones = listOf(blockedWarning),
                    ),
                ).copy(
                    onStart = { started = true },
                    onParkAndRide = { parkAndRideTapped = true },
                )
        activeUi = blockedDestUi
        compose.onNodeWithText("Destination is inside an emission zone").assertIsDisplayed()
        // Tapping Start warns before starting guidance.
        compose.onNodeWithText("Start").performClick()
        assertFalse(started)
        compose.onNodeWithText("Destination in Munich zone").assertIsDisplayed()
        compose.onNodeWithText("Park and ride outside zone").performClick()
        assertTrue(parkAndRideTapped)

        compose.onNodeWithText("Start").performClick()
        compose.onNodeWithText("Start anyway").performClick()
        assertTrue(started)
    }
}

/**
 * [CoroutineDispatcher] that holds each dispatched GPX-writing block until [releaseNext] runs it,
 * so tests can verify in-flight tap gating without wall-clock sleeps.
 */
private class HeldRouteGpxDispatcher : CoroutineDispatcher() {
    private val pending = ArrayDeque<Runnable>()
    var dispatches = 0
        private set

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        dispatches++
        pending += block
    }

    fun releaseNext() {
        check(pending.isNotEmpty()) { "no GPX task waiting" }
        pending.removeFirst().run()
    }
}
