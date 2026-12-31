package to.pubky.maps.android

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkStop
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.LinkedRoute
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.map.CollectionMapConfig
import to.pubky.maps.map.CollectionMapPlace
import to.pubky.maps.map.HandleLinkedPlaceEffect
import to.pubky.maps.map.IncomingLinkedRouteEffect
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.ShownCollection
import to.pubky.maps.map.StartSearch
import to.pubky.maps.map.isLinkedPlaceOpening
import to.pubky.maps.map.rememberCollectionMapSlot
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
import to.pubky.maps.ui.Space
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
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
        compose.onNodeWithText("9\u00A0min\u00A0· 2.5\u00A0km").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:09").assertIsDisplayed()
        // Per-stop arrival and leg summary in sheet body.
        compose.onNodeWithText("Stops").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:03\u00A0· 3\u00A0min\u00A0· 820\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:07\u00A0· 4\u00A0min\u00A0· 950\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:09\u00A0· 3\u00A0min\u00A0· 680\u00A0m").assertIsDisplayed()
        // Steps grouped by leg, and tapping a step in leg 2 reports its global index.
        compose.onNodeWithText("To Central\u00A0· 3\u00A0min\u00A0· 820\u00A0m").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("To Conditorei Schober\u00A0· 4\u00A0min\u00A0· 950\u00A0m").performScrollTo().assertIsDisplayed()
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
    fun routeStepListAlignsStepTextWithStopsAtAllFontScalesInLtrAndRtl() {
        var fontScale by mutableStateOf(0.85f)
        var layoutDirection by mutableStateOf(LayoutDirection.Ltr)
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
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
        }
        compose.waitForIdle()

        fun sheetTextBounds(label: String): androidx.compose.ui.unit.DpRect {
            val node = compose.onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag("sheet")), useUnmergedTree = true).onFirst()
            node.performScrollTo()
            return node.getUnclippedBoundsInRoot()
        }

        val mismatches = mutableListOf<String>()

        fun checkAligned(caseLabel: String) {
            compose.waitForIdle()
            val stopBounds = sheetTextBounds("Central")
            val destBounds = sheetTextBounds("Kunsthaus Zürich")
            val stepBounds = sheetTextBounds("Drive south onto Bahnhofquai.")
            if (layoutDirection == LayoutDirection.Ltr) {
                if (abs((stepBounds.left - stopBounds.left).value) > 1f) {
                    mismatches += "$caseLabel LTR: step left=${stepBounds.left} != stop left=${stopBounds.left}"
                }
                if (abs((destBounds.left - stopBounds.left).value) > 1f) {
                    mismatches += "$caseLabel LTR: dest left=${destBounds.left} != stop left=${stopBounds.left}"
                }
            } else {
                if (abs((stepBounds.right - stopBounds.right).value) > 1f) {
                    mismatches += "$caseLabel RTL: step right=${stepBounds.right} != stop right=${stopBounds.right}"
                }
                if (abs((destBounds.right - stopBounds.right).value) > 1f) {
                    mismatches += "$caseLabel RTL: dest right=${destBounds.right} != stop right=${stopBounds.right}"
                }
            }
        }

        for (scale in listOf(0.85f, 1.0f, 1.5f, 2.0f)) {
            fontScale = scale
            layoutDirection = LayoutDirection.Ltr
            checkAligned("fontScale=$scale")
            layoutDirection = LayoutDirection.Rtl
            checkAligned("fontScale=$scale")
        }
        assertEquals(emptyList<String>(), mismatches)
    }

    @Test
    fun singleLegRouteStepRowKeepsStepIconWidthWithoutMultiStopSlot() {
        var fontScale by mutableStateOf(0.85f)
        val dir = RouteFixtures.directions(status = RouteFixtures.found, stops = emptyList())
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme { RouteScreen(RouteFixtures.ui(dir), stop = SheetStop.Full) }
            }
        }
        compose.waitForIdle()

        val node =
            compose
                .onAllNodes(hasText("Drive north.") and hasAnyAncestor(hasTestTag("sheet")), useUnmergedTree = true)
                .onFirst()
                .performScrollTo()
        val smallLeft = node.getUnclippedBoundsInRoot().left
        assertTrue("0.85x single-leg step left=$smallLeft should use 20.4 dp icon slot (~52 dp)", abs(smallLeft.value - 52f) <= 1f)

        fontScale = 1.5f
        compose.waitForIdle()
        val midLeft = node.getUnclippedBoundsInRoot().left
        assertTrue("1.5x single-leg step left=$midLeft should use 28 dp (24 sp) icon slot (~60 dp)", abs(midLeft.value - 60f) <= 1f)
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
        compose.onNodeWithText("9\u00A0min\u00A0· 2.5\u00A0km").assertIsDisplayed()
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
    @Config(fontScale = 2f)
    fun largeFontBestOrderAlignsWithAddStopAndStopsInLtrAndRtl() {
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2, RouteFixtures.stop3),
            )
        var layoutDirection by mutableStateOf(LayoutDirection.Ltr)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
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
        }
        compose.waitForIdle()

        val addRow = compose.onNodeWithText("Add stop").assertIsDisplayed().getUnclippedBoundsInRoot()
        val bestRow = compose.onNodeWithText("Best order").assertIsDisplayed().getUnclippedBoundsInRoot()
        val addText = compose.onNodeWithText("Add stop", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val bestText = compose.onNodeWithText("Best order", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Best order ($bestRow) should wrap below Add stop ($addRow) at 200 % font", bestRow.top >= addRow.bottom)
        assertTrue("Best order ($bestRow) touch target height < 48 dp", (bestRow.bottom - bestRow.top).value >= 48f)
        assertTrue(
            "Best order text left (${bestText.left}) should align with Add stop text left (${addText.left})",
            abs((bestText.left - addText.left).value) <= 1f,
        )
        for (label in listOf("Your location", "Kunsthaus Zürich")) {
            val rowLeft =
                compose
                    .onAllNodes(hasText(label), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .first()
                    .boundsInRoot.left
            assertTrue(
                "Best order text left (${bestText.left}) should align with $label ($rowLeft)",
                abs(bestText.left.value * compose.density.density - rowLeft) <= compose.density.density,
            )
        }
        assertEquals(48f, (bestText.left - bestRow.left).value, 1f)
        val iconHeight = bestOrderIconHeightPx(leadingSlot = 36.dp)
        assertTrue("200 % font Best order icon height=$iconHeight px should scale via LabelIcon (21..26 px)", iconHeight in 21..26)

        val bestLayouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText("Best order", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(bestLayouts)
        val layout = bestLayouts.single()
        assertFalse("Best order cut at 200 % font", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))

        layoutDirection = LayoutDirection.Rtl
        compose.waitForIdle()
        val rtlAddText = compose.onNodeWithText("Add stop", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val rtlBestText = compose.onNodeWithText("Best order", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val rtlBestRow = compose.onNodeWithText("Best order").getUnclippedBoundsInRoot()
        assertTrue(
            "RTL Best order text right (${rtlBestText.right}) should align with Add stop right (${rtlAddText.right})",
            abs((rtlBestText.right - rtlAddText.right).value) <= 1f,
        )
        assertEquals(48f, (rtlBestRow.right - rtlBestText.right).value, 1f)
    }

    @Test
    fun normalFontBestOrderSitsBesideAddStopWithMatchingLeadingSlot() {
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2, RouteFixtures.stop3),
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

        val addRow = compose.onNodeWithText("Add stop").assertIsDisplayed().getUnclippedBoundsInRoot()
        val bestRow = compose.onNodeWithText("Best order").assertIsDisplayed().getUnclippedBoundsInRoot()
        val bestText = compose.onNodeWithText("Best order", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Add stop and Best order should share one row at 100 % font ($addRow vs $bestRow)", bestRow.top < addRow.bottom)
        assertTrue("Best order ($bestRow) touch target height < 48 dp", (bestRow.bottom - bestRow.top).value >= 48f)
        // 4 dp start padding + 24 dp leading slot + 8 dp Space.sm.
        assertEquals(36f, (bestText.left - bestRow.left).value, 1f)
        val iconHeight = coloredIconHeightPx(compose.onNodeWithText("Best order"), leadingSlot = 24.dp) { c -> c.green > c.red + 0.05f }
        assertTrue("100 % font Best order icon height=$iconHeight px should stay near 18 dp (13..20 px)", iconHeight in 13..20)
    }

    @Test
    fun waypointStartEndAndAddStopIconsScaleAtLargeFontWhileNormalFontIsUnchanged() {
        var fontScale by mutableStateOf(1f)
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2, RouteFixtures.stop3),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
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
        }
        compose.waitForIdle()

        val start1x =
            coloredIconHeightPx(
                compose.onNodeWithContentDescription("Start: Your location"),
                leadingSlot = 24.dp,
            ) { c -> c.green > c.red + 0.05f }
        val end1x =
            coloredIconHeightPx(
                compose.onNodeWithContentDescription("Destination: Kunsthaus Zürich"),
                leadingSlot = 24.dp,
            ) { c -> c.red > c.green + 0.05f }
        val add1x =
            coloredIconHeightPx(
                compose.onNodeWithText("Add stop"),
                leadingSlot = 24.dp,
            ) { c -> c.green > c.red + 0.05f }
        assertTrue("1x WaypointStartIcon height=$start1x px should stay near 18 dp (13..20 px)", start1x in 13..20)
        assertTrue("1x WaypointEndIcon height=$end1x px should stay near 20 dp (15..22 px)", end1x in 15..22)
        assertTrue("1x Add stop icon height=$add1x px should stay near 24 dp (14..24 px)", add1x in 14..24)

        fontScale = 2f
        compose.waitForIdle()

        val start2x =
            coloredIconHeightPx(
                compose.onNodeWithContentDescription("Start: Your location"),
                leadingSlot = 36.dp,
            ) { c -> c.green > c.red + 0.05f }
        val end2x =
            coloredIconHeightPx(
                compose.onNodeWithContentDescription("Destination: Kunsthaus Zürich"),
                leadingSlot = 36.dp,
            ) { c -> c.red > c.green + 0.05f }
        val add2x =
            coloredIconHeightPx(
                compose.onNodeWithText("Add stop"),
                leadingSlot = 36.dp,
            ) { c -> c.green > c.red + 0.05f }
        assertTrue(
            "2x WaypointStartIcon height=$start2x px should scale via LabelIcon (> $start1x px, >= 22 px)",
            start2x >= 22 && start2x > start1x,
        )
        assertTrue(
            "2x WaypointEndIcon height=$end2x px should scale via 20.sp (> $end1x px, >= 25 px)",
            end2x >= 25 && end2x > end1x,
        )
        assertTrue(
            "2x Add stop icon height=$add2x px should scale via 24.sp (> $add1x px, >= 22 px)",
            add2x >= 22 && add2x > add1x,
        )
    }

    private fun bestOrderIconHeightPx(leadingSlot: Dp): Int =
        coloredIconHeightPx(compose.onNodeWithText("Best order"), leadingSlot) { c -> c.green > c.red + 0.05f }

    private fun coloredIconHeightPx(
        node: androidx.compose.ui.test.SemanticsNodeInteraction,
        leadingSlot: Dp,
        matches: (androidx.compose.ui.graphics.Color) -> Boolean,
    ): Int {
        val pixels = node.captureToImage().toPixelMap()
        val xStart = with(compose.density) { Space.xs.roundToPx() }.coerceIn(0, pixels.width)
        val xEnd = with(compose.density) { (Space.xs + leadingSlot).roundToPx() }.coerceAtMost(pixels.width)
        var minY = Int.MAX_VALUE
        var maxY = -1
        for (y in 0 until pixels.height) {
            for (x in xStart until xEnd) {
                val c = pixels[x, y]
                if (c.alpha > 0.2f && matches(c)) {
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxY >= minY) maxY - minY + 1 else 0
    }

    @Test
    @Config(fontScale = 2f, qualifiers = "w320dp-h640dp-notnight-mdpi")
    fun narrowLargeFontBestOrderWrapsWithoutEllipsis() {
        val dir =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2, RouteFixtures.stop3),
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
        val bestRow = compose.onNodeWithText("Best order").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Best order ($bestRow) touch target height < 48 dp", (bestRow.bottom - bestRow.top).value >= 48f)
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText("Best order", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        val layout = layouts.single()
        assertFalse("Best order cut on 320 dp phone", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))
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
                    Routing { _, _ ->
                        RouteAnswer.Found(
                            Route(listOf(GeoPoint(47.3740, 8.5440), GeoPoint(47.3748, 8.5435)), 60.0, 200.0),
                            "s",
                        )
                    },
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

    @Test
    fun linkedPlaceRoutePlanningSurvivesRecreationWithoutClosingDirections() {
        val restoration = StateRestorationTester(compose)
        val place = PlaceRef("geo:47.3702,8.5486", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.LinkText)
        val linkedPlace = LinkedPlaceState(place = place, generation = 1, placedAt = 100L)
        var dir: DirectionsController? = null

        restoration.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                dir ?: DirectionsController(
                    Routing { _, _ ->
                        RouteAnswer.Found(
                            Route(listOf(GeoPoint(47.3740, 8.5440), GeoPoint(47.3748, 8.5435)), 60.0, 200.0),
                            "s",
                        )
                    },
                    scope,
                ).also { dir = it }
            HandleLinkedPlaceEffect(
                linkedPlace = linkedPlace,
                linkOpening = false,
                fromCollection = false,
                directions = controller,
                onClearTapped = {},
            )
        }
        compose.waitForIdle()
        val controller = dir!!
        controller.start(place.uri, place.point!!, place.point!!, placeOsm = place.osm)
        compose.waitForIdle()
        assertNotNull(controller.directions.value)

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertNotNull(
            "activity recreation must keep route planning open on the linked place",
            controller.directions.value,
        )
    }

    @Test
    fun newExternalLinkAfterProcessDeathClosesRestoredDirectionsDespiteMatchingGeneration() {
        val restoration = StateRestorationTester(compose)
        val first = PlaceRef("geo:47.3702,8.5486", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.LinkText)
        val second = PlaceRef("geo:47.3748,8.5435", "Central", GeoPoint(47.3748, 8.5435), null, PlaceSource.LinkText)
        var linkedPlace by mutableStateOf(LinkedPlaceState(place = first, generation = 1, placedAt = 100L))
        var dir: DirectionsController? = null

        restoration.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                dir ?: DirectionsController(
                    Routing { _, _ ->
                        RouteAnswer.Found(
                            Route(listOf(GeoPoint(47.3740, 8.5440), GeoPoint(47.3748, 8.5435)), 60.0, 200.0),
                            "s",
                        )
                    },
                    scope,
                ).also { dir = it }
            HandleLinkedPlaceEffect(
                linkedPlace = linkedPlace,
                linkOpening = false,
                fromCollection = false,
                directions = controller,
                onClearTapped = {},
            )
        }
        compose.waitForIdle()

        val controller = dir!!
        controller.start(first.uri, first.point!!, first.point!!, placeOsm = first.osm)
        compose.waitForIdle()
        assertNotNull(controller.directions.value)

        // Simulate process death where generation starts from 1 again, with a new placedAt and restored directions.
        linkedPlace = LinkedPlaceState(place = second, generation = 1, placedAt = 200L)
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertNull(
            "a new link in a fresh process must close restored planning directions even if generation matches",
            controller.directions.value,
        )
    }

    @Test
    fun collectionLinkedPlaceLeavesPlanningDirectionsOpenForAddStopAndSurvivesRecreation() {
        val restoration = StateRestorationTester(compose)
        val hostUri = "https://www.openstreetmap.org/node/1"
        val hostPoint = GeoPoint(47.3722, 8.5446)
        val hostPlace = PlaceRef(hostUri, "Conditorei Schober", hostPoint, null, PlaceSource.Map)
        val ovUri = "https://places.example/ov-1"
        val ovPoint = GeoPoint(35.6762, 139.6503)
        val ovRef = PlaceRef(ovUri, "Meiji Shrine", ovPoint, null, PlaceSource.Overture)
        val collection =
            ShownCollection(
                list = OwnList("phone:1", Kept.Phone, "Places", listOf(hostUri, ovUri)),
                places =
                    listOf(
                        CollectionMapPlace(hostUri, "Conditorei Schober", "Café", hostPoint, 1, false),
                        CollectionMapPlace(ovUri, "Meiji Shrine", "No location on this phone", null, null, false),
                    ),
                placedCount = 1,
            )
        val externalUri = "geo:47.3702,8.5486"
        val links =
            object : MapLinks {
                override fun read(text: String): OpenedLink? =
                    if (text == externalUri) {
                        OpenedLink(
                            externalUri,
                            LinkProvider.Geo,
                            "Kunsthaus",
                            GeoPoint(47.3702, 8.5486),
                            false,
                            null,
                            null,
                            null,
                            false,
                        )
                    } else {
                        null
                    }

                override suspend fun open(
                    text: String,
                    pinakesServers: List<String>,
                ): OpenedLink? = read(text)

                override fun placeLink(
                    format: to.pubky.maps.links.LinkFormat,
                    place: to.pubky.maps.links.LinkTarget,
                ): String? = null

                override fun directionsLink(
                    format: to.pubky.maps.links.LinkFormat,
                    place: to.pubky.maps.links.LinkTarget,
                    mode: to.pubky.maps.links.TravelMode,
                ): String? = null
            }
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var dir: DirectionsController? = null
        var linked: LinkedPlaces? = null
        var tappedPlace: PlaceRef? = hostPlace
        var selectFromCollection: ((CollectionMapPlace) -> Unit)? = null
        var collectionShown by mutableStateOf(true)

        try {
            restoration.setContent {
                val scope = appScope
                val controller =
                    dir ?: DirectionsController(
                        Routing { _, _ ->
                            RouteAnswer.Found(
                                Route(listOf(GeoPoint(47.3740, 8.5440), GeoPoint(47.3748, 8.5435)), 60.0, 200.0),
                                "s",
                            )
                        },
                        scope,
                    ).also { dir = it }
                val linkedPlaces = linked ?: LinkedPlaces(links, scope).also { linked = it }
                val linkedState = linkedPlaces.state.collectAsState().value
                val linkedGenState = rememberSaveable { mutableStateOf<Int?>(null) }
                val linkOpening = isLinkedPlaceOpening(linkedState, hasDirections = true)
                HandleLinkedPlaceEffect(
                    linkedPlace = linkedState,
                    linkOpening = linkOpening,
                    fromCollection =
                        linkedGenState.value != null &&
                            linkedState.generation == linkedGenState.value &&
                            linkedState.route == null,
                    directions = controller,
                    onClearTapped = { tappedPlace = null },
                )
                rememberCollectionMapSlot(
                    config =
                        if (collectionShown) {
                            CollectionMapConfig(
                                shownUri = collection.list.uri,
                                requestId = 1L,
                                onClose = { collectionShown = false },
                            )
                        } else {
                            null
                        },
                    own = OwnData(lists = listOf(collection.list), listsKnown = true),
                    shown = if (collectionShown) collection else null,
                    findOverturePlace = { uri -> if (uri == ovUri) ovRef else null },
                    searchOpen = false,
                    linkedPlaceOpening = linkOpening || (linkedState.place != null && !linkedState.place!!.viewOnly),
                    linkedPlaceGeneration = linkedState.generation,
                    latestLinkedPlaceGeneration = { linkedPlaces.state.value.generation },
                    trackOpenedAt = null,
                    mapTaken = false,
                    hasPlacePage = true,
                    onPrepareFit = {},
                    openTapped = {
                        linkedPlaces.close()
                        tappedPlace = it
                    },
                    openLinkedPlace = { uri -> linkedPlaces.open(uri, listOf("https://pinakes.example")) },
                    onPinSelect = { selectFromCollection = it },
                    awaitViewportSize = { DpSize(412.dp, 915.dp) },
                    fitCollection = { _, _ -> },
                    showLinkedPlace = { ref -> linkedPlaces.show(ref) },
                    linkedGenerationState = linkedGenState,
                )
            }
            compose.waitForIdle()
            val controller = dir!!
            controller.start(hostUri, hostPoint, hostPoint, placeOsm = null)
            compose.waitForIdle()
            assertNotNull(controller.directions.value)

            // Tap a coordinate-less item in the collection while route planning is open.
            selectFromCollection!!(collection.places[1])
            compose.waitUntil(3_000) { linked!!.state.value.place == ovRef }
            compose.waitForIdle()

            assertNull("linked place from collection replaces tapped host place", tappedPlace)
            assertTrue(collectionShown)
            assertNotNull(
                "opening a coordinate-less collection place while planning must keep directions open for Add stop",
                controller.directions.value,
            )

            // Activity recreation while viewing the collection place must also keep directions open.
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            assertNotNull(controller.directions.value)

            // Opening an external map link closes planning directions and the collection.
            linked!!.open(externalUri, listOf("https://pinakes.example"))
            compose.waitForIdle()
            assertNull(controller.directions.value)
            assertFalse(collectionShown)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun shortExternalLinkClosesPlanningDirectionsOnceResolvedAndGuidingIsUntouched() {
        val place = PlaceRef("geo:47.3702,8.5486", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.LinkText)
        var linkedPlace by mutableStateOf(LinkedPlaceState(place = place, generation = 1, placedAt = 100L))
        var clearedCount = 0
        var dir: DirectionsController? = null

        compose.setContent {
            val scope = rememberCoroutineScope()
            val controller =
                dir ?: DirectionsController(
                    Routing { _, _ ->
                        RouteAnswer.Found(
                            Route(listOf(GeoPoint(47.3740, 8.5440), GeoPoint(47.3748, 8.5435)), 60.0, 200.0),
                            "s",
                        )
                    },
                    scope,
                ).also { dir = it }
            HandleLinkedPlaceEffect(
                linkedPlace = linkedPlace,
                linkOpening = isLinkedPlaceOpening(linkedPlace, hasDirections = true),
                fromCollection = false,
                directions = controller,
                onClearTapped = { clearedCount++ },
            )
        }
        compose.waitForIdle()
        val controller = dir!!
        controller.start(place.uri, place.point!!, place.point!!, placeOsm = place.osm)
        compose.waitForIdle()
        assertNotNull(controller.directions.value)

        // An external short link starts resolving (opening = true, placedAt not updated yet).
        linkedPlace = LinkedPlaceState(place = null, opening = true, generation = 2, placedAt = 100L)
        compose.waitForIdle()
        assertEquals(2, clearedCount)

        // Once resolved with a new placedAt, non-guiding planning closes.
        val resolved = PlaceRef("geo:47.3748,8.5435", "Central", GeoPoint(47.3748, 8.5435), null, PlaceSource.LinkText)
        linkedPlace = LinkedPlaceState(place = resolved, opening = false, generation = 2, placedAt = 200L)
        compose.waitForIdle()
        assertNull(controller.directions.value)

        // While guiding, HandleLinkedPlaceEffect leaves guidance to MapRoute's shownUri check.
        controller.start(resolved.uri, resolved.point!!, resolved.point!!, placeOsm = resolved.osm)
        compose.waitUntil(3_000) { controller.directions.value?.status is RouteStatus.Found }
        controller.startGuidance(position = GeoPoint(47.3740, 8.5440))
        compose.waitForIdle()
        assertTrue(controller.directions.value?.guiding == true)

        linkedPlace = LinkedPlaceState(place = place, opening = false, generation = 3, placedAt = 300L)
        compose.waitForIdle()
        assertTrue(controller.directions.value?.guiding == true)
    }
}
