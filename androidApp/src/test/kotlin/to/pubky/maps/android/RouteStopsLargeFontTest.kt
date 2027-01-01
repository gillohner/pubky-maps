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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The route panel's stop rows keep every word whole at 200 % font: on a 360 dp phone a stop's Remove
 * and drag handle go under its name, at the end ("Central" broke as "Centra / l" beside them); on a
 * 280 dp split screen Swap goes under the list too, beside Add stop ("Kunsthaus" was cut to "Kunsth",
 * a stop's name to "("); where the words fit (a 412 dp phone) everything stays beside the names.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-notnight-mdpi")
class RouteStopsLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val tapped = mutableListOf<String>()

    private fun ui(stops: List<to.pubky.maps.routing.RouteStop> = listOf(RouteFixtures.stop1, RouteFixtures.stop2)) =
        RouteFixtures.ui(
            RouteFixtures.directions(status = RouteFixtures.multiStopFound, stops = stops),
            arrival = "12:09",
            tapped = tapped,
        )

    private fun show(
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        ui: to.pubky.maps.routing.DirectionsUi = ui(),
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme { RouteScreen(ui) }
            }
        }
        compose.waitForIdle()
    }

    /** The panel's text [name]: the topmost drawn one, as the sheet's Stops section names the stops again under it. */
    private fun panelText(name: String): SemanticsNode =
        compose
            .onAllNodesWithText(name, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .filter { it.layoutInfo.isPlaced && it.boundsInRoot.width > 0f }
            .minBy { it.boundsInRoot.top }

    /** The name's text breaks only at spaces and is never cut with an ellipsis. */
    private fun assertWhole(name: String) {
        val node = panelText(name)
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

    private fun bounds(name: String): DpRect {
        val rect = panelText(name).boundsInRoot
        return with(compose.density) { DpRect(rect.left.toDp(), rect.top.toDp(), rect.right.toDp(), rect.bottom.toDp()) }
    }

    private fun button(description: String) = compose.onNodeWithContentDescription(description, useUnmergedTree = true)

    private fun overlaps(
        a: DpRect,
        b: DpRect,
    ) = a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top

    @Test
    fun onASmallPhoneAStopsButtonsGoUnderItsWholeName() {
        show()
        compose.onRoot().captureRoboImage("screenshots/route-plan-stops-large-font-smallphone-light.png")

        for (stop in listOf(RouteFixtures.stop1, RouteFixtures.stop2)) {
            assertWhole(stop.name)
            val name = bounds(stop.name)
            val remove = button("Remove ${stop.name}").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("Remove ($remove) is under ${stop.name} ($name)", remove.top >= name.bottom)
            assertTrue("Remove ($remove) is towards the end, after the start of ${stop.name} ($name)", remove.left > name.left)
        }
        assertWhole("Your location")
        // Swap keeps its place beside the list, on the start's row.
        val from = bounds("Your location")
        val swap = button("Swap start and destination").getUnclippedBoundsInRoot()
        assertTrue("Swap ($swap) is beside the start ($from)", swap.left >= from.right && swap.top < from.bottom)

        button("Remove ${RouteFixtures.stop1.name}").performClick()
        assertEquals(listOf("remove stop 0"), tapped)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-night-mdpi")
    fun onASmallPhoneInTheDarkTheButtonsUnderTheNamesKeepTheirLook() {
        show()
        compose.onRoot().captureRoboImage("screenshots/route-plan-stops-large-font-smallphone-dark.png")
        assertWhole(RouteFixtures.stop2.name)
    }

    @Test
    fun rightToLeftAStopsButtonsUnderItsNameSitAtTheLeft() {
        show(LayoutDirection.Rtl)

        val name = bounds(RouteFixtures.stop1.name)
        val remove = button("Remove ${RouteFixtures.stop1.name}").getUnclippedBoundsInRoot()
        assertTrue("Remove ($remove) is under the name ($name)", remove.top >= name.bottom)
        assertTrue("Remove ($remove) is towards the end (left), after the start of the name ($name)", remove.right < name.right)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenSwapGoesUnderTheListBesideAddStop() {
        show()
        compose.onRoot().captureRoboImage("screenshots/route-plan-stops-large-font-splitphone-light.png")

        assertWhole("Your location")
        for (stop in listOf(RouteFixtures.stop1, RouteFixtures.stop2)) assertWhole(stop.name)
        val add = bounds("Add stop")
        val swap = button("Swap start and destination").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Swap ($swap) shares Add stop's row ($add)", swap.top < add.bottom && swap.bottom > add.top)
        assertTrue("Swap ($swap) is at the end, after Add stop ($add)", swap.left >= add.right)
        val from = bounds("Your location")
        assertFalse("Swap ($swap) left the start's row ($from)", overlaps(swap, from))

        button("Swap start and destination").performClick()
        assertEquals(listOf("swap"), tapped)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-night-mdpi")
    fun onASplitScreenInTheDarkSwapUnderTheListKeepsItsLook() {
        show()
        compose.onRoot().captureRoboImage("screenshots/route-plan-stops-large-font-splitphone-dark.png")
        button("Swap start and destination").assertIsDisplayed()
    }

    /** With 8 stops Add stop is gone and, with no Best order, Swap has the row under the list to itself. */
    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun onASplitScreenWithNoAddStopOrBestOrderSwapStillGoesUnderTheList() {
        val eight =
            (1..8).map {
                to.pubky.maps.routing
                    .RouteStop("osm:node/${30 + it}", RouteFixtures.kunsthaus, "Stop number $it")
            }
        show(ui = RouteFixtures.ui(RouteFixtures.directions(stops = eight), onOptimizeStops = null, tapped = tapped))
        compose.onNodeWithText("Add stop", useUnmergedTree = true).assertDoesNotExist()

        val from = bounds("Your location")
        val swap = button("Swap start and destination").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Swap ($swap) is under the start ($from)", swap.top >= from.bottom)
        button("Swap start and destination").performClick()
        assertEquals(listOf("swap"), tapped)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun onAPhoneTheButtonsStayBesideTheNames() {
        show()

        for (stop in listOf(RouteFixtures.stop1, RouteFixtures.stop2)) {
            assertWhole(stop.name)
            val name = bounds(stop.name)
            val remove = button("Remove ${stop.name}").getUnclippedBoundsInRoot()
            assertTrue("Remove ($remove) is beside ${stop.name} ($name)", remove.left >= name.right && remove.top < name.bottom)
        }
        val from = bounds("Your location")
        val swap = button("Swap start and destination").getUnclippedBoundsInRoot()
        assertTrue("Swap ($swap) is beside the start ($from)", swap.left >= from.right && swap.top < from.bottom)
    }

    /** At every panel width from a split screen up, no name breaks inside a word and no button covers one. */
    @Test
    @Config(qualifiers = "w500dp-h915dp-notnight-mdpi")
    fun atEveryWidthTheNamesStayWholeAndClearOfTheButtons() {
        var panelWidth by mutableStateOf(248.dp)
        val ui = ui(stops = listOf(RouteFixtures.stop2))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme { Box(Modifier.width(panelWidth)) { RoutePanel(ui, RouteFixtures.PLACE_NAME) } }
            }
        }
        for (width in 248..420 step 4) {
            panelWidth = width.dp
            compose.waitForIdle()
            val names = listOf("Your location", RouteFixtures.stop2.name, RouteFixtures.PLACE_NAME)
            for (name in names) assertWhole(name)
            val buttons = listOf("Remove ${RouteFixtures.stop2.name}", "Swap start and destination", "Back")
            for (name in names) {
                val text = bounds(name)
                for (description in buttons) {
                    val b = button(description).getUnclippedBoundsInRoot()
                    assertFalse("At $width dp $description ($b) covers \"$name\" ($text)", overlaps(b, text))
                }
            }
        }
    }
}
