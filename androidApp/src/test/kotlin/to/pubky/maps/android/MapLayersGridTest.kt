package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapDetailSection
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapTheme
import to.pubky.maps.config.MapType
import to.pubky.maps.map.MapDetailStatus
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.math.abs

/**
 * Verifies that the Layers panel's map types and detail grid never wrap a computed row onto an extra
 * line with an empty trailing column due to pixel rounding across phone widths (360, 384, 393,
 * 412 dp), common densities (1.0x, 2.625x, 2.75x, 3.0x), and font scales (1.0–2.0), and adapt
 * cleanly down to 280 dp split screens without mid-word breaks.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w2000dp-h3000dp-notnight-mdpi")
class MapLayersGridTest {
    @get:Rule
    val compose = createComposeRule()

    private val inPanel = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers"))

    private var testWidth by mutableStateOf(412.dp)
    private var testDensity by mutableStateOf(1.0f)
    private var testFontScale by mutableStateOf(1.0f)
    private var testDirection by mutableStateOf(LayoutDirection.Ltr)
    private var testStatuses by mutableStateOf<Map<MapDetail, MapDetailStatus>>(
        mapOf(MapDetail.Wheelchair to MapDetailStatus.TooFarOut(14.0)),
    )

    private fun mountPanel(overrideDensity: Boolean = true) {
        compose.setContent {
            val baseDensity = LocalDensity.current
            val effective =
                if (overrideDensity) {
                    Density(density = testDensity, fontScale = testFontScale)
                } else {
                    baseDensity
                }
            CompositionLocalProvider(
                LocalDensity provides effective,
                LocalLayoutDirection provides testDirection,
            ) {
                PubkyMapsTheme {
                    val modifier = if (overrideDensity) Modifier.width(testWidth).height(915.dp) else Modifier
                    Box(modifier) {
                        PlaceholderMap(
                            search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                            layers =
                                MapLayersUi(
                                    choice = MapLayerChoice(MapType.Default, MapLayerChoice.DEFAULT_DETAILS, usable = true),
                                    statuses = testStatuses,
                                    hasEmissionClass = true,
                                ),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-420dpi")
    fun pixel7DensityShowsFourColumnsOnOneRow() {
        mountPanel(overrideDensity = false)
        verifyCurrentGridRows(expectedCols = 4, tag = "412dp@420dpi")
    }

    @Test
    fun fourColumnsAtPhoneDensitiesKeepAllFourTilesOnOneRowWithoutEmptyFourthColumn() {
        mountPanel()
        val cases =
            listOf(
                Triple(412.dp, 2.625f, 4), // Pixel 7 (420 dpi)
                Triple(412.dp, 2.75f, 4), // 440 dpi phone
                Triple(393.dp, 3.0f, 4), // Pixel 6/7a/8 (480 dpi)
                Triple(393.dp, 2.625f, 4),
            )
        for ((widthDp, density, expectedCols) in cases) {
            assertGridLayout(widthDp = widthDp, density = density, fontScale = 1f, expectedCols = expectedCols)
        }
    }

    @Test
    fun phoneWidthsAndFontScalesFillAllColumnsWithoutOverflowOrEmptyTrailingColumns() {
        mountPanel()
        val widths = listOf(360.dp, 384.dp, 393.dp, 412.dp)
        val densities = listOf(1.0f, 2.625f, 3.0f)
        val fontScales = listOf(1.0f, 1.3f, 1.5f, 2.0f)
        for (widthDp in widths) {
            for (density in densities) {
                for (fontScale in fontScales) {
                    val expectedCols = expectedColumns(widthDp, fontScale)
                    assertGridLayout(
                        widthDp = widthDp,
                        density = density,
                        fontScale = fontScale,
                        expectedCols = expectedCols,
                    )
                }
            }
        }
    }

    private fun expectedColumns(
        screenWidth: Dp,
        fontScale: Float,
    ): Int {
        // Space.xl = 24.dp each side, LAYER_ROWS_MAX_WIDTH = 384.dp, DETAIL_TILE_WIDTH = 76.dp, Space.md = 12.dp
        val maxWidth = minOf((screenWidth - 48.dp), 384.dp)
        val least = 76.dp * fontScale.coerceIn(1f, 2f)
        return ((maxWidth + 12.dp) / (least + 12.dp)).toInt().coerceIn(2, 4)
    }

    private fun assertGridLayout(
        widthDp: Dp,
        density: Float,
        fontScale: Float,
        expectedCols: Int,
    ) {
        testWidth = widthDp
        testDensity = density
        testFontScale = fontScale
        compose.waitForIdle()
        verifyCurrentGridRows(
            expectedCols = expectedCols,
            tag = "w=$widthDp density=$density font=$fontScale cols=$expectedCols",
        )
    }

    private fun verifyCurrentGridRows(
        expectedCols: Int,
        tag: String,
    ) {
        val defaultBounds = compose.onNode(isSelectable() and hasText("Default")).getUnclippedBoundsInRoot()
        val terrainBounds = compose.onNode(isSelectable() and hasText("Terrain")).getUnclippedBoundsInRoot()
        val satelliteBounds = compose.onNode(isSelectable() and hasText("Satellite")).getUnclippedBoundsInRoot()
        val mapTypeLeft = minOf(defaultBounds.left.value, terrainBounds.left.value, satelliteBounds.left.value)
        val mapTypeRight = maxOf(defaultBounds.right.value, terrainBounds.right.value, satelliteBounds.right.value)

        // Each section of the panel is a grid of its own, so its last row may be short.
        val rows =
            MapDetailSection.entries.flatMap { section ->
                MapDetail.entries
                    .filter { it.section == section && it.inLayersPanel }
                    .map { compose.onNode(isToggleable() and hasText(it.title)).getUnclippedBoundsInRoot() }
                    .chunked(expectedCols)
            }
        val natureBounds = compose.onNode(inPanel and hasClickAction() and hasText(MapTheme.Nature.title)).getUnclippedBoundsInRoot()
        assertTrue(
            "$tag Nature top=${natureBounds.top} <= prev row bottom=${rows.last().maxOf { it.bottom.value }}",
            natureBounds.top.value > rows.last().maxOf { it.bottom.value },
        )
        assertTrue(
            "$tag Nature (${natureBounds.left}..${natureBounds.right}) outside mapType ($mapTypeLeft..$mapTypeRight)",
            natureBounds.left.value >= mapTypeLeft - 2f && natureBounds.right.value <= mapTypeRight + 2f,
        )
        for ((rowIndex, row) in rows.withIndex()) {
            val rowTop = row.first().top.value
            for ((colIndex, bounds) in row.withIndex()) {
                assertTrue(
                    "$tag row=$rowIndex col=$colIndex top=${bounds.top} != rowTop=$rowTop",
                    abs(bounds.top.value - rowTop) < 1f,
                )
                if (colIndex > 0) {
                    assertTrue(
                        "$tag row=$rowIndex col=$colIndex left=${bounds.left} <= prev right=${row[colIndex - 1].right}",
                        bounds.left.value > row[colIndex - 1].right.value,
                    )
                }
            }
            assertTrue(
                "$tag row=$rowIndex first left=${row.first().left} != mapTypeLeft=$mapTypeLeft",
                abs(row.first().left.value - mapTypeLeft) <= 2f,
            )
            if (row.size == expectedCols) {
                assertTrue(
                    "$tag row=$rowIndex last right=${row.last().right} != mapTypeRight=$mapTypeRight",
                    abs(row.last().right.value - mapTypeRight) <= 2f,
                )
            }
            if (rowIndex > 0) {
                assertTrue(
                    "$tag row=$rowIndex top=$rowTop <= prev row bottom=${rows[rowIndex - 1].maxOf { it.bottom.value }}",
                    rowTop > rows[rowIndex - 1].maxOf { it.bottom.value },
                )
            }
        }

        // Verify no tile text clips, ellipsizes, or breaks mid-word.
        assertAllPanelTextsFitWithoutMidWordBreaks(tag)
    }

    private fun assertNodeTextsFitWithoutMidWordBreaks(
        nodes: List<androidx.compose.ui.semantics.SemanticsNode>,
        tag: String,
    ) {
        assertTrue("$tag too few texts: ${nodes.size}", nodes.isNotEmpty())
        for (node in nodes) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            val text = layout.layoutInput.text.text
            assertFalse("$tag \"$text\" overflowed height", layout.didOverflowHeight)
            for (line in 0 until layout.lineCount) {
                assertFalse("$tag \"$text\" ellipsized", layout.isLineEllipsized(line))
                val lineWidth = layout.getLineRight(line) - layout.getLineLeft(line)
                assertTrue(
                    "$tag \"$text\" line $line width $lineWidth > ${layout.size.width}",
                    lineWidth <= layout.size.width + 1f,
                )
            }
            val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            assertTrue(
                "$tag \"$text\" broke mid-word into ${layout.lineCount} lines",
                layout.lineCount <= words.size.coerceAtLeast(1),
            )
            for (line in 0 until layout.lineCount - 1) {
                val end = layout.getLineEnd(line)
                val breaksAtSpace =
                    (end > 0 && text[end - 1].isWhitespace()) ||
                        (end < text.length && text[end].isWhitespace())
                assertTrue("$tag \"$text\" broke mid-word at line $line end=$end", breaksAtSpace)
            }
        }
    }

    private fun assertAllPanelTextsFitWithoutMidWordBreaks(tag: String) {
        val texts =
            compose
                .onAllNodes(inPanel and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertTrue("$tag too few texts: ${texts.size}", texts.size >= MapDetail.entries.size)
        assertNodeTextsFitWithoutMidWordBreaks(texts, tag)
    }

    @Test
    fun narrowAndStandardWidthsAtLargeFontKeepEveryWordWholeWithoutMidWordBreaks() {
        mountPanel()
        testStatuses =
            mapOf(
                MapDetail.Wheelchair to MapDetailStatus.TooFarOut(16.0),
                MapDetail.Vegan to MapDetailStatus.Loading,
                MapDetail.Bitcoin to MapDetailStatus.Empty(),
                MapDetail.Hiking to MapDetailStatus.Unreachable,
            )
        for ((widthDp, expectedDetailCols, expectedMapTypeCols) in listOf(
            Triple(280.dp, 1, 2),
            Triple(320.dp, 1, 2),
            Triple(360.dp, 2, 2),
            Triple(412.dp, 2, 3),
        )) {
            testWidth = widthDp
            testDensity = 1.0f
            testFontScale = 2.0f
            compose.waitForIdle()
            val tag = "w=$widthDp font=2.0"
            verifyCurrentGridRows(expectedCols = expectedDetailCols, tag = tag)

            val defaultBounds = compose.onNode(isSelectable() and hasText("Default")).getUnclippedBoundsInRoot()
            val terrainBounds = compose.onNode(isSelectable() and hasText("Terrain")).getUnclippedBoundsInRoot()
            val satelliteBounds = compose.onNode(isSelectable() and hasText("Satellite")).getUnclippedBoundsInRoot()
            assertEquals("$tag Terrain row", defaultBounds.top.value, terrainBounds.top.value, 1f)
            if (expectedMapTypeCols == 3) {
                assertEquals("$tag Satellite row 0", defaultBounds.top.value, satelliteBounds.top.value, 1f)
            } else {
                assertTrue("$tag Satellite wrapped to row 1", satelliteBounds.top.value > terrainBounds.bottom.value)
                assertEquals("$tag Satellite left", defaultBounds.left.value, satelliteBounds.left.value, 1f)
            }
        }
    }

    @Test
    fun narrowWidthsAtNormalFontKeepThreeMapTypesAndMultiColumnDetails() {
        mountPanel()
        for (widthDp in listOf(280.dp, 320.dp)) {
            testWidth = widthDp
            testDensity = 1.0f
            testFontScale = 1.0f
            compose.waitForIdle()
            val tag = "w=$widthDp font=1.0"
            verifyCurrentGridRows(expectedCols = expectedColumns(widthDp, 1.0f), tag = tag)
            val defaultTop =
                compose
                    .onNode(isSelectable() and hasText("Default"))
                    .getUnclippedBoundsInRoot()
                    .top.value
            val satelliteTop =
                compose
                    .onNode(isSelectable() and hasText("Satellite"))
                    .getUnclippedBoundsInRoot()
                    .top.value
            assertEquals("$tag MapTypeRow stays single-row at 1x", defaultTop, satelliteTop, 1f)
        }
    }

    @Test
    fun ultraNarrowWidthSwitchesMapTypesToHorizontalRowsAndDetailsToVerticalColumn() {
        mountPanel()
        testWidth = 240.dp
        testDensity = 1.0f
        testFontScale = 2.0f
        compose.waitForIdle()
        val defaultBounds = compose.onNode(isSelectable() and hasText("Default")).getUnclippedBoundsInRoot()
        val terrainBounds = compose.onNode(isSelectable() and hasText("Terrain")).getUnclippedBoundsInRoot()
        val satelliteBounds = compose.onNode(isSelectable() and hasText("Satellite")).getUnclippedBoundsInRoot()
        assertTrue("Terrain stacks below Default", terrainBounds.top > defaultBounds.bottom)
        assertTrue("Satellite stacks below Terrain", satelliteBounds.top > terrainBounds.bottom)
        assertEquals(
            "MapType rows span width",
            defaultBounds.right.value - defaultBounds.left.value,
            satelliteBounds.right.value - satelliteBounds.left.value,
            1f,
        )
        assertAllPanelTextsFitWithoutMidWordBreaks("w=240.dp font=2.0")
    }

    @Test
    fun narrowLargeFontInRtlAlignsHorizontalRowsAndMapTypesAtStartEdge() {
        testDirection = LayoutDirection.Rtl
        mountPanel()
        testWidth = 280.dp
        testDensity = 1.0f
        testFontScale = 2.0f
        compose.waitForIdle()
        verifyCurrentGridRows(expectedCols = 1, tag = "w=280.dp font=2.0 RTL")
        val defaultBounds = compose.onNode(isSelectable() and hasText("Default")).getUnclippedBoundsInRoot()
        val terrainBounds = compose.onNode(isSelectable() and hasText("Terrain")).getUnclippedBoundsInRoot()
        assertTrue("In RTL Terrain sits to the left of Default", terrainBounds.right < defaultBounds.left)
        val bookmarksRow = compose.onNode(isToggleable() and hasText("Bookmarks")).getUnclippedBoundsInRoot()
        val bookmarksText = compose.onNode(inPanel and hasText("Bookmarks"), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Bookmarks fits inside 280 dp in RTL: $bookmarksRow", bookmarksRow.left >= 0.dp && bookmarksRow.right <= 280.dp)
        // In RTL horizontal row, the 56 dp icon box + 12 dp gap sit at the right (start), so text starts right beside it.
        assertEquals(
            "RTL label starts right next to 56 dp icon + 12 dp gap: text=$bookmarksText row=$bookmarksRow",
            bookmarksRow.right.value - 56f - 12f,
            bookmarksText.right.value,
            2f,
        )
    }

    @Test
    fun rtlMultiColumnGridOrdersColumnsRightToLeft() {
        testDirection = LayoutDirection.Rtl
        mountPanel()
        testWidth = 360.dp
        testDensity = 1.0f
        testFontScale = 2.0f
        compose.waitForIdle()
        val pubky = compose.onNode(isToggleable() and hasText("Pubky places")).getUnclippedBoundsInRoot()
        val bookmarks = compose.onNode(isToggleable() and hasText("Bookmarks")).getUnclippedBoundsInRoot()
        assertEquals("Same row in RTL 2-col", pubky.top.value, bookmarks.top.value, 1f)
        assertTrue("Bookmarks sits left of Pubky places in RTL", bookmarks.right < pubky.left)
        assertAllPanelTextsFitWithoutMidWordBreaks("w=360.dp font=2.0 RTL")
    }
}
