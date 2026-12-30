package to.pubky.maps.android

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.RouteDragActive
import to.pubky.maps.map.RouteDragHit
import to.pubky.maps.map.RouteThroughRemovePill
import to.pubky.maps.map.handleRouteDragOutcome
import to.pubky.maps.map.routeDragGesture
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteDragEditOutcome
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.math.max
import kotlin.math.min

/** UI, gesture, accessibility, failure-notice, and contrast tests for dragging the route. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class RouteDragUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun contrastRatio(
        a: Color,
        b: Color,
    ): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }

    @Test
    fun gesturePressAndHoldCommitsPanPassesThroughAndTwoFingersAbort() {
        var active: RouteDragActive? = null
        val commits = ArrayList<Pair<Int?, GeoPoint>>()
        val grabbedPoints = ArrayList<GeoPoint>()
        var pannedX = 0f
        var enabled by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .size(width = 400.dp, height = 600.dp)
                            .routeDragGesture(
                                enabled = enabled,
                                key = "drag",
                                hitTest = { RouteDragHit.Line(GeoPoint(47.375, 8.543)) },
                                screenToGeo = { off -> GeoPoint(47.37 + off.y * 1e-4, 8.54 + off.x * 1e-4) },
                                canAddMore = true,
                                onActiveChange = { active = it },
                                onTapThroughDot = {},
                                onDismissRemove = {},
                                onLimitReached = {},
                                onCommit = { idx, pt, grabbed ->
                                    commits += idx to pt
                                    grabbedPoints += grabbed
                                },
                            ).pointerInput(Unit) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    pannedX += dragAmount.x
                                }
                            },
                    ) {
                        androidx.compose.material3.Text("canvas")
                    }
                }
            }
        }
        val surface = compose.onNodeWithText("canvas")

        // 1. Immediate pan over the line (> touchSlop before hold timeout) passes through to map pan and never drags.
        surface.performTouchInput {
            down(Offset(150f, 150f))
            advanceEventTime(20L)
            moveBy(Offset(80f, 0f))
            up()
        }
        compose.waitForIdle()
        assertNull(active)
        assertTrue(commits.isEmpty())
        assertTrue("expected map pan to receive drag, pannedX=$pannedX", pannedX > 20f)

        // 2. Press-and-hold (>360 ms) enters drag mode, follows finger, and commits once on release.
        surface.performTouchInput { down(Offset(150f, 150f)) }
        compose.mainClock.advanceTimeBy(420L)
        compose.waitForIdle()
        assertNotNull(active)
        assertTrue(commits.isEmpty())

        surface.performTouchInput {
            moveTo(Offset(210f, 240f))
            advanceEventTime(50L)
        }
        compose.waitForIdle()
        assertNotNull(active)

        surface.performTouchInput { up() }
        compose.waitForIdle()
        assertNull(active)
        assertEquals(1, commits.size)
        // The place on the line it was grabbed from goes with the drop (it sets the leg).
        assertEquals(listOf(GeoPoint(47.375, 8.543)), grabbedPoints)

        // 3. Second finger during active drag aborts cleanly without committing a second edit.
        surface.performTouchInput { down(0, Offset(150f, 150f)) }
        compose.mainClock.advanceTimeBy(420L)
        compose.waitForIdle()
        assertNotNull(active)

        surface.performTouchInput {
            down(1, Offset(240f, 150f))
            advanceEventTime(50L)
        }
        compose.waitForIdle()
        assertNull(active)

        // The rest of the two-finger gesture goes to the map (pinch-to-zoom), not swallowed until all fingers are up.
        val pannedBeforePinch = pannedX
        surface.performTouchInput {
            moveTo(0, Offset(60f, 150f))
            advanceEventTime(50L)
        }
        compose.waitForIdle()
        assertTrue("expected the map to get the second-finger gesture, pannedX=$pannedX", pannedX < pannedBeforePinch - 20f)

        surface.performTouchInput {
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(1, commits.size)

        // 4. Drag switched off mid-gesture (a sheet opened): the dot goes and nothing is committed.
        surface.performTouchInput { down(Offset(150f, 150f)) }
        compose.mainClock.advanceTimeBy(420L)
        compose.waitForIdle()
        assertNotNull(active)
        enabled = false
        compose.waitForIdle()
        surface.performTouchInput {
            moveTo(Offset(200f, 220f))
            advanceEventTime(50L)
            up()
        }
        compose.waitForIdle()
        assertNull(active)
        assertEquals(1, commits.size)
    }

    @Test
    fun openSheetOverRouteLineBlocksDragThroughSheet() {
        var active: RouteDragActive? = null
        val commits = ArrayList<GeoPoint>()
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .routeDragGesture(
                                enabled = true,
                                key = "sheet",
                                hitTest = { RouteDragHit.Line(GeoPoint(47.375, 8.543)) },
                                screenToGeo = { off -> GeoPoint(47.37 + off.y * 1e-4, 8.54 + off.x * 1e-4) },
                                canAddMore = true,
                                onActiveChange = { active = it },
                                onTapThroughDot = {},
                                onDismissRemove = {},
                                onLimitReached = {},
                                onCommit = { _, pt, _ -> commits += pt },
                            ),
                    ) {
                        androidx.compose.material3.Text("uncovered-map")
                    }
                    // Sibling open bottom sheet covering y = 400..600 dp over the route line.
                    Surface(
                        modifier =
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(200.dp)
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            awaitPointerEvent()
                                        }
                                    }
                                },
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            androidx.compose.material3.Text("open-sheet")
                        }
                    }
                }
            }
        }

        // Press-and-hold on the sheet directly over the route line must NEVER hit through the sheet.
        compose.onNodeWithText("open-sheet").performTouchInput { down(Offset(200f, 100f)) }
        compose.mainClock.advanceTimeBy(420L)
        compose.waitForIdle()
        compose.onNodeWithText("open-sheet").performTouchInput { up() }
        compose.waitForIdle()
        assertNull(active)
        assertTrue(commits.isEmpty())

        // Press-and-hold on the uncovered map works normally.
        compose.onNodeWithText("uncovered-map").performTouchInput { down(Offset(200f, 120f)) }
        compose.mainClock.advanceTimeBy(420L)
        compose.waitForIdle()
        compose.onNodeWithText("uncovered-map").performTouchInput {
            moveBy(Offset(20f, 20f))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, commits.size)
    }

    @Test
    fun tapThroughDotShowsRemovePillRemovesWithUndoAndHandlesLimitReached() {
        var removeVisible by mutableStateOf(false)
        var removedCount by mutableIntStateOf(0)
        var limitCount by mutableIntStateOf(0)
        var canAdd by mutableStateOf(true)
        var restored = false

        val snackbarHostState = SnackbarHostState()
        val offlineMessage = "Routes need a connection"
        val noRoadMessage = "No road or path near that point"
        var controllerRef: DirectionsController? = null

        compose.setContent {
            val scope = rememberCoroutineScope()
            val dir =
                remember(scope) {
                    DirectionsController(
                        routing =
                            object : Routing {
                                override suspend fun route(
                                    points: List<GeoPoint>,
                                    mode: TravelMode,
                                ): RouteAnswer = RouteAnswer.Unreachable
                            },
                        scope = scope,
                    )
                }
            controllerRef = dir
            PubkyMapsTheme {
                Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
                    Box(Modifier.padding(padding).size(width = 400.dp, height = 600.dp)) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .routeDragGesture(
                                    enabled = true,
                                    key = canAdd,
                                    hitTest = {
                                        if (canAdd) {
                                            RouteDragHit.ThroughDot(
                                                0,
                                                GeoPoint(47.375, 8.543),
                                            )
                                        } else {
                                            RouteDragHit.Line(GeoPoint(47.375, 8.543))
                                        }
                                    },
                                    screenToGeo = { GeoPoint(47.375, 8.543) },
                                    canAddMore = canAdd,
                                    onActiveChange = {},
                                    onTapThroughDot = { removeVisible = true },
                                    onDismissRemove = {},
                                    onLimitReached = { limitCount++ },
                                    onCommit = { _, _, _ -> },
                                ),
                        ) {
                            Text("dot-surface")
                        }
                        if (removeVisible) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(200.dp, 240.dp),
                                safeBounds = null,
                                onRemove = {
                                    removeVisible = false
                                    removedCount++
                                    scope.launch {
                                        val res =
                                            snackbarHostState.showSnackbar(
                                                message = "Removed route point",
                                                actionLabel = "Undo",
                                            )
                                        if (res == SnackbarResult.ActionPerformed) {
                                            restored = true
                                        }
                                    }
                                },
                            )
                        }
                        Row(Modifier.align(Alignment.BottomStart)) {
                            androidx.compose.material3.Button(
                                onClick = {
                                    handleRouteDragOutcome(
                                        RouteDragEditOutcome.KeptPrevious(offlineMessage),
                                        "Route updated",
                                        dir,
                                        snackbarHostState,
                                        scope,
                                    )
                                },
                            ) { Text("trigger-offline") }
                            androidx.compose.material3.Button(
                                onClick = {
                                    handleRouteDragOutcome(
                                        RouteDragEditOutcome.KeptPrevious(noRoadMessage),
                                        "Route updated",
                                        dir,
                                        snackbarHostState,
                                        scope,
                                    )
                                },
                            ) { Text("trigger-no-road") }
                        }
                    }
                }
            }
        }

        // Quick tap on dot opens Remove pill.
        compose.onNodeWithText("dot-surface").performTouchInput {
            down(Offset(200f, 240f))
            advanceEventTime(40L)
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Remove route point").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("Remove").performClick()
        compose.waitForIdle()
        assertEquals(1, removedCount)

        compose.onNodeWithText("Removed route point").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertTrue(restored)

        // Failure snackbars inform the user when offline or no road is near the dropped point.
        compose.onNodeWithText("trigger-offline").performClick()
        compose.mainClock.advanceTimeBy(300L)
        compose.waitForIdle()
        compose.onNodeWithText(offlineMessage).assertIsDisplayed()
        compose.onNodeWithText("trigger-no-road").performClick()
        compose.mainClock.advanceTimeBy(300L)
        compose.waitForIdle()
        compose.onNodeWithText(noRoadMessage).assertIsDisplayed()

        // With canAddMore=false, holding the route line hits the limit callback cleanly.
        canAdd = false
        compose.waitForIdle()
        compose.onNodeWithText("dot-surface").performTouchInput { down(Offset(200f, 240f)) }
        compose.mainClock.advanceTimeBy(420L)
        compose.waitForIdle()
        compose.onNodeWithText("dot-surface").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, limitCount)
        assertNotNull(controllerRef)
    }

    @Test
    fun placePageMoreMenuExposesAddThroughPointForTalkBackAndSwitchAccess() {
        var clicked = false
        val page = RouteFixtures.page
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onDirections = {},
                onAddStop = {},
                onAddThroughPoint = { clicked = true },
            )
        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(
                    page = page,
                    context = RouteFixtures.context,
                    actions = actions,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        compose.onNodeWithContentDescription("More").performClick()
        compose.waitForIdle()
        compose
            .onNodeWithText("Add a point the route goes through")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        compose.waitForIdle()
        assertTrue(clicked)
    }

    @Test
    fun routeThroughDotsAndRemovePillMeetContrastOnDarkAndSatelliteMaps() {
        // White fill against dark casing blue stands out on light, dark, and Satellite aerial tiles.
        assertTrue(contrastRatio(Color.White, MapColors.RouteCasing) >= 5.0f)
        // White dot against OpenFreeMap Dark land (#0C0C0C) and mid-dark satellite canopy (#2E4033).
        assertTrue(contrastRatio(Color.White, Color(0xFF0C0C0C)) >= 15.0f)
        assertTrue(contrastRatio(Color.White, Color(0xFF2E4033)) >= 9.0f)
        // Route blue ring still separates the white center from snow/concrete bright satellite pixels (#FFFFFF).
        assertTrue(contrastRatio(MapColors.RouteCasing, Color.White) >= 5.0f)

        var darkContrast = 0f
        var lightContrast = 0f
        compose.setContent {
            PubkyMapsTheme(darkTheme = true) {
                darkContrast = contrastRatio(MaterialTheme.colorScheme.onSurface, MapSurfaces.control)
            }
            PubkyMapsTheme(darkTheme = false) {
                lightContrast = contrastRatio(MaterialTheme.colorScheme.onSurface, MapSurfaces.control)
            }
        }
        compose.waitForIdle()
        assertTrue("Dark control surface contrast=$darkContrast", darkContrast >= 4.5f)
        assertTrue("Light control surface contrast=$lightContrast", lightContrast >= 4.5f)
        assertFalse(RouteDragActive(Offset.Zero, null).editingIndex == 0)
    }
}
