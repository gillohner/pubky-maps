package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.map.RouteThroughRemovePill
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/**
 * Tests for [RouteThroughRemovePill]: measured centering over the tapped `through` dot, `LabelIcon`
 * scaling at 200 % font, clamping inside [safeBounds] and container bounds in LTR and RTL,
 * unbounded constraints, and narrow-width wrapping.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class RouteDragRemovePillTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showPill(
        anchorDp: DpOffset,
        safeBounds: DpRect? = null,
        containerWidth: Dp = 412.dp,
        containerHeight: Dp = 915.dp,
        fontScale: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr,
        onRemove: () -> Unit = {},
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides direction,
            ) {
                PubkyMapsTheme {
                    Box(Modifier.size(containerWidth, containerHeight)) {
                        RouteThroughRemovePill(
                            anchorDp = anchorDp,
                            safeBounds = safeBounds,
                            onRemove = onRemove,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }

    private fun pillIconWidth(): Dp {
        val pill = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        val label = compose.onNodeWithText("Remove", useUnmergedTree = true).getUnclippedBoundsInRoot()
        return label.left - pill.left - Space.md - Space.xs
    }

    @Test
    fun normalFontCentersPillOnAnchorAndUses18DpIcon() {
        val anchorX = 200.dp
        showPill(anchorDp = DpOffset(anchorX, 400.dp), fontScale = 1f)
        val pill = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        val centerX = (pill.left + pill.right) / 2f
        assertEquals(anchorX.value, centerX.value, 1f)
        assertEquals(18f, pillIconWidth().value, 0.5f)
        assertTrue(pill.bottom - pill.top >= TouchTarget)
    }

    @Test
    fun largeFontCentersPillOnAnchorAndScalesIconTo30Dp() {
        val anchorX = 200.dp
        showPill(anchorDp = DpOffset(anchorX, 400.dp), fontScale = 2f)
        val pill = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        val centerX = (pill.left + pill.right) / 2f
        assertEquals(anchorX.value, centerX.value, 1f)
        assertEquals(30f, pillIconWidth().value, 1f)
        assertTrue(pill.bottom - pill.top >= TouchTarget)
    }

    @Test
    fun rtlPlacesPillAtPhysicalAnchorAndClampsWithinSafeEdges() {
        val safe = DpRect(left = 0.dp, top = 120.dp, right = 300.dp, bottom = 780.dp)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    Column(Modifier.size(412.dp, 915.dp)) {
                        Box(Modifier.size(412.dp, 300.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(160.dp, 220.dp),
                                safeBounds = safe,
                                onRemove = {},
                            )
                        }
                        Box(Modifier.size(412.dp, 300.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(295.dp, 220.dp),
                                safeBounds = safe,
                                onRemove = {},
                            )
                        }
                        Box(Modifier.size(412.dp, 300.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(5.dp, 220.dp),
                                safeBounds = safe,
                                onRemove = {},
                            )
                        }
                    }
                }
            }
        }
        val pills = compose.pillBoundsList()
        assertEquals(3, pills.size)
        val centered = pills[0]
        assertEquals(160f, ((centered.left + centered.right) / 2f).value, 1f)
        val rightClamped = pills[1]
        assertEquals((safe.right - Space.md).value, rightClamped.right.value, 1f)
        val leftClamped = pills[2]
        assertEquals((safe.left + Space.md).value, leftClamped.left.value, 1f)
    }

    private fun ComposeTestRule.pillBoundsList() =
        onAllNodes(hasContentDescription("Remove route point")).let { nodes ->
            List(nodes.fetchSemanticsNodes().size) { nodes[it].getUnclippedBoundsInRoot() }
        }

    @Test
    fun clampsInsideTopAndRightSafeEdges() {
        val safe = DpRect(left = 40.dp, top = 160.dp, right = 380.dp, bottom = 520.dp)
        var removed = 0
        // Right + top edge: flips below dot and hugs right margin without clipping.
        showPill(anchorDp = DpOffset(375.dp, 165.dp), safeBounds = safe, fontScale = 2f, onRemove = { removed++ })
        val topRight = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        assertEquals((safe.right - Space.md).value, topRight.right.value, 1f)
        assertTrue(topRight.top >= 165.dp)
        assertTrue(topRight.bottom <= safe.bottom - Space.md + 0.5.dp)
        compose.onNodeWithContentDescription("Remove route point").performClick()
        assertEquals(1, removed)
    }

    @Test
    fun clampsInsideLeftAndBottomSafeEdgesIncludingShortSafeBounds() {
        val safe = DpRect(left = 40.dp, top = 160.dp, right = 380.dp, bottom = 520.dp)
        // Left + bottom edge: anchor below safe.bottom engages bottom clamping and hugs left margin.
        showPill(anchorDp = DpOffset(45.dp, 530.dp), safeBounds = safe, fontScale = 2f)
        val bottomLeft = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        assertEquals((safe.left + Space.md).value, bottomLeft.left.value, 1f)
        assertEquals((safe.bottom - Space.md).value, bottomLeft.bottom.value, 1f)
    }

    @Test
    fun shortSafeBoundsFlipsBelowAndClampsAtBottomEdge() {
        val shortSafe = DpRect(left = 0.dp, top = 160.dp, right = 400.dp, bottom = 250.dp)
        showPill(anchorDp = DpOffset(200.dp, 175.dp), safeBounds = shortSafe, fontScale = 2f)
        val pill = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        assertTrue(pill.top >= shortSafe.top + Space.md - 0.5.dp)
        assertEquals((shortSafe.bottom - Space.md).value, pill.bottom.value, 1f)
    }

    @Test
    fun safeBoundsNullClampsWithinContainerBounds() {
        showPill(
            anchorDp = DpOffset(408.dp, 920.dp),
            safeBounds = null,
            containerWidth = 412.dp,
            containerHeight = 915.dp,
            fontScale = 2f,
        )
        val pill = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        assertEquals((412.dp - Space.md).value, pill.right.value, 1f)
        assertEquals((915.dp - Space.md).value, pill.bottom.value, 1f)
    }

    @Test
    fun oversizedSafeBoundsStillClampsWithinContainerBounds() {
        val staleLarger = DpRect(left = 0.dp, top = 0.dp, right = 800.dp, bottom = 900.dp)
        showPill(
            anchorDp = DpOffset(750.dp, 850.dp),
            safeBounds = staleLarger,
            containerWidth = 320.dp,
            containerHeight = 480.dp,
            fontScale = 2f,
        )
        val pill = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        assertEquals((320.dp - Space.md).value, pill.right.value, 1f)
        assertEquals((480.dp - Space.md).value, pill.bottom.value, 1f)
    }

    @Test
    fun unboundedContainerKeepsPlacedPillInsideLayoutAndClickable() {
        var removed = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.wrapContentSize(unbounded = true)) {
                        RouteThroughRemovePill(
                            anchorDp = DpOffset(220.dp, 260.dp),
                            safeBounds = null,
                            onRemove = { removed++ },
                            modifier = Modifier,
                        )
                    }
                }
            }
        }
        val pill = compose.onNodeWithContentDescription("Remove route point").getUnclippedBoundsInRoot()
        assertEquals(220f, ((pill.left + pill.right) / 2f).value, 1f)
        compose.onNodeWithContentDescription("Remove route point").performClick()
        assertEquals(1, removed)
    }

    @Test
    fun narrowSafeBoundsWrapsInsteadOfClippingRemoveLabel() {
        val narrow = DpRect(left = 0.dp, top = 100.dp, right = 140.dp, bottom = 600.dp)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Column(Modifier.size(412.dp, 915.dp)) {
                        Box(Modifier.size(412.dp, 250.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(200.dp, 180.dp),
                                safeBounds = null,
                                onRemove = {},
                            )
                        }
                        Box(Modifier.size(412.dp, 300.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(70.dp, 220.dp),
                                safeBounds = narrow,
                                onRemove = {},
                            )
                        }
                    }
                }
            }
        }
        val labelNodes = compose.onAllNodes(hasText("Remove"), useUnmergedTree = true)
        val labels = List(labelNodes.fetchSemanticsNodes().size) { labelNodes[it].getUnclippedBoundsInRoot() }
        assertEquals(2, labels.size)
        val singleLineHeight = labels[0].bottom - labels[0].top
        val wrappedHeight = labels[1].bottom - labels[1].top
        assertTrue(
            "Expected wrapped height ($wrappedHeight) > 1.5 * single-line ($singleLineHeight)",
            wrappedHeight > singleLineHeight * 1.5f,
        )
        val pills = compose.pillBoundsList()
        assertTrue(pills[1].left >= narrow.left + Space.md - 0.5.dp)
        assertTrue(pills[1].right <= narrow.right - Space.md + 0.5.dp)
    }

    @Test
    fun degenerateTightSafeBoundsDoesNotCrash() {
        val tiny = DpRect(left = 50.dp, top = 100.dp, right = 70.dp, bottom = 120.dp)
        showPill(anchorDp = DpOffset(60.dp, 110.dp), safeBounds = tiny, fontScale = 2f)
        compose.onNodeWithContentDescription("Remove route point").assertIsDisplayed()
    }
}
