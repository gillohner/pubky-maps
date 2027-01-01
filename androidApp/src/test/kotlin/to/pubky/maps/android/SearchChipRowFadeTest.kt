package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.search.OvernightFilter
import to.pubky.maps.search.OvernightFilters
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.math.abs

/**
 * The filter chips over search results fade out towards the screen's edge while more chips follow
 * there, as the Overnight view's filter row does: a motorhome search's ten filters never fit a
 * 412 dp phone, and a chip cut hard by the edge read the same as the row's last one. Read from the
 * drawn pixels: a faded column shows what lies under the row, not the chip's outline or label.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w1280dp-h915dp-notnight-mdpi")
class SearchChipRowFadeTest {
    @get:Rule
    val compose = createComposeRule()

    /** A motorhome search with Free picked: the overnight filters show as chips over the results. */
    private val motorhomes =
        SearchState(
            mode = SearchMode.Results,
            query = "motorhome",
            resultsQuery = "motorhome",
            filters = SearchFilters(overnight = OvernightFilters(free = true)),
        )

    private fun showRow(widthDp: Int) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                Box(Modifier.width(widthDp.dp).background(Color.White)) {
                    SearchList(
                        state = motorhomes,
                        recents = emptyList(),
                        userLocation = null,
                        actions = SearchActions(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** The chip row's bounds in px (the test runs at 1 px per dp), and whether it scrolls on past its end. */
    private fun chipRow(): Pair<Rect, Boolean> {
        val node =
            compose
                .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
                .fetchSemanticsNode()
        val range = node.config[SemanticsProperties.HorizontalScrollAxisRange]
        return node.boundsInRoot to (range.value() < range.maxValue())
    }

    /** Each overnight filter's chip in the tree with its unclipped bounds, in px from the root's left edge. */
    private fun chipBounds(): Map<OvernightFilter, Rect> =
        OvernightFilter.entries
            .mapNotNull { filter ->
                compose.onAllNodes(hasText(filter.label)).fetchSemanticsNodes().firstOrNull()?.let {
                    filter to Rect(it.positionInRoot, it.size.toSize())
                }
            }.toMap()

    /**
     * How far the column at [x] strays from what lies under the row, over the row's height: the row's
     * top px is the chips' touch room above them, where nothing is drawn.
     */
    private fun PixelMap.ink(
        x: Float,
        row: Rect,
    ): Float {
        val under = this[x.toInt(), row.top.toInt() + 1]
        return (row.top.toInt() + 1 until row.bottom.toInt() - 1).maxOf { y ->
            val c = this[x.toInt(), y]
            maxOf(abs(c.red - under.red), abs(c.green - under.green), abs(c.blue - under.blue))
        }
    }

    @Test
    fun onA412DpPhoneTheChipsFadeTowardsTheEdgeWhereMoreFollow() {
        showRow(412)
        val (row, goesOn) = chipRow()
        assertTrue("fixture: more chips follow past the edge", goesOn)
        val chips = chipBounds()
        val edge = row.right - 3f
        val atTheEdge = chips.entries.firstOrNull { it.value.left < edge && it.value.right > edge }
        assertTrue("fixture: a chip lies under the row's last px ($chips)", atTheEdge != null)
        val image = compose.onRoot().captureToImage().toPixelMap()
        val atEdge = image.ink(edge, row)
        assertTrue("${atTheEdge!!.key} at the edge fades into what lies under the row ($atEdge)", atEdge < 0.06f)
        // Nothing lies before the first chip: Free, filled as picked, is drawn whole at the start.
        val free = chips.getValue(OvernightFilter.Free)
        val atStart = image.ink(free.left + 6f, row)
        assertTrue("Free at the start is not faded ($atStart)", atStart > 0.1f)
    }
}
