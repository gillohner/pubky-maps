package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.ALT_MAX
import to.pubky.maps.write.PhotoPage
import to.pubky.maps.write.PhotoPageState
import to.pubky.maps.write.PreparedPhoto

/**
 * The photo page's two buttons keep their labels on one line: side by side at the normal font, and at
 * Android's largest font size (200 %) on a phone "Take a photo" goes below "Choose a photo" instead of
 * being squeezed beside it into one syllable per line. Native graphics, so text is measured with real
 * fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class PhotoPageLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val empty = PhotoPageState(placeName = "Conditorei Schober")

    private val ready =
        empty.copy(
            photo = PreparedPhoto(ByteArray(0), "image/jpeg", 4, 3, keptLocation = false, removedLocation = true),
            alt = "Two cups of hot chocolate on a marble table",
        )

    private fun show(
        state: PhotoPageState,
        fontScale: Float,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme {
                    PhotoPage(state, onChoose = {}, onTake = {}, onAltChange = {}, onCaptionChange = {}, onPost = {}, onClose = {})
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

    private fun lines(text: String): Int = layout(text).lineCount

    private fun top(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot().top

    @Test
    fun atLargeFontWithoutAPhotoBothLabelsStayOnOneLine() {
        show(empty, fontScale = 2f)
        assertEquals(1, lines("Choose a photo"))
        assertEquals(1, lines("Take a photo"))
        assertTrue("Take a photo goes below", top("Take a photo") > top("Choose a photo"))
    }

    @Test
    fun atLargeFontWithAPhotoBothLabelsStayOnOneLine() {
        show(ready, fontScale = 2f)
        assertEquals(1, lines("Choose another"))
        assertEquals(1, lines("Take a photo"))
        assertTrue("Take a photo goes below", top("Take a photo") > top("Choose another"))
    }

    /**
     * At Android's large font sizes the description's note wraps; its count stays whole on one line
     * ("5 / 1000", not "5 /" above "1000", which the plain spaces gave at 180 % on this phone),
     * whatever number of digits the count has.
     */
    @Test
    fun atLargeFontTheDescriptionCountStaysOnOneLine() {
        var scale by mutableStateOf(1.8f)
        var alt by mutableStateOf("")
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = scale)) {
                PubkyMapsTheme {
                    PhotoPage(
                        ready.copy(alt = alt),
                        onChoose = {},
                        onTake = {},
                        onAltChange = {},
                        onCaptionChange = {},
                        onPost = {},
                        onClose = {},
                    )
                }
            }
        }
        for (fontScale in listOf(1.5f, 1.8f, 2f)) {
            for (length in listOf(0, 5, 50, 500, ALT_MAX)) {
                scale = fontScale
                alt = "a".repeat(length)
                compose.waitForIdle()
                val note = "For people who cannot see it. $length\u00A0/\u00A0$ALT_MAX"
                val layout = layout(note)
                assertEquals(
                    "the count $length / $ALT_MAX on one line at ${(fontScale * 100).toInt()} %",
                    layout.getLineForOffset(note.lastIndexOf("$length\u00A0/")),
                    layout.getLineForOffset(note.length - 1),
                )
            }
        }
    }

    @Test
    fun atTheNormalFontTheButtonsStaySideBySide() {
        show(empty, fontScale = 1f)
        assertEquals(top("Choose a photo"), top("Take a photo"))
        assertEquals(1, lines("Take a photo"))
    }
}
