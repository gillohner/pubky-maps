package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.missingLine
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.math.abs

/**
 * The map's missing-services line wraps instead of cutting a part off: at 200 % font one part does
 * not fit on a phone's width, and at the normal font three parts (the homeserver, Pinakes and search,
 * as with every Synonym host blocked and no search server answering) do not either. A wrapped line
 * never starts with the dot between parts, and the icon stays centred on the first line. Native
 * graphics, so text is measured and drawn with real fonts; mdpi, so a pixel is a dp.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DegradedBannerLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val synonymBlocked = setOf(ServicePart.Homeserver, ServicePart.Pinakes, ServicePart.Search)

    private fun show(
        missing: Set<ServicePart>,
        fontScale: Float,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = false)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenSettings = {},
                        missing = missing,
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
    }

    private fun layout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        return layouts.single()
    }

    /** The whole line is drawn: no line is cut with an ellipsis and nothing runs past the text's box. */
    private fun assertWhole(text: String) {
        val layout = layout(text)
        (0 until layout.lineCount).forEach { assertFalse("line $it of '$text' is cut", layout.isLineEllipsized(it)) }
        assertFalse("'$text' runs past its box", layout.hasVisualOverflow)
    }

    private fun lines(text: String): List<String> {
        val layout = layout(text)
        return (0 until layout.lineCount).map { text.substring(layout.getLineStart(it), layout.getLineEnd(it)) }
    }

    /**
     * The icon's drawn rows, before the text on the banner, against the first line's middle: the
     * rows between the banner's top padding and the text's bottom whose pixels left of the text are
     * darker than the banner's fill.
     */
    private fun assertIconOnTheFirstLine(
        text: String,
        fontScale: Float,
    ) {
        val textBounds = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val layout = layout(text)
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val left = textBounds.left.value.toInt()
        val top = textBounds.top.value.toInt()
        // The icon ends 8 dp before the text and is 18 sp wide (this test's font scale is linear), so
        // the columns stay inside the banner, clear of its rounded corner and shadow.
        val columns = (left - 8 - (18 * fontScale).toInt()) until (left - 8)
        val fill = pixels[left - 4, top]
        val rows =
            (top until textBounds.bottom.value.toInt()).filter { y ->
                columns.any { x -> abs(pixels[x, y].luminance() - fill.luminance()) > 0.3f }
            }
        assertTrue("the icon is drawn beside the text", rows.isNotEmpty())
        val iconMiddle = (rows.first() + rows.last()) / 2f
        val lineMiddle = top + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
        assertTrue(
            "the icon (rows ${rows.first()}..${rows.last()}) is centred on the first line ($lineMiddle)",
            abs(iconMiddle - lineMiddle) <= 2f,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun atLargeFontOneMissingPartWrapsInsteadOfBeingCut() {
        show(setOf(ServicePart.Homeserver), fontScale = 2f)
        val text = ServicePart.Homeserver.missingText
        // One line held 'Can't reach your homeser…'.
        assertTrue("the line wraps", layout(text).lineCount >= 2)
        assertWhole(text)
        assertIconOnTheFirstLine(text, fontScale = 2f)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun atTheNormalFontThreeMissingPartsAreAllShown() {
        show(synonymBlocked, fontScale = 1f)
        val text = missingLine(synonymBlocked)
        // One line held 'Can't reach your homeserver · Can't reach Pinakes · …', without 'Search is offline'.
        assertWhole(text)
        assertTrue("'Search is offline' is on the last line", lines(text).last().contains("Search is offline"))
        lines(text).drop(1).forEach { assertFalse("a wrapped line starts with the dot: '$it'", it.trimStart().startsWith("·")) }
        assertIconOnTheFirstLine(text, fontScale = 1f)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun atLargeFontThreeMissingPartsAreAllShownAndNoLineStartsWithTheDot() {
        show(synonymBlocked, fontScale = 2f)
        val text = missingLine(synonymBlocked)
        assertWhole(text)
        lines(text).drop(1).forEach { assertFalse("a wrapped line starts with the dot: '$it'", it.trimStart().startsWith("·")) }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun atTheNormalFontOneMissingPartStaysOnOneLine() {
        show(setOf(ServicePart.Homeserver), fontScale = 1f)
        assertEquals(1, layout(ServicePart.Homeserver.missingText).lineCount)
        assertIconOnTheFirstLine(ServicePart.Homeserver.missingText, fontScale = 1f)
    }
}
