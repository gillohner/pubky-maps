package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.routing.RoutePanel
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The route panel's two ends keep every word whole: at 200 % font on a 280 dp split screen Swap and
 * Add stop go under the ends, at the end, so "Your location" and "Kunsthaus Zürich" have the row's
 * width after Back; in a narrower window the arrow goes under Back too; where the words fit (a phone at
 * 200 %) the buttons stay beside them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w280dp-h915dp-notnight-mdpi")
class RoutePanelLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val tapped = mutableListOf<String>()

    private fun show(
        fontScale: Float = 2f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme { RouteScreen(RouteFixtures.ui(tapped = tapped)) }
            }
        }
        compose.waitForIdle()
    }

    /** The end's text breaks only at spaces and is never cut with an ellipsis. */
    private fun assertWhole(name: String) {
        val node = compose.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(results)
        val layout = results.single()
        for (line in 0 until layout.lineCount) {
            assertFalse("\"$name\" is cut on line $line", layout.isLineEllipsized(line))
            if (line == layout.lineCount - 1) continue
            val end = layout.getLineEnd(line)
            val atSpace = name[end - 1].isWhitespace() || (end < name.length && name[end].isWhitespace())
            assertTrue("\"$name\" broke mid-word after \"${name.substring(0, end)}\"", atSpace)
        }
    }

    private fun bounds(name: String): DpRect = compose.onNodeWithText(name, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun button(description: String) = compose.onNodeWithContentDescription(description)

    @Test
    fun onASplitScreenAtLargeFontSwapAndAddStopGoUnderTheWholeEnds() {
        show()
        compose.onRoot().captureRoboImage("screenshots/route-panel-large-font-splitphone-light.png")

        assertWhole("Your location")
        assertWhole(RouteFixtures.PLACE_NAME)
        val to = bounds(RouteFixtures.PLACE_NAME)
        val swap = button("Swap start and destination").assertIsDisplayed().getUnclippedBoundsInRoot()
        val add = button("Add stop").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Swap ($swap) is under the destination ($to)", swap.top >= to.bottom)
        assertTrue("Add stop ($add) is at the end, after Swap ($swap)", add.left >= swap.right)
        assertTrue("Swap and Add stop ($add) reach the row's end, past the destination ($to)", add.right >= to.right)
        val from = bounds("Your location")
        val back = button("Back").getUnclippedBoundsInRoot()
        assertTrue("Back ($back) is at the start, before the start's name ($from)", back.right <= from.left)
        // TalkBack reads by rows: Back shares the start's row, so it is read first.
        assertTrue("Back ($back) is beside the start's first line ($from)", back.top < from.bottom && back.bottom > from.top)

        button("Swap start and destination").performClick()
        button("Add stop").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("swap", "add stop", "close"), tapped)
    }

    @Test
    fun rightToLeftTheButtonsUnderTheEndsSitAtTheLeft() {
        show(layoutDirection = LayoutDirection.Rtl)

        assertWhole("Your location")
        assertWhole(RouteFixtures.PLACE_NAME)
        val to = bounds(RouteFixtures.PLACE_NAME)
        val swap = button("Swap start and destination").getUnclippedBoundsInRoot()
        val add = button("Add stop").getUnclippedBoundsInRoot()
        assertTrue("Swap ($swap) is under the destination ($to)", swap.top >= to.bottom)
        assertTrue("Add stop ($add) is at the end (left), before Swap ($swap)", add.right <= swap.left)
        assertTrue("Swap and Add stop ($add) reach the row's end (left), past the destination ($to)", add.left <= to.left)
        val back = button("Back").getUnclippedBoundsInRoot()
        assertTrue("Back ($back) is at the start (right), after the destination ($to)", back.left >= to.right)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-night-mdpi")
    fun inTheDarkTheButtonsUnderTheEndsKeepTheirLook() {
        show()
        compose.onRoot().captureRoboImage("screenshots/route-panel-large-font-splitphone-dark.png")
        assertWhole(RouteFixtures.PLACE_NAME)
        button("Swap start and destination").assertIsDisplayed()
    }

    /**
     * In a 238 dp window even the width after Back is too narrow for the arrow and "Kunsthaus" (it
     * broke as "Kunstha / us"): the arrow goes under Back, in its column, and the destination starts
     * where the start does.
     */
    @Test
    @Config(qualifiers = "w238dp-h915dp-notnight-mdpi")
    fun inANarrowerWindowTheArrowGoesUnderBackSoTheDestinationKeepsItsWords() {
        show()
        compose.onRoot().captureRoboImage("screenshots/route-panel-large-font-narrowsplit-light.png")

        assertWhole("Your location")
        assertWhole(RouteFixtures.PLACE_NAME)
        val from = bounds("Your location")
        val to = bounds(RouteFixtures.PLACE_NAME)
        val back = button("Back").getUnclippedBoundsInRoot()
        assertEquals("The destination ($to) starts where the start ($from) does", from.left.value, to.left.value, 0.5f)
        assertTrue("The destination ($to) is under Back ($back), clear of it", to.top >= back.bottom)
        assertTrue("Back ($back) is beside the start's first line ($from)", back.top < from.bottom && back.bottom > from.top)
        val swap = button("Swap start and destination").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Swap ($swap) is under the destination ($to)", swap.top >= to.bottom)
        // The destination is still read and tapped as one end.
        compose.onNodeWithContentDescription("Destination: ${RouteFixtures.PLACE_NAME}").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w238dp-h915dp-night-mdpi")
    fun inANarrowerWindowInTheDarkTheArrowUnderBackKeepsItsLook() {
        show()
        compose.onRoot().captureRoboImage("screenshots/route-panel-large-font-narrowsplit-dark.png")
        assertWhole(RouteFixtures.PLACE_NAME)
    }

    @Test
    @Config(qualifiers = "w238dp-h915dp-notnight-mdpi")
    fun inANarrowerWindowRightToLeftTheArrowSitsUnderBackAtTheRight() {
        show(layoutDirection = LayoutDirection.Rtl)

        assertWhole(RouteFixtures.PLACE_NAME)
        val from = bounds("Your location")
        val to = bounds(RouteFixtures.PLACE_NAME)
        val back = button("Back").getUnclippedBoundsInRoot()
        assertEquals("The destination ($to) ends where the start ($from) does", from.right.value, to.right.value, 0.5f)
        assertTrue("The destination ($to) is under Back ($back)", to.top >= back.bottom)
        assertTrue("Back ($back) is at the right, after the start ($from)", back.left >= from.right)
    }

    /**
     * Short names whose one-line form fits after Back but not beside the buttons ("Zoo → Bar"): at
     * every panel width the buttons stay clear of both names, beside them or under them.
     */
    @Test
    fun atEveryWidthSwapAndAddStopStayClearOfShortEnds() {
        var panelWidth by mutableStateOf(200.dp)
        val ui = RouteFixtures.ui(directions = RouteFixtures.directions(from = RouteStart("osm:node/1", RouteFixtures.hb, "Zoo")))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme { Box(Modifier.width(panelWidth)) { RoutePanel(ui, "Bar") } }
            }
        }
        for (width in 200..420 step 4) {
            panelWidth = width.dp
            compose.waitForIdle()
            assertWhole("Zoo")
            assertWhole("Bar")
            for (end in listOf(bounds("Zoo"), bounds("Bar"))) {
                for (name in listOf("Swap start and destination", "Add stop")) {
                    val button = button(name).getUnclippedBoundsInRoot()
                    val overlaps = button.left < end.right && button.right > end.left && button.top < end.bottom && button.bottom > end.top
                    assertFalse("At $width dp $name ($button) covers an end ($end)", overlaps)
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun onAPhoneAtLargeFontTheButtonsStayBesideTheEnds() {
        show()

        assertWhole("Your location")
        assertWhole(RouteFixtures.PLACE_NAME)
        val from = bounds("Your location")
        val to = bounds(RouteFixtures.PLACE_NAME)
        val swap = button("Swap start and destination").getUnclippedBoundsInRoot()
        assertTrue("Swap ($swap) is beside the ends ($from, $to)", swap.left >= to.right && swap.top < to.bottom && swap.bottom > from.top)
    }
}
