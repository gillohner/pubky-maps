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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import to.pubky.maps.config.MapType
import to.pubky.maps.map.MapDetailStatus
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.math.abs

/**
 * Verifies that the Layers panel's detail grid never wraps a computed row onto an extra line with an
 * empty trailing column due to pixel rounding across phone widths (360, 384, 393, 412 dp), common
 * densities (1.0x, 2.625x, 2.75x, 3.0x), and font scales (1.0–2.0).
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

    private fun mountPanel(overrideDensity: Boolean = true) {
        compose.setContent {
            val baseDensity = LocalDensity.current
            val effective =
                if (overrideDensity) {
                    Density(density = testDensity, fontScale = testFontScale)
                } else {
                    baseDensity
                }
            CompositionLocalProvider(LocalDensity provides effective) {
                PubkyMapsTheme {
                    val modifier = if (overrideDensity) Modifier.width(testWidth).height(915.dp) else Modifier
                    Box(modifier) {
                        PlaceholderMap(
                            search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                            layers =
                                MapLayersUi(
                                    choice = MapLayerChoice(MapType.Default, MapLayerChoice.DEFAULT_DETAILS, usable = true),
                                    statuses = mapOf(MapDetail.Wheelchair to MapDetailStatus.TooFarOut(14.0)),
                                    foragingInSeason = true,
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
        val satelliteBounds = compose.onNode(isSelectable() and hasText("Satellite")).getUnclippedBoundsInRoot()
        val defaultBounds = compose.onNode(isSelectable() and hasText("Default")).getUnclippedBoundsInRoot()

        // Each section of the panel is a grid of its own, so its last row may be short.
        val rows =
            MapDetailSection.entries.flatMap { section ->
                MapDetail.entries
                    .filter { it.section == section }
                    .map { compose.onNode(isToggleable() and hasText(it.title)).getUnclippedBoundsInRoot() }
                    .chunked(expectedCols)
            }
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
                "$tag row=$rowIndex first left=${row.first().left} != default left=${defaultBounds.left}",
                abs(row.first().left.value - defaultBounds.left.value) <= 2f,
            )
            if (row.size == expectedCols) {
                assertTrue(
                    "$tag row=$rowIndex last right=${row.last().right} != satellite right=${satelliteBounds.right}",
                    abs(row.last().right.value - satelliteBounds.right.value) <= 2f,
                )
            }
            if (rowIndex > 0) {
                assertTrue(
                    "$tag row=$rowIndex top=$rowTop <= prev row bottom=${rows[rowIndex - 1].maxOf { it.bottom.value }}",
                    rowTop > rows[rowIndex - 1].maxOf { it.bottom.value },
                )
            }
        }

        // Verify no tile text clips or ellipsizes.
        val texts =
            compose
                .onAllNodes(inPanel and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertTrue("$tag too few texts: ${texts.size}", texts.size >= MapDetail.entries.size)
        for (node in texts) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            val text = layout.layoutInput.text
            assertFalse("$tag \"$text\" overflowed height", layout.didOverflowHeight)
            for (line in 0 until layout.lineCount) {
                assertFalse("$tag \"$text\" ellipsized", layout.isLineEllipsized(line))
                val lineWidth = layout.getLineRight(line) - layout.getLineLeft(line)
                assertTrue(
                    "$tag \"$text\" line $line width $lineWidth > ${layout.size.width}",
                    lineWidth <= layout.size.width + 1f,
                )
            }
        }
    }
}
