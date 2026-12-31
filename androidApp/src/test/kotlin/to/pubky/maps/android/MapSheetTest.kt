package to.pubky.maps.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTrackpadInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.RideFade
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop

/**
 * The one sheet over the map ([MapSheet]): what TalkBack hears of its handle and can do with it, a
 * close by a drag down from the lowest stop or by Back (the sheet slides out, then the owner is told),
 * and a sheet that stays when it cannot be closed. The room is 800 dp, the page 1200 dp: lowest 148
 * (the handle and a 100 dp header), half 400, full 800.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private var stop by mutableStateOf(SheetStop.Lowest)
    private var closed = 0
    private var pageTaps = 0
    private val asked = mutableListOf<SheetStop>()

    private fun show(closable: Boolean = true) {
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = {
                            asked += it
                            stop = it
                        },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        heights = SheetHeights.Three,
                        onClosed = if (closable) ({ closed++ }) else null,
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Kunsthaus") } },
                        body = { Column { Box(Modifier.fillMaxWidth().height(1200.dp)) } },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun sheetHeight() = compose.onNodeWithTag("sheet").getUnclippedBoundsInRoot().let { it.bottom - it.top }

    /** A new stop from the owner, seen by the next frame though the clock is stopped. */
    private fun ask(to: SheetStop) =
        compose.runOnUiThread {
            stop = to
            Snapshot.sendApplyNotifications()
        }

    private fun handleAction(label: String) {
        val node = compose.onNodeWithContentDescription(SHEET_HANDLE).fetchSemanticsNode()
        compose.runOnIdle { node.config[SemanticsActions.CustomActions].single { it.label == label }.action() }
        compose.waitForIdle()
    }

    private fun actionsOfTheHandle(): List<String> =
        compose
            .onNodeWithContentDescription(SHEET_HANDLE)
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
            .map { it.label }

    @Test
    fun theSheetIsAPaneWithTheTitleAndTheHandleSaysItsState() {
        show()
        compose.onNodeWithTag("sheet").assert(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Kunsthaus"))
        compose
            .onNodeWithContentDescription(
                SHEET_HANDLE,
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        assertEquals(listOf("Expand", "Close"), actionsOfTheHandle())
        assertEquals(148f, sheetHeight().value, 1f)
    }

    @Test
    fun theHandlesActionsExpandAndCollapseOneStopAtATimeAndClose() {
        show()
        handleAction("Expand")
        assertEquals(SheetStop.Half, stop)
        assertEquals(400f, sheetHeight().value, 1f)
        compose
            .onNodeWithContentDescription(
                SHEET_HANDLE,
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Half open"))
        assertEquals(listOf("Expand", "Collapse", "Close"), actionsOfTheHandle())
        handleAction("Expand")
        assertEquals(SheetStop.Full, stop)
        assertEquals(800f, sheetHeight().value, 1f)
        compose
            .onNodeWithContentDescription(
                SHEET_HANDLE,
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Open"))
        assertEquals(listOf("Collapse", "Close"), actionsOfTheHandle())
        handleAction("Collapse")
        handleAction("Collapse")
        assertEquals(SheetStop.Lowest, stop)
        assertEquals(0, closed)
        handleAction("Close")
        assertEquals(SheetStop.Hidden, stop)
        assertEquals(1, closed)
    }

    @Test
    fun theMapsRoomIsToldOnlyOnceTheSheetOpens() {
        val bottoms = mutableListOf<Float>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = SheetStop.Lowest,
                        onStopChange = {},
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        onMapBottom = { bottoms += it.value },
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) },
                        body = { Box(Modifier.fillMaxWidth().height(1200.dp)) },
                    )
                }
            }
        }
        repeat(40) { compose.mainClock.advanceTimeByFrame() }
        // Never the bottom edge of a sheet still closed: from the first report on, the lowest stop's top.
        assertTrue("reported $bottoms", bottoms.isNotEmpty() && bottoms.all { kotlin.math.abs(it - (915f - 148f)) < 1f })
    }

    @Test
    fun atTheLowestStopThePageUnderTheHeaderIsHiddenFromTheNavigationBarsRoom() {
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        // A navigation bar under the sheet: the lowest stop keeps its room free.
                        bottomInset = 48.dp,
                        onClosed = { closed++ },
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Kunsthaus") } },
                        // The page's first line takes a touch (as a track's chart marks on touch-down).
                        body = {
                            Column {
                                Text("Heimplatz 1, 8001 Zürich", Modifier.fillMaxWidth().height(48.dp).clickable { pageTaps++ })
                            }
                        },
                    )
                }
            }
        }
        compose.waitForIdle()
        // Not for TalkBack, and not drawn, while the sheet is at its lowest stop.
        compose.onNodeWithText("Heimplatz 1, 8001 Zürich").assertDoesNotExist()
        // Nor touched: a tap in the navigation bar's room, where that line lies unseen (the screen is
        // 915 dp high at 1 px a dp), reaches nothing of the page.
        compose.onRoot().performTouchInput { click(Offset(centerX, 915f - 24f)) }
        compose.waitForIdle()
        assertEquals(0, pageTaps)
        ask(SheetStop.Full)
        compose.waitForIdle()
        compose.onNodeWithText("Heimplatz 1, 8001 Zürich").assertIsDisplayed().performClick()
        assertEquals(1, pageTaps)
    }

    @Test
    fun aSheetThatComesBackWithItsScreenStandsAtItsStopAtOnce() {
        val restoration = StateRestorationTester(compose)
        // Every height the sheet is laid out at, in px (1 px is 1 dp here).
        val heights = mutableListOf<Int>()
        stop = SheetStop.Half
        restoration.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet").onSizeChanged { heights += it.height },
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Kunsthaus") } },
                        body = { Box(Modifier.fillMaxWidth().height(1200.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        // It opened with its spring: it was laid out at heights on the way up.
        assertTrue("the opening's heights: $heights", heights.any { it in 1..399 })
        assertEquals(400f, sheetHeight().value, 1f)
        heights.clear()
        // Back from another page, or the phone turned: the sheet is composed anew with its saved state.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(400f, sheetHeight().value, 1f)
        // No opening to watch again: closed until it is measured, then at half.
        assertTrue("the heights after it came back: $heights", heights.isNotEmpty() && heights.all { it == 0 || it == 400 })
        assertEquals(0, closed)
    }

    /**
     * A header taller than half the room scrolls with its page, so the sheet's lowest height is the
     * header's: nothing of the page under it is drawn in the navigation bar's room there, nor read by
     * TalkBack, as under a header that stays in place.
     */
    @Test
    fun underAHeaderThatScrollsWithItThePageIsCutOffFromTheNavigationBarsRoom() {
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 48.dp,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        // Taller than half of the 800 dp under the search bar.
                        header = { Box(Modifier.fillMaxWidth().height(500.dp)) { Text("Kunsthaus") } },
                        body = { Column { Text("Heimplatz 1, 8001 Zürich") } },
                    )
                }
            }
        }
        compose.waitForIdle()
        // The handle, the header and the navigation bar's room: the page's first line would lie in that room.
        assertEquals(596f, sheetHeight().value, 1f)
        compose.onNodeWithText("Kunsthaus").assertIsDisplayed()
        compose.onNodeWithText("Heimplatz 1, 8001 Zürich").assertDoesNotExist()
        ask(SheetStop.Full)
        compose.waitForIdle()
        compose.onNodeWithText("Heimplatz 1, 8001 Zürich").assertIsDisplayed()
    }

    @Test
    fun aSlowDragDownOverSlowFramesClosesTheSheet() {
        // As a device under load has it: a navigation bar under the sheet, each move of the finger a
        // frame of 100 ms apart, the finger resting before it lifts.
        for (rest in listOf(0L, 300L)) {
            closed = 0
            asked.clear()
            stop = SheetStop.Lowest
            compose.mainClock.autoAdvance = true
            if (rest == 0L) showWithInset() else compose.waitForIdle()
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            val at = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot()
            val x = (at.left.value + at.right.value) / 2
            val y = (at.top.value + at.bottom.value) / 2
            val handle = compose.onRoot()
            handle.performTouchInput { down(Offset(x, y)) }
            repeat(12) {
                handle.performTouchInput { moveTo(Offset(x, y + 12f * (it + 1)), delayMillis = 0) }
                compose.mainClock.advanceTimeBy(100)
            }
            compose.mainClock.advanceTimeBy(rest)
            handle.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(5_000)
            assertEquals("after a rest of $rest ms", listOf(SheetStop.Hidden), asked.toList())
            assertEquals("after a rest of $rest ms", 1, closed)
        }
    }

    private fun showWithInset() {
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = {
                            asked += it
                            stop = it
                        },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 24.dp,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Kunsthaus") } },
                        body = { Column { Box(Modifier.fillMaxWidth().height(1200.dp)) } },
                    )
                }
            }
        }
    }

    @Test
    fun aDragDownFromTheLowestStopClosesTheSheet() {
        show()
        // 200 dp down, past the bottom edge (1 px is 1 dp at mdpi).
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipeDown(centerY, centerY + 200f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(listOf(SheetStop.Hidden), asked)
        assertEquals(1, closed)
        assertEquals(0f, sheetHeight().value, 1f)
    }

    /** A field scrolled into view comes with a finger's scroll source, but no finger ever lets go of it. */
    @Test
    fun aFieldBroughtIntoViewScrollsThePageAndDoesNotTakeTheSheetFromItsStops() {
        val field = BringIntoViewRequester()
        stop = SheetStop.Half
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    val scope = rememberCoroutineScope()
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(100.dp)
                                    .testTag("header")
                                    .clickable { scope.launch { field.bringIntoView() } },
                            )
                        },
                        body = {
                            Column {
                                Box(Modifier.fillMaxWidth().height(600.dp))
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(56.dp)
                                        .bringIntoViewRequester(field)
                                        .testTag("field"),
                                )
                                Box(Modifier.fillMaxWidth().height(600.dp))
                            }
                        },
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("header").performClick()
        compose.waitForIdle()
        assertEquals("the page scrolls, the sheet stays at half", 400f, sheetHeight().value, 1f)
        compose.onNodeWithTag("field").assertIsDisplayed()
        ask(SheetStop.Full)
        compose.waitForIdle()
        assertEquals("the sheet still goes to a new stop", 800f, sheetHeight().value, 1f)
    }

    @Test
    fun mouseWheelOverTheBodyRaisesAndSettlesWithoutLeavingItBetweenStops() {
        val field = BringIntoViewRequester()
        stop = SheetStop.Half
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    val scope = rememberCoroutineScope()
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(100.dp)
                                    .testTag("header")
                                    .clickable { scope.launch { field.bringIntoView() } },
                            )
                        },
                        body = {
                            Column(Modifier.testTag("body")) {
                                Box(Modifier.fillMaxWidth().height(600.dp))
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(56.dp)
                                        .bringIntoViewRequester(field)
                                        .testTag("field"),
                                )
                                Box(Modifier.fillMaxWidth().height(600.dp))
                            }
                        },
                    )
                }
            }
        }
        compose.waitForIdle()
        // Small wheel scroll down + hover move: must settle back to Half (400 dp), never stuck mid-way.
        compose.onNodeWithTag("body").performMouseInput {
            moveTo(Offset(centerX, 100f))
            scroll(1f)
            moveBy(Offset(4f, 4f))
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(SheetStop.Half, stop)
        assertEquals(400f, sheetHeight().value, 1f)

        // Larger wheel scroll down raises to Full (800 dp) and settles cleanly.
        compose.onNodeWithTag("body").performMouseInput {
            moveTo(Offset(centerX, 100f))
            scroll(5f)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(SheetStop.Full, stop)
        assertEquals(800f, sheetHeight().value, 1f)

        // Wheel scroll up lowers from Full back to Half (400 dp) and settles cleanly.
        compose.onNodeWithTag("body").performMouseInput {
            moveTo(Offset(centerX, 100f))
            scroll(-5f)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(SheetStop.Half, stop)
        assertEquals(400f, sheetHeight().value, 1f)

        // BringIntoView after wheel settles still leaves the sheet at its stop (Half -> stays Half).
        compose.onNodeWithTag("header").performClick()
        compose.waitForIdle()
        assertEquals(SheetStop.Half, stop)
        assertEquals(400f, sheetHeight().value, 1f)
    }

    @Test
    fun trackpadPanOverTheBodyDragsAndSettlesAtAStop() {
        stop = SheetStop.Half
        show()
        // Slow pan under halfway without fling settles back to Half via the no-fling fallback.
        compose.onNodeWithTag("sheet").performTrackpadInput {
            moveTo(Offset(centerX, 300f))
            panStart()
            panMoveBy(Offset(0f, -80f), delayMillis = 500L)
            panEnd(delayMillis = 300L)
        }
        compose.waitForIdle()
        assertEquals(SheetStop.Half, stop)
        assertEquals(400f, sheetHeight().value, 1f)

        compose.onNodeWithTag("sheet").performTrackpadInput {
            moveTo(Offset(centerX, 300f))
            panStart()
            repeat(10) { panMoveBy(Offset(0f, -25f), delayMillis = 40L) }
            panEnd()
        }
        compose.waitForIdle()
        assertEquals(SheetStop.Full, stop)
        assertEquals(800f, sheetHeight().value, 1f)
    }

    @Test
    fun wheelThenTapOnTheHeaderStillSettlesTheSheet() {
        stop = SheetStop.Half
        show()
        // Quick tap on the header within 160 ms of a wheel step must still let the sheet settle.
        compose.onNodeWithTag("sheet").performMouseInput {
            moveTo(Offset(centerX, 300f))
            scroll(2f)
        }
        compose.mainClock.advanceTimeBy(40)
        compose.onNodeWithText("Kunsthaus").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(SheetStop.Half, stop)
        assertEquals(400f, sheetHeight().value, 1f)

        // Pressing and holding on the header past 160 ms without dragging waits for release, then settles.
        compose.onNodeWithTag("sheet").performMouseInput {
            moveTo(Offset(centerX, 300f))
            scroll(2f)
        }
        compose.mainClock.advanceTimeBy(40)
        compose.onNodeWithText("Kunsthaus").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithText("Kunsthaus").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(SheetStop.Half, stop)
        assertEquals(400f, sheetHeight().value, 1f)
        assertEquals(listOf("Expand", "Collapse", "Close"), actionsOfTheHandle())
    }

    @Test
    fun wheelThenBackClosesTheSheetInsteadOfReopening() {
        // Wheel scroll from Half raises toward Full; Back within 160 ms must close instead of bouncing back.
        stop = SheetStop.Half
        show()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("sheet").performMouseInput {
            moveTo(Offset(centerX, 300f))
            scroll(5f)
        }
        compose.mainClock.advanceTimeBy(120)
        ask(SheetStop.Hidden)
        compose.mainClock.autoAdvance = true
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(1, closed)
        assertEquals(SheetStop.Hidden, stop)
        assertEquals(0f, sheetHeight().value, 1f)
    }

    @Test
    fun wheelThenHandleTapAdvancesInsteadOfBouncingBack() {
        // Wheel scroll up 2 steps from Half leaves it closer to Half; handle tap within 160 ms goes to Full.
        stop = SheetStop.Half
        show()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("sheet").performMouseInput {
            moveTo(Offset(centerX, 300f))
            scroll(2f)
        }
        compose.mainClock.advanceTimeBy(120)
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { click() }
        compose.mainClock.autoAdvance = true
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(SheetStop.Full, stop)
        assertEquals(800f, sheetHeight().value, 1f)
    }

    @Test
    fun wheelThenScrimTapClosesInsteadOfReopening() {
        stop = SheetStop.Half
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        heights = SheetHeights.Three,
                        scrim = true,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Kunsthaus") } },
                        body = { Column { Box(Modifier.fillMaxWidth().height(1200.dp)) } },
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("sheet").performMouseInput {
            moveTo(Offset(centerX, 300f))
            scroll(2f)
        }
        compose.mainClock.advanceTimeBy(40)
        compose.onRoot().performTouchInput { click(Offset(centerX, 100f)) }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(1, closed)
        assertEquals(SheetStop.Hidden, stop)
        assertEquals(0f, sheetHeight().value, 1f)
    }

    @Test
    fun wheelAfterContainerResizeUsesCurrentRoomAndWheelStep() {
        var containerHeight by mutableStateOf(915.dp)
        stop = SheetStop.Half
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxWidth().height(containerHeight)) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Kunsthaus") } },
                        body = { Box(Modifier.testTag("body").fillMaxWidth().height(200.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(364f, sheetHeight().value, 1f)

        // Shrink container like split-screen resize; a wheel scroll on the short body still moves to Full.
        compose.runOnUiThread {
            containerHeight = 500.dp
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        assertEquals(192.5f, sheetHeight().value, 1f)

        compose.onNodeWithTag("body").performMouseInput {
            moveTo(Offset(centerX, 20f))
            scroll(5f)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(SheetStop.Full, stop)
        assertEquals(364f, sheetHeight().value, 1f)
    }

    @Test
    fun aSheetThatCannotCloseStaysAtItsLowestStop() {
        show(closable = false)
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipeDown(centerY, centerY + 200f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(listOf(SheetStop.Lowest), asked)
        assertEquals(148f, sheetHeight().value, 1f)
        assertEquals(listOf("Expand"), actionsOfTheHandle())
    }

    @Test
    fun backSlidesTheSheetOutAndThenTellsTheOwner() {
        show()
        compose.mainClock.autoAdvance = false
        // Back sets the stop to Hidden; the sheet slides down with the sheet spring before it is closed.
        ask(SheetStop.Hidden)
        compose.mainClock.advanceTimeBy(120)
        assertEquals(0, closed)
        assertTrue("the sheet is on its way down: ${sheetHeight()}", sheetHeight().value in 1f..147f)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun ridingControlsFinishFadingOutWhenAShortFullStopRestsInTheFadeSpan() {
        val ride = RideFade()
        val bottoms = mutableListOf<Float>()
        stop = SheetStop.Half
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Route",
                        topSpace = 128.dp,
                        bottomInset = 0.dp,
                        ride = ride,
                        above = { Box(Modifier.fillMaxWidth().height(56.dp)) { Text("My location") } },
                        onMapBottom = { bottoms += it.value },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("5 min") } },
                        // Whole height 48 + 100 + 560 + 16 (bottom padding) = 724 dp: rests at top
                        // 191 dp, 63 dp under topSpace, so the 56 dp controls sit 7 dp past topSpace.
                        body = { Box(Modifier.fillMaxWidth().height(560.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1f, ride.alpha, 0.01f)
        compose.onNodeWithText("My location").assertIsDisplayed()
        assertEquals(915f - (915f - 128f) * 0.5f - 56f, bottoms.last(), 1f)

        // Raised to Full: once settled in the lower half of the fade span, the controls finish fading
        // out instead of staying half-faded, and the uncovered map reaches the sheet's top.
        ask(SheetStop.Full)
        compose.waitForIdle()
        assertEquals(724f, sheetHeight().value, 1f)
        assertEquals(0f, ride.alpha, 0.01f)
        compose.onNodeWithText("My location").assertIsNotDisplayed()
        assertEquals(915f - 724f, bottoms.last(), 1f)

        // Dragging down starts from 0 (no 1-frame jump back to half-faded) and fades back in at Half.
        compose.mainClock.autoAdvance = false
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot()
        val x = (handle.left.value + handle.right.value) / 2
        val y = (handle.top.value + handle.bottom.value) / 2
        compose.onRoot().performTouchInput {
            down(Offset(x, y))
            moveBy(Offset(0f, 24f))
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0f, ride.alpha, 0.01f)
        compose.onRoot().performTouchInput {
            moveBy(Offset(0f, 300f))
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(SheetStop.Half, stop)
        assertEquals(1f, ride.alpha, 0.01f)
        compose.onNodeWithText("My location").assertIsDisplayed()
    }

    @Test
    fun ridingControlsFinishFadingInWhenARestingStopSitsInTheUpperHalfOfTheFadeSpan() {
        val ride = RideFade()
        val bottoms = mutableListOf<Float>()
        stop = SheetStop.Half
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Place",
                        topSpace = 128.dp,
                        bottomInset = 0.dp,
                        ride = ride,
                        above = { Box(Modifier.fillMaxWidth().height(56.dp)) { Text("My location") } },
                        onMapBottom = { bottoms += it.value },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Place") } },
                        // Whole height 48 + 100 + 520 + 16 = 684 dp: rests at top 231 dp, so the 56 dp
                        // controls sit at 175 dp (47 dp past topSpace, raw fade 0.73 >= 0.5).
                        body = { Box(Modifier.fillMaxWidth().height(520.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        ask(SheetStop.Full)
        assertEquals(SheetStop.Full, stop)
        compose.waitForIdle()
        assertEquals(684f, sheetHeight().value, 1f)
        assertEquals(1f, ride.alpha, 0.01f)
        compose.onNodeWithText("My location").assertIsDisplayed()
        assertEquals(915f - 684f - 56f, bottoms.last(), 1f)
    }

    @Test
    fun ridingControlsBlendSmoothlyWhenALoadedCardShrinksTheSheetThroughHalfFade() {
        val ride = RideFade()
        var lengthUnknown by mutableStateOf(true)
        var showAbove by mutableStateOf(true)
        stop = SheetStop.Full
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Place",
                        topSpace = 128.dp,
                        bottomInset = 0.dp,
                        lengthUnknown = lengthUnknown,
                        ride = ride,
                        above = if (showAbove) ({ Box(Modifier.fillMaxWidth().height(56.dp)) { Text("My location") } }) else null,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Place") } },
                        body = { Box(Modifier.fillMaxWidth().height(520.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(0f, ride.alpha, 0.01f)

        // Card arrives: full shrinks from maxSheet down to 684 dp (atTarget crosses 0 -> 0.5 -> 0.73).
        // Alpha must rise smoothly without a 1-frame jump when restAlphaTarget switches 0f -> 1f.
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            lengthUnknown = false
            Snapshot.sendApplyNotifications()
        }
        val alphas = mutableListOf<Float>()
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            alphas += ride.alpha
        }
        for (i in 1 until alphas.size) {
            val step = alphas[i] - alphas[i - 1]
            // Alpha may dip briefly as atTarget crosses (0, 0.5) before restTargetAnim blends 0 -> 1,
            // never jumping in one frame.
            assertTrue("alpha jumped at frame $i: ${alphas[i - 1]} -> ${alphas[i]}", step in -0.15f..0.25f)
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(1f, ride.alpha, 0.01f)

        // Clearing above while resting in the fade span hides it cleanly; Back closes cleanly.
        compose.runOnUiThread {
            showAbove = false
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        assertEquals(0f, ride.alpha, 0.01f)
        ask(SheetStop.Hidden)
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun aRestoredSheetRestingInTheFadeSpanSettlesRidingControlsAtOnceWithoutFlashing() {
        val restoration = StateRestorationTester(compose)
        val ride = RideFade()
        val seenAlphas = mutableListOf<Float>()
        stop = SheetStop.Full
        restoration.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Route",
                        topSpace = 128.dp,
                        bottomInset = 0.dp,
                        ride = ride,
                        above = { Box(Modifier.fillMaxWidth().height(56.dp)) { Text("My location") } },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("5 min") } },
                        body = { Box(Modifier.fillMaxWidth().height(560.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(0f, ride.alpha, 0.01f)

        compose.mainClock.autoAdvance = false
        restoration.emulateSavedInstanceStateRestore()
        repeat(6) {
            compose.mainClock.advanceTimeByFrame()
            if (sheetHeight().value > 0f) seenAlphas += ride.alpha
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(0f, ride.alpha, 0.01f)
        compose.onNodeWithText("My location").assertIsNotDisplayed()
        assertTrue(
            "alphas after restore should stay hidden on every frame: $seenAlphas",
            seenAlphas.isNotEmpty() && seenAlphas.all { it <= 0.01f },
        )
    }

    @Test
    fun aCancelledCloseDragWithOneOpenStopDoesNotReportStopChangeAndStaysHalfWhenStopsReturn() {
        var containerHeight by mutableStateOf(915.dp)
        var bodyHeight by mutableStateOf(200.dp)
        stop = SheetStop.Lowest
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxWidth().height(containerHeight)) {
                    MapSheet(
                        stop = stop,
                        onStopChange = {
                            asked += it
                            stop = it
                        },
                        paneTitle = "Map layers",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        heights = SheetHeights.HalfAndFull,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Map layers") } },
                        body = { Box(Modifier.fillMaxWidth().height(bodyHeight)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        // 48 + 100 + 200 + 16 = 364 dp < 400 dp half: only one open stop (Full).
        assertEquals(364f, sheetHeight().value, 1f)
        assertEquals(listOf("Close"), actionsOfTheHandle())

        // Cancelled close drag: released above halfway, so it settles back to the single open stop.
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipeDown(centerY, centerY + 100f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(emptyList<SheetStop>(), asked)
        assertEquals(0, closed)
        assertEquals(SheetStop.Lowest, stop)
        assertEquals(364f, sheetHeight().value, 1f)

        // Content grows past half: the sheet settles at Lowest (half = 400 dp), not Full (800 dp).
        compose.runOnUiThread {
            bodyHeight = 1200.dp
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        assertEquals(400f, sheetHeight().value, 1f)
        assertEquals(listOf("Expand", "Close"), actionsOfTheHandle())

        // Window shrinks into split screen so handle + header is within 24 dp of maxSheet (1 open stop).
        compose.runOnUiThread {
            containerHeight = 280.dp
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        assertEquals(165f, sheetHeight().value, 1f)
        assertEquals(listOf("Close"), actionsOfTheHandle())

        // Cancelled close drag in split screen, then window grows back: stays at half (400 dp), not Full.
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipeDown(centerY, centerY + 40f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(emptyList<SheetStop>(), asked)
        compose.runOnUiThread {
            containerHeight = 915.dp
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        assertEquals(400f, sheetHeight().value, 1f)

        // A full swipe down with one open stop still closes the sheet.
        compose.runOnUiThread {
            bodyHeight = 200.dp
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipeDown(centerY, centerY + 250f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(listOf(SheetStop.Hidden), asked)
        assertEquals(1, closed)
        assertEquals(0f, sheetHeight().value, 1f)
    }

    @Test
    fun catchingAClosingSingleStopSheetAndReleasingOpenLetsBackCloseItAgain() {
        stop = SheetStop.Lowest
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = {
                            asked += it
                            stop = it
                        },
                        paneTitle = "Map layers",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        heights = SheetHeights.HalfAndFull,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Map layers") } },
                        body = { Box(Modifier.fillMaxWidth().height(200.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(364f, sheetHeight().value, 1f)
        assertEquals(listOf("Close"), actionsOfTheHandle())

        // Back starts closing the single-stop sheet; catch it mid-close and release back open.
        compose.mainClock.autoAdvance = false
        ask(SheetStop.Hidden)
        compose.mainClock.advanceTimeBy(60)
        assertTrue("expected sheet to be closing, height=${sheetHeight().value}", sheetHeight().value in 220f..363f)

        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput {
            down(center)
            advanceEventTime(16)
            moveBy(Offset(0f, -60f))
            advanceEventTime(16)
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(0, closed)
        assertEquals(364f, sheetHeight().value, 1f)
        assertTrue("expected owner stop to leave Hidden, asked=$asked, stop=$stop", stop != SheetStop.Hidden)

        // Pressing Back again now closes the sheet.
        ask(SheetStop.Hidden)
        compose.waitForIdle()
        assertEquals(1, closed)
        assertEquals(0f, sheetHeight().value, 1f)
    }

    @Test
    fun aPanelWithoutRideKeepsItsRidingSnackbarVisibleInTheLowerFadeSpan() {
        stop = SheetStop.Lowest
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Map layers",
                        topSpace = 128.dp,
                        bottomInset = 0.dp,
                        heights = SheetHeights.One,
                        above = { Box(Modifier.fillMaxWidth().height(56.dp)) { Text("Snackbar") } },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) { Text("Map layers") } },
                        body = { Box(Modifier.fillMaxWidth().height(560.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Snackbar").assertIsDisplayed()
    }
}

/**
 * With Android's "Remove animations" (duration scale 0) a sheet shows its end state as soon as the
 * change is composed: the move ends on its first frame, at its stop, at a new stop, and gone after Back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapSheetWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    private var stop by mutableStateOf(SheetStop.Lowest)
    private var closed = 0

    private fun sheetHeight() = compose.onNodeWithTag("sheet").getUnclippedBoundsInRoot().let { it.bottom - it.top }

    /** A new stop from the owner, seen by the next frame though the clock is stopped. */
    private fun ask(to: SheetStop) =
        compose.runOnUiThread {
            stop = to
            Snapshot.sendApplyNotifications()
        }

    /**
     * The frames a change takes to show without animations: one to compose it, one for the sheet's
     * move (which ends on its first frame), one to lay out where it ended.
     */
    private fun threeFrames() = repeat(3) { compose.mainClock.advanceTimeByFrame() }

    @Test
    fun theSheetJumpsToEachStopAndOut() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Kunsthaus",
                        topSpace = 115.dp,
                        bottomInset = 0.dp,
                        onClosed = { closed++ },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) },
                        body = { Box(Modifier.fillMaxWidth().height(1200.dp)) },
                    )
                }
            }
        }
        // The first frames compose and measure the header; then the opening ends on its first frame.
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(148f, sheetHeight().value, 1f)
        ask(SheetStop.Full)
        threeFrames()
        assertEquals(800f, sheetHeight().value, 1f)
        ask(SheetStop.Hidden)
        threeFrames()
        assertEquals(0f, sheetHeight().value, 1f)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1, closed)
    }

    @Test
    fun ridingControlsInTheFadeSpanHideAtOnceWithoutAnimations() {
        val ride = RideFade()
        stop = SheetStop.Half
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    MapSheet(
                        stop = stop,
                        onStopChange = { stop = it },
                        paneTitle = "Route",
                        topSpace = 128.dp,
                        bottomInset = 0.dp,
                        ride = ride,
                        above = { Box(Modifier.fillMaxWidth().height(56.dp)) { Text("My location") } },
                        sheetModifier = Modifier.testTag("sheet"),
                        header = { Box(Modifier.fillMaxWidth().height(100.dp)) },
                        body = { Box(Modifier.fillMaxWidth().height(560.dp)) },
                    )
                }
            }
        }
        threeFrames()
        assertEquals(1f, ride.alpha, 0.01f)
        compose.onNodeWithText("My location").assertIsDisplayed()
        ask(SheetStop.Full)
        // Two frames for the sheet's move, two for restMix, one for layout.
        repeat(5) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0f, ride.alpha, 0.01f)
        compose.onNodeWithText("My location").assertIsNotDisplayed()
    }
}
