package to.pubky.maps.android

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkStop
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.links.LinkedRoute
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.map.IncomingLinkedRouteEffect
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.StartSearch
import to.pubky.maps.map.isLinkedPlaceOpening
import to.pubky.maps.place.OPENING_LINK
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.MAX_ROUTE_STOPS
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteLeg
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.STOP_DRAG_HANDLE
import to.pubky.maps.routing.Turn
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import kotlin.math.abs

/**
 * Multi-stop route planning on phone and tablet: Add stop in the route panel, short reorderable
 * list with drag handles and TalkBack Move up / Move down / Remove actions, max 8 stops, per-stop
 * arrivals and leg-grouped steps in the route sheet, Choose on map & Bookmarks in stop search, and
 * Add stop beside Directions on another place's page.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class RouteStopsTest {
    @get:Rule
    val compose = createComposeRule()

    private val tapped = mutableListOf<String>()

    @Test
    fun zeroStopPanelHasAddStopButtonAndOpensSearch() {
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(tapped = tapped)) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Add stop").assertIsDisplayed().performClick()
        assertEquals(listOf("add stop"), tapped)
    }

    @Test
    fun oneStopPanelShowsRowsRemoveAndAddStopWithoutDragHandle() {
        val dir = RouteFixtures.directions(stops = listOf(RouteFixtures.stop1))
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(dir, tapped = tapped)) } }
        compose.waitForIdle()
        compose.onNodeWithText("Central").assertIsDisplayed()
        compose.onNodeWithText("Add stop").assertIsDisplayed()
        compose.onAllNodesWithTag(STOP_DRAG_HANDLE, useUnmergedTree = true).fetchSemanticsNodes().let {
            assertEquals("single stop needs no drag handle", 0, it.size)
        }
        compose.onNodeWithContentDescription("Remove Central").performClick()
        assertEquals(listOf("remove stop 0"), tapped)
    }

    @Test
    fun twoStopsPanelHasDragHandlesTalkBackActionsAndCommitsDragOnce() {
        val dir = RouteFixtures.directions(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2))
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(dir, tapped = tapped)) } }
        compose.waitForIdle()

        val handles = compose.onAllNodesWithTag(STOP_DRAG_HANDLE, useUnmergedTree = true)
        assertEquals(2, handles.fetchSemanticsNodes().size)

        // TalkBack custom actions on Stop 1 and Stop 2.
        val stop1Node = compose.onNodeWithContentDescription("Stop 1: Central").fetchSemanticsNode()
        val actions1 =
            stop1Node.config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .map { it.label }
        assertEquals(listOf("Move down", "Remove"), actions1)
        compose.runOnIdle { stop1Node.config[SemanticsActions.CustomActions].single { it.label == "Move down" }.action() }
        val stop2Node = compose.onNodeWithContentDescription("Stop 2: Conditorei Schober").fetchSemanticsNode()
        val actions2 =
            stop2Node.config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .map { it.label }
        assertEquals(listOf("Move up", "Remove"), actions2)
        compose.runOnIdle { stop2Node.config[SemanticsActions.CustomActions].single { it.label == "Move up" }.action() }
        compose.waitForIdle()
        assertEquals(listOf("move stop 0->1", "move stop 1->0"), tapped)

        // Dragging Stop 1's handle down past Stop 2 commits one moveStop on drop.
        tapped.clear()
        val h0 = handles[0].getUnclippedBoundsInRoot()
        val h1 = handles[1].getUnclippedBoundsInRoot()
        val dy = with(compose.density) { (h1.bottom - h0.top).toPx() }
        handles[0].performTouchInput { swipe(center, Offset(centerX, centerY + dy), durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(listOf("move stop 0->1"), tapped)
    }

    @Test
    fun eightStopsHidesAddStopRow() {
        val eightStops =
            (1..MAX_ROUTE_STOPS).map { i ->
                RouteStop("osm:node/${100 + i}", GeoPoint(47.37 + i * 0.001, 8.54), "Stop $i")
            }
        val dir = RouteFixtures.directions(stops = eightStops)
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(dir, tapped = tapped)) } }
        compose.waitForIdle()
        compose.onNodeWithText("Add stop").assertDoesNotExist()
    }

    @Test
    fun raisedSheetShowsPerStopArrivalsAndStepsGroupedByLeg() {
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
            )
        var stop by mutableStateOf(SheetStop.Half)
        val ui =
            RouteFixtures.ui(
                dir,
                arrival = "12:09",
                legArrivals = listOf("12:03", "12:07", "12:09"),
                tapped = tapped,
            )
        compose.setContent { PubkyMapsTheme { RouteScreen(ui, stop = stop, onStopChange = { stop = it }) } }
        compose.waitForIdle()

        // Total in header.
        compose.onNodeWithText("9 min · 2.5 km").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:09").assertIsDisplayed()
        // Per-stop arrival and leg summary in sheet body.
        compose.onNodeWithText("Stops").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:03 · 3 min · 820 m").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:07 · 4 min · 950 m").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:09 · 3 min · 680 m").assertIsDisplayed()
        // Steps grouped by leg, and tapping a step in leg 2 reports its global index.
        compose.onNodeWithText("To Central · 3 min · 820 m").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("To Conditorei Schober · 4 min · 950 m").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Head east onto Münstergasse.").performScrollTo().performClick()
        assertEquals(listOf("step 3"), tapped)
    }

    @Test
    fun startSearchOffersChooseOnMapAndBookmarks() {
        var chooseOnMap = 0
        var openSaved = 0
        val search =
            StartSearch(
                MapSearch(
                    SearchState(mode = SearchMode.Editing),
                    recents = emptyList(),
                    userLocation = null,
                    actions = SearchActions(onOpenSaved = { openSaved += 1 }),
                ),
                hint = "Add stop",
                onChooseOnMap = { chooseOnMap += 1 },
            )
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(), startSearch = search) } }
        compose.waitForIdle()
        compose.onNodeWithText("Add stop").assertIsDisplayed()
        compose.onNode(hasText("Choose on map") and hasClickAction()).assertIsDisplayed().performClick()
        compose.onNode(hasText("Bookmarks") and hasClickAction()).assertIsDisplayed().performClick()
        assertEquals(1, chooseOnMap)
        assertEquals(1, openSaved)
    }

    @Test
    fun placePageOffersAddStopBesideDirectionsWhileRouteIsOpen() {
        var added = 0
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(route = null, onAddStopToRoute = { added += 1 })
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Directions") and hasClickAction()).assertIsDisplayed()
        val addBtn = compose.onNode(hasText("Add stop") and hasClickAction()).assertIsDisplayed()
        val dirBounds = compose.onNode(hasText("Directions") and hasClickAction()).getUnclippedBoundsInRoot()
        val addBounds = addBtn.getUnclippedBoundsInRoot()
        assertTrue("Add stop sits beside Directions", addBounds.left >= dirBounds.right - dirBounds.left)
        addBtn.performClick()
        assertEquals(1, added)
    }

    @Test
    @Config(fontScale = 2f)
    fun placePageAddStopFallsBackCleanlyAtLargeFont() {
        var added = 0
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(route = null, onAddStopToRoute = { added += 1 })
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Directions") and hasClickAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Add stop").assertIsDisplayed().performClick()
        assertEquals(1, added)
    }

    private fun valhallaTwoLegDirections(shownStep: Int? = null): to.pubky.maps.routing.Directions {
        val valhallaMultiStop =
            Route(
                points = listOf(RouteFixtures.hb, RouteFixtures.stop1.point, RouteFixtures.kunsthaus),
                seconds = 330.0,
                meters = 1_500.0,
                steps =
                    listOf(
                        RouteStep("Drive south.", Turn.Depart, 820.0, RouteFixtures.hb, 0),
                        RouteStep("Your destination is on the left.", Turn.Arrive, 0.0, RouteFixtures.stop1.point, 1),
                        RouteStep("Continue onto Heimplatz.", Turn.Depart, 680.0, RouteFixtures.stop1.point, 1),
                        RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, RouteFixtures.kunsthaus, 2),
                    ),
                legs =
                    listOf(
                        RouteLeg(seconds = 180.0, meters = 820.0, stepRange = 0 until 2, endPointIndex = 1),
                        RouteLeg(seconds = 150.0, meters = 680.0, stepRange = 2 until 4, endPointIndex = 2),
                    ),
            )
        return RouteFixtures.directions(
            status = RouteStatus.Found(valhallaMultiStop, "https://valhalla1.openstreetmap.de"),
            stops = listOf(RouteFixtures.stop1),
            shownStep = shownStep,
        )
    }

    @Test
    fun intermediateArriveStepRewritesValhallaDestinationTextInStepList() {
        compose.setContent {
            PubkyMapsTheme { RouteScreen(RouteFixtures.ui(valhallaTwoLegDirections()), stop = SheetStop.Half) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Arrive at Central.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Your destination is on the left.").assertDoesNotExist()
        compose.onNodeWithText("Your destination is on the right.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun intermediateArriveStepRewritesValhallaDestinationTextInStepPreview() {
        compose.setContent {
            PubkyMapsTheme { RouteScreen(RouteFixtures.ui(valhallaTwoLegDirections(shownStep = 1)), stop = SheetStop.Lowest) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Step 2 of 4").assertIsDisplayed()
        compose.onAllNodesWithText("Arrive at Central.").onFirst().assertIsDisplayed()
    }

    @Test
    @Config(fontScale = 2f)
    fun largeFontStopsAlignLeadingIconsAndWrapLongStopNames() {
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
            )
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    RouteFixtures.ui(
                        dir,
                        arrival = "12:09",
                        legArrivals = listOf("12:03", "12:07", "12:09"),
                        tapped = tapped,
                    ),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()

        // All rows in the route panel's waypoints list align on the same text start column.
        fun panelTextLeft(label: String): Float =
            compose
                .onAllNodes(hasText(label), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .first()
                .boundsInRoot.left
        val startLeft = panelTextLeft("Your location")
        for (label in listOf("Your location", "Central", "Conditorei Schober", "Kunsthaus Zürich", "Add stop")) {
            compose.onAllNodes(hasText(label), useUnmergedTree = true).onFirst().assertIsDisplayed()
            val left = panelTextLeft(label)
            assertTrue("$label left=$left should align with Your location left=$startLeft", abs(left - startLeft) <= 1f)
        }

        // Long intermediate stop names wrap instead of cutting to "Conditor..." at 200% font.
        val stop2Node = compose.onAllNodes(hasText("Conditorei Schober"), useUnmergedTree = true).fetchSemanticsNodes().first()
        val layouts = mutableListOf<TextLayoutResult>()
        stop2Node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        assertFalse("Conditorei Schober is cut", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))

        // Sheet Stops section also aligns intermediate stop badges with the destination icon.
        fun sheetRowTextLeft(label: String): Float {
            val node = compose.onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag("sheet")), useUnmergedTree = true).onFirst()
            node.performScrollTo()
            return node.fetchSemanticsNode().boundsInRoot.left
        }
        val sheetEndLeft = sheetRowTextLeft("Kunsthaus Zürich")
        for (label in listOf("Central", "Conditorei Schober")) {
            val left = sheetRowTextLeft(label)
            assertTrue("sheet $label left=$left should align with destination left=$sheetEndLeft", abs(left - sheetEndLeft) <= 1f)
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-notnight-mdpi")
    fun landscapePhoneStopsRoutePanelLeavesSidePanelVisible() {
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
            )
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    RouteFixtures.ui(
                        dir,
                        arrival = "12:09",
                        legArrivals = listOf("12:03", "12:07", "12:09"),
                        tapped = tapped,
                    ),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("9 min · 2.5 km").assertIsDisplayed()
        val startBounds = compose.onNode(hasText("Start") and hasClickAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Start button bottom ${startBounds.bottom} must fit within 360 dp height", startBounds.bottom.value <= 360f)
        assertTrue(
            "Start button height ${startBounds.bottom - startBounds.top} must not be crushed",
            (startBounds.bottom - startBounds.top).value >= 36f,
        )
    }

    @Test
    fun tappingStopInSheetStopsSectionSelectsItsArrivalStep() {
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
            )
        compose.setContent {
            PubkyMapsTheme {
                RouteScreen(
                    RouteFixtures.ui(
                        dir,
                        arrival = "12:09",
                        legArrivals = listOf("12:03", "12:07", "12:09"),
                        tapped = tapped,
                    ),
                    stop = SheetStop.Full,
                )
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("Central") and hasAnyAncestor(hasTestTag("sheet"))).onFirst().performClick()
        compose.onAllNodes(hasText("Kunsthaus Zürich") and hasAnyAncestor(hasTestTag("sheet"))).onFirst().performClick()
        assertEquals(listOf("step 2", "step 7"), tapped)
    }

    @Test
    fun emptyStepRangeStopRowInSheetIsNonInteractiveAndHasNoSelectedSemantics() {
        val emptyLegRoute =
            Route(
                points = listOf(RouteFixtures.hb, RouteFixtures.stop1.point, RouteFixtures.kunsthaus),
                seconds = 330.0,
                meters = 1_500.0,
                steps = RouteFixtures.multiStopSteps.take(2),
                legs =
                    listOf(
                        RouteLeg(seconds = 180.0, meters = 820.0, stepRange = IntRange.EMPTY, endPointIndex = 1),
                        RouteLeg(seconds = 150.0, meters = 680.0, stepRange = 0 until 2, endPointIndex = 2),
                    ),
            )
        val dir =
            RouteFixtures.directions(
                status = RouteStatus.Found(emptyLegRoute, "https://valhalla1.openstreetmap.de"),
                stops = listOf(RouteFixtures.stop1),
            )
        compose.setContent {
            PubkyMapsTheme { RouteScreen(RouteFixtures.ui(dir, tapped = tapped), stop = SheetStop.Half) }
        }
        compose.waitForIdle()
        val stopRow =
            compose
                .onAllNodes(hasText("Central") and hasAnyAncestor(hasTestTag("sheet")))
                .onFirst()
                .fetchSemanticsNode()
        assertEquals(null, stopRow.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(null, stopRow.config.getOrNull(SemanticsActions.OnClick))
    }

    @Test
    fun threeStopsShowBestOrderAndMoreListsOpenInApps() {
        val dir = RouteFixtures.directions(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2, RouteFixtures.stop3))
        val openIn =
            listOf(
                OpenInAction(
                    app = OpenInApp.GoogleMaps,
                    title = "Google Maps",
                    uri = "https://www.google.com/maps/dir/?api=1&waypoints=47.3748,8.5435&destination=47.3702,8.5486",
                    packageName = null,
                    inBrowser = true,
                ),
            )
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(dir, tapped = tapped, openIn = openIn)) } }
        compose.waitForIdle()

        compose.onNodeWithText("Best order").assertIsDisplayed().performClick()
        assertEquals(listOf("optimize stops"), tapped)

        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Open in Google Maps").assertIsDisplayed().performClick()
        assertEquals(listOf("optimize stops", "open in Google Maps"), tapped)
    }

    @Test
    fun twoStopsHideBestOrderAndFindingDisablesBestOrder() {
        var dir by mutableStateOf(RouteFixtures.directions(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)))
        compose.setContent { PubkyMapsTheme { RouteScreen(RouteFixtures.ui(dir, tapped = tapped)) } }
        compose.waitForIdle()
        compose.onNodeWithText("Best order").assertDoesNotExist()

        dir =
            RouteFixtures.directions(
                status = RouteStatus.Finding,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2, RouteFixtures.stop3),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Best order").assertIsDisplayed().performClick()
        assertTrue(tapped.isEmpty())
    }

    @Test
    fun incomingRouteLinkClosesOpenSearchAndSurvivesRecreationDuringLookup() {
        val restoration = StateRestorationTester(compose)
        var linkedPlace by mutableStateOf(
            LinkedPlaceState(
                place = PlaceRef("geo:47.3702,8.5486", "Kunsthaus", null, null, PlaceSource.LinkText),
                provider = LinkProvider.Google,
                placedAt = 100L,
                route =
                    LinkedRoute(
                        origin = null,
                        waypoints = listOf(LinkStop(GeoPoint(47.3748, 8.5435), "Central", null)),
                        destination = LinkStop(null, null, "Kunsthaus"),
                        mode = null,
                    ),
            ),
        )
        var searchOpen by mutableStateOf(true)
        var closedCount = 0
        var gate = CompletableDeferred<Unit>()
        val opened = mutableListOf<String>()
        var dir: DirectionsController? = null

        restoration.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                dir ?: DirectionsController(
                    Routing { _, _ -> RouteAnswer.Found(Route(emptyList(), 60.0, 200.0), "s") },
                    scope,
                ).also { dir = it }
            IncomingLinkedRouteEffect(
                linkedPlace = linkedPlace,
                searchOpen = searchOpen,
                closeSearch = { searchOpen = false },
                directions = controller,
                ready = true,
                geocode = { q ->
                    gate.await()
                    PlaceRef("geo:47.3702,8.5486", q, GeoPoint(47.3702, 8.5486), null, PlaceSource.Photon)
                },
                closeLinkedPlace = {
                    closedCount++
                    linkedPlace = LinkedPlaceState(placedAt = linkedPlace.placedAt)
                },
                onResolved = { dest, pt, stops, _ -> opened += "${dest.uri}:${stops.size}:$pt" },
                showMessage = {},
            )
        }
        compose.waitForIdle()
        // Search was closed immediately rather than dropping the link, and lookup is waiting on gate.
        assertFalse(searchOpen)
        assertTrue(opened.isEmpty())

        // Recreate while lookup is still suspended; replace gate so the resumed lookup finishes.
        gate = CompletableDeferred<Unit>().apply { complete(Unit) }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertEquals(listOf("geo:47.3702,8.5486:1:GeoPoint(lat=47.3702, lon=8.5486)"), opened)
        assertEquals(1, closedCount)
    }

    @Test
    fun incomingRouteLinkKeepsDestinationNotFoundSnackbarAfterClosingLinkedPlace() {
        var linkedPlace by mutableStateOf(
            LinkedPlaceState(
                place = PlaceRef("https://www.google.com/maps/dir/Central/Nowhere", "Nowhere", null, null, PlaceSource.LinkText),
                provider = LinkProvider.Google,
                placedAt = 200L,
                route =
                    LinkedRoute(
                        origin = null,
                        waypoints = listOf(LinkStop(GeoPoint(47.3748, 8.5435), "Central", null)),
                        destination = LinkStop(null, "Nowhere", "Nowhere"),
                        mode = null,
                    ),
            ),
        )
        val snackbarHostState = SnackbarHostState()
        compose.setContent {
            PubkyMapsTheme {
                val scope = rememberCoroutineScope()
                val controller =
                    remember {
                        DirectionsController(
                            Routing { _, _ -> RouteAnswer.Found(Route(emptyList(), 60.0, 200.0), "s") },
                            scope,
                        )
                    }
                IncomingLinkedRouteEffect(
                    linkedPlace = linkedPlace,
                    searchOpen = false,
                    closeSearch = {},
                    directions = controller,
                    ready = true,
                    geocode = { null },
                    closeLinkedPlace = { linkedPlace = LinkedPlaceState(placedAt = linkedPlace.placedAt) },
                    onResolved = { _, _, _, _ -> },
                    showMessage = { snackbarHostState.showSnackbar(it) },
                )
                SnackbarHost(hostState = snackbarHostState)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Could not find the destination").assertIsDisplayed()
    }

    @Test
    fun incomingRouteLinkKeepsMissingStopSnackbarAfterClosingLinkedPlace() {
        var linkedPlace by mutableStateOf(
            LinkedPlaceState(
                place =
                    PlaceRef(
                        "https://www.google.com/maps/dir/Central/Missing+Stop/Kunsthaus",
                        "Kunsthaus",
                        null,
                        null,
                        PlaceSource.LinkText,
                    ),
                provider = LinkProvider.Google,
                placedAt = 201L,
                route =
                    LinkedRoute(
                        origin = null,
                        waypoints = listOf(LinkStop(null, "Missing Stop", "Missing Stop")),
                        destination = LinkStop(null, "Kunsthaus", "Kunsthaus"),
                        mode = null,
                    ),
            ),
        )
        val snackbarHostState = SnackbarHostState()
        val opened = mutableListOf<String>()
        compose.setContent {
            PubkyMapsTheme {
                val scope = rememberCoroutineScope()
                val controller =
                    remember {
                        DirectionsController(
                            Routing { _, _ -> RouteAnswer.Found(Route(emptyList(), 60.0, 200.0), "s") },
                            scope,
                        )
                    }
                IncomingLinkedRouteEffect(
                    linkedPlace = linkedPlace,
                    searchOpen = false,
                    closeSearch = {},
                    directions = controller,
                    ready = true,
                    geocode = { q ->
                        if (q == "Kunsthaus") {
                            PlaceRef("geo:47.3702,8.5486", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Photon)
                        } else {
                            null
                        }
                    },
                    closeLinkedPlace = { linkedPlace = LinkedPlaceState(placedAt = linkedPlace.placedAt) },
                    onResolved = { dest, _, stops, _ -> opened += "${dest.uri}:${stops.size}" },
                    showMessage = { snackbarHostState.showSnackbar(it) },
                )
                SnackbarHost(hostState = snackbarHostState)
            }
        }
        compose.waitForIdle()
        assertEquals(listOf("geo:47.3702,8.5486:0"), opened)
        compose.onNodeWithText("Could not find one or more stops").assertIsDisplayed()
    }

    @Test
    fun incomingRouteLinkShowsOpeningSheetWhileStopsResolve() {
        var linkedPlace by mutableStateOf(
            LinkedPlaceState(
                place = PlaceRef("https://www.google.com/maps/dir/Missing/Kunsthaus", "Kunsthaus", null, null, PlaceSource.LinkText),
                provider = LinkProvider.Google,
                placedAt = 202L,
                route =
                    LinkedRoute(
                        origin = null,
                        waypoints = listOf(LinkStop(null, "Missing", "Missing")),
                        destination = LinkStop(null, "Kunsthaus", "Kunsthaus"),
                        mode = null,
                    ),
            ),
        )
        val snackbarHostState = SnackbarHostState()
        val gate = CompletableDeferred<Unit>()
        var resolvedPlace by mutableStateOf<PlaceRef?>(null)
        compose.setContent {
            PubkyMapsTheme {
                val scope = rememberCoroutineScope()
                val controller =
                    remember {
                        DirectionsController(
                            Routing { _, _ -> RouteAnswer.Found(Route(emptyList(), 60.0, 200.0), "s") },
                            scope,
                        )
                    }
                IncomingLinkedRouteEffect(
                    linkedPlace = linkedPlace,
                    searchOpen = false,
                    closeSearch = {},
                    directions = controller,
                    ready = true,
                    geocode = { q ->
                        gate.await()
                        if (q == "Kunsthaus") {
                            PlaceRef("geo:47.3702,8.5486", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Photon)
                        } else {
                            null
                        }
                    },
                    closeLinkedPlace = { linkedPlace = LinkedPlaceState(placedAt = linkedPlace.placedAt) },
                    onResolved = { dest, destPoint, stops, _ ->
                        resolvedPlace = dest
                        controller.start(dest.uri, destPoint, destPoint, placeOsm = dest.osm, stops = stops)
                    },
                    showMessage = { snackbarHostState.showSnackbar(it) },
                )
                PlaceholderMap(
                    placePage =
                        when {
                            isLinkedPlaceOpening(linkedPlace, hasDirections = true) -> {
                                placeSlot(null, stop = SheetStop.Lowest)
                            }

                            resolvedPlace != null -> {
                                placeSlot(PlacePageState(resolvedPlace!!), stop = SheetStop.Lowest)
                            }

                            else -> {
                                null
                            }
                        },
                )
                SnackbarHost(hostState = snackbarHostState)
            }
        }
        compose.waitForIdle()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, OPENING_LINK)).assertExists()
        compose.onNodeWithContentDescription(LOADING).assertExists()

        gate.complete(Unit)
        compose.waitForIdle()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, OPENING_LINK)).assertDoesNotExist()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Kunsthaus")).assertExists()
        compose.onNodeWithText("Could not find one or more stops").assertIsDisplayed()
    }
}
