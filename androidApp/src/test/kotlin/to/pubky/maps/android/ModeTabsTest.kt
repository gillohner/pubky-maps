package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/**
 * Verifies [RoutePanel]'s travel mode tabs show every label without truncation across standard,
 * compact, and 280 dp split-screen widths at 100 % and 200 % font scales in LTR and RTL.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModeTabsTest {
    @get:Rule
    val compose = createComposeRule()

    private val tabMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val labels =
        listOf(
            TravelMode.Car to "Car",
            TravelMode.Bike to "Bike",
            TravelMode.Walk to "Walk",
            TravelMode.Transit to "Transit",
        )

    private fun showPanel(
        screenWidth: Dp,
        fontScale: Float = 1f,
        rtl: Boolean = false,
        mode: TravelMode = TravelMode.Transit,
        onMode: (TravelMode) -> Unit = {},
    ) {
        val ui = RouteFixtures.ui(RouteFixtures.directions(mode = mode)).copy(onMode = onMode)
        compose.setContent {
            val baseDensity = LocalDensity.current
            val direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale),
                LocalLayoutDirection provides direction,
            ) {
                PubkyMapsTheme {
                    Box(Modifier.width(screenWidth - Space.lg * 2)) {
                        RoutePanel(ui, RouteFixtures.PLACE_NAME)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun textLayout(label: String): TextLayoutResult {
        val nodes = compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("text nodes for $label", 1, nodes.size)
        val results = mutableListOf<TextLayoutResult>()
        nodes
            .single()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return results.single()
    }

    private fun tabBounds(label: String): DpRect =
        compose
            .onNode(hasText(label) and tabMatcher and hasClickAction())
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

    private fun assertAllModesUnclippedAndTouchSized(panelWidth: Dp): List<DpRect> {
        val rects =
            labels.map { (_, label) ->
                val layout = textLayout(label)
                assertFalse(
                    "$label clipped (heightOverflow=${layout.didOverflowHeight}, ellipsized=${(0 until layout.lineCount).any(
                        layout::isLineEllipsized,
                    )})",
                    layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized),
                )
                assertEquals("$label wraps to multiple lines", 1, layout.lineCount)
                val rect = tabBounds(label)
                assertTrue("$label width ${rect.right - rect.left} < $TouchTarget", rect.right - rect.left >= TouchTarget)
                assertTrue("$label height ${rect.bottom - rect.top} < $TouchTarget", rect.bottom - rect.top >= TouchTarget)
                assertTrue("$label extends past panel ($rect, max=$panelWidth)", rect.left >= 0.dp && rect.right <= panelWidth + 0.5.dp)
                rect
            }
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                val a = rects[i]
                val b = rects[j]
                val overlapX = a.right > b.left + 0.5.dp && b.right > a.left + 0.5.dp
                val overlapY = a.bottom > b.top + 0.5.dp && b.bottom > a.top + 0.5.dp
                assertFalse("tabs $i and $j overlap: $a vs $b", overlapX && overlapY)
            }
        }
        return rects
    }

    @Test
    fun splitScreenNormalFontKeepsAllFourTabsOnOneRowWithoutClipping() {
        val screenWidth = 280.dp
        showPanel(screenWidth, fontScale = 1f)
        val rects = assertAllModesUnclippedAndTouchSized(screenWidth - Space.lg * 2)
        val top = rects.first().top
        val bottom = rects.first().bottom
        rects.forEach {
            assertEquals(top.value, it.top.value, 0.5f)
            assertEquals(bottom.value, it.bottom.value, 0.5f)
        }
    }

    @Test
    fun splitScreenNormalFontRtlKeepsAllFourTabsOnOneRowWithoutClipping() {
        val screenWidth = 280.dp
        showPanel(screenWidth, fontScale = 1f, rtl = true)
        val rects = assertAllModesUnclippedAndTouchSized(screenWidth - Space.lg * 2)
        assertTrue("Car sits to the right of Transit in RTL", rects.first().left > rects.last().right - 0.5.dp)
    }

    @Test
    fun compactPhoneLargeFontKeepsAllFourTabsOnOneRowWithoutClipping() {
        val screenWidth = 360.dp
        showPanel(screenWidth, fontScale = 2f)
        val rects = assertAllModesUnclippedAndTouchSized(screenWidth - Space.lg * 2)
        val top = rects.first().top
        rects.forEach { assertEquals(top.value, it.top.value, 0.5f) }
    }

    @Test
    fun splitScreenLargeFontWrapsIntoTwoRowsWithoutClippingInLtrAndRtl() {
        val rtlState = androidx.compose.runtime.mutableStateOf(false)
        val picked = mutableListOf<TravelMode>()
        val screenWidth = 280.dp
        val ui = RouteFixtures.ui(RouteFixtures.directions(mode = TravelMode.Transit)).copy(onMode = { picked += it })
        compose.setContent {
            val baseDensity = LocalDensity.current
            val direction = if (rtlState.value) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, 2f),
                LocalLayoutDirection provides direction,
            ) {
                PubkyMapsTheme {
                    Box(Modifier.width(screenWidth - Space.lg * 2)) {
                        RoutePanel(ui, RouteFixtures.PLACE_NAME)
                    }
                }
            }
        }
        for (rtl in listOf(false, true)) {
            rtlState.value = rtl
            compose.waitForIdle()
            val rects = assertAllModesUnclippedAndTouchSized(screenWidth - Space.lg * 2)
            assertEquals("Car and Bike share row 0 (rtl=$rtl)", rects[0].top.value, rects[1].top.value, 0.5f)
            assertEquals("Walk and Transit share row 1 (rtl=$rtl)", rects[2].top.value, rects[3].top.value, 0.5f)
            assertTrue("Row 1 sits below Row 0 (rtl=$rtl)", rects[2].top >= rects[0].bottom - 0.5.dp)
            if (rtl) {
                assertTrue("Car sits to the right of Bike in RTL", rects[0].left >= rects[1].right - 0.5.dp)
                assertTrue("Walk sits to the right of Transit in RTL", rects[2].left >= rects[3].right - 0.5.dp)
            } else {
                assertTrue("Car sits to the left of Bike in LTR", rects[0].right <= rects[1].left + 0.5.dp)
                assertTrue("Walk sits to the left of Transit in LTR", rects[2].right <= rects[3].left + 0.5.dp)
            }
            compose.onNode(hasText("Transit") and tabMatcher).assertIsSelected()
            compose.onNode(hasText("Bike") and tabMatcher).performClick()
        }
        assertEquals(listOf(TravelMode.Bike, TravelMode.Bike), picked)
    }

    @Test
    fun standardPhoneKeepsEqualTabWidthsAtNormalAndLargeFont() {
        val fontScaleState = androidx.compose.runtime.mutableStateOf(1f)
        val screenWidth = 412.dp
        val ui = RouteFixtures.ui(RouteFixtures.directions(mode = TravelMode.Transit))
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScaleState.value),
            ) {
                PubkyMapsTheme {
                    Box(Modifier.width(screenWidth - Space.lg * 2)) {
                        RoutePanel(ui, RouteFixtures.PLACE_NAME)
                    }
                }
            }
        }
        for (fontScale in listOf(1f, 2f)) {
            fontScaleState.value = fontScale
            compose.waitForIdle()
            val rects = assertAllModesUnclippedAndTouchSized(screenWidth - Space.lg * 2)
            val widths = rects.map { (it.right - it.left).value }
            widths.forEach { assertEquals("equal tab width at fontScale=$fontScale: $widths", widths.first(), it, 1f) }
        }
    }
}
