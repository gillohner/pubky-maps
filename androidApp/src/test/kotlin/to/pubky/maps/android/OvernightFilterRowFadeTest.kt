package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.LayoutDirection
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
import to.pubky.maps.search.OvernightFilterIconRow
import to.pubky.maps.search.OvernightFilters
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The Overnight view's filter row fades out towards a side while more filters follow there: on a
 * 412 dp phone the seventh filter ends just inside the screen's edge, and without the fade nothing
 * showed that Open now, Open all year and No campsites come after it. Read from the drawn pixels over
 * a red map: a faded filter lets the red through.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w1280dp-h915dp-notnight-mdpi")
class OvernightFilterRowFadeTest {
    @get:Rule
    val compose = createComposeRule()

    private val under = Color.Red

    private var rowWidth by mutableStateOf(0.dp)

    /** The row's width in px: the test runs at 1 px per dp. */
    private val width get() = rowWidth.value

    private fun showRow(
        widthDp: Int,
        direction: LayoutDirection = LayoutDirection.Ltr,
        keyboard: Boolean = false,
    ) {
        rowWidth = widthDp.dp
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides direction,
                    LocalInputModeManager provides if (keyboard) KeyboardMode else LocalInputModeManager.current,
                ) {
                    Box(Modifier.width(rowWidth).background(under)) {
                        OvernightFilterIconRow(
                            filters = OvernightFilters(),
                            includeNoCampsites = true,
                            includeStaySpotFilters = true,
                            onToggle = {},
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun filterNode(filter: OvernightFilter) =
        SemanticsMatcher("filter ${filter.label}") {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(filter.label) == true &&
                it.config.getOrNull(SemanticsProperties.ToggleableState) != null
        }

    /** Each filter in view with its drawn bounds, in px from the row's left edge. */
    private fun filterBounds(): Map<OvernightFilter, Rect> =
        OvernightFilter.entries
            .mapNotNull { filter ->
                val nodes =
                    compose
                        .onAllNodes(filterNode(filter))
                        .fetchSemanticsNodes()
                // Unclipped: a filter cut by the row's edge keeps its whole size.
                nodes.firstOrNull()?.let { filter to Rect(it.positionInRoot, it.size.toSize()) }
            }.toMap()

    /** How much of the red under the row shows through at [x], [y]: 0 on an unfaded filter, 1 with none. */
    private fun PixelMap.redThrough(
        x: Float,
        y: Float,
    ): Float {
        val c = this[x.toInt(), y.toInt()]
        return c.red - (c.green + c.blue) / 2f
    }

    private fun pixels() = compose.onRoot().captureToImage().toPixelMap()

    @Test
    fun onA412DpPhoneTheLastWholeFilterFadesTowardsTheEdge() {
        showRow(412)
        val bounds = filterBounds()
        val whole = bounds.filterValues { it.left >= 0f && it.right <= width }
        val last = whole.maxBy { it.value.right }
        assertTrue("fixture: more filters follow past ${last.key}", last.key != OvernightFilter.entries.last())
        assertTrue("fixture: ${last.key} ends inside the fade", width - last.value.right < 32f - 4f)
        val image = pixels()
        val fadedEnd = image.redThrough(last.value.right - 4f, last.value.center.y)
        val power = whole.getValue(OvernightFilter.Power)
        val plain = image.redThrough(power.right - 4f, power.center.y)
        assertTrue("${last.key} near the edge lets the map through ($fadedEnd)", fadedEnd > 0.3f)
        assertTrue("Power is not faded ($plain)", plain < 0.1f)
        // Nothing lies before the first filter: the start is not faded.
        val first = bounds.getValue(OvernightFilter.Free)
        assertTrue("Free is not faded", image.redThrough(first.left + 6f, first.center.y) < 0.1f)
    }

    @Test
    fun scrolledToItsEndTheRowFadesAtTheStartAndNotAtTheEnd() {
        showRow(412)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(OvernightFilter.entries.lastIndex)
        compose.waitForIdle()
        val bounds = filterBounds()
        val image = pixels()
        val end = bounds.getValue(OvernightFilter.NoCampsites)
        assertTrue("No campsites is not faded at the end", image.redThrough(end.right - 4f, end.center.y) < 0.1f)
        val whole = bounds.filterValues { it.left >= 0f && it.right <= width }
        val first = whole.minBy { it.value.left }
        assertTrue("fixture: ${first.key} starts inside the fade", first.value.left + 4f < 32f - 4f)
        val fadedStart = image.redThrough(first.value.left + 4f, first.value.center.y)
        assertTrue("${first.key} near the start lets the map through ($fadedStart)", fadedStart > 0.3f)
    }

    @Test
    fun aRowThatJustFitsIsNotFaded() {
        // First wide, to read how wide the filters are with their padding; then exactly that wide, so
        // the last filter ends 16 dp inside the edge, where a fade would take it.
        showRow(900)
        val fits = filterBounds().getValue(OvernightFilter.NoCampsites).right + 16f
        rowWidth = fits.dp
        compose.waitForIdle()
        val bounds = filterBounds()
        val last = bounds.getValue(OvernightFilter.NoCampsites)
        assertTrue("fixture: No campsites ends inside the fade", fits - last.right < 32f - 4f)
        val image = pixels()
        assertTrue("No campsites is not faded", image.redThrough(last.right - 4f, last.center.y) < 0.1f)
        val first = bounds.getValue(OvernightFilter.Free)
        assertTrue("Free is not faded", image.redThrough(first.left + 6f, first.center.y) < 0.1f)
    }

    @Test
    fun rightToLeftTheRowFadesOnItsLeft() {
        showRow(412, LayoutDirection.Rtl)
        val bounds = filterBounds()
        val whole = bounds.filterValues { it.left >= 0f && it.right <= width }
        val last = whole.minBy { it.value.left }
        assertTrue("fixture: ${last.key} ends inside the fade", last.value.left < 32f - 4f)
        val image = pixels()
        val fadedEnd = image.redThrough(last.value.left + 4f, last.value.center.y)
        assertTrue("${last.key} near the left edge lets the map through ($fadedEnd)", fadedEnd > 0.3f)
        val first = bounds.getValue(OvernightFilter.Free)
        assertTrue("Free on the right is not faded", image.redThrough(first.right - 6f, first.center.y) < 0.1f)
    }

    @Test
    fun aFilterFocusedInsideTheFadeScrollsClearOfIt() {
        showRow(412, keyboard = true)
        val whole = filterBounds().filterValues { it.left >= 0f && it.right <= width }
        val last = whole.maxBy { it.value.right }
        assertTrue("fixture: ${last.key} ends inside the fade", width - last.value.right < 32f - 4f)
        compose.onNode(filterNode(last.key)).requestFocus().assertIsFocused()
        compose.waitForIdle()
        val focused = filterBounds().getValue(last.key)
        assertTrue("${last.key} ends clear of the fade ($focused)", focused.right <= width - 32f + 1f)
        val image = pixels()
        assertTrue("${last.key} is not faded", image.redThrough(focused.right - 4f, focused.center.y) < 0.1f)
    }
}
