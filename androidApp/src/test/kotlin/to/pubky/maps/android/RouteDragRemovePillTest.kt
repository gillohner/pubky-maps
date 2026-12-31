package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun assertRemoveLabelNotClipped(index: Int = 0) {
        val node = compose.onAllNodes(hasText("Remove"), useUnmergedTree = true)[index].fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        assertFalse("Expected Remove label not to overflow vertically", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected Remove label line $line not to be ellipsized", layout.isLineEllipsized(line))
        }
    }

    @Test
    fun degenerateTightSafeBoundsDoesNotCrash() {
        val tiny = DpRect(left = 50.dp, top = 100.dp, right = 70.dp, bottom = 120.dp)
        showPill(anchorDp = DpOffset(60.dp, 110.dp), safeBounds = tiny, fontScale = 2f)
        val pill = compose.onNodeWithContentDescription("Remove route point").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Expected pill width >= $TouchTarget, was ${pill.right - pill.left}", pill.right - pill.left >= TouchTarget)
        assertTrue("Expected pill height >= $TouchTarget, was ${pill.bottom - pill.top}", pill.bottom - pill.top >= TouchTarget)
        assertTrue(
            "Expected pill within horizontal container bounds, was ${pill.left}..${pill.right}",
            pill.left >= 0.dp && pill.right <= 412.dp,
        )
        assertTrue(
            "Expected pill within vertical container bounds, was ${pill.top}..${pill.bottom}",
            pill.top >= 0.dp && pill.bottom <= 915.dp,
        )
        compose.onNodeWithText("Remove", useUnmergedTree = true).assertIsDisplayed()
        assertRemoveLabelNotClipped()
    }

    @Test
    fun mediumNarrowFreeMapWidthAtLargeFontDoesNotEllipsizeRemoveLabel() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Column(Modifier.size(412.dp, 915.dp)) {
                        Box(Modifier.size(412.dp, 250.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(36.dp, 160.dp),
                                safeBounds = DpRect(left = 0.dp, top = 40.dp, right = 72.dp, bottom = 220.dp),
                                onRemove = {},
                            )
                        }
                        Box(Modifier.size(412.dp, 250.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(48.dp, 160.dp),
                                safeBounds = DpRect(left = 0.dp, top = 40.dp, right = 96.dp, bottom = 220.dp),
                                onRemove = {},
                            )
                        }
                    }
                }
            }
        }
        val pills = compose.pillBoundsList()
        assertEquals(2, pills.size)
        pills.forEachIndexed { index, pill ->
            assertTrue(
                "Expected pill $index width >= $TouchTarget, was ${pill.right - pill.left}",
                pill.right - pill.left >= TouchTarget,
            )
            assertTrue(
                "Expected pill $index inside container width, was ${pill.left}..${pill.right}",
                pill.left >= 0.dp && pill.right <= 412.dp,
            )
            assertRemoveLabelNotClipped(index)
        }
    }

    @Test
    fun narrowFreeMapWidthAtEdgeKeepsTouchTargetAndClampsInsideContainer() {
        val narrowEdge = DpRect(left = 350.dp, top = 200.dp, right = 412.dp, bottom = 700.dp)
        showPill(anchorDp = DpOffset(385.dp, 400.dp), safeBounds = narrowEdge, fontScale = 2f)
        val pill = compose.onNodeWithContentDescription("Remove route point").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Expected pill width >= $TouchTarget, was ${pill.right - pill.left}", pill.right - pill.left >= TouchTarget)
        assertTrue("Expected pill height >= $TouchTarget, was ${pill.bottom - pill.top}", pill.bottom - pill.top >= TouchTarget)
        assertTrue("Expected pill inside container width, was ${pill.left}..${pill.right}", pill.left >= 0.dp && pill.right <= 412.dp)
        assertTrue("Expected pill inside container height, was ${pill.top}..${pill.bottom}", pill.top >= 0.dp && pill.bottom <= 915.dp)
        compose.onNodeWithText("Remove", useUnmergedTree = true).assertIsDisplayed()
        assertRemoveLabelNotClipped()
    }

    @Test
    fun unboundedContainerWithTightSafeBoundsKeepsContainerAtLeastAsLargeAsPill() {
        var removed = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.wrapContentSize(unbounded = true)) {
                        RouteThroughRemovePill(
                            anchorDp = DpOffset(35.dp, 30.dp),
                            safeBounds = DpRect(left = 0.dp, top = 0.dp, right = 70.dp, bottom = 60.dp),
                            onRemove = { removed++ },
                            modifier = Modifier.testTag("pill-root"),
                        )
                    }
                }
            }
        }
        val root = compose.onNodeWithTag("pill-root").getUnclippedBoundsInRoot()
        val pill = compose.onNodeWithContentDescription("Remove route point").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(pill.left >= root.left - 0.5.dp && pill.right <= root.right + 0.5.dp)
        assertTrue(pill.top >= root.top - 0.5.dp && pill.bottom <= root.bottom + 0.5.dp)
        assertTrue(pill.right - pill.left >= TouchTarget)
        assertTrue(pill.bottom - pill.top >= TouchTarget)
        assertRemoveLabelNotClipped()
        compose.onNodeWithContentDescription("Remove route point").performClick()
        assertEquals(1, removed)
    }

    @Test
    fun shortFreeMapHeightAtLargeFontDoesNotCutLabelAndClampsInsideContainer() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Column(Modifier.size(412.dp, 915.dp)) {
                        Box(Modifier.size(412.dp, 200.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(200.dp, 120.dp),
                                safeBounds = null,
                                onRemove = {},
                            )
                        }
                        Box(Modifier.size(412.dp, 200.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(200.dp, 120.dp),
                                safeBounds = DpRect(left = 0.dp, top = 80.dp, right = 412.dp, bottom = 144.dp),
                                onRemove = {},
                            )
                        }
                        Box(Modifier.size(412.dp, 200.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(200.dp, 180.dp),
                                safeBounds = DpRect(left = 0.dp, top = 145.dp, right = 412.dp, bottom = 200.dp),
                                onRemove = {},
                            )
                        }
                    }
                }
            }
        }
        val pills = compose.pillBoundsList()
        assertEquals(3, pills.size)
        val labelNodes = compose.onAllNodes(hasText("Remove"), useUnmergedTree = true)
        val labels = List(labelNodes.fetchSemanticsNodes().size) { labelNodes[it].getUnclippedBoundsInRoot() }
        assertEquals(3, labels.size)
        val naturalLabelHeight = labels[0].bottom - labels[0].top
        val naturalHeight = pills[0].bottom - pills[0].top
        val shortMiddleHeight = pills[1].bottom - pills[1].top
        val shortBottomHeight = pills[2].bottom - pills[2].top
        assertTrue(
            "Expected short middle pill height ($shortMiddleHeight) >= natural ($naturalHeight)",
            shortMiddleHeight >= naturalHeight - 0.5.dp,
        )
        assertTrue(
            "Expected short bottom pill height ($shortBottomHeight) >= natural ($naturalHeight)",
            shortBottomHeight >= naturalHeight - 0.5.dp,
        )
        assertEquals(naturalLabelHeight.value, (labels[1].bottom - labels[1].top).value, 0.5f)
        assertEquals(naturalLabelHeight.value, (labels[2].bottom - labels[2].top).value, 0.5f)
        assertTrue(
            "Expected short bottom pill inside 200dp container, bottom was ${pills[2].bottom - 400.dp}",
            pills[2].bottom <= 600.dp + 0.5.dp,
        )
        assertTrue("Expected short bottom pill top >= 400dp container top, top was ${pills[2].top}", pills[2].top >= 400.dp - 0.5.dp)
    }

    @Test
    fun containerSmallerThanTouchTargetClampsSafelyWithoutCrashing() {
        var removed = 0
        showPill(
            anchorDp = DpOffset(16.dp, 16.dp),
            safeBounds = DpRect(left = 0.dp, top = 0.dp, right = 32.dp, bottom = 32.dp),
            containerWidth = 32.dp,
            containerHeight = 32.dp,
            fontScale = 2f,
            onRemove = { removed++ },
        )
        val pill = compose.onNodeWithContentDescription("Remove route point").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(pill.left >= 0.dp && pill.right <= 32.dp + 0.5.dp)
        assertTrue(pill.top >= 0.dp && pill.bottom <= 32.dp + 0.5.dp)
        compose.onNodeWithContentDescription("Remove route point").performClick()
        assertEquals(1, removed)
    }

    private fun assertFractionalDensityBoundary(fontScale: Float) {
        val fractionalDensity = 2.625f
        lateinit var exactFitBounds: DpRect
        lateinit var onePxTighterBounds: DpRect
        compose.setContent {
            val testDensity = Density(fractionalDensity, fontScale = fontScale)
            CompositionLocalProvider(LocalDensity provides testDensity) {
                PubkyMapsTheme {
                    val measurer = rememberTextMeasurer()
                    val style = MaterialTheme.typography.labelLarge
                    val minTextW =
                        (1..400).first { w ->
                            !measurer
                                .measure(
                                    text = "Remove",
                                    style = style,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    constraints = Constraints(maxWidth = w),
                                ).hasVisualOverflow
                        }
                    val padPx = with(testDensity) { Space.md.roundToPx() }
                    val actualOverheadPx =
                        with(testDensity) {
                            Space.md.roundToPx() * 2 + Space.xs.roundToPx() + 18.sp.toDp().roundToPx()
                        }
                    val exactSafeRight = with(testDensity) { (padPx * 2 + actualOverheadPx + minTextW).toDp() }
                    val tighterSafeRight = with(testDensity) { (padPx * 2 + actualOverheadPx + minTextW - 1).toDp() }
                    exactFitBounds = DpRect(left = 0.dp, top = 40.dp, right = exactSafeRight, bottom = 220.dp)
                    onePxTighterBounds = DpRect(left = 0.dp, top = 40.dp, right = tighterSafeRight, bottom = 220.dp)
                    Column(Modifier.size(412.dp, 915.dp)) {
                        Box(Modifier.size(412.dp, 250.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(40.dp, 160.dp),
                                safeBounds = onePxTighterBounds,
                                onRemove = {},
                            )
                        }
                        Box(Modifier.size(412.dp, 250.dp)) {
                            RouteThroughRemovePill(
                                anchorDp = DpOffset(40.dp, 160.dp),
                                safeBounds = exactFitBounds,
                                onRemove = {},
                            )
                        }
                    }
                }
            }
        }
        assertRemoveLabelNotClipped(0)
        assertRemoveLabelNotClipped(1)
        val pills = compose.pillBoundsList()
        assertEquals(2, pills.size)
        assertTrue(
            "Expected exact-fit pill at fontScale=$fontScale inside safeBounds.right (${exactFitBounds.right}), was ${pills[1].right}",
            pills[1].right <= exactFitBounds.right - Space.md + 0.5.dp,
        )
    }

    @Test
    fun fractionalDensityRowOverheadMatchesRowRoundingAtNormalFont() = assertFractionalDensityBoundary(fontScale = 1f)

    @Test
    fun fractionalDensityRowOverheadMatchesRowRoundingAtLargeFont() = assertFractionalDensityBoundary(fontScale = 2f)
}
