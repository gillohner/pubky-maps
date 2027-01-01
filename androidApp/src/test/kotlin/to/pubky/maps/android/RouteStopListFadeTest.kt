package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.routing.STOP_DRAG_HANDLE
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.math.abs

/**
 * The route panel's list of start, stops and destination fades out at the edge where it is cut off
 * and goes on: at 200 % font on a 360 dp phone the list reaches its height cap with the destination
 * half below it, and read as if its half-drawn row were the last. Read from the drawn pixels (the
 * test runs at 1 px per dp): a faded band shows the panel's colour, not a name's letters.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-notnight-mdpi")
class RouteStopListFadeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(fontScale: Float) {
        val ui =
            RouteFixtures.ui(
                RouteFixtures.directions(
                    status = RouteFixtures.multiStopFound,
                    stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
                ),
                arrival = "12:09",
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme { RouteScreen(ui) }
            }
        }
        compose.waitForIdle()
    }

    /** The waypoints list: the one that scrolls up and down and holds the start. */
    private val list =
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasText("Your location"))

    private fun listBounds(): Rect = compose.onNode(list).fetchSemanticsNode().boundsInRoot

    private fun scrollRange() = compose.onNode(list).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]

    /** The panel's text [name], unclipped: the topmost one, as the sheet's Stops section names the stops again. */
    private fun text(name: String): Rect =
        compose
            .onAllNodesWithText(name, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .filter { it.layoutInfo.isPlaced }
            .minBy { it.positionInRoot.y }
            .let {
                Rect(
                    it.positionInRoot,
                    androidx.compose.ui.geometry
                        .Size(it.size.width.toFloat(), it.size.height.toFloat()),
                )
            }

    /**
     * How far the px of rows [top] until [bottom], between [left] and [right], stray at most from the
     * panel's colour, read at the list's left edge beside the start's row (no icon there).
     */
    private fun PixelMap.ink(
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
    ): Float {
        val panel = this[listBounds().left.toInt() + 1, listBounds().top.toInt() + 1]
        var most = 0f
        for (y in top.toInt() until bottom.toInt()) {
            for (x in left.toInt() until right.toInt()) {
                val c = this[x, y]
                most = maxOf(most, abs(c.red - panel.red), abs(c.green - panel.green), abs(c.blue - panel.blue))
            }
        }
        return most
    }

    private fun pixels() = compose.onRoot().captureToImage().toPixelMap()

    @Test
    fun atALargeFontTheListFadesAtTheBottomWhereTheDestinationIsCutOff() {
        show(fontScale = 2f)
        val bounds = listBounds()
        val range = scrollRange()
        assertEquals("the list starts at its top", 0f, range.value(), 0f)
        assertTrue("the list goes on below its cap", range.maxValue() > 0f)
        val destination = text(RouteFixtures.PLACE_NAME)
        assertTrue(
            "the destination ($destination) is cut by the list's bottom ($bounds)",
            destination.top < bounds.bottom - 8 && destination.bottom > bounds.bottom,
        )
        val image = pixels()
        // The start's name at the list's top, where nothing lies above, is drawn in full ...
        val start = text("Your location")
        val full = image.ink(start.left, start.right, start.top, start.bottom)
        assertTrue("the start's name is drawn in full (ink $full)", full > 0.5f)
        // ... and the destination's first line, 11 to 20 px above the list's bottom edge, at most 62 %.
        val nearEdge = image.ink(destination.left, destination.right, bounds.bottom - 20, bounds.bottom - 11)
        assertTrue("the destination's letters near the bottom edge fade out (ink $nearEdge of $full)", nearEdge < 0.75f * full)
        assertTrue("the destination's letters near the bottom edge are drawn (ink $nearEdge)", nearEdge > 0.1f)
    }

    @Test
    fun scrolledToTheDestinationTheListFadesAtTheTopAndNotAtTheBottom() {
        show(fontScale = 2f)
        compose.onNode(list).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        compose.waitForIdle()
        val bounds = listBounds()
        val range = scrollRange()
        assertEquals("scrolled to the end", range.maxValue(), range.value(), 0f)
        val destination = text(RouteFixtures.PLACE_NAME)
        assertTrue("the destination ($destination) is whole in the list ($bounds)", destination.bottom <= bounds.bottom)
        val image = pixels()
        // The destination's lower half lies within the fade's length of the bottom: drawn in full.
        val lowerHalf = image.ink(destination.left, destination.right, destination.center.y, destination.bottom)
        assertTrue("the destination's name is not faded at the list's end (ink $lowerHalf)", lowerHalf > 0.5f)
        // The row at the list's top, 8 to 20 px below its edge, where rows lie above: at most 62 %.
        val nearTop = image.ink(bounds.left, bounds.right, bounds.top + 8, bounds.top + 20)
        assertTrue("the list's top fades out (ink $nearTop of $lowerHalf)", nearTop < 0.75f * lowerHalf)
        assertTrue("the row at the list's top is drawn (ink $nearTop)", nearTop > 0.1f)
    }

    /**
     * While a stop is held the fade steps aside, so a row dragged past the cut-off edge (or the list
     * scrolling under it) is drawn whole, not see-through; it comes back on drop. Read at the edge on
     * the destination's row: the fade acts on the list's whole layer, the held row's part of it too.
     */
    @Test
    fun whileAStopIsHeldTheListIsNotFadedAndTheFadeComesBackOnDrop() {
        show(fontScale = 2f)
        val bounds = listBounds()
        val destination = text(RouteFixtures.PLACE_NAME)
        val start = text("Your location")

        fun nearBottom(image: PixelMap) = image.ink(destination.left, destination.right, bounds.bottom - 20, bounds.bottom - 11)
        val before = pixels()
        val full = before.ink(start.left, start.right, start.top, start.bottom)
        assertTrue("before the drag the bottom edge fades", nearBottom(before) < 0.75f * full)

        // Stop 1 held by its handle and moved up a little, towards the start, where nothing scrolls.
        val handle = compose.onAllNodesWithTag(STOP_DRAG_HANDLE, useUnmergedTree = true)[0]
        handle.performTouchInput {
            down(center)
            moveBy(
                androidx.compose.ui.geometry
                    .Offset(0f, -24f),
            )
        }
        compose.waitForIdle()
        assertEquals("the held row does not scroll the list", 0f, scrollRange().value(), 0f)
        val held = nearBottom(pixels())
        assertTrue("while a stop is held the destination's letters at the edge are drawn in full (ink $held of $full)", held > 0.9f * full)

        handle.performTouchInput { up() }
        compose.waitForIdle()
        val dropped = nearBottom(pixels())
        assertTrue("after the drop the bottom edge fades again (ink $dropped of $full)", dropped < 0.75f * full)
    }

    @Test
    fun atTheNormalFontTheListFitsAndIsNotFaded() {
        show(fontScale = 1f)
        assertEquals("the list fits", 0f, scrollRange().maxValue(), 0f)
        val bounds = listBounds()
        val destination = text(RouteFixtures.PLACE_NAME)
        assertTrue("the destination ($destination) is whole in the list ($bounds)", destination.bottom <= bounds.bottom)
        val ink = pixels().ink(destination.left, destination.right, destination.top, destination.bottom)
        assertTrue("the destination's name is drawn in full (ink $ink)", ink > 0.5f)
    }
}
