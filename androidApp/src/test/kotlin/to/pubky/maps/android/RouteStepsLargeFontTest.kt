package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.ROUTE_STEPS_LOADING
import to.pubky.maps.routing.RouteStepsLoading
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop

/**
 * Route step lines, Stops rows and step preview keep every word whole on narrow split screens and
 * large fonts: when a word does not fit beside the leading icon (or preview buttons), the icon
 * moves above the text so street names like "Museumstrasse." and "Hirschengraben." stay unbroken.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w280dp-h915dp-notnight-mdpi")
class RouteStepsLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(
        directions: Directions = RouteFixtures.directions(),
        stop: SheetStop = SheetStop.Full,
        fontScale: Float = 2f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme { RouteScreen(RouteFixtures.ui(directions), stop = stop) }
            }
        }
        compose.waitForIdle()
    }

    private fun textLayoutOf(
        text: String,
        scroll: Boolean = true,
    ): TextLayoutResult {
        val matcher =
            compose
                .onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag("sheet")), useUnmergedTree = true)
                .onFirst()
        val node =
            (if (scroll) matcher.performScrollTo() else matcher)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(results)
        return results.single()
    }

    private fun assertWholeWords(
        text: String,
        scroll: Boolean = true,
    ) {
        val layout = textLayoutOf(text, scroll = scroll)
        for (line in 0 until layout.lineCount) {
            assertFalse("\"$text\" is cut on line $line", layout.isLineEllipsized(line))
            if (line == layout.lineCount - 1) continue
            val end = layout.getLineEnd(line)
            val atSpace = text[end - 1].isWhitespace() || (end < text.length && text[end].isWhitespace())
            assertTrue("\"$text\" broke mid-word after \"${text.substring(0, end)}\"", atSpace)
        }
    }

    private fun assertStackedFullWidth(text: String) {
        val row =
            compose
                .onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag("sheet")))
                .onFirst()
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        val textBounds =
            compose
                .onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag("sheet")), useUnmergedTree = true)
                .onFirst()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected \"$text\" stacked below icon at row start (row=$row, text=$textBounds)",
            textBounds.left - row.left < 24.dp && textBounds.top - row.top > 32.dp,
        )
    }

    @Test
    fun onASplitScreenAtLargeFontStepInstructionsKeepEveryWordWhole() {
        show(stop = SheetStop.Full)
        compose.onRoot().captureRoboImage("screenshots/route-plan-steps-large-font-splitphone-light.png")

        assertWholeWords("Turn right onto Museumstrasse.")
        assertStackedFullWidth("Turn right onto Museumstrasse.")
        assertWholeWords("Bear right onto Bahnhofquai.")
        assertWholeWords("Turn right onto Seilergraben.")
        assertWholeWords("Bear right onto Hirschengraben.")
        assertWholeWords("Bear right onto Heimplatz.")

        // Hyphenated compound word wider than the 248 dp full row still stacks its icon above and never ellipsizes.
        assertStackedFullWidth("Turn left onto Rudolf-Brun-Brücke.")
        val longLayout = textLayoutOf("Turn left onto Rudolf-Brun-Brücke.")
        assertFalse((0 until longLayout.lineCount).any(longLayout::isLineEllipsized))
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-night-mdpi")
    fun inTheDarkStepInstructionsKeepEveryWordWhole() {
        show(stop = SheetStop.Full)
        compose.onRoot().captureRoboImage("screenshots/route-plan-steps-large-font-splitphone-dark.png")
        assertWholeWords("Turn right onto Museumstrasse.")
    }

    @Test
    fun onASplitScreenAtLargeFontStepPreviewKeepsStreetNamesWhole() {
        show(directions = RouteFixtures.directions(shownStep = 1), stop = SheetStop.Lowest)
        assertWholeWords("Turn right onto Museumstrasse.", scroll = false)
    }

    @Test
    fun onASplitScreenAtNormalFontStepPreviewKeepsStreetNamesWhole() {
        show(directions = RouteFixtures.directions(shownStep = 4), stop = SheetStop.Lowest, fontScale = 1f)
        assertWholeWords("Turn left onto Rudolf-Brun-Brücke.", scroll = false)
        val previewText =
            compose
                .onAllNodesWithText("Turn left onto Rudolf-Brun-Brücke.", useUnmergedTree = true)
                .onFirst()
                .getUnclippedBoundsInRoot()
        val prev = compose.onNodeWithContentDescription("Previous step").getUnclippedBoundsInRoot()
        assertTrue("Previous/Next buttons ($prev) move under long step ($previewText)", prev.top >= previewText.bottom)
    }

    @Test
    fun onASplitScreenAtLargeFontStopsSectionKeepsLongStopNameWhole() {
        val longStop = RouteStop("osm:node/21", GeoPoint(47.3748, 8.5435), "Museumstrasse")
        val directions =
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(longStop, RouteFixtures.stop2),
            )
        show(directions = directions, stop = SheetStop.Full)
        assertWholeWords("Museumstrasse")
        assertStackedFullWidth("Museumstrasse")
    }

    @Test
    fun onASplitScreenAtLargeFontRouteStepsLoadingStacksLongStepSkeleton() {
        var stepIndex by mutableIntStateOf(0)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme { RouteStepsLoading(listOf(RouteFixtures.steps[stepIndex])) }
            }
        }

        fun firstBarTopDp(index: Int): Float {
            stepIndex = index
            compose.waitForIdle()
            val pixels = compose.onNodeWithTag(ROUTE_STEPS_LOADING).captureToImage().toPixelMap()
            val midX = pixels.width / 2
            val firstGreyY =
                (0 until pixels.height).first { y ->
                    val c = pixels[midX, y]
                    c.alpha > 0.2f && c.red < 0.9f
                }
            return with(compose.density) { firstGreyY.toDp().value }
        }

        val besideBarTop = firstBarTopDp(0) // "Drive north."
        val stackedBarTop = firstBarTopDp(1) // "Turn right onto Museumstrasse."
        assertTrue(
            "Expected stacked loading bar ($stackedBarTop dp) below leading circle vs beside ($besideBarTop dp)",
            besideBarTop < 35f && stackedBarTop > besideBarTop + 30f,
        )
    }

    @Test
    fun rightToLeftOnASplitScreenAtLargeFontStepInstructionsKeepEveryWordWhole() {
        show(stop = SheetStop.Full, layoutDirection = LayoutDirection.Rtl)
        assertWholeWords("Turn right onto Museumstrasse.")
        assertWholeWords("Bear right onto Hirschengraben.")

        val stackedRow = compose.onNodeWithText("Turn right onto Museumstrasse.").performScrollTo().getUnclippedBoundsInRoot()
        val stackedText =
            compose
                .onAllNodesWithText("Turn right onto Museumstrasse.", useUnmergedTree = true)
                .onFirst()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "In RTL stacked row ($stackedRow) text ($stackedText) aligns to right start edge below icon",
            stackedRow.right - stackedText.right < 24.dp && stackedText.top - stackedRow.top > 32.dp,
        )

        val besideRow = compose.onNodeWithText("Drive north.").performScrollTo().getUnclippedBoundsInRoot()
        val besideText =
            compose
                .onAllNodesWithText("Drive north.", useUnmergedTree = true)
                .onFirst()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "In RTL beside row ($besideRow) text ($besideText) sits left of the leading icon on the right",
            besideRow.right - besideText.right >= 48.dp,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun onAPhoneAtLargeFontStepsStayBesideTheirIcon() {
        show(stop = SheetStop.Full, fontScale = 2f)
        assertWholeWords("Turn right onto Museumstrasse.")
        val row = compose.onNodeWithText("Turn right onto Museumstrasse.").getUnclippedBoundsInRoot()
        val text =
            compose
                .onAllNodesWithText("Turn right onto Museumstrasse.", useUnmergedTree = true)
                .onFirst()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "On 412 dp phone at 2f the text ($text) sits beside the leading icon inside row ($row)",
            text.left - row.left >= 48.dp,
        )
    }
}
